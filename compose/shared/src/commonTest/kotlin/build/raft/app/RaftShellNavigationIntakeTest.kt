package build.raft.app

import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.DEFAULT_DESKTOP_MODE_ON_LARGE_SCREEN
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.model.ChannelId
import build.raft.app.model.ThreadId
import build.raft.app.nav.RAFT_REPLACE_CURRENT_PAGE
import build.raft.app.nav.RaftPageStack
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.settings.MessageLinkNavigationSource
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.agents.RaftPendingAgentDmLink
import build.raft.app.agents.RaftAgentDmLink
import build.raft.app.agents.RaftAgentDmLinkInbox
import build.raft.app.agents.RaftPendingSetupDialogLink
import build.raft.app.agents.RaftSetupDialog
import build.raft.app.agents.RaftSetupDialogLink
import build.raft.app.agents.RaftSetupDialogLinkInbox
import build.raft.app.settings.appShellLivePageLinkSessionReady
import build.raft.app.shell.RaftServerPickerLinkInbox
import build.raft.app.settings.RaftPendingDataExportLink
import build.raft.app.settings.appShellLiveNavigationHomeStartAllowed
import build.raft.app.settings.appShellShouldClearToShellRoot
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.shell.RaftForegroundMessageBanner
import build.raft.app.shell.RaftForegroundMessageBannerIconKind
import build.raft.app.shell.RaftIncomingNavigationSignal
import build.raft.app.shell.RaftNavigationTopPageCheck
import build.raft.app.shell.RaftPaneNavigator
import build.raft.app.shell.RaftPendingServerPickerLink
import build.raft.app.shell.RaftShellNavigationIntake
import build.raft.app.shell.RaftShellNavigationIntakeHost
import build.raft.app.shell.RaftSetupBlockedShellNavigationIntakeHost
import build.raft.app.shell.ThreadForegroundBannerClickAction
import build.raft.app.shell.raftAdaptiveNavRailActive
import build.raft.app.shell.raftResolveNavigationTopPageRoute
import build.raft.app.shell.raftWindowNavigationTargetIsTopPage
import build.raft.app.shell.resolveThreadForegroundBannerClickAction
import build.raft.app.shell.withRaftOpenAnimation
import build.raft.app.shell.withRaftShellStoreScope
import build.raft.app.thread.RaftArtifactLinkInbox
import build.raft.app.thread.RaftExternalInviteLinkInbox
import build.raft.app.thread.RaftMessageLink
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.RaftPendingArtifactLink
import build.raft.app.thread.RaftPendingExternalInviteLink
import build.raft.app.thread.RaftPendingMessageLink
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadLaunchPageData
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedWindowNavigationCoordinator
import build.raft.app.data.WindowNavigationAction
import build.raft.app.data.WindowNavigationIntent
import build.raft.app.data.WindowNavigationReadiness
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.model.ConversationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import build.raft.app.ShellNavigationIntakeFixtures.SERVER
import build.raft.app.ShellNavigationIntakeFixtures.channelRoute
import build.raft.app.ShellNavigationIntakeFixtures.notificationIntent
import build.raft.app.ShellNavigationIntakeFixtures.pendingTask
import build.raft.app.data.SharedAuthGateState
import build.raft.app.data.SharedAuthReadyPhase
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.SharedTasksDataSource
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftTasksApi
import build.raft.app.data.parseSharedServerTasksPayload
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * #4260: on a phone a conversation is a page over the app shell, and a covered shell does not
 * recompose. A message link or a notification open must still be taken and opened then, with
 * nothing from the shell's composition (no effect re-run, no [RaftShellNavigationIntake.wake]
 * from it), and never pushed twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftShellNavigationIntakeTest {
    private val inbox = RaftMessageLinkInbox(nowEpochMillis = { 1_000L })
    private val coordinator = SharedWindowNavigationCoordinator()
    private val artifactInbox = RaftArtifactLinkInbox(nowEpochMillis = { 1_000L })
    private val externalInviteInbox = RaftExternalInviteLinkInbox(nowEpochMillis = { 1_000L })
    private var downloadCenterClockMillis = 1_000L
    private val downloadCenterInbox = RaftDownloadCenterLaunchInbox(nowEpochMillis = { downloadCenterClockMillis })
    private val intake =
        RaftShellNavigationIntake(
            coordinator = coordinator,
            inbox = inbox,
            artifactInbox = artifactInbox,
            externalInviteInbox = externalInviteInbox,
            downloadCenterInbox = downloadCenterInbox,
        )
    private val host = FakeShellNavigationIntakeHost()

    @Test
    fun aPendingLinkIsTakenAndOpenedWhileTheShellIsNotComposing() = intakeTest {
        // The link arrives while a conversation page covers the shell: only the platform ingress runs.
        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "ios_universal_link")
        advanceUntilIdle()

        assertNull(inbox.pending.value, "the link was taken")
        val open = assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
        assertEquals(MessageLinkNavigationSource, open.intent.source)
        assertEquals("channel-1", open.request.conversationIdentity.channelId?.value)
        assertEquals("message-9", open.request.anchorMessageId)
    }

    @Test
    fun aNotificationOpenIsOpenedWhileTheShellIsNotComposing() = intakeTest {
        // The notification open event's handler (outside composition) queues it; nothing else runs.
        assertTrue(intake.enqueue(notificationIntent()))
        advanceUntilIdle()

        val open = assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
        assertEquals("system_notification", open.intent.source)
        assertEquals("message-1", open.request.anchorMessageId)
    }

    @Test
    fun downloadCenterLaunchOpensWhileShellIsCoveredWaitsForSessionAndDropsExpired() = intakeTest {
        // Pending while signed out: stays queued until session is ready.
        host.sessionReady = false
        downloadCenterInbox.submit(source = "android_download_notification")
        advanceUntilIdle()
        assertTrue(host.openedDownloadCenters.isEmpty())
        assertTrue(downloadCenterInbox.pending.value != null)

        // Session becomes ready and wakes intake -> taken once and delivered.
        host.sessionReady = true
        intake.wake()
        advanceUntilIdle()
        assertNull(downloadCenterInbox.pending.value)
        assertEquals(listOf("android_download_notification"), host.openedDownloadCenters.map { it.source })

        // Repeated wakes do not re-open.
        intake.wake()
        advanceUntilIdle()
        assertEquals(1, host.openedDownloadCenters.size)

        // Expired request is dropped when taken later.
        host.sessionReady = false
        downloadCenterInbox.submit(source = "expired_notification")
        downloadCenterClockMillis += RaftMessageLinkInbox.DefaultTtlMillis + 1L
        host.sessionReady = true
        intake.wake()
        advanceUntilIdle()
        assertNull(downloadCenterInbox.pending.value)
        assertEquals(1, host.openedDownloadCenters.size)

        // Multi-window scoping: a background shell with another shellInstanceId must NOT steal or clear
        // a launch targeted at the launcher shell.
        host.shellId = "shell:document-2"
        downloadCenterInbox.submit(source = "android_download_notification", targetShellInstanceId = "shell:default")
        advanceUntilIdle()
        assertEquals(1, host.openedDownloadCenters.size)
        assertEquals("shell:default", downloadCenterInbox.pending.value?.targetShellInstanceId)

        // Once the matching target shell wakes, it takes and opens the launch.
        host.shellId = "shell:default"
        intake.wake()
        advanceUntilIdle()
        assertNull(downloadCenterInbox.pending.value)
        assertEquals(2, host.openedDownloadCenters.size)
    }

    @Test
    fun repeatedWakesAndTheSameNotificationTwiceOpenOnce() = intakeTest {
        assertTrue(intake.enqueue(notificationIntent()))
        assertFalse(intake.enqueue(notificationIntent()))
        advanceUntilIdle()
        // The shell composes again (Back) and wakes the intake on its state changes.
        repeat(3) {
            intake.wake()
            advanceUntilIdle()
        }

        assertEquals(1, host.performed.size)
    }

    @Test
    fun anOpenWhoseConversationIsAlreadyTheTopPageIsNotPushedAgain() = intakeTest {
        host.topPage = channelRoute(host)

        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "ios_universal_link")
        assertTrue(intake.enqueue(notificationIntent()))
        advanceUntilIdle()
        // And again when the shell composes (Back to it, a state change).
        repeat(2) {
            intake.wake()
            advanceUntilIdle()
        }

        assertTrue(host.performed.isEmpty(), "both target the page on top: ${host.performed}")
        assertEquals(2, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })
        assertEquals(
            setOf(
                "message-1" to "system_notification",
                "message-9" to MessageLinkNavigationSource,
            ),
            host.focusedTopMessages.map { (req, source) -> req.anchorMessageId to source }.toSet(),
        )
        assertEquals(2, host.focusedTopMessages.size)
    }

    @Test
    fun compactPhoneWithDesktopModePreferenceOnDeduplicatesTopPageAndFocusesInPlace() = intakeTest {
        fun dmPageData(dmId: String, focusedMessageId: String? = null): JsonObject =
            JsonObject(
                mapOf(
                    "instanceId" to JsonPrimitive("dm:$dmId"),
                    "payload" to
                        JsonPrimitive(
                            """{"instanceId":"dm:$dmId","surfaceKind":"dm","threadId":"$dmId","streamChannelId":"$dmId"""" +
                                (focusedMessageId?.let { ""","focusedMessageId":"$it"""" } ?: "") +
                                """}""",
                        ),
                ),
            )

        val stack = RaftPageStack()
        val shell = stack.pages.single()
        val navigator = stack.navigatorFor(shell)
        val paneNavigator = RaftPaneNavigator(platform = navigator, wide = { false }, openInPane = { _, _, _ -> })
        val compactPhonePane = RaftAdaptivePaneState(layout = RaftAdaptivePaneLayout.Compact)
        val dualPaneTablet = RaftAdaptivePaneState(layout = RaftAdaptivePaneLayout.DualPane)
        var desktopPreference = DEFAULT_DESKTOP_MODE_ON_LARGE_SCREEN // true by default on every phone
        var currentPane = compactPhonePane
        host.directory =
            ShellNavigationIntakeFixtures.directoryWith(
                SharedConversationDirectoryProjection(
                    serverId = SERVER,
                    canonicalChannelId = "dm-x",
                    aliases = setOf("dm-x"),
                    conversationKind = ConversationKind.DirectMessage,
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    channelKind = RaftThreadSurfaceKind.DirectMessage,
                    title = "Alice",
                ),
            )
        host.topPageProvider = {
            raftResolveNavigationTopPageRoute(
                wideSplitPaneActive =
                    raftAdaptiveNavRailActive(
                        desktopModeEnabled = desktopPreference,
                        paneState = currentPane,
                    ),
                hostTopPage = paneNavigator.topPage(),
                fallbackVisibleRoute = { null },
            )
        }
        host.onPerform = { action ->
            if (action is WindowNavigationAction.OpenConversation) {
                val id = action.request.conversationIdentity.threadId.value
                stack.open(THREAD_PAGE, dmPageData(id, action.request.anchorMessageId), from = shell)
            }
        }

        // 1. Compact phone with default desktopModeOnLargeScreen = true:
        //    Push #1 (msg-1) opens DM X once.
        assertTrue(desktopPreference)
        assertTrue(intake.enqueue(notificationIntent(channelId = "dm-x", messageId = "msg-1", kind = ConversationKind.DirectMessage)))
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "first push opens DM X")
        assertEquals(2, stack.pages.size, "stack has [AppShell, DM X]")
        assertTrue(host.focusedTopMessages.isEmpty())

        //    Push #2 (msg-2) after backgrounding MUST NOT push a second DM X page, and MUST focus msg-2 in place.
        assertTrue(intake.enqueue(notificationIntent(channelId = "dm-x", messageId = "msg-2", kind = ConversationKind.DirectMessage)))
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "second push must not push duplicate DM X")
        assertEquals(2, stack.pages.size, "1 tap of Back leaves DM X back to Home")
        assertEquals(
            1,
            host.logs.count { it == "window_navigation_open_skipped reason=already_top_page source=system_notification threadId=dm-x" },
        )
        assertEquals(
            listOf("msg-2" to "system_notification"),
            host.focusedTopMessages.map { (req, source) -> req.anchorMessageId to source },
        )

        //    A top-page skip with no anchorMessageId skips without triggering in-place focus.
        assertTrue(intake.enqueue(notificationIntent(channelId = "dm-x", messageId = null, kind = ConversationKind.DirectMessage)))
        advanceUntilIdle()
        assertEquals(1, host.performed.size)
        assertEquals(2, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })
        assertEquals(1, host.focusedTopMessages.size, "null anchorMessageId must not invoke focusTopConversationMessage")

        // 2. Wide dual-pane with desktop mode ON returns null (split pane handles selection in place).
        currentPane = dualPaneTablet
        desktopPreference = true
        assertNull(host.topPageRoute(), "active wide split-pane layout must return null")

        // 3. Tablet (DualPane) with desktop mode OFF still consults hostTopPage and deduplicates + focuses in place.
        desktopPreference = false
        assertTrue(intake.enqueue(notificationIntent(channelId = "dm-x", messageId = "msg-3", kind = ConversationKind.DirectMessage)))
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "tablet with desktop mode OFF must still deduplicate top page")
        assertEquals(3, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })
        assertEquals(
            listOf("msg-2" to "system_notification", "msg-3" to "system_notification"),
            host.focusedTopMessages.map { (req, source) -> req.anchorMessageId to source },
        )
    }

    @Test
    fun productionStandaloneDmLaunchPayloadRoundtripsIntoTopPageDedupAndLogsMissDiagnostics() = intakeTest {
        val dmId = "af67d772-4334-4966-8a70-3b661ed18567"
        val storeScope = RaftShellStoreScope.create(shellInstanceId = "legacy-app-shell", initialServerId = SERVER)
        host.directory =
            ShellNavigationIntakeFixtures.directoryWith(
                SharedConversationDirectoryProjection(
                    serverId = SERVER,
                    canonicalChannelId = dmId,
                    aliases = setOf(dmId),
                    conversationKind = ConversationKind.DirectMessage,
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    channelKind = RaftThreadSurfaceKind.DirectMessage,
                    title = "Jony",
                ),
            )
        var simulatedHostTopPage: RaftCmpPageArgs? = RaftCmpPageArgs(RAFT_APP_SHELL_PAGE, JsonObject(emptyMap()))
        host.topPageCheckProvider = {
            val resolved =
                raftResolveNavigationTopPageRoute(
                    wideSplitPaneActive = false,
                    hostTopPage = simulatedHostTopPage,
                    fallbackVisibleRoute = { null },
                )
            RaftNavigationTopPageCheck(
                route = resolved,
                diagnostics = "wideSplitPane=false hostTopPage=${simulatedHostTopPage?.pageName ?: "null"}",
            )
        }
        host.onPerform = { action ->
            if (action is WindowNavigationAction.OpenConversation) {
                val launchPayload =
                    buildStandaloneConversationThreadLaunchPayload(
                        conversation = action.request.conversationIdentity,
                        timeContext = null,
                        anchorMessageId = action.request.anchorMessageId,
                    ) ?: error("expected valid standalone DM launch payload")
                val wirePageDataJson =
                    threadLaunchPageData(launchPayload)
                        .withRaftOpenAnimation(true)
                        .withRaftShellStoreScope(storeScope)
                        .toJsonObject()
                        .toRaftJsonString()
                // Exact roundtrip through the iOS/host JSON bridge (`RaftCmpPageArgs.fromJsonText`).
                simulatedHostTopPage = RaftCmpPageArgs.fromJsonText(THREAD_PAGE, wirePageDataJson)
            }
        }

        // First push (msg1) sees AppShell on top -> logs structured miss diagnostics and pushes DM.
        assertTrue(
            intake.enqueue(
                notificationIntent(
                    channelId = dmId,
                    messageId = "19436486-1307-4539-975c-dbfd98aeec7b",
                    kind = ConversationKind.DirectMessage,
                )
            )
        )
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "first push opens DM")
        assertTrue(
            host.logs.any {
                it.startsWith("window_navigation_top_page_miss source=system_notification covered=false ") &&
                    "targetInstance=dm:$dmId" in it &&
                    "hostTopPage=$RAFT_APP_SHELL_PAGE" in it
            },
            "miss diagnostic must record target and host top page: ${host.logs}",
        )

        // Second push (msg2) after backgrounding sees the real wire-serialized DM payload on top ->
        // deduplicates via already_top_page and focuses msg2 in place without pushing a second page.
        assertTrue(
            intake.enqueue(
                notificationIntent(
                    channelId = dmId,
                    messageId = "3798ef91-a699-4bf7-a009-21173deb0083",
                    kind = ConversationKind.DirectMessage,
                )
            )
        )
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "second push must not push a duplicate DM page")
        assertEquals(
            1,
            host.logs.count { it == "window_navigation_open_skipped reason=already_top_page source=system_notification threadId=$dmId" },
        )
        assertEquals(
            listOf("3798ef91-a699-4bf7-a009-21173deb0083" to "system_notification"),
            host.focusedTopMessages.map { (req, source) -> req.anchorMessageId to source },
        )
    }

    @Test
    fun authoritativeHostStackTopDeduplicatesBackgroundNotificationsAcrossPopsAndReplaces() = intakeTest {
        fun threadPageData(channelId: String, focusedMessageId: String? = null): JsonObject =
            JsonObject(
                mapOf(
                    "instanceId" to JsonPrimitive("channel:$channelId"),
                    "payload" to
                        JsonPrimitive(
                            """{"instanceId":"channel:$channelId","surfaceKind":"channel","threadId":"$channelId","streamChannelId":"$channelId"""" +
                                (focusedMessageId?.let { ""","focusedMessageId":"$it"""" } ?: "") +
                                """}""",
                        ),
                ),
            )

        val stack = RaftPageStack()
        val shell = stack.pages.single()
        val navigator = stack.navigatorFor(shell)
        val paneNavigator = RaftPaneNavigator(platform = navigator, wide = { false }, openInPane = { _, _, _ -> })
        var fallbackVisibleRoute: ThreadRouteIdentity? = null
        var wideSplitPaneActive = false
        host.topPageProvider = {
            raftResolveNavigationTopPageRoute(
                wideSplitPaneActive = wideSplitPaneActive,
                hostTopPage = paneNavigator.topPage(),
                fallbackVisibleRoute = { fallbackVisibleRoute },
            )
        }

        // Open channel-1, then simulate app backgrounding (Compose visibility clears fallback to null).
        stack.open(THREAD_PAGE, threadPageData("channel-1", focusedMessageId = "message-1"), from = shell)
        fallbackVisibleRoute = null

        // Three consecutive notifications for different messages in channel-1 must all be skipped and focused in place.
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-2")))
        advanceUntilIdle()
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-3")))
        advanceUntilIdle()
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-4")))
        advanceUntilIdle()
        assertTrue(host.performed.isEmpty(), "duplicate pushes over top channel-1: ${host.performed}")
        assertEquals(3, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })
        assertEquals(listOf("message-2", "message-3", "message-4"), host.focusedTopMessages.map { it.first.anchorMessageId })

        // Pushing a non-conversation page (ChannelSettings) clears top conversation even if fallback is stale.
        fallbackVisibleRoute = channelRoute(host)
        stack.open("compose_channel_settings", JsonObject(emptyMap()), from = stack.pages.last())
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-5")))
        advanceUntilIdle()
        assertEquals(1, host.performed.size, "non-thread top page must not fall back to stale visibleRoute")

        // Popping ChannelSettings back to channel-1 immediately restores channel-1 without Compose pageDidAppear.
        fallbackVisibleRoute = null
        assertTrue(stack.back())
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-6")))
        advanceUntilIdle()
        assertEquals(1, host.performed.size)
        assertEquals(4, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })
        assertEquals("message-6", host.focusedTopMessages.last().first.anchorMessageId)

        // In-place replacement of a covered page beneath a covering page never clobbers the top page.
        val pendingTask = stack.pages.last()
        stack.open("compose_channel_settings", JsonObject(emptyMap()), from = pendingTask)
        stack.open(
            THREAD_PAGE,
            JsonObject(threadPageData("channel-2") + (RAFT_REPLACE_CURRENT_PAGE to JsonPrimitive(true))),
            from = pendingTask,
        )
        assertNull(
            raftResolveNavigationTopPageRoute(
                wideSplitPaneActive = false,
                hostTopPage = paneNavigator.topPage(),
                fallbackVisibleRoute = { channelRoute(host) },
            )
        )

        // Wide split-pane layout always returns null regardless of host top page.
        assertTrue(stack.back())
        wideSplitPaneActive = true
        assertNull(host.topPageRoute())

        // Popping back to AppShell on phone layout allows notifications for channel-1 to open again.
        wideSplitPaneActive = false
        assertTrue(stack.back())
        assertEquals(RAFT_APP_SHELL_PAGE, paneNavigator.topPage()?.pageName)
        assertTrue(intake.enqueue(notificationIntent(channelId = "channel-1", messageId = "message-7")))
        advanceUntilIdle()
        assertEquals(2, host.performed.size)

        // Direct message (Hands iOS 5e33271a): consecutive background notifications for the top DM skip cleanly.
        val dmId = "dm-f0a32ee2"
        val dmPageData =
            JsonObject(
                mapOf(
                    "instanceId" to JsonPrimitive("dm:$dmId"),
                    "payload" to
                        JsonPrimitive("""{"instanceId":"dm:$dmId","surfaceKind":"dm","threadId":"$dmId","streamChannelId":"$dmId"}"""),
                ),
            )
        stack.open(THREAD_PAGE, dmPageData, from = shell)
        val dmRequest =
            HomeMessageOpenRequest(
                conversationIdentity =
                    ThreadLaunchConversationIdentity(
                        threadId = build.raft.app.model.ThreadId(dmId),
                        channelId = build.raft.app.model.ChannelId(dmId),
                        kind = ConversationKind.DirectMessage,
                    ),
                anchorMessageId = "dm-msg-2",
            )
        assertTrue(raftWindowNavigationTargetIsTopPage(dmRequest, host.topPageRoute()))

        // Unresolved 0-reply ReplyThread on top still matches a notification carrying the newly created streamChannelId.
        val replyPageData =
            JsonObject(
                mapOf(
                    "instanceId" to JsonPrimitive("reply-parent:channel-1:root-1"),
                    "payload" to
                        JsonPrimitive(
                            """{"instanceId":"reply-parent:channel-1:root-1","surfaceKind":"${RaftThreadSurfaceKind.ReplyThread}","parentChannelId":"channel-1","parentMessageId":"root-1","parentSurfaceKind":"${RaftThreadSurfaceKind.Channel}","parentChannelKind":"${RaftThreadSurfaceKind.Channel}"}"""
                        ),
                ),
            )
        stack.open(THREAD_PAGE, replyPageData, from = stack.pages.last())
        val replyNotificationRequest =
            HomeMessageOpenRequest(
                conversationIdentity =
                    buildThreadLaunchConversationIdentity(
                        kind = ConversationKind.Thread,
                        channelId = build.raft.app.model.ChannelId("channel-1"),
                        threadChannelId = build.raft.app.model.ChannelId("stream-99"),
                        parentChannelId = build.raft.app.model.ChannelId("channel-1"),
                        parentMessageId = build.raft.app.model.MessageId("root-1"),
                        parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                        parentChannelKind = RaftThreadSurfaceKind.Channel,
                    ),
                anchorMessageId = "reply-msg-1",
            )
        assertTrue(raftWindowNavigationTargetIsTopPage(replyNotificationRequest, host.topPageRoute()))
    }

    @Test
    fun aLinkWaitsForASessionAndOpensOnceTheShellSaysItIsReady() = intakeTest {
        host.sessionReady = false

        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "android_view")
        advanceUntilIdle()
        assertTrue(host.performed.isEmpty())
        assertTrue(inbox.pending.value != null, "kept while signed out")

        host.sessionReady = true
        intake.wake()
        advanceUntilIdle()
        assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
    }

    @Test
    fun aSwitchAccountLinkWaitsUntilAnotherAccountIsSignedIn() = intakeTest {
        // Switch account: the shell still has the account being signed out of.
        externalInviteInbox.submit("tok-9", "external_invite_switch_account", notForAccountId = "account-a")
        intake.wake()
        advanceUntilIdle()
        assertTrue(host.openedInvites.isEmpty(), "not reopened for the account it isn't for")
        assertEquals("tok-9", externalInviteInbox.pending.value?.token)

        host.accountId = null
        intake.wake()
        advanceUntilIdle()
        assertTrue(host.openedInvites.isEmpty(), "nobody known yet: keep waiting")

        host.accountId = "account-b"
        intake.wake()
        advanceUntilIdle()
        assertEquals(listOf("tok-9"), host.openedInvites.map { it.token })
    }

    @Test
    fun aTaskSurfaceOverTheTopPageClosesAndALinkIntoTheConversationUnderItStillOpensAtItsMessage() = intakeTest {
        // A pending task's page is open over #general (a window dialog, not a page): the visible
        // route is still #general's.
        host.topPage = channelRoute(host)
        val cover = RaftIncomingNavigationSignal()
        host.cover = cover
        val closes = mutableListOf<Int>()
        var open = true
        cover.register {
            closes += host.performed.size
            open.also { open = false }
        }

        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "ios_universal_link")
        advanceUntilIdle()

        val opened = assertIs<WindowNavigationAction.OpenConversation>(host.performed.single(), "not skipped as the top page")
        assertEquals("message-9", opened.request.anchorMessageId)
        assertEquals(listOf(0), closes, "the surface closed before the open")
        assertTrue(host.logs.none { it.startsWith("window_navigation_open_skipped") })

        // Nothing over the page any more: the same open is the top page again.
        assertTrue(intake.enqueue(notificationIntent()))
        advanceUntilIdle()
        assertEquals(1, host.performed.size)
        assertEquals(1, host.logs.count { it.startsWith("window_navigation_open_skipped reason=already_top_page") })

        // An Artifact link closes it too.
        open = true
        artifactInbox.submit(ArtifactLinkTarget("pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11", 3), "android_view")
        advanceUntilIdle()
        assertEquals(1, host.openedArtifacts.size)
        assertFalse(open, "closed before the viewer opened")
    }

    @Test
    fun anOpenWaitsForARunningFirstSendThenClosesThePendingTaskKeepingItsDraft() = intakeTest {
        val cover = RaftIncomingNavigationSignal()
        host.cover = cover
        val flow = TaskOpenSurfaceFlow(newRandomId = { "rid-1" })
        cover.register { flow.closeForIncomingNavigation() }
        val task = pendingTask()
        flow.open(TaskOpenSurface.Pending(task))
        val answer = CompletableDeferred<ThreadApiResult<Unit>>()
        val sending =
            launch {
                flow.send(
                    text = "On it",
                    serverId = SERVER,
                    tasksDataSource = SharedTasksDataSource(ConversationApi(), diagnosticsLogger = {}),
                    sendMessage = { _, _, _ -> answer.await() },
                    currentServerId = { SERVER },
                    fallbackError = "Couldn't send the message",
                )
            }
        advanceUntilIdle()
        assertTrue(flow.sending)

        assertTrue(intake.enqueue(notificationIntent()))
        advanceUntilIdle()
        assertTrue(host.performed.isEmpty(), "the send is not cut off: the open waits")
        assertEquals(task, flow.surface?.task)

        answer.complete(ThreadApiResult.Failure(code = 504))
        advanceUntilIdle()
        sending.join()
        advanceUntilIdle()
        assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
        assertNull(flow.surface, "closed once the send ended")
        assertEquals("On it", flow.draft(SERVER, task.id.value), "the unsent text stays as the draft")
    }

    @Test
    fun coveredShellCrossServerNotificationActivatesHomePoppingStaleServerPagesWithoutRecomposition() = runTest {
        val serverB = "server-b"
        val authServerFlow = MutableStateFlow(SERVER)
        val homeServerFlow = MutableStateFlow<String?>(SERVER)
        val directoriesFlow = MutableStateFlow(mapOf(SERVER to ShellNavigationIntakeFixtures.directory()))
        val homeLoadGate = CompletableDeferred<Unit>()
        val stack = RaftPageStack()
        val shell = stack.pages.single()
        stack.open(
            THREAD_PAGE,
            JsonObject(
                mapOf(
                    "instanceId" to JsonPrimitive("channel:channel-1"),
                    RAFT_SHELL_SERVER_ID to JsonPrimitive(SERVER),
                    "payload" to JsonPrimitive("""{"instanceId":"channel:channel-1","surfaceKind":"channel","streamChannelId":"channel-1"}"""),
                )
            ),
            from = shell,
        )
        assertEquals(2, stack.pages.size, "shell is covered by Server A ThreadPage")

        host.readinessProvider = {
            val activeServer = authServerFlow.value
            val loadedHomeServer = homeServerFlow.value
            WindowNavigationReadiness(
                knownServerIds = setOf(SERVER, serverB),
                canonicalServerId = activeServer,
                homeSnapshotServerId = loadedHomeServer,
                homeSessionServerId = loadedHomeServer,
                conversationDirectory = directoriesFlow.value[activeServer] ?: SharedConversationDirectoryState(),
            )
        }
        host.liveUpdatesObserver = { wake ->
            coroutineScope {
                launch { authServerFlow.collect { wake() } }
                launch { homeServerFlow.collect { wake() } }
                launch { directoriesFlow.collect { wake() } }
            }
        }
        host.topPageProvider = {
            raftResolveNavigationTopPageRoute(
                wideSplitPaneActive = false,
                hostTopPage = stack.navigatorFor(shell).topPage(),
                fallbackVisibleRoute = { null },
            )
        }
        host.onPerform = { action ->
            when (action) {
                is WindowNavigationAction.ActivateServer -> {
                    // Mimics authDataSource.selectServer + ServerReady + resetAppShellSessionState while covered.
                    authServerFlow.value = action.intent.serverId
                    homeServerFlow.value = null
                }
                is WindowNavigationAction.EnsureHome -> {
                    launch {
                        homeLoadGate.await()
                        directoriesFlow.value =
                            directoriesFlow.value +
                                (
                                    serverB to
                                        listOf(
                                            SharedConversationDirectoryProjection(
                                                serverId = serverB,
                                                canonicalChannelId = "channel-b",
                                                aliases = setOf("channel-b"),
                                                conversationKind = ConversationKind.Channel,
                                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                                channelKind = RaftThreadSurfaceKind.Channel,
                                                title = "Server B General",
                                            )
                                        ).toSharedConversationDirectoryState()
                                )
                        homeServerFlow.value = serverB
                    }
                }
                is WindowNavigationAction.OpenConversation -> {
                    val clearToShellRoot =
                        appShellShouldClearToShellRoot(
                            switchedServer = action.switchedServer,
                            targetServerId = action.intent.serverId,
                            hostTopPage = stack.navigatorFor(shell).topPage(),
                        )
                    assertTrue(clearToShellRoot, "cross-server open must clear stale Server A pages")
                    val id = action.request.conversationIdentity.threadId.value
                    stack.open(
                        THREAD_PAGE,
                        JsonObject(
                            mapOf(
                                "instanceId" to JsonPrimitive("channel:$id"),
                                RAFT_SHELL_SERVER_ID to JsonPrimitive(action.intent.serverId),
                                RAFT_CLEAR_TO_SHELL_ROOT to JsonPrimitive(clearToShellRoot),
                                "payload" to JsonPrimitive("""{"instanceId":"channel:$id","surfaceKind":"channel","streamChannelId":"$id"}"""),
                            )
                        ),
                        from = shell,
                    )
                }
                is WindowNavigationAction.Reject -> Unit
            }
        }

        val running = launch { intake.run(host) }
        advanceUntilIdle()

        // Cross-server notification arrives while AppShell is covered (ZERO recompositions, ZERO manual wake()).
        assertTrue(
            intake.enqueue(
                WindowNavigationIntent(
                    serverId = serverB,
                    source = "system_notification",
                    sourceIdentity =
                        ConversationOpenSourceMessageIdentity(
                            source = ConversationOpenSource.Notification,
                            messageId = "msg-b-1",
                            channelId = "channel-b",
                            threadChannelId = "channel-b",
                            conversationKind = ConversationKind.Channel,
                        ),
                )
            )
        )
        advanceUntilIdle()
        assertEquals(2, host.performed.size, "ActivateServer + EnsureHome ran while covered")
        assertIs<WindowNavigationAction.ActivateServer>(host.performed[0])
        assertIs<WindowNavigationAction.EnsureHome>(host.performed[1])

        // Async Home load finishes for Server B -> live flows wake intake automatically and open ThreadB!
        homeLoadGate.complete(Unit)
        advanceUntilIdle()

        val opened = assertIs<WindowNavigationAction.OpenConversation>(host.performed[2])
        assertTrue(opened.switchedServer)
        assertEquals("channel-b", opened.request.conversationIdentity.channelId?.value)
        assertEquals(2, stack.pages.size, "stale Server A page must be popped leaving [AppShell, ThreadB]")
        assertTrue(stack.pages.first() === shell, "live AppShell instance preserved")
        assertEquals(
            serverB,
            (stack.pages.last().key.pageData[RAFT_SHELL_SERVER_ID] as JsonPrimitive).content,
            "opened page must carry Server B's live scope",
        )
        running.cancel()
    }

    @Test
    fun coveredShellSameServerNotificationWakesWhenConversationAppearsInLiveDirectoryAfterCover() = runTest {
        val directoryFlow = MutableStateFlow(ShellNavigationIntakeFixtures.directory())
        host.readinessProvider = {
            WindowNavigationReadiness(
                knownServerIds = setOf(SERVER),
                canonicalServerId = SERVER,
                homeSnapshotServerId = SERVER,
                homeSessionServerId = SERVER,
                conversationDirectory = directoryFlow.value,
            )
        }
        host.liveUpdatesObserver = { wake ->
            directoryFlow.collect { wake() }
        }

        val running = launch { intake.run(host) }
        advanceUntilIdle()

        // Notification arrives for a reply thread whose directory row has not synced yet.
        assertTrue(
            intake.enqueue(
                WindowNavigationIntent(
                    serverId = SERVER,
                    source = "system_notification",
                    sourceIdentity =
                        ConversationOpenSourceMessageIdentity(
                            source = ConversationOpenSource.Notification,
                            messageId = "reply-msg-1",
                            channelId = "reply-stream-new",
                            threadChannelId = "reply-stream-new",
                            conversationKind = ConversationKind.Thread,
                        ),
                )
            )
        )
        advanceUntilIdle()
        assertTrue(host.performed.isEmpty(), "stays pending until live directory emits reply row")

        // Live directory emits the reply thread row while shell stays covered (no recomposition, no manual wake).
        directoryFlow.value =
            ShellNavigationIntakeFixtures.directoryWith(
                SharedConversationDirectoryProjection(
                    serverId = SERVER,
                    canonicalChannelId = "reply-stream-new",
                    aliases = setOf("reply-stream-new"),
                    conversationKind = ConversationKind.Thread,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    channelKind = RaftThreadSurfaceKind.ReplyThread,
                    title = "Thread reply",
                    parentChannelId = "channel-1",
                    parentMessageId = "root-msg-1",
                )
            )
        advanceUntilIdle()

        val opened = assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
        assertFalse(opened.switchedServer)
        assertEquals("reply-msg-1", opened.request.anchorMessageId)
        running.cancel()
    }

    @Test
    fun coveredShellHandlesActivityAndAppNotificationTargetsAfterSessionReady() = runTest {
        val readyFlow = MutableStateFlow(false)
        val stack = RaftPageStack()
        val shell = stack.pages.single()
        stack.open(THREAD_PAGE, JsonObject(mapOf(RAFT_SHELL_SERVER_ID to JsonPrimitive(SERVER))), from = shell)

        host.liveUpdatesObserver = { wake -> readyFlow.collect { wake() } }
        host.onOpenActivityTarget = { serverId ->
            if (!readyFlow.value) {
                false
            } else {
                stack.open(RAFT_APP_SHELL_PAGE, JsonObject(mapOf(RAFT_CLEAR_TO_SHELL_ROOT to JsonPrimitive(true))), from = shell)
                true
            }
        }
        host.onOpenAppTarget = { serverId, appId ->
            if (!readyFlow.value) {
                false
            } else {
                stack.open(
                    "compose_settings_web_view",
                    JsonObject(
                        mapOf(
                            RAFT_SHELL_SERVER_ID to JsonPrimitive(serverId),
                            RAFT_CLEAR_TO_SHELL_ROOT to JsonPrimitive(true),
                            "installedAppId" to JsonPrimitive(appId),
                        )
                    ),
                    from = shell,
                )
                true
            }
        }

        val running = launch { intake.run(host) }
        advanceUntilIdle()

        // Enqueue while session not ready yet -> waits until live auth flow emits ready.
        intake.enqueueActivityTarget("server-b")
        advanceUntilIdle()
        assertTrue(host.openedActivityServers.isEmpty())
        assertEquals(2, stack.pages.size)

        readyFlow.value = true
        advanceUntilIdle()
        assertEquals(listOf("server-b"), host.openedActivityServers)
        assertEquals(1, stack.pages.size, "Activity notification must pop covering pages back to live AppShell")
        assertTrue(stack.pages.single() === shell)

        // App notification while covered by a Server A page clears stale pages and opens Marketplace App detail.
        stack.open(THREAD_PAGE, JsonObject(mapOf(RAFT_SHELL_SERVER_ID to JsonPrimitive(SERVER))), from = shell)
        intake.enqueueAppTarget("server-b", "app-42")
        advanceUntilIdle()
        assertEquals(listOf("server-b" to "app-42"), host.openedAppTargets)
        assertEquals(2, stack.pages.size)
        assertEquals("compose_settings_web_view", stack.pages.last().args.pageName)
        assertEquals("server-b", (stack.pages.last().key.pageData[RAFT_SHELL_SERVER_ID] as JsonPrimitive).content)
        running.cancel()
    }

    @Test
    fun threadPageForegroundBannerRoutesCrossServerThroughCoordinatorAndFocusesSameConversationInPlace() = runTest {
        val serverB = "server-b"
        val channelAIdentity =
            ThreadLaunchConversationIdentity(
                threadId = ThreadId("channel-1"),
                channelId = ChannelId("channel-1"),
                kind = ConversationKind.Channel,
            )
        val crossServerSource =
            ConversationOpenSourceMessageIdentity(
                source = ConversationOpenSource.ForegroundBanner,
                messageId = "msg-b-9",
                channelId = "channel-b",
                threadChannelId = "channel-b",
                conversationKind = ConversationKind.Channel,
            )
        val crossServerBanner =
            RaftForegroundMessageBanner(
                id = "banner-cross-1",
                serverId = serverB,
                focusedMessageId = "msg-b-9",
                conversation =
                    ThreadLaunchConversationIdentity(
                        threadId = ThreadId("channel-b"),
                        channelId = ChannelId("channel-b"),
                        kind = ConversationKind.Channel,
                    ),
                openRequest = HomeMessageOpenRequest(channelAIdentity, anchorMessageId = "msg-b-9"),
                title = "#general · Server B",
                context = "Server B",
                threadContext = null,
                body = "hello",
                iconKind = RaftForegroundMessageBannerIconKind.Channel,
                iconName = null,
                senderMemberId = null,
                avatarWireValue = null,
                avatarLabel = "A",
                crossServerSource = crossServerSource,
            )

        // 1. Cross-server banner inside ThreadPage resolves to CrossServerNavigation and wakes intake via coordinator.stateVersion.
        val crossAction =
            assertIs<ThreadForegroundBannerClickAction.CrossServerNavigation>(
                resolveThreadForegroundBannerClickAction(
                    target = crossServerBanner,
                    currentServerId = SERVER,
                    currentRouteIdentity = channelAIdentity.resolveThreadRouteIdentity(),
                )
            )
        assertEquals(serverB, crossAction.intent.serverId)
        assertEquals("foreground_banner", crossAction.intent.source)
        assertEquals("banner-cross-1", crossAction.intent.launchId)

        val activeServerFlow = MutableStateFlow(SERVER)
        host.readinessProvider = {
            val active = activeServerFlow.value
            WindowNavigationReadiness(
                knownServerIds = setOf(SERVER, serverB),
                canonicalServerId = active,
                homeSnapshotServerId = active,
                homeSessionServerId = active,
                conversationDirectory =
                    listOf(
                        SharedConversationDirectoryProjection(
                            serverId = active,
                            canonicalChannelId = if (active == serverB) "channel-b" else "channel-1",
                            aliases = setOf(if (active == serverB) "channel-b" else "channel-1"),
                            conversationKind = ConversationKind.Channel,
                            surfaceKind = RaftThreadSurfaceKind.Channel,
                            channelKind = RaftThreadSurfaceKind.Channel,
                            title = "General",
                        )
                    ).toSharedConversationDirectoryState(),
            )
        }
        host.liveUpdatesObserver = { wake -> activeServerFlow.collect { wake() } }
        host.onPerform = { action ->
            if (action is WindowNavigationAction.ActivateServer) {
                activeServerFlow.value = action.intent.serverId
            }
        }
        val running = launch { intake.run(host) }
        advanceUntilIdle()

        // ThreadPage enqueues directly onto coordinator without a reference to intake -> stateVersion wakes intake!
        assertTrue(coordinator.enqueue(crossAction.intent))
        advanceUntilIdle()
        assertIs<WindowNavigationAction.ActivateServer>(host.performed[0])
        val opened = assertIs<WindowNavigationAction.OpenConversation>(host.performed[1])
        assertTrue(opened.switchedServer)
        assertEquals("channel-b", opened.request.conversationIdentity.channelId?.value)
        assertEquals("msg-b-9", opened.request.anchorMessageId)
        running.cancel()

        // 2. Same-server banner targeting the conversation already on top focuses in place instead of pushing a duplicate.
        val sameConvBanner =
            crossServerBanner.copy(
                id = "banner-same-1",
                serverId = SERVER,
                focusedMessageId = "msg-a-42",
                conversation = channelAIdentity,
                openRequest = HomeMessageOpenRequest(channelAIdentity, anchorMessageId = "msg-a-42"),
                crossServerSource = null,
            )
        val focusAction =
            assertIs<ThreadForegroundBannerClickAction.FocusCurrentConversation>(
                resolveThreadForegroundBannerClickAction(
                    target = sameConvBanner,
                    currentServerId = SERVER,
                    currentRouteIdentity = channelAIdentity.resolveThreadRouteIdentity(),
                )
            )
        assertEquals("msg-a-42", focusAction.messageId)

        // 3. Same-server banner targeting a different conversation opens that conversation normally.
        val otherChannel =
            ThreadLaunchConversationIdentity(
                threadId = ThreadId("channel-2"),
                channelId = ChannelId("channel-2"),
                kind = ConversationKind.Channel,
            )
        val otherConvBanner =
            sameConvBanner.copy(
                id = "banner-other-1",
                conversation = otherChannel,
                openRequest = HomeMessageOpenRequest(otherChannel, anchorMessageId = "msg-2-1"),
            )
        val openAction =
            assertIs<ThreadForegroundBannerClickAction.OpenConversation>(
                resolveThreadForegroundBannerClickAction(
                    target = otherConvBanner,
                    currentServerId = SERVER,
                    currentRouteIdentity = channelAIdentity.resolveThreadRouteIdentity(),
                )
            )
        assertEquals("channel-2", openAction.request.conversationIdentity.channelId?.value)
        assertEquals("msg-2-1", openAction.anchorMessageId)
    }

    @Test
    fun liveNavigationHomeStartGateAndClearToShellRootDecisions() {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "user-1", email = "a@raft.build", displayName = "Artin"),
                accessToken = "tok",
                refreshToken = "ref",
                selectedServerId = "server-b",
                selectedServerSlug = "b",
                servers =
                    listOf(
                        StoredAuthServer(id = "server-a", name = "A", slug = "a"),
                        StoredAuthServer(id = "server-b", name = "B", slug = "b"),
                    ),
            )
        val ready = SharedAuthGateState.Ready(session, phase = SharedAuthReadyPhase.Confirmed)
        val pendingRestore = SharedAuthGateState.Ready(session, phase = SharedAuthReadyPhase.CachedRestorePending)

        // CachedRestorePending and non-Ready gates never allow authoritative home start.
        assertFalse(
            appShellLiveNavigationHomeStartAllowed(
                authGateState = pendingRestore,
                liveServerId = "server-a",
                composedServerId = "server-a",
                composedSetupAdmissionAllowsHome = true,
                composedSetupAdmissionBlocksHome = false,
                serverPreviouslyAdmitted = true,
                shellPageVisible = false,
            )
        )
        assertFalse(
            appShellLiveNavigationHomeStartAllowed(
                authGateState = SharedAuthGateState.AuthRequired,
                liveServerId = "server-a",
                composedServerId = "server-a",
                composedSetupAdmissionAllowsHome = true,
                composedSetupAdmissionBlocksHome = false,
                serverPreviouslyAdmitted = true,
                shellPageVisible = false,
            )
        )
        // Visible shell enforces composed setup admission when server has not been admitted yet.
        assertFalse(
            appShellLiveNavigationHomeStartAllowed(
                authGateState = ready,
                liveServerId = "server-b",
                composedServerId = "server-b",
                composedSetupAdmissionAllowsHome = false,
                composedSetupAdmissionBlocksHome = false,
                serverPreviouslyAdmitted = false,
                shellPageVisible = true,
            )
        )
        // Covered shell allows confirmed server switch to an unvisited Server B without waiting for recomposition.
        assertTrue(
            appShellLiveNavigationHomeStartAllowed(
                authGateState = ready,
                liveServerId = "server-b",
                composedServerId = "server-a",
                composedSetupAdmissionAllowsHome = false,
                composedSetupAdmissionBlocksHome = false,
                serverPreviouslyAdmitted = false,
                shellPageVisible = false,
            )
        )
        // Explicit setup block still blocks even when covered.
        assertFalse(
            appShellLiveNavigationHomeStartAllowed(
                authGateState = ready,
                liveServerId = "server-a",
                composedServerId = "server-a",
                composedSetupAdmissionAllowsHome = false,
                composedSetupAdmissionBlocksHome = true,
                serverPreviouslyAdmitted = false,
                shellPageVisible = false,
            )
        )

        // Clear-to-shell-root triggers on switchedServer or mismatched top page server id, never on same server.
        val topServerA =
            RaftCmpPageArgs(THREAD_PAGE, JsonObject(mapOf(RAFT_SHELL_SERVER_ID to JsonPrimitive("server-a"))))
        val topShell = RaftCmpPageArgs(RAFT_APP_SHELL_PAGE, JsonObject(emptyMap()))
        assertTrue(appShellShouldClearToShellRoot(switchedServer = true, targetServerId = "server-b", hostTopPage = topShell))
        assertTrue(appShellShouldClearToShellRoot(switchedServer = false, targetServerId = "server-b", hostTopPage = topServerA))
        assertFalse(appShellShouldClearToShellRoot(switchedServer = false, targetServerId = "server-a", hostTopPage = topServerA))
        assertFalse(appShellShouldClearToShellRoot(switchedServer = false, targetServerId = "server-b", hostTopPage = topShell))
    }

    /**
     * Jony, iOS 1.43.0: the recap's "Add computer" switched to a server still in setup, then its
     * "Create agent" logged `raft_link_tap route=setup_dialog id=3` and nothing more. After the switch
     * the message-link gate (setup admission of the new server, the covered shell's frozen
     * composition) stayed false and the take returned silently. A setup-dialog link needs only a
     * signed-in session, and a wait is logged.
     */
    @Test
    fun aSetupDialogLinkAfterALinkSwitchedToAServerInSetupIsStillTaken() = runTest {
        val setupDialogInbox = RaftSetupDialogLinkInbox(nowEpochMillis = { 1_000L })
        val serverPickerInbox = RaftServerPickerLinkInbox(nowEpochMillis = { 1_000L })
        val intake = RaftShellNavigationIntake(
            coordinator = coordinator,
            inbox = inbox,
            setupDialogInbox = setupDialogInbox,
            serverPickerInbox = serverPickerInbox,
        )
        // The first link switches to the new server: its setup blocks Home from then on; the
        // signed-in session stays.
        host.pageSessionReady = true
        host.onOpenSetupDialog = { host.sessionReady = false }
        val running = launch { intake.run(host) }
        advanceUntilIdle()

        setupDialogInbox.submit(RaftSetupDialogLink("new-server", RaftSetupDialog.AddComputer), "message_link_tap")
        advanceUntilIdle()
        assertEquals(listOf(RaftSetupDialog.AddComputer), host.openedSetupDialogLinks.map { it.link.dialog })
        assertFalse(host.messageLinkSessionReady())

        setupDialogInbox.submit(RaftSetupDialogLink("new-server", RaftSetupDialog.CreateAgent), "message_link_tap")
        advanceUntilIdle()
        assertNull(setupDialogInbox.pending.value, "the second link was taken")
        assertEquals(
            listOf(RaftSetupDialog.AddComputer, RaftSetupDialog.CreateAgent),
            host.openedSetupDialogLinks.map { it.link.dialog },
        )
        assertTrue(host.logs.contains("setup_dialog_link_take id=2 source=message_link_tap"))

        // `/servers` (the recap's "Create server") is not held by the new server's setup either.
        serverPickerInbox.submit("message_link_tap")
        advanceUntilIdle()
        assertEquals(1, host.openedServerPickerLinks.size)

        // A message link still waits for Home, says so once, and opens once the session is ready.
        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "ios_universal_link")
        advanceUntilIdle()
        repeat(3) {
            intake.wake()
            advanceUntilIdle()
        }
        assertTrue(host.performed.isEmpty())
        assertEquals(1, host.logs.count { it == "message_link_take_skipped id=1 reason=session_not_ready" })
        host.sessionReady = true
        intake.wake()
        advanceUntilIdle()
        assertNull(inbox.pending.value)
        assertIs<WindowNavigationAction.OpenConversation>(host.performed.single())
        running.cancel()
    }

    /**
     * Jony, iOS 1.43.0 (main ab390a5e): "Add computer" from the recap switched to a server with no
     * computers; "Create agent" from the next recap logged `raft_link_tap route=setup_dialog id=2`
     * and no take, no `_take_skipped`. The switch made the shell's setup admission block Home, and
     * `RaftAppShellReadyContent` returns at that gate before the effect that runs the intake with
     * the Home host: no intake ran at all. The shell now runs it with the setup-blocked host there,
     * which takes the setup-dialog link and leaves everything that needs Home for the Home host.
     */
    @Test
    fun aSetupDialogLinkIsTakenWhileTheSwitchedToServersSetupBlocksHome() = runTest {
        val setupDialogInbox = RaftSetupDialogLinkInbox(nowEpochMillis = { 1_000L })
        val serverPickerInbox = RaftServerPickerLinkInbox(nowEpochMillis = { 1_000L })
        val intake = RaftShellNavigationIntake(
            coordinator = coordinator,
            inbox = inbox,
            setupDialogInbox = setupDialogInbox,
            serverPickerInbox = serverPickerInbox,
        )
        var setupBlocksHome = false
        val blockedLogs = mutableListOf<String>()
        fun state(step: Int) = "step $step host=${host.logs} blocked=$blockedLogs performed=${host.performed}"
        host.onOpenSetupDialog = {
            setupBlocksHome = true
            host.sessionReady = false
        }
        host.pageSessionReady = true
        var homeRun = launch { intake.run(host) }
        advanceUntilIdle()

        // 1. "Add computer": taken by the Home host, switches to the server in setup.
        setupDialogInbox.submit(RaftSetupDialogLink("new-server", RaftSetupDialog.AddComputer), "message_link_tap")
        advanceUntilIdle()
        assertEquals(listOf(RaftSetupDialog.AddComputer), host.openedSetupDialogLinks.map { it.link.dialog }, state(1))
        assertTrue(setupBlocksHome, state(2))

        // The shell recomposes into the setup gate: the Home host's effect leaves the composition.
        homeRun.cancel()
        advanceUntilIdle()
        assertTrue(host.logs.contains("navigation_intake_run_stop shell=shell:default mode=home"), state(3))

        // Without an intake (before the fix) the second link stays pending, unlogged.
        setupDialogInbox.submit(RaftSetupDialogLink("new-server", RaftSetupDialog.CreateAgent), "message_link_tap")
        advanceUntilIdle()
        assertEquals(2L, setupDialogInbox.pending.value?.id, state(4))
        assertTrue(host.logs.none { it.startsWith("setup_dialog_link_take") && it.contains("id=2") }, state(5))

        // Meanwhile a message link and a notification's Activity target arrive: they need Home.
        inbox.submit(RaftMessageLink("acme", ConversationKind.Channel, "channel-1", messageId = "message-9"), "ios_universal_link")
        intake.enqueueActivityTarget(SERVER)

        // 2. The setup gate's effect runs the intake with the setup-blocked host.
        val blockedOpened = mutableListOf<RaftPendingSetupDialogLink>()
        val blockedPickers = mutableListOf<RaftPendingServerPickerLink>()
        var signedIn = true
        val blockedHost = RaftSetupBlockedShellNavigationIntakeHost(
            signedIn = { signedIn },
            openSetupDialog = { blockedOpened += it },
            openServerPicker = { blockedPickers += it },
            closeCover = { false },
            switchToServer = { "same_server" },
            shellId = "shell:default",
            observeLive = {},
            logger = { blockedLogs += it },
        )
        val blockedRun = launch { intake.run(blockedHost) }
        advanceUntilIdle()
        assertEquals(listOf(RaftSetupDialog.CreateAgent), blockedOpened.map { it.link.dialog }, state(6))
        assertNull(setupDialogInbox.pending.value, "the second link was taken")
        assertTrue(blockedLogs.contains("navigation_intake_run_start shell=shell:default mode=setup_blocked"), state(7))
        assertTrue(blockedLogs.contains("setup_dialog_link_take id=2 source=message_link_tap"), state(9))

        // `/servers` is taken there too; a link submitted while signed out waits and is logged once.
        serverPickerInbox.submit("message_link_tap")
        advanceUntilIdle()
        assertEquals(1, blockedPickers.size, state(10))
        signedIn = false
        setupDialogInbox.submit(RaftSetupDialogLink("new-server", RaftSetupDialog.AddComputer), "message_link_tap")
        advanceUntilIdle()
        intake.wake()
        advanceUntilIdle()
        assertEquals(1, blockedLogs.count { it == "setup_dialog_link_take_skipped id=3 reason=session_not_ready" }, state(11))
        signedIn = true
        intake.wake()
        advanceUntilIdle()
        assertEquals(2, blockedOpened.size, state(12))

        // The message link and the Activity target were neither taken nor dropped.
        assertEquals(1L, inbox.pending.value?.id, state(13))
        assertTrue(blockedLogs.contains("message_link_take_skipped id=1 reason=session_not_ready"), state(14))
        assertTrue(host.openedActivityServers.isEmpty(), state(15))

        // 3. The server's first computer lets Home show: the Home host takes over and opens them.
        blockedRun.cancel()
        advanceUntilIdle()
        assertTrue(blockedLogs.contains("navigation_intake_run_stop shell=shell:default mode=setup_blocked"), state(16))
        host.sessionReady = true
        homeRun = launch { intake.run(host) }
        advanceUntilIdle()
        assertNull(inbox.pending.value, state(17))
        assertIs<WindowNavigationAction.OpenConversation>(host.performed.single(), state(18))
        assertEquals(listOf(SERVER), host.openedActivityServers, state(19))
        assertEquals(1, host.openedSetupDialogLinks.size, "the Home host did not reopen what the setup host opened")
        homeRun.cancel()
    }

    /**
     * The recap's agent-DM buttons ("Say hi") name another server whose Home is fine while the
     * current server's setup blocks Home: the setup-blocked host switches there once (it does not
     * take the link), and that server's Home host takes and opens it. Into a server whose setup
     * blocks Home too, the link keeps waiting.
     */
    @Test
    fun anAgentDmLinkIntoAnotherServerSwitchesThereFromTheSetupBlockedShell() = runTest {
        val agentDmInbox = RaftAgentDmLinkInbox(nowEpochMillis = { 1_000L })
        val intake = RaftShellNavigationIntake(coordinator = coordinator, inbox = inbox, agentDmInbox = agentDmInbox)
        val blockedLogs = mutableListOf<String>()
        val switches = mutableListOf<String>()
        var switchResult = "switched"
        val blockedHost = RaftSetupBlockedShellNavigationIntakeHost(
            signedIn = { true },
            openSetupDialog = {},
            openServerPicker = {},
            closeCover = { false },
            switchToServer = { slug ->
                switches += slug
                switchResult
            },
            shellId = "shell:default",
            observeLive = {},
            logger = { blockedLogs += it },
        )
        val blockedRun = launch { intake.run(blockedHost) }
        advanceUntilIdle()

        agentDmInbox.submit(RaftAgentDmLink("mobile-bench-large-v1", "agent-7"), "message_link_tap")
        advanceUntilIdle()
        repeat(3) {
            intake.wake()
            advanceUntilIdle()
        }
        val state = "logs=$blockedLogs switches=$switches"
        assertEquals(listOf("mobile-bench-large-v1"), switches, "asked once: $state")
        assertTrue(blockedLogs.contains("agent_dm_link_server_switch id=1 result=switched mode=setup_blocked"), state)
        assertTrue(blockedLogs.contains("agent_dm_link_take_skipped id=1 reason=session_not_ready"), state)
        assertEquals(1L, agentDmInbox.pending.value?.id, "the setup-blocked host never takes it: $state")

        // The switched-to server's Home mounts: the Home host takes over and opens the link.
        blockedRun.cancel()
        advanceUntilIdle()
        val homeRun = launch { intake.run(host) }
        advanceUntilIdle()
        assertNull(agentDmInbox.pending.value, "logs=${host.logs}")
        assertEquals("agent-7", host.openedAgentDmLinks.single().link.agentId)
        homeRun.cancel()
        advanceUntilIdle()

        // A link into a server whose setup blocks Home too: it switches (or is already there) and waits.
        switchResult = "same_server"
        val blockedAgain = launch { intake.run(blockedHost) }
        advanceUntilIdle()
        agentDmInbox.submit(RaftAgentDmLink("blocked-server", "agent-8"), "message_link_tap")
        advanceUntilIdle()
        intake.wake()
        advanceUntilIdle()
        assertEquals(listOf("mobile-bench-large-v1", "blocked-server"), switches, "logs=$blockedLogs")
        assertEquals(2L, agentDmInbox.pending.value?.id, "logs=$blockedLogs")
        assertEquals(1, host.openedAgentDmLinks.size)
        blockedAgain.cancel()
    }

    @Test
    fun aSetupDialogLinkSubmittedWhileSignedOutIsLoggedOnceAndTakenOnceReady() = runTest {
        val setupDialogInbox = RaftSetupDialogLinkInbox(nowEpochMillis = { 1_000L })
        val intake = RaftShellNavigationIntake(coordinator = coordinator, inbox = inbox, setupDialogInbox = setupDialogInbox)
        host.sessionReady = false
        val running = launch { intake.run(host) }
        advanceUntilIdle()

        setupDialogInbox.submit(RaftSetupDialogLink("acme", RaftSetupDialog.CreateAgent), "message_link_tap")
        advanceUntilIdle()
        repeat(3) {
            intake.wake()
            advanceUntilIdle()
        }
        assertTrue(host.openedSetupDialogLinks.isEmpty())
        assertEquals(1, host.logs.count { it == "setup_dialog_link_take_skipped id=1 reason=session_not_ready" })

        host.sessionReady = true
        intake.wake()
        advanceUntilIdle()
        assertNull(setupDialogInbox.pending.value)
        assertEquals(1, host.openedSetupDialogLinks.size)
        intake.wake()
        advanceUntilIdle()
        assertEquals(1, host.openedSetupDialogLinks.size)
        running.cancel()
    }

    @Test
    fun aPageLinkNeedsASignedInSessionThatIsNotACachedRestore() {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "user-1", email = "a@raft.build", displayName = "Artin"),
                accessToken = "tok",
                refreshToken = "ref",
                selectedServerId = "server-b",
                selectedServerSlug = "b",
                servers = listOf(StoredAuthServer(id = "server-b", name = "B", slug = "b")),
            )
        assertFalse(appShellLivePageLinkSessionReady(SharedAuthGateState.AuthRequired))
        assertFalse(
            appShellLivePageLinkSessionReady(SharedAuthGateState.Ready(session, phase = SharedAuthReadyPhase.CachedRestorePending))
        )
        assertTrue(appShellLivePageLinkSessionReady(SharedAuthGateState.Ready(session, phase = SharedAuthReadyPhase.Confirmed)))
    }

    /** [body] with the intake running (a foreground child, so advanceUntilIdle runs it), stopped after. */
    private fun intakeTest(body: suspend TestScope.() -> Unit) = runTest {
        val running = launch { intake.run(host) }
        advanceUntilIdle()
        body()
        running.cancel()
    }

    /** POST /tasks/:id/conversation creates the conversation. */
    private class ConversationApi : RaftTasksApi {
        override suspend fun serverTasks(serverId: ServerId, priority: build.raft.app.data.DataRequestPriority): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        override suspend fun openTaskConversation(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
            HomeNetworkResponse(200, """{"conversationChannelId":"conv-local","canonicalConversationChannelId":"conv-1","created":true}""")
    }
}

/** The app shell as [RaftShellNavigationIntake] sees it, recording what it opens. */
internal class FakeShellNavigationIntakeHost : RaftShellNavigationIntakeHost {
    var sessionReady = true
    var topPage: ThreadRouteIdentity? = null
    /** Live top-page provider (defaults to [topPage]); lets tests wire an authoritative host stack. */
    var topPageProvider: () -> ThreadRouteIdentity? = { topPage }
    var topPageCheckProvider: (() -> RaftNavigationTopPageCheck)? = null
    /** The window's task surfaces; null: none registered. */
    var cover: RaftIncomingNavigationSignal? = null
    val performed = mutableListOf<WindowNavigationAction>()
    val focusedTopMessages = mutableListOf<Pair<HomeMessageOpenRequest, String>>()
    val openedArtifacts = mutableListOf<RaftPendingArtifactLink>()
    val openedInvites = mutableListOf<RaftPendingExternalInviteLink>()
    val openedDataExports = mutableListOf<RaftPendingDataExportLink>()
    val openedAgentDmLinks = mutableListOf<RaftPendingAgentDmLink>()
    val openedSetupDialogLinks = mutableListOf<RaftPendingSetupDialogLink>()
    val openedServerPickerLinks = mutableListOf<RaftPendingServerPickerLink>()
    val openedDownloadCenters = mutableListOf<RaftPendingDownloadCenterLaunch>()
    val openedActivityServers = mutableListOf<String>()
    val openedAppTargets = mutableListOf<Pair<String, String>>()
    var directory: SharedConversationDirectoryState = ShellNavigationIntakeFixtures.directory()
    var readinessProvider: (() -> WindowNavigationReadiness?)? = null
    var liveUpdatesObserver: (suspend (() -> Unit) -> Unit)? = null
    var onOpenActivityTarget: (suspend (String) -> Boolean)? = null
    var onOpenAppTarget: (suspend (String, String) -> Boolean)? = null
    var accountId: String? = "account-a"
    var shellId: String? = "shell:default"
    val logs = mutableListOf<String>()
    /** Runs after each [perform] is recorded (a UI test shows the opened page). */
    var onPerform: (WindowNavigationAction) -> Unit = {}

    /** [pageLinkSessionReady]; null: the same as [sessionReady]. */
    var pageSessionReady: Boolean? = null
    /** Runs when a setup-dialog link opens (a test switches servers there). */
    var onOpenSetupDialog: () -> Unit = {}

    override fun messageLinkSessionReady(): Boolean = sessionReady

    override fun pageLinkSessionReady(): Boolean = pageSessionReady ?: sessionReady

    override suspend fun resolveMessageLink(taken: RaftPendingMessageLink): WindowNavigationIntent =
        WindowNavigationIntent(
            serverId = SERVER,
            sourceIdentity =
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.Notification,
                    messageId = taken.link.messageId,
                    channelId = taken.link.channelId,
                    threadChannelId = taken.link.channelId,
                    conversationKind = ConversationKind.Channel,
                ),
            source = MessageLinkNavigationSource,
            launchId = "message-link-${taken.id}",
        )

    override fun openArtifactLink(taken: RaftPendingArtifactLink) {
        openedArtifacts += taken
    }

    override fun openExternalInviteLink(taken: RaftPendingExternalInviteLink) {
        openedInvites += taken
    }

    override suspend fun openDataExportLink(taken: RaftPendingDataExportLink) {
        openedDataExports += taken
    }

    override suspend fun openAgentDmLink(taken: RaftPendingAgentDmLink) {
        openedAgentDmLinks += taken
    }

    override fun openServerPickerLink(taken: RaftPendingServerPickerLink) {
        openedServerPickerLinks += taken
    }

    override suspend fun openSetupDialogLink(taken: RaftPendingSetupDialogLink) {
        openedSetupDialogLinks += taken
        onOpenSetupDialog()
    }

    override fun openDownloadCenter(taken: RaftPendingDownloadCenterLaunch) {
        openedDownloadCenters += taken
    }

    override fun currentAccountId(): String? = accountId

    override fun shellInstanceId(): String? = shellId

    override fun readiness(): WindowNavigationReadiness? =
        readinessProvider?.invoke()
            ?: WindowNavigationReadiness(
                knownServerIds = setOf(SERVER),
                canonicalServerId = SERVER,
                homeSnapshotServerId = SERVER,
                homeSessionServerId = SERVER,
                conversationDirectory = directory,
            )

    override fun topPageRoute(): ThreadRouteIdentity? = topPageCheckProvider?.invoke()?.route ?: topPageProvider()

    override fun checkTopPage(): RaftNavigationTopPageCheck =
        topPageCheckProvider?.invoke() ?: RaftNavigationTopPageCheck(route = topPageProvider())

    override fun focusTopConversationMessage(request: HomeMessageOpenRequest, source: String) {
        focusedTopMessages += request to source
    }

    override suspend fun closeIncomingNavigationCover(): Boolean = cover?.closeAll() ?: false

    override suspend fun observeLiveUpdates(wake: () -> Unit) {
        liveUpdatesObserver?.invoke(wake)
    }

    override suspend fun openNotificationActivityTarget(serverId: String): Boolean {
        val handled = onOpenActivityTarget?.invoke(serverId) ?: true
        if (handled) openedActivityServers += serverId
        return handled
    }

    override suspend fun openNotificationAppTarget(serverId: String, appId: String): Boolean {
        val handled = onOpenAppTarget?.invoke(serverId, appId) ?: true
        if (handled) openedAppTargets += serverId to appId
        return handled
    }

    override suspend fun perform(action: WindowNavigationAction) {
        performed += action
        onPerform(action)
    }

    override fun log(message: String) {
        logs += message
    }
}

internal object ShellNavigationIntakeFixtures {
    const val SERVER = "server-a"

    /** A notification open of [messageId] in [channelId] (#general, #random, or a DM). */
    fun notificationIntent(
        channelId: String = "channel-1",
        messageId: String? = "message-1",
        kind: ConversationKind = ConversationKind.Channel,
    ): WindowNavigationIntent =
        WindowNavigationIntent(
            serverId = SERVER,
            source = "system_notification",
            sourceIdentity =
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.Notification,
                    messageId = messageId,
                    channelId = channelId,
                    threadChannelId = channelId,
                    conversationKind = kind,
                ),
        )

    /** #general's page route, as its ThreadPage reports it visible. */
    fun channelRoute(host: RaftShellNavigationIntakeHost): ThreadRouteIdentity {
        val probe = SharedWindowNavigationCoordinator()
        probe.enqueue(notificationIntent())
        val open = assertIs<WindowNavigationAction.OpenConversation>(probe.advance(host.readiness()!!))
        return open.request.conversationIdentity.resolveThreadRouteIdentity()
    }

    /** A v2 task in #general whose conversation is not created yet (no message in it). */
    fun pendingTask(): TaskSummary {
        val json =
            """{"id":"t-1","channelId":"channel-1","channelName":"general","channelType":"channel","taskNumber":7,
               "title":"Ship it","status":"todo","sourceMessageId":"t-1","conversationReplyCount":0,
               "createdByType":"user","createdById":"user-1","createdByName":"artin","revision":1,
               "messageId":"t-1","hostMessageId":null,"conversationChannelId":null,"conversationAnchored":true,"isLegacy":false}"""
        return parseSharedServerTasksPayload("""{"tasks":[$json]}""")?.tasks?.single() ?: error("task dropped: $json")
    }

    fun directory(): SharedConversationDirectoryState = directoryWith()

    fun directoryWith(vararg extra: SharedConversationDirectoryProjection): SharedConversationDirectoryState =
        (
            listOf("channel-1" to "General", "channel-2" to "Random").map { (id, title) ->
                SharedConversationDirectoryProjection(
                    serverId = SERVER,
                    canonicalChannelId = id,
                    aliases = setOf(id),
                    conversationKind = ConversationKind.Channel,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = RaftThreadSurfaceKind.Channel,
                    title = title,
                )
            } + extra
        ).toSharedConversationDirectoryState()
}
