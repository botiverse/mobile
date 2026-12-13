package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A plain card's Close drawn as the question card's header `×` (raft-design #1669, #triage:#839):
 * a prepared create-channel card as slock's builder writes it with `withPlainCardClose` (the `×` at
 * the end of the header, only Create channel in the row), an invite-style card whose own `close`
 * (Not now) stays in the row with no `×`, and the card once closed (grey Closed, "Closed by Maya ·
 * time", folded). Light and dark, on a phone and wide. Goldens in `src/androidUnitTest/screenshots`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class ThreadActionCardPlainCloseScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test fun phoneLight() = capture("thread.action-card.plain-close", RaftAppAppearance.Light)

    @Test fun phoneDark() = capture("thread.action-card.plain-close.dark", RaftAppAppearance.Dark)

    @Test
    @Config(qualifiers = "w840dp-h700dp-xhdpi")
    fun wideLight() = capture("thread.action-card.plain-close.wide", RaftAppAppearance.Light)

    @Test
    @Config(qualifiers = "w840dp-h700dp-xhdpi")
    fun wideDark() = capture("thread.action-card.plain-close.wide.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { PlainCloseCards() }
        }
}

/** slock's create-channel card (schemaVersion 6, [ActionCardSpecFixtures.CHANNEL_CREATE_V6]) ending its row with [close]. */
private fun createChannelWith(close: String): String =
    ActionCardSpecFixtures.CHANNEL_CREATE_V6
        .replace(""""children":["createChannel"]""", """"children":["createChannel","closeCard"]""")
        .replace(
            """  "createChannel":""",
            """  "closeCard":$close,
  "createChannel":""",
        )

private const val PLAIN_CLOSE =
    """{"type":"Button","props":{"label":{"key":"actionCard.verb.closeCard","text":{"en":"Close"}},"emphasis":"secondary","action":{"kind":"close"}}}"""

private const val NOT_NOW_CLOSE =
    """{"type":"Button","props":{"label":{"key":"actionCard.inviteExternal.decline","text":{"en":"Not now"}},"emphasis":"secondary","action":{"kind":"close"}}}"""

@Composable
private fun PlainCloseCards() {
    // 2026-11-09 10:03 UTC.
    val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 9), nowEpochMillis = 1_794_218_580_000L)
    val names = ThreadActionCardNameLookup { kind, id -> if (kind == ThreadActionCardEntityKind.Human && id == "u-maya") "Maya" else null }
    fun card(json: String, state: String = "prepared") =
        ThreadActionCard(
            type = "channel:create",
            state = state,
            name = "launch-plan",
            sourceServerId = "s-1",
            presentationCardJson = json,
            closedAt = if (state == "closed") "2026-11-09T10:01:00.000Z" else null,
            closedBy = if (state == "closed") ThreadActionCardClosedBy("u-maya", "maya") else null,
        )

    @Composable
    fun Show(card: ThreadActionCard, id: String) {
        val spec = requireNotNull(card.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
        ThreadActionCardSpecView(
            messageId = id,
            card = card,
            spec = spec,
            commitEnabled = true,
            typedPending = false,
            executedTimeLabel = null,
            onAction = {},
        )
    }
    CompositionLocalProvider(
        LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
        LocalThreadActionCardNames provides names,
        LocalThreadViewerServerId provides "s-1",
        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = "u-maya"),
    ) {
        RaftDesignSystemTheme {
            Column(
                Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Show(card(createChannelWith(PLAIN_CLOSE)), "m-plain")
                Show(card(createChannelWith(NOT_NOW_CLOSE)), "m-not-now")
                Show(card(createChannelWith(PLAIN_CLOSE), state = "closed"), "m-closed")
            }
        }
    }
}
