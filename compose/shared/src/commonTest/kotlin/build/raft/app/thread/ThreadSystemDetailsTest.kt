package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The expanded system line's details (`expandedSystemDetails`): a generic system notice's shape
 * keys (`kind: "system-notice"`, `version`; botiverse/slock #19029) are not listed; other keys,
 * and `kind` / `version` of anything else, still are.
 */
class ThreadSystemDetailsTest {
    private fun system(metadata: Map<String, String>, eventType: String? = null) =
        RaftThreadMessageItem(
            id = "s1",
            authorId = "system",
            authorName = "system",
            messageType = "system",
            systemEventType = eventType,
            metadata = metadata,
            body = "Something happened",
        )

    @Test
    fun systemNoticeShapeKeysAreLeftOut() {
        val notice = system(mapOf("kind" to "system-notice", "version" to "1", "ref" to "abc"))
        assertEquals("ref: abc", notice.expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "system-notice", "version" to "1")).expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "task-status", "version" to "1")).expandedSystemDetails())
        assertEquals("ref: abc", system(mapOf("kind" to "task-status", "version" to "2", "ref" to "abc")).expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "channel-membership", "version" to "1")).expandedSystemDetails())
        assertEquals("ref: abc", system(mapOf("kind" to "channel-membership", "version" to "1", "ref" to "abc")).expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "channel-rename", "version" to "1")).expandedSystemDetails())
        assertEquals("ref: abc", system(mapOf("kind" to "channel-rename", "version" to "1", "ref" to "abc")).expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "task-created-from-message", "version" to "1")).expandedSystemDetails())
        assertEquals("ref: abc", system(mapOf("kind" to "task-created-from-message", "version" to "1", "ref" to "abc")).expandedSystemDetails())
        assertEquals("", system(mapOf("kind" to "worker-ended", "version" to "1")).expandedSystemDetails())
        assertEquals("ref: abc", system(mapOf("kind" to "worker-ended", "version" to "1", "ref" to "abc")).expandedSystemDetails())
        assertEquals(
            "Type: agent.notice\nref: abc",
            system(mapOf("kind" to "system-notice", "version" to "1", "ref" to "abc"), eventType = "agent.notice").expandedSystemDetails(),
        )
    }

    @Test
    fun kindAndVersionOfOtherShapesStayListed() {
        assertEquals("kind: other\nversion: 2", system(mapOf("kind" to "other", "version" to "2")).expandedSystemDetails())
        assertEquals("version: 1", system(mapOf("version" to "1")).expandedSystemDetails())
    }
}
