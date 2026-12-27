package build.raft.app.nav

import build.raft.app.AGENT_MIGRATION_LOG_PAGE
import build.raft.app.ARTIFACTS_HOME_PAGE
import build.raft.app.ASSISTANT_PAGE
import build.raft.app.EXTERNAL_INVITE_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.SETTINGS_COMPUTER_ID
import build.raft.app.base.BridgeModule
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.settings.APP_UPDATE_PAGE
import build.raft.app.settings.AUTH_CHOOSE_SERVER_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.RELEASE_NOTES_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_TICKET_ID
import build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE_KEY
import build.raft.app.settings.SETTINGS_WEB_VIEW_PAGE
import build.raft.app.settings.SETTINGS_WEB_VIEW_SURFACE
import build.raft.app.settings.SETTINGS_WEB_VIEW_TARGET_URL
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure unit tests for [RaftPaneSubStack], [raftPaneSubStackAcceptsOpen], [raftPaneNavHandlesBack],
 * and [RaftPanePageBridgeTransport] (#proj-mobile:#774 PR 4).
 */
class RaftPaneNavDisplayTest {
    @Test
    fun detailSubStackPushesFeedbackAccountComputersAndSettingsChildrenInPane() {
        val stack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
        val escaped = mutableListOf<String>()
        val outer: (String, JsonObject) -> Unit = { name, _ -> escaped += name }

        // Feedback tickets -> ticket detail -> replace with new feedback / another ticket
        stack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)
        assertEquals(1, stack.depth)
        assertFalse(stack.canPop)

        val ticketData =
            JsonObject(
                mapOf(
                    SETTINGS_FEEDBACK_TICKETS_TICKET_ID to JsonPrimitive("t-100"),
                    SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY to JsonPrimitive(true),
                ),
            )
        assertTrue(stack.open(SETTINGS_FEEDBACK_TICKETS_PAGE, ticketData, from = stack.top, outerOpenPage = outer))
        assertEquals(2, stack.depth)
        assertTrue(stack.canPop)

        assertTrue(stack.open(SETTINGS_HANDS_FEEDBACK_PAGE, JsonObject(emptyMap()), from = stack.top, outerOpenPage = outer))
        assertEquals(3, stack.depth)
        assertTrue(escaped.isEmpty())

        // Account -> Data & Privacy / Account Deletion
        stack.setRoot(SETTINGS_ACCOUNT_PAGE)
        assertEquals(1, stack.depth)
        val privacyData = JsonObject(mapOf(SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(SettingsWebViewSurface.DataPrivacy.diagnosticsName)))
        val deletionData = JsonObject(mapOf(SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(SettingsWebViewSurface.AccountDeletion.diagnosticsName)))
        assertTrue(stack.open(SETTINGS_WEB_VIEW_PAGE, privacyData, from = stack.top, outerOpenPage = outer))
        assertEquals(2, stack.depth)
        assertTrue(stack.open(SETTINGS_WEB_VIEW_PAGE, deletionData, from = stack.top, outerOpenPage = outer))
        assertEquals(3, stack.depth)

        // Computers -> Machine Detail -> Agent Migration Log
        stack.setRoot(SETTINGS_COMPUTERS_PAGE)
        assertEquals(1, stack.depth)
        val machineData = JsonObject(mapOf(SETTINGS_COMPUTER_ID to JsonPrimitive("machine-1")))
        assertTrue(stack.open(SETTINGS_COMPUTERS_PAGE, machineData, from = stack.top, outerOpenPage = outer))
        assertEquals(2, stack.depth)
        assertTrue(stack.open(AGENT_MIGRATION_LOG_PAGE, JsonObject(emptyMap()), from = stack.top, outerOpenPage = outer))
        assertEquals(3, stack.depth)

        // About -> App Update / Developer -> Diagnostics / Release Notes
        stack.setRoot(
            SETTINGS_NATIVE_DETAIL_PAGE,
            JsonObject(mapOf(SETTINGS_NATIVE_DETAIL_PAGE_KEY to JsonPrimitive("about"))),
        )
        assertTrue(stack.open(APP_UPDATE_PAGE, JsonObject(emptyMap()), from = stack.top, outerOpenPage = outer))
        assertEquals(2, stack.depth)
        assertTrue(
            stack.open(
                SETTINGS_NATIVE_DETAIL_PAGE,
                JsonObject(mapOf(SETTINGS_NATIVE_DETAIL_PAGE_KEY to JsonPrimitive("developer"))),
                from = stack.top,
                outerOpenPage = outer,
            ),
        )
        assertEquals(3, stack.depth)
        assertTrue(stack.open(RELEASE_NOTES_PAGE, JsonObject(emptyMap()), from = stack.top, outerOpenPage = outer))
        assertEquals(4, stack.depth)
        assertTrue(escaped.isEmpty())
    }

    @Test
    fun fullWindowSupportingLightboxAndWorkspaceRoutesEscapeToOuterNavigator() {
        val stack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
        stack.setRoot(SETTINGS_ACCOUNT_PAGE)
        val escaped = mutableListOf<String>()
        val outer: (String, JsonObject) -> Unit = { name, _ -> escaped += name }

        val escapingCases =
            listOf(
                LOGIN_PAGE to JsonObject(mapOf(RAFT_REPLACE_CURRENT_PAGE to JsonPrimitive(true))),
                AUTH_CHOOSE_SERVER_PAGE to JsonObject(emptyMap()),
                EXTERNAL_INVITE_PAGE to JsonObject(emptyMap()),
                RAFT_APP_SHELL_PAGE to JsonObject(emptyMap()),
                SETTINGS_ACCOUNT_PAGE to JsonObject(mapOf(RAFT_CLEAR_TO_SHELL_ROOT to JsonPrimitive(true))),
                MEMBER_DETAIL_PAGE to JsonObject(emptyMap()),
                RAFT_ARTIFACT_VIEWER_PAGE to JsonObject(emptyMap()),
                RAFT_FILE_PREVIEW_PAGE to JsonObject(emptyMap()),
                THREAD_PAGE to JsonObject(emptyMap()),
                ARTIFACTS_HOME_PAGE to JsonObject(emptyMap()),
                ASSISTANT_PAGE to JsonObject(emptyMap()),
                SETTINGS_WEB_VIEW_PAGE to JsonObject(mapOf(SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(SettingsWebViewSurface.Onboarding.diagnosticsName))),
                SETTINGS_WEB_VIEW_PAGE to
                    JsonObject(
                        mapOf(
                            SETTINGS_WEB_VIEW_SURFACE to JsonPrimitive(SettingsWebViewSurface.WebPage.diagnosticsName),
                            SETTINGS_WEB_VIEW_TARGET_URL to JsonPrimitive("https://app.raft.build/recap/2026"),
                        ),
                    ),
            )

        escapingCases.forEach { (pageName, pageData) ->
            assertFalse(
                stack.open(pageName, pageData, from = stack.top, outerOpenPage = outer),
                "expected $pageName to escape DetailSubStack",
            )
        }
        assertEquals(1, stack.depth)
        assertEquals(escapingCases.map { it.first }, escaped)
    }

    @Test
    fun duplicateRouteIsSuppressedAndReplaceCurrentPageReplacesInPlace() {
        val stack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
        stack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)

        // Duplicate push of identical route is a no-op.
        stack.push(SETTINGS_FEEDBACK_TICKETS_PAGE)
        assertEquals(1, stack.depth)

        // Pushing Submit Feedback increments to depth 2.
        stack.push(SETTINGS_HANDS_FEEDBACK_PAGE)
        assertEquals(2, stack.depth)
        val submitPage = stack.top!!

        // Submitting feedback replaces depth 2 with ticket detail, keeping Feedback Tickets at depth 1.
        val ticketDetailData =
            JsonObject(
                mapOf(
                    SETTINGS_FEEDBACK_TICKETS_TICKET_ID to JsonPrimitive("t-42"),
                    SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY to JsonPrimitive(true),
                    RAFT_REPLACE_CURRENT_PAGE to JsonPrimitive(true),
                ),
            )
        stack.push(SETTINGS_FEEDBACK_TICKETS_PAGE, ticketDetailData, from = submitPage)
        assertEquals(2, stack.depth)
        assertEquals(SETTINGS_FEEDBACK_TICKETS_PAGE, stack.pages[0].args.pageName)
        assertEquals(SETTINGS_FEEDBACK_TICKETS_PAGE, stack.pages[1].args.pageName)
        assertEquals(JsonPrimitive("t-42"), stack.pages[1].key.pageData[SETTINGS_FEEDBACK_TICKETS_TICKET_ID])
    }

    @Test
    fun closePagePopsWhenDepthGreaterThanOneAndHandlesRootCloseGracefully() {
        val stack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
        stack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)
        stack.push(SETTINGS_HANDS_FEEDBACK_PAGE)

        var rootCloses = 0
        // Closing depth 2 pops cleanly and does not invoke onRootClose.
        assertTrue(stack.close(stack.top!!, onRootClose = { rootCloses += 1 }))
        assertEquals(1, stack.depth)
        assertEquals(0, rootCloses)

        // Closing depth 1 in DetailSubStack keeps root alive and notifies onRootClose without crashing.
        assertFalse(stack.close(stack.top!!, onRootClose = { rootCloses += 1 }))
        assertEquals(1, stack.depth)
        assertEquals(1, rootCloses)

        // Calling back() at depth 1 is a no-op returning false.
        assertFalse(stack.back())
        assertEquals(1, stack.depth)
    }

    @Test
    fun setRootPreservesStackWhenUnchangedAndResetsOnNewSectionOrPopToRoot() {
        val stack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
        stack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)
        val rootKey = stack.root!!.contentKey
        stack.push(SETTINGS_HANDS_FEEDBACK_PAGE)
        assertEquals(2, stack.depth)

        // Re-syncing the same root preserves pushed children and root identity.
        stack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)
        assertEquals(2, stack.depth)
        assertEquals(rootKey, stack.root!!.contentKey)

        // popToRoot collapses back to depth 1 while preserving root identity.
        assertTrue(stack.popToRoot())
        assertEquals(1, stack.depth)
        assertEquals(rootKey, stack.root!!.contentKey)
        assertFalse(stack.popToRoot())

        // Switching to a different section resets cleanly to depth 1.
        stack.push(SETTINGS_HANDS_FEEDBACK_PAGE)
        stack.setRoot(SETTINGS_ACCOUNT_PAGE)
        assertEquals(1, stack.depth)
        assertEquals(SETTINGS_ACCOUNT_PAGE, stack.top!!.args.pageName)
    }

    @Test
    fun backArbitrationRequiresActiveVisibleColumnAndDepthAboveOne() {
        assertTrue(raftPaneNavHandlesBack(active = true, columnShown = true, depth = 2))
        assertTrue(raftPaneNavHandlesBack(active = true, columnShown = true, depth = 3))
        assertFalse(raftPaneNavHandlesBack(active = true, columnShown = true, depth = 1))
        assertFalse(raftPaneNavHandlesBack(active = true, columnShown = false, depth = 2))
        assertFalse(raftPaneNavHandlesBack(active = false, columnShown = true, depth = 2))
    }

    @Test
    fun paneBridgeTransportRoutesClosePageAndGuardsAttachmentPickerResults() {
        var delegatedCalls = 0
        var pendingPickerCallback: ((String?) -> Unit)? = null
        val delegate =
            HostBridgeTransport { method, _, callback ->
                delegatedCalls += 1
                if (method == RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER) {
                    pendingPickerCallback = callback
                } else {
                    callback?.invoke("""{"ok":true}""")
                }
            }

        var closed = 0
        var pageOpen = true
        val transport =
            RaftPanePageBridgeTransport(
                delegate = delegate,
                onClosePage = { closed += 1 },
                isPageOpen = { pageOpen },
            )

        // closePage is handled locally without reaching the outer Activity transport.
        transport.call(BridgeModule.CLOSE_PAGE, "{}", null)
        assertEquals(1, closed)
        assertEquals(0, delegatedCalls)

        // Attachment picker delivers real result while the pane page stays open.
        var deliveredOpen: String? = null
        transport.call(RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER, """{"imageOnly":true}""") { deliveredOpen = it }
        assertEquals(1, delegatedCalls)
        pendingPickerCallback!!.invoke("""{"code":200,"bodyText":"picked.png"}""")
        assertEquals("""{"code":200,"bodyText":"picked.png"}""", deliveredOpen)

        // If the pane page closes before the Activity result returns, callback receives cancelled envelope.
        var deliveredClosed: String? = null
        transport.call(RAFT_PANE_ACTIVITY_RESULT_ATTACHMENT_PICKER, """{"imageOnly":true}""") { deliveredClosed = it }
        pageOpen = false
        pendingPickerCallback!!.invoke("""{"code":200,"bodyText":"late.png"}""")
        assertEquals(RAFT_PANE_ACTIVITY_RESULT_CANCELLED_JSON, deliveredClosed)

        // Ordinary bridge calls forward unchanged.
        var toastResult: String? = null
        transport.call("toast", """{"content":"hi"}""") { toastResult = it }
        assertEquals("""{"ok":true}""", toastResult)
    }
}
