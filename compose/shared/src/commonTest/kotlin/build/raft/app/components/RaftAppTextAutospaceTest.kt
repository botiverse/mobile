package build.raft.app.components

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import build.raft.app.RaftMonoFamily
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SyncTestPreferences
import build.raft.app.format.RaftFormatLocale
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.raftFontFamilyForWeight
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * #proj-mobile:#625: CJK/Latin auto spacing is drawn only when the server flag is on (unknown is
 * off) and the Appearance switch, on by default, is on.
 */
class RaftAppTextAutospaceTest {
    private var now = 1_000L
    private val registry = DiagnosticFeatureFlagOverrideRegistry({ now }, ReadStateV1DiagnosticOverrideController { now })
    private val server = ServerId("s1")

    private class FakeApi(private val body: String) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)
    }

    private fun flags(enabled: Boolean?): SharedServerFeatureFlags =
        SharedServerFeatureFlags(
            FakeApi(
                if (enabled == null) {
                    """{"evaluations":[]}"""
                } else {
                    """{"evaluations":[{"key":"$MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY","enabled":$enabled}]}"""
                }
            )
        )

    private fun flagOn(flags: SharedServerFeatureFlags?, serverId: String = server.value): Boolean =
        resolveRaftTextAutospaceFlag(serverFeatureFlags = flags, registry = registry, serverId = serverId)

    @AfterTest
    fun forgetPreference() = RaftTextAutospacePreference.resetForTest()

    @Test
    fun keyIsRegisteredDefaultOffAndLocallyOverridable() {
        assertEquals("mobile_text_autospace_v0", MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertTrue(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY in registry.supportedKeys)
    }

    @Test
    fun unknownOrMissingFlagMeansNoAutospace() = runBlocking {
        assertFalse(flagOn(null)) // no session
        assertFalse(flagOn(flags(true), serverId = " ")) // no server
        assertFalse(flagOn(flags(true))) // not evaluated yet
        val missing = flags(null)
        missing.prefetch(server)
        assertFalse(flagOn(missing)) // absent from the evaluation
        val off = flags(false)
        off.prefetch(server)
        assertFalse(flagOn(off))
    }

    @Test
    fun serverFlagTurnsItOnPerServer() = runBlocking {
        val on = flags(true)
        on.prefetch(server)
        assertTrue(flagOn(on))
        assertFalse(flagOn(on, serverId = "s2"))
    }

    @Test
    fun diagnosticsOverrideWinsWhenEntitled() = runBlocking {
        registry.configureEntitlement(true)
        val serverOff = flags(false)
        serverOff.prefetch(server)
        registry.setMode(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(flagOn(serverOff))
        registry.setMode(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(flagOn(serverOff))
    }

    @Test
    fun readingTheFlagNeverBumpsItsRevision() = runBlocking {
        // Each page reads the flag in composition, keyed on this revision: a read that bumped it
        // would recompose that page forever (signed out, the scope is incomplete).
        registry.configureEntitlement(true)
        val serverOff = flags(false)
        serverOff.prefetch(server)
        val revision = registry.revisionFor(MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY)
        val before = revision.value
        repeat(3) {
            flagOn(serverOff)
            flagOn(serverOff, serverId = "")
            recordRaftTextAutospaceFlagDecision(serverOff, registry, environmentId = "", accountId = "", serverId = "")
        }
        assertEquals(before, revision.value)
        // A complete scope records the decision once; the same decision again changes nothing.
        recordRaftTextAutospaceFlagDecision(serverOff, registry, "https://api.example/", "account-a", server.value)
        val recorded = revision.value
        recordRaftTextAutospaceFlagDecision(serverOff, registry, "https://api.example/", "account-a", server.value)
        assertEquals(recorded, revision.value)
    }

    @Test
    fun bothTheFlagAndTheSettingMustBeOn() {
        assertSame(RaftAppTextAutospace, resolveRaftTextAutospace(flagOn = true, settingOn = true))
        assertNull(resolveRaftTextAutospace(flagOn = true, settingOn = false))
        assertNull(resolveRaftTextAutospace(flagOn = false, settingOn = true))
    }

    @Test
    fun aChineseUiSpacesNarrowPunctuationAsTheWebsZhLangDoes() {
        assertSame(RaftAppTextAutospaceChinese, resolveRaftTextAutospace(flagOn = true, settingOn = true, chineseUi = true))
        assertNull(resolveRaftTextAutospace(flagOn = true, settingOn = false, chineseUi = true))
        assertTrue(RaftAppTextAutospaceChinese.chinese)
        assertFalse(RaftAppTextAutospace.chinese)
        assertTrue(RaftAppTextAutospaceChinese.isCode(SpanStyle(fontFamily = RaftMonoFamily)))
        assertTrue(isRaftChineseUi(RaftFormatLocale.SimplifiedChinese))
        assertTrue(isRaftChineseUi(RaftFormatLocale.TraditionalChinese))
        RaftFormatLocale.entries.filter { !it.languageTag.startsWith("zh") }.forEach { assertFalse(isRaftChineseUi(it), it.name) }
    }

    @Test
    fun theSettingIsOnUntilTurnedOffAndIsKeptOnTheDevice() {
        val store = SyncTestPreferences()
        assertTrue(RaftTextAutospacePreference.enabled { store })
        RaftTextAutospacePreference.setEnabled(false) { store }
        assertFalse(RaftTextAutospacePreference.enabled { store })
        RaftTextAutospacePreference.resetForTest() // the next app start reads it back
        assertFalse(RaftTextAutospacePreference.enabled { store })
        RaftTextAutospacePreference.setEnabled(true) { store }
        RaftTextAutospacePreference.resetForTest()
        assertTrue(RaftTextAutospacePreference.enabled { store })
    }

    @Test
    fun storageFailureFallsBackToDefaultOn() {
        assertTrue(RaftTextAutospacePreference.enabled { error("storage unavailable") })
    }

    @Test
    fun firstStartDefaultIsOnWithFlagOnAndRemoteFlagOffOverridesLocalTrue() = runBlocking {
        val store = SyncTestPreferences()
        val serverOn = flags(true)
        serverOn.prefetch(server)
        val serverOff = flags(false)
        serverOff.prefetch(server)

        // First start: local switch defaults to ON, so autospace is active when server flag is ON.
        assertTrue(RaftTextAutospacePreference.enabled { store })
        assertSame(
            RaftAppTextAutospace,
            resolveRaftTextAutospace(flagOn = flagOn(serverOn), settingOn = RaftTextAutospacePreference.enabled { store }),
        )
        // Remote kill-switch: server flag OFF forces autospace OFF regardless of local true.
        assertNull(
            resolveRaftTextAutospace(flagOn = flagOn(serverOff), settingOn = RaftTextAutospacePreference.enabled { store }),
        )
        // Explicitly turning the local switch OFF persists across restart and disables autospace even while flag is ON.
        RaftTextAutospacePreference.setEnabled(false) { store }
        RaftTextAutospacePreference.resetForTest()
        assertFalse(RaftTextAutospacePreference.enabled { store })
        assertNull(
            resolveRaftTextAutospace(flagOn = flagOn(serverOn), settingOn = RaftTextAutospacePreference.enabled { store }),
        )
    }

    @Test
    fun codeFacesKeepNoGap() {
        assertTrue(RaftAppTextAutospace.isCode(SpanStyle(fontFamily = FontFamily.Monospace)))
        assertTrue(RaftAppTextAutospace.isCode(SpanStyle(fontFamily = RaftMonoFamily)))
        assertFalse(RaftAppTextAutospace.isCode(SpanStyle(fontFamily = raftFontFamilyForWeight(FontWeight.Normal))))
        assertFalse(RaftAppTextAutospace.isCode(SpanStyle()))
    }
}
