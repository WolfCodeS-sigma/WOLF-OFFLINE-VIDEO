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
 * Device proof for item 9.5: every empty environment family renders a real MP4 through the
 * 2.5D path, from its licensed CC0 still, and one frame of each is pulled back out of the
 * file and published as an image.
 *
 * The frame is the evidence, not the code: a family that only has a path in a registry and an
 * enum in a renderer has not been drawn, and this test fails on a blank frame instead of
 * letting the report claim a family is closed.
 */
@RunWith(AndroidJUnit4::class)
class Wolf25DFamilyExportTest {

    /** One second per family is enough to prove the path draws; the film is the story's job. */
    private fun frames(): Int =
        (InstrumentationRegistry.getArguments().getString("familyFrames")?.toIntOrNull() ?: 24)
            .coerceIn(8, 240)

    @Test
    fun everyEmptyFamilyRendersAPlayableMp4WithAVisibleFrame() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        outputDir.mkdirs()
        val report = StringBuilder()
        val wanted = InstrumentationRegistry.getArguments().getString("family")
        val families = Wolf25DFamilyRenderer.FAMILIES.filter { wanted.isNullOrBlank() || it.id == wanted }
        assertTrue("مفيش عائلة مطلوبة", families.isNotEmpty())

        for (family in families) {
            val frameCount = frames()
            val executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "wolf-25d-${family.id}").apply { isDaemon = true }
            }
            val future = executor.submit<WolfFilamentShotExporter.Result> {
                Wolf25DFamilyExporter.export(
                    context = context,
                    outputDir = outputDir,
                    familyId = family.id,
                    frames = frameCount,
                    fps = 24
                )
            }
            val result = try {
                future.get(20, TimeUnit.MINUTES)
            } catch (timeout: TimeoutException) {
                future.cancel(true)
                throw AssertionError("تصدير عائلة ${family.id} اتعلّق", timeout)
            } finally {
                executor.shutdownNow()
            }

            publishToDownloads(context, result.file)
            publishToDownloads(context, result.manifestFile)
            report.appendLine("${family.id}: ${result.file.name} ${result.file.length()} bytes ${result.width}x${result.height}")

            assertTrue("ملف ${family.id} غير موجود", result.file.exists())
            assertTrue("ملف ${family.id} صغير جدًا: ${result.file.length()}", result.file.length() > 10_000L)

            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(result.file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            assertEquals("عرض ${family.id}", 1920, width)
            assertEquals("ارتفاع ${family.id}", 1080, height)

            // The frame comes out of the encoded file, so what is inspected is what ships.
            val frame = retriever.getFrameAtTime(
                frameCount * 1_000_000L / 2 / 24,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            )
            retriever.release()
            assertNotNull("مفيش إطار اتقرأ من ${family.id}", frame)
            val picture = frame!!
            val stats = luminanceStats(picture)
            report.appendLine("${family.id}: luma mean=${"%.1f".format(stats.first)} spread=${"%.1f".format(stats.second)}")
            val png = File(outputDir, "wolf-25d-frame-${family.id}.png")
            png.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            picture.recycle()
            publishToDownloads(context, png)

            assertTrue(
                "إطار ${family.id} فاضي (متوسط الإضاءة ${stats.first}، الفرق ${stats.second})",
                // A night-graded plate is dark on purpose, so the floor is only "not blank":
                // the frame has light in it and it is not one flat colour.
                stats.first > 2.0 && stats.second > 5.0
            )
        }

        val reportFile = File(outputDir, "wolf-25d-report.txt")
        reportFile.writeText(report.toString(), Charsets.UTF_8)
        publishToDownloads(context, reportFile)
    }

    /** Mean luminance and the spread across a grid of samples: a flat plate fails both. */
    private fun luminanceStats(bitmap: Bitmap): Pair<Double, Double> {
        val values = ArrayList<Double>()
        var sum = 0.0
        val stepX = (bitmap.width / 40).coerceAtLeast(1)
        val stepY = (bitmap.height / 24).coerceAtLeast(1)
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val luma = 0.2126 * ((pixel shr 16) and 0xFF) +
                    0.7152 * ((pixel shr 8) and 0xFF) +
                    0.0722 * (pixel and 0xFF)
                values.add(luma)
                sum += luma
                x += stepX
            }
            y += stepY
        }
        val mean = sum / values.size
        var variance = 0.0
        for (value in values) variance += (value - mean) * (value - mean)
        return mean to kotlin.math.sqrt(variance / values.size)
    }

    private fun publishToDownloads(context: Context, file: File) {
        if (!file.exists() || file.length() == 0L) return
        try {
            val mimeType = when (file.extension.lowercase()) {
                "mp4" -> "video/mp4"
                "png" -> "image/png"
                "json" -> "application/json"
                else -> "text/plain"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfFilament")
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: return
            context.contentResolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            }
        } catch (failure: Exception) {
            android.util.Log.w("Wolf25DFamily", "publish failed for ${file.name}: ${failure.message}")
        }
    }
}
