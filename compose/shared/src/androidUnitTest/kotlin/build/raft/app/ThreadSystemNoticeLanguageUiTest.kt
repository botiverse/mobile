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
import build.raft.app.data.TaskAssignmentNoticeParty
import build.raft.app.data.TaskAssignmentPartyType
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadTaskTitlesByNumber
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageFold
import build.raft.app.thread.ThreadSystemMessageRow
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
 * System lines shown in the reader's language instead of their stored text (#proj-mobile:#644,
 * botiverse/slock #19078), through the timeline's system-line branch ([ThreadSystemMessageRow]):
 * - a legacy migration starter notice (stored in English and Chinese with no metadata,
 *   `legacyMigrationNotice.ts`) shows the reader's sentence and the support ref under a localized
 *   label; any near miss or row carrying metadata stays as stored;
 * - a task claim, release, or unassign line is written from its `task-assignment` structure when
 *   `previousAssignee` was recorded, the task title is loaded, and required party names resolve;
 *   otherwise the entire row falls back to stored English content.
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

    private fun ComposeUiTest.rows(
        vararg lines: RaftThreadMessageItem,
        taskTitles: Map<Int, String> = emptyMap(),
        names: ThreadActionCardNameLookup = ThreadActionCardNameLookup.None,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
                LocalThreadTaskTitlesByNumber provides taskTitles,
                LocalThreadActionCardNames provides names,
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
    fun starterNoticeWithoutSubtypeSplitsTheExactThreeLineShape() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(SystemNoticeLanguageFixtures.completed.copy(id = "m-nosub", systemSubtype = null))
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH + "\n迁移支持编号：mig_7f3a"), useUnmergedTree = true).assertExists()
            onNode(hasText("Migration completed", substring = true), useUnmergedTree = true).assertDoesNotExist()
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
    fun malformedOrMetadataBearingStarterNoticeStaysAsStored() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val withMetadata =
                SystemNoticeLanguageFixtures.completed.copy(
                    id = "m-meta",
                    metadata = mapOf("kind" to "system-notice", "version" to "99"),
                )
            rows(SystemNoticeLanguageFixtures.malformed, withMetadata)
            onNode(hasText("迁移支持编号：", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText(SystemNoticeLanguageFixtures.malformed.body, useUnmergedTree = true).assertExists()
            onNodeWithText(withMetadata.body, useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimReleaseAndUnassignLinesInEnglish() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            rows(f.took, f.tookFrom, f.released, f.unassigned, taskTitles = mapOf(51 to "Ship it"))
            onNodeWithText("📌 Otter took #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter took #51 \"Ship it\" from Bob", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter released #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter unassigned #51 \"Ship it\"", useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimReleaseAndUnassignLinesInChinese() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            rows(f.took, f.tookFrom, f.released, f.unassigned, taskTitles = mapOf(51 to "Ship it"))
            onNodeWithText("📌 Otter 认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter 从 Bob 那里认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter 取消认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter 取消了 #51「Ship it」的指派", useUnmergedTree = true).assertExists()
            onNode(hasText("took", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("unassigned", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("released", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun claimReleaseAndUnassignLinesInJapanese() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            rows(f.took, f.tookFrom, f.released, f.unassigned, taskTitles = mapOf(51 to "Ship it"))
            onNodeWithText("📌 Otter が #51「Ship it」を担当しました", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter が Bob から #51「Ship it」を引き継ぎました", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter が #51「Ship it」の担当をやめました", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter が #51「Ship it」の割り当てを解除しました", useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimAndUnassignFallBackToStoredEnglishWhenTaskTitleIsNotLoaded() =
        runRobolectricComposeUiTest {
            val f = SystemNoticeLanguageFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            // Missing task title -> entire row keeps stored English text (never a title-less sentence).
            rows(f.took, f.tookFrom, f.released, f.unassigned, taskTitles = emptyMap())
            onNodeWithText("📌 Otter took #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter took #51 \"Ship it\" from @bob", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter released #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter unassigned #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNode(hasText("认领", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("指派", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun claimReleaseAndUnassignFallBackToStoredEnglishWhenBlankTitleOrUnrecordedPreviousAssigneeOrMissingName() =
        runRobolectricComposeUiTest {
            val h = ThreadTaskHandoffFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType

            val blankTitleLine =
                h.line("t-blank", "2026-11-10T11:29:00.000Z", h.otter, h.otter, previousAssignee = null, previousAssigneeRecorded = true, taskNumber = 52)
                    .copy(body = "📌 Otter took #52 \"Blank\"")
            val unrecordedClaim =
                h.line("t-old", "2026-11-10T11:30:00.000Z", h.otter, h.otter, previousAssigneeRecorded = false)
            val unrecordedClear =
                h.line("u-old", "2026-11-10T11:31:00.000Z", h.otter, null, previousAssigneeRecorded = false)
            val nameless = TaskAssignmentNoticeParty(TaskAssignmentPartyType.Agent, "agent-anon", null, null)
            val namelessActor =
                h.line("t-anon", "2026-11-10T11:32:00.000Z", nameless, nameless, previousAssignee = null, previousAssigneeRecorded = true)
                    .copy(body = "📌 Anon took #51 \"Ship it\"")
            val namelessPrev =
                h.line("t-anon-prev", "2026-11-10T11:33:00.000Z", h.otter, h.otter, previousAssignee = nameless, previousAssigneeRecorded = true)
                    .copy(body = "📌 Otter took #51 \"Ship it\" from @anon")

            rows(
                blankTitleLine,
                unrecordedClaim,
                unrecordedClear,
                namelessActor,
                namelessPrev,
                taskTitles = mapOf(51 to "Ship it", 52 to "   "),
            )
            onNodeWithText("📌 Otter took #52 \"Blank\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter took #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter unassigned #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Anon took #51 \"Ship it\"", useUnmergedTree = true).assertExists()
            onNodeWithText("📌 Otter took #51 \"Ship it\" from @anon", useUnmergedTree = true).assertExists()
            onNode(hasText("认领", substring = true), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("指派", substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun assignmentLinePrefersRosterNameOverMetadataDisplayNameAndHandle() =
        runRobolectricComposeUiTest {
            val h = ThreadTaskHandoffFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val namelessPrev = TaskAssignmentNoticeParty(TaskAssignmentPartyType.User, "user-prev-roster", null, null)
            val tookFrom =
                h.line("t-roster", "2026-11-10T11:40:00.000Z", h.otter, h.otter, previousAssignee = namelessPrev, previousAssigneeRecorded = true)
            val roster =
                ThreadActionCardNameLookup { kind, id ->
                    when {
                        kind == ThreadActionCardEntityKind.Agent && id == h.otter.id -> "Otter 新名字"
                        kind == ThreadActionCardEntityKind.Human && id == namelessPrev.id -> "名册用户"
                        else -> null
                    }
                }
            rows(tookFrom, taskTitles = mapOf(51 to "Ship it"), names = roster)
            onNodeWithText("📌 Otter 新名字 从 名册用户 那里认领了 #51「Ship it」", useUnmergedTree = true).assertExists()
        }

    @Test
    fun systemNoticePrecedenceBeatsLegacyThreeLineMigrationSplit() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val systemNoticeMeta =
                wireJson.decodeFromString(
                    WireActionCardMetadata.serializer(),
                    """
                    {
                      "kind": "system-notice",
                      "version": 1,
                      "lines": [
                        {
                          "key": "systemNotice.migration.supportRef",
                          "text": {
                            "en": "Migration support ref: {ref}",
                            "zh-cn": "结构化支持编号：{ref}"
                          },
                          "params": { "ref": "mig_v1" }
                        }
                      ]
                    }
                    """.trimIndent(),
                ).toMessageItemMetadata()
            val row =
                SystemNoticeLanguageFixtures.completed.copy(
                    id = "m-v1",
                    metadata = systemNoticeMeta,
                )
            rows(row)
            onNodeWithText("结构化支持编号：mig_v1", useUnmergedTree = true).assertExists()
            onNode(hasText(SystemNoticeLanguageFixtures.COMPLETED_ZH, substring = true), useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun claimAndStatusMoveFoldAsPureTaskUpdatesInEnglish() =
        runRobolectricComposeUiTest {
            val folds = threadSystemMessageFolds(listOf(SystemNoticeLanguageFixtures.took, TaskStatusNoticeFixtures.inProgress))
            val summary = folds[0] as ThreadSystemMessageFold.Summary

            setContent {
                RaftDesignSystemTheme {
                    RaftText(text = threadSystemMessageGroupSummary(summary))
                }
            }
            onNodeWithText("There are 2 task updates", useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimAndStatusMoveFoldAsPureTaskUpdatesInSimplifiedChinese() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val folds = threadSystemMessageFolds(listOf(SystemNoticeLanguageFixtures.took, TaskStatusNoticeFixtures.inProgress))
            val summary = folds[0] as ThreadSystemMessageFold.Summary

            setContent {
                RaftDesignSystemTheme {
                    RaftText(text = threadSystemMessageGroupSummary(summary))
                }
            }
            onNodeWithText("有 2 条任务更新", useUnmergedTree = true).assertExists()
        }

    @Test
    fun claimReleaseAndUnassignFallBackToNoticeTitleWhenLiveTaskTitleIsMissingAndPreferLiveWhenPresent() =
        runRobolectricComposeUiTest {
            val h = ThreadTaskHandoffFixtures
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val tookWithTitle =
                h.line(
                    "t-title",
                    "2026-11-10T11:50:00.000Z",
                    h.otter,
                    h.otter,
                    previousAssignee = null,
                    previousAssigneeRecorded = true,
                    taskNumber = 61,
                    title = "Carried fallback title",
                )
            val releasedWithTitle =
                h.line(
                    "u-title",
                    "2026-11-10T11:51:00.000Z",
                    h.otter,
                    null,
                    previousAssignee = h.otter,
                    previousAssigneeRecorded = true,
                    taskNumber = 62,
                    title = "Old stored title",
                )
            // Task #61 has blank live title -> uses carried notice.title; task #62 has live title -> prefers live.
            rows(
                tookWithTitle,
                releasedWithTitle,
                taskTitles = mapOf(61 to "   ", 62 to "Live renamed title"),
            )
            onNodeWithText("📌 Otter 认领了 #61「Carried fallback title」", useUnmergedTree = true).assertExists()
            onNodeWithText("🔓 Otter 取消认领了 #62「Live renamed title」", useUnmergedTree = true).assertExists()
            onNode(hasText("Old stored title", substring = true), useUnmergedTree = true).assertDoesNotExist()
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
    val took = f.line("t1", "2026-11-10T10:51:00.000Z", f.otter, f.otter, previousAssignee = null, previousAssigneeRecorded = true)
    val tookFrom =
        f.line("t2", "2026-11-10T11:00:00.000Z", f.otter, f.otter, previousAssignee = f.bob, previousAssigneeRecorded = true)
            .copy(body = "📌 Otter took #51 \"Ship it\" from @bob")
    val released =
        f.line("u1", "2026-11-10T11:10:00.000Z", f.otter, null, previousAssignee = f.otter, previousAssigneeRecorded = true)
            .copy(body = "🔓 Otter released #51 \"Ship it\"")
    val unassigned = f.line("u2", "2026-11-10T11:20:00.000Z", f.otter, null, previousAssignee = f.xx, previousAssigneeRecorded = true)

    val all = listOf(completed, failed, took, tookFrom, released, unassigned)
}
