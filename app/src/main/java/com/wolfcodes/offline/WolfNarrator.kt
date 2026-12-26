package com.wolfcodes.offline

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The narrator, spoken on the device (item 9.10).
 *
 * The film's voice is Android's own text-to-speech, rendered to a file with `synthesizeToFile`
 * and nothing else: no network, no recorded narration shipped in the APK, no music. The engine
 * speaks Arabic; if the device has no Arabic voice the call reports that instead of shipping a
 * film with the wrong language.
 *
 * The owner's second route - recording his own voice - is [WolfNarrationRecorder]; this class and
 * that one produce the same thing for the mixer: a file of narration next to the film.
 */
internal object WolfNarrator {

    private const val TAG = "WolfNarrator"

    /** How long the engine may take to come up before the narration is called failed. */
    private const val INIT_TIMEOUT_SECONDS = 20L

    /** How long one line may take to synthesise before it is called failed. */
    private const val SYNTH_TIMEOUT_SECONDS = 120L

    data class Result(
        val file: File?,
        val engine: String,
        val language: String,
        val failure: String?
    ) {
        val ok: Boolean get() = file != null && file.exists() && file.length() > 0L && failure == null
    }

    /**
     * Speaks [text] into [output] and returns when the file is complete.
     *
     * Blocks on purpose: the export is a single sequential job, and a narration that lands after
     * the muxer has closed is a narration the film does not have.
     */
    fun synthesize(
        context: Context,
        text: String,
        output: File,
        language: Locale = Locale("ar"),
        /**
         * The pronunciation dictionary (R-10.17). The text is normalised before it is spoken -
         * numbers as words, punctuation tidied, known words dotted - so the engine reads the
         * reading the film wants instead of its own guess (R-10.18).
         */
        lexicon: WolfNarrationLexicon = WolfNarrationLexicon.EMPTY,
        /**
         * Who is speaking (R-10.19). The narrator is a man, a character's box can be a woman or a
         * man, and the entity takes whatever the device offers - the film is not given a voice it
         * cannot have offline.
         */
        speaker: WolfNarrationVoice.Speaker = WolfNarrationVoice.Speaker.NARRATOR
    ): Result {
        if (text.isBlank()) {
            return Result(null, "", language.toLanguageTag(), "النص فاضي")
        }
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()
        val ready = CountDownLatch(1)
        var engineName = ""
        var initFailure: String? = null
        // A device with no text-to-speech engine at all throws here, and the film must still be
        // produced: the narration is a track the mixer can do without (R-10.10).
        val engine = try {
            TextToSpeech(context) { status ->
                if (status != TextToSpeech.SUCCESS) initFailure = "محرك النطق لم يبدأ (status=$status)"
                ready.countDown()
            }
        } catch (error: Throwable) {
            Log.w(TAG, "stage: no text-to-speech engine on this device", error)
            return Result(
                null,
                "",
                language.toLanguageTag(),
                "مفيش محرك نطق على الجهاز (${error.javaClass.simpleName}) — الفيلم هيتجمّع من غير تعليق"
            )
        }
        try {
            if (!ready.await(INIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                return Result(null, "", language.toLanguageTag(), "محرك النطق لم يستجب في $INIT_TIMEOUT_SECONDS ثانية")
            }
            initFailure?.let { return Result(null, "", language.toLanguageTag(), it) }
            engineName = runCatching { engine.defaultEngine }.getOrNull().orEmpty()
            val availability = engine.isLanguageAvailable(language)
            if (availability < TextToSpeech.LANG_AVAILABLE) {
                // LANG_MISSING_DATA (-1) is the common case on a fresh emulator or a phone whose
                // Arabic voice was never downloaded. The app never fetches it itself: the message
                // says what to do instead, and the film goes on without a voice.
                val reason = when (availability) {
                    TextToSpeech.LANG_MISSING_DATA ->
                        "حزمة الصوت العربي مش متفعلة على الجهاز (LANG_MISSING_DATA) — نزّلها من إعدادات " +
                            "النطق مرة واحدة وأنت متصل، وبعدها الفيلم بيتكلم أوفلاين"
                    TextToSpeech.LANG_NOT_SUPPORTED ->
                        "محرك النطق على الجهاز مش بيدعم العربي (LANG_NOT_SUPPORTED)"
                    else -> "مفيش صوت عربي متاح (availability=$availability)"
                }
                Log.w(TAG, "stage: $reason — the film is assembled without narration")
                return Result(null, engineName, language.toLanguageTag(), reason)
            }
            engine.language = language
            // R-10.20: each speaker gets its own shape. The narrator is the reference (1.00/0.95);
            // a man's line sits slightly lower, a woman's higher, and the entity slower and lower
            // than any human in the film.
            val dsp = WolfNarrationVoice.dspFor(speaker)
            engine.setPitch(dsp.pitch)
            engine.setSpeechRate(dsp.rate)
            // The voice itself (R-10.19): chosen from what the device reports, offline only, and
            // the log says whether the gender was actually identified or fell back.
            runCatching {
                val wanted = WolfNarrationVoice.genderFor(speaker)
                val installed = engine.voices.orEmpty().map { voice ->
                    WolfNarrationVoice.VoiceInfo(
                        name = voice.name,
                        languageTag = voice.locale.toLanguageTag(),
                        isDefault = voice == engine.defaultVoice,
                        quality = voice.quality,
                        requiresNetwork = voice.isNetworkConnectionRequired
                    )
                }
                val selection = WolfNarrationVoice.select(installed, wanted)
                Log.i(
                    TAG,
                    "stage: voice for $speaker -> ${selection.voice?.name ?: "الافتراضي"} " +
                        "identified=${selection.identified} (${selection.reason})"
                )
                selection.voice?.let { chosen ->
                    engine.voices.orEmpty().firstOrNull { it.name == chosen.name }?.let { engine.voice = it }
                }
            }.onFailure { Log.w(TAG, "stage: the voice list could not be read; the default voice speaks", it) }

            val spoken = CountDownLatch(1)
            var speechFailure: String? = null
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    spoken.countDown()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    speechFailure = "فشل النطق (utterance=$utteranceId)"
                    spoken.countDown()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    speechFailure = "فشل النطق (utterance=$utteranceId, code=$errorCode)"
                    spoken.countDown()
                }
            })
            val params = android.os.Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, UTTERANCE_ID)
                // A file, not a stream: nothing is played through the speaker during the export.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
                }
            }
            val narration = WolfNarrationNormalizer.normalize(text, lexicon)
            Log.i(TAG, "stage: narration text ${text.length} chars, spoken ${narration.length} chars")
            val queued = engine.synthesizeToFile(narration, params, output, UTTERANCE_ID)
            if (queued != TextToSpeech.SUCCESS) {
                return Result(null, engineName, language.toLanguageTag(), "synthesizeToFile رجع $queued")
            }
            if (!spoken.await(SYNTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                return Result(null, engineName, language.toLanguageTag(), "النطق ما خلصش في $SYNTH_TIMEOUT_SECONDS ثانية")
            }
            speechFailure?.let { return Result(null, engineName, language.toLanguageTag(), it) }
            if (!output.exists() || output.length() <= 0L) {
                return Result(null, engineName, language.toLanguageTag(), "الملف ما اتكتبش")
            }
            Log.i(TAG, "stage: narration ${output.name} ${output.length()} bytes from $engineName")
            return Result(output, engineName, language.toLanguageTag(), null)
        } catch (error: Throwable) {
            Log.w(TAG, "stage: narration failed: ${error.message}")
            return Result(null, engineName, language.toLanguageTag(), error.message ?: error.javaClass.simpleName)
        } finally {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    private const val UTTERANCE_ID = "wolf-narration"
}
