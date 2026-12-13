package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadTaskTitlesByNumber
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageRow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * System lines shown in the reader's language instead of their stored text (#proj-mobile:#644),
 * through the timeline's system-line branch ([ThreadSystemMessageRow]):
 * - a migration starter notice (stored in English and Chinese, botiverse/slock
 *   `agentMigrationStarterNotice.ts`) shows the reader's sentence and the support ref under a
 *   localized label; a malformed body stays as stored;
 * - a task claim or unassign line is written from its `task-assignment` structure.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadSystemNoticeLanguageUiTest {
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

    private fun ComposeUiTest.rows(vararg lines: RaftThreadMessageItem, taskTitles: Map<Int, String> = emptyMap()) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
                LocalThreadTaskTitlesByNumber provides taskTitles,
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

    @Test
    fun starterNoticeShowsEnglishSentenceAndLabelledRefInEnglish() =
        runRobolectricComposeUiTest {
            rows(SystemNoticeLanguageFixtures.completed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_EN + "\nMigration support ref: mig_7f3a"), useUnmergedTree = true).assertExists()
            onNode(hasText("迁移完成", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun starterNoticeShowsChineseSentenceInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.completed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH + "\n迁移支持编号：mig_7f3a"), useUnmergedTree = true).assertExists()
            onNode(hasText("Migration completed", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun starterNoticeShowsTheChineseSentenceInTraditionalChineseToo() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.TraditionalChinese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.completed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH + "\n遷移支援編號：mig_7f3a"), useUnmergedTree = true).assertExists()
            onNode(hasText("Migration completed", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun starterNoticeShowsEnglishInOtherLanguages() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.completed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_EN + "\n移行サポート番号：mig_7f3a"), useUnmergedTree = true).assertExists()
        }

    @Test
    fun expandedStarterNoticeKeepsTheLocalizedText() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.completed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH, substring = true), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH + "\n迁移支持编号：mig_7f3a", substring = true), useUnmergedTree = true).assertExists()
            onNode(hasText("Migration support ref /", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun malformedStarterNoticeStaysAsStored() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.malformed)
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_EN, substring = true), useUnmergedTree = true).assertExists()
            onNode(hasText("迁移支持编号：", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun claimAndUnassignLinesInEnglish() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            rows(f.took, f.tookFrom, f.unassigned, f.unassignedFrom, taskTitles = mapOf(51 to "Ship it"))
            onNodeWithText("📌 Otter took #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter took #51 \"Ship it\" from Bob", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter unassigned #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter removed xxchan from #51 \"Ship it\"", useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimAndUnassignLinesInChineseTakeTheTitleFromTheStoredLineWhenTheConversationDoesNotKnowIt() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val noQuotedTitle = f.took.copy(id = "t3", body = "📌 Otter took #51")
            rows(f.took, f.tookFrom, f.unassigned, f.unassignedFrom, noQuotedTitle)
            onNodeWithText("📌 Otter 认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter 从 Bob 手里认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter 取消了 #51「Ship it」 的指派", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter 取消了 xxchan 在 #51「Ship it」 上的指派", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter 认领了 #51", useUnmergedTree = true).assertExists()
            onNode(hasText("took", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }
}

/** The lines [ThreadSystemNoticeLanguageUiTest] and its screenshots draw. */
internal object SystemNoticeLanguageFixtures {
    const val COMPLETED_EN = "Migration completed: Otter moved from laptop to Raft Cloud, in 2 min."
    const val COMPLETED_ZH = "迁移完成：Otter 已从 laptop 迁移到 Raft Cloud，用时 2 分钟。"
    const val FAILED_EN = "Migration failed: Otter's move from laptop to Raft Cloud did not complete. It is still on laptop."
    const val FAILED_ZH = "迁移失败：Otter 从 laptop 到 Raft Cloud 的迁移没有完成。它仍在 laptop 上。"

    private fun starter(id: String, at: String, subtype: String, body: String) =
        RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "system",
            timestampLabel = at,
            messageType = "system",
            systemSubtype = subtype,
            body = body,
        )

    val completed =
        starter(
            "m1",
            "2026-11-10T08:00:00.000Z",
            "agent.migration_completed_starter_notice",
            "$COMPLETED_EN\n$COMPLETED_ZH\nMigration support ref / 迁移支持编号: mig_7f3a",
        )
    val failed =
        starter(
            "m2",
            "2026-11-10T09:00:00.000Z",
            "agent.migration_failed_starter_notice",
            "$FAILED_EN\n$FAILED_ZH\nMigration support ref / 迁移支持编号: mig_8b2c",
        )

    /** Four lines: not the shape the server writes, so it stays as stored. */
    val malformed =
        starter(
            "m3",
            "2026-11-10T10:00:00.000Z",
            "agent.migration_completed_starter_notice",
            "$COMPLETED_EN\n$COMPLETED_ZH\nMigration support ref / 迁移支持编号: mig_7f3a\nextra",
        )

    private val f = ThreadTaskHandoffFixtures
    val took = f.line("t1", "2026-11-10T10:51:00.000Z", f.otter, f.otter)
    val tookFrom = f.line("t2", "2026-11-10T11:00:00.000Z", f.otter, f.otter, previousAssignee = f.bob)
    val unassigned = f.line("u1", "2026-11-10T11:10:00.000Z", f.otter, null, previousAssignee = f.otter)
    val unassignedFrom = f.line("u2", "2026-11-10T11:20:00.000Z", f.otter, null, previousAssignee = f.xx)

    val all = listOf(completed, failed, took, tookFrom, unassigned, unassignedFrom)
}
