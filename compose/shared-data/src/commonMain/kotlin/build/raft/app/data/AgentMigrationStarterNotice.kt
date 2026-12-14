package build.raft.app.data

/*
 * The DM line that tells whoever started an agent migration how it ended (botiverse/slock
 * `packages/server/src/services/agentMigrationStarterNotice.ts` `agentMigrationStarterNoticeText`).
 * The server writes it in both languages, one per line, with no metadata:
 *
 *   Migration completed: Otter moved from laptop to Raft Cloud, in 2 min.
 *   迁移完成：Otter 已从 laptop 迁移到 Raft Cloud，用时 2 分钟。
 *   Migration support ref / 迁移支持编号: mig_abc123
 *
 * Until the server sends one language per reader, the App shows only the line in the reader's
 * language and the support ref under its own label. Anything that does not have exactly this
 * shape is shown as stored.
 */

/** The `systemSubtype`s of the three starter notices (server `STARTER_NOTICE_SUBTYPES`). */
val AGENT_MIGRATION_STARTER_NOTICE_SUBTYPES: Set<String> =
    setOf(
        "agent.migration_completed_starter_notice",
        "agent.migration_failed_starter_notice",
        "agent.migration_canceled_starter_notice",
    )

/** The third line's fixed start (server `supportLine`). */
const val AGENT_MIGRATION_SUPPORT_REF_PREFIX: String = "Migration support ref / "

/** The separator before the support ref on the third line (web `legacyMigrationNotice.ts`). */
const val AGENT_MIGRATION_SUPPORT_REF_SEPARATOR: String = ": "

/** A starter notice split into its parts. */
data class AgentMigrationStarterNotice(
    /** The English sentence (line 1). */
    val english: String,
    /** The Simplified Chinese sentence (line 2). */
    val chinese: String,
    /** The support ref, without its bilingual label. */
    val supportRef: String,
) {
    /** The sentence for a reader whose UI language is [displayLocale] (`zh-cn`, `zh-TW`, `en`, …): Chinese for any `zh*`, else English. */
    fun sentenceFor(displayLocale: String): String = if (isChineseDisplayLocale(displayLocale)) chinese else english
}

/** Whether a UI language tag (`zh-cn`, `zh-TW`, `zh-Hant`, `zh`) is Chinese. */
fun isChineseDisplayLocale(displayLocale: String): Boolean {
    val tag = displayLocale.trim().lowercase()
    return tag == "zh" || tag.startsWith("zh-") || tag.startsWith("zh_")
}

/**
 * The legacy starter notice in [body], or null (show [body] as stored) unless all hold
 * (botiverse/slock #19078 `legacyMigrationNotice.ts`):
 * - [metadata] is empty (no `system-notice` or other structured metadata);
 * - when [systemSubtype] is present, it is one of [AGENT_MIGRATION_STARTER_NOTICE_SUBTYPES];
 * - [body] is exactly three `\n`-separated lines (no trailing newline, no 2- or 4-line body);
 * - lines 1 and 2 are non-blank;
 * - line 3 starts with [AGENT_MIGRATION_SUPPORT_REF_PREFIX] and has a non-blank ref after its last
 *   [AGENT_MIGRATION_SUPPORT_REF_SEPARATOR] (`": "`) at or after that prefix.
 */
fun readAgentMigrationStarterNotice(
    systemSubtype: String?,
    body: String?,
    metadata: Map<String, String> = emptyMap(),
): AgentMigrationStarterNotice? {
    if (body == null) return null
    if (metadata.isNotEmpty()) return null
    if (systemSubtype != null && systemSubtype !in AGENT_MIGRATION_STARTER_NOTICE_SUBTYPES) return null
    val lines = body.split('\n')
    if (lines.size != 3) return null
    val english = lines[0]
    val chinese = lines[1]
    val supportLine = lines[2]
    if (english.isBlank() || chinese.isBlank()) return null
    if (!supportLine.startsWith(AGENT_MIGRATION_SUPPORT_REF_PREFIX)) return null
    val labelEnd = supportLine.lastIndexOf(AGENT_MIGRATION_SUPPORT_REF_SEPARATOR)
    if (labelEnd < AGENT_MIGRATION_SUPPORT_REF_PREFIX.length) return null
    val ref = supportLine.substring(labelEnd + AGENT_MIGRATION_SUPPORT_REF_SEPARATOR.length).trim()
    if (ref.isEmpty()) return null
    return AgentMigrationStarterNotice(english = english, chinese = chinese, supportRef = ref)
}
