package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No music, enforced by the build: the shipped assets carry no audio file at all today, and a
 * dropped music file fails here instead of reaching a film.
 */
class WolfAudioContractTest {

    @Test
    fun theShippedAssetsCarryNoAudioFileAtAll() {
        val assets = File("src/main/assets")
        if (!assets.isDirectory) return
        val paths = assets.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(assets).invariantSeparatorsPath }
            .toList()
        val audit = WolfAudioContract.audit(paths)
        assertTrue(
            "ملفات صوت في الأصول: " + (audit.audioFiles + audit.musicFiles).joinToString(", "),
            audit.clean
        )
    }

    @Test
    fun aDroppedMusicFileIsNamedAsMusic() {
        val audit = WolfAudioContract.audit(
            listOf("story/scene-plan.json", "audio/ambience/wind.wav", "audio/bgm_theme.mp3")
        )
        assertEquals(listOf("audio/ambience/wind.wav", "audio/bgm_theme.mp3"), audit.audioFiles)
        assertEquals(listOf("audio/bgm_theme.mp3"), audit.musicFiles)
        assertFalse(audit.clean)
    }

    @Test
    fun theContractHasNoMusicChannel() {
        assertFalse(WolfAudioContract.ALLOWED_CHANNELS.contains("music"))
        assertTrue(WolfAudioContract.ALLOWED_CHANNELS.contains("silence"))
    }
}
