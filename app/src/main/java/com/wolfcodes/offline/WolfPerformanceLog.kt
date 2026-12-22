package com.wolfcodes.offline

import org.json.JSONObject

/**
 * The production measurements the plan asks for (item 9.12).
 *
 * A film that renders is not a film that can be produced: the numbers that decide whether a
 * phone can make one are asset load time, scene build time, per-frame render time, memory and
 * the export's own wall clock. This records them as they happen and writes them next to the film,
 * so a claim about performance is a number from a run and not an impression.
 *
 * It is deliberately small and allocation-light: a long array per stage, a summary at the end,
 * and no logging inside the frame loop.
 */
internal object WolfPerformanceLog {

    const val VERSION = "wolf-perf-v1"

    /** Samples kept per stage: enough for a whole film's frames, bounded so it cannot grow. */
    private const val CAPACITY = 8192

    private class Stage(val name: String) {
        val nanos = LongArray(CAPACITY)
        var count = 0
        fun add(value: Long) {
            if (count < CAPACITY) nanos[count] = value
            count += 1
        }
        fun sorted(): LongArray {
            val copy = nanos.copyOf(minOf(count, CAPACITY))
            copy.sort()
            return copy
        }
    }

    private val stages = LinkedHashMap<String, Stage>()
    private var startedAtNanos = 0L

    fun start() {
        stages.clear()
        startedAtNanos = System.nanoTime()
    }

    fun record(stage: String, nanos: Long) {
        stages.getOrPut(stage) { Stage(stage) }.add(nanos)
    }

    /** Times [block] into [stage] and returns its result. */
    fun <T> measure(stage: String, block: () -> T): T {
        val begin = System.nanoTime()
        try {
            return block()
        } finally {
            record(stage, System.nanoTime() - begin)
        }
    }

    fun summary(): String {
        val root = JSONObject()
        root.put("version", VERSION)
        root.put("wallClockMs", (System.nanoTime() - startedAtNanos) / 1_000_000L)
        root.put("heapUsedBytes", Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() })
        root.put("heapMaxBytes", Runtime.getRuntime().maxMemory())
        val body = JSONObject()
        stages.forEach { (name, stage) ->
            val sorted = stage.sorted()
            val entry = JSONObject()
            entry.put("count", stage.count)
            if (sorted.isNotEmpty()) {
                entry.put("minMs", sorted.first() / 1_000_000.0)
                entry.put("p50Ms", sorted[sorted.size / 2] / 1_000_000.0)
                entry.put("p95Ms", sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)] / 1_000_000.0)
                entry.put("maxMs", sorted.last() / 1_000_000.0)
                entry.put("totalMs", sorted.sum() / 1_000_000.0)
            }
            body.put(name, entry)
        }
        root.put("stages", body)
        return root.toString(2)
    }
}
