@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import build.raft.app.data.CodexRealtimeAudioRoute
import build.raft.app.data.CodexRealtimeConnectionState
import build.raft.app.data.CodexRealtimeIceServer
import build.raft.app.data.CodexRealtimeOfferFailure
import build.raft.app.data.CodexRealtimeTransportListener
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.webrtc.PeerConnection

/** The Android Codex Realtime call transport's pure parts, audio focus, and manifest (#wg-mobile-sync:#480). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidCodexRealtimeTransportTest {
    @Test
    fun microphonePermissionOutcomesMapToOfferFailures() {
        assertNull(codexRealtimeOfferFailureOf(AndroidRecordAudioPermissionOutcome.Granted))
        assertEquals(
            CodexRealtimeOfferFailure.MicPermission,
            codexRealtimeOfferFailureOf(AndroidRecordAudioPermissionOutcome.Denied),
        )
        assertEquals(
            CodexRealtimeOfferFailure.MicPermission,
            codexRealtimeOfferFailureOf(AndroidRecordAudioPermissionOutcome.NoForegroundActivity),
        )
    }

    @Test
    fun onlyConnectedDisconnectedAndFailedReachTheCall() {
        assertEquals(
            CodexRealtimeConnectionState.Connected,
            codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.CONNECTED),
        )
        assertEquals(
            CodexRealtimeConnectionState.Disconnected,
            codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.DISCONNECTED),
        )
        assertEquals(
            CodexRealtimeConnectionState.Failed,
            codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.FAILED),
        )
        assertNull(codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.NEW))
        assertNull(codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.CONNECTING))
        assertNull(codexRealtimeConnectionStateOf(PeerConnection.PeerConnectionState.CLOSED))
        assertNull(codexRealtimeConnectionStateOf(null))
    }

    @Test
    fun noIceServersStaysDirectAndTurnCredentialsCarryOver() {
        assertTrue(codexRealtimeRtcConfiguration(emptyList()).iceServers.isEmpty())

        val config =
            codexRealtimeRtcConfiguration(
                listOf(
                    CodexRealtimeIceServer(
                        urls = listOf("turn:turn.example.test:3478?transport=udp", "turns:turn.example.test:443"),
                        username = "u1",
                        credential = "c1",
                    ),
                    CodexRealtimeIceServer(urls = listOf("stun:stun.example.test:3478")),
                    CodexRealtimeIceServer(urls = emptyList()),
                )
            )
        assertEquals(PeerConnection.SdpSemantics.UNIFIED_PLAN, config.sdpSemantics)
        assertEquals(PeerConnection.ContinualGatheringPolicy.GATHER_ONCE, config.continualGatheringPolicy)
        assertEquals(2, config.iceServers.size)
        val turn = config.iceServers[0]
        assertEquals(listOf("turn:turn.example.test:3478?transport=udp", "turns:turn.example.test:443"), turn.urls)
        assertEquals("u1", turn.username)
        assertEquals("c1", turn.password)
        assertEquals(listOf("stun:stun.example.test:3478"), config.iceServers[1].urls)
        assertEquals("", config.iceServers[1].username)
    }

    @Test
    fun aHeadsetWinsOverTheSpeakerToggle() {
        val phone = setOf(CodexRealtimeAudioRoute.Speaker, CodexRealtimeAudioRoute.Earpiece)
        assertEquals(CodexRealtimeAudioRoute.Speaker, chooseCodexRealtimeRoute(phone, speakerOn = true))
        assertEquals(CodexRealtimeAudioRoute.Earpiece, chooseCodexRealtimeRoute(phone, speakerOn = false))
        assertEquals(
            CodexRealtimeAudioRoute.Speaker,
            chooseCodexRealtimeRoute(setOf(CodexRealtimeAudioRoute.Speaker), speakerOn = false),
        )
        assertEquals(
            CodexRealtimeAudioRoute.WiredHeadset,
            chooseCodexRealtimeRoute(phone + CodexRealtimeAudioRoute.WiredHeadset, speakerOn = true),
        )
        assertEquals(
            CodexRealtimeAudioRoute.Bluetooth,
            chooseCodexRealtimeRoute(
                phone + CodexRealtimeAudioRoute.WiredHeadset + CodexRealtimeAudioRoute.Bluetooth,
                speakerOn = true,
            ),
        )
        assertEquals(
            CodexRealtimeAudioRoute.Bluetooth,
            codexRealtimeRouteOfDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
        )
        assertEquals(CodexRealtimeAudioRoute.Bluetooth, codexRealtimeRouteOfDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals(
            CodexRealtimeAudioRoute.WiredHeadset,
            codexRealtimeRouteOfDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET),
        )
        assertNull(codexRealtimeRouteOfDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    }

    @Test
    fun losingFocusOrAPhoneCallEndsTheCallButADuckDoesNot() {
        assertTrue(isCodexRealtimeInterruptingFocusChange(AudioManager.AUDIOFOCUS_LOSS))
        assertTrue(isCodexRealtimeInterruptingFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertFalse(isCodexRealtimeInterruptingFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertFalse(isCodexRealtimeInterruptingFocusChange(AudioManager.AUDIOFOCUS_GAIN))
        assertTrue(isCodexRealtimeInterruptingAudioMode(AudioManager.MODE_IN_CALL))
        assertTrue(isCodexRealtimeInterruptingAudioMode(AudioManager.MODE_RINGTONE))
        assertTrue(isCodexRealtimeInterruptingAudioMode(AudioManager.MODE_CALL_SCREENING))
        assertFalse(isCodexRealtimeInterruptingAudioMode(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(isCodexRealtimeInterruptingAudioMode(AudioManager.MODE_NORMAL))
    }

    @Test
    fun theCallTakesFocusAndCommunicationModeThenGivesThemBack() {
        val context = RuntimeEnvironment.getApplication()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val listener = RecordingListener()
        val audio = AndroidCodexRealtimeAudio(context, listener)

        assertTrue(audio.start(speakerOn = true))
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioManager.mode)
        val focus = shadowOf(audioManager).lastAudioFocusRequest
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0, listener.interruptions)
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, listener.interruptions)

        audio.stop()
        assertEquals(AudioManager.MODE_NORMAL, audioManager.mode)
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals("no interruption after the call gave the audio back", 1, listener.interruptions)
    }

    @Test
    fun anotherCallInProgressRefusesTheAudio() {
        val context = RuntimeEnvironment.getApplication()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_IN_CALL
        assertFalse(AndroidCodexRealtimeAudio(context, RecordingListener()).start(speakerOn = true))

        audioManager.mode = AudioManager.MODE_NORMAL
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertFalse(AndroidCodexRealtimeAudio(context, RecordingListener()).start(speakerOn = true))
        assertEquals(AudioManager.MODE_NORMAL, audioManager.mode)
    }

    @Test
    fun manifestsDeclareTheMicrophoneServiceOnHandsBuildsOnly() {
        val main = manifest("main")
        assertTrue(main.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE"))
        assertTrue(main.contains("android.permission.MODIFY_AUDIO_SETTINGS"))
        assertTrue(
            Regex(
                """android:name="\.AndroidCodexRealtimeCallService"\s+android:exported="false"\s+""" +
                    """android:foregroundServiceType="microphone""""
            ).containsMatchIn(main)
        )
        // Play declares no foreground service (no Play Console FGS declaration yet): the merged Play manifest drops
        // FOREGROUND_SERVICE, the microphone type and the call service; a call there stays foreground-only.
        val play = manifest("play")
        for (name in listOf(
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "build.raft.app.AndroidCodexRealtimeCallService",
        )) {
            assertTrue(
                "Play manifest must remove $name",
                Regex("""android:name="${Regex.escape(name)}"\s+tools:node="remove"""").containsMatchIn(play),
            )
        }
    }

    @Test
    fun proguardRulesKeepEveryWebRtcAarJniPackage() {
        val rules = proguardRules()
        val keptRoots =
            Regex("""(?m)^\s*-keep\s+class\s+([A-Za-z0-9_.]+)\.\*\*\s*\{\s*\*\s*;\s*\}""")
                .findAll(rules)
                .map { it.groupValues[1] }
                .toSet()

        // WebRTC M150 (`io.github.webrtc-sdk:android`) looks up both `org.webrtc.WebRtcClassLoader`
        // and `org.jni_zero.JniZero` during `libjingle_peerconnection_so.so` `JNI_OnLoad` and ships
        // no consumer ProGuard rules. Inspect the actual WebRTC jar on the test classpath (via
        // resource lookup so Robolectric's SandboxClassLoader works too) so any newly introduced
        // package in a future SDK upgrade fails CI before release (Hands eb3872a7).
        val classUrl =
            org.webrtc.PeerConnectionFactory::class.java.classLoader
                ?.getResource("org/webrtc/PeerConnectionFactory.class")
                ?: error("Could not resolve org/webrtc/PeerConnectionFactory.class on classpath")
        val jarConnection =
            classUrl.openConnection() as? java.net.JarURLConnection
                ?: error("Expected JarURLConnection for WebRTC class resource, got $classUrl")
        val aarPackages =
            jarConnection.jarFile.use { jar ->
                jar.entries().asSequence()
                    .map { it.name }
                    .filter { it.endsWith(".class") && '/' in it }
                    .map { it.substringBeforeLast('/').replace('/', '.') }
                    .toSet()
            }
        assertTrue(
            "Expected org.webrtc package in WebRTC jar",
            aarPackages.any { it == "org.webrtc" || it.startsWith("org.webrtc.") },
        )
        assertTrue(
            "Expected org.jni_zero package in WebRTC jar",
            aarPackages.any { it == "org.jni_zero" || it.startsWith("org.jni_zero.") },
        )

        val uncovered =
            aarPackages.filterNot { pkg ->
                keptRoots.any { root -> pkg == root || pkg.startsWith("$root.") }
            }
        assertTrue(
            "compose/androidApp/proguard-rules.pro must -keep every WebRTC AAR package (uncovered: $uncovered, kept: $keptRoots)",
            uncovered.isEmpty(),
        )
    }

    private fun manifest(sourceSet: String): String {
        val candidates =
            listOf(
                File("src/$sourceSet/AndroidManifest.xml"),
                File("androidApp/src/$sourceSet/AndroidManifest.xml"),
                File("compose/androidApp/src/$sourceSet/AndroidManifest.xml"),
            )
        return candidates.first { it.isFile }.readText()
    }

    private fun proguardRules(): String {
        val candidates =
            listOf(
                File("proguard-rules.pro"),
                File("androidApp/proguard-rules.pro"),
                File("compose/androidApp/proguard-rules.pro"),
            )
        return candidates.first { it.isFile }.readText()
    }

    private class RecordingListener : CodexRealtimeTransportListener {
        var interruptions = 0
        val routes = mutableListOf<CodexRealtimeAudioRoute>()

        override fun onMicReady() = Unit

        override fun onOfferReady(sdp: String) = Unit

        override fun onOfferFailed(failure: CodexRealtimeOfferFailure) = Unit

        override fun onConnectionState(state: CodexRealtimeConnectionState) = Unit

        override fun onMicLost() = Unit

        override fun onAudioRoute(route: CodexRealtimeAudioRoute) {
            routes += route
        }

        override fun onInterrupted() {
            interruptions += 1
        }

        override fun onHangUpRequested() = Unit
    }
}
