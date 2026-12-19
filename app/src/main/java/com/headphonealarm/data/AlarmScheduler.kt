package com.headphonealarm.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.util.Log
import com.headphonealarm.receiver.AlarmReceiver
import com.headphonealarm.ui.MainActivity

/**
 * 负责把闹钟写入系统 AlarmManager。
 *
 * 优先使用 [AlarmManager.setAlarmClock]，它是最可靠的精确闹钟接口，
 * 并且会在系统状态栏显示下一次闹钟图标；无精确闹钟权限时改用允许在空闲模式下触发的非精确闹钟。
 */
class AlarmScheduler(private val context: Context) {

    private val alarmManager: AlarmManager =
        context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

    /** 为单条闹钟安排下一次触发 */
    fun schedule(alarm: AlarmItem): Boolean {
        if (!alarm.enabled) return cancelRegular(alarm)
        return register(alarm, alarm.regularAt ?: alarm.nextTriggerTime(), snooze = false)
    }

    /** 使用持久化的绝对时间注册贪睡，开机恢复不能从恢复时刻重新计时。 */
    fun scheduleSnooze(alarm: AlarmItem, triggerAt: Long, snoozeToken: Long = triggerAt): Boolean =
        register(alarm, triggerAt, snooze = true, snoozeToken = snoozeToken)

    fun cancelRegular(alarm: AlarmItem): Boolean = cancelPending(alarm, snooze = false)

    fun cancelSnooze(alarm: AlarmItem): Boolean = cancelPending(alarm, snooze = true)

    private fun cancelPending(alarm: AlarmItem, snooze: Boolean): Boolean = runCatching {
        val pending = PendingIntent.getBroadcast(
            context, alarm.id.toInt(), triggerIntent(alarm, snooze),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pending != null) {
            alarmManager.cancel(pending)
            pending.cancel()
        }
    }.onFailure { Log.e(TAG, "闹钟取消失败 id=${alarm.id} snooze=$snooze", it) }.isSuccess

    private fun register(alarm: AlarmItem, triggerAt: Long, snooze: Boolean, snoozeToken: Long = 0L): Boolean {
        return runCatching {
            val pending = PendingIntent.getBroadcast(
                context, alarm.id.toInt(), triggerIntent(alarm, snooze, snoozeToken),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (canScheduleExact()) {
                try {
                    alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent()), pending)
                    return@runCatching
                } catch (denied: SecurityException) {
                    // Exact-alarm access may have changed between the check and registration.
                    Log.w(TAG, "精确闹钟权限不可用，改用非精确提醒", denied)
                }
            }
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        }.onFailure { Log.e(TAG, "闹钟注册失败 triggerAt=$triggerAt", it) }.isSuccess
    }

    private fun showIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        SHOW_REQUEST_CODE,
        // AlarmClockInfo 的 showIntent 会在尚未触发时由系统闹钟图标调用。
        // 此时没有响铃服务，打开响铃页只会显示“闹钟已结束”。
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun triggerIntent(alarm: AlarmItem, snooze: Boolean, snoozeAt: Long = 0L): Intent =
        Intent(context, AlarmReceiver::class.java).apply {
            action = if (snooze) AlarmReceiver.ACTION_SNOOZE_FIRE else AlarmReceiver.ACTION_FIRE
            val base = "hpalarm://alarm/${alarm.id}".toUri()
            // Generation zero and snoozes retain the PendingIntent identities used by older releases.
            data = if (snooze || alarm.regularGeneration == 0L) base
                else Uri.withAppendedPath(base, alarm.regularGeneration.toString())
            putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarm.id)
            if (snooze) putExtra(AlarmReceiver.EXTRA_SNOOZE_AT, snoozeAt)
            else putExtra(AlarmReceiver.EXTRA_REGULAR_GENERATION, alarm.regularGeneration)
        }

    private companion object {
        const val TAG = "AlarmScheduler"
        const val SHOW_REQUEST_CODE = 0x5A11
    }
}
