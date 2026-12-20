package com.wolfcodes.offline

import org.json.JSONArray
import org.json.JSONObject

/**
 * The shared world state (item 9, Mostafa 20/12): `story_state.json` plus the rule that the
 * last ten stories never come back.
 *
 * The state is a small JSON document, and everything that decides anything is a pure function
 * of its text - so the repeat rule can be tested without a device, and the file is a record a
 * person can open and read rather than a private cache.
 */
object WolfStoryState {

    const val FILE_NAME = "story_state.json"
    const val HISTORY_LIMIT = 10

    data class StoryRecord(
        val story: String,
        val placeId: String,
        val entityId: String,
        val horrorType: String,
        val atMillis: Long
    )

    /** Normalises a story so two spellings of the same idea compare equal. */
    fun fingerprint(story: String): String = story
        .trim()
        .lowercase()
        .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Reads the history out of the state document; an absent or broken file reads as empty. */
    fun historyOf(stateJson: String): List<StoryRecord> {
        if (stateJson.isBlank()) return emptyList()
        return try {
            val root = JSONObject(stateJson)
            val stories = root.optJSONArray("stories") ?: JSONArray()
            (0 until stories.length()).mapNotNull { index ->
                val item = stories.optJSONObject(index) ?: return@mapNotNull null
                StoryRecord(
                    story = item.optString("story", ""),
                    placeId = item.optString("place", ""),
                    entityId = item.optString("entity", ""),
                    horrorType = item.optString("horrorType", ""),
                    atMillis = item.optLong("at", 0L)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** True when [story] is one of the last [HISTORY_LIMIT] stories. */
    fun isRepeat(stateJson: String, story: String): Boolean {
        val wanted = fingerprint(story)
        if (wanted.isEmpty()) return false
        return historyOf(stateJson).any { fingerprint(it.story) == wanted }
    }

    /** The state with [record] appended, trimmed to the last [HISTORY_LIMIT] stories. */
    fun record(stateJson: String, record: StoryRecord): String {
        val kept = (historyOf(stateJson) + record).takeLast(HISTORY_LIMIT)
        val stories = JSONArray()
        kept.forEach { entry ->
            stories.put(
                JSONObject()
                    .put("story", entry.story)
                    .put("place", entry.placeId)
                    .put("entity", entry.entityId)
                    .put("horrorType", entry.horrorType)
                    .put("at", entry.atMillis)
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("stories", stories)
            .toString(2)
    }

    /**
     * The next place for a story: the first candidate the last ten stories did not use.
     *
     * When every candidate has been used, the least recently used one wins, which keeps the
     * rotation going instead of failing a film that has already used every place.
     */
    fun nextPlace(stateJson: String, candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val used = historyOf(stateJson).map { it.placeId }
        candidates.firstOrNull { it !in used }?.let { return it }
        val lastIndex = used.indexOfLast { it in candidates }
        if (lastIndex < 0) return candidates.first()
        return candidates[(candidates.indexOf(used[lastIndex]) + 1) % candidates.size]
    }
}
