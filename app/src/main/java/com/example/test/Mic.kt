package com.example.test

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build

// Microphone choice, shared by Video and Dual. 0 means automatic.
object Mic {
    private const val BLE_HEADSET = 26
    private val names = mapOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC to "Phone",
        AudioDeviceInfo.TYPE_WIRED_HEADSET to "Wired",
        AudioDeviceInfo.TYPE_USB_DEVICE to "USB",
        AudioDeviceInfo.TYPE_USB_HEADSET to "USB headset",
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "Bluetooth",
        BLE_HEADSET to "Bluetooth LE")

    private fun audio(c: Context) = c.getSystemService(AudioManager::class.java)
    private fun prefs(c: Context) = c.getSharedPreferences("mic", Context.MODE_PRIVATE)

    // The chosen mic, or null if on automatic or it has been unplugged
    private fun chosen(c: Context): AudioDeviceInfo? {
        val type = prefs(c).getInt("type", 0)
        return audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == type }
    }

    fun name(c: Context) = chosen(c)?.let { names[it.type] } ?: "Auto"

    fun next(c: Context) {
        val types = listOf(0) + audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .map { it.type }.filter { it in names }.distinct()
        val current = chosen(c)?.type ?: 0
        prefs(c).edit().putInt("type", types[(types.indexOf(current) + 1) % types.size]).apply()
    }

    fun use(c: Context, recorder: MediaRecorder) {
        val device = chosen(c) ?: return
        // Bluetooth mics also need the headset's call link switched on
        val bluetooth = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == BLE_HEADSET
        if (bluetooth && Build.VERSION.SDK_INT >= 31) {
            val manager = audio(c)
            manager.availableCommunicationDevices.firstOrNull { it.type == device.type }
                ?.let { manager.setCommunicationDevice(it) }
        }
        if (Build.VERSION.SDK_INT >= 28) recorder.setPreferredDevice(device)
    }

    fun release(c: Context) {
        if (Build.VERSION.SDK_INT >= 31) audio(c).clearCommunicationDevice()
    }
}
