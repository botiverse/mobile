package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.TaskAssignmentNoticeParty
import build.raft.app.data.TaskAssignmentPartyType
import build.raft.app.data.stringDescLocaleType
import build.raft.app.markdown.raftInlineBoxRanges
import build.raft.app.markdown.raftTextWithoutInlineGaps
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadInPlaceTextSelectionHost
import build.raft.app.thread.LocalThreadShareCaptureActive
import build.raft.app.thread.LocalThreadTaskHandbackHost
import build.raft.app.thread.LocalThreadTaskTitlesByNumber
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.TaskHandbackActionsTag
import build.raft.app.thread.TaskHandbackAnswerButtonTag
import build.raft.app.thread.TaskHandbackAnswersListTag
import build.raft.app.thread.TaskHandbackAnswersTag
import build.raft.app.thread.TaskHandbackAssignBackTag
import build.raft.app.thread.TaskHandbackCompletionTag
import build.raft.app.thread.TaskHandbackNoteCancelTag
import build.raft.app.thread.TaskHandbackNoteConfirmTag
import build.raft.app.thread.TaskHandbackNoteInputTag
import build.raft.app.thread.TaskHandbackNoteTag
import build.raft.app.thread.TaskHandbackWaitingStatusTag
import build.raft.app.thread.TaskHandbackWaitingTag
import build.raft.app.thread.TaskHandoffActorAvatarTag
import build.raft.app.thread.TaskHandoffActorNameTag
import build.raft.app.thread.TaskHandoffCardReasonTag
import build.raft.app.thread.TaskHandoffCardTag
import build.raft.app.thread.TaskHandoffCardTaskTag
import build.raft.app.thread.TaskHandoffCardTitleTag
import build.raft.app.thread.TaskHandoffMessageTag
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadInPlaceTextSelectionHost
import build.raft.app.thread.ThreadMentionTarget
import build.raft.app.thread.ThreadMessageAvatarTestTag
import build.raft.app.thread.ThreadSystemMessageRow
import build.raft.app.thread.ThreadTaskHandbackHost
import build.raft.app.thread.ThreadTaskHandoffReasonMarkdown
import build.raft.app.thread.taskHandoffSelectableText
import build.raft.app.thread.threadSystemMessageCategory
import build.raft.app.thread.threadSystemMessageFolds
import build.raft.app.thread.threadTaskTitlesByNumber
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The task hand-off message row and card on a real composition, through the timeline's system-line
 * branch ([ThreadSystemMessageRow]) as the message list calls it (web `MessageItem.tsx` +
 * `TaskHandoffCard.tsx`, botiverse/slock #15631 `4635757f2`).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadTaskHandoffCardUiTest {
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

    private fun ComposeUiTest.timeline(
        vararg lines: RaftThreadMessageItem,
        show: List<RaftThreadMessageItem> = lines.toList(),
        reasonMarkdown: ThreadTaskHandoffReasonMarkdown? = null,
        viewerUserId: String? = null,
        taskTitles: Map<Int, String> = emptyMap(),
        names: ThreadActionCardNameLookup = ThreadActionCardNameLookup.None,
        onOpenMember: ((MemberDetailIdentity) -> Unit)? = null,
        onMentionAuthor: ((ThreadMentionTarget) -> Unit)? = null,
        shareCaptureActive: Boolean = false,
        copyHandler: RaftCopyHandler? = null,
        inPlaceSelectionHost: ThreadInPlaceTextSelectionHost? = null,
        handbackHost: ThreadTaskHandbackHost = ThreadTaskHandbackHost(),
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = viewerUserId),
                LocalThreadTaskTitlesByNumber provides taskTitles,
                LocalThreadActionCardNames provides names,
                LocalThreadShareCaptureActive provides shareCaptureActive,
                LocalThreadInPlaceTextSelectionHost provides inPlaceSelectionHost,
                LocalThreadTaskHandbackHost provides handbackHost,
            ) {
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalRaftCopyHandler provides copyHandler) {
                        ThreadTaskHandoffFixtures.WithTime {
                            Column(Modifier.fillMaxSize()) {
                                show.forEach {
                                    ThreadSystemMessageRow(
                                        message = it,
                                        timestampValue = it.timestampLabel,
                                        timeline = lines.toList(),
                                        handoffReasonMarkdown = reasonMarkdown,
                                        onOpenMember = onOpenMember,
                                        onMentionAuthor = onMentionAuthor,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.titleLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    // slock #15339: in the conversation list the reason draws its links (and refs, @mentions) like a
    // message body, and a tap opens them; elsewhere (no handlers) it stays plain text.
    private val linkedReason =
        ThreadTaskHandoffFixtures.line(
            "h2", "2026-11-10T08:00:00.000Z", ThreadTaskHandoffFixtures.otter, ThreadTaskHandoffFixtures.xx,
            "Read [the brief]($LINK) before Friday",
        )

    private fun ComposeUiTest.reasonLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        onNode(hasText("before Friday", substring = true), useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun aHandOffIsItsActorsMessageWithDisplayNameTaskTitleAndViewerHighlight() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val openedMembers = mutableListOf<MemberDetailIdentity>()
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                taskTitles = mapOf(51 to "Ship it"),
                onOpenMember = { openedMembers += it },
            )
            onNodeWithTag(TaskHandoffMessageTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandoffActorAvatarTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).assertTextEquals("Otter")
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Assigned to xxchan")
            onNodeWithTag(TaskHandoffCardTaskTag, useUnmergedTree = true).assertTextEquals("#51 Ship it")
            onNodeWithTag(TaskHandoffCardReasonTag, useUnmergedTree = true).assertTextEquals("Your call")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter assigned #51 to xxchan")

            // When the task went to the viewer, only their name carries the yellow "you" sticker box.
            val titleText = titleLayout().layoutInput.text
            assertEquals("Assigned to xxchan", titleText.raftTextWithoutInlineGaps())
            val boxes = titleText.raftInlineBoxRanges()
            assertEquals(1, boxes.size, "viewer assignee wears one self-mention sticker")
            assertEquals("xxchan", titleText.text.substring(boxes.single().start, boxes.single().end))

            // Tapping the actor's avatar opens the actor's profile.
            onNodeWithTag(ThreadMessageAvatarTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(f.otter.id), openedMembers.map { it.memberId.value })
            assertEquals(listOf(MemberKind.Agent), openedMembers.map { it.kind })
        }

    @Test
    fun someoneElsesTaskMovedReadsAsReassignmentAndWithoutTaskTitleShowsOnlyNumber() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val reassigned =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "Bob is out",
                    previousAssignee = f.bob,
                )
            timeline(reassigned, viewerUserId = f.xx.id)
            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).assertTextEquals("Otter")
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Reassigned from Bob to xxchan")
            onNodeWithTag(TaskHandoffCardTaskTag, useUnmergedTree = true).assertTextEquals("#51")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter reassigned #51 from Bob to xxchan")

            val titleText = titleLayout().layoutInput.text
            val boxes = titleText.raftInlineBoxRanges()
            assertEquals(1, boxes.size, "only the new assignee gets the yellow sticker")
            assertEquals("xxchan", titleText.text.substring(boxes.single().start, boxes.single().end))
        }

    @Test
    fun aHandOffWithoutAReasonIsTheCardsTitleAndTaskAlone() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val withoutReason = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, reason = null)
            timeline(withoutReason, viewerUserId = f.bob.id)
            onNodeWithTag(TaskHandoffMessageTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).assertTextEquals("Otter")
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Assigned to xxchan")
            onNodeWithTag(TaskHandoffCardTaskTag, useUnmergedTree = true).assertTextEquals("#51")
            onNodeWithTag(TaskHandoffCardReasonTag, useUnmergedTree = true).assertDoesNotExist()
            assertTrue(titleLayout().layoutInput.text.raftInlineBoxRanges().isEmpty(), "non-viewer gets no yellow sticker")
        }

    @Test
    fun aHandOffBackReadsAsAssignedBack() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val first = f.line("h1", "2026-11-10T08:00:00.000Z", f.xx, f.otter, "Can you draft it?")
            val back = f.line("h2", "2026-11-10T09:00:00.000Z", f.otter, f.xx, "Draft is up")
            timeline(first, back, show = listOf(back), viewerUserId = f.xx.id)
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Assigned back to xxchan")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter assigned #51 back to xxchan")
            val boxes = titleLayout().layoutInput.text.raftInlineBoxRanges()
            assertEquals(1, boxes.size)
            assertEquals("xxchan", titleLayout().layoutInput.text.text.substring(boxes.single().start, boxes.single().end))
        }

    @Test
    fun reassignmentTakesPrecedenceOverAssignedBack() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val first = f.line("h1", "2026-11-10T08:00:00.000Z", f.xx, f.otter, "Can you draft it?")
            // Even though xxchan previously gave it to Otter, Bob held it last so Otter moving it
            // from Bob to xxchan is a reassignment, not "Assigned back to".
            val toBob = f.line("h3", "2026-11-10T09:15:00.000Z", f.otter, f.bob, "Bob reviews")
            val reassignedFromBob = f.line("h4", "2026-11-10T09:30:00.000Z", f.otter, f.xx, "Bob is out", previousAssignee = f.bob)
            timeline(first, toBob, reassignedFromBob, show = listOf(reassignedFromBob), viewerUserId = f.xx.id)
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Reassigned from Bob to xxchan")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter reassigned #51 from Bob to xxchan")
        }

    @Test
    fun agentAssigneeNeverGetsViewerYellowSticker() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val toAgent = f.line("h5", "2026-11-10T10:00:00.000Z", f.xx, f.otter, "Take over")
            timeline(toAgent, viewerUserId = f.otter.id)
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Assigned to Otter")
            assertTrue(titleLayout().layoutInput.text.raftInlineBoxRanges().isEmpty(), "agent assignee never gets yellow sticker")
        }

    @Test
    fun localizedHandOffCardRendersChineseWithViewerStickerInRightSlot() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val reassigned =
                f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Bob 不在", previousAssignee = f.bob)

            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            timeline(reassigned, viewerUserId = f.xx.id, taskTitles = mapOf(51 to "发布"))
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("从 Bob 改派给 xxchan")
            onNodeWithTag(TaskHandoffCardTaskTag, useUnmergedTree = true).assertTextEquals("#51 发布")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter 把 #51 从 Bob 改派给了 xxchan")
            val zhBoxes = titleLayout().layoutInput.text.raftInlineBoxRanges()
            assertEquals(1, zhBoxes.size)
            assertEquals("xxchan", titleLayout().layoutInput.text.text.substring(zhBoxes.single().start, zhBoxes.single().end))
        }

    @Test
    fun localizedHandOffCardRendersJapaneseWithViewerStickerAtStart() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            val assigned = f.line("h2", "2026-11-10T08:00:00.000Z", f.otter, f.xx, null)
            timeline(assigned, viewerUserId = f.xx.id)
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("xxchan に割り当て")
            val jaBoxes = titleLayout().layoutInput.text.raftInlineBoxRanges()
            assertEquals(1, jaBoxes.size)
            assertEquals("xxchan", titleLayout().layoutInput.text.text.substring(jaBoxes.single().start, jaBoxes.single().end))
        }

    @Test
    fun olderLineWithoutPreviousAssigneeInfersHolderFromTimeline() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val first = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "First")
            val olderReassigned = f.line("h2", "2026-11-10T08:30:00.000Z", f.otter, f.bob, "Bob instead")
            timeline(first, olderReassigned, show = listOf(olderReassigned))
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Reassigned from xxchan to Bob")
        }

    @Test
    fun explicitNullPreviousAssigneeDoesNotInferHolderFromEarlierLine() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val first = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "First")
            val explicitNullAfter =
                f.line(
                    "h3",
                    "2026-11-10T09:00:00.000Z",
                    f.otter,
                    f.bob,
                    "Fresh assignment",
                    previousAssignee = null,
                    previousAssigneeRecorded = true,
                )
            timeline(first, explicitNullAfter, show = listOf(explicitNullAfter))
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true).assertTextEquals("Assigned to Bob")
        }

    @Test
    fun claimsAndUnassignsStayOneLineSystemEvents() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val claim = f.line("c1", "2026-11-10T08:00:00.000Z", f.otter, f.otter)
            val unassign = f.line("u1", "2026-11-10T08:10:00.000Z", f.otter, null)
            timeline(claim, unassign)
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandoffMessageTag, useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("Otter took #51", substring = true), useUnmergedTree = true).assertExists()
            onNode(hasText("Otter unassigned #51", substring = true), useUnmergedTree = true).assertExists()
        }

    @Test
    fun displayNameResolutionPrefersRosterThenNoticeDisplayNameThenPlainHandleWithoutAt() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val handleOnlyAssignee =
                TaskAssignmentNoticeParty(TaskAssignmentPartyType.User, "user-handle-only", "alice_h", null)
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    handleOnlyAssignee,
                    "Check this",
                    previousAssignee = f.bob,
                )
            val roster =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Agent && id == f.otter.id -> "Otter Prime"
                        kind == ThreadActionCardEntityKind.Human && id == f.bob.id -> "Robert"
                        else -> null
                    }
                }
            timeline(handoff, names = roster)
            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).assertTextEquals("Otter Prime")
            onNodeWithTag(TaskHandoffCardTitleTag, useUnmergedTree = true)
                .assertTextEquals("Reassigned from Robert to alice_h")
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                .assertContentDescriptionEquals("Otter Prime reassigned #51 from Robert to alice_h")
        }

    @Test
    fun handOffsWithOrWithoutReasonNeverFoldIntoSystemGroupsAndTaskTitlesResolveByContext() {
        val f = ThreadTaskHandoffFixtures
        val status1 =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                timestampLabel = "2026-11-10T07:59:00.000Z",
                messageType = "system",
                body = "🔄 Otter moved #51 \"Ship it\" to In Progress",
            )
        val status2 = status1.copy(id = "s2", timestampLabel = "2026-11-10T08:01:00.000Z")
        val withReason = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
        val withoutReason = f.line("h2", "2026-11-10T08:00:30.000Z", f.otter, f.xx, reason = null)
        assertEquals(listOf(null, null, null), threadSystemMessageFolds(listOf(status1, withReason, status2)))
        assertEquals(listOf(null, null, null), threadSystemMessageFolds(listOf(status1, withoutReason, status2)))
        assertNull(withoutReason.threadSystemMessageCategory())

        // Task titles lookup: current channel tasks win over server tasks; other channels are ignored; currentTask wins last.
        val otherChannelTask =
            TaskSummary(id = TaskId("t-other"), title = "Wrong channel", status = TaskStatus.Todo, updatedAtLabel = "", channelId = ChannelId("ch-other"), taskNumber = 51)
        val serverTask =
            TaskSummary(id = TaskId("t-server"), title = "Server title", status = TaskStatus.Todo, updatedAtLabel = "", channelId = ChannelId("ch-1"), taskNumber = 51)
        val channelTask =
            TaskSummary(id = TaskId("t-channel"), title = "Channel title", status = TaskStatus.Todo, updatedAtLabel = "", channelId = ChannelId("ch-1"), taskNumber = 51)
        val currentTask =
            TaskSummary(id = TaskId("t-current"), title = "Current title", status = TaskStatus.Todo, updatedAtLabel = "", channelId = ChannelId("ch-1"), taskNumber = 51)
        assertEquals(
            mapOf(51 to "Server title"),
            threadTaskTitlesByNumber(emptyList(), listOf(otherChannelTask, serverTask), currentChannelId = "ch-1"),
        )
        assertEquals(
            mapOf(51 to "Channel title"),
            threadTaskTitlesByNumber(listOf(channelTask), listOf(serverTask), currentChannelId = "ch-1"),
        )
        assertEquals(
            mapOf(51 to "Current title"),
            threadTaskTitlesByNumber(listOf(channelTask), listOf(serverTask), currentChannelId = "ch-1", currentTask = currentTask),
        )
    }

    @Test
    fun inTheConversationListTheReasonsLinkOpensOnATap() =
        runRobolectricComposeUiTest {
            val opened = mutableListOf<String>()
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(org.robolectric.RuntimeEnvironment.getApplication())
            timeline(
                linkedReason,
                reasonMarkdown =
                    ThreadTaskHandoffReasonMarkdown(
                        highlightedMentions = emptySet(),
                        isTagValid = { true },
                        resolveTagLabel = null,
                        onOpenTag = { _, _ -> },
                        onOpenUrl = { opened += it },
                    ),
            )
            val text = reasonLayout().layoutInput.text
            assertEquals(
                listOf(LINK),
                text.getLinkAnnotations(0, text.length).mapNotNull { (it.item as? LinkAnnotation.Url)?.url },
                "the reason's link is a link",
            )
            val at = reasonLayout().getBoundingBox(text.text.indexOf("the brief") + 1).center
            onNode(hasText("before Friday", substring = true), useUnmergedTree = true).performTouchInput { click(at) }
            waitForIdle()
            assertEquals(listOf(LINK), opened)
        }

    @Test
    fun longPressingActorAvatarAndTappingActorNameMentionTheActor() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val mentioned = mutableListOf<ThreadMentionTarget>()
            val openedMembers = mutableListOf<MemberDetailIdentity>()
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
            timeline(
                handoff,
                onOpenMember = { openedMembers += it },
                onMentionAuthor = { mentioned += it },
            )
            val avatar = onNodeWithTag(ThreadMessageAvatarTestTag, useUnmergedTree = true)
            val actions = avatar.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertEquals(listOf("Mention Otter"), actions.map { it.label })

            avatar.performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(2, mentioned.size)
            assertEquals(listOf(f.otter.id, f.otter.id), mentioned.map { it.memberId })
            assertEquals(listOf(MemberKind.Agent, MemberKind.Agent), mentioned.map { it.memberKind })
            assertEquals(listOf("otter", "otter"), mentioned.map { it.fallbackHandle })
            assertTrue(openedMembers.isEmpty(), "mentioning via long-press or name tap must not open profile")
        }

    @Test
    fun withoutMentionHandlerAvatarOmitsMentionActionAndNameFallsBackToProfile() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val openedMembers = mutableListOf<MemberDetailIdentity>()
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
            timeline(
                handoff,
                onOpenMember = { openedMembers += it },
            )
            val avatarConfig = onNodeWithTag(ThreadMessageAvatarTestTag, useUnmergedTree = true).fetchSemanticsNode().config
            assertNull(avatarConfig.getOrNull(SemanticsActions.CustomActions))

            onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(f.otter.id), openedMembers.map { it.memberId.value })
        }

    @Test
    fun shareCaptureDisablesActorAvatarAndNameInteractions() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val openedMembers = mutableListOf<MemberDetailIdentity>()
            val mentioned = mutableListOf<ThreadMentionTarget>()
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
            timeline(
                handoff,
                onOpenMember = { openedMembers += it },
                onMentionAuthor = { mentioned += it },
                shareCaptureActive = true,
            )
            val avatar = onNodeWithTag(ThreadMessageAvatarTestTag, useUnmergedTree = true)
            val avatarConfig = avatar.fetchSemanticsNode().config
            assertNull(avatarConfig.getOrNull(SemanticsProperties.Role))
            assertNull(avatarConfig.getOrNull(SemanticsActions.OnClick))
            assertNull(avatarConfig.getOrNull(SemanticsActions.CustomActions))

            val actorName = onNodeWithTag(TaskHandoffActorNameTag, useUnmergedTree = true)
            val nameConfig = actorName.fetchSemanticsNode().config
            assertNull(nameConfig.getOrNull(SemanticsProperties.Role))
            assertNull(nameConfig.getOrNull(SemanticsActions.OnClick))
            assertNull(nameConfig.getOrNull(SemanticsActions.OnLongClick))

            avatar.performTouchInput { click() }
            waitForIdle()
            avatar.performTouchInput { longClick() }
            waitForIdle()
            actorName.performTouchInput { click() }
            waitForIdle()
            actorName.performTouchInput { longClick() }
            waitForIdle()
            assertTrue(openedMembers.isEmpty())
            assertTrue(mentioned.isEmpty())
            assertNull(
                onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                    .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions),
            )
            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true).performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun taskHandoffSelectableTextFormatsHeaderTaskLineAndOptionalReason() {
        assertEquals(
            "Assigned to xxchan\n#51 Ship it\n\nYour call",
            taskHandoffSelectableText("Assigned to xxchan", "#51 Ship it", "Your call"),
        )
        assertEquals(
            "Assigned to xxchan\n#51",
            taskHandoffSelectableText("Assigned to xxchan", "#51", null),
        )
        assertEquals(
            "Assigned to xxchan\n#51",
            taskHandoffSelectableText("  Assigned to xxchan  ", "  #51  ", "   "),
        )
    }

    @Test
    fun longPressingHandOffCardOpensSelectTextSheetToCopyAndQuoteWithoutInlineGapChars() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val copied = mutableListOf<String>()
            val quoted = mutableListOf<String>()
            val host =
                ThreadInPlaceTextSelectionHost(enabled = false, copyText = { copied += it }).apply {
                    quoteIntoComposer = { quoted += it }
                }
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "Your call")
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                taskTitles = mapOf(51 to "Ship it"),
                copyHandler = RaftCopyHandler { copied += it },
                inPlaceSelectionHost = host,
            )

            val cardActions =
                onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true)
                    .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertEquals(listOf("Select text"), cardActions.map { it.label })

            onNodeWithTag(TaskHandoffCardTag, useUnmergedTree = true).performTouchInput { longClick() }
            waitForIdle()

            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertExists()
            onNodeWithText("Copy", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("Assigned to xxchan\n#51 Ship it\n\nYour call"), copied)
            assertTrue('\uFFFC' !in copied.single(), "copied text must not contain inline chip gap placeholders")

            onNodeWithText("Quote", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, quoted.size)
            assertTrue(quoted.single().contains("> Assigned to xxchan"))
            assertTrue(quoted.single().contains("> Your call"))
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun longPressingLinkInHandOffReasonOpensSelectTextWithoutOpeningLink() =
        runRobolectricComposeUiTest {
            val opened = mutableListOf<String>()
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(org.robolectric.RuntimeEnvironment.getApplication())
            timeline(
                linkedReason,
                reasonMarkdown =
                    ThreadTaskHandoffReasonMarkdown(
                        highlightedMentions = emptySet(),
                        isTagValid = { true },
                        resolveTagLabel = null,
                        onOpenTag = { _, _ -> },
                        onOpenUrl = { opened += it },
                    ),
            )
            val text = reasonLayout().layoutInput.text
            val at = reasonLayout().getBoundingBox(text.text.indexOf("the brief") + 1).center
            onNode(hasText("before Friday", substring = true), useUnmergedTree = true).performTouchInput { longClick(at) }
            waitForIdle()

            assertTrue(opened.isEmpty(), "long-pressing a link in a handoff card must open Select text, not the link")
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertExists()
        }

    private fun liveTaskHeldBy(
        party: TaskAssignmentNoticeParty,
        status: TaskStatus = TaskStatus.InProgress,
        revision: Long? = 12L,
        readOnlyReason: String? = null,
    ): TaskSummary =
        TaskSummary(
            id = TaskId("task-51"),
            channelId = ChannelId("ch-1"),
            taskNumber = 51,
            title = "Ship it",
            status = status,
            assignee =
                MemberProfile(
                    id = MemberId(party.id),
                    displayName = party.displayName ?: party.name.orEmpty(),
                    handle = party.name.orEmpty(),
                    kind = if (party.type == TaskAssignmentPartyType.Agent) MemberKind.Agent else MemberKind.Human,
                ),
            updatedAtLabel = "2026-11-10T08:00:00.000Z",
            revision = revision,
            readOnlyReason = readOnlyReason,
        )

    @Test
    fun handbackFlagOffHidesAnswersWaitingAndCompletion() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "When to ship?",
                    answers = listOf("Ship Friday", "Wait for Monday"),
                )
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                handbackHost =
                    ThreadTaskHandbackHost(
                        enabled = false,
                        task = liveTaskHeldBy(f.xx),
                        canWriteChannel = true,
                        onAssignBack = { _, _, _, _, _, _ -> null },
                    ),
            )
            onNodeWithTag(TaskHandbackAnswersTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackActionsTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackAssignBackTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackWaitingTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackCompletionTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun handbackHolderOneTapAnswerAndOptionalNoteSendExpectedRevision() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            data class AssignBackCall(
                val giverId: String,
                val expectedRevision: Long,
                val reason: String?,
                val answerIndex: Int?,
            )
            val calls = mutableListOf<AssignBackCall>()
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "When to ship?",
                    answers = listOf("Ship Friday", "Wait for Monday"),
                )
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                handbackHost =
                    ThreadTaskHandbackHost(
                        enabled = true,
                        task = liveTaskHeldBy(f.xx, revision = 12L),
                        canWriteChannel = true,
                        onAssignBack = { _, giver, _, expectedRevision, reason, answerIndex ->
                            calls += AssignBackCall(giver.id, expectedRevision, reason, answerIndex)
                            null
                        },
                    ),
            )
            onNodeWithTag(TaskHandbackAnswersTag, useUnmergedTree = true).assertExists()
            onNodeWithTag("$TaskHandbackAnswerButtonTag-0", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(AssignBackCall(f.otter.id, 12L, "Ship Friday", 0)), calls)

            onNodeWithTag("$TaskHandbackAnswerButtonTag-1", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf(
                    AssignBackCall(f.otter.id, 12L, "Ship Friday", 0),
                    AssignBackCall(f.otter.id, 12L, "Wait for Monday", 1),
                ),
                calls,
            )

            // Assign back opens optional note; cancel closes it; confirming submits trimmed note without answerIndex.
            onNodeWithTag(TaskHandbackAssignBackTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandbackNoteTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandbackNoteCancelTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandbackNoteTag, useUnmergedTree = true).assertDoesNotExist()

            onNodeWithTag(TaskHandbackAssignBackTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandbackNoteInputTag, useUnmergedTree = true).performTextInput("  Need another day ")
            onNodeWithTag(TaskHandbackNoteConfirmTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf(
                    AssignBackCall(f.otter.id, 12L, "Ship Friday", 0),
                    AssignBackCall(f.otter.id, 12L, "Wait for Monday", 1),
                    AssignBackCall(f.otter.id, 12L, "Need another day", null),
                ),
                calls,
            )
        }

    @Test
    fun handbackSkippedOverlongAnswerKeepsStoredIndexOfRemainingAnswers() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val calls = mutableListOf<Pair<String?, Int?>>()
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "When to ship?",
                    answers = listOf("x".repeat(81), "Ship Friday", "Wait for Monday"),
                )
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                handbackHost =
                    ThreadTaskHandbackHost(
                        enabled = true,
                        task = liveTaskHeldBy(f.xx, revision = 12L),
                        canWriteChannel = true,
                        onAssignBack = { _, _, _, _, reason, answerIndex ->
                            calls += reason to answerIndex
                            null
                        },
                    ),
            )
            // First drawn button is "Ship Friday", whose stored place in notice.answers is 1 (past skipped index 0).
            onNodeWithTag("$TaskHandbackAnswerButtonTag-0", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf<Pair<String?, Int?>>("Ship Friday" to 1), calls)
        }

    @Test
    fun handbackWithoutRevisionOrWritePermissionHidesHolderButtons() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val handoff = f.line("h1", "2026-11-10T08:00:00.000Z", f.otter, f.xx, "When to ship?", answers = listOf("Friday"))
            timeline(
                handoff,
                viewerUserId = f.xx.id,
                handbackHost =
                    ThreadTaskHandbackHost(
                        enabled = true,
                        task = liveTaskHeldBy(f.xx, revision = null),
                        canWriteChannel = true,
                        onAssignBack = { _, _, _, _, _, _ -> null },
                    ),
            )
            onNodeWithTag(TaskHandbackAnswersTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackAssignBackTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun handbackOtherViewerSeesAnswersListAndWaitingStatusWithoutButtons() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "When to ship?",
                    answers = listOf("Ship Friday", "Wait for Monday"),
                )
            timeline(
                handoff,
                viewerUserId = f.bob.id,
                handbackHost =
                    ThreadTaskHandbackHost(
                        enabled = true,
                        task = liveTaskHeldBy(f.xx),
                        canWriteChannel = true,
                        onAssignBack = { _, _, _, _, _, _ -> null },
                    ),
            )
            onNodeWithTag(TaskHandbackWaitingStatusTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandbackWaitingTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandbackAnswersListTag, useUnmergedTree = true)
                .assertTextEquals("Answers: Ship Friday · Wait for Monday")
            onNodeWithText("Waiting\u00A0on xxchan to\u00A0answer", substring = true, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHandbackAnswersTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(TaskHandbackAssignBackTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun handbackReturnedCardShowsAnsweredCompletionLine() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val handoff =
                f.line(
                    "h1",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "When to ship?",
                    answers = listOf("Ship Friday", "Wait for Monday"),
                )
            val back = f.line("h2", "2026-11-10T08:05:00.000Z", f.xx, f.otter, "Ship Friday")
            timeline(
                handoff,
                back,
                show = listOf(handoff),
                viewerUserId = f.xx.id,
                handbackHost = ThreadTaskHandbackHost(enabled = true, task = liveTaskHeldBy(f.otter)),
            )
            onNodeWithTag(TaskHandbackCompletionTag, useUnmergedTree = true).assertExists()
            onNodeWithText("You answered “Ship Friday” and assigned it back", useUnmergedTree = true).assertExists()
        }

    @Test
    fun handoffCardUsesNoticeTitleFallbackAndPrefersLiveTaskTitleWhenLoaded() =
        runRobolectricComposeUiTest {
            val f = ThreadTaskHandoffFixtures
            val fallbackOnly =
                f.line(
                    "h-fallback",
                    "2026-11-10T08:00:00.000Z",
                    f.otter,
                    f.xx,
                    "Please check",
                    taskNumber = 61,
                    title = "Fallback title from notice",
                )
            val liveWins =
                f.line(
                    "h-live",
                    "2026-11-10T08:05:00.000Z",
                    f.otter,
                    f.bob,
                    "Please review",
                    taskNumber = 62,
                    title = "Stale title from notice",
                )
            timeline(
                fallbackOnly,
                liveWins,
                taskTitles = mapOf(61 to "   ", 62 to "Live title from store"),
            )
            onNodeWithText("#61 Fallback title from notice", useUnmergedTree = true).assertExists()
            onNodeWithText("#62 Live title from store", useUnmergedTree = true).assertExists()
            onNode(hasText("Stale title from notice", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    private companion object {
        const val LINK = "https://example.com/brief"
    }
}
