package com.headphonealarm.data

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingFireWritesTest {
    private val alarm = AlarmItem(id = 7, hour = 8, minute = 0, enabled = true, regularGeneration = 9)

    @Test
    fun failedWriteAllowsOneValidatedFireAndRetriesWithoutReplaying() = runBlocking {
        var stored = alarm
        var writable = false
        val writes = PendingFireWrites({ next ->
            if (!writable) throw IOException("full")
            stored = next
        }) { _, _ -> }
        val consumed = alarm.afterRegularFire(9, 0L)!!
        writes.writeConsumed(stored, consumed)
        assertEquals(alarm, stored)
        val effective = writes.effective(stored)
        assertEquals(consumed, effective)
        assertNull(effective.afterRegularFire(9, 0L))
        assertEquals(setOf(alarm.id), writes.ids)

        writable = true
        assertEquals(consumed, writes.effective(stored))
        assertEquals(consumed, stored)
        assertTrue(writes.ids.isEmpty())
    }

    @Test
    fun failedRegularAndSnoozeWritesMergeUntilStorageRecovers() = runBlocking {
        val until = 180_000L
        var stored = alarm.copy(snoozedUntil = until)
        var writable = false
        val writes = PendingFireWrites({ next ->
            if (!writable) throw IOException("full")
            stored = next
        }) { _, _ -> }
        val fired = stored.afterRegularFire(9, 0L)!!
        writes.writeConsumed(stored, fired)
        val effective = writes.effective(stored)
        val consumed = effective.afterSnoozeFire(until, receivedAt = until)!!
        writes.writeConsumed(effective, consumed)
        assertNull(writes.effective(stored).afterSnoozeFire(until, receivedAt = until))

        writable = true
        writes.effective(stored)
        assertTrue(stored.consumedByFire)
        assertNull(stored.snoozedUntil)
        assertTrue(writes.ids.isEmpty())
    }

    @Test
    fun pendingWriteCannotOverwriteANewerStoredEdit() = runBlocking {
        var attempts = 0
        val writes = PendingFireWrites({
            attempts++
            throw IOException("full")
        }) { _, _ -> }
        writes.writeConsumed(alarm, alarm.afterRegularFire(9, 0L)!!)
        val edited = alarm.copy(hour = 12, regularGeneration = 10)
        assertEquals(edited, writes.effective(edited))
        assertEquals(1, attempts)
        assertTrue(writes.ids.isEmpty())
    }

    @Test
    fun queuedSnoozeTestsItsActualDeliveryTimeAndCurrentToken() {
        val until = 500_000L
        val snoozed = alarm.copy(snoozedUntil = until)
        assertEquals(alarm, snoozed.afterSnoozeFire(until, receivedAt = until + 400))
        assertNull(snoozed.afterSnoozeFire(until, receivedAt = until + AlarmItem.SNOOZE_RECOVERY_GRACE_MS + 1))
        assertNull(snoozed.copy(snoozedUntil = until + 1000).afterSnoozeFire(until, receivedAt = until))
    }
}
