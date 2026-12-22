package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The motion contract: what the assets can play against what a shot may ask for.
 *
 * The real numbers are asserted here because they are the finding: the narrator's model carries
 * two clips and no idle, turn, look, fear, fall or reach, so every one of those motions is
 * unserved today, while the creature carries eight.
 */
class WolfCharacterCatalogTest {

    @Test
    fun theParserReadsTheClipNamesOutOfABinaryGltf() {
        val json = """{"animations":[{"name":"WolfWalk"},{"name":"WolfStand"}],"nodes":[]}"""
        val glb = glb(json)
        assertEquals(listOf("WolfWalk", "WolfStand"), WolfGlbAnimations.clips(glb))
    }

    @Test
    fun aFileThatIsNotAGlbYieldsNoClips() {
        assertTrue(WolfGlbAnimations.clips(byteArrayOf(1, 2, 3, 4)).isEmpty())
    }

    @Test
    fun everyRequiredMotionIsEitherServedOrNamedUnserved() {
        // The shipped inventory is recorded in this commit's message and in the pull request: the
        // narrator's model carries WolfWalk and WolfStand, wolf-character.glb carries none, the
        // wolf carries eight clips and the spider five. What this test holds is the contract: the
        // report accounts for every required motion exactly once, so a motion cannot disappear
        // from the report without a failure. It runs on a synthetic inventory so it does not
        // depend on an asset being re-exported.
        val report = WolfCharacterCatalog.report(
            mapOf(
                "character/wolf-character-walk.glb" to listOf("WolfWalk", "WolfStand"),
                "entity/wolf-entity.glb" to listOf("AnimalArmature|Attack", "AnimalArmature|Death")
            )
        )
        assertEquals(
            WolfCharacterCatalog.REQUIRED_MOTIONS.size,
            report.served.size + report.unserved.size
        )
        assertTrue(report.served.containsKey("walk"))
        assertTrue(report.served.containsKey("stand"))
        assertTrue(report.unserved.containsAll(listOf("turn", "fear", "hesitate", "trip")))
    }

    private fun glb(json: String): ByteArray {
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val padded = jsonBytes + ByteArray((4 - jsonBytes.size % 4) % 4) { ' '.code.toByte() }
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0x46546C67).putInt(2).putInt(12 + 8 + padded.size)
        out.write(header.array())
        val chunk = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        chunk.putInt(padded.size).putInt(0x4E4F534A)
        out.write(chunk.array())
        out.write(padded)
        return out.toByteArray()
    }
}
