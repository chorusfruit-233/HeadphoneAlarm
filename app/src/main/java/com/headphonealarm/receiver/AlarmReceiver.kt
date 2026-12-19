package com.headphonealarm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import com.headphonealarm.AlarmApp
import com.headphonealarm.service.AlarmRingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * 系统闹钟触发入口。立即拉起服务；服务读取并验证闹钟后负责更新重复状态。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE && intent.action != ACTION_SNOOZE_FIRE) return
        val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1L)
        if (alarmId <= 0L) return

        val appContext = context.applicationContext
        Log.i(TAG, "闹钟触发 id=$alarmId")

        // 第一步就持有桥接唤醒锁：前台服务只保证进程不被杀/不被冻结，但**不阻止 CPU 息屏后休眠**。
        // 服务侧会在 onStartCommand 同步持锁。若广播到服务之间 CPU 挂起，
        // 播放管线会卡在启动播放器之前——表现为「后台到点不响、切回前台点亮屏幕才响」。
        // 这里同步持锁桥接「闹钟触发 → 服务接管播放」，带超时自动释放，避免耗电泄漏。
        acquireBridgeWakeLock(appContext)

        // 同步拉起响铃服务；服务校验本次触发后负责显示全屏界面。
        // 小米/HyperOS 等 ROM 会在广播的异步阶段冻结进程，若把 startForegroundService
        // 放在 DataStore 读取之后，服务可能永远起不来——表现为「到点毫无反应」。
        val isSnooze = intent.action == ACTION_SNOOZE_FIRE
        val snoozeAt = intent.getLongExtra(EXTRA_SNOOZE_AT, 0L)
        val generation = intent.getLongExtra(EXTRA_REGULAR_GENERATION, 0L)
        if (!AlarmRingService.start(appContext, alarmId, isSnooze, snoozeAt, generation)) {
            // Neither service-start API was accepted. The service cannot consume this fire,
            // so record it here to disable a one-shot / reschedule a repeat / consume a
            // snooze token. Keep the broadcast alive briefly for the DataStore write, but
            // let the application-owned operation finish even if the receiver times out.
            val pending = goAsync()
            val accounting = AlarmApp.from(appContext).prepareQueuedFire(alarmId, isSnooze, snoozeAt, generation)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    withTimeout(ACCOUNTING_TIMEOUT_MS) { accounting.await() }
                } catch (error: Exception) {
                    Log.e(TAG, "响铃服务启动失败，触发记账未及时完成 id=$alarmId", error)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    companion object {
        private var bridgeWakeLock: PowerManager.WakeLock? = null

        @Synchronized
        private fun acquireBridgeWakeLock(context: Context) {
            runCatching {
                val lock = bridgeWakeLock ?: context.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, BRIDGE_WAKELOCK_TAG)
                    ?.apply { setReferenceCounted(false) } ?: return
                bridgeWakeLock = lock
                // Refresh the timeout for a burst of broadcasts without stacking independent locks.
                lock.acquire(BRIDGE_WAKELOCK_MS)
            }.onFailure { Log.e(TAG, "桥接唤醒锁获取失败", it) }
        }

        /** Called as soon as the ring service holds its own CPU wake lock. */
        @Synchronized
        internal fun releaseBridgeWakeLock() {
            val lock = bridgeWakeLock ?: return
            runCatching { if (lock.isHeld) lock.release() }
                .onFailure { Log.w(TAG, "桥接唤醒锁释放失败", it) }
            bridgeWakeLock = null
        }

        private const val TAG = "AlarmReceiver"
        const val ACTION_FIRE = "com.headphonealarm.action.ALARM_FIRE"
        const val ACTION_SNOOZE_FIRE = "com.headphonealarm.action.ALARM_SNOOZE_FIRE"
        const val EXTRA_ALARM_ID = "extra_alarm_id"
        const val EXTRA_SNOOZE_AT = "extra_snooze_at"
        const val EXTRA_REGULAR_GENERATION = "extra_regular_generation"
        private const val BRIDGE_WAKELOCK_TAG = "HeadphoneAlarm:alarm-fire-bridge"
        // 桥接时长：足够冷启动读盘 + 启动播放器；服务接管后由服务自己的唤醒锁续期
        private const val BRIDGE_WAKELOCK_MS = 60 * 1000L
        private const val ACCOUNTING_TIMEOUT_MS = 8_000L
    }
}
