package com.wolfcodes.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The compiler's two promises: the plan follows the story, and the frame count is exact.
 *
 * Both are JVM properties - no device, no renderer, no assets - because the failure this covers
 * is not visual: the film used to be rendered from one hand-written plan whatever the user wrote.
 */
class WolfStoryPlanCompilerTest {

    private val houseStory = """
        رجعت البيت متأخر والباب كان مفتوح شوية. جوه الأوضة الضوء كان مطفّي والرايحة وحشة.
        سمعت صوت في الممر ورايا، خطوة ورا خطوة، فقفت مكاني ومشيت على السلم بالراحة.
        في المطبخ لقيت ورقة مكتوب عليها قواعد البيت، والخط مش خطي.
        الكاميرا اللي على الباب نورت أحمر مرة واحدة وبعدين سكتت خالص.
        في القبو كان فيه حاجة بتتنفس، والذئب كان واقف على أول السلم.
        جريت على الشارع ومبصّتش ورايا لحد ما السطوح اختفت.
    """.trimIndent()

    private val hospitalStory = """
        دخلت المستشفى الساعة تلاتة بالليل والاستقبال كان فاضي تمامًا.
        في الممر الطويل لقيت تخت مقلوب ودم قديم على البلاط.
        سمعت جرس العناية المركزة بيرن لوحده وأنا لسه واقف في نص الطرقة.
        جوه غرفة العمليات كان فيه مخلوق واقف على رجلينه وبص فيّ.
        الشاشة اللي على الحيطة كانت بتسجل ومفيش حد قدامها.
        خرجت من الباب الجانبي ولقيت نفسي في نفق تحت الأرض.
    """.trimIndent()

    @Test
    fun twoStoriesCompileToDifferentPlans() {
        val house = WolfStoryPlanCompiler.compile(houseStory, 60)
        val hospital = WolfStoryPlanCompiler.compile(hospitalStory, 60)
        assertNotNull(house)
        assertNotNull(hospital)
        house!!
        hospital!!
        assertNotEquals(house.json, hospital.json)
        assertNotEquals(house.sceneParagraphs, hospital.sceneParagraphs)
        assertTrue(
            "the two stories must not land on the same set of places",
            places(house.json) != places(hospital.json)
        )
    }

    @Test
    fun frameCountIsExactAndScenesOwnTheirParagraphs() {
        val compiled = WolfStoryPlanCompiler.compile(houseStory, 60)!!
        assertEquals(60 * WolfStoryPlanCompiler.FPS, compiled.totalFrames)
        assertEquals(compiled.sceneCount, compiled.sceneParagraphs.size)
        val root = JSONObject(compiled.json)
        val segments = root.getJSONArray("segments")
        var frames = 0
        for (index in 0 until segments.length()) {
            val record = segments.getJSONObject(index)
            frames += record.getInt("frames")
            assertTrue(
                "a shot must own at least the minimum frames",
                record.getInt("frames") >= WolfStoryPlanCompiler.MIN_SEGMENT_FRAMES
            )
        }
        assertEquals(compiled.totalFrames, frames)
        assertEquals(compiled.segmentCount, segments.length())
    }

    @Test
    fun aStoryTooThinToSegmentFallsBackInsteadOfInventingScenes() {
        assertNull(WolfStoryPlanCompiler.compile("", 60))
        assertNull(WolfStoryPlanCompiler.compile("قصير خالص", 60))
    }

    private fun places(json: String): List<String> {
        val segments = JSONObject(json).getJSONArray("segments")
        return (0 until segments.length()).map { segments.getJSONObject(it).getString("locationId") }
    }
}
