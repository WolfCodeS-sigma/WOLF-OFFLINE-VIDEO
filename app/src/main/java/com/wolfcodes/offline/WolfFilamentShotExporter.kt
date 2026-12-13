package com.wolfcodes.offline

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports one shot with the Filament renderer into a real MP4 file.
 *
 * Pipeline: Filament scene -> MediaCodec (AVC) input Surface -> MediaMuxer -> MP4,
 * then the project's own timestamp pass rewrites presentation times at exactly
 * i / 24 s (R-11.9) because a Surface-backed encoder inherits wall-clock timestamps.
 *
 * No FFmpeg and no external encoder: the container and the timing are ours, the codec
 * itself is the Android platform's MediaCodec (R-11.8).
 */
internal object WolfFilamentShotExporter {

    /** Everything one shot needs. Field names follow the shot contract (R-1.4). */
    data class ShotSpec(
        val shotId: String,
        val clipId: String,
        val entityId: String,
        val seriesNumber: Int,
        val shotRevealLevel: Int,
        val cameraMovement: String,
        val durationMs: Int,
        val seed: Long,
        val aspectRatio: String = "9:16"
    )

    data class Result(
        val file: File,
        val manifestFile: File,
        val width: Int,
        val height: Int,
        val frameCount: Int,
        val fps: Int,
        val durationMs: Int
    )

    private const val MATERIAL_ASSET = "materials/shot_lit.filamat"

    fun dimensionsFor(aspectRatio: String): Pair<Int, Int> =
        if (aspectRatio == "16:9") 1920 to 1080 else 1080 to 1920

    fun export(
        context: Context,
        outputDir: File,
        spec: ShotSpec,
        fps: Int = 24,
        bitRate: Int = 6_000_000,
        onProgress: ((Int, Int) -> Unit)? = null
    ): Result {
        require(spec.durationMs > 0) { "مدة اللقطة لازم تكون أكبر من صفر" }
        require(fps > 0) { "معدل الإطارات غير صالح" }
        val (width, height) = dimensionsFor(spec.aspectRatio)
        val frameCount = (spec.durationMs.toLong() * fps / 1000L).toInt()
        require(frameCount > 0) { "عدد إطارات اللقطة لازم يكون أكبر من صفر" }
        outputDir.mkdirs()

        val materialPayload = context.assets.open(MATERIAL_ASSET).use { it.readBytes() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val ratioTag = if (spec.aspectRatio == "16:9") "16x9" else "9x16"
        val name = "WOLF_${spec.seriesNumber}_${spec.entityId}_${stamp}_${ratioTag}.mp4"
        val output = File(outputDir, name)
        val raw = File(context.cacheDir, "wolf-filament-raw-$stamp.mp4")

        val startedAtMs = System.currentTimeMillis()
        var renderedFrames = 0
        try {
            encodeFrames(context, raw, width, height, fps, bitRate, frameCount, materialPayload, spec) { frame ->
                renderedFrames = frame
                onProgress?.invoke(frame, frameCount)
            }
            OfflineProductionEngine.normalizeVideoTimestamps(raw, output, fps)
            check(output.exists() && output.length() > 0L) { "ملف MP4 لم يتكون" }
        } finally {
            raw.delete()
        }

        val manifest = File(outputDir, name.removeSuffix(".mp4") + ".render_manifest.json")
        manifest.writeText(
            buildManifest(spec, width, height, fps, frameCount, output.length(), renderedFrames),
            Charsets.UTF_8
        )

        // R-12.6 silent monitoring: one line per export, never a performance gate (R-12.5).
        runCatching {
            WolfDiagnostics.record(
                context,
                "رندر فلمنت",
                "WOLF FILAMENT SHOT",
                "INFO",
                "لقطة واحدة: $frameCount إطار، ${System.currentTimeMillis() - startedAtMs} مللي إجمالي",
                spec.shotId
            )
        }
        return Result(output, manifest, width, height, frameCount, fps, spec.durationMs)
    }

    private fun encodeFrames(
        context: Context,
        raw: File,
        width: Int,
        height: Int,
        fps: Int,
        bitRate: Int,
        frameCount: Int,
        materialPayload: ByteArray,
        spec: ShotSpec,
        onFrame: (Int) -> Unit
    ) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val info = MediaCodec.BufferInfo()
        val state = MuxerState()
        var surface: Surface? = null
        var muxer: MediaMuxer? = null
        var renderer: WolfFilamentShotRenderer? = null
        var finished = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(raw.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            renderer = WolfFilamentShotRenderer(surface, width, height, materialPayload)

            for (frame in 0 until frameCount) {
                if (frame % (fps * 2) == 0) WolfResourceGuard.ensureSafeToContinue(context)
                renderer.renderFrame(frame, frameCount, fps)
                drain(codec, muxer, info, state, waitForOutput = false)
                onFrame(frame + 1)
            }

            // The swap chain must be gone before end-of-stream reaches the codec surface.
            renderer.release()
            renderer = null
            codec.signalEndOfInputStream()
            var attempts = 0
            while (!state.endOfStream && attempts < 4000) {
                drain(codec, muxer, info, state, waitForOutput = true)
                attempts++
            }
            check(state.started && state.endOfStream) { "تعذر إنهاء مسار الفيديو في MP4" }
            finished = true
        } finally {
            try {
                renderer?.release()
            } catch (_: Exception) {
            }
            try {
                surface?.release()
            } catch (_: Exception) {
            }
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
            try {
                if (state.started && finished) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            if (!finished) raw.delete()
        }
    }

    private class MuxerState {
        var track = -1
        var started = false
        var endOfStream = false
    }

    private fun drain(
        codec: MediaCodec,
        muxer: MediaMuxer,
        info: MediaCodec.BufferInfo,
        state: MuxerState,
        waitForOutput: Boolean
    ) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (waitForOutput) 10_000L else 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForOutput) return
                    idle++
                    if (idle > 200) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!state.started) {
                        state.track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        state.started = true
                    }
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && state.started &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(state.track, buffer, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        state.endOfStream = true
                        return
                    }
                }
            }
        }
    }

    private fun buildManifest(
        spec: ShotSpec,
        width: Int,
        height: Int,
        fps: Int,
        frameCount: Int,
        byteSize: Long,
        renderedFrames: Int
    ): String {
        val endMs = frameCount * 1000L / fps
        return buildString {
            appendLine("{")
            appendLine("  \"render_mode\": \"single_shot\",")
            appendLine("  \"engine\": \"filament\",")
            appendLine("  \"codec\": \"android.media.MediaCodec/AVC + MediaMuxer\",")
            appendLine("  \"shot_id\": \"${spec.shotId}\",")
            appendLine("  \"clip_id\": \"${spec.clipId}\",")
            appendLine("  \"entity_id\": \"${spec.entityId}\",")
            appendLine("  \"shot_reveal_level\": ${spec.shotRevealLevel},")
            appendLine("  \"applied_camera_movement\": \"${spec.cameraMovement}\",")
            appendLine("  \"start_ms\": 0,")
            appendLine("  \"end_ms\": $endMs,")
            appendLine("  \"frame_count\": $frameCount,")
            appendLine("  \"rendered_frames\": $renderedFrames,")
            appendLine("  \"fps\": $fps,")
            appendLine("  \"width\": $width,")
            appendLine("  \"height\": $height,")
            appendLine("  \"byte_size\": $byteSize,")
            appendLine("  \"seed\": ${spec.seed},")
            appendLine("  \"possession_point\": null")
            appendLine("}")
        }
    }
}
