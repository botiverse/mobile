@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.CodexRealtimeAudioRoute
import build.raft.app.data.CodexRealtimeTransportListener
import java.util.concurrent.Executor

// Audio focus, communication mode and output routing for one Codex Realtime call (#wg-mobile-sync:#480).
// Losing focus (a phone call, an alarm, another call app) ends the call in v1; a headset always wins over
// the speaker toggle.

private const val LOG_TAG = "RaftCodexRealtimeAudio"

// Newer than minSdk 29; the values never change, so they work as plain ints on every version.
private const val MODE_CALL_SCREENING = 4 // AudioManager.MODE_CALL_SCREENING (API 30)
private const val TYPE_BLE_HEADSET = 26 // AudioDeviceInfo.TYPE_BLE_HEADSET (API 31)

/** Focus changes that end the call: anything but a duck (navigation prompts, notification sounds). */
internal fun isCodexRealtimeInterruptingFocusChange(focusChange: Int): Boolean =
    focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT

/** An audio mode that means another call has the audio (a phone or VoIP call ringing or in progress). */
internal fun isCodexRealtimeInterruptingAudioMode(mode: Int): Boolean =
    mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == MODE_CALL_SCREENING

/** The route an output device stands for; null for one a call cannot use. */
internal fun codexRealtimeRouteOfDeviceType(type: Int): CodexRealtimeAudioRoute? =
    when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> CodexRealtimeAudioRoute.Speaker
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> CodexRealtimeAudioRoute.Earpiece
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> CodexRealtimeAudioRoute.WiredHeadset
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        TYPE_BLE_HEADSET -> CodexRealtimeAudioRoute.Bluetooth
        else -> null
    }

/** Bluetooth, then a wired headset, then the speaker or the earpiece by the toggle (speaker if no earpiece). */
internal fun chooseCodexRealtimeRoute(
    available: Set<CodexRealtimeAudioRoute>,
    speakerOn: Boolean,
): CodexRealtimeAudioRoute =
    when {
        CodexRealtimeAudioRoute.Bluetooth in available -> CodexRealtimeAudioRoute.Bluetooth
        CodexRealtimeAudioRoute.WiredHeadset in available -> CodexRealtimeAudioRoute.WiredHeadset
        !speakerOn && CodexRealtimeAudioRoute.Earpiece in available -> CodexRealtimeAudioRoute.Earpiece
        else -> CodexRealtimeAudioRoute.Speaker
    }

internal class AndroidCodexRealtimeAudio(
    context: Context,
    private val listener: CodexRealtimeTransportListener,
) {
    private val hasEarpiece = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { mainHandler.post(it) }

    @Volatile
    private var active = false

    @Volatile
    private var speakerOn = true

    private var previousMode = AudioManager.MODE_NORMAL
    private var previousSpeakerphone = false
    private var focusRequest: AudioFocusRequest? = null
    private var modeListener: Any? = null
    private var lastRoute: CodexRealtimeAudioRoute? = null

    private val deviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = applyRoute()

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = applyRoute()
        }

    /** Takes focus and the communication mode; false when another call holds the audio. */
    @Synchronized
    fun start(speakerOn: Boolean): Boolean {
        this.speakerOn = speakerOn
        if (isCodexRealtimeInterruptingAudioMode(audioManager.mode)) {
            RaftAppLog.w(LOG_TAG, "audio_busy mode=${audioManager.mode}")
            return false
        }
        val request =
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(::onFocusChange, mainHandler)
                .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            RaftAppLog.w(LOG_TAG, "audio_focus_refused")
            return false
        }
        focusRequest = request
        active = true
        previousMode = audioManager.mode
        @Suppress("DEPRECATION")
        previousSpeakerphone = audioManager.isSpeakerphoneOn
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) registerModeListener()
        applyRoute()
        return true
    }

    fun setSpeakerOn(speakerOn: Boolean) {
        this.speakerOn = speakerOn
        applyRoute()
    }

    /** Gives back focus, mode and routing. Idempotent. */
    @Synchronized
    fun stop() {
        if (!active) return
        active = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) unregisterModeListener()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                if (audioManager.isBluetoothScoOn) {
                    audioManager.isBluetoothScoOn = false
                    audioManager.stopBluetoothSco()
                }
                audioManager.isSpeakerphoneOn = previousSpeakerphone
            }
        }
        runCatching { audioManager.mode = previousMode }
        focusRequest?.let { request -> runCatching { audioManager.abandonAudioFocusRequest(request) } }
        focusRequest = null
    }

    private fun onFocusChange(focusChange: Int) {
        if (!active) return
        if (isCodexRealtimeInterruptingFocusChange(focusChange)) {
            RaftAppLog.d(LOG_TAG, "audio_focus_lost change=$focusChange")
            listener.onInterrupted()
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModeListener() {
        val modeChanged =
            AudioManager.OnModeChangedListener { mode ->
                if (active && isCodexRealtimeInterruptingAudioMode(mode)) {
                    RaftAppLog.d(LOG_TAG, "audio_mode_interrupted mode=$mode")
                    listener.onInterrupted()
                }
            }
        runCatching { audioManager.addOnModeChangedListener(mainExecutor, modeChanged) }
            .onSuccess { modeListener = modeChanged }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unregisterModeListener() {
        val modeChanged = modeListener as? AudioManager.OnModeChangedListener ?: return
        modeListener = null
        runCatching { audioManager.removeOnModeChangedListener(modeChanged) }
    }

    @Synchronized
    private fun applyRoute() {
        if (!active) return
        val route =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) routeWithCommunicationDevice() else routeLegacy()
            }.getOrElse { error ->
                RaftAppLog.w(LOG_TAG, "route_failed errorType=${error::class.simpleName}")
                null
            } ?: return
        if (route != lastRoute) {
            lastRoute = route
            listener.onAudioRoute(route)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun routeWithCommunicationDevice(): CodexRealtimeAudioRoute {
        val byRoute =
            audioManager.availableCommunicationDevices
                .mapNotNull { device -> codexRealtimeRouteOfDeviceType(device.type)?.let { it to device } }
                .distinctBy { it.first }
                .toMap()
        val route = chooseCodexRealtimeRoute(byRoute.keys, speakerOn)
        byRoute[route]?.let { device -> audioManager.setCommunicationDevice(device) }
        return route
    }

    @Suppress("DEPRECATION")
    private fun routeLegacy(): CodexRealtimeAudioRoute {
        val available =
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .mapNotNull { device -> codexRealtimeRouteOfDeviceType(device.type) }
                .toMutableSet()
                .apply {
                    add(CodexRealtimeAudioRoute.Speaker)
                    if (audioManager.isBluetoothScoAvailableOffCall &&
                        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        }
                    ) {
                        add(CodexRealtimeAudioRoute.Bluetooth)
                    }
                    if (hasEarpiece) add(CodexRealtimeAudioRoute.Earpiece)
                }
        val route = chooseCodexRealtimeRoute(available, speakerOn)
        if (route == CodexRealtimeAudioRoute.Bluetooth) {
            audioManager.isSpeakerphoneOn = false
            if (!audioManager.isBluetoothScoOn) {
                audioManager.startBluetoothSco()
                audioManager.isBluetoothScoOn = true
            }
        } else {
            if (audioManager.isBluetoothScoOn) {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
            }
            audioManager.isSpeakerphoneOn = route == CodexRealtimeAudioRoute.Speaker
        }
        return route
    }
}
