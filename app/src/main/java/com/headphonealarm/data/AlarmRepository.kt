package com.headphonealarm.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.alarmDataStore: DataStore<Preferences> by preferencesDataStore(name = "alarm_store")

/**
 * 闹钟持久化仓库。整表以 JSON 形式存放，读多写少，避免引入数据库层的复杂度。
 */
class AlarmRepository(private val context: Context) {

    private val codec = AlarmListCodec()

    /** 全量闹钟列表（按时间排序） */
    val alarms: Flow<List<AlarmItem>> = context.alarmDataStore.data
        .map { prefs -> codec.decode(prefs[KEY_ALARMS]) }
        .flowOn(Dispatchers.Default)

    suspend fun getById(id: Long): AlarmItem? =
        alarms.first().firstOrNull { it.id == id }

    suspend fun upsert(item: AlarmItem) = mutate { list ->
        val index = list.indexOfFirst { it.id == item.id }
        if (index >= 0) list.toMutableList().also { it[index] = item } else list + item
    }

    suspend fun remove(id: Long) = mutate { list -> list.filterNot { it.id == id } }

    internal suspend fun updateSchedules(items: List<AlarmItem>) {
        val changes = items.associateBy { it.id }
        mutate { list -> list.map { changes[it.id] ?: it } }
    }

    suspend fun setSnoozedUntil(id: Long, until: Long?) = mutate { list ->
        list.map { if (it.id == id) it.copy(snoozedUntil = until) else it }
    }

    private suspend fun mutate(block: (List<AlarmItem>) -> List<AlarmItem>) {
        context.alarmDataStore.edit { prefs ->
            val current = codec.decode(prefs[KEY_ALARMS])
            prefs[KEY_ALARMS] = codec.encode(block(current))
        }
    }

    private companion object {
        val KEY_ALARMS = stringPreferencesKey("alarms_json")
    }
}

/** Keep a single sorted snapshot. A read always checks the actual DataStore value first. */
internal class AlarmListCodec {
    private data class Snapshot(val raw: String, val alarms: List<AlarmItem>)
    @Volatile private var cached: Snapshot? = null

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(alarms: List<AlarmItem>): String =
        json.encodeToString(alarms.sortedForDisplay())

    fun decode(raw: String?): List<AlarmItem> {
        if (raw == null) return emptyList()
        cached?.let { if (it.raw == raw) return it.alarms }
        // A corrupt/non-list value is NOT an empty alarm store. Failing the read also prevents
        // edit() from replacing the original bytes with a new list on the next mutation.
        val result = java.util.Collections.unmodifiableList(json.decodeFromString<List<AlarmItem>>(raw).sortedForDisplay())
        cached = Snapshot(raw, result)
        return result
    }

    private fun List<AlarmItem>.sortedForDisplay(): List<AlarmItem> =
        sortedWith(compareBy({ it.hour }, { it.minute }))
}
