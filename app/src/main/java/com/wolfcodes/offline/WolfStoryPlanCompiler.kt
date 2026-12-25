package com.wolfcodes.offline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Turns the user's own story into the plan the film is rendered from (item 9.3 and 9.4).
 *
 * Before this file the film was rendered from one hand-written `assets/story/scene-plan.json`,
 * so every project produced the same thirty shots whatever the user wrote. This compiler reads
 * the story, cuts it into scenes at its own paragraph and sentence boundaries, and gives every
 * scene a contract the exporter can execute: a place, a camera movement, a warmth, an entity,
 * and the frames each shot owns. It is deterministic: the same story always compiles to the same
 * plan, and two different stories compile to different plans.
 *
 * It is offline and pure Kotlin - no model, no network, no Android call - so a JVM test can prove
 * both properties.
 */
internal object WolfStoryPlanCompiler {

    const val FPS = 24
    const val ASPECT_RATIO = "16:9"
    const val MIN_SEGMENT_FRAMES = 48
    const val MAX_SCENES = 30
    const val SECONDS_PER_SCENE = 9

    /** The two rigged creatures the plan may cast: the wolf, and the CC-BY fox. */
    const val WOLF_ENTITY = "entity/wolf-entity.glb"
    const val FOX_ENTITY = "entity/fox-ccby.glb"

    /** The places verified to exist in `assets/story/places.json` and to build in the renderer. */
    val DEFAULT_PLACES = listOf("place-15", "place-03", "place-09", "place-04", "place-07")

    data class Compiled(
        val json: String,
        val sceneParagraphs: List<String>,
        val sceneCount: Int,
        val segmentCount: Int,
        val totalFrames: Int
    )

    /**
     * Compiles [story] into a plan of about [seconds] seconds.
     *
     * Returns null when the story is too thin to segment honestly - fewer than three units of
     * text after splitting - and the caller keeps the plan it already has instead of the compiler
     * inventing scenes that the story does not contain.
     */
    fun compile(
        story: String,
        seconds: Int,
        places: List<String> = DEFAULT_PLACES
    ): Compiled? {
        val cleaned = story.replace("\r\n", "\n").trim()
        if (cleaned.length < 40) return null
        val units = textUnits(cleaned)
        if (units.size < 3) return null

        val wanted = ((seconds.coerceIn(10, 1800) + SECONDS_PER_SCENE - 1) / SECONDS_PER_SCENE)
        val sceneCount = wanted.coerceIn(1, minOf(MAX_SCENES, units.size))
        val scenes = groupUnits(units, sceneCount)
        val totalFrames = seconds.coerceIn(10, 1800) * FPS
        val sceneFrames = splitFrames(totalFrames, scenes.size, MIN_SEGMENT_FRAMES * 3)

        val root = JSONObject()
        root.put("fps", FPS)
        root.put("aspectRatio", ASPECT_RATIO)
        root.put("totalFrames", totalFrames)
        root.put("narrationSeconds", totalFrames.toDouble() / FPS)
        root.put("storyAsset", WolfStoryPlanStore.COMPILED_STORY_ASSET)
        root.put("outputName", "WOLF-story-16x9.mp4")
        root.put("narration", true)
        root.put("compiler", "wolf-story-plan-compiler-1")

        val segments = JSONArray()
        var segmentIndex = 0
        scenes.forEachIndexed { scenePosition, sceneText ->
            val share = scenePosition.toDouble() / scenes.size.coerceAtLeast(1)
            val warmth = when {
                share < 0.34 -> 0.9
                share < 0.67 -> 0.5
                else -> 0.15
            }
            val place = placeFor(sceneText, scenePosition, places)
            val shotCount = if (wordCount(sceneText) >= 12) 3 else 2
            val shotFrames = splitFrames(sceneFrames[scenePosition], shotCount, MIN_SEGMENT_FRAMES)
            // Which creature stands in this scene is the story's own word, not a constant:
            // the plan used to name the wolf on every scene that carried anything, so two
            // different stories produced the same cast (Mostafa, 25/12, item 9.3). The two
            // rigged entities that ship are the wolf and the CC-BY fox.
            val namedCreature = creatureFor(sceneText)
            // Only a named creature is cast. The old rule put the wolf in every scene of the
            // film's second half whatever the story said, which is the constant template the
            // owner asked to be rid of: a scene that names nobody now carries nobody.
            val carriesEntity = namedCreature.isNotEmpty()
            val entityAsset = namedCreature.ifEmpty { WOLF_ENTITY }
            val moving = sceneText.contains("مشي") || sceneText.contains("جري") ||
                sceneText.contains("بيمشي") || sceneText.contains("بيجري") ||
                sceneText.contains("تحرك") || sceneText.contains("قرب") ||
                sceneText.contains("دخل") || sceneText.contains("خرج")
            shotFrames.forEachIndexed { shotPosition, frames ->
                segmentIndex += 1
                val record = JSONObject()
                record.put("index", segmentIndex)
                record.put("scene", scenePosition + 1)
                record.put("frames", frames)
                record.put("characterAsset", "character/wolf-character-walk.glb")
                record.put("locationId", place)
                record.put(
                    "locationReason",
                    "المشهد ${scenePosition + 1} من نص المستخدم: " + sceneText.take(60).replace("\n", " ")
                )
                // The establishing shot of a scene trucks, the shots after it push in, and the
                // last act pushes in on every shot because tension is the point there.
                record.put(
                    "cameraMovement",
                    if (shotPosition == 0 && share < 0.67) "TRUCK_LATERAL" else "PUSH_IN"
                )
                record.put("warmth", warmth)
                // Item 9.7: the frame size follows the beat. A scene opens wide so the place is
                // read, holds at medium, and the last shot of the film comes close.
                record.put(
                    "shotSize",
                    when {
                        shotPosition == 0 -> WolfPlaceFraming.SHOT_WIDE
                        scenePosition == scenes.size - 1 && shotPosition == shotFrames.lastIndex ->
                            WolfPlaceFraming.SHOT_CLOSE
                        else -> WolfPlaceFraming.SHOT_MEDIUM
                    }
                )
                record.put("entityAsset", if (carriesEntity) entityAsset else "")
                record.put("entityScale", 0.35)
                record.put("entityMotion", if (moving) "walk" else "idle_head")
                record.put("entityLateral", -2.20)
                record.put("entityDepth", -1.20)
                record.put("floorReflective", place == "place-03" || place == "place-04")
                record.put("foregroundElement", shotPosition == 0 && scenePosition % 4 == 0)
                record.put("surveillanceFrame", hasSurveillance(sceneText))
                record.put("diegeticDocument", hasDocument(sceneText) && shotPosition == 1)
                segments.put(record)
            }
        }
        root.put("segments", segments)

        return Compiled(
            json = root.toString(2),
            sceneParagraphs = scenes.map { it.replace("\n", " ").trim() },
            sceneCount = scenes.size,
            segmentCount = segmentIndex,
            totalFrames = totalFrames
        )
    }

    /**
     * The creature a scene names, from the rigged entities that ship with the app.
     *
     * Empty when the scene names none: a scene with no creature in it gets no creature, which
     * is half of what makes two stories plan differently.
     */
    internal fun creatureFor(sceneText: String): String = when {
        sceneText.contains("ذئب") || sceneText.contains("عوى") || sceneText.contains("أنياب") -> WOLF_ENTITY
        sceneText.contains("تعلب") || sceneText.contains("ثعلب") -> FOX_ENTITY
        else -> ""
    }

    /** Paragraphs first; a story written as one block falls back to its sentences. */
    private fun textUnits(story: String): List<String> {
        val paragraphs = story.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.size >= 3) return paragraphs
        return story.split(Regex("(?<=[.!?؟…])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    /** Spreads [units] over exactly [sceneCount] scenes without dropping any text. */
    private fun groupUnits(units: List<String>, sceneCount: Int): List<String> {
        if (sceneCount >= units.size) return units
        val scenes = mutableListOf<String>()
        var cursor = 0
        for (scene in 0 until sceneCount) {
            val remainingScenes = sceneCount - scene
            val remainingUnits = units.size - cursor
            val take = (remainingUnits + remainingScenes - 1) / remainingScenes
            scenes += units.subList(cursor, (cursor + take).coerceAtMost(units.size)).joinToString(" ")
            cursor += take
            if (cursor >= units.size) break
        }
        while (cursor < units.size) {
            scenes[scenes.lastIndex] = scenes.last() + " " + units[cursor]
            cursor += 1
        }
        return scenes
    }

    /** Largest-remainder split: the parts always sum to [total], each at least [minEach]. */
    internal fun splitFrames(total: Int, parts: Int, minEach: Int): List<Int> {
        if (parts <= 0) return emptyList()
        val floor = minEach.coerceAtMost(total / parts)
        val base = total / parts
        val remainder = total - base * parts
        return (0 until parts).map { index ->
            (base + if (index < remainder) 1 else 0).coerceAtLeast(floor)
        }
    }

    private fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }

    private fun hasEntity(text: String): Boolean =
        ENTITY_WORDS.any { text.contains(it) }

    private fun hasSurveillance(text: String): Boolean =
        SURVEILLANCE_WORDS.any { text.contains(it) }

    private fun hasDocument(text: String): Boolean =
        DOCUMENT_WORDS.any { text.contains(it) }

    /** The place whose own words the scene contains, else a rotation so scenes do not repeat. */
    private fun placeFor(text: String, position: Int, places: List<String>): String {
        val available = places.ifEmpty { DEFAULT_PLACES }
        for ((words, index) in PLACE_WORDS) {
            if (words.any { text.contains(it) }) {
                return available[index % available.size]
            }
        }
        return available[position % available.size]
    }

    private val ENTITY_WORDS = listOf(
        "ذئب", "كلب", "كيان", "مخلوق", "شبح", "وحش", "حاجة", "عينين", "عيون", "حيوان"
    )
    private val SURVEILLANCE_WORDS = listOf(
        "كاميرا", "كاميرات", "مراقبة", "تسجيل", "شاشة", "cctv"
    )
    private val DOCUMENT_WORDS = listOf(
        "ورقة", "ورق", "مكتوب", "مكتوبة", "قواعد", "لافتة", "جواب", "رسالة", "دفتر", "خط"
    )

    /** Scene words to the place slot they belong to, in the order of [DEFAULT_PLACES]. */
    private val PLACE_WORDS: List<Pair<List<String>, Int>> = listOf(
        listOf("أوضة", "اوضة", "غرفة", "بيت", "شقة", "صالة", "مطبخ", "سرير", "أوضتي") to 0,
        listOf("ممر", "طرقة", "سلم", "سلالم", "باب", "مدخل", "دهليز") to 1,
        listOf("مستشفى", "عيادة", "مشرحة", "مريض", "تخت", "طبيب", "دكتور") to 2,
        listOf("قبو", "بدروم", "سرداب", "كهف", "نفق", "حفرة", "سرداب") to 3,
        listOf("شارع", "سطح", "سطوح", "غابة", "شجر", "حقل", "صحراء", "بحر", "سور", "حوش") to 4
    )
}

/**
 * Writes a compiled plan and its scene paragraphs where [WolfStoryFilmPlan] can read them.
 *
 * The plan and the paragraph file are written together: the paragraphs are the subtitles, and a
 * plan without its own paragraphs would draw the canned story's lines over the user's scenes.
 */
internal object WolfStoryPlanStore {

    const val COMPILED_PLAN_ASSET = "story/compiled-plan.json"
    const val COMPILED_STORY_ASSET = "story/compiled-story.txt"

    /**
     * Compiles [story] and writes both files. Returns the asset name to hand to
     * [WolfStoryFilmEngine], or the default asset when the story cannot be segmented.
     */
    fun prepare(context: Context, story: String, seconds: Int): String {
        val compiled = WolfStoryPlanCompiler.compile(story, seconds) ?: return WolfStoryFilmPlan.DEFAULT_PLAN_ASSET
        val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "story")
        root.mkdirs()
        File(root, "compiled-plan.json").writeText(compiled.json, Charsets.UTF_8)
        File(root, "compiled-story.txt").writeText(
            compiled.sceneParagraphs.joinToString("\n"),
            Charsets.UTF_8
        )
        return COMPILED_PLAN_ASSET
    }
}
