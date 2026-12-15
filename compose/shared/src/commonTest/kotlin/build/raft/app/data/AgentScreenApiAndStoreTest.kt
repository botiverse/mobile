package build.raft.app.data

import build.raft.app.model.MemberId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AgentScreenApiAndStoreTest {
    private val validV2Payload =
        """
        {
          "status": "known",
          "receivedAt": "2026-12-01T12:00:05.000Z",
          "screen": {
            "step": 42,
            "budget": 8000,
            "promptTokens": 9200,
            "windows": [
              {
                "id": "w1",
                "app": "raft",
                "title": "#eng",
                "holding": "3 open",
                "onScreen": true,
                "focused": true,
                "changedAt": 42,
                "tokens": 1200,
                "lines": ["hello", "world"],
                "cut": { "at": 1, "lines": 5 }
              },
              {
                "id": "w2",
                "app": "notes",
                "title": "notes",
                "holding": "",
                "onScreen": false,
                "focused": false,
                "collapsed": true,
                "changedAt": 30,
                "tokens": 0,
                "lines": []
              }
            ],
            "windowsLeftOut": 3,
            "capturedAt": "2026-12-01T12:00:00.000Z"
          }
        }
        """.trimIndent()

    @Test
    fun strictParserHandlesNoneValidV2AndRejectsLegacyV1OrMalformedShapes() {
        assertEquals(AgentScreenReadResponse.None, parseSharedAgentScreenRead("""{"status":"none"}"""))

        val known = assertIs<AgentScreenReadResponse.Known>(parseSharedAgentScreenRead(validV2Payload))
        assertEquals("2026-12-01T12:00:05.000Z", known.receivedAt)
        assertEquals(42L, known.screen.step)
        assertEquals(8000L, known.screen.budget)
        assertEquals(3, known.screen.windowsLeftOut)
        assertEquals(2, known.screen.windows.size)
        assertEquals(AgentScreenWindowCut(at = 1, lines = 5), known.screen.windows[0].cut)
        assertTrue(known.screen.windows[1].collapsed)

        // slock #17702: legacy v1 flat-text screen payload must parse as null (failed read), never crash.
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"text":"old v1 screen","capturedAt":"2026-12-01T12:00:00.000Z"}}""",
            ),
        )
        // Unknown top-level field inside screen fails strict schema.
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[],"capturedAt":"2026-12-01T12:00:00.000Z","extra":true}}""",
            ),
        )
        // windowsLeftOut = 0 is invalid (min 1).
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[],"windowsLeftOut":0,"capturedAt":"2026-12-01T12:00:00.000Z"}}""",
            ),
        )
        // cut.lines = 0 is invalid (min 1).
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[{"id":"w1","app":"raft","title":"","holding":"","onScreen":true,"focused":false,"changedAt":1,"tokens":10,"lines":["a"],"cut":{"at":0,"lines":0}}],"capturedAt":"2026-12-01T12:00:00.000Z"}}""",
            ),
        )
        // capturedAt requires ISO-8601 datetime with offset (reject bare date or missing offset, accept +08:00).
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[],"capturedAt":"2026-12-01"}}""",
            ),
        )
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[],"capturedAt":"2026-12-01T12:00:00"}}""",
            ),
        )
        val withOffset =
            assertIs<AgentScreenReadResponse.Known>(
                parseSharedAgentScreenRead(
                    """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[],"capturedAt":"2026-12-01T20:00:00+08:00"}}""",
                ),
            )
        assertEquals("2026-12-01T20:00:00+08:00", withOffset.screen.capturedAt)

        // Screen JSON exceeding AGENT_SCREEN_MAX_BYTES (256 KiB) is rejected as null.
        val oversizedLines = (1..70).joinToString(",") { "\"${"x".repeat(AGENT_SCREEN_MAX_LINE_CHARS)}\"" }
        assertNull(
            parseSharedAgentScreenRead(
                """{"status":"known","receivedAt":"2026-12-01T12:00:05.000Z","screen":{"step":1,"budget":100,"promptTokens":100,"windows":[{"id":"w1","app":"raft","title":"","holding":"","onScreen":true,"focused":false,"changedAt":1,"tokens":10,"lines":[$oversizedLines]}],"capturedAt":"2026-12-01T12:00:00.000Z"}}""",
            ),
        )
    }

    @Test
    fun bottegaRuntimeFlagIsRegisteredAndDefaultOff() {
        assertEquals("agent_runtime_oar_bottega", AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY)
        assertTrue(AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
    }

    @Test
    fun museRuntimeFlagIsRegisteredAndDefaultOffAndExcludedFromBundledCatalog() {
        assertEquals("agent_runtime_oar_muse", AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY)
        assertTrue(AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertNull(BundledRuntimeCatalog.entry("muse"))
        assertNull(BundledRuntimeCatalog.entry("bottega"))
        val museBundled = bundledRuntimeEntry("muse")
        assertEquals("Muse Code", museBundled?.displayName)
        assertEquals("MS", museBundled?.abbreviation)
        assertTrue(museBundled?.oarOnly == true)
        assertTrue(museBundled?.experimental == true)
    }

    @Test
    fun devinRuntimeFlagIsRegisteredAndIncludedInBundledCatalog() {
        assertEquals("agent_runtime_oar_devin", AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY)
        assertTrue(AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        val devinBundled = BundledRuntimeCatalog.entry("devin")
        assertEquals("Devin CLI", devinBundled?.displayName)
        assertEquals("DV", devinBundled?.abbreviation)
        assertTrue(devinBundled?.oarOnly == true)
        assertTrue(devinBundled?.experimental == true)
        assertEquals(devinBundled, bundledRuntimeEntry("devin"))
    }

    @Test
    fun minimaxCodeRuntimeFlagIsRegisteredAndDefaultOffAndExcludedFromBundledCatalog() {
        assertEquals("agent_runtime_oar_minimax_code", AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY)
        assertTrue(AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertNull(BundledRuntimeCatalog.entry("minimax-code"))
        val minimaxBundled = bundledRuntimeEntry("minimax-code")
        assertEquals("MiniMax Code", minimaxBundled?.displayName)
        assertEquals("MM", minimaxBundled?.abbreviation)
        assertTrue(minimaxBundled?.oarOnly == true)
        assertTrue(minimaxBundled?.experimental == true)
    }

    @Test
    fun storeDoesNothingWhileDisabledOrClosedPollsEvery10sPausesHiddenAndKeepsLastGoodOnError() = runTest {
        val agentId = MemberId("a1111111-1111-4111-8111-111111111111")
        val known = assertIs<AgentScreenReadResponse.Known>(parseSharedAgentScreenRead(validV2Payload))
        val answers =
            ArrayDeque<DataResult<AgentScreenReadResponse>>(
                listOf(
                    DataResult.Error(ScreenError(code = "v1_shape")),
                    DataResult.Content(known),
                    DataResult.Error(ScreenError(code = "temporary_500")),
                    DataResult.Content(AgentScreenReadResponse.None),
                ),
            )
        var calls = 0
        val store =
            AgentScreenStore(
                getScreen = { _, _ ->
                    calls += 1
                    answers.removeFirst()
                },
                scope = backgroundScope,
                pollMillis = 10_000L,
            )

        // Flag off or view closed: zero requests.
        store.dispatch(AgentScreenIntent.Bind(serverId = "srv-1", agentId = agentId, enabled = false))
        store.dispatch(AgentScreenIntent.SetViewOpen(true))
        runCurrent()
        assertEquals(0, calls)

        // Enable while open -> initial read returns error -> Error state.
        store.dispatch(AgentScreenIntent.Bind(serverId = "srv-1", agentId = agentId, enabled = true))
        runCurrent()
        assertEquals(1, calls)
        assertEquals(AgentScreenLoadState.Error, store.state.value.load)

        // Next 10s poll recovers with Known screen.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, calls)
        assertEquals(AgentScreenLoadState.Ready(known), store.state.value.load)

        // Subsequent failed read keeps last good Ready screen shown.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(3, calls)
        assertEquals(AgentScreenLoadState.Ready(known), store.state.value.load)

        // Hidden pauses polling (no read after 30s).
        store.dispatch(AgentScreenIntent.SetHostVisible(false))
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(3, calls)

        // Showing again reads immediately and updates to None.
        store.dispatch(AgentScreenIntent.SetHostVisible(true))
        runCurrent()
        assertEquals(4, calls)
        assertEquals(AgentScreenLoadState.Ready(AgentScreenReadResponse.None), store.state.value.load)

        // Closing the view stops polling.
        store.dispatch(AgentScreenIntent.SetViewOpen(false))
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(4, calls)
    }
}
