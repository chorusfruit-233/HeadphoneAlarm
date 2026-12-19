package com.headphonealarm.data

import android.content.Context
import android.util.Log
import com.headphonealarm.util.RingtoneImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Serialize database changes with the matching AlarmManager operation. A UI coroutine can be
 * cancelled after DataStore commits, so a started mutation must finish scheduling as well.
 */
class AlarmOperations(
    private val context: Context,
    private val repository: AlarmRepository,
    private val scheduler: AlarmScheduler
) {
    private val mutex = Mutex()
    private val fireWrites = PendingFireWrites(repository::upsert) { id, error ->
        Log.w(TAG, "闹钟触发已验证，记账写入将重试 id=$id", error)
    }
    private val _failedScheduleIds = MutableStateFlow<Set<Long>>(emptySet())
    private val pendingRegularCancellations = mutableSetOf<AlarmItem>()
    /** Persistence may succeed even if the OS refuses to register/cancel an alarm. */
    val failedScheduleIds: StateFlow<Set<Long>> = _failedScheduleIds.asStateFlow()

    private val failedRegular = mutableSetOf<Long>()
    private val failedSnooze = mutableSetOf<Long>()

    private fun reportSchedule(id: Long, regular: Boolean? = null, snooze: Boolean? = null) {
        regular?.let { if (it) failedRegular.remove(id) else failedRegular.add(id) }
        snooze?.let { if (it) failedSnooze.remove(id) else failedSnooze.add(id) }
        publishFailures()
    }

    private fun publishFailures() {
        _failedScheduleIds.value = failedRegular + failedSnooze + fireWrites.ids + pendingRegularCancellations.map { it.id }
    }

    private suspend fun effectiveAlarm(id: Long): AlarmItem? {
        val stored = repository.getById(id)
        if (id !in fireWrites.ids) return stored
        val alarm = stored?.let { fireWrites.effective(it) }
        if (stored == null) fireWrites.forget(id)
        publishFailures()
        return alarm
    }

    private suspend fun saveUserChange(alarm: AlarmItem) {
        repository.upsert(alarm)
        fireWrites.forget(alarm.id)
    }

    suspend fun create(item: AlarmItem): Long = committed {
        val nextId = maxOf(
            System.currentTimeMillis(),
            (repository.alarms.first().maxOfOrNull { it.id } ?: 0L) + 1L
        )
        val newItem = item.copy(id = nextId, snoozedUntil = null, consumedByFire = false).newRegularSchedule()
        repository.upsert(newItem)
        if (newItem.enabled) reportSchedule(newItem.id, regular = scheduler.schedule(newItem))
        newItem.id
    }

    suspend fun save(item: AlarmItem, preserveEnabled: Boolean = false) = committed {
        val old = checkNotNull(effectiveAlarm(item.id)) { "闹钟已被删除" }
        // Editing an alarm invalidates any pending snooze, including an already-consumed
        // one-shot alarm whose regular enabled switch is now off.
        val current = item.copy(
            enabled = if (preserveEnabled) old.enabled else item.enabled,
            regularGeneration = old.regularGeneration,
            snoozedUntil = null,
            consumedByFire = false
        ).newRegularSchedule()
        replaceAlarm(old, current)
        if (old.ringtoneUri != current.ringtoneUri) cleanupUnreferenced(listOfNotNull(old.ringtoneUri))
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = committed {
        val old = effectiveAlarm(id) ?: return@committed
        val current = old.copy(enabled = enabled, snoozedUntil = null, consumedByFire = false).newRegularSchedule()
        replaceAlarm(old, current)
    }

    private suspend fun replaceAlarm(old: AlarmItem, current: AlarmItem) {
        saveUserChange(current)
        val regularUpdated = updateRegular(old, current)
        val snoozeCancelled = scheduler.cancelSnooze(current)
        reportSchedule(current.id, regular = regularUpdated, snooze = snoozeCancelled)
    }

    private fun cancelRegular(alarm: AlarmItem): Boolean {
        val cancelled = scheduler.cancelRegular(alarm)
        if (cancelled) pendingRegularCancellations.remove(alarm) else pendingRegularCancellations.add(alarm)
        return cancelled
    }

    private fun updateRegular(old: AlarmItem, current: AlarmItem): Boolean {
        // Re-registering the same occurrence replaces it atomically in AlarmManager.
        val scheduled = !current.enabled || scheduler.schedule(current)
        val needsCancel = !current.enabled || old.regularGeneration != current.regularGeneration
        val cancelled = !needsCancel || cancelRegular(old)
        return scheduled && cancelled
    }

    suspend fun delete(id: Long) = committed {
        val old = effectiveAlarm(id) ?: return@committed
        repository.remove(id)
        fireWrites.forget(id)
        val regularCancelled = cancelRegular(old)
        val snoozeCancelled = scheduler.cancelSnooze(old)
        reportSchedule(id, regular = regularCancelled, snooze = snoozeCancelled)
        cleanupUnreferenced(listOfNotNull(old.ringtoneUri))
    }

    suspend fun rescheduleAll(wallClockChanged: Boolean = false) = committed {
        val now = System.currentTimeMillis()
        val stored = repository.alarms.first().map { fireWrites.effective(it) }
        val recovered = stored.map { old ->
            val regular = old.restoreRegular(now, wallClockChanged)
            if (old.snoozedUntil != null && old.activeSnoozeTime(now) == null) regular.copy(snoozedUntil = null)
            else regular
        }
        // Commit all recovered tokens before an immediately due alarm can be delivered.
        val changed = recovered.filterIndexed { index, item -> item != stored[index] }
        if (changed.isNotEmpty()) {
            repository.updateSchedules(changed)
            changed.forEach { fireWrites.forget(it.id) }
        }
        val deletedSnoozes = failedSnooze - stored.map { it.id }.toSet()
        failedSnooze.clear()
        failedRegular.clear()
        pendingRegularCancellations.toList().forEach(::cancelRegular)
        recovered.forEachIndexed { index, alarm ->
            val regularUpdated = updateRegular(stored[index], alarm)
            val until = alarm.snoozedUntil
            val trigger = alarm.snoozeTriggerTime(now)
            val snoozeUpdated = if (until != null && trigger != null) scheduler.scheduleSnooze(alarm, trigger, until)
                else scheduler.cancelSnooze(alarm)
            if (!regularUpdated) failedRegular.add(alarm.id)
            if (!snoozeUpdated) failedSnooze.add(alarm.id)
        }
        // Deleted rows can still have a snooze cancellation waiting for retry.
        deletedSnoozes.forEach { id ->
            if (!scheduler.cancelSnooze(AlarmItem(id = id, hour = 0, minute = 0))) failedSnooze.add(id)
        }
        publishFailures()
    }

    /** Read, validate and consume the exact occurrence in the same transaction as UI changes. */
    suspend fun consumeRegular(id: Long, generation: Long): AlarmItem? = committed {
        val old = effectiveAlarm(id) ?: return@committed null
        val current = old.afterRegularFire(generation, System.currentTimeMillis()) ?: return@committed null
        fireWrites.writeConsumed(old, current)
        reportSchedule(id, regular = updateRegular(old, current))
        current
    }

    /** Store first, then register. Roll back a failed registration so no phantom snooze is shown. */
    suspend fun snooze(fired: AlarmItem): Long? = committed {
        val current = effectiveAlarm(fired.id) ?: return@committed null
        if (current.copy(
                enabled = fired.enabled,
                snoozedUntil = fired.snoozedUntil,
                consumedByFire = fired.consumedByFire
            ) != fired || (!current.enabled && !current.consumedByFire)
        ) {
            return@committed null
        }
        val until = System.currentTimeMillis() + fired.snoozeMinutes.coerceIn(1, 60) * 60_000L
        saveUserChange(current.copy(snoozedUntil = until))
        if (!scheduler.scheduleSnooze(current, until)) {
            saveUserChange(current)
            // 新旧贪睡共享 PendingIntent 身份。失败后要还原旧触发及其原始令牌，
            // 不能只恢复磁盘记录，否则 OS 中可能仍有携带新令牌的旧闹钟。
            val restored = current.snoozedUntil?.let { oldUntil ->
                current.snoozeTriggerTime()?.let { trigger ->
                    scheduler.scheduleSnooze(current, trigger, oldUntil)
                } ?: scheduler.cancelSnooze(current)
            } ?: scheduler.cancelSnooze(current)
            reportSchedule(fired.id, snooze = restored)
            return@committed null
        }
        reportSchedule(fired.id, snooze = true)
        until
    }

    /** A stale/cancelled PendingIntent must not ring an edited, disabled or deleted alarm. */
    suspend fun consumeSnooze(id: Long, until: Long, receivedAt: Long = System.currentTimeMillis()): AlarmItem? = committed {
        if (until <= 0L) return@committed null
        val current = effectiveAlarm(id) ?: return@committed null
        val consumed = current.afterSnoozeFire(until, receivedAt) ?: return@committed null
        fireWrites.writeConsumed(current, consumed)
        reportSchedule(id, snooze = scheduler.cancelSnooze(current))
        consumed
    }

    /** 只撤销本次贪睡；不得误删该 ID 之后产生的新贪睡。 */
    suspend fun cancelSnooze(id: Long, until: Long) = committed {
        val current = effectiveAlarm(id) ?: return@committed
        if (current.snoozedUntil != until) return@committed
        saveUserChange(current.copy(snoozedUntil = null))
        reportSchedule(id, snooze = scheduler.cancelSnooze(current))
    }

    suspend fun cleanupRingtones(uris: List<String>) = committed {
        cleanupUnreferenced(uris)
    }

    private suspend fun cleanupUnreferenced(uris: List<String>) {
        if (uris.isEmpty()) return
        // File housekeeping must not turn an already committed save/delete into a UI failure.
        try {
            val referenced = repository.alarms.first().mapNotNull { it.ringtoneUri }.toSet()
            withContext(Dispatchers.IO) {
                uris.forEach { RingtoneImporter.deleteOwnedRingtone(context, it, referenced) }
            }
        } catch (error: Exception) {
            Log.w(TAG, "铃声清理失败，将在下次清理时重试", error)
        }
    }

    private suspend inline fun <T> committed(crossinline block: suspend () -> T): T =
        withContext(Dispatchers.IO + NonCancellable) { mutex.withLock { block() } }

    private companion object {
        const val TAG = "AlarmOperations"
    }
}

private const val SNOOZE_EARLY_TOLERANCE_MS = 60_000L

internal fun AlarmItem.afterSnoozeFire(until: Long, receivedAt: Long): AlarmItem? {
    if (activeSnoozeTime(receivedAt) != until || until > receivedAt + SNOOZE_EARLY_TOLERANCE_MS) return null
    return copy(snoozedUntil = null)
}
