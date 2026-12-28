package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecElement
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.MarketplaceAppAgentAccessMode
import build.raft.app.data.MarketplaceInstallRecord
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.ThreadActionCardInstallText
import build.raft.app.data.ThreadActionCardMetadataItem
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.RaftActionCardView
import build.raft.app.thread.ThreadActionCardEntityKind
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

    @Test
    fun unreadableSpecFallbackIsViewOnlyForKnownAndUnknownTypes() = runRobolectricComposeUiTest {
        val knownCard =
            ThreadActionCard(
                type = "integration:register_app",
                presentationTitle = "Create Raft app Build Monitor",
                presentationWarning = "Legacy warning notice",
                metadataItems =
                    listOf(
                        ThreadActionCardMetadataItem("App", "Build Monitor"),
                        ThreadActionCardMetadataItem("Secret", "top-secret", redacted = true),
                    ),
            )
        val unknownCard =
            ThreadActionCard(
                type = "future:new_kind",
                presentationTitle = null,
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column {
                    ThreadActionCardView(card = knownCard)
                    ThreadActionCardView(card = unknownCard)
                }
            }
        }
        waitForIdle()
        // Known type -> "no longer available"; unknown type -> "update to see it".
        onNodeWithText("Create Raft app Build Monitor", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "This kind of request is no longer available. Ask the agent to send a new request.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText("Action card", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Update the app to see this request.", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("View only", useUnmergedTree = true).assertCountEquals(2)
        // Collapsed by default; zero commit / open-on-web buttons exist.
        onAllNodesWithText("Legacy warning notice", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Build Monitor", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Create Raft app", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Approve action", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Open on the web", useUnmergedTree = true).assertCountEquals(0)

        // Expanding reveals presentation.warning and displayItems (with redacted values hidden), still no buttons.
        onAllNodes(hasClickAction())[0].performClick()
        waitForIdle()
        onNodeWithText("Legacy warning notice", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("App", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Build Monitor", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Secret", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Hidden for security", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("top-secret", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Create Raft app", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Open on the web", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun unreadableSpecFallbackShowsExecutedAndFrozenStatesWithoutButtons() = runRobolectricComposeUiTest {
        val executedCard =
            ThreadActionCard(
                type = "integration:approve_agent_login",
                state = "executed",
                presentationTitle = "Approve Linear for lumen",
                executedByUserName = "Ada",
            )
        val frozenCard =
            ThreadActionCard(
                type = "channel:create",
                state = "frozen",
                presentationTitle = "Create #launch",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column {
                    ThreadActionCardView(card = executedCard, executedTimeLabel = "10:42")
                    ThreadActionCardView(card = frozenCard)
                }
            }
        }
        waitForIdle()
        onNodeWithText("Approve Linear for lumen", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Handled by Ada · 10:42", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Done", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Create #launch", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Frozen", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Approve login", useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("Create channel", useUnmergedTree = true).assertCountEquals(0)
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
    fun installAppDialogShowsWithdrawnAndClosedBannersAndDisablesAdd() = runRobolectricComposeUiTest {
        val notionHash = raftSha256Hex("Notion".encodeToByteArray()).lowercase()
        val baseCard =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-notion",
                clientKey = "notion",
                clientName = "Notion",
                clientNameSha256 = notionHash,
                agentName = "scout",
                installScopes = listOf("openid"),
                installGroups = emptyList(),
            )
        val notionRecord =
            MarketplaceInstallRecord(
                id = "app-notion",
                clientKey = "notion",
                rawName = "Notion",
                displayName = "Notion",
                rawNameSha256 = notionHash,
                scopes = listOf("openid"),
                groups = emptyList(),
            )
        val closedLookup =
            ThreadActionCardNameLookup { kind, id ->
                if (kind == ThreadActionCardEntityKind.Human && id == "u-ada") "Ada" else null
            }
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalThreadActionCardNames provides closedLookup) {
                    Column {
                        ThreadInstallAppActionSheetSurfaceForFixture(
                            state =
                                ThreadInstallAppActionDialogState(
                                    messageId = "m-withdrawn",
                                    card = baseCard.copy(state = "withdrawn"),
                                    recordLoad = ThreadInstallAppRecordLoad.Loaded(notionRecord),
                                ),
                        )
                        ThreadInstallAppActionSheetSurfaceForFixture(
                            state =
                                ThreadInstallAppActionDialogState(
                                    messageId = "m-closed",
                                    card = baseCard.copy(state = "expired", closedBy = ThreadActionCardClosedBy("u-ada", "ada")),
                                    recordLoad = ThreadInstallAppRecordLoad.Loaded(notionRecord),
                                ),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Its agent withdrew this card. Nothing ran.", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Closed by Ada", useUnmergedTree = true).assertIsDisplayed()
        onAllNodes(hasText("Add Notion") and hasClickAction()).assertCountEquals(2)
        onAllNodes(hasText("Add Notion") and hasClickAction())[0].assertIsNotEnabled()
        onAllNodes(hasText("Add Notion") and hasClickAction())[1].assertIsNotEnabled()
    }

    @Test
    fun installAppDialogRendersBotTasksAndDegradesRetiredAgentReminderWrite() = runRobolectricComposeUiTest {
        val linearHash = raftSha256Hex("Linear".encodeToByteArray()).lowercase()
        val card =
            ThreadActionCard(
                type = "integration:install_marketplace_app",
                clientId = "app-linear",
                clientKey = "linear",
                clientName = "Linear",
                clientNameSha256 = linearHash,
                agentName = "scout",
                installScopes = listOf("openid", "profile"),
                installGroups = listOf("bot_tasks", "server_admins", "agent_reminder_write"),
            )
        val record =
            MarketplaceInstallRecord(
                id = "app-linear",
                clientKey = "linear",
                rawName = "Linear",
                displayName = "Linear",
                rawNameSha256 = linearHash,
                scopes = listOf("openid", "profile"),
                groups = listOf("bot_tasks", "server_admins", "agent_reminder_write"),
            )
        setContent {
            RaftDesignSystemTheme {
                ThreadInstallAppActionSheetSurfaceForFixture(
                    state =
                        ThreadInstallAppActionDialogState(
                            messageId = "m-install-bot-tasks",
                            card = card,
                            recordLoad = ThreadInstallAppRecordLoad.Loaded(record),
                        ),
                )
            }
        }
        waitForIdle()
        onNodeWithText("Which people are the server’s owners and admins", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "Tasks (it can create them in channels it has joined, and assign and update the ones it created)",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithText("Another permission: agent_reminder_write", useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText("Agent reminders (it can set them)", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun actionCardScopeListShowsBotTasksWithoutReadSuffixAndDegradesRetiredGroup() = runRobolectricComposeUiTest {
        val card =
            ActionCardSpecCard(
                title = ActionCardSpecMsg(key = "actionCard.test.title", text = mapOf("en" to "Add Linear")),
                spec =
                    ActionCardSpecTree(
                        root = "root",
                        elements =
                            mapOf<String, ActionCardSpecElement>(
                                "root" to CardStack(direction = CardStackDirection.Column, children = listOf("scopes")),
                                "scopes" to
                                    ActionCardSpecDisplayElement.ScopeList(
                                        scopes = listOf("profile"),
                                        groups = listOf("server", "server_admins", "bot_tasks", "agent_reminder_write"),
                                    ),
                            ),
                    ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftActionCardView(
                    card = card,
                    state = RaftActionCardFrameState(status = RaftActionCardStatus.Prepared),
                    entityName = { _, _ -> null },
                    onAction = {},
                    displayLocale = "en",
                )
            }
        }
        waitForIdle()
        onNodeWithText("Server · read", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Owners and admins · read", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onNodeWithText("Tasks", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onAllNodesWithText("Tasks · read", useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("agent_reminder_write", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        onAllNodesWithText("Agent reminders", useUnmergedTree = true).assertCountEquals(0)
    }

    private val names = ThreadActionCardNameLookup { kind, id -> if (kind == ThreadActionCardEntityKind.Agent && id == SCOUT_ID) "Kai" else null }

    private companion object {
        const val SCOUT_ID = "2d3a9e6a-3f4c-4b8d-9e5f-7a9b0c1d2e3f"
    }
}
