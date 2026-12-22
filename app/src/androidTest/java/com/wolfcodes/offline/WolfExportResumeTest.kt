package com.wolfcodes.offline

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/**
 * R-11.15 on the device: a run that stops early keeps the frames it finished, and the next run
 * of the same shot carries on from them instead of rendering from frame zero.
 *
 * The stop is the same one the app really performs: the service throws out of the progress
 * callback when the person cancels, so the first export here stops the same way. Nothing is
 * faked into the partial file: the frames it holds are frames the exporter rendered.
 */
@RunWith(AndroidJUnit4::class)
class WolfExportResumeTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aStoppedExportResumesFromTheFramesItKept() {
        val outputDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "")
        outputDir.mkdirs()
        val spec = WolfFilamentShotExporter.ShotSpec(
            shotId = SHOT_ID,
            clipId = "walk",
            entityId = "entity-01",
            seriesNumber = 3,
            shotRevealLevel = 1,
            cameraMovement = "push-in",
            durationMs = 1_000,
            seed = 0L,
            aspectRatio = "16:9",
            frames = FRAMES,
            locationId = WolfFilamentShotExporter.DEFAULT_LOCATION_ID,
            entityAsset = "",
            entityScale = 0.25f
        )
        val partial = WolfFilamentShotExporter.partialFile(context, spec.shotId, spec.aspectRatio)
        partial.delete()

        // First run: stopped by the progress callback after a few frames, exactly like a cancel.
        val stopAt = STOP_AT_FRAME
        val stopped = runCatching {
            WolfFilamentShotExporter.export(context, outputDir, spec, fps = FPS) { frame, _ ->
                if (frame >= stopAt) throw StopHere()
            }
        }
        assertTrue("the first export was expected to stop, and it did not", stopped.isFailure)
        val keptFrames = countVideoFrames(partial)
        assertTrue(
            "the stopped run kept no frames to resume from (partial frames = $keptFrames)",
            keptFrames >= stopAt - 1
        )
        assertTrue(
            "the stopped run kept every frame, so there is nothing to resume",
            keptFrames < FRAMES
        )

        // Second run: the same shot again, and it must not start at frame zero.
        var firstReportedFrame = -1
        val result = WolfFilamentShotExporter.export(context, outputDir, spec, fps = FPS) { frame, _ ->
            if (firstReportedFrame < 0) firstReportedFrame = frame
        }
        assertTrue(
            "the second run started at frame $firstReportedFrame although $keptFrames were kept",
            firstReportedFrame > keptFrames
        )
        assertEquals("the resumed shot is not the full frame count", FRAMES, countVideoFrames(result.file))
        assertTrue("the partial file was left behind after a finished shot", !partial.exists())

        val report = StringBuilder()
        report.appendLine("shot: ${spec.shotId} (${spec.frames} frames, $FPS fps)")
        report.appendLine("first run stopped after: $stopAt frames requested")
        report.appendLine("frames kept in the partial file: $keptFrames")
        report.appendLine("second run's first progress frame: $firstReportedFrame")
        report.appendLine("finished file: ${result.file.name} (${result.file.length()} bytes)")
        report.appendLine("frames in the finished file: ${countVideoFrames(result.file)}")
        val reportFile = File(outputDir, "export-resume-report.txt")
        reportFile.writeText(report.toString(), Charsets.UTF_8)
        publishToDownloads(result.file)
        publishToDownloads(reportFile)
    }

    /** How many video samples [file] holds, or 0 when it is missing or unreadable. */
    private fun countVideoFrames(file: File): Int {
        if (!file.exists() || file.length() == 0L) return 0
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: return 0
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocateDirect(1 shl 20)
            var frames = 0
            while (extractor.readSampleData(buffer, 0) >= 0) {
                frames++
                extractor.advance()
            }
            frames
        } catch (_: Exception) {
            0
        } finally {
            extractor.release()
        }
    }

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

    private class StopHere : RuntimeException("stopped the way the service stops an export")

    private companion object {
        const val SHOT_ID = "shot-resume-proof"
        const val FRAMES = 24
        const val FPS = 24
        const val STOP_AT_FRAME = 6
    }
}
