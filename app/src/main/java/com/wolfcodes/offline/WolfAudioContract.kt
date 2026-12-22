package com.wolfcodes.offline

/**
 * The film's audio contract, enforced (items 9.10 and R-10.16).
 *
 * The locked constant is "no music": the film may carry narration, ambience, sound effects and
 * silence, and nothing else. A rule that lives only in a document is a rule that is broken by a
 * file drop, so this scans the shipped assets and reports any audio file at all - and names a
 * music file as music rather than as a general audio violation.
 */
internal object WolfAudioContract {

    /** The channels the film may carry. Music is not one of them. */
    val ALLOWED_CHANNELS = listOf("narration", "ambience", "sound-effect", "silence")

    val AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "m4a", "aac", "flac", "opus", "mid", "midi")

    private val MUSIC_WORDS = listOf("music", "موسيقى", "score", "bgm", "soundtrack", "melody")

    /** Every audio file the assets carry, split into music and the rest. */
    data class Audit(val audioFiles: List<String>, val musicFiles: List<String>) {
        val clean: Boolean get() = audioFiles.isEmpty() && musicFiles.isEmpty()
    }

    fun audit(paths: Collection<String>): Audit {
        val audio = paths.filter { path ->
            val extension = path.substringAfterLast('.', "").lowercase()
            extension in AUDIO_EXTENSIONS
        }
        val music = audio.filter { path ->
            val name = path.substringAfterLast('/').lowercase()
            MUSIC_WORDS.any { name.contains(it) }
        }
        return Audit(audio.sorted(), music.sorted())
    }
}
