package com.wolfcodes.offline

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the offline emulator actually has for narration (R-10.10).
 *
 * The film's voice is the device's own text-to-speech, so the one fact that decides whether the
 * TTS version can be produced here is whether an Arabic voice exists offline. This probe measures
 * it and writes it to logcat under the tag [TAG]; the Phase 17 script prints that tag, so the
 * answer is in the run's log instead of being assumed either way.
 *
 * It fails only when the engine itself cannot start: a device with no Arabic voice is a reported
 * fact, not a broken build - the film is assembled without a voice in that case.
 */
@RunWith(AndroidJUnit4::class)
class WolfTtsProbeTest {

    @Test
    fun theEmulatorReportsItsArabicNarrationVoices() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = CountDownLatch(1)
        var status = -1
        val engine = TextToSpeech(context) { value ->
            status = value
            ready.countDown()
        }
        try {
            assertTrue("the text-to-speech engine did not start in time", ready.await(30, TimeUnit.SECONDS))
            assertTrue("the text-to-speech engine failed to start (status=$status)", status == TextToSpeech.SUCCESS)

            val arabic = Locale("ar")
            val availability = engine.isLanguageAvailable(arabic)
            Log.i(TAG, "engine=${engine.defaultEngine}")
            Log.i(TAG, "arabic availability=$availability (LANG_AVAILABLE=${TextToSpeech.LANG_AVAILABLE})")
            val voices = engine.voices.orEmpty()
            Log.i(TAG, "installed voices=${voices.size}")
            voices.filter { it.locale.language == "ar" }.forEach { voice ->
                Log.i(
                    TAG,
                    "arabic voice=${voice.name} locale=${voice.locale.toLanguageTag()} " +
                        "quality=${voice.quality} network=${voice.isNetworkConnectionRequired}"
                )
            }
            val offlineArabic = voices.count { it.locale.language == "ar" && !it.isNetworkConnectionRequired }
            Log.i(TAG, "offline arabic voices=$offlineArabic")
        } finally {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    private companion object {
        const val TAG = "WolfTtsProbe"
    }
}
