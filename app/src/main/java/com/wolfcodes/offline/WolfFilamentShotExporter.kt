package com.wolfcodes.offline

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports one shot with the Filament renderer into a real MP4 file.
 *
 * Pipeline: Filament scene -> offscreen colour texture -> RGBA read-back -> I420 ->
 * MediaCodec (AVC) input buffer -> MediaMuxer -> MP4, then the project's own timestamp
 * pass rewrites presentation times at exactly i / 24 s (R-11.9).
 *
 * The encoder takes byte buffers rather than a Surface: rendering straight into a
 * MediaCodec input Surface through a Filament swap chain produced black frames on the
 * emulator's software GL stack, while the read-back path is verifiable pixel by pixel.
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
        val shotSize: String = WolfPlaceFraming.SHOT_MEDIUM,
        /** Item 18: a reflective PBR floor with a shadow proxy under the animal. */
        val floorReflective: Boolean = false,
        /** Item 3: a dark foreground mass close to the lens, the figure as the size reference. */
        val foregroundElement: Boolean = false,
        /** Item 19: the surveillance / found-footage frame with a running timecode. */
        val surveillanceFrame: Boolean = false,
        /** Item 8: the diegetic document, drawn for 48 frames around the shot's midpoint. */
        val diegeticDocument: Boolean = false,
        /** Item 13: 1 warm, 0 cold - the same place twice, two different rooms. */
        val warmth: Float = 0.5f,
        /** Item 9.10: a narration file produced by TTS or by the owner's recording. */
        val narrationFile: String = "",
        /** Item 9.10: which procedural effect starts where in this shot. */
        val soundCues: List<WolfFilmAudioPlan.Cue> = emptyList(),
        /**
         * A baked action the shot performs on its own props. "open" swings the wooden door leaf
         * on its hinge (R-10.28); an empty string leaves everything still.
         */
        val doorAction: String = "",
        val durationMs: Int,
        val seed: Long,
        val aspectRatio: String = "9:16",
        /**
         * Which baked character asset the shot renders. Each asset carries the same rigged
         * body with one baked clip, so switching clips is switching this name.
         */
        val characterAsset: String = CHARACTER_ASSET,
        /**
         * Exact frame count when the caller needs one. A story scene is authored in frames
         * so the segments add up to the narration length exactly, and deriving the count
         * back out of a millisecond duration loses a frame on most scene lengths.
         */
        val frames: Int = 0,
        /**
         * The place this shot happens in, by id in `assets/story/places.json`. The renderer
         * builds the room, the floor and the camera from that place's parameters, so a
         * different location is different data and never different code (R-3.7).
         */
        val locationId: String = DEFAULT_LOCATION_ID,
        /**
         * The lines that appear over this shot, in the shot's own frame numbers. Empty for a
         * shot with no text; the story pipeline fills them from the narration's timing.
         */
        val textCues: List<WolfHorrorTypographyEngine.Cue> = emptyList(),
        /**
         * The rigged creature that shares the room with the narrator, by asset path. Empty
         * for a shot with only the narrator in it. It is a real GLB because the catalog
         * forbids a primitive standing in for a character.
         */
        val entityAsset: String = "",
        /** How big the entity is drawn: the asset library authors its meshes at its own scale. */
        val entityScale: Float = 0.25f,
        /**
         * What the entity does in this shot (Mostafa, 20/12): `idle` holds it on a mark
         * watching the approach, `follow` walks it on a parallel path beside the narrator's.
         */
        val entityMotion: String = "idle",
        /**
         * Where the walking animal keeps itself, relative to the narrator, in metres: negative
         * is behind him along his own path, and negative depth is further from the camera than
         * his plane. The offset is constant, so the two paths never cross.
         */
        val entityLateralMetres: Float = -2.20f,
        val entityDepthMetres: Float = -1.20f,
        /**
         * Item 9.5: the environment family this shot happens in when no place serves it.
         *
         * Seven families have no place in the catalog, so there is no room to build and no
         * location id to name. Naming the family here sends the shot down the 2.5D path, which
         * draws it from that family's licensed CC0 still with its own light and fog; leaving it
         * empty keeps the Filament room.
         */
        val environmentFamily: String = ""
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
    /** R-21.5: the material the Poly Haven textures are bound to. */
    private const val PBR_MATERIAL_ASSET = "materials/wolf_pbr.filamat"
    /** R-10.28: the door leaf with its opening baked into a glTF clip. */
    private const val DOOR_LEAF_ASSET = "character/door-leaf.glb"
    /**
     * The place a shot renders in when the caller names none. It is the room the shot was
     * graded in, and every place in `assets/story/places.json` is built by the same builder.
     */
    const val DEFAULT_LOCATION_ID = "place-04"
    /** The place catalog, as parameters (R-3.7). */
    const val PLACES_ASSET = "story/places.json"
    const val CHARACTER_ASSET = "character/mpfb-human-mixamo.glb"
    const val CHARACTER_ASSET_RUN = "character/wolf-character-run.glb"
    private const val CHARACTER_MATERIAL_ASSET = "materials/wolf_character.filamat"
    private const val TAG = "WolfFilamentShot"

    /** The frames [probeBox] logs: the range the sliver was measured across. */
    private val PROBE_FRAMES = 26..60

    /** The frames whose read-back is written out as a PNG, so it can be looked at. */
    private val PROBE_DUMP_FRAMES = setOf(30, 36)

    /** Item 6: the 2.5D grade (edge darkening, grain, flicker) on the read-back frame. */
    private val FRAME_GRADE_ENABLED = true

    /** Item 8: the page is on screen for 48 frames, and takes 6 to come and go. */
    private val DOCUMENT_FRAMES = 48
    private val DOCUMENT_FADE_FRAMES = 6f

    /** The last shot's per-frame character boxes, carried from the renderer into the manifest. */
    private var lastCharacterBoxes: List<FloatArray> = emptyList()

    /** Per-frame view, projection and root matrices that go with [lastCharacterBoxes]. */
    private var lastCharacterMatrices: List<DoubleArray> = emptyList()
    /** The animal's staging from the same shot: mode, clip and the measured separation. */
    private var lastEntityStaging: String = "none"
    private var lastEntitySamples: List<DoubleArray> = emptyList()
    private var lastFocusSamples: List<DoubleArray> = emptyList()
    private var lastDepthOfField: DoubleArray = DoubleArray(6)

    /** Per frame: seconds, walk clip time, figure x, stand weight, phase. */
    private var lastCharacterMotion: List<DoubleArray> = emptyList()

    fun dimensionsFor(aspectRatio: String): Pair<Int, Int> =
        if (aspectRatio == "16:9") 1920 to 1080 else 1080 to 1920

    /**
     * Reads the place catalog once and returns the place this shot asked for.
     *
     * The catalog is a build input, not a runtime download: it is an asset, it is validated
     * on load, and a place that is missing is a hard failure rather than a silent fallback to
     * a default room. A shot that quietly rendered the wrong location would be worse than one
     * that refuses to render.
     */
    private fun resolvePlace(context: Context, locationId: String): PlaceParameters {
        val json = context.assets.open(PLACES_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val catalog = WolfPlaceCatalogReader.parse(json)
        check(catalog.isValid) { "the place catalog has problems: ${catalog.issues}" }
        return catalog.require(locationId)
    }

    fun export(
        context: Context,
        outputDir: File,
        spec: ShotSpec,
        fps: Int = 24,
        bitRate: Int = 6_000_000,
        onProgress: ((Int, Int) -> Unit)? = null
    ): Result {
        // Item 9.12: the export records its own production numbers - asset load, scene
        // build, per-frame render and encode, and the whole wall clock - and writes them
        // beside the film, so a performance claim is a number from a run.
        WolfPerformanceLog.start()
        require(spec.durationMs > 0) { "مدة اللقطة لازم تكون أكبر من صفر" }
        require(fps > 0) { "معدل الإطارات غير صالح" }
        // Item 9.5: a family the catalog does not serve is drawn by the 2.5D engine, and the
        // shot never reaches the 3D scene at all - no room to build, no place parameters, no
        // procedural geometry standing in for a place.
        if (spec.environmentFamily.isNotBlank()) {
            val frames = if (spec.frames > 0) spec.frames else (spec.durationMs.toLong() * fps / 1000L).toInt()
            return Wolf25DFamilyExporter.export(
                context = context,
                outputDir = outputDir,
                familyId = spec.environmentFamily,
                frames = frames,
                fps = fps,
                bitRate = bitRate,
                seriesNumber = spec.seriesNumber,
                seed = spec.seed,
                textCues = spec.textCues
            ) { frame, total -> onProgress?.invoke(frame, total) }
        }
        val (width, height) = dimensionsFor(spec.aspectRatio)
        val frameCount = if (spec.frames > 0) spec.frames else (spec.durationMs.toLong() * fps / 1000L).toInt()
        require(frameCount > 0) { "عدد إطارات اللقطة لازم يكون أكبر من صفر" }
        outputDir.mkdirs()

        val materialPayload = WolfPerformanceLog.measure("assets.load") {
            context.assets.open(MATERIAL_ASSET).use { it.readBytes() }
        }
        // The rigged character ships as a GLB inside the APK, so the shot has a real
        // model with a skeleton instead of primitives.
        val characterPayload = context.assets.open(spec.characterAsset).use { it.readBytes() }
        val entityPayload = if (spec.entityAsset.isBlank()) null else {
            context.assets.open(spec.entityAsset).use { it.readBytes() }
        }
        val characterMaterialPayload =
            context.assets.open(CHARACTER_MATERIAL_ASSET).use { it.readBytes() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val ratioTag = if (spec.aspectRatio == "16:9") "16x9" else "9x16"
        val name = "WOLF_${spec.seriesNumber}_${spec.entityId}_${stamp}_${ratioTag}.mp4"
        val output = File(outputDir, name)
        // R-11.15: the partial file holds the contiguous prefix of frames a run has already
        // rendered, and its path comes from the shot rather than from the clock, so the next
        // run of the same shot finds it and carries on from the last frame in it instead of
        // starting over. The file itself is the record: it is counted, not trusted from a
        // side note that could disagree with what is really inside it.
        val partial = partialFile(context, spec.shotId, spec.aspectRatio)

        val startedAtMs = System.currentTimeMillis()
        var renderedFrames = 0
        val complete = encodeFrames(
            context, partial, width, height, fps, bitRate, frameCount, materialPayload,
            characterPayload, characterMaterialPayload, entityPayload, spec
        ) { frame ->
            renderedFrames = frame
            onProgress?.invoke(frame, frameCount)
        }
        try {
            OfflineProductionEngine.normalizeVideoTimestamps(complete, output, fps)
            check(output.exists() && output.length() > 0L) { "ملف MP4 لم يتكون" }
            // R-11.1: the delivered file carries AAC-LC 44.1 kHz audio as well as H.264
            // video. The track is silence until the audio phase fills it (Mostafa, 17/12);
            // a video-only file would be a partial export, not a final one.
            // Item 9.10: narration and procedural effects when the shot carries them, and the
            // silent track it always had when it does not.
            WolfFilmAudioPlan.attach(
                context = context,
                videoFile = output,
                durationMs = spec.durationMs,
                narrationUri = spec.narrationFile.takeIf { it.isNotBlank() }?.let { Uri.fromFile(File(it)) },
                cues = spec.soundCues
            )
        } finally {
            // The finished shot has been written to its own name; the resumable prefix is
            // only useful while the shot is unfinished (R-11.11).
            complete.delete()
        }

        // Item 9.12: the numbers land next to the film, under the same name.
        val perfFile = File(outputDir, name.removeSuffix(".mp4") + ".perf.json")
        runCatching {
            val summary = WolfPerformanceLog.summary()
            perfFile.writeText(summary, Charsets.UTF_8)
            // The numbers also go to the log, because the evidence pull collects the files the
            // test publishes to MediaStore, and the perf file is not one of them.
            Log.i(TAG, "perf-json " + summary.replace("\n", " "))
            Log.i(TAG, "stage: perf ${perfFile.absolutePath}")
        }.onFailure { Log.w(TAG, "stage: could not write perf: ${it.message}") }

        val manifest = File(outputDir, name.removeSuffix(".mp4") + ".render_manifest.json")
        manifest.writeText(
            buildManifest(spec, width, height, fps, frameCount, output.length(), renderedFrames,
                lastCharacterBoxes, lastCharacterMatrices, lastCharacterMotion,
                lastEntityStaging, lastEntitySamples, lastFocusSamples, lastDepthOfField),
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
        WolfPerformanceLog.record("export.total", System.nanoTime() - startedAtMs * 1_000_000L)
        return Result(output, manifest, width, height, frameCount, fps, spec.durationMs)
    }

    /**
     * Renders frames [resumeFrom] until [frameCount] into [partial] and returns it.
     *
     * Frames already inside [partial] are never rendered again: the file is counted at the
     * start, and the run continues from that count (R-11.15). The frames this run renders go
     * into a segment file first, because a muxer cannot append to a finished file; on the way
     * out, successful or not, the segment is folded into the partial so the partial is always
     * the contiguous prefix a later run resumes from.
     */
    private fun encodeFrames(
        context: Context,
        partial: File,
        width: Int,
        height: Int,
        fps: Int,
        bitRate: Int,
        frameCount: Int,
        materialPayload: ByteArray,
        characterPayload: ByteArray,
        characterMaterialPayload: ByteArray,
        entityPayload: ByteArray?,
        spec: ShotSpec,
        onFrame: (Int) -> Unit
    ): File {
        val resumeFrom = countVideoFrames(partial) ?: 0.also {
            Log.w(TAG, "stage: the partial file is unreadable, starting the shot over")
            partial.delete()
        }
        if (resumeFrom >= frameCount) {
            Log.i(TAG, "stage: the shot is already complete in the partial file ($resumeFrom frames)")
            return partial
        }
        Log.i(TAG, "stage: resuming at frame $resumeFrom of $frameCount")
        val segment = File(partial.parentFile, partial.nameWithoutExtension + "-segment.mp4")
        segment.delete()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            // Frames arrive as byte buffers from the renderer's read-back, not from a
            // Surface, so the encoder is configured for a flexible YUV input.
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
        var renderer: WolfFilamentShotRenderer? = null
        var finished = false
        val rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        val i420 = ByteArray(width * height * 3 / 2)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(segment.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val place = resolvePlace(context, spec.locationId)
            Log.i(TAG, "stage: place ${WolfPlaceFraming.describe(place, 0.0)}")
            renderer = WolfPerformanceLog.measure("scene.build") { WolfFilamentShotRenderer(
                width,
                height,
                materialPayload,
                characterPayload,
                characterMaterialPayload,
                entityPayload,
                spec.entityScale,
                spec.entityMotion,
                spec.doorAction,
                spec.entityLateralMetres,
                spec.entityDepthMetres,
                spec.cameraMovement,
                spec.shotSize,
                spec.floorReflective,
                spec.foregroundElement,
                spec.warmth,
                // Staged once, at load, and never again (run 64).
                //
                // Setting the animal's transform on a frame does not move it on this backend:
                // the transform reads back correct and the mesh stops being drawn (runs 54 to
                // 63). Hanging it from an anchor entity of our own and moving the anchor does
                // not solve it either - run 64 sat in the render step for 19 minutes against
                // the 6 min 47 s the same step took in run 62, and was cancelled. Staging once
                // at load is what run 62 measured as drawn: the animal stands on its mark for
                // the whole shot, the idle clip plays, and the shot's own camera movement is
                // what carries the approach.
                false,
                place,
                // R-21.5: the textured material and the bytes behind it, read from the app's
                // own assets. A build without them keeps the flat colours, so a missing
                // texture never costs the shot its picture.
                // R-10.28: the door leaf's own asset, only for a shot whose plan asks for the
                // action. Every other shot builds the box leaf it always had.
                doorPayload = if (WolfDoorAction.requested(spec.doorAction)) {
                    runCatching { context.assets.open(DOOR_LEAF_ASSET).use { it.readBytes() } }.getOrNull()
                } else {
                    null
                },
                pbrPayload = runCatching {
                    context.assets.open(PBR_MATERIAL_ASSET).use { it.readBytes() }
                }.getOrNull(),
                pbrTexture = { path ->
                    runCatching { context.assets.open(path).use { it.readBytes() } }.getOrNull()
                }
            ) }
            // The renderer is read through one local: it is assigned inside a measuring
            // lambda above, so the compiler cannot smart-cast the field in the frame loop.
            val shotRenderer = renderer ?: error("المحرك لم يُبنَ")
            Log.i(TAG, "stage: encoder ready for ${width}x$height I420 input")

            val textOverlay = if (spec.textCues.isEmpty() && !spec.surveillanceFrame) {
                null
            } else {
                WolfTextOverlay(width, height, WolfFilmTypeface.load(context))
            }
            // Item 6: the 2.5D grade runs on the same read-back the text does, so the film
            // costs one more pass over the frame and no second render.
            val frameGrade = if (FRAME_GRADE_ENABLED) WolfFrameGrade(width, height) else null
            for (frame in resumeFrom until frameCount) {
                if (frame % (fps * 2) == 0) WolfResourceGuard.ensureSafeToContinue(context)
                rgba.clear()
                WolfPerformanceLog.measure("render.frame") {
                    shotRenderer.renderFrame(frame, frameCount, fps, rgba)
                }
                // 9.7 part B: the contact shadow, on the read-back, under this frame's feet.
                WolfContactShadow.apply(rgba, width, height, shotRenderer.lastSubjectBox(), shotRenderer.lastStandWeight())
                // The text goes into the frame the renderer just read back, so the encoder
                // sees one finished picture (R-2.4).
                val cue = if (textOverlay == null) null else WolfStoryTextCues.cueAt(spec.textCues, frame)
                if (textOverlay != null && cue != null) {
                    // The line keeps out of the subject's way (Mostafa, 20/12, item 21): if the
                    // subject reaches into the tension band the line moves to the free side,
                    // and if the subject leaves no free side the line is not drawn rather than
                    // printed across the figure or the creature.
                    val placement = WolfHorrorTypographyEngine.placementFor(renderer?.lastSubjectBox())
                    if (placement != null) {
                        // R-10.8: only the share of the line the engine has uncovered is drawn,
                        // so the words are carved onto the frame instead of appearing whole.
                        textOverlay.stamp(
                            rgba,
                            cue.copy(placement = placement),
                            WolfHorrorTypographyEngine.alphaAtFrame(cue, frame, fps),
                            WolfHorrorTypographyEngine.revealAtFrame(cue, frame)
                        )
                    }
                }
                frameGrade?.apply(rgba, frame, tensionAt(frame, frameCount))
                // Item 19: the surveillance frame and its counter, on the shots that carry it.
                if (spec.surveillanceFrame) textOverlay?.stampSurveillance(rgba, frame, fps)
                // Item 8: the page is on screen for exactly 48 frames (two seconds) around the
                // shot's midpoint, fading in and out over six of them.
                if (spec.diegeticDocument) {
                    val centre = frameCount / 2
                    val offset = frame - centre + DOCUMENT_FRAMES / 2
                    if (offset in 0 until DOCUMENT_FRAMES) {
                        val fade = minOf(
                            offset.toFloat() / DOCUMENT_FADE_FRAMES,
                            (DOCUMENT_FRAMES - 1 - offset).toFloat() / DOCUMENT_FADE_FRAMES
                        ).coerceIn(0f, 1f)
                        textOverlay?.stampDocument(rgba, fade)
                    }
                }
                if (frame in PROBE_DUMP_FRAMES) dumpFrame(context, rgba, width, height, frame)
                rgbaToI420(rgba, i420, width, height)
                if (frame in PROBE_FRAMES) probeBox(rgba, i420, width, height, frame)
                // Every tenth frame: the exposure ladder changes the key at each
                // multiple of ten, so this samples the middle of every band.
                if (frame % 10 == 0) {
                    Log.i(
                        TAG,
                        "stage: frame $frame read-back mean luma ${meanLuma(i420, width, height)} " +
                            describeChannels(rgba, width, height)
                    )
                }
                queueFrame(codec, i420, frame.toLong() * 1_000_000L / fps.toLong())
                drain(codec, muxer, info, state, waitForOutput = false)
                onFrame(frame + 1)
            }

            // The character's projected bounds have to be taken off the renderer before it
            // goes down; they are what the shot's manifest carries for the acceptance test.
            lastCharacterBoxes = shotRenderer.characterBoxes()
            lastCharacterMatrices = shotRenderer.characterFrameMatrices()
            lastCharacterMotion = shotRenderer.characterMotion()
            lastEntityStaging = shotRenderer.entityStagingSummary()
            lastEntitySamples = shotRenderer.entityStagingSamples()
            lastFocusSamples = shotRenderer.focusSamples()
            lastDepthOfField = shotRenderer.depthOfFieldSettings()
            // The renderer owns the engine; it goes down before the stream ends so the
            // codec finishes draining without the driver thread still rendering.
            shotRenderer.release()
            renderer = null
            signalEndOfStream(codec, frameCount.toLong() * 1_000_000L / fps.toLong())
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
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
            try {
                // Finalized on failure too: an unfinalized MP4 cannot be read back, so a
                // run that stopped early would otherwise leave nothing to resume from.
                if (state.started) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            runCatching { foldSegmentIntoPartial(segment, partial, resumeFrom) }
                .onFailure { Log.e(TAG, "stage: could not keep the frames this run rendered", it) }
        }
        check(finished) { "التصدير ما خلصش" }
        return partial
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
        var index = codec.dequeueInputBuffer(10_000L)
        var attempts = 0
        while (index < 0 && attempts < 200) {
            index = codec.dequeueInputBuffer(10_000L)
            attempts++
        }
        check(index >= 0) { "تعذر إرسال نهاية المسار إلى المرمز" }
        codec.queueInputBuffer(index, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    /**
     * RGBA8888 -> I420 (BT.601 limited range), the layout MediaCodec expects for
     * COLOR_FormatYUV420Flexible: a full resolution luma plane followed by the two
     * half resolution chroma planes, each sample averaged over a 2x2 pixel block.
     */
    /**
     * How tense the frame is (item 6): flat until the peak window opens, then rising to 1.
     *
     * The grade is tied to this rather than to the frame number, so a short shot and a long
     * one both put their grain and their flicker at the peak instead of spreading it evenly.
     */
    private fun tensionAt(frame: Int, frameCount: Int): Float {
        if (frameCount <= 1) return 0f
        val progress = frame.toFloat() / (frameCount - 1).toFloat()
        val peak = WolfPlaceFraming.PEAK_START_PROGRESS.toFloat()
        if (progress <= peak) return 0f
        return ((progress - peak) / (1f - peak)).coerceIn(0f, 1f)
    }

    private fun rgbaToI420(rgba: ByteBuffer, out: ByteArray, width: Int, height: Int) {
        val ySize = width * height
        val uSize = ySize / 4
        var yIndex = 0
        for (row in 0 until height) {
            val rowBase = row * width * 4
            for (col in 0 until width) {
                val i = rowBase + col * 4
                val r = rgba.get(i).toInt() and 0xFF
                val g = rgba.get(i + 1).toInt() and 0xFF
                val b = rgba.get(i + 2).toInt() and 0xFF
                out[yIndex++] = clampToByte(((66 * r + 129 * g + 25 * b + 128) shr 8) + 16)
            }
        }
        var uIndex = ySize
        var vIndex = ySize + uSize
        var row = 0
        while (row < height) {
            val base0 = row * width * 4
            val base1 = (row + 1) * width * 4
            var col = 0
            while (col < width) {
                var r = 0
                var g = 0
                var b = 0
                for (dy in 0..1) {
                    val base = if (dy == 0) base0 else base1
                    for (dx in 0..1) {
                        val i = base + (col + dx) * 4
                        r += rgba.get(i).toInt() and 0xFF
                        g += rgba.get(i + 1).toInt() and 0xFF
                        b += rgba.get(i + 2).toInt() and 0xFF
                    }
                }
                r /= 4
                g /= 4
                b /= 4
                out[uIndex++] = clampToByte(((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
                out[vIndex++] = clampToByte(((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
                col += 2
            }
            row += 2
        }
    }

    private fun clampToByte(value: Int): Byte {
        val clamped = if (value < 0) 0 else if (value > 255) 255 else value
        return clamped.toByte()
    }

    /**
     * Mean of the four read-back channels plus the first pixel, sampled every 64th pixel.
     * A buffer that was never written reads r=g=b=a=0, while a rendered frame has alpha 255
     * everywhere, so this separates "Filament drew nothing" from "the read-back never ran".
     */
    private fun describeChannels(rgba: ByteBuffer, width: Int, height: Int): String {
        val pixels = width * height
        var r = 0L
        var g = 0L
        var b = 0L
        var a = 0L
        var samples = 0L
        var pixel = 0
        while (pixel < pixels) {
            val index = pixel * 4
            r += (rgba.get(index).toInt() and 0xFF).toLong()
            g += (rgba.get(index + 1).toInt() and 0xFF).toLong()
            b += (rgba.get(index + 2).toInt() and 0xFF).toLong()
            a += (rgba.get(index + 3).toInt() and 0xFF).toLong()
            samples++
            pixel += 64
        }
        val first = "pixel0=${rgba.get(0).toInt() and 0xFF}," +
            "${rgba.get(1).toInt() and 0xFF}," +
            "${rgba.get(2).toInt() and 0xFF}," +
            "${rgba.get(3).toInt() and 0xFF}"
        if (samples == 0L) return "rgba no samples $first"
        return "rgba r=${r / samples} g=${g / samples} b=${b / samples} a=${a / samples} $first"
    }

    /**
     * Diagnostic: what the frame holds in one box of the picture, before the encoder sees it.
     *
     * The pale sliver beside the forearm survives every repair of the asset, sits at the same
     * pixel in shots whose rooms and cameras differ, and no triangle of the character, the
     * entity or the room covers it. That leaves one question this can answer: is the sliver in
     * the frame the renderer produced, or only in the encoded video? The box is the sliver's
     * own patch of the 1080p frame, measured on the rendered segments.
     */
    private fun probeBox(rgba: ByteBuffer, i420: ByteArray, width: Int, height: Int, frame: Int) {
        val left = 1344
        val right = 1376
        val top = 516
        val bottom = 552
        if (right >= width || bottom >= height) return
        var best = 0
        var bestX = -1
        var bestY = -1
        var bright = 0
        var bestY420 = 0
        var bestX420 = -1
        var bestYy420 = -1
        for (y in top until bottom) {
            for (x in left until right) {
                val index = (y * width + x) * 4
                val r = rgba.get(index).toInt() and 0xFF
                val g = rgba.get(index + 1).toInt() and 0xFF
                val b = rgba.get(index + 2).toInt() and 0xFF
                val luma = (r + g + b) / 3
                if (luma > 120) bright++
                if (luma > best) {
                    best = luma
                    bestX = x
                    bestY = y
                }
                val y420 = i420[y * width + x].toInt() and 0xFF
                if (y420 > bestY420) {
                    bestY420 = y420
                    bestX420 = x
                    bestYy420 = y
                }
            }
        }
        val map = StringBuilder()
        for (y in top until bottom step 4) {
            if (map.isNotEmpty()) map.append('/')
            for (x in left until right step 4) {
                val index = (y * width + x) * 4
                val luma = ((rgba.get(index).toInt() and 0xFF) +
                    (rgba.get(index + 1).toInt() and 0xFF) +
                    (rgba.get(index + 2).toInt() and 0xFF)) / 3
                map.append(("%02d").format(luma / 10))
            }
        }
        Log.i(
            TAG,
            "stage: probe frame $frame box($left,$top)-($right,$bottom) " +
                "rgba max=$best at ($bestX,$bestY) bright=$bright " +
                "y420 max=$bestY420 at ($bestX420,$bestYy420) map=$map"
        )
        if (frame == 36) {
            val digits = "0123456789abcdef"
            for (y in top until bottom) {
                val row = StringBuilder()
                for (x in left until right) {
                    val index = (y * width + x) * 4
                    val luma = ((rgba.get(index).toInt() and 0xFF) +
                        (rgba.get(index + 1).toInt() and 0xFF) +
                        (rgba.get(index + 2).toInt() and 0xFF)) / 3
                    row.append(digits[(luma / 16).coerceIn(0, 15)])
                }
                Log.i(TAG, "stage: fine frame 36 y=$y $row")
            }
        }
    }

    /** Writes one read-back frame to the app's own files, so the pixels can be looked at. */
    private fun dumpFrame(context: Context, rgba: ByteBuffer, width: Int, height: Int, frame: Int) {
        try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            rgba.clear()
            bitmap.copyPixelsFromBuffer(rgba)
            val file = File(context.getExternalFilesDir(null) ?: context.filesDir, "frame-probe-$frame.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            Log.i(TAG, "stage: dumped read-back frame $frame to ${file.absolutePath}")
        } catch (error: Throwable) {
            Log.w(TAG, "stage: could not dump frame $frame: ${error.message}")
        }
    }

    private fun meanLuma(i420: ByteArray, width: Int, height: Int): Double {
        val count = width * height
        var sum = 0L
        for (index in 0 until count) {
            sum += (i420[index].toInt() and 0xFF).toLong()
        }
        return sum.toDouble() / count.toDouble()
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

    /**
     * Where a shot's resumable prefix lives (R-11.15).
     *
     * Derived from the shot and its frame shape, never from the clock, so the same shot run
     * again after a failure lands on the same file. It sits in the cache because it is work in
     * progress, not a deliverable: the finished shot is the named MP4 in [outputDir].
     */
    fun partialFile(context: Context, shotId: String, aspectRatio: String): File {
        val ratioTag = if (aspectRatio == "16:9") "16x9" else "9x16"
        val safeShot = shotId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(context.cacheDir, "wolf-filament-partial-$safeShot-$ratioTag.mp4")
    }

    /** How many video samples [file] holds, or null when it cannot be read as a video. */
    private fun countVideoFrames(file: File): Int? {
        if (!file.exists() || file.length() == 0L) return 0
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = videoTrackOf(extractor) ?: return null
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocateDirect(1 shl 20)
            var frames = 0
            while (extractor.readSampleData(buffer, 0) >= 0) {
                frames++
                extractor.advance()
            }
            return frames
        } catch (unreadable: Exception) {
            Log.w(TAG, "stage: the partial file could not be read back", unreadable)
            return null
        } finally {
            extractor.release()
        }
    }

    /**
     * Adds the frames this run rendered ([segment]) onto the frames that were already there
     * ([partial]), so the partial is always the contiguous prefix from frame zero.
     *
     * Nothing is thrown out of here: this runs on the way out of a run that may already be
     * failing, and losing the new frames is better than replacing the original failure with
     * a second one.
     */
    private fun foldSegmentIntoPartial(segment: File, partial: File, resumeFrom: Int) {
        if (!segment.exists() || segment.length() == 0L) {
            segment.delete()
            return
        }
        val extraFrames = countVideoFrames(segment) ?: 0
        if (extraFrames == 0) {
            segment.delete()
            return
        }
        if (resumeFrom == 0) {
            replaceFile(segment, partial)
            Log.i(TAG, "stage: kept $extraFrames rendered frames for the next run")
            return
        }
        val merged = File(partial.parentFile, partial.nameWithoutExtension + "-merged.mp4")
        merged.delete()
        concatVideo(partial, segment, merged)
        val totalFrames = countVideoFrames(merged) ?: 0
        check(totalFrames > 0) { "تعذر دمج إطارات التشغيل في ملف واحد" }
        replaceFile(merged, partial)
        segment.delete()
        Log.i(TAG, "stage: kept $totalFrames rendered frames for the next run")
    }

    private fun replaceFile(source: File, target: File) {
        if (target.exists() && !target.delete()) {
            throw IllegalStateException("تعذر استبدال ملف العمل")
        }
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
    }

    /** Writes the video samples of [base] then those of [extra] into [target]. */
    private fun concatVideo(base: File, extra: File, target: File) {
        val baseExtractor = MediaExtractor()
        val extraExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        val info = MediaCodec.BufferInfo()
        try {
            baseExtractor.setDataSource(base.absolutePath)
            extraExtractor.setDataSource(extra.absolutePath)
            val baseTrack = videoTrackOf(baseExtractor)
                ?: throw IllegalStateException("المقطع الأول مالوش مسار فيديو")
            val extraTrack = videoTrackOf(extraExtractor)
                ?: throw IllegalStateException("المقطع التاني مالوش مسار فيديو")
            muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(baseExtractor.getTrackFormat(baseTrack))
            muxer.start()
            started = true
            copySamples(baseExtractor, baseTrack, muxer, outTrack, info)
            copySamples(extraExtractor, extraTrack, muxer, outTrack, info)
        } finally {
            try {
                if (started) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            baseExtractor.release()
            extraExtractor.release()
        }
    }

    /**
     * Copies a sample's flags straight through. MediaExtractor's SAMPLE_FLAG_SYNC (1) and
     * MediaCodec's BUFFER_FLAG_KEY_FRAME (1) are the same bit, and the muxer wants the sample's
     * own flags, so the constant is passed through on purpose. Lint cannot see that and flags
     * the call as a wrong constant (WrongConstant); the annotation records the intent.
     */
    @SuppressLint("WrongConstant")
    private fun copySamples(
        extractor: MediaExtractor,
        track: Int,
        muxer: MediaMuxer,
        outTrack: Int,
        info: MediaCodec.BufferInfo
    ) {
        extractor.selectTrack(track)
        val buffer = ByteBuffer.allocateDirect(1 shl 20)
        while (true) {
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
            muxer.writeSampleData(outTrack, buffer, info)
            extractor.advance()
        }
    }

    private fun videoTrackOf(extractor: MediaExtractor): Int? =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }

    private fun buildManifest(
        spec: ShotSpec,
        width: Int,
        height: Int,
        fps: Int,
        frameCount: Int,
        byteSize: Long,
        renderedFrames: Int,
        characterBoxes: List<FloatArray>,
        characterMatrices: List<DoubleArray>,
        characterMotion: List<DoubleArray>,
        entityStaging: String,
        entitySamples: List<DoubleArray>,
        focusSamples: List<DoubleArray>,
        depthOfField: DoubleArray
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
            appendLine("  \"possession_point\": null,")
            // Where the character's own geometry landed, per frame: [top, bottom, left, right]
            // as fractions of the frame, projected from the model bounds through the shot's
            // camera. The acceptance test reads these instead of a brightness mask, which
            // could not follow a figure wearing the approved dark garment.
            appendLine("  \"character_boxes\": [" + characterBoxes.joinToString(",") { box ->
                "[%.6f,%.6f,%.6f,%.6f]".format(box[0], box[1], box[2], box[3])
            } + "],")
            // The matrices behind each box, so the projected bounds can be re-computed from the
            // character's own vertices outside the app and compared frame by frame.
            appendLine("  \"character_frame_matrices\": [" + characterMatrices.joinToString(",") { m ->
                m.joinToString(",", "[", "]") { "%.8f".format(it) }
            } + "],")
            // The shot's own record of the walk: seconds, the walk clip's time, the figure's x,
            // the stand weight and the phase (0 walk, 1 stop, 2 stand). The gate reads it to
            // check that the legs stop where the travel stops, instead of inferring it from a
            // picture.
            appendLine("  \"character_motion\": [" + characterMotion.joinToString(",") { m ->
                m.joinToString(",", "[", "]") { "%.6f".format(it) }
            } + "],")
            // The animal's staging, and the separation the renderer enforced frame by
            // frame: [x, z, clear gap to the figure's body] in metres. Mostafa's rule
            // (20/12) is a minimum of 0.8-1.0 m, and the renderer refuses to draw a frame
            // that breaks it.
            appendLine("  \"entity_staging\": \"" + entityStaging + "\",")
            // Item 20, as it was applied: the window, the cap, and the focus distance that
            // actually reached the camera. [frame, focus distance, entity distance].
            appendLine("  \"depth_of_field\": {")
            appendLine("    \"enabled\": " + (depthOfField.getOrElse(0) { 0.0 } > 0.5) + ",")
            appendLine("    \"pull_start_frame\": " + depthOfField.getOrElse(1) { 0.0 }.toInt() + ",")
            appendLine("    \"pull_frames\": " + depthOfField.getOrElse(2) { 0.0 }.toInt() + ",")
            appendLine("    \"focus_near_m\": " + depthOfField.getOrElse(3) { 0.0 } + ",")
            appendLine("    \"coc_scale\": " + depthOfField.getOrElse(4) { 0.0 } + ",")
            appendLine("    \"max_aperture_diameter\": " + depthOfField.getOrElse(5) { 0.0 } + ",")
            appendLine("    \"samples\": [" + focusSamples.joinToString(",") { m ->
                m.joinToString(",", "[", "]") { "%.4f".format(it) }
            } + "]")
            appendLine("  },")
            appendLine("  \"entity_frame_samples\": [" + entitySamples.joinToString(",") { m ->
                m.joinToString(",", "[", "]") { "%.4f".format(it) }
            } + "]")

            appendLine("}")
        }
    }
}
