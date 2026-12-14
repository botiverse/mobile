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
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageRow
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

    private fun ComposeUiTest.rows(vararg lines: RaftThreadMessageItem, names: ThreadActionCardNameLookup = ThreadActionCardNameLookup.None) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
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
