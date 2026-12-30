package com.flowlite.app.speech

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Guards active dictation against real-world Android interruptions:
 * - Active phone / VoIP calls (MODE_IN_CALL / MODE_IN_COMMUNICATION)
 * - Audio focus loss (incoming calls, alarms, other voice apps)
 * - Bluetooth SCO / headset mic routing check & release
 * - Screen lock (ACTION_SCREEN_OFF)
 */
class AudioLifecycleGuard(
    private val context: Context,
    private val onAbort: (reason: String) -> Unit
) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var screenOffRegistered = false
    private var bluetoothScoActive = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                onAbort("Screen locked — dictation cancelled")
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) {
            onAbort("Audio focus lost — dictation paused")
        }
    }

    fun isInCall(): Boolean {
        val mode = audioManager.mode
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
    }

    fun acquireForDictation(): Boolean {
        if (isInCall()) {
            onAbort("Cannot dictate during a phone call")
            return false
        }

        // Request transient exclusive audio focus
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = req
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) {
            onAbort("Audio focus unavailable")
            return false
        }

        // Enable Bluetooth SCO/communication device when a BT headset mic is connected
        tryStartBluetoothMic()

        // Cancel immediately on screen lock
        if (!screenOffRegistered) {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.applicationContext.registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.applicationContext.registerReceiver(screenOffReceiver, filter)
            }
            screenOffRegistered = true
        }
        return true
    }

    fun releaseAfterDictation() {
        if (screenOffRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(screenOffReceiver) }
            screenOffRegistered = false
        }
        stopBluetoothMic()
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun tryStartBluetoothMic() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val btDevice = audioManager.availableCommunicationDevices.firstOrNull { dev ->
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btDevice != null) {
                    bluetoothScoActive = audioManager.setCommunicationDevice(btDevice)
                }
            } else {
                @Suppress("DEPRECATION")
                if (audioManager.isBluetoothScoAvailableOffCall) {
                    @Suppress("DEPRECATION")
                    audioManager.startBluetoothSco()
                    bluetoothScoActive = true
                }
            }
        }
    }

    private fun stopBluetoothMic() {
        if (!bluetoothScoActive) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
        }
        bluetoothScoActive = false
    }
}
