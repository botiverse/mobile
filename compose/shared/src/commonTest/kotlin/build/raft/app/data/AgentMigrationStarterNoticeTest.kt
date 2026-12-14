package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/**
 * The migration starter notice's stored text, as botiverse/slock
 * `packages/server/src/services/agentMigrationStarterNotice.ts` `agentMigrationStarterNoticeText`
 * writes it (English line, Chinese line, bilingual support ref), and every shape the App must
 * leave as stored (#proj-mobile:#644).
 */
class AgentMigrationStarterNoticeTest {
    private val completed = "agent.migration_completed_starter_notice"
    private val english = "Migration completed: Otter moved from laptop to Raft Cloud, in 2 min."
    private val chinese = "迁移完成：Otter 已从 laptop 迁移到 Raft Cloud，用时 2 分钟。"
    private val support = "Migration support ref / 迁移支持编号: mig_7f3a"
    private val body = listOf(english, chinese, support).joinToString("\n")

    @Test
    fun splitsEachStarterSubtypeAndAbsentSubtypeWithEmptyMetadata() {
        for (subtype in AGENT_MIGRATION_STARTER_NOTICE_SUBTYPES) {
            val notice = readAgentMigrationStarterNotice(subtype, body)
            assertEquals(AgentMigrationStarterNotice(english, chinese, "mig_7f3a"), notice, subtype)
        }
        // Rows without a systemSubtype (or with empty metadata) also match the exact 3-line shape.
        assertEquals(AgentMigrationStarterNotice(english, chinese, "mig_7f3a"), readAgentMigrationStarterNotice(null, body))
        assertEquals(AgentMigrationStarterNotice(english, chinese, "mig_7f3a"), readAgentMigrationStarterNotice(null, body, emptyMap()))
        assertEquals(
            setOf(
                "agent.migration_completed_starter_notice",
                "agent.migration_failed_starter_notice",
                "agent.migration_canceled_starter_notice",
            ),
            AGENT_MIGRATION_STARTER_NOTICE_SUBTYPES,
        )
    }

    @Test
    fun picksChineseForEveryChineseUiLanguageAndEnglishOtherwise() {
        val notice = requireNotNull(readAgentMigrationStarterNotice(completed, body))
        for (tag in listOf("zh-CN", "zh-TW", "zh-cn", "zh-tw", "zh", "zh-Hant", "zh_CN")) {
            assertEquals(chinese, notice.sentenceFor(tag), tag)
            assertTrue(isChineseDisplayLocale(tag), tag)
        }
        for (tag in listOf("en", "ja", "ko", "es", "pt-BR", "ru", "", "zha")) {
            assertEquals(english, notice.sentenceFor(tag), tag)
            assertFalse(isChineseDisplayLocale(tag), tag)
        }
    }

    @Test
    fun aFailedNoticeWithReasonAndRetryKeepsItsWholeSentencesAndTakesRefAfterLastSeparator() {
        val failedEnglish =
            "Migration failed: Otter's move from laptop to Raft Cloud did not complete. Reason: the computer went offline (machine_offline). It is still on laptop."
        val failedChinese = "迁移失败：Otter 从 laptop 到 Raft Cloud 的迁移没有完成。原因：计算机离线（machine_offline）。它仍在 laptop 上。"
        val notice =
            readAgentMigrationStarterNotice(
                "agent.migration_failed_starter_notice",
                "$failedEnglish\n$failedChinese\nMigration support ref / 迁移支持编号: mig_9",
            )
        assertEquals(AgentMigrationStarterNotice(failedEnglish, failedChinese, "mig_9"), notice)
        // Matches web `legacyMigrationNotice.ts` `lastIndexOf(": ")`: ref is what follows the last ": ".
        val lastSepNotice =
            readAgentMigrationStarterNotice(
                "agent.migration_failed_starter_notice",
                "$failedEnglish\n$failedChinese\nMigration support ref / 迁移支持编号: extra: mig_9",
            )
        assertEquals(AgentMigrationStarterNotice(failedEnglish, failedChinese, "mig_9"), lastSepNotice)
    }

    @Test
    fun anythingElseStaysAsStored() {
        // Non-starter subtype (empty or another kind).
        assertNull(readAgentMigrationStarterNotice("", body))
        assertNull(readAgentMigrationStarterNotice("agent.migration_completed_receipt", body))
        assertNull(readAgentMigrationStarterNotice("agent.migration_receipt", body))
        assertNull(readAgentMigrationStarterNotice("task.lifecycle_thread", body))
        // Non-empty metadata (system-notice or any other metadata).
        assertNull(readAgentMigrationStarterNotice(completed, body, mapOf("kind" to "system-notice", "version" to "1")))
        assertNull(readAgentMigrationStarterNotice(null, body, mapOf("systemNotice.lines" to "[]")))
        assertNull(readAgentMigrationStarterNotice(completed, body, mapOf("ref" to "mig_7f3a")))
        // Wrong number of lines.
        assertNull(readAgentMigrationStarterNotice(completed, null))
        assertNull(readAgentMigrationStarterNotice(completed, ""))
        assertNull(readAgentMigrationStarterNotice(completed, english))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$support"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\n$support\nextra"))
        assertNull(readAgentMigrationStarterNotice(completed, "$body\n"))
        // Third line is not the support ref.
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\nSupport ref: mig_7f3a"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\n $support"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$support\n$chinese"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\nMigration support ref / 迁移支持编号"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\nMigration support ref / 迁移支持编号:"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n$chinese\nMigration support ref / 迁移支持编号: "))
        // A blank sentence.
        assertNull(readAgentMigrationStarterNotice(completed, "\n$chinese\n$support"))
        assertNull(readAgentMigrationStarterNotice(completed, "$english\n  \n$support"))
    }
}
