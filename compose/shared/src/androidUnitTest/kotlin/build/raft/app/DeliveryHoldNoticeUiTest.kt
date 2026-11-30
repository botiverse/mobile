package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.DeliveryHoldNotice
import build.raft.app.data.DeliveryHoldNoticeAgent
import build.raft.app.data.DeliveryHoldNoticeAgentRef
import build.raft.app.data.RaftTimeFormatRuntime
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentProviderLimitWindow
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadSystemMessageRow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Mirrors `packages/web/tests/deliveryHoldNoticeLine.test.ts` (botiverse/slock #17582) on real
 * Compose compositions across all 8 locales, timezones, and 12h/24h preferences, plus
 * [ThreadSystemMessageRow] rendering and English fallback.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class DeliveryHoldNoticeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val shanghai24 =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 11, 24),
            nowEpochMillis = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-24T12:00:00Z")),
            timeFormat = RaftTimeFormat24Hour,
        )

    private val newYork12 =
        RaftTimeContext(
            localOffsetMinutes = -5 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 11, 24),
            nowEpochMillis = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-24T12:00:00Z")),
            timeFormat = RaftTimeFormat12Hour,
        )

    private val untilMs = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-24T15:30:00Z"))
    private val recoveredAtMs = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-24T18:05:00Z"))

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftTimeFormatRuntime.resetForTest()
        RaftTimeZoneRuntime.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        RaftTimeFormatRuntime.resetForTest()
        RaftTimeZoneRuntime.resetForTest()
    }

    @Test
    fun formatsHeldLongAndRecoveredInChineseShanghai24hAndEnglishNewYork12h() =
        runRobolectricComposeUiTest {
            val heldTwo =
                DeliveryHoldNotice.HeldLong(
                    computerName = "mac-mini",
                    agents =
                        listOf(
                            DeliveryHoldNoticeAgent("a1", "alice", "claude", "claude-opus-4-6"),
                            DeliveryHoldNoticeAgent("a2", "bob", "claude", "claude-opus-4-6"),
                        ),
                    reason = AgentDeliveryHoldReason.ProviderLimit,
                    providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                    window = AgentProviderLimitWindow.FiveHour,
                    model = "Fable",
                    untilMs = untilMs,
                )
            val recoveredOne =
                DeliveryHoldNotice.Recovered(
                    computerName = "mac-mini",
                    agents = listOf(DeliveryHoldNoticeAgentRef("a1", "alice")),
                    noticeAtMs = recoveredAtMs,
                )
            val heldSingleUsageLimit =
                DeliveryHoldNotice.HeldLong(
                    computerName = "mac-mini",
                    agents = listOf(DeliveryHoldNoticeAgent("a1", "alice", "claude", "opus")),
                    reason = AgentDeliveryHoldReason.ProviderLimit,
                    providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                    window = null,
                    model = null,
                    untilMs = untilMs,
                )
            val heldPluralReauth =
                DeliveryHoldNotice.HeldLong(
                    computerName = "mac-mini",
                    agents =
                        listOf(
                            DeliveryHoldNoticeAgent("a1", "alice", "claude", "opus"),
                            DeliveryHoldNoticeAgent("a2", "bob", "codex", null),
                        ),
                    reason = AgentDeliveryHoldReason.CredentialInvalid,
                    credentialDetail = AgentCredentialHoldReason.UserReauth,
                )

            var activeLocale by mutableStateOf(AppLocale.SimplifiedChinese)
            var zhHeld = ""
            var zhRecovered = ""
            var enSingle = ""
            var enPluralReauth = ""

            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            setContent {
                RaftDesignSystemTheme {
                    if (activeLocale == AppLocale.SimplifiedChinese) {
                        zhHeld = deliveryHoldNoticeLine(heldTwo, shanghai24)
                        zhRecovered = deliveryHoldNoticeLine(recoveredOne, shanghai24)
                    } else {
                        enSingle = deliveryHoldNoticeLine(heldSingleUsageLimit, newYork12)
                        enPluralReauth = deliveryHoldNoticeLine(heldPluralReauth, newYork12)
                    }
                }
            }
            waitForIdle()

            runOnUiThread {
                StringDesc.localeType = AppLocale.English.stringDescLocaleType
                activeLocale = AppLocale.English
            }
            waitForIdle()

            runOnIdle {
                assertEquals(
                    "计算机“mac-mini”上的 @alice和@bob 已超过一小时无法回复：所用账号的 Fable 5 小时额度已用完。模型：Claude Code claude-opus-4-6。额度预计在 11月24日 23:30 左右重置。消息会保留，届时送达；也可以把这些 Agent 移到另一台计算机。",
                    zhHeld,
                )
                assertEquals(
                    "11月25日 02:05 那条通知的后续：计算机“mac-mini”上的 @alice 已可以回复了。",
                    zhRecovered,
                )
                assertEquals(
                    "@alice on the computer “mac-mini” has not been able to reply for over an hour: the account they use has reached its usage limit. Model: Claude Code opus. The limit should reset around Nov 24, 10:30 AM. Messages are kept and will be delivered then; or move the agents to another computer.",
                    enSingle,
                )
                assertEquals(
                    "@alice and @bob on the computer “mac-mini” have not been able to reply for over an hour: the sign-in they use was rejected and must be renewed. Model: Claude Code opus, Codex CLI. Sign in again on that computer (its Computer page), or move the agents to another computer. Messages are kept and will be delivered.",
                    enPluralReauth,
                )
            }
        }

    @Test
    fun formatsAllCauseBranchesAndResetsLater() =
        runRobolectricComposeUiTest {
            val agent = listOf(DeliveryHoldNoticeAgent("a1", "alice", "claude", "opus"))
            val cases =
                listOf(
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.ProviderLimit, providerLimitDetail = AgentProviderLimitHoldKind.TransientRateLimit),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.ProviderLimit, providerLimitDetail = null),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.ProviderLimit, providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted, window = AgentProviderLimitWindow.SevenDayOpus),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.ProviderLimit, providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted, window = AgentProviderLimitWindow.Overage),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.CredentialInvalid, credentialDetail = AgentCredentialHoldReason.UserModelAccess),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.CredentialInvalid, credentialDetail = AgentCredentialHoldReason.Billing),
                    DeliveryHoldNotice.HeldLong("box", agent, AgentDeliveryHoldReason.CredentialInvalid, credentialDetail = null),
                )
            val lines = mutableListOf<String>()
            setContent {
                RaftDesignSystemTheme {
                    lines.clear()
                    cases.forEach { lines += deliveryHoldNoticeLine(it, newYork12) }
                }
            }
            waitForIdle()
            runOnIdle {
                assertTrue(lines[0].contains("keeps rate-limiting") && lines[0].contains("once the limit resets"))
                assertTrue(lines[1].contains("the provider is limiting the account they use"))
                assertTrue(lines[2].contains("reached its weekly Opus usage limit"))
                assertTrue(lines[3].contains("reached its extra usage usage limit"))
                assertTrue(lines[4].contains("can’t use their model"))
                assertTrue(lines[5].contains("has a billing problem"))
                assertTrue(lines[6].contains("is not valid"))
            }
        }

    @Test
    fun threadSystemMessageRowRendersLocalizedNoticeWithoutMetadataLeakAndFallsBackWhenAbsent() =
        runRobolectricComposeUiTest {
            val notice =
                DeliveryHoldNotice.Recovered(
                    computerName = "mac-mini",
                    agents = listOf(DeliveryHoldNoticeAgentRef("a1", "alice")),
                    noticeAtMs = recoveredAtMs,
                )
            val localizedMsg =
                RaftThreadMessageItem(
                    id = "msg-hold-1",
                    authorId = "system",
                    authorName = "System",
                    authorKind = "system",
                    messageType = "system",
                    body = "Update on the notice of Nov 24, 18:05 UTC: @alice on the computer \"mac-mini\" is able to reply again.",
                    timestampLabel = "2026-11-24T19:00:00Z",
                    metadata = notice.toMessageMetadata(),
                )
            val fallbackMsg =
                RaftThreadMessageItem(
                    id = "msg-hold-2",
                    authorId = "system",
                    authorName = "System",
                    authorKind = "system",
                    messageType = "system",
                    body = "English fallback notice body.",
                    timestampLabel = "2026-11-24T19:05:00Z",
                    metadata = emptyMap(),
                )

            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            setContent {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(shanghai24)) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxWidth()) {
                            ThreadSystemMessageRow(message = localizedMsg, timestampValue = "19:00")
                            ThreadSystemMessageRow(message = fallbackMsg, timestampValue = "19:05")
                        }
                    }
                }
            }
            waitForIdle()

            val expectedLocalized = "11月25日 02:05 那条通知的后续：计算机“mac-mini”上的 @alice 已可以回复了。"
            onNodeWithText(expectedLocalized).assertExists().performClick()
            waitForIdle()
            onNodeWithText(expectedLocalized).assertExists()
            onNodeWithText("deliveryHoldNotice.json", substring = true).assertDoesNotExist()
            onNodeWithText("English fallback notice body.").assertExists()
        }

    @Test
    fun allEightLocalesRenderGrammaticalHeldLongAndRecoveredNotices() =
        runRobolectricComposeUiTest {
            val allLocales =
                listOf(
                    AppLocale.English,
                    AppLocale.Spanish,
                    AppLocale.Japanese,
                    AppLocale.Korean,
                    AppLocale.BrazilianPortuguese,
                    AppLocale.Russian,
                    AppLocale.SimplifiedChinese,
                    AppLocale.TraditionalChinese,
                )
            val heldWeeklyModel =
                DeliveryHoldNotice.HeldLong(
                    computerName = "mac-mini",
                    agents = listOf(DeliveryHoldNoticeAgent("a1", "alice", "claude", "opus")),
                    reason = AgentDeliveryHoldReason.ProviderLimit,
                    providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                    window = AgentProviderLimitWindow.SevenDay,
                    model = "Fable",
                    untilMs = untilMs,
                )
            val recoveredTwo =
                DeliveryHoldNotice.Recovered(
                    computerName = "mac-mini",
                    agents =
                        listOf(
                            DeliveryHoldNoticeAgentRef("a1", "alice"),
                            DeliveryHoldNoticeAgentRef("a2", "bob"),
                        ),
                    noticeAtMs = recoveredAtMs,
                )
            val results = linkedMapOf<AppLocale, Pair<String, String>>()
            var activeLocale by mutableStateOf(AppLocale.English)
            setContent {
                RaftDesignSystemTheme {
                    val locale = activeLocale
                    results[locale] =
                        deliveryHoldNoticeLine(heldWeeklyModel, shanghai24) to
                            deliveryHoldNoticeLine(recoveredTwo, shanghai24)
                }
            }
            allLocales.forEach { locale ->
                runOnUiThread {
                    StringDesc.localeType = locale.stringDescLocaleType
                    activeLocale = locale
                }
                waitForIdle()
            }
            runOnIdle {
                assertEquals(8, results.size)
                results.forEach { (locale, pair) ->
                    val (held, rec) = pair
                    assertTrue(held.isNotBlank() && held.contains("@alice") && held.contains("mac-mini"), "locale=$locale held=$held")
                    assertTrue(rec.isNotBlank() && rec.contains("@alice") && rec.contains("@bob"), "locale=$locale rec=$rec")
                    assertFalse(held.contains("%1\$s") || rec.contains("%1\$s"), "unformatted placeholder in locale=$locale")
                }
                // Regression check: grammatical Russian accusative & zh-TW 額度 wording
                assertTrue(results.getValue(AppLocale.Russian).first.contains("лимит Fable на неделю"))
                assertTrue(results.getValue(AppLocale.TraditionalChinese).first.contains("Fable 每週額度已用完"))
            }
        }
}
