package com.headphonealarm.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FireQueueTest {
    private val regular = FireRequest(42, false, 0, 1)

    @Test
    fun duplicatesDoNotChangeTheOriginalArrivalTimeOrSkipAQueuedSnooze() {
        val queue = FireQueue()
        val snooze = FireRequest(42, true, 120, 0)
        assertEquals(Delivery(regular, 100), queue.offer(regular, 100))
        assertNull(queue.offer(regular, 110))
        assertNull(queue.offer(snooze, 120))
        assertNull(queue.offer(snooze, 150))
        assertEquals(Delivery(snooze, 120), queue.advance())
        assertNull(queue.advance())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun staleDeliveryCannotSuppressNewGenerationOrOtherAlarm() {
        val queue = FireQueue()
        val other = regular.copy(id = 43)
        val edited = regular.copy(regularGeneration = 2)
        queue.offer(regular, 100)
        assertNull(queue.offer(other, 100))
        assertNull(queue.offer(edited, 101))
        assertEquals(other, queue.advance()?.request)
        assertEquals(edited, queue.advance()?.request)
        queue.clear()
        assertEquals(regular, queue.offer(regular, 200)?.request)
    }
}
