package build.raft.app.members

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.markdown.LocalRaftMarkdownMentionReadStates
import build.raft.app.model.ChannelExternalMemberProfile
import build.raft.app.model.ExternalMessageAuthor
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberServerRef
import build.raft.app.thread.RaftExternalIdentityPreviewCardContent
import build.raft.app.thread.resolveMention
import build.raft.designsystem.components.RaftPreviewCardPopup
import build.raft.designsystem.components.RaftPreviewCardState
import build.raft.designsystem.components.rememberRaftPreviewCardState

/**
 * Where the profile preview card (web `MentionLink` / avatar hover card) finds the member an
 * @mention or a message author is: the Thread route provides it to its message list, so mentions
 * in message text and authors' avatars open the card under a mouse or trackpad pointer. Absent
 * (null) everywhere else: no card.
 *
 * [resolveMention] maps a mention's words (`@ada`, as written) to the member, as the mention's own
 * click does; null shows no card. [model] builds the card's content (the members directory by
 * default; a fixture in tests).
 */
@Stable
internal class RaftMemberPreviewCardSource(
    val serverMembersStore: SharedServerMembersStore?,
    val serverId: String?,
    val agentStatusResolver: RaftAgentStatusResolver,
    val memberAvatarResolver: RaftMemberAvatarResolver,
    val resolveMention: (label: String) -> MemberDetailIdentity?,
    val knownServers: List<MemberServerRef> = emptyList(),
    val viewerIsGuest: Boolean = false,
    val model: @Composable (
        identity: MemberDetailIdentity,
        fallbackHandle: String?,
        readReceipt: RaftProfilePreviewReadReceipt?,
    ) -> RaftProfilePreviewCardModel = { identity, fallbackHandle, readReceipt ->
        rememberRaftProfilePreviewCardModel(
            memberId = identity.memberId.value,
            kind = if (identity.kind == MemberKind.Agent) MemberKind.Agent else MemberKind.Human,
            serverMembersStore = serverMembersStore,
            serverId = identity.sourceServerId?.value ?: serverId,
            fallbackHandle = fallbackHandle,
            readReceipt = readReceipt,
            agentStatusResolver = agentStatusResolver,
            memberAvatarResolver = memberAvatarResolver,
            // Where the member is from is read against the server the card opens on.
            viewerServerId = serverId,
            knownServers = knownServers,
            viewerIsGuest = viewerIsGuest,
        )
    },
    /** Looks up a Slack-bridge external member by projection id for `externalMentionSpans` cards. */
    val resolveExternalMember: (projectionId: String) -> ChannelExternalMemberProfile? = { null },
    /** Opens an agent's Computer page from an offline/update-required status link (slock #17649). */
    val onOpenComputer: ((machineId: String) -> Unit)? = null,
)

internal val LocalRaftMemberPreviewCardSource = compositionLocalOf<RaftMemberPreviewCardSource?> { null }

/**
 * The profile card of [identity] for a [RaftPreviewCard][build.raft.designsystem.components.RaftPreviewCard]
 * or [RaftPreviewCardPopup]: [RaftProfilePreviewCardContent]. It has no buttons (web
 * ProfilePreviewCardContent): the trigger's own click (the avatar, the @mention) opens the profile
 * and closes the card.
 */
@Composable
internal fun RaftMemberPreviewCardContent(
    source: RaftMemberPreviewCardSource,
    identity: MemberDetailIdentity,
    fallbackHandle: String?,
    readReceipt: RaftProfilePreviewReadReceipt? = null,
    onDismiss: (() -> Unit)? = null,
) {
    RaftProfilePreviewCardContent(
        model = source.model(identity, fallbackHandle, readReceipt),
        onOpenComputer =
            source.onOpenComputer?.let { open ->
                { machineId ->
                    onDismiss?.invoke()
                    open(machineId)
                }
            },
    )
}

/** String annotation over an @mention's words in rendered message text; the item is the mention's label as written. */
internal const val RaftMarkdownMentionAnnotationTag = "raft.build.markdown.mention"

/** String annotation over a Slack-bridge external mention span chip in rendered message text. */
internal const val RaftMarkdownExternalMentionAnnotationTag = "raft.build.markdown.externalMention"

internal fun encodeRaftExternalMentionAnnotation(
    actionId: String,
    projectionId: String,
    label: String,
): String = "$actionId\u0000$projectionId\u0000$label"

internal data class DecodedRaftExternalMentionAnnotation(
    val actionId: String,
    val projectionId: String,
    val label: String,
)

internal fun decodeRaftExternalMentionAnnotation(payload: String): DecodedRaftExternalMentionAnnotation? {
    val firstSep = payload.indexOf('\u0000')
    if (firstSep < 0) return null
    val secondSep = payload.indexOf('\u0000', firstSep + 1)
    if (secondSep < 0) return null
    val actionId = payload.substring(0, firstSep)
    val projectionId = payload.substring(firstSep + 1, secondSep)
    val label = payload.substring(secondSep + 1)
    if (projectionId.isEmpty() || label.isEmpty()) return null
    return DecodedRaftExternalMentionAnnotation(
        actionId = actionId,
        projectionId = projectionId,
        label = label,
    )
}

/**
 * Builds the [ExternalMessageAuthor] rendered by [RaftExternalIdentityPreviewCardContent] for an
 * external mention span chip (web `MentionLink` `ExternalIdentityPreviewBody`: uses the channel
 * external member profile when present, otherwise falls back to [fallbackLabel]).
 */
internal fun ChannelExternalMemberProfile?.toExternalPreviewAuthor(
    fallbackLabel: String,
    projectionId: String,
): ExternalMessageAuthor =
    if (this != null) {
        ExternalMessageAuthor(
            displayName = displayName.ifBlank { fallbackLabel },
            provider = provider?.trim().orEmpty(),
            actorKind = actorKind?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown",
            avatarUrl = avatarUrl?.takeIf { it.isNotBlank() },
            projectionId = id,
            workspaceName = workspaceName?.trim()?.takeIf { it.isNotEmpty() },
            displayNameIsFallback = false,
        )
    } else {
        ExternalMessageAuthor(
            displayName = fallbackLabel,
            provider = "",
            actorKind = "unknown",
            projectionId = projectionId,
            displayNameIsFallback = false,
        )
    }

/** One @mention or external mention span in rendered text: its characters [start] until [end] and its visible label. */
internal data class RaftMarkdownMentionSpan(
    val start: Int,
    val end: Int,
    val label: String,
    val externalProjectionId: String? = null,
    val actionId: String? = null,
)

internal fun AnnotatedString.raftMarkdownMentionSpans(): List<RaftMarkdownMentionSpan> =
    buildList {
        getStringAnnotations(RaftMarkdownMentionAnnotationTag, 0, length)
            .filter { it.end > it.start }
            .forEach { add(RaftMarkdownMentionSpan(it.start, it.end, it.item)) }
        getStringAnnotations(RaftMarkdownExternalMentionAnnotationTag, 0, length)
            .filter { it.end > it.start }
            .forEach { range ->
                decodeRaftExternalMentionAnnotation(range.item)?.let { decoded ->
                    add(
                        RaftMarkdownMentionSpan(
                            start = range.start,
                            end = range.end,
                            label = decoded.label,
                            externalProjectionId = decoded.projectionId,
                            actionId = decoded.actionId,
                        )
                    )
                }
            }
    }
        .distinct()
        .sortedBy { it.start }

/**
 * The index in [spans] of the mention under the pointer: [caret] is the text offset nearest the
 * pointer (a gap), so the character under it is the one after or before it, and it counts only
 * when the pointer is inside that character's box ([inBox]). Null over plain text or past a
 * line's end.
 */
internal fun raftMarkdownMentionIndexAt(
    spans: List<RaftMarkdownMentionSpan>,
    textLength: Int,
    caret: Int,
    inBox: (offset: Int) -> Boolean,
): Int? {
    if (textLength == 0 || spans.isEmpty()) return null
    for (offset in intArrayOf(caret, caret - 1)) {
        if (offset !in 0 until textLength) continue
        val index = spans.indexOfFirst { offset >= it.start && offset < it.end }
        if (index >= 0 && inBox(offset)) return index
    }
    return null
}

/**
 * The @mentions of one rendered text and a [RaftPreviewCardState] each: [hover] reports where a
 * mouse or trackpad pointer is (text px), [press] a click or scroll, [Popups] places each open
 * card under its mention's words on the line the pointer entered it.
 */
@Stable
internal class RaftMarkdownMentionPreviewCards(
    val spans: List<RaftMarkdownMentionSpan>,
    val states: List<RaftPreviewCardState>,
    private val resolveMention: (label: String) -> MemberDetailIdentity?,
) {
    /** The text's last layout; set from its onTextLayout. */
    var layout: TextLayoutResult? = null

    val hasExternalSpans: Boolean = spans.any { it.externalProjectionId != null }

    private val anchors = arrayOfNulls<Rect>(spans.size)

    // Who each mention is, looked up the first time the pointer rests on it (most never are). A miss
    // is not kept: the member list may still be loading, so the next hover looks again.
    private val identities = arrayOfNulls<MemberDetailIdentity>(spans.size)

    private fun identity(index: Int): MemberDetailIdentity? =
        identities[index] ?: resolveMention(spans[index].label)?.also { identities[index] = it }

    fun hover(position: Offset?) {
        val layout = layout
        val hit =
            if (position == null || layout == null) {
                null
            } else {
                val caret = layout.getOffsetForPosition(position)
                raftMarkdownMentionIndexAt(spans, layout.layoutInput.text.length, caret) { layout.getBoundingBox(it).contains(position) }
                    ?.takeIf { index -> spans[index].externalProjectionId != null || identity(index) != null }
            }
        states.forEachIndexed { index, state ->
            val over = index == hit
            if (over && !state.isTriggerHovered && layout != null && position != null) {
                anchors[index] = layout.mentionAnchor(spans[index], layout.getOffsetForPosition(position))
            }
            if (state.isTriggerHovered != over) state.setTriggerHovered(over)
        }
    }

    /** Pins the external identity preview card for [actionId] on tap/click (never opens a Raft profile). */
    fun pinExternalAction(actionId: String): Boolean {
        val index = spans.indexOfFirst { it.externalProjectionId != null && it.actionId == actionId }
        if (index < 0) return false
        val currentLayout = layout
        if (currentLayout != null) {
            anchors[index] = currentLayout.mentionAnchor(spans[index], spans[index].start)
        }
        states[index].pin()
        return true
    }

    /** A click or a wheel scroll on the text: the card of the mention under the pointer closes (the click still runs). */
    fun press() {
        states.forEach { if (it.isTriggerHovered) it.dismiss() }
    }

    @Composable
    fun Popups(source: RaftMemberPreviewCardSource) {
        val readStates = LocalRaftMarkdownMentionReadStates.current
        spans.forEachIndexed { index, span ->
            val state = states[index]
            // Only a mention the pointer is on, or whose card is open/pinned, composes a popup
            // (which runs the open and close delays).
            if (!state.isTriggerHovered && !state.isOpen && !state.isPinned) return@forEachIndexed
            val projectionId = span.externalProjectionId
            if (projectionId != null) {
                val externalMember = source.resolveExternalMember(projectionId)
                val author = externalMember.toExternalPreviewAuthor(fallbackLabel = span.label, projectionId = projectionId)
                key(span) {
                    RaftPreviewCardPopup(state = state, anchor = anchors[index]) {
                        RaftExternalIdentityPreviewCardContent(
                            author = author,
                            shownName = author.displayName,
                        )
                    }
                }
                return@forEachIndexed
            }
            val identity = identity(index) ?: return@forEachIndexed
            key(span) {
                RaftPreviewCardPopup(state = state, anchor = anchors[index]) {
                    RaftMemberPreviewCardContent(
                        source = source,
                        identity = identity,
                        fallbackHandle = span.label,
                        readReceipt =
                            if (identity.kind == MemberKind.Agent) {
                                readStates?.readStateFor(span.label)?.let { read ->
                                    if (read) RaftProfilePreviewReadReceipt.Read else RaftProfilePreviewReadReceipt.Unread
                                }
                            } else {
                                null
                            },
                        onDismiss = state::dismiss,
                    )
                }
            }
        }
    }
}

/**
 * Per-markdown-body bridge letting a tap on an external mention chip pin the chip's
 * [RaftExternalIdentityPreviewCardContent] popup in whichever paragraph owns that span.
 */
internal class RaftExternalMentionPinRegistry {
    private val hosts = LinkedHashSet<RaftMarkdownMentionPreviewCards>()

    fun register(cards: RaftMarkdownMentionPreviewCards) {
        hosts += cards
    }

    fun unregister(cards: RaftMarkdownMentionPreviewCards) {
        hosts -= cards
    }

    fun pin(actionId: String): Boolean = hosts.any { it.pinExternalAction(actionId) }
}

internal val LocalRaftExternalMentionPinRegistry = compositionLocalOf<RaftExternalMentionPinRegistry?> { null }

/** The mention's words on the line of [offset] (a mention can wrap), in text px. */
private fun TextLayoutResult.mentionAnchor(span: RaftMarkdownMentionSpan, offset: Int): Rect {
    val line = getLineForOffset(offset.coerceIn(span.start, span.end - 1))
    val from = maxOf(span.start, getLineStart(line))
    val to = minOf(span.end, getLineEnd(line, visibleEnd = true)).coerceAtLeast(from + 1)
    return getPathForRange(from, to).getBounds()
}

/**
 * The preview cards of the @mentions in [text] when a [RaftMemberPreviewCardSource] is provided,
 * one [rememberRaftPreviewCardState] per mention; null without a source or a mention.
 */
@Composable
internal fun rememberRaftMarkdownMentionPreviewCards(text: AnnotatedString): RaftMarkdownMentionPreviewCards? {
    val source = LocalRaftMemberPreviewCardSource.current ?: return null
    val spans = remember(text) { text.raftMarkdownMentionSpans() }
    if (spans.isEmpty()) return null
    val states = spans.map { span -> key(span) { rememberRaftPreviewCardState() } }
    return remember(spans, states, source) { RaftMarkdownMentionPreviewCards(spans, states, source.resolveMention) }
}

/**
 * Feeds [cards] from a mouse or trackpad pointer over the text (never touch or a pen): where it
 * hovers, and its clicks and wheel scrolls. Consumes nothing, so the text's links and the row's
 * gestures run as before.
 */
internal fun Modifier.raftMarkdownMentionHover(cards: RaftMarkdownMentionPreviewCards): Modifier =
    pointerInput(cards) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                if (change.type != PointerType.Mouse) continue
                when (event.type) {
                    PointerEventType.Enter, PointerEventType.Move -> cards.hover(change.position)
                    PointerEventType.Exit -> cards.hover(null)
                    PointerEventType.Press, PointerEventType.Scroll -> cards.press()
                }
            }
        }
    }

/**
 * Text with its @mentions' preview [cards]: the text in a box that holds the cards' popups, so a
 * card's anchor (the mention's words, from the text's layout) is in the popup's own coordinates.
 * [modifier] goes on the box; [textContent] draws the text with the modifier it is given.
 */
@Composable
internal fun RaftMarkdownMentionPreviewCardHost(
    cards: RaftMarkdownMentionPreviewCards,
    modifier: Modifier,
    textContent: @Composable (Modifier) -> Unit,
) {
    val source = LocalRaftMemberPreviewCardSource.current
    Box(modifier, propagateMinConstraints = true) {
        textContent(Modifier.raftMarkdownMentionHover(cards))
        if (source != null) cards.Popups(source)
    }
}
