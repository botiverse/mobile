package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The structure of a channel membership line ("@carol was added to this channel.",
 * "@ada was removed from this channel.", "@ada joined this channel.",
 * "@carol joined as a guest."), carried as the system message's `actionMetadata`
 * (botiverse/slock #19388, `docs/contracts/system-notice.md`,
 * `packages/shared/src/channelMembershipNotice.ts`). Facts only, no copy: a client words the
 * line in its reader's language from its own catalog.
 *
 * The row's `content` stays the exact English record. A reader shows `content`
 * ([readChannelMembershipNotice] returns null) for another kind, another `version`, an action it
 * does not know, or anything it cannot read. Unknown keys are ignored.
 */

/** `actionMetadata.kind` of a channel membership line (the stored spelling; never rename it). */
const val CHANNEL_MEMBERSHIP_NOTICE_KIND: String = "channel-membership"

/** The metadata shape this reader knows. */
const val CHANNEL_MEMBERSHIP_NOTICE_VERSION: Int = 1

/** The membership actions this version names. Any other action: the client shows `content`. */
enum class ChannelMembershipNoticeAction(val wire: String) {
    Added("added"),
    Removed("removed"),
    Joined("joined"),
    JoinedAsGuest("joined_as_guest"),
    ;

    companion object {
        fun fromWire(value: String?): ChannelMembershipNoticeAction? = entries.firstOrNull { it.wire == value }
    }
}

/** Wire action names in contract order (`CHANNEL_MEMBERSHIP_NOTICE_ACTIONS`). */
val CHANNEL_MEMBERSHIP_NOTICE_ACTIONS: List<String> = ChannelMembershipNoticeAction.entries.map { it.wire }

/** Limits a reader enforces (past them the notice reads as invalid: the client shows `content`). */
object ChannelMembershipNoticeLimits {
    /** Code points of the subject's fallback handle. */
    const val MAX_FALLBACK_LENGTH: Int = 500

    val maxFallbackLength: Int get() = MAX_FALLBACK_LENGTH
}

val CHANNEL_MEMBERSHIP_NOTICE_LIMITS: ChannelMembershipNoticeLimits = ChannelMembershipNoticeLimits

/** `ChannelMembershipNoticeSubject.kind`: only a person (`user`) or an agent (`agent`). */
enum class ChannelMembershipNoticeSubjectKind(val wire: String, val entityKind: ActionCardSpecEntityKind) {
    User("user", ActionCardSpecEntityKind.User),
    Agent("agent", ActionCardSpecEntityKind.Agent),
    ;

    companion object {
        fun fromWire(value: String?): ChannelMembershipNoticeSubjectKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Who joined, was added, or was removed: an entity reference, named as the reader knows them now, else by [fallback]. */
data class ChannelMembershipNoticeSubject(
    val kind: ChannelMembershipNoticeSubjectKind,
    val id: String,
    val serverId: String? = null,
    val fallback: String,
) {
    fun toEntityRef(): ActionCardSpecEntityRef =
        ActionCardSpecEntityRef(kind = kind.entityKind, id = id, serverId = serverId, fallback = fallback)
}

/** `ChannelMembershipNoticeMetadata` (kind and version are fixed). */
data class ChannelMembershipNotice(
    val action: ChannelMembershipNoticeAction,
    val subject: ChannelMembershipNoticeSubject,
) {
    val kind: String get() = CHANNEL_MEMBERSHIP_NOTICE_KIND
    val version: Int get() = CHANNEL_MEMBERSHIP_NOTICE_VERSION
}

private val ChannelMembershipLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isChannelMembershipLowerUuid(): Boolean = length == 36 && ChannelMembershipLowerUuid.matches(this)

private fun String.isChannelMembershipOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isChannelMembershipJsWhitespace(): Boolean =
    this == ' ' ||
        this == '\t' ||
        this == '\n' ||
        this == '\r' ||
        this == '\u000B' ||
        this == '\u000C' ||
        this == '\u00A0' ||
        this == '\u1680' ||
        this in '\u2000'..'\u200A' ||
        this == '\u2028' ||
        this == '\u2029' ||
        this == '\u202F' ||
        this == '\u205F' ||
        this == '\u3000' ||
        this == '\uFEFF'

private fun JsonElement?.boundedChannelMembershipHandle(maxCodePoints: Int): String? {
    val value = cardString() ?: return null
    if (value.all { it.isChannelMembershipJsWhitespace() }) return null
    if (value.dropWhile { it.isChannelMembershipJsWhitespace() }.startsWith("@")) return null
    if (!value.isChannelMembershipOneLine()) return null
    if (cardCodePoints(value) > maxCodePoints) return null
    return value
}

private fun readChannelMembershipNoticeSubject(value: JsonElement?): ChannelMembershipNoticeSubject? {
    val obj = value as? JsonObject ?: return null
    val kind = ChannelMembershipNoticeSubjectKind.fromWire(obj["kind"].cardString()) ?: return null
    val id = obj["id"].cardString()?.takeIf { it.isChannelMembershipLowerUuid() } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { it.isChannelMembershipLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedChannelMembershipHandle(ChannelMembershipNoticeLimits.MAX_FALLBACK_LENGTH) ?: return null
    return ChannelMembershipNoticeSubject(kind = kind, id = id, serverId = serverId, fallback = fallback)
}

/**
 * `readChannelMembershipNotice`, rule for rule: the membership line's structure from a message's
 * `actionMetadata`; null for anything else, another version, an action this version does not name,
 * or a field it cannot read (the App then shows the row's `content`).
 */
fun readChannelMembershipNotice(actionMetadata: JsonElement?): ChannelMembershipNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != CHANNEL_MEMBERSHIP_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != CHANNEL_MEMBERSHIP_NOTICE_VERSION.toLong()) return null
    val action = ChannelMembershipNoticeAction.fromWire(metadata["action"].cardString()) ?: return null
    val subject = readChannelMembershipNoticeSubject(metadata["subject"]) ?: return null
    if (action == ChannelMembershipNoticeAction.JoinedAsGuest && subject.kind != ChannelMembershipNoticeSubjectKind.User) return null
    return ChannelMembershipNotice(action = action, subject = subject)
}

/** The row's `content` for this structure: the exact English record line, the subject by fallback. */
fun channelMembershipNoticeEnglish(notice: ChannelMembershipNotice): String =
    when (notice.action) {
        ChannelMembershipNoticeAction.Added -> "@${notice.subject.fallback} was added to this channel."
        ChannelMembershipNoticeAction.Removed -> "@${notice.subject.fallback} was removed from this channel."
        ChannelMembershipNoticeAction.Joined -> "@${notice.subject.fallback} joined this channel."
        ChannelMembershipNoticeAction.JoinedAsGuest -> "@${notice.subject.fallback} joined as a guest."
    }

/** The subject reference as the shared reader returns it. */
fun ChannelMembershipNoticeSubject.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(kind.wire))
            put("id", JsonPrimitive(id))
            serverId?.let { put("serverId", JsonPrimitive(it)) }
            put("fallback", JsonPrimitive(fallback))
        }
    )

/** The notice as its metadata JSON (`{kind, version, action, subject}`). */
fun ChannelMembershipNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(CHANNEL_MEMBERSHIP_NOTICE_KIND))
            put("version", JsonPrimitive(CHANNEL_MEMBERSHIP_NOTICE_VERSION))
            put("action", JsonPrimitive(action.wire))
            put("subject", subject.toJsonObject())
        }
    )

private const val ChannelMembershipNoticeMetadataKey = "channelMembershipNotice.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isChannelMembershipNoticeMetadataKey(key: String): Boolean = key == ChannelMembershipNoticeMetadataKey

/** The metadata string a channel membership notice projects to. */
fun ChannelMembershipNotice.toMessageMetadata(): Map<String, String> = mapOf(ChannelMembershipNoticeMetadataKey to toJsonObject().toString())

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun channelMembershipNoticeOf(metadata: Map<String, String>): ChannelMembershipNotice? {
    val json = metadata[ChannelMembershipNoticeMetadataKey] ?: return null
    return readChannelMembershipNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
