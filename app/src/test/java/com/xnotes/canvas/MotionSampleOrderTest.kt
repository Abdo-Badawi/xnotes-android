package com.xnotes.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ordering rules for a rebuilt MotionEvent's historical samples.
 *
 * These exercise the pure sample-order helper only. They cannot construct a real Android
 * MotionEvent, so they do not prove the platform's addBatch() behaviour or the coordinates and
 * tool types of the rebuilt event; those still need device verification.
 */
class MotionSampleOrderTest {

    private data class Step(val source: Int, val time: Long)

    private fun order(
        historyTimes: LongArray,
        currentTime: Long,
        allowHistory: Boolean = true,
    ): List<Step> {
        val out = ArrayList<Step>()
        MotionSampleOrder.forEach(
            historySize = historyTimes.size,
            allowHistory = allowHistory,
            historicalTime = { h -> historyTimes[h] },
            currentTime = currentTime,
        ) { source, time -> out += Step(source, time) }
        return out
    }

    @Test
    fun noHistoryUsesOnlyTheCurrentSample() {
        assertEquals(
            listOf(Step(MotionSampleOrder.CURRENT, 40L)),
            order(longArrayOf(), 40L),
        )
    }

    @Test
    fun oneHistoricalSampleComesBeforeTheCurrentSample() {
        assertEquals(
            listOf(Step(0, 10L), Step(MotionSampleOrder.CURRENT, 40L)),
            order(longArrayOf(10L), 40L),
        )
    }

    @Test
    fun multipleHistoricalSamplesAreOldestToNewest() {
        assertEquals(
            listOf(
                Step(0, 10L),
                Step(1, 20L),
                Step(2, 30L),
                Step(MotionSampleOrder.CURRENT, 40L),
            ),
            order(longArrayOf(10L, 20L, 30L), 40L),
        )
    }

    @Test
    fun theOriginalCurrentSampleAndTimestampAreLast() {
        val plan = order(longArrayOf(10L, 20L), 40L)
        val last = plan.last()
        assertEquals(MotionSampleOrder.CURRENT, last.source)
        assertEquals(40L, last.time)
        assertEquals(1, plan.count { it.source == MotionSampleOrder.CURRENT })
    }

    @Test
    fun pointerTransitionEventsDoNotUseAddBatchHistory() {
        assertEquals(
            listOf(Step(MotionSampleOrder.CURRENT, 40L)),
            order(longArrayOf(10L, 20L), 40L, allowHistory = false),
        )
        assertEquals(
            listOf(Step(MotionSampleOrder.CURRENT, 40L)),
            order(longArrayOf(), 40L, allowHistory = false),
        )
    }

    @Test
    fun fastConsecutiveBatchesStayChronological() {
        val batches = listOf(
            longArrayOf(0L, 3L) to 6L,
            longArrayOf(9L, 12L) to 15L,
            longArrayOf(18L) to 21L,
        )
        val all = ArrayList<Step>()
        for ((history, current) in batches) all += order(history, current)

        assertEquals(listOf(0L, 3L, 6L, 9L, 12L, 15L, 18L, 21L), all.map { it.time })
        assertTrue(all.zipWithNext().all { (a, b) -> a.time < b.time })
        assertEquals(3, all.count { it.source == MotionSampleOrder.CURRENT })
    }
}
