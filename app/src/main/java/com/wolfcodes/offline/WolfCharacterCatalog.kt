package com.wolfcodes.offline

import android.content.Context
import java.io.File

/**
 * What the character and creature assets can actually do (item 9.6).
 *
 * The plan's motion vocabulary is longer than any one clip: stand, breathe, walk, run, turn, look,
 * fear, hesitate, fall, trip, reach a door, approach, retreat. This maps each requested motion to
 * the clips the asset really carries and names the motions nothing can serve, so a scene that
 * needs the narrator to turn or recoil is not quietly rendered as a figure sliding forward.
 */
internal object WolfCharacterCatalog {

    /** The motions a shot can ask for, each with the words a clip name would carry for it. */
    val REQUIRED_MOTIONS: Map<String, List<String>> = linkedMapOf(
        "stand" to listOf("stand", "idle"),
        "walk" to listOf("walk"),
        "run" to listOf("run", "gallop"),
        "turn" to listOf("turn"),
        "look" to listOf("look", "headlow", "head"),
        "fear" to listOf("fear", "cower"),
        "hesitate" to listOf("hesitate", "pause"),
        "fall" to listOf("fall", "death"),
        "trip" to listOf("trip", "stumble"),
        "reach" to listOf("reach", "attack"),
        "approach" to listOf("approach", "walk"),
        "retreat" to listOf("retreat", "back")
    )

    data class Report(
        val assets: Map<String, List<String>>,
        val served: Map<String, List<String>>,
        val unserved: List<String>
    ) {
        val complete: Boolean get() = unserved.isEmpty()
    }

    /** The assets the film can stand a figure or a creature in, as the app ships them. */
    val ASSETS = listOf(
        "character/wolf-character-walk.glb",
        "character/wolf-character-run.glb",
        "character/wolf-character.glb",
        "entity/wolf-entity.glb",
        "entity/spider-entity.glb"
    )

    fun read(context: Context): Report {
        val clips = ASSETS.associateWith { asset ->
            runCatching {
                context.assets.open(asset).use { it.readBytes() }.let { WolfGlbAnimations.clips(it) }
            }.getOrDefault(emptyList())
        }
        return report(clips)
    }

    fun report(clips: Map<String, List<String>>): Report {
        val all = clips.values.flatten().map { it.lowercase() }
        val served = linkedMapOf<String, List<String>>()
        val unserved = mutableListOf<String>()
        REQUIRED_MOTIONS.forEach { (motion, words) ->
            val matches = all.filter { clip -> words.any { clip.contains(it) } }.distinct()
            if (matches.isEmpty()) unserved += motion else served[motion] = matches
        }
        return Report(clips, served, unserved)
    }

    /** Reads the assets from a directory, for tests and for the CI report. */
    fun readFrom(root: File): Report = report(
        ASSETS.associateWith { WolfGlbAnimations.clipsOf(File(root, it)) }
    )
}
