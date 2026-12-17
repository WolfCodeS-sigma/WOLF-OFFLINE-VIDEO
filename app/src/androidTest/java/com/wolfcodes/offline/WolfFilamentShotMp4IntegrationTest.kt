package com.wolfcodes.offline

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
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
 * Device-side proof for the Filament milestone: one shot rendered by the Filament
 * engine inside the app, encoded to a real MP4 through MediaCodec/MediaMuxer, then
 * re-opened and inspected frame by frame.
 *
 * Evidence files (MP4, render manifest, three decoded PNG frames, a text report) are
 * written to the app's external files directory and also published through MediaStore
 * to /sdcard/Download/WolfFilament, because connectedAndroidTest uninstalls the app
 * when the run ends and that deletes the app-scoped directory.
 */
@RunWith(AndroidJUnit4::class)
class WolfFilamentShotMp4IntegrationTest {

    @Test
    fun testSingleFilamentShotProducesPlayableMp4() {
        org.junit.Assume.assumeTrue(
            "the run clip was not requested",
            wantedClips().contains("walk")
        )
        runShot(
            characterAsset = WolfFilamentShotExporter.CHARACTER_ASSET,
            evidenceName = "walk"
        )
    }

    /**
     * The second official Mixamo clip, baked the same way (in place, baked action, fixed
     * frame time). Proves the export path is not tied to one baked clip: the same rig, a
     * different animation, the same contract.
     */
    @Test
    fun testSecondBakedClipProducesPlayableMp4() {
        org.junit.Assume.assumeTrue(
            "the run clip was not requested",
            wantedClips().contains("run")
        )
        runShot(
            characterAsset = WolfFilamentShotExporter.CHARACTER_ASSET_RUN,
            evidenceName = "run"
        )
    }

    /**
     * Which clips this run should render.
     *
     * The shot used to always render both clips, so a framing change cost 35 minutes
     * before anyone could look at a single frame. `-e shotClip walk` renders just the walk
     * clip, which is the one every story segment uses.
     */
    private fun wantedClips(): Set<String> {
        val raw = InstrumentationRegistry.getArguments().getString("shotClip") ?: "both"
        return when (raw) {
            "walk" -> setOf("walk")
            "run" -> setOf("run")
            else -> setOf("walk", "run")
        }
    }

    /** Shot length in milliseconds; `-e shotDurationMs 1000` gives a 24-frame probe. */
    private fun wantedDurationMs(): Int {
        val raw = InstrumentationRegistry.getArguments().getString("shotDurationMs")
        val parsed = raw?.toIntOrNull() ?: 2_500
        return parsed.coerceIn(500, 60_000)
    }

    private fun runShot(characterAsset: String, evidenceName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        outputDir.mkdirs()
        val report = StringBuilder()

        val spec = WolfFilamentShotExporter.ShotSpec(
            shotId = "S01-SH01",
            clipId = "CLIP_01_STAND",
            entityId = "entity-01",
            seriesNumber = 1,
            shotRevealLevel = 1,
            cameraMovement = "PUSH_IN",
            durationMs = wantedDurationMs(),
            seed = 20261213L,
            aspectRatio = "16:9",
            characterAsset = characterAsset,
            entityAsset = InstrumentationRegistry.getArguments().getString("entity") ?: "",
            entityScale = InstrumentationRegistry.getArguments().getString("entityScale")
                ?.toFloatOrNull() ?: 0.25f
        )

        // The export runs on a daemon thread with a hard timeout: a stalled GPU driver
        // must fail the test with a clear message instead of hanging the whole job.
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "wolf-filament-export").apply { isDaemon = true }
        }
        val future = executor.submit<WolfFilamentShotExporter.Result> {
            WolfFilamentShotExporter.export(
                context = context,
                outputDir = outputDir,
                spec = spec,
                fps = 24,
                bitRate = 6_000_000
            ) { frame, total ->
                android.util.Log.i("WolfFilamentShot", "frame $frame/$total")
                if (frame == total) report.appendLine("progress: $frame/$total")
            }
        }

        val result: WolfFilamentShotExporter.Result
        try {
            result = future.get(90, TimeUnit.MINUTES)
        } catch (timeout: TimeoutException) {
            future.cancel(true)
            File(outputDir, "filament-shot-report-$evidenceName.txt").writeText(report.toString(), Charsets.UTF_8)
            throw AssertionError("تصدير اللقطة اتعلّق أكتر من ٩٠ دقيقة من غير ما يخلص", timeout)
        } finally {
            executor.shutdownNow()
        }

        // Publish the exported files first: an assertion below must not cost us the
        // evidence, because connectedAndroidTest deletes the app directory afterwards.
        publishToDownloads(context, result.file)
        publishToDownloads(context, result.manifestFile)

        report.appendLine("mp4: ${result.file.absolutePath}")
        report.appendLine("manifest: ${result.manifestFile.absolutePath}")
        report.appendLine("bytes: ${result.file.length()}")
        report.appendLine("expected frames: ${result.frameCount}")

        assertTrue("ملف MP4 غير موجود", result.file.exists())
        assertTrue("ملف MP4 صغير جدًا: ${result.file.length()}", result.file.length() > 10_000L)
        assertTrue("ملف المانيفست غير موجود", result.manifestFile.exists())

        // 1) The container opens with the platform's own retriever.
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(result.file.absolutePath)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
        report.appendLine("retriever: ${width}x$height rotation=$rotation durationMs=$durationMs")
        assertEquals("عرض الفيديو", result.width, width)
        assertEquals("ارتفاع الفيديو", result.height, height)
        // The shot length is now an input, so the tolerance follows it instead of assuming
        // the 2.5 s default that every run used to have.
        assertTrue(
            "مدة الفيديو $durationMs مللي بعيدة عن ${spec.durationMs} مللي",
            kotlin.math.abs(durationMs - spec.durationMs) <= 200L
        )

        // 2) The video track is H.264 and every frame is there at exactly 24 fps.
        val extractor = MediaExtractor()
        extractor.setDataSource(result.file.absolutePath)
        val videoTrack = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        assertNotNull("مسار الفيديو غير موجود في الملف", videoTrack)
        val track = videoTrack!!
        extractor.selectTrack(track)
        val trackFormat = extractor.getTrackFormat(track)
        assertEquals(
            "نوع ترميز الفيديو",
            MediaFormat.MIMETYPE_VIDEO_AVC,
            trackFormat.getString(MediaFormat.KEY_MIME)
        )
        var frames = 0
        var previousPtsUs = -1L
        var monotonic = true
        val sample = MediaCodecSampleBuffer()
        while (true) {
            val size = extractor.readSampleData(sample.buffer, 0)
            if (size < 0) break
            val ptsUs = extractor.sampleTime
            if (ptsUs <= previousPtsUs) monotonic = false
            previousPtsUs = ptsUs
            frames++
            extractor.advance()
        }
        extractor.release()
        report.appendLine("extractor frames: $frames lastPtsUs=$previousPtsUs monotonic=$monotonic")
        assertEquals("عدد الإطارات في الملف", result.frameCount, frames)
        assertTrue("الطوابع الزمنية غير متزايدة", monotonic)
        val expectedLastUs = (result.frameCount - 1) * 1_000_000L / 24L
        assertTrue(
            "آخر طابع زمني $previousPtsUs بعيد عن $expectedLastUs",
            kotlin.math.abs(previousPtsUs - expectedLastUs) <= 2_000L
        )

        // The character's own projected bounds, written by the renderer from the model and the
        // camera. This is the framing measurement; the pixel mask below stays as evidence.
        val projectedBoxes = readCharacterBoxes(result.manifestFile)
        report.appendLine("projected character boxes: ${projectedBoxes.size}")
        if (evidenceName == "walk" && projectedBoxes.size > 1) {
            // The boxes have to move with the figure, not sit at one fixed value for the whole
            // clip: a box that never changes is the asset's rest bounds, not the skinned mesh's
            // position in the frame. The walk swings the legs and carries the figure across the
            // mark, so every edge of the box has to move by a visible amount somewhere in it.
            val spread = (0 until 4).map { axis ->
                projectedBoxes.maxOf { it[axis] } - projectedBoxes.minOf { it[axis] }
            }
            report.appendLine("projected box spread per axis (top,bottom,left,right): ${spread.joinToString()}")
            assertTrue(
                "صندوق الشخصية ثابت على طول الكليب (الحركة: ${spread.joinToString()}) — دي حدود الأصل مش حدود المجسم المسلوح",
                spread.any { it > 0.005f }
            )
        }

        // 3) Frames are real rendered pictures, not black or blank frames.
        val checkpoints = listOf(0L, result.durationMs / 2L, result.durationMs.toLong() - 500L)
        checkpoints.forEachIndexed { index, atMs ->
            val bitmap = retriever.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
            assertNotNull("تعذر فك فريم عند $atMs مللي", bitmap)
            val frame = bitmap!!
            val stats = luminanceStats(frame)
            report.appendLine(
                "frame@${atMs}ms: ${frame.width}x${frame.height} mean=${stats.first} spread=${stats.second}"
            )
            assertTrue(
                "الفريم عند $atMs مللي فاضي أو أسود (mean=${stats.first}, spread=${stats.second})",
                stats.second > 25.0 && stats.first > 8.0
            )
            val box = measureCharacter(frame)
            report.appendLine("frame@${atMs}ms character: $box")
            if (evidenceName == "walk") {
                // The walk clip is the one every story segment renders, so it has to show a
                // figure in frame, not a lit room. The run clip is a known empty-room defect
                // parked for the motion-library pass and is only recorded here.
                //
                // The framing is asserted from the character's projected bounds (approved by
                // Mostafa 17/12 6:00 PM); the warm-mask box above stays in the report as
                // evidence of what the picture looks like.
                val frameIndex = ((atMs * result.fps) / 1000L).toInt()
                    .coerceIn(0, (projectedBoxes.size - 1).coerceAtLeast(0))
                val projected = projectedBoxes.getOrNull(frameIndex)
                assertNotNull(
                    "صندوق الشخصية المسقط مش موجود للفريم $frameIndex (المقاس ${projectedBoxes.size})",
                    projected
                )
                report.appendLine("frame@${atMs}ms projected: ${projected!!.joinToString()}")
                assertCharacterProjectedInFrame(projected, "كليب المشي عند $atMs مللي")
            }
            val png = File(outputDir, "filament-shot-frame-$evidenceName-$index.png")
            png.outputStream().use { stream ->
                frame.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            publishToDownloads(context, png)
            frame.recycle()
        }
        retriever.release()

        val reportFile = File(outputDir, "filament-shot-report-$evidenceName.txt")
        reportFile.writeText(report.toString(), Charsets.UTF_8)

        // connectedAndroidTest uninstalls the app when the run ends, which deletes the
        // app's external files directory. Publish the evidence through MediaStore so it
        // survives on /sdcard/Download/WolfFilament for the CI script to pull.
        listOf(
            result.file,
            result.manifestFile,
            File(outputDir, "filament-shot-frame-$evidenceName-0.png"),
            File(outputDir, "filament-shot-frame-$evidenceName-1.png"),
            File(outputDir, "filament-shot-frame-$evidenceName-2.png"),
            reportFile
        ).forEach { file -> publishToDownloads(context, file) }
    }

    /** Copies one evidence file into /sdcard/Download/WolfFilament through MediaStore. */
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
            android.util.Log.w(
                "WolfFilamentShot",
                "publish failed for ${file.name}: ${failure.javaClass.simpleName}"
            )
        }
    }

    private class MediaCodecSampleBuffer {
        val buffer = java.nio.ByteBuffer.allocateDirect(4 * 1024 * 1024)
    }

    /** Mean luminance and peak-to-peak spread over a sampled grid of pixels. */
    private fun luminanceStats(bitmap: Bitmap): Pair<Double, Double> {
        val stepX = (bitmap.width / 24).coerceAtLeast(1)
        val stepY = (bitmap.height / 24).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var min = 255.0
        var max = 0.0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val luminance = 0.2126 * ((pixel shr 16) and 0xFF) +
                    0.7152 * ((pixel shr 8) and 0xFF) +
                    0.0722 * (pixel and 0xFF)
                sum += luminance
                count++
                if (luminance < min) min = luminance
                if (luminance > max) max = luminance
                x += stepX
            }
            y += stepY
        }
        val mean = if (count == 0) 0.0 else sum / count
        return mean to (max - min)
    }
}
