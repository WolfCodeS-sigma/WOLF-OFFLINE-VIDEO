package com.wolfcodes.offline

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteOrder

/**
 * Phase 1's proof, taken from the app itself and not from a test-only entry point.
 *
 * The test presses the app's own render button on the real MainActivity. That button starts
 * the foreground service, and the service runs the Filament export. Nothing in this test calls
 * the exporter: the file it checks is the one the app produced by itself, through the path a
 * person using the app would use (Mostafa, 17/12, 1:17 AM: the evidence is the final result
 * coming out of the actual app path).
 *
 * What is checked on that file: H.264 at 1920×1080, 48 samples at 24 fps, an AAC-LC 44.1 kHz
 * track (R-11.1), and that the audio content is silence until the audio phase fills it.
 */
@RunWith(AndroidJUnit4::class)
class WolfAppShotExportTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theAppRendersItsShotThroughItsOwnService() {
        val outputDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "")
        outputDir.mkdirs()
        val before = outputDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val button = findButton(activity.window.decorView as ViewGroup, BUTTON_TEXT)
                assertNotNull("the main screen has no «$BUTTON_TEXT» button", button)
                assertTrue("the render button is not clickable", button!!.isClickable)
                button.performClick()
            }
            val file = awaitRenderedFile(outputDir, before)
            verifyAndPublish(file)
        } finally {
            scenario.close()
        }
    }

    /** The button the app itself offers for this path, found by its own label. */
    private fun findButton(root: ViewGroup, text: String): View? {
        for (index in 0 until root.childCount) {
            val child = root.getChildAt(index)
            if (child is TextView && child.text?.toString() == text) return child
            if (child is ViewGroup) {
                val found = findButton(child, text)
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Waits for the shot the service writes.
     *
     * A file counts as finished when it carries both tracks: the video pass writes the file
     * first and the audio pass replaces it, so a file with a video track only is a shot still
     * being finished, not a result.
     */
    private fun awaitRenderedFile(outputDir: File, before: Set<String>): File {
        val deadline = System.currentTimeMillis() + RENDER_TIMEOUT_MS
        var lastSeen = ""
        while (System.currentTimeMillis() < deadline) {
            val candidate = outputDir.listFiles()
                ?.filter { it.name.startsWith("WOLF_") && it.name.endsWith(".mp4") }
                ?.filter { it.name !in before }
                ?.maxByOrNull { it.lastModified() }
            if (candidate != null && candidate.length() > 0L) {
                lastSeen = "${candidate.name} (${candidate.length()} bytes)"
                if (hasVideoAndAudio(candidate)) return candidate
            }
            Thread.sleep(2_000L)
        }
        throw AssertionError("the app did not finish a shot within ${RENDER_TIMEOUT_MS / 1000} s; last file: $lastSeen")
    }

    private fun hasVideoAndAudio(file: File): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val mimes = (0 until extractor.trackCount).mapNotNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
            }
            mimes.any { it.startsWith("video/") } && mimes.any { it.startsWith("audio/") }
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
    }

    private fun verifyAndPublish(file: File) {
        val report = StringBuilder()
        report.appendLine("app path: MainActivity «$BUTTON_TEXT» -> WolfFilamentExportService -> Filament -> MediaCodec/MediaMuxer")
        report.appendLine("file: ${file.name}")
        report.appendLine("bytes: ${file.length()}")

        val extractor = MediaExtractor()
        val info = MediaCodec.BufferInfo()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrack = -1
            var audioTrack = -1
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = index
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = index
                report.appendLine("track $index: ${describe(format)}")
            }
            assertTrue("the shot has no video track", videoTrack >= 0)
            assertTrue("the shot has no audio track (R-11.1)", audioTrack >= 0)

            val videoFormat = extractor.getTrackFormat(videoTrack)
            val audioFormat = extractor.getTrackFormat(audioTrack)
            val width = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val height = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            assertEquals("the shot is not 1920x1080 (R-11.3)", 1920, width)
            assertEquals("the shot is not 1920x1080 (R-11.3)", 1080, height)
            assertEquals(
                "the video track is not H.264",
                MediaFormat.MIMETYPE_VIDEO_AVC,
                videoFormat.getString(MediaFormat.KEY_MIME)
            )
            assertEquals(
                "the audio track is not AAC",
                MediaFormat.MIMETYPE_AUDIO_AAC,
                audioFormat.getString(MediaFormat.KEY_MIME)
            )
            assertEquals(
                "the audio track is not 44.1 kHz (R-11.1)",
                44_100,
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            )

            extractor.selectTrack(videoTrack)
            var frames = 0
            val buffer = java.nio.ByteBuffer.allocateDirect(1 shl 20)
            var lastSampleUs = 0L
            while (extractor.readSampleData(buffer, 0) >= 0) {
                lastSampleUs = extractor.sampleTime
                frames++
                extractor.advance()
            }
            val durationMs = (lastSampleUs + 1_000_000L / FPS) / 1000L
            report.appendLine("video frames: $frames")
            report.appendLine("last frame at: ${lastSampleUs / 1000} ms")
            report.appendLine("duration from samples: $durationMs ms")
            assertEquals("the shot does not have 48 frames", 48, frames)
            assertTrue(
                "the shot is not 24 fps (R-11.2): $frames frames in $durationMs ms",
                durationMs in 1_900L..2_100L
            )
        } finally {
            extractor.release()
        }

        val peak = peakAudioAmplitude(file)
        report.appendLine("audio peak amplitude: $peak")
        assertTrue(
            "the audio track is not silent before the audio phase: peak $peak",
            peak <= SILENCE_PEAK
        )

        val reportFile = File(file.parentFile, "app-shot-export-report.txt")
        reportFile.writeText(report.toString(), Charsets.UTF_8)
        publishToDownloads(file)
        publishToDownloads(reportFile)
        assertTrue("the shot file disappeared before it was published", file.exists())
    }

    /** Decodes the audio track and returns the largest absolute sample. */
    private fun peakAudioAmplitude(file: File): Int {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: return -1
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var peak = 0
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 4_000) {
                guard++
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex)!!
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)
                if (outputIndex >= 0) {
                    val output = codec.getOutputBuffer(outputIndex)
                    if (output != null && info.size > 1) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        val samples = ShortArray(info.size / 2)
                        output.order(ByteOrder.nativeOrder()).asShortBuffer().get(samples)
                        for (sample in samples) {
                            val magnitude = kotlin.math.abs(sample.toInt())
                            if (magnitude > peak) peak = magnitude
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
            return peak
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }
    }

    private fun describe(format: MediaFormat): String = buildString {
        append(format.getString(MediaFormat.KEY_MIME))
        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
            append(" ${format.getInteger(MediaFormat.KEY_WIDTH)}x${format.getInteger(MediaFormat.KEY_HEIGHT)}")
        }
        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            append(" ${format.getInteger(MediaFormat.KEY_SAMPLE_RATE)} Hz")
            append(" ${format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)} ch")
        }
        if (format.containsKey(MediaFormat.KEY_DURATION)) {
            append(" ${format.getLong(MediaFormat.KEY_DURATION) / 1000} ms")
        }
    }

    /** Copies one evidence file into /sdcard/Download/WolfFilament through MediaStore. */
    private fun publishToDownloads(file: File) {
        if (!file.exists() || file.length() == 0L) return
        runCatching {
            val mimeType = if (file.extension.equals("mp4", true)) "video/mp4" else "text/plain"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfFilament")
            }
            val uri = context.contentResolver
                .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                file.inputStream().use { input -> input.copyTo(stream) }
            }
        }
    }

    private companion object {
        const val BUTTON_TEXT = "رندر لقطة فلمنت إلى MP4"
        const val FPS = 24
        const val RENDER_TIMEOUT_MS = 12 * 60 * 1000L
        /** AAC silence is not bit-zero after encoding, so a few units of rounding are allowed. */
        const val SILENCE_PEAK = 8
    }
}
