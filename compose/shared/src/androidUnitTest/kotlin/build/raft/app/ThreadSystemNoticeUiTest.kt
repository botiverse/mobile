package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.WORKER_ENDED_RECORD_SUBTYPE
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageFold
import build.raft.app.thread.ThreadSystemMessageRow
import build.raft.app.thread.ThreadWorkerEndedRecordRow
import build.raft.app.thread.threadSystemMessageFolds
import build.raft.app.thread.threadSystemMessageGroupSummary
import build.raft.designsystem.text.RaftText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Generic system notices (`actionMetadata.kind: "system-notice"`, botiverse/slock #19029) through
 * the timeline's system-line branch ([ThreadSystemMessageRow]): every line in the App's UI
 * language with its params filled in (an agent named as the reader knows it, a duration and a time
 * formatted here), and the stored English text for a notice the App can't read.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadSystemNoticeUiTest {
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

    private fun ComposeUiTest.rows(
        vararg lines: RaftThreadMessageItem,
        names: ThreadActionCardNameLookup = ThreadActionCardNameLookup.None,
        viewerServerId: String? = null,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
                LocalThreadActionCardNames provides names,
                LocalThreadViewerServerId provides viewerServerId,
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        Column(Modifier.fillMaxSize()) {
                            lines.forEach { ThreadSystemMessageRow(message = it, timestampValue = it.timestampLabel, timeline = lines.toList()) }
                        }
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.workerEndedRows(
        vararg lines: RaftThreadMessageItem,
        names: ThreadActionCardNameLookup = ThreadActionCardNameLookup.None,
        viewerServerId: String? = null,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
                LocalThreadActionCardNames provides names,
                LocalThreadViewerServerId provides viewerServerId,
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        Column(Modifier.fillMaxSize()) {
                            lines.forEach { ThreadWorkerEndedRecordRow(message = it, timestampValue = it.timestampLabel) }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun linesInEnglish() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeFixtures
            rows(f.completed, f.failed, f.resets)
            onNodeWithText("Migration completed: Ada moved from Old Box to New Box in 16 minutes.\nMigration support ref: mig_7f3a", useUnmergedTree = true).assertExists()
            onNodeWithText(
                "Migration failed: Ada's move from Old Box to New Box did not complete. It is still on Old Box.\n" +
                    "Reason: the workspace is over the migration limit (over_limit).\nMigration support ref: mig_8b2c",
                useUnmergedTree = true,
            ).assertExists()
            onNode(hasText("The limit should reset around Jul 20", substring = true), useUnmergedTree = true).assertExists()
            onNode(hasText("{at}", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun linesInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.completed, f.failed, f.resets)
            onNodeWithText("迁移完成：Ada 已从 Old Box 迁移到 New Box，用时 16 分钟。\n迁移支持编号：mig_7f3a", useUnmergedTree = true).assertExists()
            onNodeWithText("迁移失败：Ada 从 Old Box 到 New Box 的迁移没有完成。它仍在 Old Box 上。\n原因：工作区超过了迁移上限（over_limit）。\n迁移支持编号：mig_8b2c", useUnmergedTree = true)
                .assertExists()
            onNode(hasText("额度预计在 7月20日", substring = true), useUnmergedTree = true).assertExists()
            onNode(hasText("左右重置。", substring = true), useUnmergedTree = true).assertExists()
        }

    @Test
    fun aLocaleTheLineLacksReadsEnglishWithTheReadersDuration() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.Korean.stringDescLocaleType
            rows(SystemNoticeFixtures.completed)
            onNodeWithText("Migration completed: Ada moved from Old Box to New Box in 16분.\nMigration support ref: mig_7f3a", useUnmergedTree = true).assertExists()
        }

    @Test
    fun theAgentIsNamedAsTheReaderKnowsIt() =
        runRobolectricComposeUiTest {
            val names = ThreadActionCardNameLookup { kind, id -> if (kind == ThreadActionCardEntityKind.Agent && id == SystemNoticeFixtures.AGENT_ID) "Ada Lovelace" else null }
            rows(SystemNoticeFixtures.completed, names = names)
            onNode(hasText("Migration completed: Ada Lovelace moved from Old Box", substring = true), useUnmergedTree = true).assertExists()
        }

    @Test
    fun expandedKeepsTheNoticeAndListsNoMetadata() =
        runRobolectricComposeUiTest {
            rows(SystemNoticeFixtures.completed)
            onNode(hasText("Migration completed", substring = true), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Migration completed: Ada moved from Old Box to New Box in 16 minutes.\nMigration support ref: mig_7f3a", useUnmergedTree = true).assertExists()
            onNode(hasText("systemNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun aNoticeTheAppCannotReadShowsTheStoredText() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(SystemNoticeFixtures.unreadable)
            onNodeWithText(SystemNoticeFixtures.UNREADABLE_CONTENT, useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskStatusLinesInEnglishWithGlyphAndBacklogVariants() =
        runRobolectricComposeUiTest {
            val f = TaskStatusNoticeFixtures
            rows(f.done, f.inProgress, f.closed, f.backlog, f.backlogWithReason)
            onNodeWithText("✅ Ada moved #7 \"Plan the DB migration\" to Done", useUnmergedTree = true).assertExists()
            onNodeWithText("🔄 Bob moved #7 \"Plan the DB migration\" to In progress", useUnmergedTree = true).assertExists()
            onNodeWithText("🚫 Ada moved #7 \"Plan the DB migration\" to Closed", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada moved #7 to Backlog", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada moved #7 to Backlog: waits for the server-side record", useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskStatusLinesInSimplifiedChineseReuseTaskPanelLabelsAndGlyphs() =
        runRobolectricComposeUiTest {
            val f = TaskStatusNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.done, f.inProgress, f.inReview, f.backlog, f.backlogWithReason)
            onNodeWithText("✅ Ada 把 #7「Plan the DB migration」的状态改为已完成", useUnmergedTree = true).assertExists()
            onNodeWithText("🔄 Bob 把 #7「Plan the DB migration」的状态改为进行中", useUnmergedTree = true).assertExists()
            onNodeWithText("👀 Ada 把 #7「Plan the DB migration」的状态改为评审中", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada 把 #7 的状态改为暂缓", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada 把 #7 的状态改为暂缓：waits for the server-side record", useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskStatusActorResolvesRosterNameBeforeStaleFallback() =
        runRobolectricComposeUiTest {
            val f = TaskStatusNoticeFixtures
            val names =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID -> "Ada Renamed"
                        kind == ThreadActionCardEntityKind.Human && id == f.USER_ID -> "Bobby"
                        else -> null
                    }
                }
            rows(f.done, f.inProgress, f.crossServerDone, names = names, viewerServerId = f.VIEWER_SERVER_ID)
            onNodeWithText("✅ Ada Renamed moved #7 \"Plan the DB migration\" to Done", useUnmergedTree = true).assertExists()
            onNodeWithText("🔄 Bobby moved #7 \"Plan the DB migration\" to In progress", useUnmergedTree = true).assertExists()
            // Another server's actor keeps its fallback instead of matching the viewer's local roster.
            onNodeWithText("✅ Ada moved #9 \"Cross-server task\" to Done", useUnmergedTree = true).assertExists()
        }

    @Test
    fun expandedTaskStatusKeepsLocalizedLineWithoutLeakingMetadata() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(TaskStatusNoticeFixtures.done)
            onNode(hasText("把 #7「Plan the DB migration」", substring = true), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("✅ Ada 把 #7「Plan the DB migration」的状态改为已完成", useUnmergedTree = true).assertExists()
            onNode(hasText("taskStatusNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("task-status", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("version:", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun unreadableTaskStatusVersionOrStatusFallsBackToStoredEnglishContent() =
        runRobolectricComposeUiTest {
            val f = TaskStatusNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.unknownVersion, f.unknownStatus)
            onNodeWithText(f.UNKNOWN_VERSION_CONTENT, useUnmergedTree = true).assertExists()
            onNodeWithText(f.UNKNOWN_STATUS_CONTENT, useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameLinesRenderInEnglish() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            rows(f.added, f.removed, f.joined, f.joinedAsGuest, f.renamed)
            onNodeWithText("carol was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada was removed from this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada joined this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("carol joined as a guest", useUnmergedTree = true).assertExists()
            onNodeWithText("carol renamed this channel from #old-name to #new-name", useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameLinesRenderInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.added, f.removed, f.joined, f.joinedAsGuest, f.renamed)
            onNodeWithText("carol 被加入此频道", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada 已被移出此频道", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada 加入了此频道", useUnmergedTree = true).assertExists()
            onNodeWithText("carol 作为访客加入了此频道", useUnmergedTree = true).assertExists()
            onNodeWithText("carol 将此频道名称从 #old-name 改为 #new-name", useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameLinesUseGenderNeutralSpanishCopy() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            StringDesc.localeType = AppLocale.Spanish.stringDescLocaleType
            rows(f.added, f.removed, f.joined, f.joinedAsGuest, f.renamed)
            onNodeWithText("Se añadió a carol a este canal", useUnmergedTree = true).assertExists()
            onNodeWithText("Se eliminó a Ada de este canal", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada se unió a este canal", useUnmergedTree = true).assertExists()
            onNodeWithText("carol se unió con acceso de invitado", useUnmergedTree = true).assertExists()
            onNodeWithText("carol cambió el nombre de este canal de #old-name a #new-name", useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameLinesUseGenderNeutralBrazilianPortugueseCopy() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            StringDesc.localeType = AppLocale.BrazilianPortuguese.stringDescLocaleType
            rows(f.added, f.removed, f.joined, f.joinedAsGuest, f.renamed)
            onNodeWithText("carol agora faz parte deste canal", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada não faz mais parte deste canal", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada entrou neste canal", useUnmergedTree = true).assertExists()
            onNodeWithText("carol entrou com acesso de convidado", useUnmergedTree = true).assertExists()
            onNodeWithText("carol renomeou este canal de #old-name para #new-name", useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameResolveLocalRosterAndIsolateCrossServerIds() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            val names =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Human && id == f.USER_ID -> "  Carol Lin  "
                        kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID -> "Ada Live"
                        else -> null
                    }
                }
            rows(
                f.added,
                f.joined,
                f.sameServerRemoved,
                f.crossServerAdded,
                f.renamed,
                f.crossServerRenamed,
                names = names,
                viewerServerId = "  ${f.VIEWER_SERVER_ID}  ",
            )
            onNodeWithText("Carol Lin was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada Live joined this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada Live was removed from this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Carol Lin renamed this channel from #old-name to #new-name", useUnmergedTree = true).assertExists()
            // Another server's subject/actor keeps its fallback instead of resolving against the viewer's local roster.
            onNodeWithText("Ada was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada renamed this channel from #remote-old to #remote-new", useUnmergedTree = true).assertExists()
        }

    @Test
    fun channelMembershipAndRenameKeepFallbackWhenViewerServerMissing() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            val names =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Human && id == f.USER_ID -> "Carol Lin"
                        kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID -> "Ada Live"
                        else -> null
                    }
                }
            rows(
                f.added,
                f.sameServerRemoved,
                f.crossServerAdded,
                f.renamed,
                f.crossServerRenamed,
                names = names,
                viewerServerId = null,
            )
            onNodeWithText("carol was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada was removed from this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("carol renamed this channel from #old-name to #new-name", useUnmergedTree = true).assertExists()
            onNodeWithText("Ada renamed this channel from #remote-old to #remote-new", useUnmergedTree = true).assertExists()
            onNode(hasText("Carol Lin", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("Ada Live", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun channelMembershipAndRenameFallBackWhenRosterReturnsBlank() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            val blankNames = ThreadActionCardNameLookup { _, _ -> "   " }
            rows(f.added, f.renamed, names = blankNames, viewerServerId = f.VIEWER_SERVER_ID)
            onNodeWithText("carol was added to this channel", useUnmergedTree = true).assertExists()
            onNodeWithText("carol renamed this channel from #old-name to #new-name", useUnmergedTree = true).assertExists()
        }

    @Test
    fun expandedChannelMembershipAndRenameKeepLocalizedLineWithoutLeakingMetadata() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.added, f.renamed)
            onNode(hasText("carol 被加入此频道", substring = true), useUnmergedTree = true).performClick()
            onNode(hasText("将此频道名称从 #old-name 改为 #new-name", substring = true), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("carol 被加入此频道", useUnmergedTree = true).assertExists()
            onNodeWithText("carol 将此频道名称从 #old-name 改为 #new-name", useUnmergedTree = true).assertExists()
            onNode(hasText("channelMembershipNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("channelRenameNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("channel-membership", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("channel-rename", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("version:", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun unreadableChannelMembershipAndRenameFallBackToStoredEnglishContent() =
        runRobolectricComposeUiTest {
            val f = ChannelMembershipAndRenameFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.unknownMembershipVersion, f.unknownMembershipAction, f.unknownRenameVersion)
            onNodeWithText(f.UNKNOWN_MEMBERSHIP_VERSION_CONTENT, useUnmergedTree = true).assertExists()
            onNodeWithText(f.UNKNOWN_MEMBERSHIP_ACTION_CONTENT, useUnmergedTree = true).assertExists()
            onNodeWithText(f.UNKNOWN_RENAME_VERSION_CONTENT, useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskCreatedFromMessageRendersSingleMultiAndDmInEnglish() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            rows(f.singleChannel, f.multiChannel, f.dmSingle)
            onNodeWithText("📌 Alice created #general:#7 \"Fix login\" from this message", useUnmergedTree = true).assertExists()
            onNodeWithText(
                "📌 Reef created #proj-mobile:#12 \"Part 1\", #proj-mobile:#13 \"Part 2\" from this message",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText("📌 Alice created #4 \"Quick follow-up\" from this message", useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskCreatedFromMessageRendersInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.singleChannel, f.multiChannel, f.dmSingle)
            onNodeWithText("📌 Alice 从这条消息创建了 #general:#7「Fix login」", useUnmergedTree = true).assertExists()
            onNodeWithText(
                "📌 Reef 从这条消息创建了 #proj-mobile:#12「Part 1」, #proj-mobile:#13「Part 2」",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText("📌 Alice 从这条消息创建了 #4「Quick follow-up」", useUnmergedTree = true).assertExists()
            onNode(hasText("from this message", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun taskCreatedFromMessageUsesTraditionalChineseIdeographicComma() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.TraditionalChinese.stringDescLocaleType
            rows(f.multiChannel)
            onNodeWithText(
                "📌 Reef 從這則訊息建立了 #proj-mobile:#12「Part 1」、#proj-mobile:#13「Part 2」",
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun taskCreatedFromMessageUsesJapaneseIdeographicComma() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            rows(f.multiChannel)
            onNodeWithText(
                "📌 Reef がこのメッセージから #proj-mobile:#12「Part 1」、#proj-mobile:#13「Part 2」を作成しました",
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun taskCreatedFromMessageUsesRussianSingularAndPluralForm() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
            rows(f.singleChannel, f.multiChannel)
            onNodeWithText(
                "📌 Alice: из этого сообщения создана задача #general:#7 «Fix login»",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "📌 Reef: из этого сообщения созданы задачи #proj-mobile:#12 «Part 1», #proj-mobile:#13 «Part 2»",
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun taskCreatedFromMessageResolvesLocalRosterAndIsolatesCrossServerAndMissingViewerServer() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            val names =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Human && id == f.USER_ID -> "Alice Chen"
                        kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID -> "Reef Live"
                        else -> null
                    }
                }
            rows(f.singleChannel, f.sameServerAgent, f.crossServerAgent, names = names, viewerServerId = f.VIEWER_SERVER_ID)
            onNodeWithText("📌 Alice Chen created #general:#7 \"Fix login\" from this message", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Reef Live created #general:#8 \"Same server\" from this message", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Reef created #general:#9 \"Cross server\" from this message", useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskCreatedFromMessageFallsBackToStoredNameWhenViewerServerIdIsMissing() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            val names =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Human && id == f.USER_ID -> "Alice Chen"
                        kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID -> "Reef Live"
                        else -> null
                    }
                }
            rows(f.singleChannel, f.sameServerAgent, names = names, viewerServerId = null)
            onNodeWithText("📌 Alice created #general:#7 \"Fix login\" from this message", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Reef created #general:#8 \"Same server\" from this message", useUnmergedTree = true).assertExists()
            onNode(hasText("Alice Chen", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("Reef Live", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun taskCreatedFromMessageFallsBackToStoredNameWhenRosterReturnsBlank() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            val blankNames = ThreadActionCardNameLookup { _, _ -> "   " }
            rows(f.singleChannel, f.sameServerAgent, names = blankNames, viewerServerId = f.VIEWER_SERVER_ID)
            onNodeWithText("📌 Alice created #general:#7 \"Fix login\" from this message", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Reef created #general:#8 \"Same server\" from this message", useUnmergedTree = true).assertExists()
        }

    @Test
    fun expandedTaskCreatedFromMessageKeepsLocalizedLineWithoutLeakingMetadata() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.singleChannel)
            onNode(hasText("从这条消息创建了 #general:#7「Fix login」", substring = true), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("📌 Alice 从这条消息创建了 #general:#7「Fix login」", useUnmergedTree = true).assertExists()
            onNode(hasText("taskCreatedFromMessageNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("task-created-from-message", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("version:", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun unreadableTaskCreatedFromMessageFallsBackToStoredEnglishContent() =
        runRobolectricComposeUiTest {
            val f = TaskCreatedFromMessageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.unknownVersion, f.explicitNullChannel)
            onNodeWithText(f.UNKNOWN_VERSION_CONTENT, useUnmergedTree = true).assertExists()
            onNodeWithText(f.EXPLICIT_NULL_CHANNEL_CONTENT, useUnmergedTree = true).assertExists()
        }

    @Test
    fun taskCreatedFromMessageFoldsWithTaskStatusAsPureTaskUpdates() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val folds = threadSystemMessageFolds(listOf(TaskCreatedFromMessageFixtures.singleChannel, TaskStatusNoticeFixtures.done))
            val summary = folds[0] as ThreadSystemMessageFold.Summary
            setContent {
                RaftDesignSystemTheme {
                    RaftText(text = threadSystemMessageGroupSummary(summary))
                }
            }
            onNodeWithText("有 2 条任务更新", useUnmergedTree = true).assertExists()
        }

    @Test
    fun workerEndedRecordRowAndSystemRowRenderLocalizedTextInChineseAndExpandCleanly() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            workerEndedRows(f.doneWithNoteTruncatedAndHandedBack)
            val expected =
                "@Reef 的 Worker w3 已完成（用时 12 分钟）：Done part 1\nDone part 2…（已在 500 字符处截断；完整说明已发给 @Reef） · 已将 2 条消息交还给 @Reef"
            onNodeWithText(expected, useUnmergedTree = true).assertExists()
            onNodeWithTag("worker-ended-record-toggle", useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasText(expected) and hasAnyAncestor(hasTestTag("worker-ended-record-text")), useUnmergedTree = true).assertExists()
        }

    @Test
    fun workerEndedVariantsRenderInSimplifiedChineseWhenWorkerV1IsOff() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.waitingOnAlice, f.stoppedByBob, f.couldNotFinish, f.undelegatedAfter, f.undelegatedNoDuration)
            onNodeWithText("@Reef 的 Worker w4 暂停，等 @alice（用时 5 分钟）：Need approval", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef 的 Worker w5 在运行 1 小时 15 分后停止（被 @bob 停止）：没有说明", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef 的 Worker w5 没能完成（用时 47 分钟）：No access to the CI secrets.", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef 的 Worker w6 在 3 分钟后交还了此对话。现在改由 @Reef 在这里回复。", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef 的 Worker w7 已交还此对话。现在改由 @Reef 在这里回复。", useUnmergedTree = true).assertExists()
            // Clicking to expand must keep localized text and leak zero structured metadata keys.
            onNodeWithText("@Reef 的 Worker w7 已交还此对话。现在改由 @Reef 在这里回复。", useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasText("workerEndedNotice", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("worker-ended", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("version:", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun workerEndedRendersInJapanese() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            rows(f.stoppedByBob, f.couldNotFinish, f.undelegatedAfter)
            onNodeWithText("@Reef の Worker w5 は 1時間15分後に停止しました（@bob が停止）：メモなし", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef の Worker w5 は完了できませんでした（実行時間 47分）：No access to the CI secrets.", useUnmergedTree = true).assertExists()
            onNodeWithText("@Reef の Worker w6 が 3分後にこの会話を返却しました。これからは @Reef がここで返信します。", useUnmergedTree = true).assertExists()
        }

    @Test
    fun workerEndedRussianHandedBackSelectsOneFewManyAndTwentyOnePluralForms() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
            rows(f.handedBack1, f.handedBack2, f.handedBack5, f.handedBack21)
            onNodeWithText(
                "Worker w1 агента @Reef завершил работу (длительность 3 мин): без заметки · 1 сообщение возвращено @Reef",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w2 агента @Reef завершил работу (длительность 3 мин): без заметки · 2 сообщения возвращены @Reef",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w3 агента @Reef завершил работу (длительность 3 мин): без заметки · 5 сообщений возвращено @Reef",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w4 агента @Reef завершил работу (длительность 3 мин): без заметки · 21 сообщение возвращено @Reef",
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun workerEndedResolvesLiveLocalHandleWithoutUsingDisplayNameAndIsolatesCrossServerOrMissingViewerServer() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            val lookupWithHandle =
                object : ThreadActionCardNameLookup {
                    override fun name(kind: ThreadActionCardEntityKind, id: String): String? =
                        if (kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID) "Reef Spaced Display Name" else null

                    override fun handle(kind: ThreadActionCardEntityKind, id: String): String? =
                        if (kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID) "reef-renamed" else null
                }
            workerEndedRows(
                f.sameServerUndelegated,
                f.crossServerUndelegated,
                names = lookupWithHandle,
                viewerServerId = f.VIEWER_SERVER_ID,
            )
            onNodeWithText(
                "Worker w8 of @reef-renamed handed this conversation back. @reef-renamed answers here again.",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w9 of @Reef handed this conversation back. @Reef answers here again.",
                useUnmergedTree = true,
            ).assertExists()
            onNode(hasText("Reef Spaced Display Name", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun workerEndedFallsBackToStoredHandleWhenViewerServerIdMissingOrOnlyDisplayNameExists() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            val displayNameOnly =
                ThreadActionCardNameLookup { kind, id ->
                    if (kind == ThreadActionCardEntityKind.Agent && id == f.AGENT_ID) "Reef Display" else null
                }
            workerEndedRows(f.sameServerUndelegated, names = displayNameOnly, viewerServerId = f.VIEWER_SERVER_ID)
            onNodeWithText(
                "Worker w8 of @Reef handed this conversation back. @Reef answers here again.",
                useUnmergedTree = true,
            ).assertExists()
            onNode(hasText("Reef Display", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun workerEndedFallsBackWhenViewerServerIdIsNullAndForUnreadablePayloads() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val lookupWithHandle =
                object : ThreadActionCardNameLookup {
                    override fun name(kind: ThreadActionCardEntityKind, id: String): String? = "Reef Display"
                    override fun handle(kind: ThreadActionCardEntityKind, id: String): String? = "reef-renamed"
                }
            workerEndedRows(
                f.sameServerUndelegated,
                f.unknownVersion,
                f.explicitNullHeldMs,
                names = lookupWithHandle,
                viewerServerId = null,
            )
            onNodeWithText("@Reef 的 Worker w8 已交还此对话。现在改由 @Reef 在这里回复。", useUnmergedTree = true).assertExists()
            onNode(hasText("reef-renamed", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText(f.UNKNOWN_VERSION_CONTENT, useUnmergedTree = true).assertExists()
            onNodeWithText(f.EXPLICIT_NULL_HELD_MS_CONTENT, useUnmergedTree = true).assertExists()
        }

    @Test
    fun workerEndedModelRefusedRendersLocalizedReasonsInEnglishAndChinese() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            workerEndedRows(f.modelRefusedGeneral, f.modelRefusedCyber, f.modelRefusedBio)
            onNodeWithText(
                "Worker w6 of @Reef stopped (blocked by a safety check) after 12m: no note",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w6 of @Reef stopped (blocked by a cybersecurity safety check) after 12m: no note",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "Worker w6 of @Reef stopped (blocked by a biosecurity safety check) after 12m: no note",
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun workerEndedModelRefusedRendersLocalizedReasonsInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            val f = WorkerEndedNoticeFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            workerEndedRows(f.modelRefusedGeneral, f.modelRefusedCyber, f.modelRefusedBio)
            onNodeWithText(
                "@Reef 的 Worker w6 在运行 12 分钟后停止（被安全检查终止）：没有说明",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "@Reef 的 Worker w6 在运行 12 分钟后停止（被网络安全检查终止）：没有说明",
                useUnmergedTree = true,
            ).assertExists()
            onNodeWithText(
                "@Reef 的 Worker w6 在运行 12 分钟后停止（被生物安全检查终止）：没有说明",
                useUnmergedTree = true,
            ).assertExists()
        }
}

/** The rows [ThreadSystemNoticeUiTest] and its screenshots draw, in the copy of botiverse/slock `systemNoticeMessages.ts`. */
internal object SystemNoticeFixtures {
    const val AGENT_ID = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
    const val UNREADABLE_CONTENT = "Migration completed: Ada moved from Old Box to New Box."
    private const val AGENT = """{"kind":"agent","id":"$AGENT_ID","fallback":"Ada"}"""

    private fun supportRef(ref: String) =
        """{"key":"systemNotice.migration.supportRef","text":{"en":"Migration support ref: {ref}","ja":"移行サポート番号：{ref}","zh-cn":"迁移支持编号：{ref}","zh-tw":"遷移支援編號：{ref}"},"params":{"ref":"$ref"}}"""

    private val wireJson = Json { ignoreUnknownKeys = true }

    private fun row(id: String, at: String, content: String, metadataJson: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            systemSubtype = "agent.migration_completed_starter_notice",
            // As a row arrives: its `actionMetadata` read at the wire and projected (MessageCard.kt).
            metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metadataJson).toMessageItemMetadata(),
            body = content,
        )

    val completed =
        row(
            "n1",
            "2026-11-10T08:00:00.000Z",
            "Migration completed: Ada moved from Old Box to New Box in 16 minutes.\nMigration support ref: mig_7f3a",
            """{"kind":"system-notice","version":1,"lines":[
              {"key":"systemNotice.migration.completed.toComputerIn","text":{
                "en":"Migration completed: {agent} moved from {source} to {target} in {duration}.",
                "ja":"移行完了：{agent} を {source} から {target} に移行しました（所要時間：{duration}）。",
                "zh-cn":"迁移完成：{agent} 已从 {source} 迁移到 {target}，用时 {duration}。",
                "zh-tw":"遷移完成：{agent} 已從 {source} 遷移到 {target}，耗時 {duration}。"},
               "params":{"agent":$AGENT,"source":"Old Box","target":"New Box","duration":{"type":"duration","ms":960000}}},
              ${supportRef("mig_7f3a")}]}""",
        )

    val failed =
        row(
            "n2",
            "2026-11-10T09:00:00.000Z",
            "Migration failed: Ada's move from Old Box to New Box did not complete. It is still on Old Box.\n" +
                "Reason: the workspace is over the migration limit (over_limit).\nMigration support ref: mig_8b2c",
            """{"kind":"system-notice","version":1,"lines":[
              {"key":"systemNotice.migration.failed.toComputer.stillOnSource","text":{
                "en":"Migration failed: {agent}'s move from {source} to {target} did not complete. It is still on {source}.",
                "zh-cn":"迁移失败：{agent} 从 {source} 到 {target} 的迁移没有完成。它仍在 {source} 上。"},
               "params":{"agent":$AGENT,"source":"Old Box","target":"New Box"}},
              {"key":"systemNotice.migration.failureReason.overLimit","text":{
                "en":"Reason: the workspace is over the migration limit ({code}).",
                "zh-cn":"原因：工作区超过了迁移上限（{code}）。"},
               "params":{"code":"over_limit"}},
              ${supportRef("mig_8b2c")}]}""",
        )

    /** A time param (2026-07-20T12:00Z), formatted in the reader's time zone (UTC here) and language. */
    val resets =
        row(
            "n3",
            "2026-11-10T10:00:00.000Z",
            "The limit should reset around Jul 20, 2026, 12:00 PM UTC.",
            """{"kind":"system-notice","version":1,"lines":[
              {"key":"systemNotice.test.time","text":{"en":"The limit should reset around {at}.","zh-cn":"额度预计在 {at} 左右重置。"},
               "params":{"at":{"type":"time","epochMs":1784548800000}}}]}""",
        )

    /** Version 2: not a notice this App reads, so the row shows its stored English text. */
    val unreadable =
        row(
            "n4",
            "2026-11-10T11:00:00.000Z",
            UNREADABLE_CONTENT,
            """{"kind":"system-notice","version":2,"lines":[
              {"key":"systemNotice.migration.completed.toComputer","text":{
                "en":"Migration completed: {agent} moved from {source} to {target}.",
                "zh-cn":"迁移完成：{agent} 已从 {source} 迁移到 {target}。"},
               "params":{"agent":$AGENT,"source":"Old Box","target":"New Box"}}]}""",
        )

    val all = listOf(completed, failed, resets, unreadable)
}

/** Task status notice rows (`actionMetadata.kind: "task-status"`, botiverse/slock #19041) for [ThreadSystemNoticeUiTest]. */
internal object TaskStatusNoticeFixtures {
    const val AGENT_ID = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
    const val USER_ID = "9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e"
    const val VIEWER_SERVER_ID = "11111111-2222-4333-8444-555555555555"
    const val OTHER_SERVER_ID = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    const val UNKNOWN_VERSION_CONTENT = "✅ Ada moved #7 \"Plan the DB migration\" to Done"
    const val UNKNOWN_STATUS_CONTENT = "📝 Ada moved #7 \"Plan the DB migration\" to cancelled"

    private const val ADA = """{"kind":"agent","id":"$AGENT_ID","fallback":"Ada"}"""
    private const val BOB = """{"kind":"user","id":"$USER_ID","fallback":"Bob"}"""
    private val wireJson = Json { ignoreUnknownKeys = true }

    private fun row(id: String, at: String, content: String, metadataJson: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metadataJson).toMessageItemMetadata(),
            body = content,
        )

    val done =
        row(
            "ts1",
            "2026-11-10T12:00:00.000Z",
            "✅ Ada moved #7 \"Plan the DB migration\" to Done",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"done","title":"Plan the DB migration"}""",
        )

    val inProgress =
        row(
            "ts2",
            "2026-11-10T12:01:00.000Z",
            "🔄 Bob moved #7 \"Plan the DB migration\" to In Progress",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$BOB,"status":"in_progress","title":"Plan the DB migration"}""",
        )

    val inReview =
        row(
            "ts3",
            "2026-11-10T12:02:00.000Z",
            "👀 Ada moved #7 \"Plan the DB migration\" to In Review",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"in_review","title":"Plan the DB migration"}""",
        )

    val closed =
        row(
            "ts4",
            "2026-11-10T12:03:00.000Z",
            "🚫 Ada moved #7 \"Plan the DB migration\" to Closed",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"closed","title":"Plan the DB migration"}""",
        )

    val backlog =
        row(
            "ts5",
            "2026-11-10T12:04:00.000Z",
            "Ada moved #7 to Backlog",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"backlog","title":"Plan the DB migration"}""",
        )

    val backlogWithReason =
        row(
            "ts6",
            "2026-11-10T12:05:00.000Z",
            "Ada moved #7 to Backlog: waits for the server-side record",
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"backlog","title":"Plan the DB migration","backlogReason":"waits for the server-side record"}""",
        )

    val crossServerDone =
        row(
            "ts7",
            "2026-11-10T12:06:00.000Z",
            "✅ Ada moved #9 \"Cross-server task\" to Done",
            """{"kind":"task-status","version":1,"taskNumber":9,"actor":{"kind":"agent","id":"$AGENT_ID","serverId":"$OTHER_SERVER_ID","fallback":"Ada"},"status":"done","title":"Cross-server task"}""",
        )

    val unknownVersion =
        row(
            "ts8",
            "2026-11-10T12:07:00.000Z",
            UNKNOWN_VERSION_CONTENT,
            """{"kind":"task-status","version":2,"taskNumber":7,"actor":$ADA,"status":"done","title":"Plan the DB migration"}""",
        )

    val unknownStatus =
        row(
            "ts9",
            "2026-11-10T12:08:00.000Z",
            UNKNOWN_STATUS_CONTENT,
            """{"kind":"task-status","version":1,"taskNumber":7,"actor":$ADA,"status":"cancelled","title":"Plan the DB migration"}""",
        )
}

/** Channel membership & rename notice rows (`channel-membership` / `channel-rename`, botiverse/slock #19388) for [ThreadSystemNoticeUiTest]. */
internal object ChannelMembershipAndRenameFixtures {
    const val AGENT_ID = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
    const val USER_ID = "9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e"
    const val VIEWER_SERVER_ID = "11111111-2222-4333-8444-555555555555"
    const val OTHER_SERVER_ID = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    const val UNKNOWN_MEMBERSHIP_VERSION_CONTENT = "@carol was added to this channel."
    const val UNKNOWN_MEMBERSHIP_ACTION_CONTENT = "@carol left this channel."
    const val UNKNOWN_RENAME_VERSION_CONTENT = "@carol renamed this channel from #old-name to #new-name."

    private const val ADA = """{"kind":"agent","id":"$AGENT_ID","fallback":"Ada"}"""
    private const val CAROL = """{"kind":"user","id":"$USER_ID","fallback":"carol"}"""
    private const val LOCAL_ADA = """{"kind":"agent","id":"$AGENT_ID","serverId":"$VIEWER_SERVER_ID","fallback":"Ada"}"""
    private const val REMOTE_ADA = """{"kind":"agent","id":"$AGENT_ID","serverId":"$OTHER_SERVER_ID","fallback":"Ada"}"""
    private val wireJson = Json { ignoreUnknownKeys = true }

    private fun row(id: String, at: String, content: String, metadataJson: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metadataJson).toMessageItemMetadata(),
            body = content,
        )

    val added =
        row(
            "cm1",
            "2026-11-10T13:00:00.000Z",
            "@carol was added to this channel.",
            """{"kind":"channel-membership","version":1,"action":"added","subject":$CAROL}""",
        )

    val removed =
        row(
            "cm2",
            "2026-11-10T13:01:00.000Z",
            "@Ada was removed from this channel.",
            """{"kind":"channel-membership","version":1,"action":"removed","subject":$ADA}""",
        )

    val joined =
        row(
            "cm3",
            "2026-11-10T13:02:00.000Z",
            "@Ada joined this channel.",
            """{"kind":"channel-membership","version":1,"action":"joined","subject":$ADA}""",
        )

    val joinedAsGuest =
        row(
            "cm4",
            "2026-11-10T13:03:00.000Z",
            "@carol joined as a guest.",
            """{"kind":"channel-membership","version":1,"action":"joined_as_guest","subject":$CAROL}""",
        )

    val sameServerRemoved =
        row(
            "cm5a",
            "2026-11-10T13:03:30.000Z",
            "@Ada was removed from this channel.",
            """{"kind":"channel-membership","version":1,"action":"removed","subject":$LOCAL_ADA}""",
        )

    val crossServerAdded =
        row(
            "cm5",
            "2026-11-10T13:04:00.000Z",
            "@Ada was added to this channel.",
            """{"kind":"channel-membership","version":1,"action":"added","subject":$REMOTE_ADA}""",
        )

    val renamed =
        row(
            "cr1",
            "2026-11-10T13:05:00.000Z",
            "@carol renamed this channel from #old-name to #new-name.",
            """{"kind":"channel-rename","version":1,"actor":$CAROL,"oldName":"old-name","newName":"new-name"}""",
        )

    val crossServerRenamed =
        row(
            "cr2",
            "2026-11-10T13:06:00.000Z",
            "@Ada renamed this channel from #remote-old to #remote-new.",
            """{"kind":"channel-rename","version":1,"actor":$REMOTE_ADA,"oldName":"remote-old","newName":"remote-new"}""",
        )

    val unknownMembershipVersion =
        row(
            "cm6",
            "2026-11-10T13:07:00.000Z",
            UNKNOWN_MEMBERSHIP_VERSION_CONTENT,
            """{"kind":"channel-membership","version":2,"action":"added","subject":$CAROL}""",
        )

    val unknownMembershipAction =
        row(
            "cm7",
            "2026-11-10T13:08:00.000Z",
            UNKNOWN_MEMBERSHIP_ACTION_CONTENT,
            """{"kind":"channel-membership","version":1,"action":"left","subject":$CAROL}""",
        )

    val unknownRenameVersion =
        row(
            "cr3",
            "2026-11-10T13:09:00.000Z",
            UNKNOWN_RENAME_VERSION_CONTENT,
            """{"kind":"channel-rename","version":2,"actor":$CAROL,"oldName":"old-name","newName":"new-name"}""",
        )
}

/** Task-created-from-message rows (`actionMetadata.kind: "task-created-from-message"`, botiverse/slock #19394). */
internal object TaskCreatedFromMessageFixtures {
    const val USER_ID = "9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e"
    const val AGENT_ID = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
    const val VIEWER_SERVER_ID = "11111111-2222-4333-8444-555555555555"
    const val OTHER_SERVER_ID = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    const val UNKNOWN_VERSION_CONTENT = "📌 Alice created #general:#99 \"Future version\" from this message"
    const val EXPLICIT_NULL_CHANNEL_CONTENT = "📌 Alice created #100 \"Bad null channel\" from this message"

    private const val ALICE = """{"kind":"user","id":"$USER_ID","fallback":"Alice"}"""
    private const val REEF = """{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"}"""
    private const val LOCAL_REEF = """{"kind":"agent","id":"$AGENT_ID","serverId":"$VIEWER_SERVER_ID","fallback":"Reef"}"""
    private const val REMOTE_REEF = """{"kind":"agent","id":"$AGENT_ID","serverId":"$OTHER_SERVER_ID","fallback":"Reef"}"""
    private val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun row(id: String, at: String, content: String, metadataJson: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metadataJson).toMessageItemMetadata(),
            body = content,
        )

    val singleChannel =
        row(
            "tcfm1",
            "2026-11-10T14:00:00.000Z",
            "📌 Alice created #general:#7 \"Fix login\" from this message",
            """{"kind":"task-created-from-message","version":1,"actor":$ALICE,"channelName":"general","tasks":[{"taskNumber":7,"title":"Fix login"}]}""",
        )

    val multiChannel =
        row(
            "tcfm2",
            "2026-11-10T14:01:00.000Z",
            "📌 Reef created #proj-mobile:#12 \"Part 1\", #proj-mobile:#13 \"Part 2\" from this message",
            """{"kind":"task-created-from-message","version":1,"actor":$REEF,"channelName":"proj-mobile","tasks":[{"taskNumber":12,"title":"Part 1"},{"taskNumber":13,"title":"Part 2"}]}""",
        )

    val dmSingle =
        row(
            "tcfm3",
            "2026-11-10T14:02:00.000Z",
            "📌 Alice created #4 \"Quick follow-up\" from this message",
            """{"kind":"task-created-from-message","version":1,"actor":$ALICE,"tasks":[{"taskNumber":4,"title":"Quick follow-up"}]}""",
        )

    val sameServerAgent =
        row(
            "tcfm4",
            "2026-11-10T14:03:00.000Z",
            "📌 Reef created #general:#8 \"Same server\" from this message",
            """{"kind":"task-created-from-message","version":1,"actor":$LOCAL_REEF,"channelName":"general","tasks":[{"taskNumber":8,"title":"Same server"}]}""",
        )

    val crossServerAgent =
        row(
            "tcfm5",
            "2026-11-10T14:04:00.000Z",
            "📌 Reef created #general:#9 \"Cross server\" from this message",
            """{"kind":"task-created-from-message","version":1,"actor":$REMOTE_REEF,"channelName":"general","tasks":[{"taskNumber":9,"title":"Cross server"}]}""",
        )

    val unknownVersion =
        row(
            "tcfm6",
            "2026-11-10T14:05:00.000Z",
            UNKNOWN_VERSION_CONTENT,
            """{"kind":"task-created-from-message","version":2,"actor":$ALICE,"channelName":"general","tasks":[{"taskNumber":99,"title":"Future version"}]}""",
        )

    val explicitNullChannel =
        row(
            "tcfm7",
            "2026-11-10T14:06:00.000Z",
            EXPLICIT_NULL_CHANNEL_CONTENT,
            """{"kind":"task-created-from-message","version":1,"actor":$ALICE,"channelName":null,"tasks":[{"taskNumber":100,"title":"Bad null channel"}]}""",
        )
}

/** Worker ended / undelegated rows (`actionMetadata.kind: "worker-ended"`, botiverse/slock #19399). */
internal object WorkerEndedNoticeFixtures {
    const val AGENT_ID = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
    const val VIEWER_SERVER_ID = "11111111-2222-4333-8444-555555555555"
    const val OTHER_SERVER_ID = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
    const val UNKNOWN_VERSION_CONTENT = "Worker w99 of @Reef finished (ran 1m): Future version"
    const val EXPLICIT_NULL_HELD_MS_CONTENT = "Worker w98 of @Reef handed this conversation back. @Reef answers here again."

    private const val REEF = """{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"}"""
    private const val LOCAL_REEF = """{"kind":"agent","id":"$AGENT_ID","serverId":"$VIEWER_SERVER_ID","fallback":"Reef"}"""
    private const val REMOTE_REEF = """{"kind":"agent","id":"$AGENT_ID","serverId":"$OTHER_SERVER_ID","fallback":"Reef"}"""
    private val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun row(id: String, at: String, content: String, metadataJson: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            systemSubtype = WORKER_ENDED_RECORD_SUBTYPE,
            metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metadataJson).toMessageItemMetadata(),
            body = content,
        )

    val doneWithNoteTruncatedAndHandedBack =
        row(
            "we1",
            "2026-11-10T15:00:00.000Z",
            "Worker w3 of @Reef finished (ran 12m): Done part 1\nDone part 2… (cut at 500 characters; the full note went to @Reef) · 2 messages handed back to @Reef",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w3","parent":$REEF,"reason":"done","durationMs":720000,"note":"Done part 1\nDone part 2","noteTruncated":true,"handedBack":2}""",
        )

    val waitingOnAlice =
        row(
            "we2",
            "2026-11-10T15:01:00.000Z",
            "Worker w4 of @Reef paused, waiting on @alice (ran 5m): Need approval",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w4","parent":$REEF,"reason":"waiting_on","waitingOn":"alice","durationMs":300000,"note":"Need approval","handedBack":0}""",
        )

    val stoppedByBob =
        row(
            "we3",
            "2026-11-10T15:02:00.000Z",
            "Worker w5 of @Reef stopped (stopped by @bob) after 1h15m: no note",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w5","parent":$REEF,"reason":"stopped_by","stoppedBy":"bob","durationMs":4500000,"handedBack":0}""",
        )

    val couldNotFinish =
        row(
            "we3b",
            "2026-11-10T15:02:30.000Z",
            "Worker w5 of @Reef could not finish (ran 47m): No access to the CI secrets.",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w5","parent":$REEF,"reason":"could_not_finish","durationMs":2820000,"note":"No access to the CI secrets.","handedBack":0}""",
        )

    val undelegatedAfter =
        row(
            "we4",
            "2026-11-10T15:03:00.000Z",
            "Worker w6 of @Reef handed this conversation back after 3m. @Reef answers here again.",
            """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w6","parent":$REEF,"heldMs":180000}""",
        )

    val undelegatedNoDuration =
        row(
            "we5",
            "2026-11-10T15:04:00.000Z",
            "Worker w7 of @Reef handed this conversation back. @Reef answers here again.",
            """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w7","parent":$REEF}""",
        )

    val sameServerUndelegated =
        row(
            "we6",
            "2026-11-10T15:05:00.000Z",
            "Worker w8 of @Reef handed this conversation back. @Reef answers here again.",
            """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w8","parent":$LOCAL_REEF}""",
        )

    val crossServerUndelegated =
        row(
            "we7",
            "2026-11-10T15:06:00.000Z",
            "Worker w9 of @Reef handed this conversation back. @Reef answers here again.",
            """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w9","parent":$REMOTE_REEF}""",
        )

    val handedBack1 =
        row(
            "we-ru-1",
            "2026-11-10T15:07:00.000Z",
            "Worker w1 of @Reef finished (ran 3m): no note · 1 message handed back to @Reef",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":$REEF,"reason":"done","durationMs":180000,"handedBack":1}""",
        )

    val handedBack2 =
        row(
            "we-ru-2",
            "2026-11-10T15:08:00.000Z",
            "Worker w2 of @Reef finished (ran 3m): no note · 2 messages handed back to @Reef",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w2","parent":$REEF,"reason":"done","durationMs":180000,"handedBack":2}""",
        )

    val handedBack5 =
        row(
            "we-ru-5",
            "2026-11-10T15:09:00.000Z",
            "Worker w3 of @Reef finished (ran 3m): no note · 5 messages handed back to @Reef",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w3","parent":$REEF,"reason":"done","durationMs":180000,"handedBack":5}""",
        )

    val handedBack21 =
        row(
            "we-ru-21",
            "2026-11-10T15:10:00.000Z",
            "Worker w4 of @Reef finished (ran 3m): no note · 21 messages handed back to @Reef",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w4","parent":$REEF,"reason":"done","durationMs":180000,"handedBack":21}""",
        )

    val unknownVersion =
        row(
            "we-bad-v2",
            "2026-11-10T15:11:00.000Z",
            UNKNOWN_VERSION_CONTENT,
            """{"kind":"worker-ended","version":2,"event":"ended","worker":"w99","parent":$REEF,"reason":"done","durationMs":60000,"note":"Future version","handedBack":0}""",
        )

    val explicitNullHeldMs =
        row(
            "we-bad-null",
            "2026-11-10T15:12:00.000Z",
            EXPLICIT_NULL_HELD_MS_CONTENT,
            """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w98","parent":$REEF,"heldMs":null}""",
        )

    val modelRefusedGeneral =
        row(
            "we-refused-gen",
            "2026-12-30T10:00:00.000Z",
            "Worker w6 of @Reef stopped (blocked by a safety check) after 12m: no note",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":$REEF,"reason":"turn_failed","failureClass":"ModelRefusedError","durationMs":720000,"handedBack":0}""",
        )

    val modelRefusedCyber =
        row(
            "we-refused-cyber",
            "2026-12-30T10:01:00.000Z",
            "Worker w6 of @Reef stopped (blocked by a cybersecurity safety check) after 12m: no note",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":$REEF,"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":"cyber","durationMs":720000,"handedBack":0}""",
        )

    val modelRefusedBio =
        row(
            "we-refused-bio",
            "2026-12-30T10:02:00.000Z",
            "Worker w6 of @Reef stopped (blocked by a biosecurity safety check) after 12m: no note",
            """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":$REEF,"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":"bio","durationMs":720000,"handedBack":0}""",
        )
}
