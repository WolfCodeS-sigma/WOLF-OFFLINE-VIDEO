package com.wolfcodes.offline

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports a shot of an empty environment family through the 2.5D path (item 9.5).
 *
 * Same downstream contract as the Filament shot: 1920x1080, 16:9, 24 fps, MediaCodec AVC into
 * MediaMuxer, presentation times rewritten to exactly i / 24 s, and an AAC track so the file is
 * a finished film rather than a video-only fragment. What changes is only who draws the frame:
 * [Wolf25DFamilyRenderer] instead of the 3D scene, because these seven families have a licensed
 * still and no room to build.
 *
 * No FFmpeg: the container and the timing are ours, the codec is the platform's.
 */
internal object Wolf25DFamilyExporter {

    private const val TAG = "Wolf25DFamily"

    private class MuxerState {
        var track = -1
        var started = false
        var endOfStream = false
    }

    fun export(
        context: Context,
        outputDir: File,
        familyId: String,
        frames: Int,
        fps: Int = 24,
        bitRate: Int = 6_000_000,
        seriesNumber: Int = 1,
        seed: Long = 20261213L,
        textCues: List<WolfHorrorTypographyEngine.Cue> = emptyList(),
        onProgress: ((Int, Int) -> Unit)? = null
    ): WolfFilamentShotExporter.Result {
        val family = Wolf25DFamilyRenderer.family(familyId)
            ?: error("العائلة $familyId مش من عائلات 2.5D")
        require(frames > 0) { "عدد الإطارات لازم يكون أكبر من صفر" }
        require(fps > 0) { "معدل الإطارات غير صالح" }
        outputDir.mkdirs()
        val width = Wolf25DFamilyRenderer.WIDTH
        val height = Wolf25DFamilyRenderer.HEIGHT
        val durationMs = frames * 1000 / fps

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "WOLF_${seriesNumber}_2.5D_${family.id}_${stamp}_16x9.mp4"
        val raw = File(outputDir, "raw-$name")
        val output = File(outputDir, name)
        raw.delete()
        output.delete()

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val info = MediaCodec.BufferInfo()
        val state = MuxerState()
        var muxer: MediaMuxer? = null
        var renderer: Wolf25DFamilyRenderer.Frame? = null
        val rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        val i420 = ByteArray(width * height * 3 / 2)
        var finished = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(raw.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            renderer = Wolf25DFamilyRenderer.Frame(context, family)
            Log.i(TAG, "stage: ${family.id} 2.5D من ${family.background} - $frames إطار")
            // Item 9.10 / Mostafa 25/12: the subtitle band is drawn on the 2.5D plates exactly
            // as it is on the 3D shots - the film's narration keeps talking over these segments,
            // and a line that only appears over the first shot reads as a broken subtitle track.
            val textOverlay = if (textCues.isEmpty()) null else
                WolfTextOverlay(width, height, WolfFilmTypeface.load(context))
            for (frame in 0 until frames) {
                rgba.clear()
                renderer.renderFrame(frame, frames, fps, rgba)
                val cue = if (textOverlay == null) null else WolfStoryTextCues.cueAt(textCues, frame)
                // The open grave is on screen while its own sentence is (Mostafa, 30/12).
                renderer.setOpenGrave(
                    cue?.text?.let { WolfCemeteryComposition.speaksOfTheOpenGrave(it) } == true
                )
                if (textOverlay != null && cue != null) {
                    // A plate has no figure to keep the line away from, so the band is the
                    // bottom one: the placement the 3D path uses when nothing stands there.
                    val placement = WolfHorrorTypographyEngine.placementFor(null)
                    if (placement != null) {
                        textOverlay.stamp(
                            rgba,
                            cue.copy(placement = placement),
                            WolfHorrorTypographyEngine.alphaAtFrame(cue, frame, fps),
                            WolfHorrorTypographyEngine.revealAtFrame(cue, frame)
                        )
                    }
                }
                rgbaToI420(rgba, i420, width, height)
                queueFrame(codec, i420, frame.toLong() * 1_000_000L / fps.toLong())
                drain(codec, muxer, info, state, waitForOutput = false)
                onProgress?.invoke(frame + 1, frames)
            }
            textOverlay?.release()
            renderer.release()
            renderer = null
            signalEndOfStream(codec, frames.toLong() * 1_000_000L / fps.toLong())
            var attempts = 0
            while (!state.endOfStream && attempts < 4000) {
                drain(codec, muxer, info, state, waitForOutput = true)
                attempts++
            }
            check(state.started && state.endOfStream) { "تعذر إنهاء مسار الفيديو في MP4" }
            finished = true
        } finally {
            runCatching { renderer?.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { if (state.started) muxer?.stop() }
            runCatching { muxer?.release() }
        }
        check(finished) { "التصدير ما خلصش" }

        // The same timestamp pass the Filament shot uses: every frame lands on i / 24 s.
        OfflineProductionEngine.normalizeVideoTimestamps(raw, output, fps)
        raw.delete()
        check(output.exists() && output.length() > 0L) { "ملف MP4 لم يتكون" }

        // Item 9.10: the delivered file carries an AAC track, silent until narration and
        // effects are attached for a story shot.
        WolfFilmAudioPlan.attach(
            context = context,
            videoFile = output,
            durationMs = durationMs,
            narrationUri = null,
            cues = emptyList()
        )

        val manifest = File(outputDir, name.removeSuffix(".mp4") + ".render_manifest.json")
        manifest.writeText(manifestJson(context, family, width, height, fps, frames, output.length(), seed), Charsets.UTF_8)
        Log.i(TAG, "stage: 2.5D ${family.id} -> ${output.name} ${output.length()} bytes")
        return WolfFilamentShotExporter.Result(output, manifest, width, height, frames, fps, durationMs)
    }

    /**
     * What the shot is, in the same shape as the 3D manifest, plus the licence of the still
     * that drew it: a frame is only evidence if the file it came from is named with its licence
     * and its hash beside it.
     */
    private fun manifestJson(
        context: Context,
        family: Wolf25DFamilyRenderer.Family,
        width: Int,
        height: Int,
        fps: Int,
        frames: Int,
        byteSize: Long,
        seed: Long
    ): String {
        val entry = runCatching {
            WolfAssetRegistry.read(context).firstOrNull { it.path == family.background }
        }.getOrNull()
        return JSONObject().apply {
            put("render_mode", "two_and_half_d")
            put("engine", "wolf-2.5d-image")
            put("codec", "android.media.MediaCodec/AVC + MediaMuxer")
            put("family", family.id)
            put("family_arabic", family.arabic)
            put("background", family.background)
            put("licence", entry?.licence ?: "unknown")
            put("sha256", entry?.sha256 ?: "unknown")
            put("source", entry?.source ?: "unknown")
            put("camera_move", family.cameraMove.name)
            put("atmosphere", family.atmosphere.name)
            put("fog", family.fog)
            put("fps", fps)
            put("width", width)
            put("height", height)
            put("frame_count", frames)
            put("byte_size", byteSize)
            put("seed", seed)
        }.toString(2)
    }

    private fun queueFrame(codec: MediaCodec, i420: ByteArray, presentationTimeUs: Long) {
        var index = codec.dequeueInputBuffer(10_000L)
        var attempts = 0
        while (index < 0 && attempts < 200) {
            index = codec.dequeueInputBuffer(10_000L)
            attempts++
        }
        check(index >= 0) { "تعذر الحصول على مخزن إدخال من المرمز" }
        val buffer = codec.getInputBuffer(index)
        check(buffer != null) { "مخزن إدخال المرمز غير متاح" }
        buffer.clear()
        buffer.put(i420)
        codec.queueInputBuffer(index, 0, i420.size, presentationTimeUs, 0)
    }

    private fun signalEndOfStream(codec: MediaCodec, presentationTimeUs: Long) {
        val index = codec.dequeueInputBuffer(10_000L)
        check(index >= 0) { "تعذر إرسال نهاية المسار للمرمز" }
        codec.queueInputBuffer(index, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    private fun drain(
        codec: MediaCodec,
        muxer: MediaMuxer,
        info: MediaCodec.BufferInfo,
        state: MuxerState,
        waitForOutput: Boolean
    ) {
        val timeout = if (waitForOutput) 10_000L else 0L
        while (true) {
            val index = codec.dequeueOutputBuffer(info, timeout)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    state.track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    state.started = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && state.started) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(state.track, buffer, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        state.endOfStream = true
                        return
                    }
                }
            }
        }
    }

    /** RGBA8888 -> I420 (BT.601 limited range), the layout MediaCodec expects. */
    private fun rgbaToI420(rgba: ByteBuffer, out: ByteArray, width: Int, height: Int) {
        var yIndex = 0
        var uIndex = width * height
        var vIndex = uIndex + (width * height) / 4
        var row = 0
        while (row < height) {
            var column = 0
            while (column < width) {
                val pixel = (row * width + column) * 4
                val r = rgba.get(pixel).toInt() and 0xFF
                val g = rgba.get(pixel + 1).toInt() and 0xFF
                val b = rgba.get(pixel + 2).toInt() and 0xFF
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                out[yIndex++] = clampToByte(y)
                if (row % 2 == 0 && column % 2 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    out[uIndex++] = clampToByte(u)
                    out[vIndex++] = clampToByte(v)
                }
                column++
            }
            row++
        }
    }

    private fun clampToByte(value: Int): Byte =
        (if (value < 0) 0 else if (value > 255) 255 else value).toByte()
}
