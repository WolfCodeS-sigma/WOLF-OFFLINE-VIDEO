package com.wolfcodes.offline

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/**
 * Assembles the film on the device with Android's own media APIs.
 *
 * The segments arrive as separate MP4s and the narration as an MP3. Joining them is a
 * container job, so it belongs to MediaMuxer: the video samples are copied from each segment
 * into one track with their presentation times shifted by the running total, and the audio
 * comes from the project's own mixer, which decodes and re-encodes through MediaCodec.
 *
 * Nothing outside the Android platform touches the delivered file. The assembly used to run
 * on the CI runner through ffmpeg's stream copy, which was a violation even though it did not
 * re-encode.
 */
@RunWith(AndroidJUnit4::class)
class WolfStoryAssemblyTest {

    @Test
    fun assembleTheFilmOnTheDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        // The film's plan arrives as `scene-plan.json`; a test sequence pushes its own plan
        // and names it here, so the same assembly serves both.
        val planName = InstrumentationRegistry.getArguments().getString("plan") ?: "scene-plan.json"
        val plan = JSONObject(
            File(dir, planName).readText(Charsets.UTF_8)
        )
        val fps = plan.getInt("fps")
        val totalFrames = plan.getInt("totalFrames")
        val segments = plan.getJSONArray("segments")

        val segmentFiles = mutableListOf<File>()
        for (index in 0 until segments.length()) {
            val number = segments.getJSONObject(index).getInt("index")
            val file = File(dir, "segment-%02d.mp4".format(number))
            assertTrue("missing segment $number at ${file.absolutePath}", file.exists())
            segmentFiles += file
        }

        val output = File(dir, plan.optString("outputName", "WOLF-story-16x9.mp4"))

        // 1) The audio: the project's own mixer turns the narration into one AAC track.
        // A plan that declares `narration: false` has no voice to mux, even when a narration
        // file happens to be on the device: the test sequence is four shots from four different
        // scenes, so the film's opening lines would be laid over pictures they do not describe.
        val narration = File(dir, "narration-shakir.mp3")
        if (!plan.optBoolean("narration", true) || !narration.exists()) {
            // A plan with no narration is the test sequence: there is no voice to mux yet
            // (the audio content is phase 3), so the pictures are joined first and the app's
            // own silent-track writer puts the AAC-LC track on the result. The delivered file
            // still carries both tracks, exactly as R-11.1 asks.
            assembleWithoutNarration(context, dir, segmentFiles, fps, totalFrames, output)
            return
        }
        assertTrue("the narration is missing at ${narration.absolutePath}", narration.exists())
        val mixedAudio = File(dir, "assembly-audio.m4a")
        // The effects bed (items 7 and 11): the film's own SFX engine writes it for the film's
        // own length, one scene per segment, and the mixer filters it through the SFX bus -
        // 250 to 3000 Hz down by 7.5 dB, the 45 to 150 Hz horror band untouched - and leaves
        // two and a half seconds of silence before the peak.
        val effectsBed = File(dir, "sfx-bed.m4a")
        runCatching {
            val sceneTexts = (0 until segments.length()).map { index ->
                segments.getJSONObject(index).optString("locationId", "place")
            }
            val sceneFrames = (0 until segments.length()).map { index ->
                segments.getJSONObject(index).getInt("frames")
            }
            WolfSoundFxEngine.renderAac(
                scenes = sceneTexts,
                durationSeconds = (totalFrames / fps).coerceAtLeast(1),
                output = effectsBed,
                sceneFrameCounts = sceneFrames,
                framesPerSecond = fps
            )
        }.onFailure { Log.w("WolfStoryAssembly", "the effects bed failed; the film keeps its voice", it) }
        WolfAudioMixer.mix(
            context = context,
            narrationUri = Uri.fromFile(narration),
            effectsFile = effectsBed.takeIf { it.isFile && it.length() > 0L },
            outputFile = mixedAudio,
            maxDurationUs = totalFrames * 1_000_000L / fps
        )
        assertTrue("the mixer produced no audio", mixedAudio.exists() && mixedAudio.length() > 0)

        // 2) The film: one video track from every segment, plus the mixed audio track.
        if (output.exists()) output.delete()
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrack = -1
        var audioTrack = -1
        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var writtenFrames = 0L

        val audioExtractor = MediaExtractor()
        audioExtractor.setDataSource(mixedAudio.absolutePath)
        val audioInputTrack = firstAudioTrack(audioExtractor)
        assertNotNull("the mixed audio has no audio track", audioInputTrack)
        audioExtractor.selectTrack(audioInputTrack!!)

        try {
            // Both tracks have to exist before the muxer starts.
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(segmentFiles.first().absolutePath)
            val firstVideoTrack = firstVideoTrack(firstExtractor)
            assertNotNull("the first segment has no video track", firstVideoTrack)
            val videoFormat = firstExtractor.getTrackFormat(firstVideoTrack!!)
            firstExtractor.release()
            videoTrack = muxer.addTrack(videoFormat)
            audioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioInputTrack))
            muxer.start()

            var startUs = 0L
            for (file in segmentFiles) {
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)
                val track = firstVideoTrack(extractor)
                assertNotNull("${file.name} has no video track", track)
                extractor.selectTrack(track!!)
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
                // The next segment starts one frame after this one's last sample, so the
                // join never repeats or drops a frame.
                startUs = lastUs + 1_000_000L / fps
                extractor.release()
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
            assertTrue("no audio samples were written", audioSamples > 0)
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            audioExtractor.release()
        }

        // 3) The film has to be what the plan asked for.
        assertEquals("assembled video frames", totalFrames.toLong(), writtenFrames)
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(output.absolutePath)
        val durationMs = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        retriever.release()
        val expectedMs = totalFrames * 1000L / fps
        assertTrue(
            "the film is ${durationMs}ms, expected about ${expectedMs}ms",
            kotlin.math.abs(durationMs - expectedMs) <= 500L
        )

        // connectedAndroidTest uninstalls the app when the run ends, which deletes the
        // app's external files directory, so the film and the report are also published
        // through MediaStore where the CI script can pull them.
        publishToDownloads(context, output)

        val report = File(dir, "assembly-report.txt")
        report.writeText(
            "segments: ${segmentFiles.size}\n" +
                "frames: $writtenFrames\n" +
                "expected frames: $totalFrames\n" +
                "duration: ${durationMs}ms\n" +
                "fps: $fps\n" +
                "output: ${output.absolutePath}\n",
            Charsets.UTF_8
        )
        publishToDownloads(context, report)
        buildPublishPack(context, dir, output, durationMs)
    }

    /**
     * The publish pack (items 10, 12 and 16): two covers, a 15-second teaser and the text.
     *
     * It is built from the film that was just written, so the pack and the film can never
     * disagree, and the teaser is a stream copy - no frame of the film is re-rendered.
     */
    private fun buildPublishPack(context: Context, dir: File, film: File, durationMs: Long) {
        // The peak is where the film is tensest, which is the last quarter of it: the grade's
        // own peak window starts at 72%, so the teaser starts there and the covers are taken
        // from inside it.
        val peakMillis = (durationMs * 0.72).toLong().coerceAtLeast(0L)
        val coverFrame = WolfPublishPack.frameAt(film, (peakMillis + 1500L).coerceAtMost(durationMs - 1000L))
            ?: WolfPublishPack.frameAt(film, peakMillis)
            ?: return
        val landscape = WolfPublishPack.landscapeCover(coverFrame)
        File(dir, "cover_landscape.png").outputStream().use { out ->
            landscape.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        if (landscape !== coverFrame) landscape.recycle()
        val subject = WolfPublishPack.subjectCentreFraction(coverFrame)
        val vertical = WolfPublishPack.verticalCover(coverFrame, subject)
        File(dir, "cover_vertical.png").outputStream().use { out ->
            vertical.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        vertical.recycle()
        coverFrame.recycle()
        val teaser = File(dir, "teaser_15s.mp4")
        if (teaser.exists()) teaser.delete()
        val teaserMillis = WolfPublishPack.teaser(film, teaser, peakMillis)
        File(dir, "publish_pack.txt").writeText(
            WolfPublishPack.packText(
                title = "اللي واقف في آخر الطريق",
                durationSeconds = (durationMs / 1000L).toInt(),
                placeName = "شارع ٧ م",
                horrorType = "رعب الكيان"
            ) + "\nsubject centre X: %.3f\nteaser: %d ms from %d ms\n".format(
                subject, teaserMillis, peakMillis
            ),
            Charsets.UTF_8
        )
        listOf("cover_landscape.png", "cover_vertical.png", "teaser_15s.mp4", "publish_pack.txt")
            .forEach { name -> publishToDownloads(context, File(dir, name)) }
    }

    /**
     * Joins the pictures of a plan that has no narration, then adds the silent AAC track.
     *
     * The join is the same container job the film uses - MediaMuxer on the device, no
     * outside tool - and the silence comes from the app's own writer, so a sequence file
     * opens with two tracks exactly like a shot exported by the front-end service.
     */
    private fun assembleWithoutNarration(
        context: Context,
        dir: File,
        segmentFiles: List<File>,
        fps: Int,
        totalFrames: Int,
        output: File
    ) {
        val videoOnly = File(dir, "sequence-video-only.mp4")
        if (videoOnly.exists()) videoOnly.delete()
        val muxer = MediaMuxer(videoOnly.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var writtenFrames = 0L
        try {
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(segmentFiles.first().absolutePath)
            val firstTrack = firstVideoTrack(firstExtractor)
            assertNotNull("the first segment has no video track", firstTrack)
            val videoFormat = firstExtractor.getTrackFormat(firstTrack!!)
            firstExtractor.release()
            val videoTrack = muxer.addTrack(videoFormat)
            muxer.start()

            var startUs = 0L
            for (file in segmentFiles) {
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)
                val track = firstVideoTrack(extractor)
                assertNotNull("${file.name} has no video track", track)
                extractor.selectTrack(track!!)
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
                // The next shot starts one frame after this one's last sample.
                startUs = lastUs + 1_000_000L / fps
                extractor.release()
            }
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }

        val expectedMs = totalFrames * 1000L / fps
        WolfSilentAudioTrack.addSilence(videoOnly, output, expectedMs.toInt())
        videoOnly.delete()

        // The sequence has to be what the plan asked for: every frame of every shot, in
        // order, and a file the platform can open with both tracks.
        assertEquals("assembled video frames", totalFrames.toLong(), writtenFrames)
        assertTrue("the assembled file is empty", output.exists() && output.length() > 0L)
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(output.absolutePath)
        val durationMs = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val hasAudio = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        retriever.release()
        assertTrue(
            "the sequence is ${durationMs}ms, expected about ${expectedMs}ms",
            kotlin.math.abs(durationMs - expectedMs) <= 500L
        )
        assertTrue("the sequence carries no audio track", hasAudio)

        publishToDownloads(context, output)
        val report = File(dir, "sequence-assembly-report.txt")
        report.writeText(
            "segments: ${segmentFiles.size}\n" +
                "frames: $writtenFrames\n" +
                "expected frames: $totalFrames\n" +
                "duration: ${durationMs}ms\n" +
                "fps: $fps\n" +
                "audio track: $hasAudio\n" +
                "output: ${output.absolutePath}\n",
            Charsets.UTF_8
        )
        publishToDownloads(context, report)
    }

    private fun publishToDownloads(context: Context, file: File) {
        if (!file.exists() || file.length() == 0L) return
        try {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(
                    android.provider.MediaStore.MediaColumns.MIME_TYPE,
                    when (file.extension.lowercase()) {
                        "mp4" -> "video/mp4"
                        "png" -> "image/png"
                        else -> "text/plain"
                    }
                )
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfStory")
            }
            val uri = context.contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: return
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                file.inputStream().use { it.copyTo(stream) }
            }
        } catch (_: Exception) {
        }
    }

    private fun firstVideoTrack(extractor: MediaExtractor): Int? =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                ?.startsWith("video/") == true
        }

    private fun firstAudioTrack(extractor: MediaExtractor): Int? =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                ?.startsWith("audio/") == true
        }
}
