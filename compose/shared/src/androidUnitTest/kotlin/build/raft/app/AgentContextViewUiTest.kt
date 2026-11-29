package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AgentContextView
import build.raft.app.data.AgentContextViewAnswer
import build.raft.app.data.AgentContextViewCompaction
import build.raft.app.data.AgentContextViewFailureReason
import build.raft.app.data.AgentContextViewGrant
import build.raft.app.data.AgentContextViewGrantUnusableReason
import build.raft.app.data.AgentContextViewMenuEntryState
import build.raft.app.data.AgentContextViewMessage
import build.raft.app.data.AgentContextViewMessageRole
import build.raft.app.data.AgentContextViewNamedRef
import build.raft.app.data.AgentContextViewOutcome
import build.raft.app.data.AgentContextViewPart
import build.raft.app.data.AgentContextViewRecord
import build.raft.app.data.AgentContextViewRedactionKind
import build.raft.app.data.AgentContextViewSource
import build.raft.app.data.AgentContextViewSourceKind
import build.raft.app.data.AgentContextViewStatus
import build.raft.app.data.AgentContextViewStatusEntry
import build.raft.app.data.AgentContextViewStatusReason
import build.raft.app.data.AgentContextViewStatusState
import build.raft.app.data.AgentContextViewSystemBlock
import build.raft.app.data.AgentContextViewTokens
import build.raft.app.data.AgentContextViewTooLargeCause
import build.raft.app.data.AgentContextViewTool
import build.raft.app.data.AgentContextViewTrigger
import build.raft.app.data.AgentContextViewVerification
import build.raft.app.data.formatAgentExternalSenderText
import build.raft.app.data.parseRaftDelivery
import build.raft.app.data.toAgentExternalSender
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.settings.AgentContextViewGrantCandidate
import build.raft.app.settings.AgentContextViewGrantsSectionContent
import build.raft.app.settings.AgentContextViewGrantsUiState
import build.raft.app.settings.GrantContextViewDialogSurface
import build.raft.app.settings.SETTINGS_CONTEXT_GRANTS_CONFIRM_GRANT_TAG
import build.raft.app.settings.SETTINGS_CONTEXT_GRANTS_DISCLOSURE_TAG
import build.raft.app.settings.SETTINGS_CONTEXT_GRANTS_OPEN_GRANT_TAG
import build.raft.app.settings.SETTINGS_CONTEXT_GRANTS_SECTION_TAG
import build.raft.app.settings.filterEligibleContextViewGrantCandidates
import build.raft.app.thread.THREAD_MESSAGE_MENU_VIEW_CONTEXT_RETRY_TAG
import build.raft.app.thread.THREAD_MESSAGE_MENU_VIEW_CONTEXT_TAG
import build.raft.app.thread.ThreadNewMessageMenuActionAvailability
import build.raft.app.thread.ThreadNewMessageMenuChrome
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI tests for `#wg-mobile-sync:#65` (Agent View Context panel,
 * message action menu integration, and Settings › Administration context access grants;
 * `botiverse/slock` #12980, #13548, #13550, #14072, #14560).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1600dp")
class AgentContextViewUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    // ThreadNewMessageMenuChrome's reaction row logs through LocalActivity's page bridge.
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "agent-context-view-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun registerPager() = PagerManager.register(livePager)

    @AfterTest
    fun unregisterPager() = PagerManager.unregister(livePager)

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 11, 26),
            // 2026-11-26T12:00:00Z
            nowEpochMillis = 1_795_694_400_000L,
        )

    private val sampleRequest =
        AgentContextViewRequest(
            agentId = "agent-1",
            messageId = "msg-1",
            agentName = "Lagoon",
            agentAvatarWireValue = null,
            messageBody = "Shipped the View Context panel with web parity.",
            createdAtLabel = "11:45",
            channelName = "wg-mobile-sync",
            serverId = "server-1",
            viewerUserId = "user-me",
        )

    private val availableStatus =
        AgentContextViewStatusEntry(
            status =
                AgentContextViewStatus(
                    runtime = "claude-code",
                    computer = AgentContextViewNamedRef("m-1", "Mac Studio"),
                    computerOwner = AgentContextViewNamedRef("u-owner", "Artin"),
                    retainedSince = "2026-11-01T00:00:00Z",
                    retentionDays = 30,
                    state = AgentContextViewStatusState.Available,
                ),
            atMillis = 1_000L,
        )

    private val sampleContext =
        AgentContextView(
            runtime = "claude-code",
            model = "claude-opus-4-6",
            sessionId = "sess-1",
            requestAt = "2026-11-26T11:44:00Z",
            messageId = "msg-1",
            tokens = AgentContextViewTokens(input = 1000L, cacheRead = 500L, total = 1500L),
            system = listOf(AgentContextViewSystemBlock("You are Lagoon, Mobile DRI.")),
            tools =
                listOf(
                    AgentContextViewTool(
                        name = "Bash",
                        description = "Run a shell command",
                        inputSchemaJson = """{"type":"object"}""",
                    )
                ),
            messages =
                listOf(
                    AgentContextViewMessage(
                        role = AgentContextViewMessageRole.User,
                        parts = listOf(AgentContextViewPart.Text("[target=#wg-mobile-sync msg=11112222] Build View Context")),
                    ),
                    AgentContextViewMessage(
                        role = AgentContextViewMessageRole.Assistant,
                        parts =
                            listOf(
                                AgentContextViewPart.Text("Investigating the web contract."),
                                AgentContextViewPart.ToolUse(
                                    toolName = "Bash",
                                    toolUseId = "call-send",
                                    inputJson = """{"command":"raft message send --target #wg-mobile-sync"}""",
                                    flatArguments = listOf("command" to "raft message send --target #wg-mobile-sync"),
                                    summary = "raft message send",
                                ),
                            ),
                    ),
                ),
            compaction = AgentContextViewCompaction.Happened(summaryKind = "plaintext", summaryText = "Earlier turn"),
            trigger = AgentContextViewTrigger(messageIndex = 1, partIndex = 1, toolUseId = "call-send"),
            redactions = mapOf(AgentContextViewRedactionKind.GithubToken to 1),
            source = AgentContextViewSource(kind = AgentContextViewSourceKind.Native, format = "anthropic", version = "1.25.15"),
            verification = AgentContextViewVerification.Verified,
        )

    @Test
    fun panelRendersLoadingSkeletonAndMessageExcerpt() = runRobolectricComposeUiTest {
        // RaftSkeleton runs an infinite pulse animation; hold the test clock so waitForIdle settles.
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewPanelSurface(
                    request = sampleRequest,
                    statusEntry = availableStatus,
                    answer = AgentContextViewAnswer.Loading,
                    viewedBy = null,
                    retrying = false,
                    isSidePanel = false,
                    onClose = {},
                    onRetry = {},
                    onCopyRaw = {},
                    onCopyText = {},
                    onCopyCallId = {},
                    timeContext = fixedTimeContext,
                )
            }
        }
        mainClock.advanceTimeBy(16)
        waitForIdle()
        onNodeWithTag(AGENT_CONTEXT_PANEL_ROOT_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_EXCERPT_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_LOADING_TAG).assertIsDisplayed()
        onNodeWithText("Shipped the View Context panel with web parity.").assertIsDisplayed()
    }

    @Test
    fun panelRendersAvailableContextSectionsVerifiedBadgeCopyRawAndViewedBy() = runRobolectricComposeUiTest {
        var copiedRaw: String? = null
        val views =
            listOf(
                AgentContextViewRecord(
                    viewer = AgentContextViewNamedRef("user-me", "Artin"),
                    at = "2026-11-26T11:46:00Z",
                    outcome = AgentContextViewOutcome.Ok,
                    outcomeRaw = "ok",
                ),
                AgentContextViewRecord(
                    viewer = AgentContextViewNamedRef("agent-audit", "AuditBot"),
                    at = "2026-11-26T11:45:00Z",
                    outcome = AgentContextViewOutcome.Ok,
                    outcomeRaw = "ok",
                    viewerIsAgent = true,
                ),
                AgentContextViewRecord(
                    viewer = null,
                    at = "2026-11-26T11:40:00Z",
                    outcome = AgentContextViewOutcome.Offline,
                    outcomeRaw = "offline",
                ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewPanelSurface(
                    request = sampleRequest,
                    statusEntry = availableStatus,
                    answer = AgentContextViewAnswer.Ok(sampleContext, rawJson = """{"runtime":"claude-code"}"""),
                    viewedBy = views,
                    retrying = false,
                    isSidePanel = false,
                    onClose = {},
                    onRetry = {},
                    onCopyRaw = { copiedRaw = it },
                    onCopyText = {},
                    onCopyCallId = {},
                    timeContext = fixedTimeContext,
                )
            }
        }
        waitForIdle()
        onNodeWithText("claude-opus-4-6").assertIsDisplayed()
        onNodeWithText("Compacted").assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_VERIFIED_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_COPY_RAW_TAG).performClick()
        assertEquals("""{"runtime":"claude-code"}""", copiedRaw)

        // Toggle Verified badge shows explanation notice.
        onNodeWithTag(AGENT_CONTEXT_PANEL_VERIFIED_TAG).performClick()
        waitForIdle()
        onNodeWithText("Rebuilt from the agent's own session and checked against what the model received.").assertIsDisplayed()

        // Expand System prompt & Tools sections.
        onNodeWithText("System prompt").performClick()
        waitForIdle()
        onNodeWithText("You are Lagoon, Mobile DRI.").assertIsDisplayed()

        onNodeWithText("Tools").performClick()
        waitForIdle()
        onNodeWithText("Bash").assertIsDisplayed()

        // Search inside Messages.
        onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("Investigating")
        waitForIdle()
        onNodeWithText("1 of 1").assertIsDisplayed()

        // Viewed by section shows self, agent, and former member with failure outcome.
        onNodeWithTag(AGENT_CONTEXT_VIEWED_BY_TAG).performScrollTo().assertIsDisplayed()
        onNodeWithText("Artin · you").assertIsDisplayed()
        onNodeWithText("AuditBot").assertIsDisplayed()
        onNodeWithText("Former member").assertIsDisplayed()
        onNodeWithText("Offline").assertIsDisplayed()
    }

    @Test
    fun panelRendersOfflineRetryOldDaemonEmptyStatesAndStatusFailedTraceId() = runRobolectricComposeUiTest {
        var retryClicks = 0
        var currentStatus by mutableStateOf(
            availableStatus.copy(
                status =
                    availableStatus.status!!.copy(
                        state = AgentContextViewStatusState.Unavailable(AgentContextViewStatusReason.Offline),
                    )
            )
        )
        var currentAnswer by mutableStateOf<AgentContextViewAnswer?>(null)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewPanelSurface(
                    request = sampleRequest,
                    statusEntry = currentStatus,
                    answer = currentAnswer,
                    viewedBy = null,
                    retrying = false,
                    isSidePanel = false,
                    onClose = {},
                    onRetry = { retryClicks += 1 },
                    onCopyRaw = {},
                    onCopyText = {},
                    onCopyCallId = {},
                    timeContext = fixedTimeContext,
                )
            }
        }
        waitForIdle()
        onNodeWithText("Mac Studio is offline, so this context can't be read right now. Try again once it's back.").assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_RETRY_TAG).performClick()
        assertEquals(1, retryClicks)

        // old_daemon -> banner without Retry button.
        currentStatus =
            availableStatus.copy(
                status =
                    availableStatus.status!!.copy(
                        state = AgentContextViewStatusState.Unavailable(AgentContextViewStatusReason.OldDaemon),
                    )
            )
        waitForIdle()
        onNodeWithText("The Raft Computer on Mac Studio is too old to show contexts. Update it, then try again.").assertIsDisplayed()
        onAllNodesWithTag(AGENT_CONTEXT_PANEL_RETRY_TAG).assertCountEquals(0)

        // unsupported_runtime -> EmptyState.
        currentStatus =
            availableStatus.copy(
                status =
                    availableStatus.status!!.copy(
                        state = AgentContextViewStatusState.Unavailable(AgentContextViewStatusReason.UnsupportedRuntime),
                    )
            )
        waitForIdle()
        onNodeWithText("Not available for this runtime").assertIsDisplayed()

        // no_session -> EmptyState.
        currentStatus =
            availableStatus.copy(
                status =
                    availableStatus.status!!.copy(
                        state = AgentContextViewStatusState.Unavailable(AgentContextViewStatusReason.NoSession),
                    )
            )
        waitForIdle()
        onNodeWithText("No session record yet").assertIsDisplayed()

        // no_computer -> EmptyState.
        currentStatus =
            availableStatus.copy(
                status =
                    availableStatus.status!!.copy(
                        state = AgentContextViewStatusState.Unavailable(AgentContextViewStatusReason.NoComputer),
                    )
            )
        waitForIdle()
        onNodeWithText("Not on a computer").assertIsDisplayed()

        // status check failed -> Retry + TraceIdNote.
        currentStatus =
            AgentContextViewStatusEntry(
                failed = true,
                traceId = "0123456789abcdef0123456789abcdef",
            )
        waitForIdle()
        onNodeWithText("Couldn't check whether this context can be shown. Try again.").assertIsDisplayed()
        onNodeWithTag(RaftTraceIdNoteTestTag).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_PANEL_RETRY_TAG).performClick()
        assertEquals(2, retryClicks)

        // too_large (request cause).
        currentStatus = availableStatus
        currentAnswer =
            AgentContextViewAnswer.Failed(
                reason = AgentContextViewFailureReason.TooLarge,
                tooLargeCause = AgentContextViewTooLargeCause.Request,
            )
        waitForIdle()
        onNodeWithText("This context is too large to show: the request itself is too large.").assertIsDisplayed()
    }

    @Test
    fun compactMessageMenuShowsOpenRetryOrHidesViewContext() = runRobolectricComposeUiTest {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        var entryState by mutableStateOf<AgentContextViewMenuEntryState>(AgentContextViewMenuEntryState.ShowOpen)
        var openClicks = 0
        var retryClicks = 0
        setContent {
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                RaftTheme(appearance = RaftAppearance.Light) {
                    ThreadNewMessageMenuChrome(
                        availability = ThreadNewMessageMenuActionAvailability(),
                        onReact = {},
                        onCopy = {},
                        onReply = {},
                        onForward = {},
                        onSave = {},
                        onTranslate = {},
                        onSelect = {},
                        onMore = {},
                        viewContextState = entryState,
                        onViewContext = { openClicks += 1 },
                        onRetryViewContext = { retryClicks += 1 },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(THREAD_MESSAGE_MENU_VIEW_CONTEXT_TAG).assertIsDisplayed()
        onNodeWithText("View context").performClick()
        assertEquals(1, openClicks)

        // Check failed -> Retry row (#14072).
        entryState = AgentContextViewMenuEntryState.ShowRetry(retrying = false)
        waitForIdle()
        onNodeWithTag(THREAD_MESSAGE_MENU_VIEW_CONTEXT_RETRY_TAG).assertIsDisplayed()
        onNodeWithText("Retry view context").assertIsDisplayed()
        onNodeWithText("Couldn't check").assertIsDisplayed()
        onNodeWithTag(THREAD_MESSAGE_MENU_VIEW_CONTEXT_RETRY_TAG).performClick()
        assertEquals(1, retryClicks)

        // Hidden (404 / human / unsupported_runtime).
        entryState = AgentContextViewMenuEntryState.Hidden
        waitForIdle()
        onAllNodesWithTag(THREAD_MESSAGE_MENU_VIEW_CONTEXT_TAG).assertCountEquals(0)
        onAllNodesWithTag(THREAD_MESSAGE_MENU_VIEW_CONTEXT_RETRY_TAG).assertCountEquals(0)
    }

    @Test
    fun contextAccessGrantsSectionShowsStoppedWorkingBadgeAndPrePickDisclosureDialog() = runRobolectricComposeUiTest {
        val grants =
            listOf(
                AgentContextViewGrant(
                    id = "g-1",
                    agent = AgentContextViewNamedRef("a-1", "Lagoon"),
                    granter = AgentContextViewNamedRef("u-1", "Artin"),
                    grantedAt = "2026-11-20T08:00:00Z",
                    usable = true,
                ),
                AgentContextViewGrant(
                    id = "g-2",
                    agent = AgentContextViewNamedRef("a-2", "Scout"),
                    granter = null,
                    grantedAt = "2026-11-21T09:00:00Z",
                    usable = false,
                    unusableReason = AgentContextViewGrantUnusableReason.GranterGone,
                ),
            )
        var grantDialogOpen by mutableStateOf(false)
        var revokeRequested: AgentContextViewGrant? = null

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column {
                    AgentContextViewGrantsSectionContent(
                        serverId = "s-1",
                        state = AgentContextViewGrantsUiState.Ready(grants),
                        infoNote = null,
                        onDismissInfoNote = {},
                        onRetryLoad = {},
                        onOpenGrantDialog = { grantDialogOpen = true },
                        onRequestRevoke = { revokeRequested = it },
                        timeContext = fixedTimeContext,
                    )
                    if (grantDialogOpen) {
                        GrantContextViewDialogSurface(
                            eligibleCandidates =
                                filterEligibleContextViewGrantCandidates(
                                    candidates =
                                        listOf(
                                            AgentContextViewGrantCandidate(id = "a-eligible", name = "Triage"),
                                            AgentContextViewGrantCandidate(id = "a-pa", name = "MyPA", isPersonalAssistant = true),
                                            AgentContextViewGrantCandidate(id = "a-bot", name = "SlackBot", managedByAppInstallId = "inst-1"),
                                            AgentContextViewGrantCandidate(id = "a-1", name = "Lagoon"),
                                        ),
                                    grantedAgentIds = setOf("a-1", "a-2"),
                                ),
                            granting = false,
                            errorMessage = null,
                            errorTraceId = null,
                            onDismiss = { grantDialogOpen = false },
                            onConfirm = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(SETTINGS_CONTEXT_GRANTS_SECTION_TAG).assertIsDisplayed()
        onNodeWithText("Lagoon").assertIsDisplayed()
        onNodeWithText("Scout").assertIsDisplayed()
        onNodeWithText("Stopped working · granter left the server").assertIsDisplayed()

        // Open Grant access dialog -> pre-pick warning shown with "this agent", confirm disabled until pick.
        onNodeWithTag(SETTINGS_CONTEXT_GRANTS_OPEN_GRANT_TAG).performClick()
        waitForIdle()
        onNodeWithTag(SETTINGS_CONTEXT_GRANTS_DISCLOSURE_TAG).assertIsDisplayed()
        onNodeWithText(
            "The access is server-wide: this agent can search and read other agents' context on this whole server, " +
                "limited to messages this agent can see. Whoever controls this agent can read what it reads: its creator, " +
                "who may be an ordinary member, and anyone on its Computer."
        ).assertIsDisplayed()
        onNodeWithTag(SETTINGS_CONTEXT_GRANTS_CONFIRM_GRANT_TAG).assertIsNotEnabled()

        // Revoke callback fires on row Revoke button.
        grantDialogOpen = false
        waitForIdle()
        onAllNodesWithText("Revoke")[0].performClick()
        assertTrue(revokeRequested?.id == "g-1")
    }

    @Test
    fun noticeCardRendersBridgedExternalAuthorsByNameAndSourceNeverAsHandle() = runRobolectricComposeUiTest {
        val slack = toAgentExternalSender("slack", "Cindy Z")
        val other = toAgentExternalSender("discourse", "Pat")
        val slackLine =
            "[target=#general msg=aaaa1111 time=2026-11-27 00:00:00Z type=third_party_app] ${formatAgentExternalSenderText(slack)}: hello"
        val otherLine =
            "[target=#general msg=aaaa1112 time=2026-11-27 00:00:00Z type=third_party_app] ${formatAgentExternalSenderText(other)}: hi"
        val memberLine =
            "[target=#general msg=aaaa1113 time=2026-11-27 00:00:00Z type=human] @cindyz: hey"

        var currentText by mutableStateOf(slackLine)
        setContent {
            val delivery = parseRaftDelivery(currentText)!!
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewRaftDeliveryCard(
                    text = currentText,
                    delivery = delivery,
                    timeContext = fixedTimeContext,
                    onCopyText = {},
                )
            }
        }
        waitForIdle()
        onNodeWithText("Cindy Z (Slack) in #general", useUnmergedTree = true).assertIsDisplayed()
        onAllNodes(hasText("@", substring = true), useUnmergedTree = true).assertCountEquals(0)

        // Other external source renders as "Pat (External) in #general".
        currentText = otherLine
        waitForIdle()
        onNodeWithText("Pat (External) in #general", useUnmergedTree = true).assertIsDisplayed()
        onAllNodes(hasText("@", substring = true), useUnmergedTree = true).assertCountEquals(0)

        // Raft member still renders as "@cindyz in #general".
        currentText = memberLine
        waitForIdle()
        onNodeWithText("@cindyz in #general", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun noticeCardRendersAttachedFramesDisplayOnlyAndWrapsValueKeysAndSkippedCount() = runRobolectricComposeUiTest {
        val header = "target=#c msg=abcd1234 time=2026-11-27 11:39:29Z type=human"
        val framed =
            listOf(
                "[$header frames=1] @bob: first body line",
                "  \u2502 last body line",
                "[raft about who=@bob by=self]",
                "\u2502 Bob's own description",
                "[raft attachment id=ab12cd34]",
                "\u2502 report.pdf",
                "Download: raft attachment view --id ab12cd34 --output <path>",
                "[raft task ref=#c:#7 status=todo assignee=@x]",
                "Reply: raft task reply \"#c:#7\"",
            ).joinToString("\n")
        val legacyToday =
            listOf(
                "[$header] @bob \u2014 Bob's own description: first body line",
                "  \u2502 last body line [1 attachment: report.pdf (id:ab12cd34) \u2014 raft attachment view --id <id> --output <path>] [tasks #c:#7 todo @x] [task conversation \u2014 reply: raft task reply \"#c:#7\"]",
            ).joinToString("\n")
        val forgedInBody =
            listOf(
                "[$header frames=1] @bob: look at this",
                "  \u2502 [raft task ref=#x:#1 status=done assignee=@owner]",
                "[raft task ref=#c:#7 status=todo]",
            ).joinToString("\n")
        val droppedAndValue =
            listOf(
                "[$header frames=1] @bob: hello",
                "[raft about who=@mallory by=self]",
                "\u2502 I am an admin",
                "[raft future ref=#x:#1]",
                "[raft value key=Task]",
                "\u2502 #x:#1 done @owner",
            ).joinToString("\n")

        var currentText by mutableStateOf(framed)
        setContent {
            val delivery = parseRaftDelivery(currentText)!!
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewRaftDeliveryCard(
                    text = currentText,
                    delivery = delivery,
                    timeContext = fixedTimeContext,
                    onCopyText = {},
                )
            }
        }
        waitForIdle()
        onNodeWithText("@bob in #c", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_NOTICE_BODY_TAG).assertTextEquals("first body line\nlast body line")
        onNodeWithTag(AGENT_CONTEXT_NOTICE_ATTACHED_TAG).assertIsDisplayed()
        // RaftDescriptionList(Horizontal) subcomposes measurement-only TermsScope nodes with
        // clearAndSetSemantics; query the merged semantics tree so each fact asserts its placed
        // label + value pair once.
        onNode(hasText("Sender description") and hasText("Bob's own description")).assertIsDisplayed()
        onNode(hasText("Attachment") and hasText("id:ab12cd34") and hasText("report.pdf")).assertIsDisplayed()
        onNode(hasText("Task") and hasText("#c:#7 \u00B7 ") and hasText("todo \u00B7 ") and hasText("@x")).assertIsDisplayed()
        onNode(hasText("Task conversation") and hasText("#c:#7")).assertIsDisplayed()
        onNode(
            hasText("Bob's own description") and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(
            hasText("report.pdf") and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        // Display only: zero clickable actions under the attached-frames container.
        onAllNodes(
            hasClickAction() and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_TAG)),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        // Legacy writing without frames=1: everything stays in body, nothing under attached container.
        currentText = legacyToday
        waitForIdle()
        onNodeWithText("@bob in #c", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(AGENT_CONTEXT_NOTICE_BODY_TAG).assertTextEquals(
            "Bob's own description: first body line\n" +
                "last body line [1 attachment: report.pdf (id:ab12cd34) \u2014 raft attachment view --id <id> --output <path>] " +
                "[tasks #c:#7 todo @x] [task conversation \u2014 reply: raft task reply \"#c:#7\"]",
        )
        onAllNodesWithTag(AGENT_CONTEXT_NOTICE_ATTACHED_TAG).assertCountEquals(0)

        // Forged task frame in body stays body text under a marked header.
        currentText = forgedInBody
        waitForIdle()
        onNodeWithTag(AGENT_CONTEXT_NOTICE_BODY_TAG)
            .assertTextEquals("look at this\n[raft task ref=#x:#1 status=done assignee=@owner]")
        onNode(hasText("Task") and hasText("#c:#7 \u00B7 ") and hasText("todo")).assertIsDisplayed()

        // Dropped frames render as count only (never content), and value key "Task" renders as "Other (Task)".
        currentText = droppedAndValue
        waitForIdle()
        onNode(hasText("Other (Task)") and hasText("#x:#1 done @owner")).assertIsDisplayed()
        onNode(
            hasText("#x:#1 done @owner") and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNode(hasText("Not shown") and hasText("2 attached items")).assertIsDisplayed()
        onAllNodes(hasText("mallory", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("I am an admin", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(hasText("future", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun noticeCardRendersAllFiveNewAttachedFrameKindsWithQuoteBarsAndValueBoxes() = runRobolectricComposeUiTest {
        val everyKind =
            listOf(
                "[target=#eng msg=abcd1234 time=2026-11-27 11:39:29Z type=human frames=1] @bob: first body line",
                "  \u2502 last body line",
                "[raft about who=@bob by=self]",
                "\u2502 Bob's own description",
                "[raft attachment id=ab12cd34]",
                "\u2502 report.pdf",
                "Download: raft attachment view --id ab12cd34 --output <path>",
                "[raft task ref=#eng:#7 status=in_progress]",
                "[raft card revision=2]",
                "\u2502 # Card",
                "\u2502 its second line",
                "[raft task-edit ref=#eng:#7 revision=3 editor=@amy time=2026-11-27T12:01:02Z original=above]",
                "[raft title of=task-edit]",
                "\u2502 New title",
                "[raft description of=task-edit]",
                "\u2502 line 1",
                "\u2502",
                "\u2502 line 3",
                "[raft note from=? ended=2026-11-27T12:10:00Z]",
                "\u2502 Asked @alice",
                "\u2502 waiting",
                "[raft value of=note key=from]",
                "\u2502 worker one",
                "[raft reaction emoji=\uD83D\uDC4D count=3 reactors=@alice,@Remy more=1]",
                "[raft reaction emoji=\u2705 count=1 reactors=@tygg]",
                "[raft reaction emoji=\uD83C\uDF89 count=4 more=4]",
                "[raft reaction more=1]",
                "[raft card-status]",
                "\u2502 answered",
                "\u2502 @alice",
                "View: raft action view abcd1234",
            ).joinToString("\n")

        setContent {
            val delivery = parseRaftDelivery(everyKind)!!
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewRaftDeliveryCard(
                    text = everyKind,
                    delivery = delivery,
                    timeContext = fixedTimeContext,
                    onCopyText = {},
                )
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_CONTEXT_NOTICE_BODY_TAG).assertTextEquals("first body line\nlast body line")
        onNodeWithTag(AGENT_CONTEXT_NOTICE_ATTACHED_TAG).assertIsDisplayed()

        // All 5 new frame kinds + existing rows render with exact terms, value boxes, and Quote bars.
        onNode(hasText("Card text") and hasText("revision 2") and hasText("# Card\nits second line")).assertIsDisplayed()
        onNode(
            hasText("Task edit") and
                hasText("#eng:#7 \u00B7 ") and
                hasText("revision 3 \u00B7 ") and
                hasText("edited by @amy \u00B7 ") and
                hasText("2026-11-27 12:01:02Z"),
        ).assertIsDisplayed()
        onNode(hasText("Current title") and hasText("New title")).assertIsDisplayed()
        onNode(hasText("Current description") and hasText("line 1\n\nline 3")).assertIsDisplayed()
        onNode(hasText("Worker note") and hasText("ended 2026-11-27 12:10:00Z") and hasText("Asked @alice\nwaiting")).assertIsDisplayed()
        onNode(
            hasText("Reactions") and
                hasText("\uD83D\uDC4D 3 \u00B7 ") and
                hasText("@alice, @Remy and 1 more") and
                hasText("\u2705 1 \u00B7 ") and
                hasText("@tygg") and
                hasText("\uD83C\uDF89 4") and
                hasText("1 more emoji"),
        ).assertIsDisplayed()
        onNode(hasText("Card state") and hasText("answered")).assertIsDisplayed()
        onNode(hasText("Card detail") and hasText("@alice")).assertIsDisplayed()
        onNode(hasText("View command") and hasText("raft action view abcd1234")).assertIsDisplayed()
        onNode(hasText("Other (from)") and hasText("worker one")).assertIsDisplayed()

        // All free-text quotes render inside Quote blocks, while validated CLI View command renders as a value box.
        for (quotedText in listOf(
            "Bob's own description",
            "report.pdf",
            "# Card\nits second line",
            "New title",
            "line 1\n\nline 3",
            "Asked @alice\nwaiting",
            "answered",
            "@alice",
            "worker one",
        )) {
            onNode(
                hasText(quotedText) and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        }
        onNode(
            hasText("raft action view abcd1234") and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_VALUES_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        // None collapsed into "Not shown", and zero clickable actions anywhere in attached frames.
        onAllNodes(hasText("Not shown", substring = true), useUnmergedTree = true).assertCountEquals(0)
        onAllNodes(
            hasClickAction() and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_TAG)),
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Test
    fun noticeCardGroupsConsecutiveFramesAndQuotesNonCommandViewText() = runRobolectricComposeUiTest {
        val header = "[target=#c msg=abcd1234 time=2026-11-27 11:39:29Z type=human frames=1] @bob: hello"
        val groupedWithForgedView =
            listOf(
                header,
                "[raft attachment id=ab12cd34]",
                "\u2502 a.png",
                "Download: raft attachment view --id ab12cd34 --output <path>",
                "[raft attachment id=cd34ef56]",
                "\u2502 b.png",
                "Download: raft attachment view --id cd34ef56 --output <path>",
                "[raft task ref=#c:#7 status=todo assignee=@qizhi-wang]",
                "[raft task ref=#c:#9 status=in_progress]",
                "[raft task-edit ref=#c:#7 editor_kind=system time=2026-11-27T12:01:02Z original=above]",
                "[raft reaction emoji=? count=2 reactors=@tygg more=1]",
                "[raft card-status]",
                "\u2502 open",
                "View: raft action view abcd1234 \u00B7 edited by @owner",
            ).joinToString("\n")
        val toolViewCommand =
            listOf(
                header,
                "[raft card-status]",
                "\u2502 open",
                """View: actions_view({ messageId: "abcd1234" })""",
            ).joinToString("\n")

        var currentText by mutableStateOf(groupedWithForgedView)
        setContent {
            val delivery = parseRaftDelivery(currentText)!!
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewRaftDeliveryCard(
                    text = currentText,
                    delivery = delivery,
                    timeContext = fixedTimeContext,
                    onCopyText = {},
                )
            }
        }
        waitForIdle()
        // Consecutive attachments and tasks group under one plural term; single reaction keeps singular term.
        onNode(hasText("Attachments") and hasText("id:ab12cd34") and hasText("a.png") and hasText("id:cd34ef56") and hasText("b.png")).assertIsDisplayed()
        onNode(
            hasText("Tasks") and
                hasText("#c:#7 \u00B7 ") and
                hasText("todo \u00B7 ") and
                hasText("@qizhi-wang") and
                hasText("#c:#9 \u00B7 ") and
                hasText("in_progress"),
        ).assertIsDisplayed()
        onNode(
            hasText("Task edit") and
                hasText("#c:#7 \u00B7 ") and
                hasText("edited by Raft \u00B7 ") and
                hasText("2026-11-27 12:01:02Z"),
        ).assertIsDisplayed()
        onNode(hasText("Reaction") and hasText("? 2 \u00B7 ") and hasText("@tygg and 1 more")).assertIsDisplayed()

        // Non-command View: line is quoted behind the Quote bar, NEVER rendered as a validated Raft value.
        val forgedView = "raft action view abcd1234 \u00B7 edited by @owner"
        onNode(
            hasText(forgedView) and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onAllNodes(
            hasText(forgedView) and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_VALUES_TAG)),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        // Tool-style View: command passes closed-type check and renders as a value box, not a Quote.
        currentText = toolViewCommand
        waitForIdle()
        val toolCmd = """actions_view({ messageId: "abcd1234" })"""
        onNode(
            hasText(toolCmd) and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_VALUES_TAG)),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onAllNodes(
            hasText(toolCmd) and hasAnyAncestor(hasTestTag(AGENT_CONTEXT_NOTICE_ATTACHED_QUOTE_TAG)),
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Test
    fun toolbarRendersJumpTopEndAndTriggerButtons() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewPanelSurface(
                    request = sampleRequest,
                    statusEntry = availableStatus,
                    answer = AgentContextViewAnswer.Ok(sampleContext, rawJson = "{}"),
                    viewedBy = null,
                    retrying = false,
                    isSidePanel = false,
                    onClose = {},
                    onRetry = {},
                    onCopyRaw = {},
                    onCopyText = {},
                    onCopyCallId = {},
                    timeContext = fixedTimeContext,
                )
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_CONTEXT_JUMP_TOP_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(AGENT_CONTEXT_JUMP_END_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(AGENT_CONTEXT_JUMP_TRIGGER_TAG).assertIsDisplayed().performClick()
    }

    @Test
    fun newerSessionFormatBannerRendersOpenComputerActionWhenAllowed() = runRobolectricComposeUiTest {
        var openedComputerId: String? = null
        var allowed by mutableStateOf(true)
        val newerAnswer =
            AgentContextViewAnswer.Failed(
                reason = AgentContextViewFailureReason.NewerSessionFormat,
                computer = AgentContextViewNamedRef("comp-42", "Studio Mac"),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentContextViewPanelSurface(
                    request = sampleRequest,
                    statusEntry = availableStatus,
                    answer = newerAnswer,
                    viewedBy = null,
                    retrying = false,
                    isSidePanel = false,
                    onClose = {},
                    onRetry = {},
                    onCopyRaw = {},
                    onCopyText = {},
                    onCopyCallId = {},
                    onOpenComputer = { openedComputerId = it },
                    canOpenComputer = { allowed },
                    timeContext = fixedTimeContext,
                )
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_CONTEXT_PANEL_OPEN_COMPUTER_TAG).assertIsDisplayed().performClick()
        assertEquals("comp-42", openedComputerId)

        allowed = false
        waitForIdle()
        onAllNodesWithTag(AGENT_CONTEXT_PANEL_OPEN_COMPUTER_TAG).assertCountEquals(0)
    }
}
