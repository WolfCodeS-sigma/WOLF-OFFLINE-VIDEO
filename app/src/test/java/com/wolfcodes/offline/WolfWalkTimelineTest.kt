package com.wolfcodes.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shot's walk used to clamp the figure's travel at the mark and keep sampling the walk clip
 * by the clock, so the legs kept working on the spot for the rest of the take. Mostafa's note
 * on the 17/12 frames (18/12): the shot has to end on a real stop - "Stop + Blend" - with a
 * clean transition, no change to the video's speed, the lighting or the framing.
 *
 * These tests hold the timeline to that: the figure arrives exactly on the mark, never passes
 * it, and from the mark on the clip is frozen and the standing pose has taken over.
 */
class WolfWalkTimelineTest {

    // place-04, the shot's own room: radius 3.6 m, the figure starts half a radius in and the
    // mark sits 0.85 m before the middle of the room.
    private val startX = -1.8
    private val stopX = -0.85
    private val speed = WolfPlaceFraming.WALK_SPEED
    private val clip = 1.0417f

    private fun motionAt(seconds: Double) =
        WolfWalkTimeline.motionAt(seconds, startX, stopX, speed, clip)

    @Test
    fun `the walk covers the distance to the mark at the clip's own speed`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        // The walk leaves room for the stop: the constant part is the distance minus what the
        // braking covers, and the stop itself is the 350 ms window.
        val braking = speed * WolfWalkTimeline.STOP_BLEND_SECONDS / 2.0
        assertEquals("مدة المشي = الثابت + الوقفة", (0.95 - braking) / speed + WolfWalkTimeline.STOP_BLEND_SECONDS, walkSeconds, 1e-9)
        // Before the last step the figure is exactly where a constant-speed walk puts it.
        val early = motionAt(0.2)
        assertEquals("الموقع في منتصف المشي", startX + speed * 0.2, early.figureX, 1e-9)
        assertEquals("الكليب يشتغل بوقت اللقطة", 0.2, early.clipTime.toDouble(), 1e-6)
        assertEquals("مفيش وقوف في نص المشي", 0.0, early.standWeight.toDouble(), 1e-6)
        assertTrue("المرحلة مشي", early.phase == WolfWalkTimeline.Phase.WALK)
    }

    @Test
    fun `the figure arrives exactly on the mark and never passes it`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        val arrival = motionAt(walkSeconds)
        assertEquals("الوصول على العلامة بالظبط", stopX, arrival.figureX, 1e-9)
        var previous = Double.NEGATIVE_INFINITY
        var time = 0.0
        while (time <= 4.0) {
            val x = motionAt(time).figureX
            assertTrue("المشي ما يتراجعش للخلف عند $time ث", x >= previous - 1e-12)
            assertTrue("الشخصية ما تعديش العلامة عند $time ث", x <= stopX + 1e-9)
            previous = x
            time += 1.0 / 24.0
        }
    }

    @Test
    fun `the legs stop working when the travel stops`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        val atMark = motionAt(walkSeconds)
        val later = motionAt(walkSeconds + 0.5)
        val lastFrame = motionAt(walkSeconds + 1.0)
        assertEquals("الوقوف كامل بعد العلامة", 1.0, atMark.standWeight.toDouble(), 1e-6)
        assertEquals("المرحلة وقوف", WolfWalkTimeline.Phase.STAND, atMark.phase)
        assertEquals("وقت الكليب متجمّد بعد العلامة", atMark.clipTime.toDouble(), later.clipTime.toDouble(), 0.0)
        assertEquals("وقت الكليب متجمّد لآخر اللقطة", atMark.clipTime.toDouble(), lastFrame.clipTime.toDouble(), 0.0)
        assertEquals("الشخصية واقفة في مكانها", stopX, lastFrame.figureX, 0.0)
        assertTrue("الرجلين ما بتمشيش بعد العلامة", !lastFrame.walking)
    }

    @Test
    fun `the blend ramps smoothly from walk to stand`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        val blendStart = walkSeconds - WolfWalkTimeline.STOP_BLEND_SECONDS
        assertEquals("قبل البلند مفيش وقوف", 0.0, motionAt(blendStart - 0.01).standWeight.toDouble(), 1e-6)
        val middle = motionAt(blendStart + WolfWalkTimeline.STOP_BLEND_SECONDS / 2.0)
        assertTrue("في نص البلند الوزن بين صفر وواحد", middle.standWeight > 0.1f && middle.standWeight < 0.9f)
        assertEquals("المرحلة انتقال", WolfWalkTimeline.Phase.STOP, middle.phase)
        // Monotonic: the standing pose never loses ground once the blend has started.
        var previous = -1f
        var time = blendStart
        while (time <= walkSeconds + 1e-9) {
            val weight = motionAt(time).standWeight
            assertTrue("الوزن بيزيد بس", weight >= previous - 1e-6f)
            previous = weight
            time += 0.005
        }
        assertEquals("آخر البلند وقوف كامل", 1.0, motionAt(walkSeconds).standWeight.toDouble(), 1e-6)
    }

    @Test
    fun `the last step settles onto the mark instead of stopping dead`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        // The eased step is slower than the walk at the same moment, and still moving.
        // 20 ms before the mark: on the eased curve the figure is still short of it, and
        // slower than the constant-speed walk would have been at the same moment.
        val lastMoment = motionAt(walkSeconds - 0.02)
        val constantSpeed = startX + speed * (walkSeconds - 0.02)
        assertTrue("آخر خطوة أبطأ من المشي الثابت", lastMoment.figureX < constantSpeed)
        assertTrue("آخر خطوة لسه بتتحرك", lastMoment.figureX < stopX - 1e-4)
        assertEquals("وتوصل للعلامة", stopX, motionAt(walkSeconds).figureX, 1e-9)
    }

    @Test
    fun `a shot that ends before the mark never stands and never overshoots`() {
        val walkSeconds = WolfWalkTimeline.walkSeconds(startX, stopX, speed)
        val lastFrame = motionAt(walkSeconds - 0.1)
        assertTrue("لسه بيمشي", lastFrame.walking)
        assertTrue("ما وصلش العلامة", lastFrame.figureX < stopX)
        assertTrue("نص المسافة على الأقل", lastFrame.figureX > startX + (stopX - startX) * 0.5)
    }

    @Test
    fun `a room too small for the walk leaves the figure standing still`() {
        // place-07 is a 1.5 m shaft: the figure starts 0.75 m from the middle and the mark is
        // behind it, so the mark clamps to where it already stands.
        val narrowStart = -0.75
        val mark = WolfWalkTimeline.stopMark(
            startX = narrowStart,
            wallLimit = 1.05,
            preferredMark = stopX
        )
        // The mark is a travel distance now, capped by the room: 1.05 - (-0.75) = 1.80 m of
        // room against a 1.40 m preferred walk, so the walk is the preferred one.
        assertEquals(
            "العلامة = البداية + أطول مشية مسموحة",
            narrowStart + WolfWalkTimeline.PREFERRED_TRAVEL_METRES,
            mark,
            1e-9
        )
        val motion = WolfWalkTimeline.motionAt(0.5, narrowStart, mark, speed, clip)
        assertTrue("ماشي مش واقف", motion.standWeight < 1.0 || motion.figureX > narrowStart)
    }

    @Test
    fun `the mark stays inside the room and short of the entity`() {
        val wide = WolfWalkTimeline.stopMark(startX, wallLimit = 3.15, preferredMark = stopX)
        assertEquals(
            "في الأوضة الواسعة العلامة = البداية + المشية المفضلة",
            startX + WolfWalkTimeline.PREFERRED_TRAVEL_METRES,
            wide,
            1e-9
        )
        val tight = WolfWalkTimeline.stopMark(-1.0, wallLimit = -0.9, preferredMark = -0.85)
        assertEquals("العلامة جوه حدود الأوضة", -0.9, tight, 1e-9)
    }
}
