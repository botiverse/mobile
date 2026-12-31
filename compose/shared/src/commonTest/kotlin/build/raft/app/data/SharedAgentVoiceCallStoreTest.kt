package build.raft.app.data

import build.raft.app.model.AgentCodexRealtimeEventReceived
import build.raft.app.model.AgentCodexRealtimeSideband
import build.raft.app.model.RealtimeEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The agent voice call lifecycle (web `agentVoiceCallStore.ts` / `tests/agentVoiceCall.behavior.test.tsx`,
 * slock 32f0adc04, plus the mobile connect timeout, interruption and ICE servers): what the call card shows and
 * what the server hears.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedAgentVoiceCallStoreTest {
    private val callee = AgentVoiceCallee(id = "agent-1", name = "Lagoon")
    private val callId = "cr_0123456789abcdef0123456789abcdef"

    private class FakeApi {
        val offers = mutableListOf<String>()
        val stops = mutableListOf<String>()
        val explicitStops = mutableListOf<Pair<String, String>>()
        var answer = CompletableDeferred<AgentCodexRealtimeStartOutcome>()

        val api =
            object : AgentCodexRealtimeApi {
                override suspend fun start(serverId: String, agentId: String, offerSdp: String): AgentCodexRealtimeStartOutcome {
                    offers += offerSdp
                    return answer.await()
                }

                override suspend fun stop(serverId: String, agentId: String, callId: String): Boolean {
                    stops += callId
                    return true
                }

                override suspend fun stopWithAccessToken(
                    serverId: String,
                    agentId: String,
                    callId: String,
                    accessToken: String,
                ): Boolean {
                    explicitStops += callId to accessToken
                    return true
                }
            }
    }

    private class FakeMedia : CodexRealtimeTransportSession {
        /** Each createOffer: the ICE servers and the gather timeout. */
        val offerRequests = mutableListOf<Pair<List<CodexRealtimeIceServer>, Long>>()
        val answers = mutableListOf<String>()
        var muted: Boolean? = null
        var speakerOn: Boolean? = null
        var closed = false

        override fun createOffer(iceServers: List<CodexRealtimeIceServer>, iceGatherTimeoutMs: Long) {
            offerRequests += iceServers to iceGatherTimeoutMs
        }

        override fun applyAnswer(sdp: String) {
            answers += sdp
        }

        override fun setMuted(muted: Boolean) {
            this.muted = muted
        }

        override fun setSpeakerOn(speakerOn: Boolean) {
            this.speakerOn = speakerOn
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeTransport : CodexRealtimeTransport {
        override val isSupported: Boolean = true
        val configs = mutableListOf<CodexRealtimeTransportConfig>()
        val media = FakeMedia()
        var listener: CodexRealtimeTransportListener? = null

        override fun open(config: CodexRealtimeTransportConfig, listener: CodexRealtimeTransportListener): CodexRealtimeTransportSession {
            configs += config
            this.listener = listener
            return media
        }
    }

    private class FakeEvents : AgentVoiceCallEventSource {
        var sink: ((RealtimeEvent) -> Unit)? = null

        override fun subscribe(sink: (RealtimeEvent) -> Unit): () -> Unit {
            this.sink = sink
            return { this.sink = null }
        }

        fun send(callId: String, sideband: AgentCodexRealtimeSideband, agentId: String = "agent-1") {
            sink?.invoke(AgentCodexRealtimeEventReceived(agentId = agentId, callId = callId, event = sideband))
        }
    }

    private inner class Harness(
        val test: TestScope,
        iceServers: CodexRealtimeIceServerProvider = DirectCodexRealtimeIceServerProvider,
    ) {
        val api = FakeApi()
        val transport = FakeTransport()
        val events = FakeEvents()
        val ended = mutableListOf<AgentVoiceCallEndSummary>()
        val store =
            SharedAgentVoiceCallStore(
                api = api.api,
                scope = test.backgroundScope,
                transportProvider = { transport },
                iceServerProvider = iceServers,
                nowEpochMillis = { test.testScheduler.currentTime },
                onEnded = { ended += it },
            )
        val listener: CodexRealtimeTransportListener get() = assertNotNull(transport.listener, "transport never opened")
        val state: AgentVoiceCallState get() = assertNotNull(store.call.value, "no call")

        /** Starts the call; with [micReady] the transport then says the microphone is on (ICE servers, offer). */
        fun start(micReady: Boolean = true) {
            store.startCall(callee, "srv-1", events)
            test.runCurrent()
            if (micReady) {
                listener.onMicReady()
                test.runCurrent()
            }
        }

        /** Started, offered, answered (201), and the media connected. */
        fun live() {
            start()
            listener.onOfferReady("offer-sdp")
            api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
            test.runCurrent()
            listener.onConnectionState(CodexRealtimeConnectionState.Connected)
        }
    }

    @Test fun aCallGoesLiveShowsCaptionsAndHangingUpTellsTheServerOnce() = runTest {
        val h = Harness(this)
        h.start()
        assertEquals(AgentVoiceCallPhase.Starting, h.state.phase)
        assertEquals(
            listOf(emptyList<CodexRealtimeIceServer>() to CODEX_REALTIME_ICE_GATHER_TIMEOUT_MS),
            h.transport.media.offerRequests,
        )

        h.listener.onOfferReady("offer-sdp")
        h.api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
        runCurrent()
        assertEquals(listOf("offer-sdp"), h.api.offers)
        assertEquals(AgentVoiceCallPhase.Connecting, h.state.phase)
        assertEquals(callId, h.state.callId)
        assertEquals(listOf("answer-sdp"), h.transport.media.answers)
        assertNull(h.state.liveSinceEpochMs)

        advanceTimeBy(1_000)
        h.listener.onConnectionState(CodexRealtimeConnectionState.Connected)
        assertEquals(AgentVoiceCallPhase.Live, h.state.phase)
        val liveSince = assertNotNull(h.state.liveSinceEpochMs)

        h.events.send(callId, AgentCodexRealtimeSideband.TranscriptDelta(role = "user", delta = "What's "))
        h.events.send(callId, AgentCodexRealtimeSideband.TranscriptDelta(role = "user", delta = "up?"))
        h.events.send(callId, AgentCodexRealtimeSideband.TranscriptDone(role = "user", text = "What's up?"))
        h.events.send(callId, AgentCodexRealtimeSideband.TranscriptDelta(role = "assistant", delta = "Reviewing"))
        h.events.send("cr_other", AgentCodexRealtimeSideband.TranscriptDelta(role = "assistant", delta = "not this call"))
        assertEquals(
            listOf(AgentVoiceCaption("cr-cap-1", mine = true, text = "What's up?", final = true), AgentVoiceCaption("cr-cap-2", mine = false, text = "Reviewing", final = false)),
            h.state.captions,
        )
        assertTrue(h.state.agentSpeaking)

        advanceTimeBy(65_000)
        h.store.hangUp()
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, h.state.phase)
        assertEquals(AgentVoiceCallEndReason.Left, h.state.endReason)
        assertEquals(testScheduler.currentTime - liveSince, h.state.durationMs)
        assertFalse(h.state.agentSpeaking)
        assertEquals(listOf(callId), h.api.stops)
        assertTrue(h.transport.media.closed)
        assertNull(h.events.sink)
        assertEquals(AgentVoiceCallEndCause.CallerHangup, h.ended.single().cause)

        h.store.hangUp()
        runCurrent()
        assertEquals(listOf(callId), h.api.stops)
        h.store.close()
        assertNull(h.store.call.value)
    }

    @Test fun hangingUpBeforeLiveClosesTheCardAndStopsAStartThatAnswersLate() = runTest {
        val h = Harness(this)
        h.start()
        h.listener.onOfferReady("offer-sdp")
        runCurrent()
        h.store.hangUp()
        assertNull(h.store.call.value)
        assertTrue(h.transport.media.closed)
        assertEquals(emptyList(), h.api.stops)

        h.api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
        runCurrent()
        assertEquals(listOf(callId), h.api.stops)
        assertEquals(emptyList(), h.transport.media.answers)
        assertNull(h.store.call.value)
        assertEquals(AgentVoiceCallEndCause.CallerCancelled, h.ended.single().cause)
    }

    @Test fun theServerClosingTheCallEndsItWithoutAStopAndNamesTheLimit() = runTest {
        val h = Harness(this)
        h.live()
        advanceTimeBy(CODEX_REALTIME_CALL_MAX_MINUTES * 60_000L)
        h.events.send(callId, AgentCodexRealtimeSideband.Closed(reason = "max_duration"))
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, h.state.phase)
        assertEquals(AgentVoiceCallEndReason.Closed, h.state.endReason)
        assertTrue(h.state.limitReached)
        assertEquals(emptyList(), h.api.stops)
        assertEquals("max_duration", h.ended.single().closedReason)
        assertEquals(AgentVoiceCallEndCause.ServerClosed, h.ended.single().cause)
    }

    @Test fun aCloseThatBeatsTheStartAnswerEndsTheCallAtOnce() = runTest {
        val h = Harness(this)
        h.start()
        h.listener.onOfferReady("offer-sdp")
        runCurrent()
        // Before the 201: another call's frames and this call's close arrive.
        h.events.send("cr_ffffffffffffffffffffffffffffffff", AgentCodexRealtimeSideband.Closed(reason = "other"))
        h.events.send(callId, AgentCodexRealtimeSideband.Closed(reason = "agent_offline"))
        h.events.send(callId, AgentCodexRealtimeSideband.Closed(reason = "late"), agentId = "agent-2")
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Starting, h.state.phase)

        h.api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Failed, h.state.phase, "ended now, not at the 15 s watchdog")
        assertEquals(AgentVoiceCallProblem.Failed, h.state.problem)
        assertEquals(AgentVoiceCallEndCause.ServerClosed, h.ended.single().cause)
        assertEquals("agent_offline", h.ended.single().closedReason)
        assertEquals(emptyList(), h.api.stops, "the server closed it: no stop")
        assertTrue(h.transport.media.closed)
    }

    @Test fun mediaThatNeverConnectsFailsAsANetworkProblemWithItsOwnCause() = runTest {
        val timedOut = Harness(this)
        timedOut.start()
        timedOut.listener.onOfferReady("offer-sdp")
        timedOut.api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
        runCurrent()
        timedOut.listener.onConnectionState(CodexRealtimeConnectionState.Disconnected)
        advanceTimeBy(CODEX_REALTIME_CONNECT_TIMEOUT_MS - 1)
        assertEquals(AgentVoiceCallPhase.Connecting, timedOut.state.phase)
        advanceTimeBy(2)
        assertEquals(AgentVoiceCallPhase.Failed, timedOut.state.phase)
        assertEquals(AgentVoiceCallProblem.ConnectFailed, timedOut.state.problem)
        assertEquals(AgentVoiceCallEndCause.ConnectTimeout, timedOut.ended.single().cause)
        runCurrent()
        assertEquals(listOf(callId), timedOut.api.stops)

        val iceFailed = Harness(this)
        iceFailed.start()
        iceFailed.listener.onOfferReady("offer-sdp")
        iceFailed.api.answer.complete(AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)))
        runCurrent()
        iceFailed.listener.onConnectionState(CodexRealtimeConnectionState.Failed)
        assertEquals(AgentVoiceCallProblem.ConnectFailed, iceFailed.state.problem)
        assertEquals(AgentVoiceCallEndCause.IceFailed, iceFailed.ended.single().cause)
        assertFalse(iceFailed.ended.single().connected)
    }

    @Test fun aLiveCallReconnectsOrIsLost() = runTest {
        val h = Harness(this)
        h.live()
        val liveSince = h.state.liveSinceEpochMs
        h.listener.onConnectionState(CodexRealtimeConnectionState.Disconnected)
        assertEquals(AgentVoiceCallPhase.Reconnecting, h.state.phase)
        h.listener.onConnectionState(CodexRealtimeConnectionState.Connected)
        assertEquals(AgentVoiceCallPhase.Live, h.state.phase)
        assertEquals(liveSince, h.state.liveSinceEpochMs)

        advanceTimeBy(CODEX_REALTIME_CONNECT_TIMEOUT_MS * 2)
        assertEquals(AgentVoiceCallPhase.Live, h.state.phase)
        h.listener.onConnectionState(CodexRealtimeConnectionState.Failed)
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, h.state.phase)
        assertEquals(AgentVoiceCallEndReason.Lost, h.state.endReason)
        assertEquals(AgentVoiceCallEndCause.IceFailed, h.ended.single().cause)
        assertTrue(h.ended.single().connected)
        assertEquals(listOf(callId), h.api.stops)
    }

    @Test fun theNotificationsHangUpEndsTheCallLikeTheCard() = runTest {
        val h = Harness(this)
        h.live()
        h.listener.onHangUpRequested()
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, h.state.phase)
        assertEquals(AgentVoiceCallEndReason.Left, h.state.endReason)
        assertEquals(listOf(callId), h.api.stops)
    }

    @Test fun aPhoneCallEndsTheCall() = runTest {
        val h = Harness(this)
        h.live()
        h.listener.onInterrupted()
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, h.state.phase)
        assertEquals(AgentVoiceCallEndReason.Interrupted, h.state.endReason)
        assertEquals(listOf(callId), h.api.stops)
        assertTrue(h.transport.media.closed)
    }

    @Test fun aRefusedMicrophoneOrStartFailsTheCallWithWhy() = runTest {
        var iceAsked = 0
        val mic = Harness(this, iceServers = CodexRealtimeIceServerProvider { _, _ ->
            iceAsked++
            CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct)
        })
        mic.start(micReady = false)
        mic.listener.onOfferFailed(CodexRealtimeOfferFailure.MicPermission)
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Failed, mic.state.phase)
        assertEquals(AgentVoiceCallProblem.MicPermission, mic.state.problem)
        assertEquals(emptyList(), mic.api.offers)
        assertEquals(0, iceAsked, "ICE servers are asked for after the microphone, as the web does")
        assertEquals(emptyList(), mic.transport.media.offerRequests)

        val refused = Harness(this)
        refused.start()
        refused.listener.onOfferReady("offer-sdp")
        refused.api.answer.complete(
            AgentCodexRealtimeStartOutcome.Refused(AgentVoiceCallProblem.AgentOffline, code = "agent_offline", traceId = "0af7651916cd43dd8448eb211c80319c"),
        )
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Failed, refused.state.phase)
        assertEquals(AgentVoiceCallProblem.AgentOffline, refused.state.problem)
        assertEquals("0af7651916cd43dd8448eb211c80319c", refused.state.problemTraceId)
        assertTrue(refused.transport.media.closed)
        assertEquals(emptyList(), refused.api.stops)
        assertEquals("agent_offline", refused.ended.single().startCode)
    }

    @Test fun callingDuringACallBringsItForwardAndNoTransportFails() = runTest {
        val h = Harness(this)
        h.live()
        h.store.startCall(AgentVoiceCallee(id = "agent-2", name = "Other"), "srv-1", h.events)
        assertEquals("agent-1", h.state.agent.id)
        assertEquals(1L, h.state.focusNonce)

        val desktop =
            SharedAgentVoiceCallStore(api = FakeApi().api, scope = backgroundScope, transportProvider = { null })
        desktop.startCall(callee, "srv-1", FakeEvents())
        assertEquals(AgentVoiceCallProblem.Unavailable, desktop.call.value?.problem)
    }

    @Test fun muteAndSpeakerReachTheMediaAndALostMicrophoneLocksMute() = runTest {
        val h = Harness(this)
        h.live()
        h.store.toggleMute()
        h.store.toggleSpeaker()
        assertTrue(h.state.muted)
        assertEquals(true, h.transport.media.muted)
        assertFalse(h.state.speakerOn)
        assertEquals(false, h.transport.media.speakerOn)
        h.listener.onAudioRoute(CodexRealtimeAudioRoute.Earpiece)
        assertEquals(CodexRealtimeAudioRoute.Earpiece, h.state.audioRoute)

        h.listener.onMicLost()
        assertTrue(h.state.micLost)
        h.store.toggleMute()
        assertTrue(h.state.muted)
    }

    @Test fun turnServersReachTheTransportAndAnIceServerRefusalStopsTheCall() = runTest {
        val turn = CodexRealtimeIceServers(listOf(CodexRealtimeIceServer(urls = listOf("turn:turn.example:3478"), username = "u", credential = "c")))
        var asked = 0
        val h =
            Harness(this, iceServers = CodexRealtimeIceServerProvider { _, _ ->
                asked++
                // The first answer is already expired: it is asked for once more.
                if (asked == 1) {
                    CodexRealtimeIceServersOutcome.Servers(turn.copy(expiresAtEpochMs = 0L))
                } else {
                    CodexRealtimeIceServersOutcome.Servers(turn)
                }
            })
        h.start(micReady = false)
        assertEquals(0, asked, "microphone first")
        h.listener.onMicReady()
        runCurrent()
        assertEquals(2, asked)
        assertEquals(listOf(turn.servers to CODEX_REALTIME_ICE_GATHER_TIMEOUT_WITH_TURN_MS), h.transport.media.offerRequests)

        val limited =
            Harness(this, iceServers = CodexRealtimeIceServerProvider { _, _ ->
                CodexRealtimeIceServersOutcome.Refused(AgentVoiceCallProblem.RateLimited, code = "voice_rate_limited", retryAfterSeconds = 60)
            })
        limited.start()
        assertEquals(AgentVoiceCallPhase.Failed, limited.state.phase)
        assertEquals(AgentVoiceCallProblem.RateLimited, limited.state.problem)
        assertTrue(limited.transport.media.offerRequests.isEmpty())
        assertTrue(limited.transport.media.closed, "the microphone is given back")
        assertEquals(emptyList(), limited.api.offers, "/calls is not asked")
        assertEquals(AgentVoiceCallEndCause.StartRefused, limited.ended.single().cause)

        val offline =
            Harness(this, iceServers = CodexRealtimeIceServerProvider { _, _ ->
                CodexRealtimeIceServersOutcome.Refused(AgentVoiceCallProblem.AgentOffline, code = "agent_offline")
            })
        offline.start()
        assertEquals(AgentVoiceCallProblem.AgentOffline, offline.state.problem)
        assertEquals(emptyList(), offline.api.offers)

        val broken = Harness(this, iceServers = CodexRealtimeIceServerProvider { _, _ -> error("no answer") })
        broken.start()
        assertEquals(emptyList(), broken.transport.media.offerRequests.single().first)
    }

    @Test fun signingOutEndsTheCallAndTakesTheCardDown() = runTest {
        val h = Harness(this)
        h.live()
        h.store.resetOnSignOut()
        runCurrent()
        assertNull(h.store.call.value)
        assertEquals(listOf(callId), h.api.stops)
        assertEquals(AgentVoiceCallEndCause.SignedOut, h.ended.single().cause)
    }

    @Test fun captionsKeepMultiTurnHistoryCapAtTwoHundredAndEmptyFinishedLineWithdrawsIt() {
        val captions = AgentVoiceCaptionAssembler()
        captions.accept(AgentCodexRealtimeSideband.TranscriptDone(role = "user", text = "one"))
        captions.accept(AgentCodexRealtimeSideband.TranscriptDone(role = "assistant", text = "two"))
        captions.accept(AgentCodexRealtimeSideband.TranscriptDelta(role = "user", delta = "thr"))
        assertEquals(listOf("one", "two", "thr"), captions.lines.map { it.text })
        assertEquals(listOf(true, false, true), captions.lines.map { it.mine })
        assertEquals(listOf(true, true, false), captions.lines.map { it.final })
        captions.accept(AgentCodexRealtimeSideband.TranscriptDone(role = "user", text = ""))
        assertEquals(listOf("one", "two"), captions.lines.map { it.text })
        assertEquals("1:05", formatAgentVoiceCallClock(65_000))

        // Retains up to AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT (200) turns, trimming only the oldest past the cap.
        assertEquals(200, AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT)
        val longCall = AgentVoiceCaptionAssembler()
        val totalTurns = AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT + 5
        for (i in 1..totalTurns) {
            val role = if (i % 2 == 1) "user" else "assistant"
            longCall.accept(AgentCodexRealtimeSideband.TranscriptDelta(role = role, delta = "Turn $i "))
            longCall.accept(AgentCodexRealtimeSideband.TranscriptDone(role = role, text = "Turn $i complete"))
        }
        assertEquals(AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT, longCall.lines.size)
        assertEquals("Turn 6 complete", longCall.lines.first().text)
        assertEquals(false, longCall.lines.first().mine)
        assertEquals("Turn $totalTurns complete", longCall.lines.last().text)
        assertEquals(true, longCall.lines.last().mine)

        // Direct helper check: streaming update in place preserves earlier turns up to the 200 cap.
        var direct = emptyList<AgentVoiceCaption>()
        for (i in 1..AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT + 3) {
            direct = withAgentVoiceCaption(direct, AgentVoiceCaption(id = "c-$i", mine = i % 2 == 1, text = "Line $i", final = true))
        }
        assertEquals(AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT, direct.size)
        assertEquals("c-4", direct.first().id)
        assertEquals("c-${AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT + 3}", direct.last().id)
    }

    @Test fun deliverySocketSelectorDeduplicatesMultiSessionAndFailsOverAcrossServerSwitches() {
        val connected = mutableSetOf("srv-call", "srv-other")
        val selector = AgentVoiceCallDeliverySocketSelector("srv-call") { it in connected }

        // Multi-session: call's own server is connected, so another server's fan-out copy is dropped
        // even when it arrives before the call server's frame.
        assertFalse(selector.shouldAccept("srv-other"))
        assertTrue(selector.shouldAccept("srv-call"))

        // Mid-call server switch (or call server disconnect): falls over seamlessly to the active socket.
        connected.remove("srv-call")
        assertTrue(selector.shouldAccept("srv-other"))

        // Multi-session with two fallback sockets (neither is callServerId): pins the first fallback
        // and drops duplicates from the third socket until the pinned socket drops.
        connected.add("srv-third")
        assertFalse(selector.shouldAccept("srv-third"))
        assertTrue(selector.shouldAccept("srv-other"))

        connected.remove("srv-other")
        assertTrue(selector.shouldAccept("srv-third"))

        // If the call's own server reconnects later, it takes over again.
        connected.add("srv-call")
        assertFalse(selector.shouldAccept("srv-third"))
        assertTrue(selector.shouldAccept("srv-call"))

        // Blank envelope serverId passes through for legacy test harnesses.
        assertTrue(selector.shouldAccept(""))
    }

    @Test fun socketDowntimeTrackerTracksConnectedServers() {
        val tracker = build.raft.app.data.realtime.RaftSocketDowntimeTracker(nowMillis = { 1_000L })
        assertFalse(tracker.isConnected("srv-1"))
        tracker.noteConnected("srv-1")
        assertTrue(tracker.isConnected("srv-1"))
        tracker.noteNotConnected("srv-1")
        assertFalse(tracker.isConnected("srv-1"))
        tracker.noteConnected("srv-1")
        tracker.clearServer("srv-1")
        assertFalse(tracker.isConnected("srv-1"))
        tracker.noteConnected("srv-2")
        assertTrue(tracker.isConnected("srv-2"))
        tracker.reset()
        assertFalse(tracker.isConnected("srv-2"))
    }

    @Test fun endForSessionChangeWithAccessTokenStopsWithPriorTokenAndDismisses() = runTest {
        val h = Harness(this)
        h.live()
        h.store.endForSessionChange(accessToken = "  prior-account-token  ")
        runCurrent()
        assertNull(h.store.call.value)
        assertTrue(h.transport.media.closed)
        assertNull(h.events.sink)
        assertEquals(emptyList(), h.api.stops, "must not use ambient session auth after session change")
        assertEquals(listOf(callId to "prior-account-token"), h.api.explicitStops)
        assertEquals(AgentVoiceCallEndCause.SignedOut, h.ended.single().cause)
    }

    @Test fun endForSessionChangeWithoutTokenTearsDownLocallyWithoutCallingServer() = runTest {
        val h = Harness(this)
        h.live()
        h.store.endForSessionChange(accessToken = null)
        runCurrent()
        assertNull(h.store.call.value)
        assertTrue(h.transport.media.closed)
        assertNull(h.events.sink)
        assertEquals(emptyList(), h.api.stops)
        assertEquals(emptyList(), h.api.explicitStops)
        assertEquals(AgentVoiceCallEndCause.SignedOut, h.ended.single().cause)
    }

    @Test fun endForSessionChangeWhileStartInFlightUsesExplicitTokenOrSkipsStopOnLateAnswer() = runTest {
        // Case 1: explicit prior-account token captured before session swap -> late 201 stops with that token.
        val withToken = Harness(this)
        withToken.start()
        withToken.listener.onOfferReady("offer-sdp")
        runCurrent()
        withToken.store.endForSessionChange(accessToken = "prior-token-inflight")
        runCurrent()
        assertNull(withToken.store.call.value)
        withToken.api.answer.complete(
            AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)),
        )
        runCurrent()
        assertEquals(emptyList(), withToken.api.stops)
        assertEquals(listOf(callId to "prior-token-inflight"), withToken.api.explicitStops)

        // Case 2: external session clear (no prior token) -> late 201 must NOT call /stop as the incoming account.
        val withoutToken = Harness(this)
        withoutToken.start()
        withoutToken.listener.onOfferReady("offer-sdp")
        runCurrent()
        withoutToken.store.endForSessionChange(accessToken = null)
        runCurrent()
        assertNull(withoutToken.store.call.value)
        withoutToken.api.answer.complete(
            AgentCodexRealtimeStartOutcome.Started(AgentCodexRealtimeCallStarted(callId, "answer-sdp", null)),
        )
        runCurrent()
        assertEquals(emptyList(), withoutToken.api.stops)
        assertEquals(emptyList(), withoutToken.api.explicitStops)
    }

    @Test fun endForSessionChangeAndResetOnSignOutDismissAlreadyEndedAndFailedCards() = runTest {
        // Already ended call summary card must be dismissed on account switch / sign-out.
        val endedHarness = Harness(this)
        endedHarness.live()
        endedHarness.store.hangUp()
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Ended, endedHarness.state.phase)
        assertEquals(1, endedHarness.ended.size)

        endedHarness.store.endForSessionChange(accessToken = "prior-tok")
        runCurrent()
        assertNull(endedHarness.store.call.value)
        assertEquals(1, endedHarness.ended.size, "must not double-report an already-ended call")
        assertEquals(emptyList(), endedHarness.api.explicitStops)

        // Failed call card must also be dismissed on resetOnSignOut().
        val failedHarness = Harness(this)
        failedHarness.start()
        failedHarness.listener.onOfferReady("offer-sdp")
        failedHarness.api.answer.complete(
            AgentCodexRealtimeStartOutcome.Refused(AgentVoiceCallProblem.AgentOffline, code = "agent_offline"),
        )
        runCurrent()
        assertEquals(AgentVoiceCallPhase.Failed, failedHarness.state.phase)

        failedHarness.store.resetOnSignOut()
        runCurrent()
        assertNull(failedHarness.store.call.value)
        assertEquals(1, failedHarness.ended.size)
    }

    @Test fun networkApiStopWithAccessTokenPostsDirectlyWithExplicitBearer() = runTest {
        var ambientCalls = 0
        var rawUrl: String? = null
        var rawMethod: String? = null
        var rawHeaders: Map<String, String> = emptyMap()
        var rawBody: String? = null
        val client =
            object : RaftNetworkClient {
                override fun currentApiBaseUrl(): String = "https://api.raft.build/api/"

                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: build.raft.app.model.ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    ambientCalls += 1
                    return HomeNetworkResponse(code = 204, bodyText = "")
                }

                override suspend fun requestRawAbsoluteUrl(
                    priority: DataRequestPriority,
                    url: String,
                    method: String,
                    headers: Map<String, String>,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    rawUrl = url
                    rawMethod = method
                    rawHeaders = headers
                    rawBody = bodyText
                    return HomeNetworkResponse(code = 204, bodyText = "")
                }
            }
        val api = RaftAgentCodexRealtimeNetworkApi(client)
        val ok = api.stopWithAccessToken("srv-1", "agent-1", callId, "  prior-secret-tok  ")
        assertTrue(ok)
        assertEquals(0, ambientCalls, "must never read ambient session store")
        assertEquals("https://api.raft.build/api/agents/agent-1/codex-realtime/calls/$callId/stop", rawUrl)
        assertEquals("POST", rawMethod)
        assertEquals("Bearer prior-secret-tok", rawHeaders["Authorization"])
        assertEquals("srv-1", rawHeaders["X-Server-Id"])
        assertEquals("{}", rawBody)
    }

    @Test fun sessionLifecycleRegistryNotifiesRegisteredStoresAndUnregistersCleanly() {
        val owner = Any()
        val received = mutableListOf<String?>()
        RaftAgentVoiceCallSessionLifecycle.register(owner) { received += it }
        try {
            RaftAgentVoiceCallSessionLifecycle.endForSessionChange("tok-1")
            RaftAgentVoiceCallSessionLifecycle.endForSessionChange(null)
            assertEquals(listOf("tok-1", null), received)
        } finally {
            RaftAgentVoiceCallSessionLifecycle.unregister(owner)
        }
        RaftAgentVoiceCallSessionLifecycle.endForSessionChange("tok-after-unregister")
        assertEquals(listOf("tok-1", null), received)
    }
}
