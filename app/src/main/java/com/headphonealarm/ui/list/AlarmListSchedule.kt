package com.headphonealarm.ui.list

import com.headphonealarm.data.AlarmItem

private const val MINUTE_MILLIS = 60_000L

/** Shared by the summary and the rows so a repeating alarm's next date is calculated only once. */
internal class AlarmListSchedule(alarms: List<AlarmItem>, val now: Long) {
    val nextById = buildMap {
        for (alarm in alarms) {
            alarm.nextScheduledTime(now)?.let { put(alarm.id, it) }
        }
    }
    val earliest = nextById.values.minOrNull()

    // Snoozes can fall between whole minutes. Refresh when a displayed countdown, date or
    // snooze validity changes, including when an already-fired one-shot's last snooze expires.
    val refreshAfterMillis: Long? = if (earliest == null) null else {
        var wait = MINUTE_MILLIS - now.mod(MINUTE_MILLIS) + 1
        for (alarm in alarms) {
            val target = nextById[alarm.id] ?: continue
            val remaining = target - now
            wait = if (remaining > 0L) {
                minOf(wait, remaining, remaining % MINUTE_MILLIS + 1)
            } else {
                minOf(wait, AlarmItem.SNOOZE_RECOVERY_GRACE_MS + remaining + 1)
            }
        }
        wait
    }
}
