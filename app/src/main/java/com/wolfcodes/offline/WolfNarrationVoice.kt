package com.wolfcodes.offline

/**
 * Which installed voice says a line (R-10.19).
 *
 * The film has more than one speaker: the narrator, and the characters whose lines sit in their
 * own text boxes. Android does not report a voice's gender, so the choice is made from what the
 * engine does report - the voice's own name and its features - and it is written down in the
 * export log either way. A voice is never claimed to be male or female on a guess: when nothing
 * identifies it, the choice is reported as [Selection.unidentified] and the default voice is used.
 *
 * Pure Kotlin over a small [VoiceInfo]: the Android voice list is mapped to it by the caller, so
 * the choice itself is checked in a JVM test.
 */
internal object WolfNarrationVoice {

    /** Who is speaking. */
    enum class Speaker { NARRATOR, MAN, WOMAN, ENTITY }

    /** The wanted sound of a voice, as far as an installed engine can be asked for it. */
    enum class Gender { MALE, FEMALE, ANY }

    /** One installed voice, reduced to the facts the choice is allowed to use. */
    data class VoiceInfo(
        val name: String,
        val languageTag: String,
        val isDefault: Boolean = false,
        val quality: Int = 0,
        val requiresNetwork: Boolean = false
    )

    /**
     * The chosen voice and why.
     *
     * [identified] is false when the engine gave nothing that names the voice's gender: the caller
     * logs that instead of presenting a guess as a fact.
     */
    data class Selection(
        val voice: VoiceInfo?,
        val identified: Boolean,
        val reason: String
    )

    /**
     * How a speaker's voice is shaped before it is spoken (R-10.20).
     *
     * Android's text-to-speech takes a pitch and a rate, so those are the two the film can shape
     * here: they are what separates the narrator from a man's line, a woman's line and the
     * entity's. Formant shifting and EQ would have to be applied to the rendered audio, which is
     * not implemented - the export log and the roadmap say so instead of implying it is.
     */
    data class Dsp(val pitch: Float, val rate: Float)

    /** The shape each speaker is given. The narrator is the reference and stays unprocessed. */
    fun dspFor(speaker: Speaker): Dsp = when (speaker) {
        Speaker.NARRATOR -> Dsp(pitch = 1.00f, rate = 0.95f)
        Speaker.MAN -> Dsp(pitch = 0.92f, rate = 0.95f)
        Speaker.WOMAN -> Dsp(pitch = 1.12f, rate = 0.98f)
        // The entity is slower and lower than anything human in the film: it is heard as other.
        Speaker.ENTITY -> Dsp(pitch = 0.78f, rate = 0.86f)
    }

    /** The gender each speaker asks for. The entity is deliberately not a human voice. */
    fun genderFor(speaker: Speaker): Gender = when (speaker) {
        Speaker.NARRATOR -> Gender.MALE
        Speaker.MAN -> Gender.MALE
        Speaker.WOMAN -> Gender.FEMALE
        Speaker.ENTITY -> Gender.ANY
    }

    /**
     * Picks a voice for [gender] from [voices], offline only.
     *
     * A voice that needs the network is never chosen: the film is rendered with no connection. The
     * best quality wins among the voices that identify as the wanted gender; when none does, the
     * device default is used and reported as unidentified.
     */
    fun select(voices: List<VoiceInfo>, gender: Gender, language: String = "ar"): Selection {
        // The language comes first: an engine lists voices for every language it carries, and the
        // first one it hands back is often en-US. Choosing by gender alone gave the film an English
        // voice reading Arabic (run 52012456752: voice = en-US-language).
        val offline = voices.filter {
            !it.requiresNetwork && (language.isEmpty() || it.languageTag.substringBefore('-') == language)
        }
        if (offline.isEmpty()) {
            return Selection(
                null,
                identified = false,
                reason = "مفيش صوت أوفلاين للغة $language على الجهاز"
            )
        }
        if (gender != Gender.ANY) {
            val named = offline.filter { identifies(it.name, gender) }
            if (named.isNotEmpty()) {
                val best = named.sortedWith(
                    compareByDescending<VoiceInfo> { it.quality }.thenBy { it.name }
                ).first()
                return Selection(best, identified = true, reason = "صوت مطابق للجنس المطلوب: ${best.name}")
            }
        }
        val fallback = offline.firstOrNull { it.isDefault }
            ?: offline.sortedWith(compareByDescending<VoiceInfo> { it.quality }.thenBy { it.name }).first()
        return Selection(
            fallback,
            identified = gender == Gender.ANY,
            reason = "مفيش صوت بيعلن جنسه؛ استُخدم ${fallback.name} والمخرج مسجل إن الجنس غير محدد"
        )
    }

    /** True when the voice's own name says it is [gender]. */
    fun identifies(voiceName: String, gender: Gender): Boolean {
        val name = voiceName.lowercase()
        return when (gender) {
            Gender.MALE -> MALE_MARKERS.any { name.contains(it) }
            Gender.FEMALE -> FEMALE_MARKERS.any { name.contains(it) }
            Gender.ANY -> true
        }
    }

    /**
     * Markers engines actually use in voice names.
     *
     * These are name fragments, not a claim about any particular engine: a name that carries none
     * of them is treated as unidentified rather than guessed at.
     */
    private val MALE_MARKERS = listOf("male", "man", "m1", "m2", "m3", "ذكر", "رجل")
    private val FEMALE_MARKERS = listOf("female", "woman", "f1", "f2", "f3", "أنثى", "امرأة")
}
