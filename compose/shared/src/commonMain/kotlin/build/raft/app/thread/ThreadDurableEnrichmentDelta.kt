package build.raft.app.thread

/**
 * #proj-mobile:#269: the rows of a hydrated durable slice whose reply fields changed against the
 * slice it was hydrated from (inline reply preview, reply count, reply thread id: everything
 * [withMonotonicInlineRepliesFrom] takes from a donor), as a payload holding only those rows, or
 * null when none changed. Hydration returns a copy even when nothing changed, so reference
 * inequality says nothing; this lets the offscreen durable enrichment skip work that merges nothing.
 */
internal fun RaftThreadScreenPayload.messagesWithChangedInlineRepliesFrom(
    original: RaftThreadScreenPayload,
): RaftThreadScreenPayload? {
    if (this === original) return null
    val originalById = HashMap<String, RaftThreadMessageItem>(original.messages.size + 1)
    original.messages.forEach { originalById[it.id] = it }
    fun RaftThreadMessageItem.replyFieldsChangedFrom(before: RaftThreadMessageItem?): Boolean =
        before == null ||
            (this !== before &&
                (inlineReplies != before.inlineReplies ||
                    replyCount != before.replyCount ||
                    threadChannelId != before.threadChannelId))
    val changed = messages.filter { it.replyFieldsChangedFrom(originalById[it.id]) }
    val originChanged =
        originMessage?.takeIf { origin -> origin.replyFieldsChangedFrom(original.originMessage?.takeIf { it.id == origin.id }) }
    if (changed.isEmpty() && originChanged == null) return null
    return copy(messages = changed, originMessage = originChanged)
}
