package com.headphonealarm.ui.list

import com.headphonealarm.data.AlarmItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlarmListScheduleTest {
    private val disabled = AlarmItem(id = 1L, hour = 7, minute = 30)
    private val now = 10 * 60_000L + 12_345L

    @Test
    fun disabledAlarmsNeedNoCountdownRefresh() {
        val schedule = AlarmListSchedule(listOf(disabled), now)
        assertNull(schedule.earliest)
        assertNull(schedule.refreshAfterMillis)
    }

    @Test
    fun offMinuteSnoozeUpdatesWhenItsDisplayedCountdownChanges() {
        val target = now + 80_500L
        val snoozed = disabled.copy(snoozedUntil = target, consumedByFire = true)
        val regular = disabled.copy(id = 2L, enabled = true)
        val schedule = AlarmListSchedule(listOf(regular, snoozed), now)
        assertEquals(target, schedule.nextById[snoozed.id])
        assertEquals(minOf(target, regular.nextTriggerTime(now)), schedule.earliest)
        assertEquals(20_501L, schedule.refreshAfterMillis)
    }

    @Test
    fun overdueRegisteredOccurrenceSwitchesToNextDateAfterGrace() {
        val regular = disabled.copy(enabled = true, regularAt = now)
        val deadline = now + AlarmItem.SNOOZE_RECOVERY_GRACE_MS
        val grace = AlarmListSchedule(listOf(regular), deadline)
        assertEquals(now, grace.earliest)
        assertEquals(1L, grace.refreshAfterMillis)
        assertEquals(regular.nextTriggerTime(deadline + 1), AlarmListSchedule(listOf(regular), deadline + 1).earliest)
    }

    @Test
    fun expiredOneShotSnoozeIsRemovedAfterItsGracePeriod() {
        val snoozed = disabled.copy(snoozedUntil = now, consumedByFire = true)
        val deadline = now + AlarmItem.SNOOZE_RECOVERY_GRACE_MS
        val grace = AlarmListSchedule(listOf(snoozed), deadline)
        assertEquals(now, grace.earliest)
        assertEquals(1L, grace.refreshAfterMillis)
        val expired = AlarmListSchedule(listOf(snoozed), deadline + 1)
        assertNull(expired.earliest)
        assertNull(expired.refreshAfterMillis)
    }
}
