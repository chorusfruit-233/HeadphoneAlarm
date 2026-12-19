package com.headphonealarm.keepalive

import com.headphonealarm.BuildConfig
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import android.util.Log
import com.headphonealarm.data.SettingsRepository
import com.headphonealarm.util.AlarmPermissions
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class ShizukuStatus { NOT_RUNNING, OUTDATED, PERMISSION_REQUIRED, PERMISSION_DENIED, READY }
enum class WatchdogStatus { IDLE, STARTING, ACTIVE, FAILED }

data class KeepAliveState(
    val status: ShizukuStatus = ShizukuStatus.NOT_RUNNING,
    val exempt: Boolean = false,
    val changing: Boolean = false,
    val failed: Boolean = false,
    val keepAliveEnabled: Boolean = false,
    val savingKeepAlive: Boolean = false,
    val keepAliveSaveFailed: Boolean = false,
    val watchdog: WatchdogStatus = WatchdogStatus.IDLE
)

class ShizukuKeepAlive(private val context: Context, private val settings: SettingsRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(KeepAliveState())
    val state = mutableState.asStateFlow()
    private var uiVisible = false
    private var settingsObserver: Job? = null

    init {
        Shizuku.addBinderReceivedListenerSticky {
            refresh()
            startWatchdogIfRequested()
        }
        Shizuku.addBinderDeadListener { refresh() }
        Shizuku.addRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQUEST_PERMISSION) {
                refresh()
                startWatchdogIfRequested()
            }
        }
        refresh()
        observeSettings()
    }

    private fun observeSettings() {
        if (settingsObserver?.isActive == true) return
        settingsObserver = scope.launch {
            try {
                settings.keepAliveEnabled.collect { enabled ->
                    mutableState.update { it.copy(keepAliveEnabled = enabled, keepAliveSaveFailed = false) }
                    startWatchdogIfRequested()
                }
            } catch (error: IOException) {
                Log.w(TAG, "Could not read keep-alive settings", error)
                mutableState.update { it.copy(keepAliveSaveFailed = true) }
            }
        }
    }

    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        if (visible) {
            refresh()
            // DataStore may have been temporarily unavailable, e.g. before the user unlocked.
            observeSettings()
            startWatchdogIfRequested()
        }
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        val current = state.value
        if (current.savingKeepAlive || (enabled && current.status != ShizukuStatus.READY)) return
        mutableState.update { it.copy(savingKeepAlive = true, keepAliveSaveFailed = false) }
        scope.launch {
            try {
                settings.setKeepAliveEnabled(enabled)
                mutableState.update { it.copy(keepAliveEnabled = enabled) }
                if (!enabled) {
                    context.stopService(Intent(context, AlarmKeepAliveService::class.java))
                    updateWatchdog(WatchdogStatus.IDLE)
                }
            } catch (error: IOException) {
                Log.w(TAG, "Could not save keep-alive settings", error)
                mutableState.update { it.copy(keepAliveSaveFailed = true) }
            } finally {
                mutableState.update { it.copy(savingKeepAlive = false) }
            }
            if (enabled) startWatchdogIfRequested()
        }
    }

    fun startWatchdogIfRequested() {
        val current = state.value
        if (!uiVisible || !current.keepAliveEnabled || current.savingKeepAlive ||
            current.status != ShizukuStatus.READY ||
            current.watchdog == WatchdogStatus.STARTING || current.watchdog == WatchdogStatus.ACTIVE
        ) return

        updateWatchdog(WatchdogStatus.STARTING)
        try {
            AlarmKeepAliveService.start(context)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not start the keep-alive foreground service", error)
            updateWatchdog(WatchdogStatus.FAILED)
        }
    }

    internal fun updateWatchdog(status: WatchdogStatus) {
        mutableState.update { it.copy(watchdog = status) }
    }

    fun refresh() {
        val status = try {
            when {
                !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
                Shizuku.isPreV11() || Shizuku.getVersion() < 12 -> ShizukuStatus.OUTDATED
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuStatus.READY
                Shizuku.shouldShowRequestPermissionRationale() -> ShizukuStatus.PERMISSION_DENIED
                else -> ShizukuStatus.PERMISSION_REQUIRED
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not read Shizuku status", error)
            ShizukuStatus.NOT_RUNNING
        }
        val exempt = AlarmPermissions.isIgnoringBatteryOptimizations(context)
        mutableState.update { it.copy(status = status, exempt = exempt) }
    }

    fun requestPermission() {
        refresh()
        if (state.value.status != ShizukuStatus.PERMISSION_REQUIRED) return
        try {
            Shizuku.requestPermission(REQUEST_PERMISSION)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not request Shizuku permission", error)
            refresh()
        }
    }

    fun setExempt(enabled: Boolean) {
        refresh()
        val current = state.value
        if (current.status != ShizukuStatus.READY || current.changing || current.exempt == enabled) return
        mutableState.update { it.copy(changing = true, failed = false) }
        scope.launch {
            try {
                if (!changeExemption(enabled)) Log.w(TAG, "Shizuku could not change the exemption")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not change the battery optimization exemption", error)
            } finally {
                refresh()
                mutableState.update { it.copy(changing = false, failed = it.exempt != enabled) }
            }
        }
    }

    private suspend fun changeExemption(enabled: Boolean): Boolean {
        val args = Shizuku.UserServiceArgs(ComponentName(context, BatteryExemptionService::class.java))
            .processNameSuffix("battery_exemption")
            .version(BuildConfig.VERSION_CODE)
            .daemon(false)
        val service = CompletableDeferred<IBatteryExemptionService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service.complete(IBatteryExemptionService.Stub.asInterface(binder))
            }

            override fun onServiceDisconnected(name: ComponentName) {
                service.completeExceptionally(DeadObjectException())
            }
        }

        try {
            Shizuku.bindUserService(args, connection)
            val remote = withTimeoutOrNull(10_000) { service.await() } ?: return false
            return withContext(Dispatchers.IO) { remote.setExempt(enabled) }
        } finally {
            runCatching { Shizuku.unbindUserService(args, null, true) }
                .onFailure { Log.w(TAG, "Could not stop the Shizuku UserService", it) }
            // The remove=true call leaves the SDK's cached connection until Binder death arrives.
            runCatching { Shizuku.unbindUserService(args, connection, false) }
                .onFailure { Log.w(TAG, "Could not detach the Shizuku UserService", it) }
        }
    }

    private companion object {
        const val TAG = "ShizukuKeepAlive"
        const val REQUEST_PERMISSION = 100
    }
}
