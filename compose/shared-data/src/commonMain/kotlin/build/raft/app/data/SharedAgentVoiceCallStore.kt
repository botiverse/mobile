package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentCodexRealtimeEventReceived
import build.raft.app.model.AgentCodexRealtimeSideband
import build.raft.app.model.RealtimeEvent
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The one agent voice call of this app (Codex Realtime, `codex_realtime_voice_v0`, #wg-mobile-sync:#480).
// Port of botiverse/slock packages/web/src/features/agent/agentVoiceCallStore.ts (32f0adc04) over a
// platform [CodexRealtimeTransport]:
//
//   Starting (microphone, ICE servers, offer, POST …/codex-realtime/calls)
//     → Connecting (answer applied, media connecting)
//     → Live ⇄ Reconnecting
//     → Ended (how long, and why: Left / Closed / Lost / Interrupted) or Failed (why).
//
// Differences from the web, on purpose:
// - Live is when the media connects, not when the answer is applied, and media that does not connect within
//   [CODEX_REALTIME_CONNECT_TIMEOUT_MS] (or whose ICE fails first) fails the call as
//   [AgentVoiceCallProblem.ConnectFailed]: a network that can't reach OpenAI says so instead of a ticking call.
// - "Speaker" switches the route (speaker / earpiece); there is no "Sound off" and no autoplay unlock.
// - An interruption (phone call) ends the call.
// Shared with the web: hanging up before the call is live just closes the card; the server hears the stop at
// most once, and never after it closed the call itself; a start answer that comes after a hang-up is stopped.

/** How many caption lines a call keeps in memory for the scrollable transcript view (web `MAX_CAPTIONS_KEPT`). */
@RaftCoreInternalApi
const val AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT: Int = 200
private const val FINISHED_CAPTIONS_KEPT: Int = 200
/** web `LIMIT_MARGIN_MS`: a server close this close to the longest call is the limit, not a fault. */
private const val CALL_LIMIT_MARGIN_MS: Long = 60_000L

/** Where a call is (web `AgentVoiceCallPhase`). */
@RaftCoreInternalApi
enum class AgentVoiceCallPhase { Starting, Connecting, Live, Reconnecting, Ended, Failed }

/** Why a live call ended (web `EndReason` + [Interrupted]). */
@RaftCoreInternalApi
enum class AgentVoiceCallEndReason {
    /** The person hung up. */
    Left,
    /** The server or the agent's Computer closed it (limit, agent stopped, access revoked, ...). */
    Closed,
    /** The media connection was lost. */
    Lost,
    /** A phone call or another app took the audio. */
    Interrupted,
}

/**
 * How a call ended, for telemetry (`mobile.agent_voice_call.ended`, `endCause`) and the diagnostics log. One
 * per call; ICE failure and the connect timeout are their own causes so failed networks can be counted.
 */
@RaftCoreInternalApi
enum class AgentVoiceCallEndCause(val wireName: String) {
    /** Hung up while live. */
    CallerHangup("caller_hangup"),
    /** Hung up (or the card closed) before the call was live. */
    CallerCancelled("caller_cancelled"),
    SignedOut("signed_out"),
    /** No transport on this platform. */
    TransportUnavailable("transport_unavailable"),
    /** Microphone or offer failure: nothing was sent. */
    OfferFailed("offer_failed"),
    /** The server refused the start (see `startCode`). */
    StartRefused("start_refused"),
    /** ICE failed (before or after the call was live). */
    IceFailed("ice_failed"),
    /** The media did not connect within [CODEX_REALTIME_CONNECT_TIMEOUT_MS]. */
    ConnectTimeout("connect_timeout"),
    /** `agent:codex_realtime:event` `closed` (see `closedReason`). */
    ServerClosed("server_closed"),
    Interrupted("interrupted"),
}

/** One finished call, for telemetry. No transcript, no SDP. */
@RaftCoreInternalApi
data class AgentVoiceCallEndSummary(
    val serverId: String,
    val agentId: String,
    val callId: String?,
    val cause: AgentVoiceCallEndCause,
    /** The media connected at some point. */
    val connected: Boolean,
    /** From live to the end; null when it never was live. */
    val durationMs: Long?,
    val problem: AgentVoiceCallProblem?,
    /** The refused start's server code (or `http_<status>`). */
    val startCode: String? = null,
    /** The server's `closed` reason. */
    val closedReason: String? = null,
    /** How many ICE servers the call was offered (0: direct). */
    val iceServerCount: Int = 0,
)

/** Client trace event for one finished call (through [RaftClientTraceEvents], the web trace receiver). */
@RaftCoreInternalApi const val AGENT_VOICE_CALL_ENDED_TRACE_EVENT: String = "mobile.agent_voice_call.ended"

/** [AGENT_VOICE_CALL_ENDED_TRACE_EVENT]'s attributes: ids, how it ended, never a transcript or SDP. */
@RaftCoreInternalApi
fun agentVoiceCallEndedTraceAttrs(summary: AgentVoiceCallEndSummary): JsonObject =
    buildJsonObject {
        put("agent_id", summary.agentId)
        summary.callId?.let { put("call_id", it) }
        put("end_cause", summary.cause.wireName)
        put("connected", summary.connected)
        summary.durationMs?.let { put("duration_ms", it.coerceAtLeast(0L)) }
        summary.problem?.let { put("problem", it.name) }
        summary.startCode?.let { put("start_code", it) }
        summary.closedReason?.let { put("closed_reason", it) }
        put("ice_servers", summary.iceServerCount)
    }

/** The agent called, as the call card shows it. */
@RaftCoreInternalApi
data class AgentVoiceCallee(
    val id: String,
    val name: String,
    val avatarWireValue: String? = null,
)

/** One caption line (web `AgentVoiceCaption`). */
@RaftCoreInternalApi
data class AgentVoiceCaption(
    val id: String,
    val mine: Boolean,
    val text: String,
    val final: Boolean,
)

/** The current (or just finished) call. */
@RaftCoreInternalApi
data class AgentVoiceCallState(
    val agent: AgentVoiceCallee,
    val serverId: String,
    val callId: String? = null,
    val phase: AgentVoiceCallPhase = AgentVoiceCallPhase.Starting,
    /** When the media first connected (epoch ms), for the timer. */
    val liveSinceEpochMs: Long? = null,
    /** How long it lasted, once [AgentVoiceCallPhase.Ended]. */
    val durationMs: Long? = null,
    val endReason: AgentVoiceCallEndReason? = null,
    /** Closed by the server within a minute of [CODEX_REALTIME_CALL_MAX_MINUTES]. */
    val limitReached: Boolean = false,
    val problem: AgentVoiceCallProblem? = null,
    /** The refused request's trace id, shown with the problem (AGENTS.md "Errors carry the trace ID"). */
    val problemTraceId: String? = null,
    /** The microphone stopped sending mid-call (Mute is unavailable). */
    val micLost: Boolean = false,
    val muted: Boolean = false,
    val speakerOn: Boolean = true,
    /** Where the agent's voice plays, as the transport last said; null before it said. */
    val audioRoute: CodexRealtimeAudioRoute? = null,
    val agentSpeaking: Boolean = false,
    /** Recent caption lines from this call, in chronological order (bounded at [AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT]). */
    val captions: List<AgentVoiceCaption> = emptyList(),
    /** Bumped when a Call button is pressed during this call, to bring the card forward. */
    val focusNonce: Long = 0L,
) {
    val isActive: Boolean
        get() = phase != AgentVoiceCallPhase.Ended && phase != AgentVoiceCallPhase.Failed
}

/** A call's length as m:ss (web `formatCallClock`). */
@RaftCoreInternalApi
fun formatAgentVoiceCallClock(durationMs: Long): String {
    val seconds = (durationMs / 1000L).coerceAtLeast(0L)
    return "${seconds / 60L}:${(seconds % 60L).toString().padStart(2, '0')}"
}

/**
 * web `withCaption`: the line with [line]'s id replaced (or added); a finished line with empty text withdraws
 * its line, an unfinished empty one changes nothing. Keeps up to [maxLines] most recent lines.
 */
@RaftCoreInternalApi
fun withAgentVoiceCaption(
    lines: List<AgentVoiceCaption>,
    line: AgentVoiceCaption,
    maxLines: Int = AGENT_VOICE_CALL_MAX_CAPTIONS_KEPT,
): List<AgentVoiceCaption> {
    if (line.text.isEmpty()) return if (line.final) lines.filterNot { it.id == line.id } else lines
    val at = lines.indexOfFirst { it.id == line.id }
    val next = if (at == -1) lines + line else lines.mapIndexed { index, earlier -> if (index == at) line else earlier }
    return if (maxLines <= 0) {
        emptyList()
    } else if (next.size > maxLines) {
        next.takeLast(maxLines)
    } else {
        next
    }
}

/**
 * Captions of one call from `transcript_delta` / `transcript_done` (web `onSocketEvent` + the store's finished-id
 * guard): deltas build the open line of their role (`"user"` is the caller, any other role the agent), a done
 * frame finishes it, and a late delta for a finished line is dropped.
 */
@RaftCoreInternalApi
class AgentVoiceCaptionAssembler {
    private class OpenLine(val id: String, var text: String)

    private val open = mutableMapOf<Boolean, OpenLine>()
    private val finished = LinkedHashSet<String>()
    private var seq = 0
    var lines: List<AgentVoiceCaption> = emptyList()
        private set

    /** Applies one frame; returns the caption line it made (null for a frame that changes nothing). */
    fun accept(sideband: AgentCodexRealtimeSideband): AgentVoiceCaption? {
        val line =
            when (sideband) {
                is AgentCodexRealtimeSideband.TranscriptDelta -> {
                    val mine = sideband.role == "user"
                    val current = open.getOrPut(mine) { OpenLine(nextId(), "") }
                    current.text += sideband.delta
                    AgentVoiceCaption(id = current.id, mine = mine, text = current.text, final = false)
                }
                is AgentCodexRealtimeSideband.TranscriptDone -> {
                    val mine = sideband.role == "user"
                    val id = open.remove(mine)?.id ?: nextId()
                    AgentVoiceCaption(id = id, mine = mine, text = sideband.text, final = true)
                }
                else -> return null
            }
        if (!line.final && line.id in finished) return null
        if (line.final) {
            finished += line.id
            while (finished.size > FINISHED_CAPTIONS_KEPT) finished.remove(finished.first())
        }
        lines = withAgentVoiceCaption(lines, line)
        return line
    }

    private fun nextId(): String = "cr-cap-${++seq}"
}

/** Where a call's `agent:codex_realtime:event` frames come from: subscribe for the call, unsubscribe at its end. */
@RaftCoreInternalApi
fun interface AgentVoiceCallEventSource {
    fun subscribe(sink: (RealtimeEvent) -> Unit): () -> Unit
}

/**
 * Picks a single delivering server socket for one call's user-room `agent:codex_realtime:event` stream.
 *
 * The server emits `agent:codex_realtime:event` to `user:<callerId>` with no `serverId` field, so when
 * multi-session realtime keeps multiple server sockets connected, every connected socket delivers the
 * same `transcript_delta` / `transcript_done` / `closed` frame. Preferring [callServerId] while it is
 * connected — and otherwise pinning one fallback connected socket until it drops — avoids duplicating
 * caption deltas while still receiving captions on cross-server Activity dials and mid-call server
 * switches.
 */
@RaftCoreInternalApi
class AgentVoiceCallDeliverySocketSelector(
    private val callServerId: String,
    private val isServerConnected: (String) -> Boolean,
) {
    private val lock = SynchronizedObject()
    private val normalizedCallServerId = callServerId.trim()
    private var pinnedServerId: String? = null

    fun shouldAccept(envelopeServerId: String): Boolean {
        val server = envelopeServerId.trim().takeIf { it.isNotEmpty() } ?: return true
        return synchronized(lock) {
            if (normalizedCallServerId.isNotEmpty() && server == normalizedCallServerId) {
                pinnedServerId = normalizedCallServerId
                return@synchronized true
            }
            if (normalizedCallServerId.isNotEmpty() && isServerConnected(normalizedCallServerId)) {
                return@synchronized false
            }
            val pinned = pinnedServerId
            if (pinned != null && pinned != server && isServerConnected(pinned)) {
                return@synchronized false
            }
            pinnedServerId = server
            true
        }
    }
}

/**
 * The app's single agent voice call, across pages, tabs and server switches until it is hung up or its card is
 * closed. Listener callbacks come on any thread; every state change goes through [lock].
 */
@RaftCoreInternalApi
class SharedAgentVoiceCallStore(
    private val api: AgentCodexRealtimeApi,
    private val scope: CoroutineScope,
    private val transportProvider: () -> CodexRealtimeTransport? = CodexRealtimeTransportRegistry::currentOrNull,
    private val iceServerProvider: CodexRealtimeIceServerProvider = DirectCodexRealtimeIceServerProvider,
    private val nowEpochMillis: () -> Long = ::raftNowEpochMillis,
    private val connectTimeoutMs: Long = CODEX_REALTIME_CONNECT_TIMEOUT_MS,
    private val onEnded: (AgentVoiceCallEndSummary) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    /** How `tellServerOnce` authenticates `/stop` (web `StopAuth`, slock #20382). */
    private sealed interface StopAuth {
        /** Normal hang-up while still signed in as the caller: uses ambient network client auth. */
        data object Ambient : StopAuth

        /** Session already cleared or switched without a verified prior token: skip `/stop`. */
        data object Skip : StopAuth

        /** Verified prior-account access token captured before logout or account switch. */
        data class ExplicitToken(val accessToken: String) : StopAuth
    }

    private class Session(
        val agent: AgentVoiceCallee,
        val serverId: String,
        val transport: CodexRealtimeTransport,
        val events: AgentVoiceCallEventSource,
    ) {
        val captions = AgentVoiceCaptionAssembler()
        var media: CodexRealtimeTransportSession? = null

        /** Completed once [CodexRealtimeTransport.open] returned, null if it threw (onMicReady may come before). */
        val opened = CompletableDeferred<CodexRealtimeTransportSession?>()
        var unsubscribe: (() -> Unit)? = null
        var callId: String? = null
        var iceServerCount: Int = 0
        var muted: Boolean = false
        var speakerOn: Boolean = true
        var connected: Boolean = false
        var watchdog: Job? = null
        var done: Boolean = false
        var stopSent: Boolean = false
        var stopAuth: StopAuth = StopAuth.Ambient
        var sawCaption: Boolean = false

        /**
         * This agent's frames that came before the 201 told the callId (a `closed` can beat the answer): replayed
         * once the callId is known, those of other calls dropped then.
         */
        val early = ArrayList<AgentCodexRealtimeEventReceived>()
    }

    /** How one call ends: the cause, and either a problem (Failed), an end reason (Ended), or dismiss (card goes). */
    private data class Ending(
        val cause: AgentVoiceCallEndCause,
        val reason: AgentVoiceCallEndReason? = null,
        val problem: AgentVoiceCallProblem? = null,
        val dismiss: Boolean = false,
        val tellServer: Boolean = true,
        val traceId: String? = null,
        val startCode: String? = null,
        val closedReason: String? = null,
    )

    private val lock = SynchronizedObject()
    private var session: Session? = null
    private val callState = MutableStateFlow<AgentVoiceCallState?>(null)

    /** The current call, or null when there is none. */
    val call: StateFlow<AgentVoiceCallState?> = callState.asStateFlow()

    /**
     * Calls [agent] on [serverId], its captions and close coming from [events]. During another call this only
     * brings that call's card forward.
     */
    fun startCall(agent: AgentVoiceCallee, serverId: String, events: AgentVoiceCallEventSource) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAgentId = agent.id.trim().takeIf { it.isNotEmpty() } ?: return
        val callee = agent.copy(id = cleanAgentId, name = agent.name.trim().ifEmpty { cleanAgentId })
        val started =
            synchronized(lock) {
                val current = callState.value
                if (current != null && current.isActive) {
                    callState.value = current.copy(focusNonce = current.focusNonce + 1L)
                    return
                }
                val transport = transportProvider()?.takeIf { it.isSupported }
                if (transport == null) {
                    session = null
                    callState.value =
                        AgentVoiceCallState(
                            agent = callee,
                            serverId = cleanServerId,
                            phase = AgentVoiceCallPhase.Failed,
                            problem = AgentVoiceCallProblem.Unavailable,
                        )
                    null
                } else {
                    val next = Session(callee, cleanServerId, transport, events)
                    session = next
                    callState.value = AgentVoiceCallState(agent = callee, serverId = cleanServerId)
                    next
                }
            }
        if (started == null) {
            report(
                AgentVoiceCallEndSummary(
                    serverId = cleanServerId,
                    agentId = cleanAgentId,
                    callId = null,
                    cause = AgentVoiceCallEndCause.TransportUnavailable,
                    connected = false,
                    durationMs = null,
                    problem = AgentVoiceCallProblem.Unavailable,
                ),
            )
            return
        }
        scope.launch { open(started) }
    }

    /** Hangs up: before the call is live the card just goes; once live it says how long the call lasted. */
    fun hangUp() {
        val (current, live) =
            synchronized(lock) {
                val current = session ?: return
                current to (callState.value?.liveSinceEpochMs != null)
            }
        finish(
            current,
            if (live) {
                Ending(cause = AgentVoiceCallEndCause.CallerHangup, reason = AgentVoiceCallEndReason.Left)
            } else {
                Ending(cause = AgentVoiceCallEndCause.CallerCancelled, dismiss = true)
            },
        )
    }

    /** Takes an ended or failed call's card down. */
    fun close() {
        synchronized(lock) {
            val current = callState.value ?: return
            if (current.isActive) return
            session = null
            callState.value = null
        }
    }

    fun toggleMute() {
        val (media, muted) =
            synchronized(lock) {
                val current = session ?: return
                if (current.done || callState.value?.micLost == true) return
                current.muted = !current.muted
                callState.value = callState.value?.copy(muted = current.muted)
                current.media to current.muted
            }
        runCatching { media?.setMuted(muted) }
    }

    fun toggleSpeaker() {
        val (media, speakerOn) =
            synchronized(lock) {
                val current = session ?: return
                if (current.done) return
                current.speakerOn = !current.speakerOn
                callState.value = callState.value?.copy(speakerOn = current.speakerOn)
                current.media to current.speakerOn
            }
        runCatching { media?.setSpeakerOn(speakerOn) }
    }

    /** Signed out while the caller's session is still active: the call ends now and its card goes. */
    fun resetOnSignOut() {
        val current =
            synchronized(lock) {
                val active = session?.takeIf { !it.done }
                if (active == null) {
                    session = null
                    callState.value = null
                }
                active
            }
        if (current != null) {
            finish(current, Ending(cause = AgentVoiceCallEndCause.SignedOut, dismiss = true))
        }
    }

    /**
     * Ends any active call and dismisses any open call card (including an already ended or failed
     * summary card) when the session signs out, switches accounts, or is cleared externally (web
     * `endForSessionChange`, slock #20382).
     *
     * Pass a verified prior-account [accessToken] when available so `/stop` goes out authenticated
     * explicitly as that prior account (never as an incoming account in the session store); omit or
     * pass null to tear down local media and UI without calling `/stop`.
     */
    fun endForSessionChange(accessToken: String? = null) {
        val stopAuth =
            accessToken?.trim()?.takeIf { it.isNotEmpty() }?.let(StopAuth::ExplicitToken) ?: StopAuth.Skip
        val active =
            synchronized(lock) {
                val current = session?.takeIf { !it.done }
                if (current != null) {
                    current.stopAuth = stopAuth
                    current
                } else {
                    session = null
                    callState.value = null
                    null
                }
            }
        if (active != null) {
            finish(
                active,
                Ending(
                    cause = AgentVoiceCallEndCause.SignedOut,
                    dismiss = true,
                    tellServer = stopAuth !is StopAuth.Skip,
                ),
            )
        }
    }

    /** Microphone first (the transport says [CodexRealtimeTransportListener.onMicReady]), as the web does. */
    private fun open(current: Session) {
        val config =
            synchronized(lock) {
                if (current.done) return
                CodexRealtimeTransportConfig(muted = current.muted, speakerOn = current.speakerOn)
            }
        val media =
            try {
                current.transport.open(config, listenerFor(current))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                current.opened.complete(null)
                finish(current, Ending(cause = AgentVoiceCallEndCause.OfferFailed, problem = AgentVoiceCallProblem.Failed))
                return
            }
        val closeNow =
            synchronized(lock) {
                if (current.done) {
                    true
                } else {
                    current.media = media
                    false
                }
            }
        current.opened.complete(media)
        if (closeNow) runCatching { media.close() }
    }

    /** The microphone is on: ICE servers fresh from the server (no caching), then the offer. */
    private suspend fun offerWithIceServers(current: Session) {
        val ice =
            when (
                val outcome =
                    resolveCodexRealtimeIceServers(
                        provider = iceServerProvider,
                        serverId = current.serverId,
                        agentId = current.agent.id,
                        nowEpochMillis = nowEpochMillis,
                        log = log,
                    )
            ) {
                is CodexRealtimeIceServersOutcome.Servers -> outcome.servers
                is CodexRealtimeIceServersOutcome.Refused -> {
                    // Refused exactly as /calls would refuse; /calls is not asked.
                    finish(
                        current,
                        Ending(
                            cause = AgentVoiceCallEndCause.StartRefused,
                            problem = outcome.problem,
                            traceId = outcome.traceId,
                            startCode = "ice_servers_${outcome.code}",
                        ),
                    )
                    return
                }
            }
        current.opened.await()
        val media =
            synchronized(lock) {
                if (current.done) return
                current.iceServerCount = ice.servers.size
                // Subscribed before the start request: no frame of this call can come before its 201, and frames
                // of other calls are dropped by callId.
                current.unsubscribe = current.events.subscribe { event -> consume(current, event) }
                current.media
            } ?: return
        try {
            media.createOffer(ice.servers, ice.gatherTimeoutMs)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            finish(current, Ending(cause = AgentVoiceCallEndCause.OfferFailed, problem = AgentVoiceCallProblem.Failed))
        }
    }

    private fun listenerFor(current: Session): CodexRealtimeTransportListener =
        object : CodexRealtimeTransportListener {
            override fun onMicReady() {
                if (synchronized(lock) { current.done }) return
                scope.launch { offerWithIceServers(current) }
            }

            override fun onOfferReady(sdp: String) {
                if (synchronized(lock) { current.done }) return
                scope.launch { postOffer(current, sdp) }
            }

            override fun onOfferFailed(failure: CodexRealtimeOfferFailure) {
                val problem =
                    when (failure) {
                        CodexRealtimeOfferFailure.MicPermission -> AgentVoiceCallProblem.MicPermission
                        CodexRealtimeOfferFailure.MicBusy -> AgentVoiceCallProblem.MicBusy
                        CodexRealtimeOfferFailure.MicNone -> AgentVoiceCallProblem.MicNone
                        CodexRealtimeOfferFailure.Failed -> AgentVoiceCallProblem.Failed
                    }
                finish(current, Ending(cause = AgentVoiceCallEndCause.OfferFailed, problem = problem))
            }

            override fun onConnectionState(state: CodexRealtimeConnectionState) {
                when (state) {
                    CodexRealtimeConnectionState.Connected -> {
                        val watchdog =
                            synchronized(lock) {
                                if (current.done || session !== current) return
                                current.connected = true
                                val call = callState.value ?: return
                                callState.value =
                                    call.copy(
                                        phase = AgentVoiceCallPhase.Live,
                                        liveSinceEpochMs = call.liveSinceEpochMs ?: nowEpochMillis(),
                                    )
                                current.watchdog.also { current.watchdog = null }
                            }
                        watchdog?.cancel()
                    }
                    CodexRealtimeConnectionState.Disconnected ->
                        synchronized(lock) {
                            if (current.done || session !== current || !current.connected) return
                            callState.value = callState.value?.copy(phase = AgentVoiceCallPhase.Reconnecting)
                        }
                    CodexRealtimeConnectionState.Failed -> {
                        val wasConnected = synchronized(lock) { current.connected }
                        finish(
                            current,
                            if (wasConnected) {
                                Ending(cause = AgentVoiceCallEndCause.IceFailed, reason = AgentVoiceCallEndReason.Lost)
                            } else {
                                Ending(cause = AgentVoiceCallEndCause.IceFailed, problem = AgentVoiceCallProblem.ConnectFailed)
                            },
                        )
                    }
                }
            }

            override fun onMicLost() {
                synchronized(lock) {
                    if (current.done || session !== current) return
                    callState.value = callState.value?.copy(micLost = true)
                }
            }

            override fun onAudioRoute(route: CodexRealtimeAudioRoute) {
                synchronized(lock) {
                    if (current.done || session !== current) return
                    callState.value = callState.value?.copy(audioRoute = route)
                }
            }

            override fun onInterrupted() {
                val wasConnected = synchronized(lock) { current.connected }
                finish(
                    current,
                    if (wasConnected) {
                        Ending(cause = AgentVoiceCallEndCause.Interrupted, reason = AgentVoiceCallEndReason.Interrupted)
                    } else {
                        Ending(cause = AgentVoiceCallEndCause.Interrupted, problem = AgentVoiceCallProblem.Interrupted)
                    },
                )
            }

            override fun onHangUpRequested() {
                if (synchronized(lock) { session === current }) hangUp()
            }
        }

    private suspend fun postOffer(current: Session, sdp: String) {
        val outcome = api.start(current.serverId, current.agent.id, sdp)
        when (outcome) {
            is AgentCodexRealtimeStartOutcome.Refused ->
                finish(
                    current,
                    Ending(
                        cause = AgentVoiceCallEndCause.StartRefused,
                        problem = outcome.problem,
                        traceId = outcome.traceId,
                        startCode = outcome.code,
                    ),
                )
            is AgentCodexRealtimeStartOutcome.Started -> {
                val media =
                    synchronized(lock) {
                        current.callId = outcome.started.callId
                        if (current.done || session !== current) {
                            null
                        } else {
                            callState.value =
                                callState.value?.copy(callId = outcome.started.callId, phase = AgentVoiceCallPhase.Connecting)
                            current.media
                        }
                    }
                if (media == null) {
                    // Hung up while the start was on its way: the server's call must not be left running.
                    tellServerOnce(current)
                    return
                }
                armWatchdog(current)
                runCatching { media.applyAnswer(outcome.started.sdp) }
                    .onFailure {
                        finish(current, Ending(cause = AgentVoiceCallEndCause.IceFailed, problem = AgentVoiceCallProblem.ConnectFailed))
                    }
                // Frames that beat the 201 (a `closed` ends the call now, not at the watchdog).
                val early = synchronized(lock) { current.early.toList().also { current.early.clear() } }
                early.forEach { consume(current, it) }
            }
        }
    }

    private fun armWatchdog(current: Session) {
        val job =
            scope.launch {
                delay(connectTimeoutMs)
                val stillConnecting = synchronized(lock) { !current.done && !current.connected }
                if (stillConnecting) {
                    finish(current, Ending(cause = AgentVoiceCallEndCause.ConnectTimeout, problem = AgentVoiceCallProblem.ConnectFailed))
                }
            }
        val cancel =
            synchronized(lock) {
                if (current.done || current.connected) {
                    true
                } else {
                    current.watchdog = job
                    false
                }
            }
        if (cancel) job.cancel()
    }

    private companion object {
        /** Early frames kept per call before its callId is known (captions of the first words, a `closed`). */
        const val EARLY_FRAMES_MAX = 64
    }

    private fun consume(current: Session, event: RealtimeEvent) {
        if (event !is AgentCodexRealtimeEventReceived) return
        val closed =
            synchronized(lock) {
                if (current.done || session !== current) return
                if (event.agentId != current.agent.id) return
                val callId = current.callId
                if (callId == null) {
                    if (current.early.size < EARLY_FRAMES_MAX) current.early += event
                    return
                }
                if (event.callId != callId) return
                when (val sideband = event.event) {
                    is AgentCodexRealtimeSideband.Closed -> sideband
                    is AgentCodexRealtimeSideband.Error -> {
                        log("agent_voice_call_sideband_error callId=$callId")
                        null
                    }
                    else -> {
                        val line = current.captions.accept(sideband) ?: return
                        if (!current.sawCaption) {
                            current.sawCaption = true
                            log("agent_voice_call_caption_started callId=$callId")
                        }
                        val call = callState.value ?: return
                        callState.value =
                            call.copy(
                                captions = current.captions.lines,
                                agentSpeaking = if (line.mine) call.agentSpeaking else !line.final,
                            )
                        null
                    }
                }
            } ?: return
        val wasConnected = synchronized(lock) { current.connected }
        finish(
            current,
            if (wasConnected) {
                Ending(
                    cause = AgentVoiceCallEndCause.ServerClosed,
                    reason = AgentVoiceCallEndReason.Closed,
                    tellServer = false,
                    closedReason = closed.reason,
                )
            } else {
                Ending(
                    cause = AgentVoiceCallEndCause.ServerClosed,
                    problem = AgentVoiceCallProblem.Failed,
                    tellServer = false,
                    closedReason = closed.reason,
                )
            },
        )
    }

    /** The one way out of a call: close the media, stop listening, tell the server (once), say how it went. */
    private fun finish(current: Session, ending: Ending) {
        val summary =
            synchronized(lock) {
                if (current.done) return
                current.done = true
                current.watchdog?.cancel()
                current.watchdog = null
                val call = callState.value?.takeIf { session === current }
                val liveSince = call?.liveSinceEpochMs
                val durationMs = liveSince?.let { (nowEpochMillis() - it).coerceAtLeast(0L) }
                // Ended (it was live and nothing went wrong), dismissed (no card, no problem), or Failed with why.
                val problem =
                    when {
                        ending.problem == null && durationMs != null -> null
                        ending.dismiss -> null
                        else -> ending.problem ?: AgentVoiceCallProblem.Failed
                    }
                if (session === current) {
                    if (ending.dismiss) {
                        session = null
                        callState.value = null
                    } else if (call != null) {
                        val quiet = call.copy(agentSpeaking = false, micLost = false)
                        callState.value =
                            if (problem == null) {
                                quiet.copy(
                                    phase = AgentVoiceCallPhase.Ended,
                                    durationMs = durationMs,
                                    endReason = ending.reason,
                                    limitReached =
                                        ending.reason == AgentVoiceCallEndReason.Closed &&
                                            (durationMs ?: 0L) >= CODEX_REALTIME_CALL_MAX_MINUTES * 60_000L - CALL_LIMIT_MARGIN_MS,
                                )
                            } else {
                                quiet.copy(
                                    phase = AgentVoiceCallPhase.Failed,
                                    endReason = ending.reason,
                                    problem = problem,
                                    problemTraceId = ending.traceId,
                                )
                            }
                    }
                }
                AgentVoiceCallEndSummary(
                    serverId = current.serverId,
                    agentId = current.agent.id,
                    callId = current.callId,
                    cause = ending.cause,
                    connected = current.connected,
                    durationMs = durationMs,
                    problem = problem,
                    startCode = ending.startCode,
                    closedReason = ending.closedReason,
                    iceServerCount = current.iceServerCount,
                )
            }
        val media = synchronized(lock) { current.media }
        runCatching { media?.close() }
        val unsubscribe = synchronized(lock) { current.unsubscribe.also { current.unsubscribe = null } }
        runCatching { unsubscribe?.invoke() }
        if (ending.tellServer) tellServerOnce(current)
        report(summary)
    }

    private fun tellServerOnce(current: Session) {
        val (callId, auth) =
            synchronized(lock) {
                if (current.stopSent) return
                val id = current.callId ?: return
                current.stopSent = true
                id to current.stopAuth
            }
        when (auth) {
            StopAuth.Skip -> return
            StopAuth.Ambient ->
                scope.launch { runCatching { api.stop(current.serverId, current.agent.id, callId) } }
            is StopAuth.ExplicitToken ->
                scope.launch {
                    runCatching { api.stopWithAccessToken(current.serverId, current.agent.id, callId, auth.accessToken) }
                }
        }
    }

    private fun report(summary: AgentVoiceCallEndSummary) {
        log(
            "agent_voice_call_end cause=${summary.cause.wireName} connected=${summary.connected} " +
                "durationMs=${summary.durationMs ?: -1} problem=${summary.problem?.name ?: "none"} " +
                "startCode=${summary.startCode ?: "none"} closedReason=${summary.closedReason ?: "none"} " +
                "iceServers=${summary.iceServerCount}",
        )
        runCatching { onEnded(summary) }
    }
}

/**
 * Process-wide lifecycle hook so [AuthDataSource] can end any active or ended agent voice call
 * synchronously before revoking tokens, clearing the session, or replacing the session with
 * another account (slock #20382, #proj-raft-ui:#376). Mirrors [RaftPendingMessageDeleteLogoutFlusher]
 * and [VoiceDictationReusablePoolRegistry].
 */
@RaftCoreInternalApi
object RaftAgentVoiceCallSessionLifecycle {
    private val lock = SynchronizedObject()
    private val listeners = LinkedHashMap<Any, (String?) -> Unit>()

    fun register(owner: Any, onSessionChange: (accessToken: String?) -> Unit) {
        synchronized(lock) { listeners[owner] = onSessionChange }
    }

    fun unregister(owner: Any) {
        synchronized(lock) { listeners.remove(owner) }
    }

    fun endForSessionChange(accessToken: String? = null) {
        val snapshot = synchronized(lock) { listeners.values.toList() }
        snapshot.forEach { listener -> runCatching { listener(accessToken) } }
    }
}
