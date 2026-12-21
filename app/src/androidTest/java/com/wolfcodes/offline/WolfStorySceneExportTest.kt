package com.wolfcodes.offline

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Renders one scene of the short story on the device and writes it as a segment the
 * assembly step can concatenate.
 *
 * The scene comes from `assets/story/scene-plan.json`, which is generated from the
 * narration: every scene's frame count adds up to the narration length at 24 frames per
 * second, so the assembled video is exactly as long as the voice and nothing is trimmed.
 * The scene index arrives as an instrumentation argument, which lets the CI matrix render
 * scenes in parallel instead of waiting on one job that would run for hours.
 */
@RunWith(AndroidJUnit4::class)
class WolfStorySceneExportTest {

    @Test
    fun exportStoryScene() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val sceneIndex = arguments.getString("scene")?.toIntOrNull() ?: 1
        // Which plan this run renders. The film reads `scene-plan.json`; a test sequence
        // reads its own plan, so one test drives both without a second render path.
        val planAsset = arguments.getString("plan") ?: "story/scene-plan.json"

        // The plan is read by the app's own reader, the same one MainActivity's run path uses,
        // so a segment rendered here and a segment rendered by the app are the same shot.
        val plan = WolfStoryFilmPlan.read(context, planAsset)
        val fps = plan.fps
        require(sceneIndex in 1..plan.segments.size) {
            "طلب مقطع $sceneIndex من خطة فيها ${plan.segments.size} مقطع"
        }
        val segment = plan.segments[sceneIndex - 1]
        val frames = segment.frames
        val spec = segment.spec

        val outputDir = context.getExternalFilesDir(null) ?: context.filesDir
        outputDir.mkdirs()

        // The export runs on a daemon thread with a hard timeout: a stalled GPU driver must
        // fail this scene with a clear message instead of hanging the whole matrix job.
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "wolf-story-scene").apply { isDaemon = true }
        }
        val future = executor.submit<WolfFilamentShotExporter.Result> {
            WolfFilamentShotExporter.export(context, outputDir, spec, fps = fps)
        }
        val result = try {
            future.get(90, TimeUnit.MINUTES)
        } catch (timeout: TimeoutException) {
            future.cancel(true)
            throw AssertionError("رندر المقطع $sceneIndex تجاوز ٩٠ دقيقة", timeout)
        } finally {
            executor.shutdownNow()
        }

        // The manifest carries the per-frame projected boxes and the matrices behind them, and
        // the framing gate reads it. connectedAndroidTest deletes the app's own directory when
        // the run ends, so it is published through MediaStore with the segment - the first
        // sequence run wrote it to the app directory and the gate found nothing to measure.
        val manifestFile = File(
            outputDir,
            result.file.name.removeSuffix(".mp4") + ".render_manifest.json"
        )
        publishToDownloads(context, manifestFile)

        val report = StringBuilder()
        report.appendLine("segment: $sceneIndex")
        report.appendLine("frames requested: $frames")
        report.appendLine("plan: $planAsset")
        report.appendLine("character asset: ${spec.characterAsset}")
        report.appendLine("location: ${spec.locationId}")
        report.appendLine(
            "entity: " + if (spec.entityAsset.isEmpty()) {
                "none"
            } else {
                "${spec.entityAsset} at scale ${spec.entityScale}, motion=${spec.entityMotion}, " +
                    "lateral=${spec.entityLateralMetres} m, depth=${spec.entityDepthMetres} m"
            }
        )
        // The lens and the framed figure height come from the place, so a segment that had
        // to widen its lens says so in the artifact instead of only in the log.
        val catalog = WolfPlaceCatalogReader.parse(
            context.assets.open("story/places.json").use { it.readBytes().toString(Charsets.UTF_8) }
        )
        val place = catalog.byId(spec.locationId) ?: error("المكان ${spec.locationId} مش في الكتالوج")
        report.appendLine("framing: " + WolfPlaceFraming.describe(place, 1.0))
        report.appendLine("mp4: ${result.file.absolutePath}")
        report.appendLine("bytes: ${result.file.length()}")
        report.appendLine("width: ${result.width} height: ${result.height}")
        report.appendLine("frameCount: ${result.frameCount}")
        report.appendLine("durationMs: ${result.durationMs}")

        assertEquals("عدد إطارات المقطع", frames, result.frameCount)
        assertTrue("حجم ملف المقطع", result.file.length() > 0)

        // Every scene has to be a real rendered picture, not an empty room or a black
        // segment: the run clip once shipped as sixty frames of bare floor and the file
        // alone looked healthy.
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(result.file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            assertTrue("مدة المقطع $durationMs مللي غير متوقعة", durationMs > 0L)
            // OPTION_CLOSEST_SYNC returns the nearest keyframe, which near the end of a
            // twelve-second segment can be a frame that is not the last picture at all: two
            // segments came back at mean 6.75 with an identical spread, a frame the render
            // never produced. OPTION_CLOSEST decodes to the requested instant instead.
            val checkpoints = listOf(0L, durationMs / 2L, (durationMs - 500L).coerceAtLeast(0L))
            checkpoints.forEach { atMs ->
                val bitmap = retriever.getFrameAtTime(
                    atMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST
                )
                requireNotNull(bitmap) { "تعذر فك فريم عند $atMs مللي" }
                val stats = luminanceStats(bitmap)
                report.appendLine(
                    "frame@${atMs}ms: mean=${stats.first} spread=${stats.second}"
                )
                // The floor mean is only a guard against a completely dead frame. It used
                // to be 8.0, which the end of the push-in failed: as the camera closes on
                // the figure less lit floor is in frame and the mean drops to ~6.8 while
                // the picture is perfectly good.
                assertTrue(
                    "فريم المقطع عند $atMs مللي فاضي أو أسود (mean=${stats.first}, spread=${stats.second})",
                    stats.second > 25.0 && stats.first > 3.0
                )
                // The warm mask is written down, not asserted on. It was the framing gate
                // here, and on the first sequence run it rejected three shots the camera had
                // framed at 0.447-0.720 of the frame: a figure in the approved dark garment
                // leaves too little warm pixels in a dark room, so the box it found ended at
                // 0.64-0.70 and the wide house came back empty at 0.0018 coverage. The
                // approved instrument is the projected bounds of the character's own
                // vertices (Mostafa, 17/12 6:00 PM), which the workflow measures from the
                // manifest this export writes - the same gate the single-shot job runs.
                report.appendLine("frame@${atMs}ms warm mask: ${measureCharacter(bitmap)}")
                bitmap.recycle()
            }
        } finally {
            retriever.release()
        }

        val segmentFile = File(outputDir, "segment-%02d.mp4".format(sceneIndex))
        result.file.copyTo(segmentFile, overwrite = true)
        report.appendLine("segment: ${segmentFile.absolutePath}")
        report.appendLine("segment bytes: ${segmentFile.length()}")

        File(outputDir, "segment-%02d-report.txt".format(sceneIndex))
            .writeText(report.toString(), Charsets.UTF_8)
        publishToDownloads(context, segmentFile)
        publishToDownloads(
            context,
            File(outputDir, "segment-%02d-report.txt".format(sceneIndex))
        )
    }

    /**
     * The on-screen lines for one segment.
     *
     * The story's paragraphs and the plan's scenes line up one to one, so the cues are built
     * once from the narration's paragraph timing and then sliced to this segment: a segment
     * covers part of a scene, and it carries only the lines the narration says while it is on
     * screen.
     */

    private fun publishToDownloads(context: Context, file: File) {
        if (!file.exists()) return
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            // The manifest is JSON, and MediaStore appends the extension of the MIME type it is
            // given: a manifest published as text/plain landed as ".render_manifest.json.txt"
            // and the gate's glob did not find it.
            put(
                android.provider.MediaStore.MediaColumns.MIME_TYPE,
                when (file.extension) {
                    "mp4" -> "video/mp4"
                    "json" -> "application/json"
                    else -> "text/plain"
                }
            )
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/WolfStory")
        }
        runCatching {
            context.contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )?.let { uri ->
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                }
            }
        }
    }

    private fun luminanceStats(bitmap: android.graphics.Bitmap): Pair<Double, Double> {
        var sum = 0.0
        var count = 0
        var min = 255.0
        var max = 0.0
        val stepX = (bitmap.width / 24).coerceAtLeast(1)
        val stepY = (bitmap.height / 24).coerceAtLeast(1)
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
