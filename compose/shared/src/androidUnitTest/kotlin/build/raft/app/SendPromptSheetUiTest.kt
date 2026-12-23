package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextReplacement
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftComposerSendKey
import build.raft.app.data.RaftComposerSendKeyRuntime
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SendPromptSheetUiTest {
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

    private fun agent(
        id: String,
        name: String,
        role: String? = "member",
        description: String? = null,
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = name,
            handle = id,
            kind = MemberKind.Agent,
            description = description,
            serverRole = role,
        )

    @Composable
    private fun DialogTestShell(content: @Composable () -> Unit) {
        val modalHostState = rememberRaftUnifiedDialogHostState()
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                RaftUnifiedDialogHostProvider(modalHostState) {
                    Box(Modifier.fillMaxSize()) {
                        content()
                        RaftUnifiedDialogHost(state = modalHostState, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }

    @Test
    fun emptyStateShowsNoAgentsMessageWithoutCancelButton() =
        runRobolectricComposeUiTest {
            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Check my tasks",
                        serverId = "srv-1",
                        recipients = emptyList(),
                        officialOnboardingAgentId = null,
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = emptyMap(),
                        loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                        onSend = { _, _ -> true },
                        onClose = {},
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptNoAgentsTestTag)).assertIsDisplayed()
            onNode(hasText("There are no agents on this server you can message yet.")).assertIsDisplayed()
            onNode(hasText("Cancel")).assertDoesNotExist()
        }

    @Test
    fun dmRedesignShowsHeadNoticeComposerWithoutCancelOrAttachAndSendsEditedPrompt() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin", description = "Onboarding assistant")
            val alex = agent("agent-alex", "Alex", role = "member")
            val sent = mutableListOf<Pair<String, String>>()
            val closedEvents = mutableListOf<Triple<String, Boolean, Boolean>>()
            var closeCalls = 0

            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Summarize today",
                        serverId = "srv-1",
                        recipients = listOf(alex, cindy),
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = listOf("agent-alex"),
                        dmChannelByAgent = mapOf("agent-cindy" to ChannelId("dm-cindy")),
                        loadPreview = { channelId ->
                            if (channelId == ChannelId("dm-cindy")) {
                                SendPromptDmPreviewResult.Loaded(
                                    listOf(
                                        SendPromptPreviewMessage(
                                            id = "m1",
                                            senderId = "agent-cindy",
                                            senderKind = MemberKind.Agent,
                                            senderName = "Cindy",
                                            content = "Welcome to Raft!",
                                        ),
                                        SendPromptPreviewMessage(
                                            id = "m2",
                                            senderId = "u1",
                                            senderKind = MemberKind.Human,
                                            senderName = "You",
                                            content = "Thanks!",
                                        ),
                                    )
                                )
                            } else {
                                SendPromptDmPreviewResult.Loaded(emptyList())
                            }
                        },
                        onSend = { target, body ->
                            sent += target.id.value to body
                            true
                        },
                        onClose = { closeCalls++ },
                        onClosed = { outcome, edited, changedAgent ->
                            closedEvents += Triple(outcome, edited, changedAgent)
                        },
                        requestKey = "req-1",
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptAgentTriggerTestTag) and hasText("Cindy", substring = true)).assertIsDisplayed()
            onNode(hasTestTag(SendPromptAgentDescriptionTestTag) and hasText("Onboarding assistant"), useUnmergedTree = true).assertIsDisplayed()
            onNode(hasTestTag(SendPromptRecentNoticeTestTag) and hasText("Last 2 messages")).assertIsDisplayed()
            onNode(hasText("Welcome to Raft!")).assertIsDisplayed()
            onNode(hasText("Cancel")).assertDoesNotExist()
            onNode(hasContentDescription("Attach file")).assertDoesNotExist()
            onNode(hasContentDescription("Attach media")).assertDoesNotExist()
            onNode(hasText("As task")).assertDoesNotExist()

            val sendButton = hasContentDescription("Send") and hasAnyAncestor(hasTestTag(SendPromptComposerTestTag))
            onAllNodes(hasContentDescription("Send")).assertCountEquals(1)
            onNode(sendButton).assertIsEnabled()

            // Blank prompt disables Send
            onNode(hasSetTextAction()).performTextClearance()
            waitForIdle()
            onNode(sendButton).assertIsNotEnabled()

            // Edited prompt re-enables Send and submits trimmed text
            onNode(hasSetTextAction()).performTextReplacement("  Summarize this week  ")
            waitForIdle()
            onNode(sendButton).assertIsEnabled().performClick()
            waitForIdle()

            assertEquals(listOf("agent-cindy" to "Summarize this week"), sent)
            assertEquals(listOf(Triple("sent", true, false)), closedEvents)
            assertEquals(1, closeCalls)
        }

    @Test
    fun failedSendKeepsDraftShowsErrorBannerAndAllowsRetry() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            var attempts = 0
            var closeCalls = 0
            val closedEvents = mutableListOf<Triple<String, Boolean, Boolean>>()

            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Help me set up",
                        serverId = "srv-1",
                        recipients = listOf(cindy),
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = emptyMap(),
                        loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                        onSend = { _, _ ->
                            attempts++
                            attempts > 1
                        },
                        onClose = { closeCalls++ },
                        onClosed = { outcome, edited, changedAgent ->
                            closedEvents += Triple(outcome, edited, changedAgent)
                        },
                        requestKey = "req-retry",
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptFirstMessageTestTag)).assertIsDisplayed()
            onNode(hasText("This will be your first message to this agent.")).assertIsDisplayed()

            onNode(hasContentDescription("Send")).performClick()
            waitForIdle()

            assertEquals(1, attempts)
            assertEquals(0, closeCalls)
            assertEquals(emptyList(), closedEvents)
            onNode(hasTestTag(SendPromptErrorBannerTestTag)).assertIsDisplayed()
            onNode(hasText("Couldn't send. Try again.")).assertIsDisplayed()
            onNode(hasSetTextAction() and hasText("Help me set up")).assertIsDisplayed()

            // Retry succeeds
            onNode(hasContentDescription("Send")).performClick()
            waitForIdle()
            assertTrue(attempts == 2)
            assertEquals(1, closeCalls)
        }

    @Test
    fun failedLookBackShowsLoadErrorInsteadOfFirstMessageCopy() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Check status",
                        serverId = "srv-1",
                        recipients = listOf(cindy),
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = mapOf("agent-cindy" to ChannelId("dm-cindy")),
                        loadPreview = { SendPromptDmPreviewResult.Failed },
                        onSend = { _, _ -> true },
                        onClose = {},
                        requestKey = "req-failed-preview",
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptPreviewFailedTestTag)).assertIsDisplayed()
            onNode(hasText("Couldn't load your recent messages with this agent.")).assertIsDisplayed()
            onNode(hasText("This will be your first message to this agent.")).assertDoesNotExist()
        }

    @Test
    fun closeButtonIsIgnoredWhileSendIsInFlight() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            val sendGate = CompletableDeferred<Boolean>()
            var closeCalls = 0
            val closedEvents = mutableListOf<Triple<String, Boolean, Boolean>>()

            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Run diagnostics",
                        serverId = "srv-1",
                        recipients = listOf(cindy),
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = emptyMap(),
                        loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                        onSend = { _, _ -> sendGate.await() },
                        onClose = { closeCalls++ },
                        onClosed = { outcome, edited, changedAgent ->
                            closedEvents += Triple(outcome, edited, changedAgent)
                        },
                        requestKey = "req-inflight",
                    )
                }
            }

            waitForIdle()
            onNode(hasContentDescription("Send")).performClick()
            waitForIdle()

            onNode(hasContentDescription("Close")).assertIsNotEnabled()
            onNode(hasTestTag(SendPromptCloseButtonTestTag)).performClick()
            waitForIdle()
            assertEquals(0, closeCalls)
            assertEquals(emptyList(), closedEvents)

            sendGate.complete(true)
            waitForIdle()

            assertEquals(1, closeCalls)
            assertEquals(listOf(Triple("sent", false, false)), closedEvents)
        }

    @Test
    fun switchingAgentUpdatesSelectionPreviewAndReopeningResetsEditedText() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            val alex = agent("agent-alex", "Alex", role = "member")
            val sent = mutableListOf<Pair<String, String>>()
            val closedEvents = mutableListOf<Triple<String, Boolean, Boolean>>()
            var requestKey by mutableStateOf("req-open-1")

            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Check builds",
                        serverId = "srv-1",
                        recipients = listOf(cindy, alex),
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = mapOf("agent-cindy" to ChannelId("dm-cindy")),
                        loadPreview = { channelId ->
                            if (channelId == ChannelId("dm-cindy")) {
                                SendPromptDmPreviewResult.Loaded(
                                    listOf(
                                        SendPromptPreviewMessage(
                                            id = "m1",
                                            senderId = "agent-cindy",
                                            senderKind = MemberKind.Agent,
                                            senderName = "Cindy",
                                            content = "Line 1\nLine 2\nLine 3\nLine 4",
                                        )
                                    )
                                )
                            } else {
                                SendPromptDmPreviewResult.Loaded(emptyList())
                            }
                        },
                        onSend = { target, body ->
                            sent += target.id.value to body
                            true
                        },
                        onClose = {},
                        onClosed = { outcome, edited, changedAgent ->
                            closedEvents += Triple(outcome, edited, changedAgent)
                        },
                        requestKey = requestKey,
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptRecentNoticeTestTag) and hasText("Last message")).assertIsDisplayed()
            onNode(hasTestTag(SendPromptShowMoreTestTag) and hasText("Show more")).assertIsDisplayed().performClick()
            waitForIdle()
            onNode(hasTestTag(SendPromptShowMoreTestTag) and hasText("Show less")).assertIsDisplayed()

            // Edit text, then simulate reopen with new requestKey: edit is not kept
            onNode(hasSetTextAction()).performTextReplacement("Edited prompt")
            waitForIdle()
            runOnIdle { requestKey = "req-open-2" }
            waitForIdle()
            onNode(hasSetTextAction() and hasText("Check builds")).assertIsDisplayed()

            // Switch agent to Alex and send. RaftDropdownMenu lives in a 3rd Android window
            // (Activity -> RaftWindowDialog -> PopupLayout) whose focusability promotion
            // (RaftPopupWindowPolicy) and room-capped layout traverse asynchronously via
            // WindowManager, so wait until the popup row is actually displayed before clicking.
            onNode(hasTestTag(SendPromptAgentTriggerTestTag)).assertIsDisplayed().performClick()
            waitUntil(
                conditionDescription = "send-prompt agent picker item 'send-prompt-agent-agent-alex' is displayed",
                timeoutMillis = 5_000L,
            ) {
                onNode(hasTestTag("send-prompt-agent-agent-alex")).isDisplayed()
            }
            onNode(hasTestTag("send-prompt-agent-agent-alex")).assertIsDisplayed().performClick()
            waitForIdle()

            onNode(hasTestTag(SendPromptAgentTriggerTestTag) and hasText("Alex", substring = true)).assertIsDisplayed()
            onNode(hasText("This will be your first message to this agent.")).assertIsDisplayed()

            onNode(hasContentDescription("Send")).performClick()
            waitForIdle()

            assertEquals(listOf("agent-alex" to "Check builds"), sent)
            assertEquals(listOf(Triple("sent", false, true)), closedEvents)
        }

    @Test
    fun suggestedAgentLeavingFallsBackToNextAgentAndKeepsComposer() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            val atlas = agent("agent-atlas", "Atlas", role = "member")
            var roster by mutableStateOf(listOf(cindy, atlas))

            setContent {
                DialogTestShell {
                    SendPromptDialog(
                        prompt = "Audit logs",
                        serverId = "srv-1",
                        recipients = roster,
                        officialOnboardingAgentId = "agent-cindy",
                        recentAgentIds = emptyList(),
                        dmChannelByAgent = emptyMap(),
                        loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                        onSend = { _, _ -> true },
                        onClose = {},
                        requestKey = "req-fallback",
                    )
                }
            }

            waitForIdle()
            onNode(hasTestTag(SendPromptAgentTriggerTestTag) and hasText("Cindy", substring = true)).assertIsDisplayed()

            runOnIdle { roster = listOf(atlas) }
            waitForIdle()
            onNode(hasTestTag(SendPromptAgentTriggerTestTag) and hasText("Atlas", substring = true)).assertIsDisplayed()
            onNode(hasSetTextAction() and hasText("Audit logs")).assertIsDisplayed()
        }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi-keysexposed-qwerty")
    fun modEnterAccountHidesSendKeyHintInsideSendPromptDialogComposer() =
        runRobolectricComposeUiTest {
            val previousSendKey = RaftComposerSendKeyRuntime.sendKey
            try {
                RaftComposerSendKeyRuntime.setSendKey(RaftComposerSendKey.ModEnter)
                val cindy = agent("agent-cindy", "Cindy", role = "admin")

                setContent {
                    DialogTestShell {
                        SendPromptDialog(
                            prompt = "Summarize today's changes",
                            serverId = "srv-1",
                            recipients = listOf(cindy),
                            officialOnboardingAgentId = "agent-cindy",
                            recentAgentIds = emptyList(),
                            dmChannelByAgent = emptyMap(),
                            loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                            onSend = { _, _ -> true },
                            onClose = {},
                            requestKey = "req-mod-enter",
                        )
                    }
                }

                waitForIdle()
                onNode(hasSetTextAction() and hasText("Summarize today's changes")).assertIsDisplayed()
                onNode(hasTestTag(ThreadComposerSendKeyHintTestTag), useUnmergedTree = true).assertDoesNotExist()
                onNode(hasContentDescription("Send") and hasAnyAncestor(hasTestTag(SendPromptComposerTestTag))).assertIsEnabled()
            } finally {
                RaftComposerSendKeyRuntime.setSendKey(previousSendKey)
            }
        }

    @Test
    fun dmPreviewLocalizesStructuredSystemNoticesAndFallsBackWhenUnreadable() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val wireJson = Json { ignoreUnknownKeys = true }
            fun meta(json: String): Map<String, String> =
                wireJson.decodeFromString(WireActionCardMetadata.serializer(), json).toMessageItemMetadata()

            val ada = agent(SystemNoticeFixtures.AGENT_ID, "Ada Lovelace", role = "member")
            val dmId = ChannelId("dm-ada")

            val deliveryHoldMeta =
                meta(
                    """
                    {
                      "kind": "delivery-hold-notice",
                      "version": 1,
                      "notice": "held_long",
                      "computerName": "mac-mini",
                      "agents": [
                        { "id": "${SystemNoticeFixtures.AGENT_ID}", "name": "ada", "runtime": "claude", "model": "claude-opus-4-6" }
                      ],
                      "reason": "provider_limit",
                      "detail": "quota_exhausted",
                      "window": "seven_day_opus",
                      "model": "Fable",
                      "untilMs": 1795534200000
                    }
                    """.trimIndent()
                )
            val dmAnnouncementMeta =
                meta(
                    """
                    {
                      "kind": "channel-announcement",
                      "change": "set",
                      "actor": { "type": "user", "id": "user-1", "name": "Artin" },
                      "artifactId": "artifact-1"
                    }
                    """.trimIndent()
                )
            val previewMessages =
                listOf(
                    SendPromptPreviewMessage(
                        id = "sys-notice-v1",
                        senderName = "System",
                        content = SystemNoticeFixtures.completed.body,
                        isSystem = true,
                        systemSubtype = "agent.migration_completed_starter_notice",
                        metadata = SystemNoticeFixtures.completed.metadata,
                    ),
                    SendPromptPreviewMessage(
                        id = "sys-delivery-hold",
                        senderName = "System",
                        content = "@ada on the computer \"mac-mini\" has not been able to reply for over an hour.",
                        isSystem = true,
                        systemSubtype = "agent.runtime_action_required",
                        metadata = deliveryHoldMeta,
                    ),
                    SendPromptPreviewMessage(
                        id = "sys-dm-announcement",
                        senderName = "System",
                        content = "@Artin set the announcement.",
                        isSystem = true,
                        systemSubtype = "channel.announcement",
                        metadata = dmAnnouncementMeta,
                    ),
                    SendPromptPreviewMessage(
                        id = "sys-task-status",
                        senderName = "System",
                        content = TaskStatusNoticeFixtures.done.body,
                        isSystem = true,
                        systemSubtype = "task.lifecycle_thread",
                        metadata = TaskStatusNoticeFixtures.done.metadata,
                    ),
                    SendPromptPreviewMessage(
                        id = "sys-legacy-3line",
                        senderName = "System",
                        content = SystemNoticeLanguageFixtures.completed.body,
                        isSystem = true,
                        systemSubtype = "agent.migration_completed_starter_notice",
                        metadata = emptyMap(),
                    ),
                    SendPromptPreviewMessage(
                        id = "sys-unreadable",
                        senderName = "System",
                        content = SystemNoticeFixtures.UNREADABLE_CONTENT,
                        isSystem = true,
                        systemSubtype = "agent.migration_completed_starter_notice",
                        metadata = SystemNoticeFixtures.unreadable.metadata,
                    ),
                )

            setContent {
                DialogTestShell {
                    ThreadTaskHandoffFixtures.WithTime {
                        SendPromptDialog(
                            prompt = "Check migration status",
                            serverId = "srv-1",
                            recipients = listOf(ada),
                            officialOnboardingAgentId = null,
                            recentAgentIds = emptyList(),
                            dmChannelByAgent = mapOf(ada.id.value to dmId),
                            loadPreview = { SendPromptDmPreviewResult.Loaded(previewMessages) },
                            onSend = { _, _ -> true },
                            onClose = {},
                            requestKey = "req-sys-notices",
                        )
                    }
                }
            }

            waitForIdle()
            // 1. system-notice v1 localized in zh-CN with live recipient displayName ("Ada Lovelace") overriding fallback ("Ada")
            onNode(
                hasText("迁移完成：Ada Lovelace 已从 Old Box 迁移到 New Box，用时 16 分钟。\n迁移支持编号：mig_7f3a"),
                useUnmergedTree = true,
            ).assertExists()
            // 2. delivery-hold-notice v1 localized in zh-CN
            onNode(
                hasText("计算机“mac-mini”上的 @ada 已超过一小时无法回复：", substring = true),
                useUnmergedTree = true,
            ).assertExists()
            // 3. DM channel-announcement localized with isDm = true wording
            onNode(
                hasText("Artin 在此私信里置顶了内容"),
                useUnmergedTree = true,
            ).assertExists()
            // 4. task-status v1 localized in zh-CN with live recipient displayName
            onNode(
                hasText("✅ Ada Lovelace 把 #7「Plan the DB migration」的状态改为已完成"),
                useUnmergedTree = true,
            ).assertExists()
            // 5. Legacy 3-line bilingual migration notice (no metadata) still splits cleanly to zh-CN
            onNode(
                hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH + "\n迁移支持编号：mig_7f3a"),
                useUnmergedTree = true,
            ).assertExists()
            // 6. Unreadable version-2 system-notice falls back verbatim to stored English content
            onNode(
                hasText(SystemNoticeFixtures.UNREADABLE_CONTENT),
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun dmPreviewLocalizesWorkerEndedNoticeWithLiveAgentHandleNotDisplayName() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val ada =
                agent(WorkerEndedNoticeFixtures.AGENT_ID, "Ada Lovelace", role = "member")
                    .copy(handle = "@ada-live")
            val dmId = ChannelId("dm-ada")
            val previewMessages =
                listOf(
                    SendPromptPreviewMessage(
                        id = "sys-worker-ended",
                        senderName = "System",
                        content = WorkerEndedNoticeFixtures.undelegatedNoDuration.body,
                        isSystem = true,
                        systemSubtype = "worker.ended",
                        metadata = WorkerEndedNoticeFixtures.undelegatedNoDuration.metadata,
                    ),
                )

            setContent {
                DialogTestShell {
                    ThreadTaskHandoffFixtures.WithTime {
                        SendPromptDialog(
                            prompt = "Check worker status",
                            serverId = WorkerEndedNoticeFixtures.VIEWER_SERVER_ID,
                            recipients = listOf(ada),
                            officialOnboardingAgentId = null,
                            recentAgentIds = emptyList(),
                            dmChannelByAgent = mapOf(ada.id.value to dmId),
                            loadPreview = { SendPromptDmPreviewResult.Loaded(previewMessages) },
                            onSend = { _, _ -> true },
                            onClose = {},
                            requestKey = "req-worker-ended",
                        )
                    }
                }
            }

            waitForIdle()
            onNode(
                hasText("@ada-live 的 Worker w7 已交还此对话。现在改由 @ada-live 在这里回复。"),
                useUnmergedTree = true,
            ).assertExists()
            onNode(hasText("@Ada Lovelace", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("@Reef", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun emptySuggestionsDoNotWriteComposerIndexSnapshotsOffMainThread() =
        runRobolectricComposeUiTest {
            val cindy = agent("agent-cindy", "Cindy", role = "admin")
            val alex = agent("agent-alex", "Alex", role = "member")
            var requestKey by mutableStateOf("req-snap-1")
            val mainThread = Thread.currentThread()
            val onMainWrites = AtomicInteger(0)
            val offMainWrites = CopyOnWriteArrayList<String>()
            val offMainApplies = CopyOnWriteArrayList<String>()

            fun isIndexedSuggestionState(state: Any): Boolean =
                Snapshot.withoutReadObservation {
                    (state as? MutableState<*>)?.value is ThreadComposerIndexedSuggestions<*>
                }

            var writeHandle: ObserverHandle? = null
            var applyHandle: ObserverHandle? = null
            try {
                writeHandle =
                    Snapshot.registerGlobalWriteObserver { state ->
                        if (isIndexedSuggestionState(state)) {
                            if (Thread.currentThread() === mainThread) {
                                onMainWrites.incrementAndGet()
                            } else {
                                offMainWrites += "${Thread.currentThread().name}:$state"
                            }
                        }
                    }
                applyHandle =
                    Snapshot.registerApplyObserver { changed, _ ->
                        if (Thread.currentThread() !== mainThread && changed.any(::isIndexedSuggestionState)) {
                            offMainApplies += "${Thread.currentThread().name}:count=${changed.size}"
                        }
                    }

                setContent {
                    DialogTestShell {
                        SendPromptDialog(
                            prompt = "Check builds",
                            serverId = "srv-1",
                            recipients = listOf(cindy, alex),
                            officialOnboardingAgentId = "agent-cindy",
                            recentAgentIds = emptyList(),
                            dmChannelByAgent = emptyMap(),
                            loadPreview = { SendPromptDmPreviewResult.Loaded(emptyList()) },
                            onSend = { _, _ -> true },
                            onClose = {},
                            requestKey = requestKey,
                        )
                    }
                }

                waitForIdle()
                runOnIdle { requestKey = "req-snap-2" }
                waitForIdle()
                onNode(hasTestTag(SendPromptAgentTriggerTestTag)).assertIsDisplayed().performClick()
                waitUntil(
                    conditionDescription = "send-prompt agent picker item 'send-prompt-agent-agent-alex' is displayed",
                    timeoutMillis = 5_000L,
                ) {
                    onNode(hasTestTag("send-prompt-agent-agent-alex")).isDisplayed()
                }
                onNode(hasTestTag("send-prompt-agent-agent-alex")).assertIsDisplayed().performClick()
                waitForIdle()

                assertTrue(
                    onMainWrites.get() >= 4,
                    "expected >= 4 main-thread empty suggestion index writes across both requestKeys, got ${onMainWrites.get()}",
                )
                assertEquals(emptyList(), offMainWrites, "empty suggestion indexing must stay off Dispatchers.Default")
                assertEquals(emptyList(), offMainApplies, "empty suggestion indexing must not apply Compose snapshots off main thread")
            } finally {
                try {
                    applyHandle?.dispose()
                } finally {
                    writeHandle?.dispose()
                }
            }
        }
}
