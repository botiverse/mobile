package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.model.RaftBridgeSyncAudience
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.resources.Res
import build.raft.app.resources.StringDesc
import build.raft.app.resources.channel_feishu_connected
import build.raft.app.resources.channel_feishu_connected_private
import build.raft.app.resources.desc
import build.raft.app.resources.resolve
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadPageHeader
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Feishu channel icon (chat bubble + corner lock for private) and shared bridge sync Badge on
 * header and sidebar rows (botiverse/slock #17858 F6c, behind `feishu_bridge_v0`):
 * - Feishu channel kind icon labels in all 8 locales;
 * - Feishu manager vs member tooltip wording (members are never directed to Settings);
 * - Channel header renders the Feishu glyph tile and warning sync Badge;
 * - Sidebar row places the sync Badge at the row's end and shrinks it to its warning pixel when
 *   the full channel name and full Badge do not both fit (Kirby's InboxItem rule).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class FeishuBridgeChannelIconAndBadgeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    @Test
    fun feishuIconLabelsResolveInAllEightLocales() {
        val expected =
            mapOf(
                "en" to ("Connected to Feishu" to "Connected to Feishu · Private"),
                "es" to ("Conectado a Feishu" to "Conectado a Feishu · Privado"),
                "ja" to ("Feishu と連携中" to "Feishu と連携中 · 非公開"),
                "ko" to ("Feishu와 연결됨" to "Feishu와 연결됨 · 비공개"),
                "pt-BR" to ("Conectado ao Feishu" to "Conectado ao Feishu · Privado"),
                "ru" to ("Подключён к Feishu" to "Подключён к Feishu · Закрытый"),
                "zh-CN" to ("已连接飞书" to "已连接飞书 · 私有"),
                "zh-TW" to ("已連接飛書" to "已連接飛書 · 私人"),
            )
        expected.forEach { (tag, pair) ->
            StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
            assertEquals(pair.first, Res.string.channel_feishu_connected.desc().resolve(), "public, locale $tag")
            assertEquals(pair.second, Res.string.channel_feishu_connected_private.desc().resolve(), "private, locale $tag")
        }
    }

    @Test
    fun feishuMemberTooltipsNeverPointAtSettingsAndEndWithAskAdmin() {
        // botiverse/slock #17858 tests/externalBridgeProvider.test.ts
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        val adminGuidedReasons =
            listOf(
                RaftBridgeSyncReason.FeishuManagerPaused,
                RaftBridgeSyncReason.FeishuBotRemoved,
                RaftBridgeSyncReason.FeishuDisbanded,
                RaftBridgeSyncReason.FeishuExternal,
                RaftBridgeSyncReason.FeishuReauthorize,
                RaftBridgeSyncReason.FeishuOther,
                RaftBridgeSyncReason.FeishuStalled,
            )
        for (reason in adminGuidedReasons) {
            val managerText = reason.tooltipResource(RaftBridgeSyncAudience.Manager).desc().resolve()
            val memberText = reason.tooltipResource(RaftBridgeSyncAudience.Member).desc().resolve()
            assertTrue(managerText.contains("Settings"), "manager tooltip for $reason should point to Settings: $managerText")
            assertFalse(memberText.contains("Settings"), "member tooltip for $reason must not mention Settings: $memberText")
            assertTrue(memberText.endsWith("Ask a server owner or admin."), "member tooltip for $reason: $memberText")
        }
        // Waiting tooltip does not point at Settings and is shared by managers and members.
        val waitingManager = RaftBridgeSyncReason.FeishuWaiting.tooltipResource(RaftBridgeSyncAudience.Manager).desc().resolve()
        val waitingMember = RaftBridgeSyncReason.FeishuWaiting.tooltipResource(RaftBridgeSyncAudience.Member).desc().resolve()
        assertEquals(waitingManager, waitingMember)
        assertFalse(waitingMember.contains("Settings"))
    }

    @Test
    fun headerRendersFeishuGlyphTileAndSyncBadge() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        setContent {
            RaftDesignSystemTheme {
                ThreadPageHeader(
                    payload = RaftThreadScreenPayload(instanceId = "ch-feishu", surfaceKind = RaftThreadSurfaceKind.Channel, status = "content"),
                    headerDisplay =
                        ThreadHeaderDisplayModel(
                            title = "feishu-ops",
                            subtitle = null,
                            surfaceKind = RaftThreadSurfaceKind.Channel,
                            channelKind = "private",
                            bridgeProvider = "feishu",
                            bridgeSyncProblem = RaftBridgeSyncProblem.Paused,
                            bridgeSyncReason = RaftBridgeSyncReason.FeishuBotRemoved,
                        ),
                    applyTopSafeArea = false,
                    onBack = {},
                    onOpenInChannel = {},
                    onOpenMemberProfile = {},
                    onOpenSearch = {},
                    onShowMembers = {},
                    onShowSettings = {},
                )
            }
        }
        waitForIdle()
        onNodeWithContentDescription("Connected to Feishu · Private", useUnmergedTree = true).assertExists()
        onNodeWithTag(RaftBridgeSyncBadgeTestTags.FeishuPaused, useUnmergedTree = true)
            .assertExists()
            .assert(SemanticsMatcher.expectValue(RaftBridgeSyncBadgeFormKey, RaftBridgeSyncBadgeForm.Full))
        onNodeWithText("Sync paused", useUnmergedTree = true).assertExists()
    }

    @Test
    fun sidebarRowShowsFullBadgeWhenRoomAllowsAndCompactPixelWhenNarrow() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        setContent {
            RaftDesignSystemTheme {
                Column {
                    // Enough room for short name + full warning badge.
                    Box(Modifier.width(280.dp)) {
                        HomeSidebarChannelRow(
                            name = "ops",
                            symbol = RaftChannelKindGlyph.Feishu.symbol,
                            bridgeProvider = "feishu",
                            bridgeSyncProblem = RaftBridgeSyncProblem.Waiting,
                            bridgeSyncReason = RaftBridgeSyncReason.FeishuWaiting,
                            onClick = {},
                        )
                    }
                    // Narrow row with a long channel name: the name wins and the Badge shrinks to its
                    // warning pixel while preserving its testTag and accessible label.
                    Box(Modifier.width(180.dp)) {
                        HomeSidebarChannelRow(
                            name = "customer-escalation-bridge-updates",
                            symbol = RaftChannelKindGlyph.FeishuPrivate.symbol,
                            bridgeProvider = "feishu",
                            bridgeSyncProblem = RaftBridgeSyncProblem.Stalled,
                            bridgeSyncReason = RaftBridgeSyncReason.FeishuStalled,
                            onClick = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        val isPlaced = SemanticsMatcher("is placed") { it.layoutInfo.isPlaced }
        onNodeWithContentDescription("Connected to Feishu", useUnmergedTree = true).assertExists()
        onNodeWithContentDescription("Connected to Feishu · Private", useUnmergedTree = true).assertExists()

        onNode(hasTestTag(RaftBridgeSyncBadgeTestTags.FeishuWaiting) and isPlaced, useUnmergedTree = true)
            .assertExists()
            .assert(SemanticsMatcher.expectValue(RaftBridgeSyncBadgeFormKey, RaftBridgeSyncBadgeForm.Full))
        onNode(hasText("Sync waiting") and isPlaced, useUnmergedTree = true).assertExists()

        onNode(hasTestTag(RaftBridgeSyncBadgeTestTags.FeishuStalled) and isPlaced, useUnmergedTree = true)
            .assertExists()
            .assert(SemanticsMatcher.expectValue(RaftBridgeSyncBadgeFormKey, RaftBridgeSyncBadgeForm.Compact))
            .assertContentDescriptionEquals("Sync blocked")
    }
}
