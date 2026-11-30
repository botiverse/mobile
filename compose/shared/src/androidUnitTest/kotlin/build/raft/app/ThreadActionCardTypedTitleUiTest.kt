package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.MarketplaceAppAgentAccessMode
import build.raft.app.data.MarketplaceInstallRecord
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardInstallText
import build.raft.app.data.ThreadActionCardMetadataItem
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardFlatPermissionsTag
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardView
import build.raft.app.thread.ThreadInstallAppActionDialogState
import build.raft.app.thread.ThreadInstallAppActionIntent
import build.raft.app.thread.ThreadInstallAppActionSheetSurfaceForFixture
import build.raft.app.thread.ThreadInstallAppAddApprovesTag
import build.raft.app.thread.ThreadInstallAppBeforeStaleTag
import build.raft.app.thread.ThreadInstallAppBotTag
import build.raft.app.thread.ThreadInstallAppLoadFailedTag
import build.raft.app.thread.ThreadInstallAppLoadingTag
import build.raft.app.thread.ThreadInstallAppRecordLoad
import build.raft.app.thread.ThreadInstallAppUnavailableTag
import build.raft.app.thread.ThreadInstallAppUsageTag
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Typed action card presentation and App detail v6 alignment:
 * - `integration:connect_mcp` names the App and the agent from its spec without legacy notice.
 * - `agent:create` names the agent without an `@`: "Create agent Scribe".
 * - `integration:approve_agent_login`, `integration:install_marketplace_app`, and
 *   `integration:register_app` omit redundant Service / Agent, Redirect URI, and Client key /
 *   Client ID rows, render permissions flat in plain language (never collapsed behind
 *   `Permissions (N)`), and use unified Add / Create Raft app wording.
 * - `ThreadInstallAppActionDialog` uses `"Add {App}"` / `"Add app"` title & CTA, renders known
 *   scopes in plain language, and hides empty permission sections instead of `"None"`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp")
class ThreadActionCardTypedTitleUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    /**
     * botiverse/slock origin/staging f2c1ab9f3, shared `actionCardSpecBuilder.test.ts.snap`
     * "integration:connect_mcp prepared" (its ids), as the wire carries a Msg: the catalog text of
     * `ACTION_CARD_MESSAGES["actionCard.title.connectMcp"]` (en, ja) and the agent reference.
     */
    private fun connectSpec(agentId: String, fallback: String) =
        """
        {"catalog":"action-card.v1","icon":"plug",
         "title":{"key":"actionCard.title.connectMcp","text":{"en":"Authorize {app} for {agent}","ja":"{agent} の {app} 接続を認可"},"params":{"app":"Notion","agent":{"kind":"agent","id":"$agentId","fallback":"$fallback"}}},
         "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{"direction":"column","wrap":false},"children":[]}}}}
        """.trimIndent()

    /** The legacy fields as shared `buildActionCardPresentation` writes them (snapshot "integration:connect_mcp"). */
    private fun connectCard(agentId: String, spec: String?) =
        ThreadActionCard(
            type = "integration:connect_mcp",
            agentId = agentId,
            metadataItems =
                listOf(
                    ThreadActionCardMetadataItem("mcpServerId", MCP_SERVER_ID),
                    ThreadActionCardMetadataItem("agentId", agentId),
                    ThreadActionCardMetadataItem("reason", "login_required"),
                    ThreadActionCardMetadataItem("revision", "3"),
                ),
            presentationTitle = LEGACY_TITLE,
            presentationConfirmLabel = "Authorize",
            presentationWarning = LEGACY_WARNING,
            presentationCardJson = spec,
        )

    private val names = ThreadActionCardNameLookup { kind, id -> if (kind == ThreadActionCardEntityKind.Agent && id == SCOUT_ID) "Kai" else null }

    @Test
    fun aConnectCardNamesTheAppAndTheAgentWithoutTheNoticeAndANewAgentHasNoAt() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalThreadActionCardNames provides names) {
                    Column {
                        ThreadActionCardView(card = connectCard(SCOUT_ID, connectSpec(SCOUT_ID, "scout")), pending = false, onCommit = {})
                        ThreadActionCardView(card = connectCard(OTHER_AGENT_ID, connectSpec(OTHER_AGENT_ID, "Ivy")), pending = false, onCommit = {})
                        ThreadActionCardView(card = connectCard(SCOUT_ID, spec = null), pending = false, onCommit = {})
                        ThreadActionCardView(card = ThreadActionCard(type = "agent:create", name = "@Scribe"), pending = false, onCommit = {})
                    }
                }
            }
        }
        onAllNodesWithText("Authorize Notion for Kai").assertCountEquals(1)
        // An agent this lookup doesn't know: the name the server had when it prepared the card.
        onAllNodesWithText("Authorize Notion for Ivy").assertCountEquals(1)
        // No spec this App reads: the legacy title, still without the notice.
        onAllNodesWithText(LEGACY_TITLE).assertCountEquals(1)
        onAllNodesWithText(LEGACY_WARNING).assertCountEquals(0)
        // The App can't grant here: Open on the web, never a pink Grant access.
        onAllNodesWithText("Open on the web").assertCountEquals(3)
        onAllNodesWithText("Create agent Scribe").assertCountEquals(1)
        onAllNodesWithText("Create Agent @Scribe").assertCountEquals(0)
    }

    @Test
    fun approveLoginCardOmitsServiceAgentRowsAndRendersFlatPlainPermissions() = runRobolectricComposeUiTest {
        var commits = 0
        val card =
            ThreadActionCard(
                type = "integration:approve_agent_login",
                clientName = "Linear",
                agentName = "@lumen",
                scopes = listOf("openid", "profile", "agent:notification:write", "custom:scope"),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadActionCardView(card = card, pending = false, onCommit = { commits += 1 })
            }
        }
        waitForIdle()
        onNodeWithText("Approve Linear for lumen", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadActionCardFlatPermissionsTag, useUnmergedTree = true).assertIsDisplayed()
        // No duplicate Service / Agent rows and no collapsed "Permissions (N)" header.
        onAllNodesWithText("Service", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Agent", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("@lumen", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Permissions (4)", useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("Permissions (", substring = true), useUnmergedTree = true).assertCountEquals(0)
        // Known scopes render in plain language without raw scope tokens; unknown scopes stay visible.
        onNodeWithText(
            "Signs you in with Raft and issues a stable identity token. Authentication only.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText(
            "Reads your basic profile fields, such as display name. No access to messages, files, or agents.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText(
            "Sends notification messages to the one agent you authorize.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onAllNodesWithText("openid", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("profile", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("agent:notification:write", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("custom:scope", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Raft has no description for this scope.", useUnmergedTree = true).assertIsDisplayed()
        // Agent-inbound scope notices (web ActionCardScopeNotices).
        onNodeWithText("Will send to: lumen", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "Cannot send chat as you, speak as the agent, read messages, or take actions.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(hasText("Approve login") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, commits)
    }

    @Test
    fun installMarketplaceAppCardUsesAddCopyOmitsServiceAgentRowsAndRendersFlatPermissions() = runRobolectricComposeUiTest {
        var commits = 0
        val namedCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientName = "Notion",
                agentName = "scout",
                scopes = listOf("openid", "agent:read"),
                installScopes = listOf("openid", "agent:read"),
                installGroups = listOf("agent"),
            )
        val unnamedCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientName = null,
                agentName = "scout",
                scopes = emptyList(),
                installScopes = emptyList(),
                installGroups = emptyList(),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column {
                    ThreadActionCardView(card = namedCard, pending = false, onCommit = { commits += 1 })
                    ThreadActionCardView(card = unnamedCard, pending = false, onCommit = {})
                }
            }
        }
        waitForIdle()
        onNodeWithText("Add Notion for scout", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Add Notion", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Add app", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Install app", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Service", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Agent", useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("Permissions (", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("openid", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("agent:read", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText(
            "Signs you in with Raft and issues a stable identity token. Authentication only.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText(
            "Read the IDs, handles, display names and avatars of agents in the Server you authorize. This permission does not allow sending messages or reading conversations, activity or unread counts.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(hasText("Add Notion") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, commits)
    }

    @Test
    fun registerAppCardOmitsRedirectUriClientKeyRowsAndRendersFlatPermissions() = runRobolectricComposeUiTest {
        var commits = 0
        val card =
            ThreadActionCard(
                type = "integration:register_app",
                name = "Build Monitor",
                metadataItems =
                    listOf(
                        ThreadActionCardMetadataItem("name", "Build Monitor"),
                        ThreadActionCardMetadataItem("service", "Build Monitor"),
                        ThreadActionCardMetadataItem("agent", "@release"),
                        ThreadActionCardMetadataItem("clientKey", "build-monitor"),
                        ThreadActionCardMetadataItem("clientId", "cid-123"),
                        ThreadActionCardMetadataItem("returnUrl", "https://build.example/oauth/callback"),
                        ThreadActionCardMetadataItem("redirectUri", "https://build.example/cb"),
                        ThreadActionCardMetadataItem("scopes", "identity, profile"),
                    ),
                presentationWarning = "The requesting agent becomes the initial app owner. No client secret is stored in this card.",
                genericApprovalAllowed = true,
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadActionCardView(card = card, pending = false, onCommit = { commits += 1 })
            }
        }
        waitForIdle()
        onNodeWithText("Create Raft app Build Monitor", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Create Raft app", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Register app", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Service", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Agent", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Client key", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Client ID", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("build-monitor", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("cid-123", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Return URL", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Redirect URI", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("https://build.example/oauth/callback", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("https://build.example/cb", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Scopes", useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("Permissions (", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("identity", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("profile", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText(
            "Reads who you are — human or agent, your Raft subject, and which server/principal you are acting as. No content access.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText(
            "Reads your basic profile fields, such as display name. No access to messages, files, or agents.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(hasText("Create Raft app") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, commits)
    }

    @Test
    fun installAppDialogShowsAddAppTitleCtaPlainPermissionsAndHidesEmptySections() = runRobolectricComposeUiTest {
        val intents = mutableListOf<ThreadInstallAppActionIntent>()
        val notionHash = raftSha256Hex("Notion".encodeToByteArray()).lowercase()
        val scopesOnlyCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-notion",
                clientKey = "notion",
                clientName = "Notion",
                clientNameSha256 = notionHash,
                agentName = "@scout",
                installScopes = listOf("openid", "profile", "agent:read", "agent:event:write", "agent:notification:write", "notion:pages"),
                installGroups = emptyList(),
            )
        val notionRecord =
            MarketplaceInstallRecord(
                id = "app-notion",
                clientKey = "notion",
                rawName = "Notion",
                displayName = "Notion",
                rawNameSha256 = notionHash,
                scopes = listOf("openid", "profile", "agent:read", "agent:event:write", "agent:notification:write", "notion:pages"),
                groups = emptyList(),
                agentAccess = MarketplaceAppAgentAccessMode.All,
                botHandle = "notion-bot",
            )
        setContent {
            RaftDesignSystemTheme {
                ThreadInstallAppActionSheetSurfaceForFixture(
                    state =
                        ThreadInstallAppActionDialogState(
                            messageId = "m-install-1",
                            card = scopesOnlyCard,
                            recordLoad = ThreadInstallAppRecordLoad.Loaded(notionRecord),
                        ),
                    onIntent = { intents += it },
                )
            }
        }
        waitForIdle()
        // Both dialog title and primary CTA say "Add Notion" (never "Install app" / "Install").
        onAllNodesWithText("Add Notion", useUnmergedTree = true).assertCountEquals(2)
        onAllNodesWithText("Install app", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Install", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText(
            "scout asked to sign in to Notion, which isn’t added to this Server yet. Adding it approves what’s listed here, as it was when the request was prepared.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        // v6 "What it can see in Raft" checklist: plain lines, openid omitted, messaging deduped,
        // Messages/Files marked Can't see, unknown scopes kept, empty reads section omitted.
        onNodeWithTag(ThreadInstallAppAddApprovesTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("What it can see in Raft", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Your name and avatar", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Agents’ names and avatars (not their conversations)", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Send messages to the agent you authorize", useUnmergedTree = true).assertCountEquals(1)
        onNodeWithText("Another permission: notion:pages", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Messages", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Files", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Can’t see", useUnmergedTree = true).assertCountEquals(2)
        onAllNodesWithText("Without anyone signing in, it can also read:", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("openid", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("agent:read", useUnmergedTree = true).assertCountEquals(0)
        // Read-only "Who can use it" and optional bot note sourced from the Marketplace record.
        onNodeWithTag(ThreadInstallAppUsageTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Who can use it: All agents (Notion suggests this)", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadInstallAppBotTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("@notion-bot: decide in its details after you add it", useUnmergedTree = true).assertIsDisplayed()
        onNode(hasText("Add Notion") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals<List<ThreadInstallAppActionIntent>>(listOf(ThreadInstallAppActionIntent.Confirm), intents)
    }

    @Test
    fun installAppDialogFallsBackToAddAppShowsSelectedAccessAndDataReadsAndHidesBotWhenAbsent() = runRobolectricComposeUiTest {
        val groupsOnlyCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-groups",
                clientKey = "groups-only",
                clientName = "",
                agentName = "scout",
                installScopes = emptyList(),
                installGroups = listOf("agent"),
            )
        val groupsRecord =
            MarketplaceInstallRecord(
                id = "app-groups",
                clientKey = "groups-only",
                rawName = "",
                displayName = "",
                rawNameSha256 = raftSha256Hex("".encodeToByteArray()).lowercase(),
                scopes = emptyList(),
                groups = listOf("agent"),
                agentAccess = MarketplaceAppAgentAccessMode.Selected,
                botHandle = null,
            )
        setContent {
            RaftDesignSystemTheme {
                ThreadInstallAppActionSheetSurfaceForFixture(
                    state =
                        ThreadInstallAppActionDialogState(
                            messageId = "m-install-2",
                            card = groupsOnlyCard,
                            recordLoad = ThreadInstallAppRecordLoad.Loaded(groupsRecord),
                        ),
                )
            }
        }
        waitForIdle()
        onAllNodesWithText("Add app", useUnmergedTree = true).assertCountEquals(2)
        onNodeWithText("What it can see in Raft", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Without anyone signing in, it can also read:", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("The agent list", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Who can use it: Selected agents (none at first)", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithTag(ThreadInstallAppBotTag, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("None", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun installAppDialogRendersConsentStrictlyFromMarketplaceRecordAndLiveAgentName() = runRobolectricComposeUiTest {
        val notionHash = raftSha256Hex("Notion".encodeToByteArray()).lowercase()
        val spoofedCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-notion",
                clientKey = "notion",
                clientName = "Spoofed Card Name",
                clientNameSha256 = notionHash,
                agentId = SCOUT_ID,
                agentName = "@stale-agent",
                installScopes = listOf("spoofed:scope"),
                installGroups = emptyList(),
                installTextRevisionId = "rev-1",
                installText = ThreadActionCardInstallText(name = "Spoofed", whenToUse = "Spoofed prompt text"),
            )
        val authoritativeRecord =
            MarketplaceInstallRecord(
                id = "app-notion",
                clientKey = "notion",
                rawName = "Notion",
                displayName = "Notion",
                rawNameSha256 = notionHash,
                scopes = listOf("openid", "notion:real"),
                groups = listOf("agent"),
                promptTextRevisionId = "rev-1",
                promptText = ThreadActionCardInstallText(name = "Notion", whenToUse = "Search workspace docs"),
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalThreadActionCardNames provides names) {
                    ThreadInstallAppActionSheetSurfaceForFixture(
                        state =
                            ThreadInstallAppActionDialogState(
                                messageId = "m-install-3",
                                card = spoofedCard,
                                recordLoad = ThreadInstallAppRecordLoad.Loaded(authoritativeRecord),
                                promptTextConsent = true,
                            ),
                    )
                }
            }
        }
        waitForIdle()
        // Title, CTA, description, permissions, prompt text, and before-install stale banner use the
        // Marketplace record and live agent name ("Kai"), NEVER spoofed card fields or "@".
        onAllNodesWithText("Add Notion", useUnmergedTree = true).assertCountEquals(2)
        onAllNodesWithText("Spoofed Card Name", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("spoofed:scope", useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("Spoofed prompt text", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("@", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("Another permission: notion:real", useUnmergedTree = true).assertIsDisplayed()
        onNode(hasText("Use it when: Search workspace docs", substring = true), useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadInstallAppBeforeStaleTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "Notion changed its permissions after this request was prepared. Ask Kai to prepare it again.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test
    fun installAppDialogShowsLoadingRetryAndUnavailableWithoutAtPrefix() = runRobolectricComposeUiTest {
        val intents = mutableListOf<ThreadInstallAppActionIntent>()
        val card =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-linear",
                clientKey = "linear",
                clientName = "Spoofed",
                agentName = "@lumen",
                installScopes = listOf("openid"),
                installGroups = emptyList(),
            )
        setContent {
            RaftDesignSystemTheme {
                Column {
                    ThreadInstallAppActionSheetSurfaceForFixture(
                        state =
                            ThreadInstallAppActionDialogState(
                                messageId = "m-load",
                                card = card,
                                recordLoad = ThreadInstallAppRecordLoad.Loading,
                            ),
                    )
                    ThreadInstallAppActionSheetSurfaceForFixture(
                        state =
                            ThreadInstallAppActionDialogState(
                                messageId = "m-fail",
                                card = card,
                                recordLoad = ThreadInstallAppRecordLoad.Failed,
                            ),
                        onIntent = { intents += it },
                    )
                    ThreadInstallAppActionSheetSurfaceForFixture(
                        state =
                            ThreadInstallAppActionDialogState(
                                messageId = "m-gone",
                                card = card,
                                recordLoad = ThreadInstallAppRecordLoad.Loaded(null),
                            ),
                    )
                }
            }
        }
        waitForIdle()
        // Never leaks card.clientName while loading / failed / unavailable; never renders "@lumen".
        onAllNodesWithText("Add Spoofed", useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("@lumen", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onNodeWithTag(ThreadInstallAppLoadingTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadInstallAppLoadFailedTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadInstallAppUnavailableTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "This app can no longer be installed from this request. Ask lumen to prepare a fresh one.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(hasText("Try again") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals<List<ThreadInstallAppActionIntent>>(listOf(ThreadInstallAppActionIntent.RetryRecordLoad), intents)
    }

    @Test
    fun executedApproveLoginCardResultOmitsAtPrefix() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "integration:approve_agent_login",
                state = "executed",
                clientName = "Linear",
                agentName = "@lumen",
                resultKind = "agent-integration-login",
                resultName = "Linear",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadActionCardView(card = card, pending = false, onCommit = {})
            }
        }
        waitForIdle()
        onNodeWithText("Result: Linear approved for lumen", useUnmergedTree = true).assertIsDisplayed()
        onAllNodes(hasText("@lumen", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    private companion object {
        const val SCOUT_ID = "2d3a9e6a-3f4c-4b8d-9e5f-7a9b0c1d2e3f"
        const val OTHER_AGENT_ID = "5e6f7a8b-9c0d-4e1f-8a2b-3c4d5e6f7a8b"
        const val MCP_SERVER_ID = "8d9a5e2a-9f0c-4b4d-9e1f-3a5b6c7d8e9f"
        const val LEGACY_TITLE = "Authorize an MCP connection"
        const val LEGACY_WARNING =
            "An agent tried to use this MCP server and has no authorized connection. Choose a connection to grant, or authorize a new one."
    }
}
