package com.wolfcodes.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Assembles the film on the device and holds the result to the plan's own numbers.
 *
 * The work itself is [WolfStoryFilmAssembler], the app's production code: the app's main entry
 * point calls the same assembler through [WolfStoryFilmEngine], so what this test proves is what
 * the app does. The test keeps the numbers: the frame count, the length, both tracks, and the
 * four files of the publish pack.
 */
@RunWith(AndroidJUnit4::class)
class WolfStoryAssemblyTest {

    @Test
    fun assembleTheFilmOnTheDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        // The film's plan arrives as `scene-plan.json`; a test sequence pushes its own plan
        // and names it here, so the same assembly serves both.
        val planAsset = InstrumentationRegistry.getArguments().getString("plan")
            ?: WolfStoryFilmPlan.DEFAULT_PLAN_ASSET
        val plan = WolfStoryFilmPlan.read(context, planAsset)

        // The assembly needs the whole plan: a film assembled from the segments a single run
        // happened to render is not the film. A run that renders a subset - the two-segment
        // framing checks and the one-segment animal checks do - used to fail this job with
        // "missing segment 1", which reads like a defect in the assembly when it is the
        // contract being read correctly. An assumption says what is true: this run did not
        // render the plan, so there is nothing here to assemble. JUnit reports it as skipped,
        // and the engine smoke test below still runs and still proves the app's path.
        val segmentFiles = plan.segments.map { segment ->
            File(dir, "segment-%02d.mp4".format(segment.index))
        }
        val missing = segmentFiles.filterNot { it.isFile && it.length() > 0L }
        Assume.assumeTrue(
            "this run rendered ${plan.segments.size - missing.size} of ${plan.segments.size} " +
                "segments, so there is no film to assemble: " +
                missing.joinToString(", ") { it.name },
            missing.isEmpty()
        )
        val output = File(dir, plan.outputName)
        // A plan that declares `narration: false` has no voice to mux: the test sequence is
        // four shots from four different scenes, so the film's opening lines would be laid
        // over pictures they do not describe.
        // Where the voice comes from is the plan's own declaration. The recorded MP3 in the tree
        // is the ninety-second demo's script; a longer plan has no recording, and handing it that
        // MP3 cut the full film at 2,176 of its 6,876 frames (run 52696780536). A plan that says
        // `tts` gets the device's own engine, which is R-10.10's default source anyway.
        val recorded = File(dir, "narration-shakir.mp3")
        val spokenForPlan = if (plan.narration && plan.narrationSource.equals("tts", true)) {
            val script = plan.storyParagraphs.joinToString("\n").trim()
            WolfNarrator.synthesize(
                context = context,
                text = script,
                output = File(dir, "narration-plan-tts.wav"),
                lexicon = WolfNarrationLexicon.load(context)
            )
        } else {
            null
        }
        assertTrue(
            "the plan asks for the device's voice and the device did not speak: ${spokenForPlan?.failure}",
            spokenForPlan == null || spokenForPlan.ok
        )
        val narration = spokenForPlan?.file ?: recorded.takeIf { plan.narration && it.isFile }
        val result = WolfStoryFilmAssembler.assemble(
            context = context,
            dir = dir,
            plan = plan,
            segmentFiles = segmentFiles,
            output = output,
            narration = narration,
            publishToDownloads = true
        )

        // R-1.3: with a narration the film is as long as the voice, so the expectation is the
        // plan's own frames capped by the narration's measured length, not the plan alone.
        val narrationMs = if (narration != null && narration.isFile) {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(narration.absolutePath)
                retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            0L
        }
        val expectedFrames = if (narrationMs > 0L) {
            minOf(plan.totalFrames.toLong(), WolfFilmTiming.targetFrames(narrationMs, plan.fps).toLong())
        } else {
            plan.totalFrames.toLong()
        }
        assertEquals("assembled video frames", expectedFrames, result.frames)
        val expectedMs = expectedFrames * 1000L / plan.fps
        assertTrue(
            "the film is ${result.durationMs}ms, expected about ${expectedMs}ms",
            abs(result.durationMs - expectedMs) <= 500L
        )
        assertTrue("the film carries no audio track", result.hasAudio)
        assertTrue("the film is empty", result.film.isFile && result.film.length() > 0L)

        // The publish pack comes from the film that was just written, so the two can never
        // disagree: two covers at the right sizes, a fifteen second teaser, and the text.
        val pack = result.packFiles.associateBy { it.name }
        listOf("cover_landscape.png", "cover_vertical.png", "teaser_15s.mp4", "publish_pack.txt")
            .forEach { name ->
                val file = pack[name]
                assertTrue("the pack is missing $name", file != null && file.isFile)
                assertTrue("$name is empty", file!!.length() > 0L)
            }
        assertTrue(
            "the teaser is ${result.teaserMillis}ms, not fifteen seconds",
            abs(result.teaserMillis - 15_000L) <= 200L
        )
        assertTrue(
            "the cover's subject centre is ${result.subjectCentreX}, outside the middle band",
            result.subjectCentreX in 0.30..0.70
        )
        assertTrue("the assembly report is empty", result.report.isFile && result.report.length() > 0L)
    }

    /**
     * The app's own run path, end to end, on the device.
     *
     * The film above is assembled from segments the CI rendered one job at a time; this runs
     * [WolfStoryFilmEngine.produce], which is what MainActivity's produce button calls: it reads
     * the plan, renders every segment through the Filament exporter at 1920x1080 and 24 frames
     * per second, then joins, scores and packs them. The plan is one second long, so the proof
     * costs seconds instead of the film's two hours, and it fails if the app's path ever stops
     * reaching the exporter or the assembler.
     */
    @Test
    fun theAppRunPathProducesTheFilm() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "engine-smoke")
        if (dir.exists()) dir.deleteRecursively()
        dir.mkdirs()
        val result = WolfStoryFilmEngine.produce(
            context = context,
            dir = dir,
            planAsset = "story/engine-smoke-plan.json"
        )
        assertEquals("the app path rendered no segments", 1, result.segments.size)
        assertTrue("the film is empty", result.film.isFile && result.film.length() > 0L)
        assertEquals("the app path wrote the wrong frame count", 24L, result.frames)
        val retriever = android.media.MediaMetadataRetriever()
        retriever.setDataSource(result.film.absolutePath)
        val width = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull() ?: 0
        val durationMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val hasAudio = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        retriever.release()
        assertEquals("the app path's width", 1920, width)
        assertEquals("the app path's height", 1080, height)
        // Twenty-four frames in one second is 24 frames per second; the container's own
        // duration is the measure, since a muxed file carries no capture frame rate.
        assertTrue(
            "the app path's film is ${durationMs}ms for 24 frames, not 24 frames per second",
            abs(durationMs - 1000L) <= 200L
        )
        assertTrue("the app path's film carries no audio track", hasAudio)
        val pack = result.assembly.packFiles.map { it.name }
        assertTrue("the app path produced no publish pack", pack.contains("cover_landscape.png"))
    }

    /**
     * The same film, spoken by the device instead of by the recorded MP3 (R-10.10).
     *
     * The owner compares two versions of the same film: one with his recorded narration, one with
     * Android's own text-to-speech reading the same script through the same dictionary. This test
     * produces the second one next to the first, and is asked for explicitly with the `tts`
     * instrumentation argument so the ordinary assembly run does not pay for it.
     */
    @Test
    fun theSameFilmIsSpokenByTheDevice() {
        Assume.assumeTrue(
            "this run did not ask for the TTS version",
            InstrumentationRegistry.getArguments().getString("tts") == "yes"
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val planAsset = InstrumentationRegistry.getArguments().getString("plan")
            ?: WolfStoryFilmPlan.DEFAULT_PLAN_ASSET
        val plan = WolfStoryFilmPlan.read(context, planAsset)
        Assume.assumeTrue("this plan declares no narration", plan.narration)
        Assume.assumeTrue(
            "this plan is already voiced by the device, so there is no second voice to compare",
            !plan.narrationSource.equals("tts", true)
        )

        val segmentFiles = plan.segments.map { segment ->
            File(dir, "segment-%02d.mp4".format(segment.index))
        }
        val missing = segmentFiles.filterNot { it.isFile && it.length() > 0L }
        Assume.assumeTrue(
            "this run rendered ${plan.segments.size - missing.size} of ${plan.segments.size} segments",
            missing.isEmpty()
        )

        val script = plan.storyParagraphs.joinToString("\n").trim()
        Assume.assumeTrue("the plan carries no script to speak", script.isNotBlank())
        val spoken = WolfNarrator.synthesize(
            context = context,
            text = script,
            output = File(dir, "narration-tts.wav"),
            lexicon = WolfNarrationLexicon.load(context)
        )
        assertTrue(
            "the device did not speak the script: ${spoken.failure}",
            spoken.ok
        )

        val output = File(dir, plan.outputName.replace(".mp4", "-tts.mp4"))
        val result = WolfStoryFilmAssembler.assemble(
            context = context,
            dir = dir,
            plan = plan,
            segmentFiles = segmentFiles,
            output = output,
            narration = spoken.file,
            publishToDownloads = false,
            capToNarration = false
        )
        // The device speaks the script in 71,060 ms where the recording takes 90,096 ms, and this
        // version is the same film, not a shorter one: the picture keeps the plan's length and the
        // voice simply ends first. The pass also publishes its own film and the spoken file to
        // Downloads, because the test runner uninstalls the app - and the external files
        // directory with it - before the job can collect anything.
        assertEquals("assembled video frames", plan.totalFrames.toLong(), result.frames)
        WolfStoryFilmAssembler.publishFilm(context, result.film)
        spoken.file?.let { WolfStoryFilmAssembler.publishFilm(context, it) }
        assertTrue("the TTS film carries no audio track", result.hasAudio)
        assertTrue("the TTS film is empty", result.film.isFile && result.film.length() > 0L)
        android.util.Log.i(
            "WolfStoryAssembly",
            "stage: TTS film ${result.film.name} ${result.film.length()} bytes from ${spoken.engine}"
        )
    }
}
