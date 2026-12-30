package com.wolfcodes.offline

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * The film's plan, read from the app's own assets.
 *
 * This used to live inside the instrumentation test: the CI matrix read
 * `assets/story/scene-plan.json`, built a [WolfFilamentShotExporter.ShotSpec] per segment and
 * handed it to the exporter, so the film could only be produced by a test. The app's own entry
 * point had no way to reach it and still called the old 12 fps engine. Reading the plan is now
 * production code, and the exporter, the assembler and the app all take the same plan through
 * the same [WolfStoryFilmEngine] path.
 */
internal object WolfStoryFilmPlan {

    const val DEFAULT_PLAN_ASSET = "story/scene-plan.json"
    const val STORY_TEXT_ASSET = "story/story-ar.txt"

    /** One segment of the film: its place in the plan and the shot the exporter renders. */
    data class Segment(
        val index: Int,
        val scene: Int,
        val frames: Int,
        val spec: WolfFilamentShotExporter.ShotSpec
    )

    data class Plan(
        val fps: Int,
        val totalFrames: Int,
        val aspectRatio: String,
        val narration: Boolean,
        val outputName: String,
        val segments: List<Segment>,
        /**
         * The story's own paragraphs, one per scene. The effects bed is designed from what the
         * scene says (a door creak, footsteps, a heartbeat), so the assembler needs the words
         * and not just the place id: a place id carries no fear in it.
         */
        val storyParagraphs: List<String> = emptyList(),
        /**
         * Where this film's voice comes from: `recording` (the MP3 in `media/`) or `tts` (the
         * device's own engine, R-10.10).
         *
         * The recorded narration in the tree is the ninety-second demo's script. A plan whose
         * story is a different, longer script has no recording to play, and handing it the demo's
         * MP3 cut the full film at 2,176 of its 6,876 frames (run 52696780536).
         */
        val narrationSource: String = "recording"
    ) {
        val durationSeconds: Int get() = if (fps > 0) totalFrames / fps else 0

        /**
         * The same plan, re-timed to the narration that will actually be muxed (R-1.3).
         *
         * The scene lengths and every text cue's frames follow the measured voice, so the picture
         * and the words end where the narration ends instead of running on in silence.
         */
        fun timedTo(narrationMs: Long): Plan {
            if (narrationMs <= 0L || fps <= 0 || segments.isEmpty()) return this
            val target = WolfFilmTiming.targetFrames(narrationMs, fps)
            val scaled = WolfFilmTiming.scaleFrames(segments.map { it.frames }, target, fps)
            val retimed = segments.mapIndexed { index, segment ->
                val frames = scaled[index]
                segment.copy(
                    frames = frames,
                    spec = segment.spec.copy(
                        frames = frames,
                        durationMs = frames * 1000 / fps,
                        textCues = WolfFilmTiming.rescaleCues(
                            segment.spec.textCues, segment.frames, frames
                        )
                    )
                )
            }
            return copy(totalFrames = retimed.sumOf { it.frames }, segments = retimed)
        }
    }

    fun read(context: Context, planAsset: String = DEFAULT_PLAN_ASSET): Plan {
        // The app reads the plan from its assets. A run that pushes a plan onto the device - the
        // CI assemble job does, so the same code assembles the film and a test sequence - names a
        // file in the app's own directory instead, and that file is read when the asset is absent.
        val text = runCatching {
            context.assets.open(planAsset).use { it.readBytes() }.toString(Charsets.UTF_8)
        }.getOrElse {
            val file = File(context.getExternalFilesDir(null) ?: context.filesDir, planAsset)
            require(file.isFile) { "الخطة $planAsset مش في الأصول ولا في مجلد التطبيق" }
            file.readText(Charsets.UTF_8)
        }
        val root = JSONObject(text)
        val fps = root.getInt("fps")
        val totalFrames = root.getInt("totalFrames")
        val aspectRatio = root.getString("aspectRatio")
        val segmentsJson = root.getJSONArray("segments")
        // A compiled plan names its own story file: the subtitles are the user's scenes, not the
        // canned story's paragraphs. A plan that names none keeps reading the asset.
        val storyText = root.optString("storyAsset", "")
            .takeIf { it.isNotBlank() }
            ?.let { asset -> readStoryText(context, asset) }
        val segments = (0 until segmentsJson.length()).map { index ->
            segment(context, segmentsJson, index, fps, aspectRatio, storyText)
        }
        require(segments.isNotEmpty()) { "الخطة مفيهاش أي مقطع" }
        val paragraphs = (storyText ?: readStoryText(context, STORY_TEXT_ASSET))
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        return Plan(
            fps = fps,
            totalFrames = totalFrames,
            aspectRatio = aspectRatio,
            narration = root.optBoolean("narration", true),
            narrationSource = root.optString("narrationSource", "recording"),
            outputName = root.optString("outputName", "WOLF-story-16x9.mp4"),
            segments = segments,
            storyParagraphs = paragraphs
        )
    }

    private fun segment(
        context: Context,
        segmentsJson: org.json.JSONArray,
        index: Int,
        fps: Int,
        aspectRatio: String,
        storyText: String? = null
    ): Segment {
        val record = segmentsJson.getJSONObject(index)
        val sceneIndex = record.getInt("index")
        val frames = record.getInt("frames")
        val scene = record.optInt("scene", 1)
        val characterAsset = record.getString("characterAsset")
        val locationId = record.optString("locationId", WolfFilamentShotExporter.DEFAULT_LOCATION_ID)
        val textCues = if (record.optBoolean("subtitles", true)) {
            cuesForSegment(context, segmentsJson, index, scene, frames, storyText)
        } else {
            emptyList()
        }
        val spec = WolfFilamentShotExporter.ShotSpec(
            shotId = "STORY-S%02d".format(sceneIndex),
            clipId = "STORY_CLIP_%02d".format(sceneIndex),
            entityId = "entity-01",
            seriesNumber = sceneIndex,
            shotRevealLevel = 1,
            cameraMovement = record.optString("cameraMovement", "PUSH_IN"),
            shotSize = record.optString("shotSize", WolfPlaceFraming.SHOT_MEDIUM),
            floorReflective = record.optBoolean("floorReflective", false),
            foregroundElement = record.optBoolean("foregroundElement", false),
            surveillanceFrame = record.optBoolean("surveillanceFrame", false),
            diegeticDocument = record.optBoolean("diegeticDocument", false),
            warmth = record.optDouble("warmth", 0.5).toFloat(),
            durationMs = frames * 1000 / fps,
            seed = 20261214L + sceneIndex,
            aspectRatio = aspectRatio,
            characterAsset = characterAsset,
            frames = frames,
            locationId = locationId,
            textCues = textCues,
            // R-10.28: a shot whose plan asks for it swings the wooden door leaf open, and the
            // creak that belongs to that swing lands on the frame it starts moving.
            doorAction = record.optString("doorAction", ""),
            soundCues = if (WolfDoorAction.requested(record.optString("doorAction", ""))) {
                listOf(
                    WolfFilmAudioPlan.Cue(
                        effect = "door-creak",
                        startMs = WolfDoorAction.creakStartMs(
                            WolfDoorAction.startFrame(frames),
                            fps
                        )
                    )
                )
            } else {
                emptyList()
            },
            entityAsset = record.optString("entityAsset", ""),
            entityScale = record.optDouble("entityScale", 0.35).toFloat(),
            entityMotion = record.optString("entityMotion", "idle"),
            entityLateralMetres = record.optDouble("entityLateral", -2.20).toFloat(),
            entityDepthMetres = record.optDouble("entityDepth", -1.20).toFloat(),
            // Item 9.5: a segment in a family the catalog has no place for names the family,
            // and the exporter draws it with the 2.5D engine from that family's CC0 still.
            environmentFamily = record.optString("environmentFamily", "")
        )
        return Segment(index = sceneIndex, scene = scene, frames = frames, spec = spec)
    }

    /**
     * The lines that belong to one segment, in the segment's own frame numbers.
     *
     * A paragraph per scene, timed across that scene's frames; a segment that starts part way
     * into its scene gets the lines from where it starts. Without a paragraph for every scene
     * there is no honest timing, so no text is drawn rather than text on the wrong words.
     */
    fun cuesForSegment(
        context: Context,
        segments: org.json.JSONArray,
        segmentIndex: Int,
        sceneNumber: Int,
        segmentFrames: Int,
        storyText: String? = null
    ): List<WolfHorrorTypographyEngine.Cue> {
        val paragraphs = (storyText ?: readStoryText(context, STORY_TEXT_ASSET)
            ?: return emptyList())
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val perScene = sortedMapOf<Int, Int>()
        for (index in 0 until segments.length()) {
            val record = segments.getJSONObject(index)
            val scene = record.getInt("scene")
            perScene[scene] = (perScene[scene] ?: 0) + record.getInt("frames")
        }
        val sceneFrames = perScene.values.toList()
        if (paragraphs.size != sceneFrames.size) return emptyList()
        val plan = WolfStoryTextCues.plan(paragraphs, sceneFrames)
        var startInScene = 0
        for (index in 0 until segmentIndex) {
            val record = segments.getJSONObject(index)
            if (record.getInt("scene") == sceneNumber) startInScene += record.getInt("frames")
        }
        val sceneIndex = perScene.keys.toList().indexOf(sceneNumber)
        if (sceneIndex < 0) return emptyList()
        return WolfStoryTextCues.forSegment(
            plan = plan,
            sceneIndex = sceneIndex,
            sceneFrames = sceneFrames,
            segmentStartInScene = startInScene,
            segmentFrames = segmentFrames
        )
    }

    /** The story text behind a plan: the app's asset first, else a file the app itself wrote. */
    private fun readStoryText(context: Context, asset: String): String? = runCatching {
        context.assets.open(asset).use { it.readBytes() }.toString(Charsets.UTF_8)
    }.getOrElse {
        runCatching {
            File(context.getExternalFilesDir(null) ?: context.filesDir, asset).readText(Charsets.UTF_8)
        }.getOrNull()
    }
}
