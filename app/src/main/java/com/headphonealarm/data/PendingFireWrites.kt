package com.headphonealarm.data

import java.io.IOException

/** Used under AlarmOperations' mutex. Retains at most one uncommitted playback transition per alarm. */
internal class PendingFireWrites(
    private val persist: suspend (AlarmItem) -> Unit,
    private val onFailure: (Long, IOException) -> Unit
) {
    private data class Change(val stored: AlarmItem, val consumed: AlarmItem)
    private val changes = mutableMapOf<Long, Change>()
    val ids: Set<Long> get() = changes.keys

    fun forget(id: Long) { changes.remove(id) }

    suspend fun effective(stored: AlarmItem): AlarmItem {
        val change = changes[stored.id] ?: return stored
        if (stored != change.stored) {
            // The original write may have committed, or a newer edit may have replaced it.
            forget(stored.id)
            return stored
        }
        writeConsumed(stored, change.consumed)
        return change.consumed
    }

    suspend fun writeConsumed(before: AlarmItem, consumed: AlarmItem) {
        try {
            persist(consumed)
            forget(before.id)
        } catch (error: IOException) {
            val stored = changes[before.id]?.stored ?: before
            changes[before.id] = Change(stored, consumed)
            onFailure(before.id, error)
        }
    }
}
