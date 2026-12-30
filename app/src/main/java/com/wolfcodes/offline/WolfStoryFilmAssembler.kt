package com.wolfcodes.offline

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * Turns the plan's rendered segments into the delivered film and its publish pack.
 *
 * This was the body of the instrumentation test: the film could only be assembled by a test,
 * which is why the app's own entry point never produced the delivered file. It is production
 * code now, called by [WolfStoryFilmEngine] (the app's run path) and by the test that holds it
 * to its numbers.
 *
 * Nothing outside the Android platform touches the delivered file: the join is MediaMuxer, the
 * voice is the project's own mixer, the effects bed is the app's own SFX engine, and the covers
 * and the teaser are cut from the film that was just written.
 */
internal object WolfStoryFilmAssembler {

    private const val TAG = "WolfStoryFilmAssembler"

    data class Result(
        val film: File,
        val frames: Long,
        val durationMs: Long,
        val hasAudio: Boolean,
        val report: File,
        val packFiles: List<File>,
        val teaserMillis: Long,
        val subjectCentreX: Double
    )

    fun assemble(
        context: Context,
        dir: File,
        plan: WolfStoryFilmPlan.Plan,
        segmentFiles: List<File>,
        output: File,
        narration: File?,
        publishToDownloads: Boolean = false,
        // R-10.10: the two versions of the film are the same film with two voices, so the TTS
        // pass keeps the plan's own length even when the device speaks the script faster. The
        // recorded narration is 90,096 ms for a 90 s plan and the device's voice is 71,060 ms;
        // cutting the picture to the voice there would hand the owner two different films to
        // compare, and the second one 19 s short.
        capToNarration: Boolean = true,
        onProgress: ((String) -> Unit)? = null
    ): Result {
        require(segmentFiles.isNotEmpty()) { "مفيش مقاطع مجمّعة" }
        segmentFiles.forEach { require(it.isFile && it.length() > 0L) { "المقطع ${it.name} مش موجود" } }
        val fps = plan.fps
        require(fps > 0) { "معدل الإطارات غير صالح" }

        onProgress?.invoke("تجميع الفيلم")
        if (output.exists()) output.delete()
        // R-1.3: the picture ends where the voice ends. The segments are rendered at the plan's
        // own lengths, so a narration shorter than the plan used to leave the film running in
        // silence after the last word (owner's review, 28/12: twenty seconds). The join stops at
        // the frame the narration's own length reaches.
        val narrationMs = narration?.takeIf { it.isFile }?.let { readDurationMs(it) } ?: 0L
        val limitFrames = if (narrationMs > 0L && capToNarration) {
            minOf(plan.totalFrames.toLong(), WolfFilmTiming.targetFrames(narrationMs, fps).toLong())
        } else {
            plan.totalFrames.toLong()
        }
        if (narrationMs > 0L) {
            android.util.Log.i(
                TAG,
                "R-1.3: narration ${narrationMs} ms, film cut at $limitFrames of " +
                    "${plan.totalFrames} frames"
            )
        }
        // The bed is built to the same length the join stops at, not to the plan's length: a
        // 246 s bed under a 90 s picture made the container 286 s long with the picture ending
        // three minutes early, which is what run 52696780536 wrote (video 2176 frames, audio
        // 6169) before the test caught the duration.
        val mixedAudio = if (narration != null && narration.isFile) {
            onProgress?.invoke("تجهيز الصوت")
            mixAudio(context, dir, plan, narration, limitFrames)
        } else {
            null
        }
        val writtenFrames = if (mixedAudio == null) {
            joinVideoOnly(dir, segmentFiles, fps, plan.totalFrames, output)
        } else {
            joinWithAudio(segmentFiles, mixedAudio, fps, output, limitFrames)
        }

        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(output.absolutePath)
        val durationMs = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val hasAudio = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        retriever.release()

        val report = File(dir, "assembly-report.txt")
        report.writeText(
            "segments: ${segmentFiles.size}\n" +
                "frames: $writtenFrames\n" +
                "narration: ${narrationMs}ms, limit: $limitFrames frames\n" +
                "expected frames: ${plan.totalFrames}\n" +
                "duration: ${durationMs}ms\n" +
                "fps: $fps\n" +
                "audio track: $hasAudio\n" +
                "output: ${output.absolutePath}\n",
            Charsets.UTF_8
        )

        onProgress?.invoke("حزمة النشر")
        val pack = buildPublishPack(context, dir, output, durationMs, publishToDownloads, plan)
        if (publishToDownloads) {
            publish(context, output)
            publish(context, report)
        }
        return Result(
            film = output,
            frames = writtenFrames,
            durationMs = durationMs,
            hasAudio = hasAudio,
            report = report,
            packFiles = pack.first,
            teaserMillis = pack.second,
            subjectCentreX = pack.third
        )
    }

    /** The narration's own length, in milliseconds, as the device measures the file it muxes. */
    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * The voice, the effects bed and the bus filter.
     *
     * The bed is written for the film's own length, one scene per segment, and the mixer takes
     * it through the SFX bus: 250 to 3000 Hz down by 7.5 dB, the 45 to 150 Hz band untouched,
     * and two and a half seconds of silence before the peak (items 7 and 11).
     */
    private fun mixAudio(
        context: Context,
        dir: File,
        plan: WolfStoryFilmPlan.Plan,
        narration: File,
        limitFrames: Long
    ): File {
        val effectsBed = File(dir, "sfx-bed.m4a")
        runCatching {
            WolfSoundFxEngine.renderAac(
                // The bed is designed from what each scene says, not from its place id: the
                // classifier reads words (a door, footsteps, fear) and a place id carries none
                // of them, so every film used to get the same bare wind. A plan with one
                // paragraph per scene hands the paragraph to its scene.
                scenes = plan.segments.map { segment ->
                    plan.storyParagraphs.getOrNull(segment.scene - 1)
                        ?: segment.spec.locationId.takeIf { it.isNotBlank() }
                        ?: segment.spec.environmentFamily
                },
                durationSeconds = (limitFrames / plan.fps).toInt().coerceAtLeast(1),
                output = effectsBed,
                sceneFrameCounts = plan.segments.map { it.frames },
                framesPerSecond = plan.fps,
                // R-10.22: the words make their own sounds. The cues are the ones that draw the
                // text, so a line cannot type in the ear a second after it types on screen.
                textCueSounds = WolfTextCueSfx.planFilm(
                    cuesPerSegment = plan.segments.map { it.spec.textCues },
                    framesPerSegment = plan.segments.map { it.frames },
                    fps = plan.fps
                )
            )
        }.onFailure {
            android.util.Log.w("WolfStoryAssembly", "the effects bed failed; the film keeps its voice", it)
        }
        val mixed = File(dir, "assembly-audio.m4a")
        if (mixed.exists()) mixed.delete()
        WolfAudioMixer.mix(
            context = context,
            narrationUri = Uri.fromFile(narration),
            effectsFile = effectsBed.takeIf { it.isFile && it.length() > 0L },
            outputFile = mixed,
            maxDurationUs = limitFrames * 1_000_000L / plan.fps,
            // The bed is the room, not a background hum: at the mixer's old 0.30 the effects
            // measured -47 dB in the gaps between lines, which is inaudible on a phone. The
            // mixer still ducks it by 7.5 dB under the voice, so it stays out of the narration's
            // way while being present whenever the narrator is not speaking.
            effectsGain = 0.62
        )
        check(mixed.isFile && mixed.length() > 0L) { "المازج ما طلّعش صوت" }
        return mixed
    }

    /** One video track from every segment, plus the mixed audio track. */
    private fun joinWithAudio(
        segmentFiles: List<File>,
        mixedAudio: File,
        fps: Int,
        output: File,
        limitFrames: Long = Long.MAX_VALUE
    ): Long {
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var writtenFrames = 0L
        val audioExtractor = MediaExtractor()
        audioExtractor.setDataSource(mixedAudio.absolutePath)
        val audioInputTrack = firstTrack(audioExtractor, "audio/")
            ?: error("الصوت الممزوج مفيهوش مسار صوت")
        audioExtractor.selectTrack(audioInputTrack)
        try {
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(segmentFiles.first().absolutePath)
            val firstVideoTrack = firstTrack(firstExtractor, "video/")
                ?: error("${segmentFiles.first().name} مفيهوش مسار فيديو")
            val videoFormat = firstExtractor.getTrackFormat(firstVideoTrack)
            firstExtractor.release()
            val videoTrack = muxer.addTrack(videoFormat)
            val audioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioInputTrack))
            muxer.start()

            var startUs = 0L
            segments@ for (file in segmentFiles) {
                if (writtenFrames >= limitFrames) break@segments
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)
                val track = firstTrack(extractor, "video/") ?: error("${file.name} مفيهوش مسار فيديو")
                extractor.selectTrack(track)
                var lastUs = startUs
                while (true) {
                    if (writtenFrames >= limitFrames) break
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = startUs + extractor.sampleTime
                    info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(videoTrack, buffer, info)
                    lastUs = info.presentationTimeUs
                    writtenFrames++
                    extractor.advance()
                }
                // The next segment starts one frame after this one's last sample, so the join
                // never repeats or drops a frame.
                startUs = lastUs + 1_000_000L / fps
                extractor.release()
                if (writtenFrames >= limitFrames) break@segments
            }

            var audioSamples = 0L
            while (true) {
                buffer.clear()
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = audioExtractor.sampleTime
                info.flags = if (audioExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(audioTrack, buffer, info)
                audioSamples++
                audioExtractor.advance()
            }
            check(audioSamples > 0L) { "مفيش عينات صوت اتكتبت" }
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            audioExtractor.release()
        }
        return writtenFrames
    }

    /**
     * The pictures joined, then the app's own silent AAC track on the result.
     *
     * A plan without narration has no voice to mux; the delivered file still carries both
     * tracks, exactly as R-11.1 asks.
     */
    private fun joinVideoOnly(
        dir: File,
        segmentFiles: List<File>,
        fps: Int,
        totalFrames: Int,
        output: File
    ): Long {
        val videoOnly = File(dir, "sequence-video-only.mp4")
        if (videoOnly.exists()) videoOnly.delete()
        val muxer = MediaMuxer(videoOnly.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var writtenFrames = 0L
        try {
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(segmentFiles.first().absolutePath)
            val firstTrack = firstTrack(firstExtractor, "video/")
                ?: error("${segmentFiles.first().name} مفيهوش مسار فيديو")
            val videoFormat = firstExtractor.getTrackFormat(firstTrack)
            firstExtractor.release()
            val videoTrack = muxer.addTrack(videoFormat)
            muxer.start()
            var startUs = 0L
            for (file in segmentFiles) {
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)
                val track = firstTrack(extractor, "video/") ?: error("${file.name} مفيهوش مسار فيديو")
                extractor.selectTrack(track)
                var lastUs = startUs
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = startUs + extractor.sampleTime
                    info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(videoTrack, buffer, info)
                    lastUs = info.presentationTimeUs
                    writtenFrames++
                    extractor.advance()
                }
                startUs = lastUs + 1_000_000L / fps
                extractor.release()
            }
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        val expectedMs = (totalFrames * 1000L / fps).toInt()
        WolfSilentAudioTrack.addSilence(videoOnly, output, expectedMs)
        videoOnly.delete()
        return writtenFrames
    }

    /**
     * The publish pack (items 10, 12 and 16): two covers, a 15-second teaser and the text.
     *
     * It is built from the film that was just written, so the pack and the film can never
     * disagree, and the teaser is a stream copy - no frame of the film is re-rendered.
     */
    private fun buildPublishPack(
        context: Context,
        dir: File,
        film: File,
        durationMs: Long,
        publishFiles: Boolean,
        plan: WolfStoryFilmPlan.Plan
    ): Triple<List<File>, Long, Double> {
        // The peak is where the film is tensest, which is the last quarter of it: the grade's
        // own peak window starts at 72%, so the teaser starts there and the covers are taken
        // from inside it.
        val peakMillis = (durationMs * 0.72).toLong().coerceAtLeast(0L)
        val coverMillis = (peakMillis + 1500L).coerceAtMost(durationMs - 1000L)
        val coverFrame = WolfPublishPack.frameAt(film, coverMillis)
            ?: WolfPublishPack.frameAt(film, peakMillis)
        if (coverFrame == null) return Triple(emptyList(), 0L, 0.0)
        val frameWidth = coverFrame.width
        val landscape = WolfPublishPack.landscapeCover(coverFrame)
        File(dir, "cover_landscape.png").outputStream().use { out ->
            landscape.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        if (landscape !== coverFrame) landscape.recycle()
        val subject = WolfPublishPack.subjectCentreFraction(coverFrame)
        // The vertical cover has to hold the line the film burned in. The peak frame's own line
        // runs to about 990 px against a 608 px window, so the window alone cannot fix it: the
        // cover is cut from the nearest frame whose line fits, and the pack text records which
        // frame that was, where the line sat and where the window went.
        val verticalPick = WolfPublishPack.verticalPick(film, coverFrame, coverMillis, durationMs)
        val verticalLeft = verticalPick?.windowLeft
            ?: WolfPublishPack.verticalWindowLeft(subject, null, frameWidth)
            ?: 0
        val verticalSource = verticalPick?.frame ?: coverFrame
        val vertical = WolfPublishPack.verticalCover(verticalSource, verticalLeft)
        File(dir, "cover_vertical.png").outputStream().use { out ->
            vertical.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        vertical.recycle()
        if (verticalSource !== coverFrame) verticalSource.recycle()
        coverFrame.recycle()
        val verticalScale = WolfPublishPack.VERTICAL_COVER_WIDTH.toDouble() / WolfPublishPack.VERTICAL_WINDOW_WIDTH
        val verticalCoverDetail = if (verticalPick == null) {
            "القصّ: نافذة %dx%d من x %d، مكبّرة x%.3f — مفيش سطر ترجمة داخل الكادر"
                .format(
                    WolfPublishPack.VERTICAL_WINDOW_WIDTH,
                    WolfPublishPack.VERTICAL_WINDOW_HEIGHT,
                    verticalLeft,
                    verticalScale
                )
        } else {
            val spanLeft = verticalPick.span?.left ?: -1
            val spanRight = verticalPick.span?.right ?: -1
            val windowRight = verticalPick.windowLeft + WolfPublishPack.VERTICAL_WINDOW_WIDTH - 1
            val leftMargin = ((spanLeft - verticalPick.windowLeft) * verticalScale).roundToInt()
            val rightMargin = ((windowRight - spanRight) * verticalScale).roundToInt()
            val windowCentre = (verticalPick.windowLeft + windowRight) / 2.0
            val subjectX = (subject * frameWidth).toInt()
            "القصّ: نافذة %dx%d من x %d إلى x %d، مكبّرة x%.3f\n".format(
                WolfPublishPack.VERTICAL_WINDOW_WIDTH,
                WolfPublishPack.VERTICAL_WINDOW_HEIGHT,
                verticalPick.windowLeft,
                windowRight,
                verticalScale
            ) +
                "سطر الترجمة: x %d..%d (%d بكسل)، كامل جوّه الكادر بهامش %d بكسل شمال و%d بكسل يمين\n"
                    .format(spanLeft, spanRight, verticalPick.span?.width ?: 0, leftMargin, rightMargin) +
                "مركز الكيان: x %d — النافذة متزحزحة %d بكسل يمينه عشان السطر يدخل كامل"
                    .format(subjectX, (windowCentre - subjectX).roundToInt())
        }
        val verticalNote = if (verticalPick == null) {
            "vertical cover: no frame within %.1f s of the peak carries a line that fits the window; window on the subject at x %d"
                .format(
                    WolfPublishPack.VERTICAL_SCAN_STEPS * WolfPublishPack.VERTICAL_SCAN_STEP_MILLIS / 1000.0,
                    verticalLeft
                )
        } else {
            "vertical cover: frame at %d ms, line x %d..%d (%d px), window left %d, subject centre x %d%s"
                .format(
                    verticalPick.millis,
                    verticalPick.span?.left ?: -1,
                    verticalPick.span?.right ?: -1,
                    verticalPick.span?.width ?: 0,
                    verticalPick.windowLeft,
                    (subject * frameWidth).toInt(),
                    if (verticalPick.movedForLine) ", moved off the peak for the line" else ""
                )
        }
        Log.i("WolfStoryFilmAssembler", verticalNote)
        val teaser = File(dir, "teaser_15s.mp4")
        if (teaser.exists()) teaser.delete()
        val teaserMillis = WolfPublishPack.teaser(film, teaser, peakMillis)
        val coverFrameIndex = (coverMillis * plan.fps / 1000L).toInt()
        var coverSegment: WolfStoryFilmPlan.Segment? = null
        var framesBefore = 0
        for (segment in plan.segments) {
            if (coverFrameIndex < framesBefore + segment.frames) {
                coverSegment = segment
                break
            }
            framesBefore += segment.frames
        }
        val coverPlace = coverSegment?.spec?.locationId.orEmpty()
        val coverPlaceName = runCatching {
            val json = context.assets.open("story/places.json").use { it.readBytes().toString(Charsets.UTF_8) }
            WolfPlaceCatalogReader.parse(json).byId(coverPlace)?.displayName ?: ""
        }.getOrDefault("")
        val coverPlaceLine = if (coverPlaceName.isBlank()) {
            "المقطع ${coverSegment?.index ?: -1} — $coverPlace"
        } else {
            "«$coverPlaceName» ($coverPlace، المقطع ${coverSegment?.index ?: -1})"
        }
        File(dir, "publish_pack.txt").writeText(
            WolfPublishPack.packText(
                title = "اللي واقف في آخر الطريق",
                durationSeconds = (durationMs / 1000L).toInt(),
                coverPlace = coverPlaceLine,
                horrorType = "رعب الكيان",
                verticalCover = verticalCoverDetail
            ) + "\nsubject centre X: %.3f\nteaser: %d ms from %d ms\n%s\n".format(
                subject, teaserMillis, peakMillis, verticalNote
            ),
            Charsets.UTF_8
        )
        val files = listOf(
            File(dir, "cover_landscape.png"),
            File(dir, "cover_vertical.png"),
            teaser,
            File(dir, "publish_pack.txt")
        )
        if (publishFiles) files.forEach { publish(context, it) }
        return Triple(files, teaserMillis, subject.toDouble())
    }

    /** Connected tests uninstall the app when the run ends, so the CI pulls files from here. */
    /**
     * Puts one finished file where a person - and the CI job that collects the evidence - can
     * reach it.
     *
     * The app's external files directory is gone by the time `connectedDebugAndroidTest`
     * returns: Gradle uninstalls the package it tested, and the uninstall takes that directory
     * with it. Run 52665578091's own film only survived because the publish step had already
     * copied it to Downloads, and the TTS film - assembled with `publishToDownloads = false` so
     * its pack cannot overwrite the recorded-voice pack - was lost that way. The test publishes
     * that one file with this.
     */
    internal fun publishFilm(context: Context, file: File) = publish(context, file)

    private fun publish(context: Context, file: File) {
        if (!file.exists() || file.length() == 0L) return
        // MediaStore.Downloads arrived in API 29 and the app's minSdk is 26, so an older device
        // takes the file into the app's own external Downloads directory instead of reaching a
        // column that is not there. Without this the publish step is a NewApi lint error and a
        // crash on Android 8 and 9.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching {
                val target = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                    "WolfStory"
                )
                target.mkdirs()
                file.copyTo(File(target, file.name), overwrite = true)
            }
            return
        }
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(
                    MediaStore.MediaColumns.MIME_TYPE,
                    when (file.extension.lowercase()) {
                        "mp4" -> "video/mp4"
                        "png" -> "image/png"
                        // Without this the device stores the spoken script as .wav.txt, and the
                        // job that collects it looks for narration-tts.wav.
                        "wav" -> "audio/wav"
                        else -> "text/plain"
                    }
                )
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfStory")
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: return
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                file.inputStream().use { it.copyTo(stream) }
            }
        } catch (_: Exception) {
        }
    }

    private fun firstTrack(extractor: MediaExtractor, mimePrefix: String): Int? =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(mimePrefix) == true
        }
}
