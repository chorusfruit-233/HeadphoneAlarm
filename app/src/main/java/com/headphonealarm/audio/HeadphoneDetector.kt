package com.headphonealarm.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * 耳机（含蓝牙及明确报告为耳机的 USB / Type-C 设备）识别工具。
 *
 * 通过 [AudioManager.getDevices] 枚举当前所有**输出**设备并判断类型，
 * 不使用已废弃的 `isWiredHeadsetOn`（在部分机型上恒为 false）。
 */
class HeadphoneDetector(context: Context) {

    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(AudioManager::class.java)

    private val mainHandler = Handler(Looper.getMainLooper())

    @Suppress("InlinedApi")
    private val priority = intArrayOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET
    )

    // A generic USB device may be a speaker or DAC. Only an explicit USB headset is accepted.
    private fun isHeadphone(device: AudioDeviceInfo): Boolean = device.isSink && device.type in priority

    private fun outputs(): Array<AudioDeviceInfo> = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    }.getOrElse { emptyArray() }

    /** 拔出后播放器可能仍报告旧设备。每次核对实际路由都重新读取输出列表。 */
    internal fun isHeadphoneRoute(routed: List<AudioDeviceInfo>): Boolean {
        if (routed.isEmpty()) return false
        val available = outputs()
        return allRoutesConnected(routed) { route ->
            isHeadphone(route) && available.any { it.id == route.id && isHeadphone(it) }
        }
    }

    /** 先选有线耳机，再选已识别的蓝牙输出。 */
    fun findHeadphone(): AudioDeviceInfo? {
        val available = outputs()
        for (type in priority) {
            available.firstOrNull { it.isSink && it.type == type }?.let { return it }
        }
        return null
    }

    data class OutputStatus(val connected: Boolean, val summary: String)

    fun outputStatus(): OutputStatus {
        val available = outputs()
        val summary = if (available.isEmpty()) "无可用输出设备" else {
            available.joinToString("、") { "${it.productName}(type=${it.type})" }
        }
        return OutputStatus(available.any(::isHeadphone), summary)
    }

    /** 首页状态与设备诊断共用同一快照，也刷新扬声器、USB 音箱等输出的变化。 */
    fun observeOutputs(onChanged: (OutputStatus) -> Unit): Registration {
        var previous: OutputStatus? = null
        fun refresh() {
            val current = outputStatus()
            if (current != previous) {
                previous = current
                onChanged(current)
            }
        }
        val registration = observeDeviceChanges { devices, _ ->
            if (devices.any { it.isSink }) refresh()
        }
        refresh()
        return registration
    }

    fun register(callback: Callback): Registration = observeDeviceChanges { devices, added ->
        if (devices.any(::isHeadphone)) {
            if (added) callback.onHeadphoneConnected() else callback.onHeadphoneDisconnected()
        }
    }

    private fun observeDeviceChanges(onChange: (Array<out AudioDeviceInfo>, Boolean) -> Unit): Registration {
        var active = true
        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (active) onChange(addedDevices, true)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (active) onChange(removedDevices, false)
            }
        }
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        return Registration {
            if (active) {
                active = false
                audioManager.unregisterAudioDeviceCallback(deviceCallback)
            }
        }
    }

    interface Callback {
        fun onHeadphoneConnected()
        fun onHeadphoneDisconnected() = Unit
    }

    fun interface Registration {
        fun release()
    }
}

/** An empty route is unknown. A mirrored output is private only when every destination qualifies. */
internal inline fun <T> allRoutesConnected(routed: List<T>, connectedHeadphone: (T) -> Boolean): Boolean =
    routed.isNotEmpty() && routed.all(connectedHeadphone)
