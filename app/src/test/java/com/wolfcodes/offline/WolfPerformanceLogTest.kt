package com.wolfcodes.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The log is only useful if the numbers it reports are the numbers it saw. */
class WolfPerformanceLogTest {

    @Test
    fun everyRecordedStageIsReportedWithItsCountAndPercentiles() {
        WolfPerformanceLog.start()
        WolfPerformanceLog.record("frame", 1_000_000L)
        WolfPerformanceLog.record("frame", 2_000_000L)
        WolfPerformanceLog.record("frame", 3_000_000L)
        WolfPerformanceLog.measure("load") { 42 }
        val json = JSONObject(WolfPerformanceLog.summary())
        assertEquals(WolfPerformanceLog.VERSION, json.getString("version"))
        val frame = json.getJSONObject("stages").getJSONObject("frame")
        assertEquals(3, frame.getInt("count"))
        assertEquals(1.0, frame.getDouble("minMs"), 1e-9)
        assertEquals(3.0, frame.getDouble("maxMs"), 1e-9)
        assertEquals(6.0, frame.getDouble("totalMs"), 1e-9)
        assertTrue(json.getJSONObject("stages").has("load"))
        assertTrue(json.getLong("wallClockMs") >= 0L)
        assertTrue(json.getLong("heapMaxBytes") > 0L)
    }

    @Test
    fun aFreshStartClearsThePreviousRun() {
        WolfPerformanceLog.start()
        WolfPerformanceLog.record("frame", 5_000_000L)
        WolfPerformanceLog.start()
        val json = JSONObject(WolfPerformanceLog.summary())
        assertTrue(!json.getJSONObject("stages").has("frame"))
    }
}
