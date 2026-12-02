package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.parseSharedChannelMessages
import build.raft.app.model.ExternalMessageAuthor
import build.raft.app.model.MemberKind
import build.raft.app.model.ThreadId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftExternalIdentityPreviewCardContent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * External members and authors are labelled by the provider the server sends (botiverse/slock
 * #17777 `formatExternalProviderLabel`): Feishu has its own label in every app language (飞书 /
 * 飛書 in Chinese), Slack keeps "Slack", any other value is shown as given. Covers the @ picker's
 * kind tag, the message author line and the external identity card.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ExternalProviderLabelUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private val expectedFeishu =
        mapOf(
            "en" to "Feishu",
            "es" to "Feishu",
            "ja" to "Feishu",
            "ko" to "Feishu",
            "pt-BR" to "Feishu",
            "ru" to "Feishu",
            "zh-CN" to "飞书",
            "zh-TW" to "飛書",
        )

    private fun parsedAuthorDescription(provider: String): String? =
        parseSharedChannelMessages(
            """
            {
              "messages": [{
                "id": "m-ext",
                "seq": 1,
                "channelId": "c1",
                "senderType": "external_projection",
                "senderId": "ext_u1",
                "senderName": "Li Lei",
                "messageType": "chat",
                "content": "hi",
                "createdAt": "2026-12-02T01:00:00.000Z",
                "externalAuthor": { "provider": "$provider", "actorKind": "human", "displayName": "Li Lei" }
              }]
            }
            """.trimIndent(),
            fallbackThreadId = ThreadId("c1"),
            diagnostics = {},
        ).messages.single().author.description

    @Test
    fun feishuLabelReadsInEveryAppLanguageOutsideComposition() {
        expectedFeishu.forEach { (tag, expected) ->
            StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
            assertEquals(expected, externalProviderLabel("feishu"), "label, locale $tag")
            assertEquals(expected, parsedAuthorDescription("feishu"), "message author line, locale $tag")
            assertEquals("Slack", externalProviderLabel("slack"), "slack, locale $tag")
            assertEquals("teams", externalProviderLabel("teams"), "unknown, locale $tag")
        }
    }

    @Test
    fun mentionPickerKindTagNamesTheMembersOwnProvider() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("zh-CN")
        val resolver: RaftAgentStatusResolver = { MutableStateFlow(null) }
        setContent {
            RaftDesignSystemTheme {
                Column {
                    ComposerMemberSuggestionRow(
                        member = RaftComposerMemberItem(displayName = "Li Lei", handle = "lilei", kind = MemberKind.External, memberId = "f-1", externalProvider = "feishu"),
                        inChannel = true,
                        selected = false,
                        agentStatusResolver = resolver,
                        onClick = {},
                    )
                    ComposerMemberSuggestionRow(
                        member = RaftComposerMemberItem(displayName = "Mo Chen", handle = "mochen", kind = MemberKind.External, memberId = "s-1"),
                        inChannel = true,
                        selected = false,
                        agentStatusResolver = resolver,
                        onClick = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("飞书", useUnmergedTree = true).assertExists()
        // No provider sent: Slack, as the web's `externalProvider ?? "slack"`.
        onNodeWithText("Slack", useUnmergedTree = true).assertExists()
    }

    @Test
    fun identityCardNamesFeishu() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        setContent {
            RaftDesignSystemTheme {
                RaftExternalIdentityPreviewCardContent(
                    author = ExternalMessageAuthor(provider = "feishu", actorKind = "human", displayName = "Li Lei"),
                    shownName = "Li Lei",
                )
            }
        }
        waitForIdle()
        onNodeWithText("Feishu", substring = true, useUnmergedTree = true).assertExists()
    }
}
