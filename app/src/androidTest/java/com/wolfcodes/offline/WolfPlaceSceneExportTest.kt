package com.wolfcodes.offline

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Device-side proof that one builder renders different places.
 *
 * The unit tests prove the room and the camera arithmetic; this renders two places for real
 * and checks the frames: a hall and a narrow corridor must produce visibly different rooms,
 * and the figure has to be in frame in both. Without this, "multi-location" would be a claim
 * about parameters rather than about pictures.
 */
@RunWith(AndroidJUnit4::class)
class WolfPlaceSceneExportTest {

    /** Eight frames is 0.33 s of film: enough to decode and compare, cheap to render. */
    private val probeFrames = 8

    private val places = listOf("place-04", "place-07")

    @Test
    fun twoPlacesRenderTwoDifferentRooms() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        outputDir.mkdirs()
        val report = StringBuilder()
        val frames = mutableMapOf<String, Bitmap>()

        for (place in places) {
            val result = render(context, place)
            report.appendLine("place: $place")
            report.appendLine("  frames: ${result.frameCount} bytes: ${result.file.length()}")
            assertTrue("$place produced no file", result.file.exists() && result.file.length() > 0)
            assertEquals("$place frame count", probeFrames, result.frameCount)

            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(result.file.absolutePath)
            val bitmap = retriever.getFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST
            )
            retriever.release()
            assertNotNull("$place: no frame could be decoded", bitmap)
            val frame = bitmap!!
            val box = measureCharacter(frame)
            report.appendLine("  frame@0ms: $box")
            // The frame itself is kept as evidence: a measurement can be argued with, a
            // picture cannot.
            val png = File(outputDir, "place-$place-frame.png")
            png.outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
            publishToDownloads(context, png)
            assertCharacterInFrame(box, place)
            frames[place] = frame
        }

        val first = frames[places[0]]!!
        val second = frames[places[1]]!!
        // The rooms must not look alike. Comparing two full 1080p bitmaps pixel by pixel
        // loaded both into memory and crashed the process, so the comparison runs on a
        // 64 x 36 signature: enough to tell two rooms apart, cheap enough to survive.
        val signatureA = signature(first)
        val signatureB = signature(second)
        var different = 0
        for (index in signatureA.indices) {
            val a = signatureA[index]
            val b = signatureB[index]
            val delta = kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
                kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
                kotlin.math.abs((a and 0xFF) - (b and 0xFF))
            if (delta > 30) different++
        }
        val changedFraction = different.toDouble() / signatureA.size
        report.appendLine("pixels differing between the two places: %.4f".format(changedFraction))
        assertTrue(
            "the two places render almost the same picture ($changedFraction of the signature differs)",
            changedFraction > 0.10
        )

        // And the narrow place must frame the figure tighter, which is the whole point of
        // solving the camera with the room.
        val hall = measureCharacter(first)
        val narrow = measureCharacter(second)
        report.appendLine("hall figure height: ${hall.height}")
        report.appendLine("narrow figure height: ${narrow.height}")
        assertTrue(
            "the narrow place did not frame the figure tighter " +
                "(hall ${hall.height}, narrow ${narrow.height})",
            narrow.height > hall.height
        )

        val reportFile = File(outputDir, "place-scene-report.txt")
        reportFile.writeText(report.toString(), Charsets.UTF_8)
        publishToDownloads(context, reportFile)
        frames.values.forEach { it.recycle() }
    }

    /** A small, downscaled copy of a frame, used to compare two rooms cheaply. */
    private fun signature(bitmap: Bitmap): IntArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, 64, 36, true)
        val pixels = IntArray(64 * 36)
        scaled.getPixels(pixels, 0, 64, 0, 0, 64, 36)
        scaled.recycle()
        return pixels
    }

    private fun render(context: Context, place: String): WolfFilamentShotExporter.Result {
        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        val spec = WolfFilamentShotExporter.ShotSpec(
            shotId = "PLACE-$place",
            clipId = "CLIP_01_STAND",
            entityId = "entity-01",
            seriesNumber = 1,
            shotRevealLevel = 1,
            cameraMovement = "PUSH_IN",
            durationMs = probeFrames * 1000 / 24,
            seed = 20261215L,
            aspectRatio = "16:9",
            characterAsset = WolfFilamentShotExporter.CHARACTER_ASSET,
            frames = probeFrames,
            locationId = place
        )
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "wolf-place-export-$place").apply { isDaemon = true }
        }
        return try {
            val future = executor.submit<WolfFilamentShotExporter.Result> {
                WolfFilamentShotExporter.export(context, outputDir, spec)
            }
            future.get(20, TimeUnit.MINUTES)
        } catch (timeout: TimeoutException) {
            throw AssertionError("$place: the export did not finish in 20 minutes", timeout)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun publishToDownloads(context: Context, file: File) {
        if (!file.exists() || file.length() == 0L) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (file.extension == "png") "image/png" else "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfFilament")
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
}
