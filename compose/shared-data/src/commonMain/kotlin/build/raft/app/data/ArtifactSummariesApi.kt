package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportUnknownTypeDropped
import build.raft.app.reportProjectionRowDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * `POST /api/objects/summaries` for Artifacts (botiverse/slock feat/workspace-artifacts 542e922d6,
 * `packages/shared/src/webObjectsContract.ts` `objectWebPaths.summaries`, `ObjectSummariesInput`,
 * `ObjectSummaries`; the summary is `workspaceArtifacts.ts` `ArtifactCard`).
 *
 * - Request (X-Server-Id: the reader's server): `{ kind: "artifact", refs: [{ id, version? }] }`, 1 to
 *   [OBJECT_SUMMARIES_MAX_REFS] refs, `version` a whole number from 1.
 * - Answer: `{ kind, summaries: [{ ref, ok: true, summary } | { ref, ok: false, reason: "unavailable" }
 *   | { ref, ok: false, reason: "deleted", deleted }] }`, one per reference in order, echoing it.
 *   `unavailable` covers every reason (no access, missing, the app off for either server);
 *   `deleted` (additive, slock staging 84e41d9be `webObjectsContract.ts` `ObjectSummaryAnswer`) is
 *   an `ArtifactDeletedReference` (`title`, `deletedBy`, `deletedAt`), sent only to a reader who
 *   could see the Artifact before it was deleted. Per viewer: `Cache-Control: private, no-store`.
 * - 400 INVALID_REQUEST / UNKNOWN_OBJECT_KIND, 429 RATE_LIMITED (300 a minute per user).
 */
@Serializable
data class ArtifactObjectRefWireDto(
    val id: String,
    val version: Int? = null,
)

@Serializable
data class ArtifactSummariesRequestWireDto(
    val kind: String = "artifact",
    val refs: List<ArtifactObjectRefWireDto>,
)

/**
 * `ArtifactShownActor` (`ArtifactActor`, with no `id` for a reader outside the Artifact's server).
 * [gone] (`deleted` / `system`) and [onBehalfOf] (a personal assistant's person) are what the home
 * page names (`workspaceArtifacts.ts` `ArtifactActor`); [count] is `dashboardAuthors`' own field.
 */
@Serializable
data class ArtifactActorWireDto(
    val type: String,
    val id: String? = null,
    val name: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val gone: String? = null,
    val onBehalfOf: ArtifactActorBehalfWireDto? = null,
    val count: Int? = null,
)

/** `ArtifactActor.onBehalfOf`: the person a personal assistant works for. */
@Serializable
data class ArtifactActorBehalfWireDto(
    val id: String,
    val name: String = "",
    val displayName: String = "",
)

/** `ArtifactHome`: `conversation` (with its conversation), `server` or `public`. */
@Serializable
data class ArtifactHomeWireDto(
    val kind: String,
    val conversation: ArtifactHomeConversationWireDto? = null,
)

@Serializable
data class ArtifactHomeConversationWireDto(
    val id: String? = null,
    val name: String,
    val type: String,
    /** A DM's peer by display name, as the reader's sidebar shows it (absent for other types). */
    val peerDisplayName: String? = null,
    /**
     * `true`: the conversation is archived (slock `workspaceArtifacts.ts` `ArtifactHome`, part of the
     * search contract). Absent when it isn't, and from older servers: read absent as not archived.
     */
    val archived: Boolean? = null,
    /** Present when this channel is an Agent Lounge (slock #18487). */
    val loungeAgent: ChannelLoungeAgent? = null,
)

/** `ArtifactFacts`: raw counts for a card's fact line (web `artifactFacts.ts` formats them). */
@Serializable
data class ArtifactFactsWireDto(
    val sizeBytes: Long = 0,
    val fileCount: Int = 0,
    val pages: Int? = null,
    val rows: Int? = null,
    val columns: Int? = null,
    val columnNames: List<String>? = null,
    val lines: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/**
 * `ArtifactCard`: what a card shows wherever it is drawn. Of `preview`, the excerpt's text, the
 * publish check's screenshot, and the publisher cover image path (fetched via
 * `GET /api/artifacts/:id/files/:path?version=:v` with the viewer's credentials) are read.
 */
@Serializable
data class ArtifactCardWireDto(
    val id: String,
    val url: String,
    val title: String,
    val description: String? = null,
    val kind: String,
    val version: Int,
    val pinned: Boolean,
    val latestVersion: Int,
    val author: ArtifactActorWireDto,
    val createdAt: String,
    val updatedAt: String,
    val commentCount: Int,
    val home: ArtifactHomeWireDto,
    /**
     * Whether the signed-in reader currently follows this Artifact (botiverse/slock #16357,
     * `workspaceArtifacts.ts` `ArtifactCard.following`). Present for a reader who keeps own state
     * on it (same server or joint channel); absent for an outsider reading another server's public
     * Artifact and from older servers.
     */
    val following: Boolean? = null,
    val preview: ArtifactPreviewWireDto? = null,
    val facts: ArtifactFactsWireDto? = null,
    /** Another server's public Artifact read as an outsider (absent otherwise and from older servers). */
    val fromAnotherServer: Boolean? = null,
    /**
     * Settled (botiverse/slock #15649 / #15654, behind `artifact_settled_v0`; `workspaceArtifacts.ts`
     * `ArtifactCard.settled`): someone who may comment on it marked it done, an [ArtifactSettledWireDto].
     * The Artifact's current state, whichever version the card shows. [ArtifactOptionalJson.Present]
     * with [JsonNull] while it is Working (server sent `"settled": null`); [ArtifactOptionalJson.Absent]
     * when omitted (server has the flag off, reader outside its server, or older server). Kept raw and
     * read by [settledOrNull], so a value this client can't read never fails the card.
     */
    val settled: ArtifactOptionalJson = ArtifactOptionalJson.Absent,
    /**
     * Working again (#334, `ArtifactCard.reopened`): the version that took a settled Artifact back to
     * Working and the settle it ended, an [ArtifactReopenedWireDto]; [ArtifactOptionalJson.Present]
     * with [JsonNull] otherwise, [ArtifactOptionalJson.Absent] when omitted.
     */
    val reopened: ArtifactOptionalJson = ArtifactOptionalJson.Absent,
    /**
     * Unseen activity since the viewer last looked (`ArtifactCard.unseen`, web `NewSticker`):
     * `{ newerVersion, newComments, firstNewComment? }`. Kept raw so malformed payloads never fail
     * the card.
     */
    val unseen: JsonElement? = null,
)

@Serializable
data class ArtifactCardUnseenWireDto(
    val newerVersion: Boolean = false,
    val newComments: Int = 0,
    val firstNewComment: String? = null,
)

/** Unseen updates since the viewer last looked (web `ArtifactCardUnseen`). */
data class ArtifactCardUnseen(
    val newerVersion: Boolean,
    val newComments: Int,
    val firstNewComment: String? = null,
)

/**
 * Non-nullable wrapper that preserves the distinction between an absent JSON key ([Absent] via
 * Kotlin default parameter) and an explicit JSON `null` ([Present] holding [JsonNull]): because
 * the property type is non-nullable, kotlinx.serialization invokes [ArtifactOptionalJsonSerializer]
 * for JSON `null` too, matching web's `card.settled !== undefined`.
 */
@Serializable(with = ArtifactOptionalJsonSerializer::class)
sealed interface ArtifactOptionalJson {
    data object Absent : ArtifactOptionalJson

    data class Present(val value: JsonElement) : ArtifactOptionalJson

    val isPresent: Boolean get() = this is Present

    fun valueOrNull(): JsonElement? = (this as? Present)?.value?.takeUnless { it is JsonNull }
}

@RaftCoreInternalApi object ArtifactOptionalJsonSerializer : KSerializer<ArtifactOptionalJson> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): ArtifactOptionalJson =
        ArtifactOptionalJson.Present(decoder.decodeSerializableValue(JsonElement.serializer()))

    override fun serialize(encoder: Encoder, value: ArtifactOptionalJson) {
        val raw = (value as? ArtifactOptionalJson.Present)?.value ?: JsonNull
        encoder.encodeSerializableValue(JsonElement.serializer(), raw)
    }
}

/**
 * `ArtifactSettled` (botiverse/slock #15649, `packages/shared/src/workspaceArtifacts.ts`): who settled
 * it (an `ArtifactShownActor`), when (ISO 8601) and the version that was current then. Also the web
 * settle answer's `settled` (`webArtifactsContract.ts` `ArtifactWebSettlement`).
 */
@Serializable
data class ArtifactSettledWireDto(
    val by: ArtifactActorWireDto,
    val at: String,
    val version: Int,
)

/** `ArtifactReopened` (#334): the version that took a settled Artifact back to Working, and the settle it ended. */
@Serializable
data class ArtifactReopenedWireDto(
    val version: Int,
    val was: ArtifactSettledWireDto,
)

/**
 * `ArtifactPreview`: the excerpt's text (the description's fallback) and its optional `blocks`
 * (slock #13472, read by [parseArtifactExcerptBlocks], kept raw here so a list this client can't
 * read never fails the card), and the screenshot's files (slock #13046 `artifactScreenshot.ts`
 * `ArtifactScreenshotPreview`: `{ kind: "screenshot", desktop, phone: ObjectFileId | null }`).
 * Fields of other kinds are not read; a field of an unexpected type reads as absent, so the card
 * still shows.
 */
@Serializable
data class ArtifactPreviewWireDto(
    val kind: String,
    val text: String? = null,
    val blocks: JsonElement? = null,
    val desktop: JsonElement? = null,
    val phone: JsonElement? = null,
    val path: JsonElement? = null,
)

/**
 * The publish check's screenshot of the version a card shows (web `ArtifactScreenshotPreview`):
 * object files of the Artifact, [phone] null when there is no phone shot.
 */
data class ArtifactScreenshot(
    val desktop: String,
    val phone: String? = null,
)

private fun JsonElement?.nonBlankStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

/** web `artifactScreenshotFile`'s guard: a screenshot only with a desktop file; any other kind has none. */
/**
 * web `useArtifactCardPicture`'s excerpt: a card of kind `excerpt` with text, and the blocks this
 * client can draw ([parseArtifactExcerptBlocks]; null to draw the text instead).
 */
@RaftCoreInternalApi fun ArtifactPreviewWireDto.excerptOrNull(): ArtifactExcerpt? {
    if (kind != "excerpt") return null
    val text = text?.takeIf { it.isNotBlank() } ?: return null
    return ArtifactExcerpt(text = text, blocks = parseArtifactExcerptBlocks(blocks))
}

@RaftCoreInternalApi fun ArtifactPreviewWireDto.screenshotOrNull(): ArtifactScreenshot? {
    if (kind != "screenshot") return null
    val desktop = desktop.nonBlankStringOrNull() ?: return null
    return ArtifactScreenshot(desktop = desktop, phone = phone.nonBlankStringOrNull())
}

/** web `coverPathOf`: a publisher cover image file path (`preview: { kind: "image", path }`). */
@RaftCoreInternalApi fun ArtifactPreviewWireDto.coverPathOrNull(): String? =
    if (kind == "image") path.nonBlankStringOrNull() else null

/** `ArtifactKind`; an unknown one reads as [Other]. */
enum class ArtifactKind(val wire: String) {
    Html("html"), Markdown("markdown"), Feed("feed"), Text("text"), Csv("csv"), Image("image"), Pdf("pdf"), Video("video"), Other("other");

    /** web `ARTIFACT_KIND_BADGE`: the file type the card's glyph names; none for [Other]. */
    val badge: String?
        get() = when (this) {
            Html -> "HTML"
            Markdown -> "MD"
            Feed -> "FEED"
            Text -> "TXT"
            Csv -> "CSV"
            Image -> "IMG"
            Pdf -> "PDF"
            Video -> "VIDEO"
            Other -> null
        }

    companion object {
        fun fromWire(value: String?): ArtifactKind = entries.firstOrNull { it.wire == value } ?: Other
    }
}

/** Where an Artifact lives, as its card names it. */
sealed interface ArtifactHome {
    /**
     * A channel (`channel`, `private` ([private]), `joint`) or a DM ([dm], its peer
     * [peerDisplayName] when sent); [name] empty for a deleted one.
     */
    data class Conversation(
        val name: String,
        val dm: Boolean,
        val private: Boolean = false,
        val peerDisplayName: String? = null,
        /** The conversation is archived (search's Artifact row says so). */
        val archived: Boolean = false,
        /** A shared (`joint`) channel: named bare, without `#` (web `conversationLabel`). */
        val joint: Boolean = false,
        /** Present when this channel is an Agent Lounge (slock #18487); all-null fields when agent row is gone. */
        val loungeAgent: ChannelLoungeAgent? = null,
        /** Canonical channel id (`home.conversation.id`), when provided by the server. */
        val channelId: String? = null,
    ) : ArtifactHome {
        /**
         * A shared channel the reader's server has no copy of (it left the joint): the server sends
         * it with no id and no name (`{ id: null, name: "", type: "joint" }`, botiverse/slock #15244)
         * and never the joint's storage name; it reads "Shared channel" (web `homeConversationLabel`).
         */
        val sharedChannelWithoutCopy: Boolean get() = joint && name.isBlank()
    }
    data object Server : ArtifactHome
    data object Public : ArtifactHome
}

/** `ArtifactFacts` as this client reads them (web `formatArtifactFacts`). */
data class ArtifactFacts(
    val sizeBytes: Long = 0,
    val pages: Int? = null,
    val rows: Int? = null,
    val columns: Int? = null,
    val columnNames: List<String> = emptyList(),
    val lines: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/** One Artifact's card, as this client shows it. */
data class ArtifactSummary(
    val id: String,
    val title: String,
    /** The card's description, else the start of its text (the excerpt; [descriptionIsExcerpt]). */
    val description: String?,
    val kind: ArtifactKind,
    val version: Int,
    val pinned: Boolean,
    val latestVersion: Int,
    val home: ArtifactHome,
    /** [description] is the excerpt (no description of its own): the card clamps it at 2 lines. */
    val descriptionIsExcerpt: Boolean = false,
    /** `author.displayName`: a pinned card's version's publisher, else the Artifact's author. */
    val authorName: String = "",
    /** ISO 8601: a pinned card's version's publish time, else the Artifact's last update. */
    val updatedAt: String? = null,
    val commentCount: Int = 0,
    val facts: ArtifactFacts = ArtifactFacts(),
    /** The publish check's screenshot (card `preview` of kind `screenshot`), drawn above the header. */
    val screenshot: ArtifactScreenshot? = null,
    /** A publisher-provided cover image path (`preview` of kind `image`), used when [screenshot] is absent. */
    val coverPath: String? = null,
    /**
     * A Markdown version's excerpt (card `preview` of kind `excerpt`): a message card draws it where
     * a screenshot goes, as rich text from its blocks or its plain text (web #13445, #13472).
     */
    val excerpt: ArtifactExcerpt? = null,
    /** Unseen updates since the viewer last looked (`ArtifactCard.unseen`, web `NewSticker`). */
    val unseen: ArtifactCardUnseen? = null,
    /**
     * Settled (#334): who settled it, when and at which version, while it is settled now (an older
     * message's card follows it). Null while it is Working and wherever the card says nothing of
     * Settled (`artifact_settled_v0` off, a reader outside its server, older servers): then nothing of
     * it is drawn (web `card.settled ? <ArtifactSettledTag/> : null`).
     */
    val settled: ArtifactSettled? = null,
    /**
     * True when the server included the `settled` field on the card (`"settled": null` for Working
     * or `"settled": {...}` for Settled), i.e. `artifact_settled_v0` is enabled for the Artifact's
     * server and the reader is not an outsider (web `settledShown`: `card.settled !== undefined`).
     */
    val settledShown: Boolean = settled != null,
    /**
     * Whether the signed-in reader currently follows this Artifact (slock #16357). Null when the
     * server omitted it (older server or cross-server outsider reading a public link).
     */
    val following: Boolean? = null,
    /** Another server's public Artifact read as an outsider (web `readsAsOutsider`). */
    val fromAnotherServer: Boolean = false,
    /**
     * Structured author/publisher actor (`ArtifactCard.author`, botiverse/slock #19069): a pinned
     * card's version's publisher, else the Artifact's author. Null in legacy fixtures/constructors
     * that supply only [authorName].
     */
    val author: ArtifactsHomeActor? = null,
)

/** web `readsInOwnServer` (`artifactOwnServer.ts`): false for an outsider reading another server's public link. */
@RaftCoreInternalApi fun ArtifactSummary.readsInOwnServer(): Boolean = !(home == ArtifactHome.Public && fromAnotherServer)

/** Whether the card/home context menu offers Follow / Unfollow (web `ArtifactMenuContent`, slock #16357). */
@RaftCoreInternalApi fun ArtifactSummary.canToggleFollow(followingOverride: Boolean? = null): Boolean =
    (followingOverride ?: following) != null && readsInOwnServer()

/**
 * Patches the conversation name and/or visibility (`channelType`) on [ArtifactHome.Conversation]
 * when this Artifact lives in the matching non-DM channel [targetChannelId]. Preserves bare name
 * formatting (`#` is added at render time).
 */
@RaftCoreInternalApi fun ArtifactSummary.withChannelMetadata(
    targetChannelId: ChannelId,
    newName: String? = null,
    channelType: String? = null,
): ArtifactSummary {
    val conversation = home as? ArtifactHome.Conversation ?: return this
    if (conversation.dm) return this
    val cleanId = targetChannelId.value.trim().takeIf { it.isNotEmpty() } ?: return this
    if (conversation.channelId?.trim() != cleanId) return this
    val cleanName = newName?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
    val cleanType = channelType?.trim()?.lowercase()?.takeIf { it == "channel" || it == "private" || it == "joint" }
    if (cleanName == null && cleanType == null) return this
    val nextName = cleanName ?: conversation.name
    val nextPrivate = if (cleanType != null) cleanType == "private" else conversation.private
    val nextJoint = if (cleanType != null) cleanType == "joint" else conversation.joint
    if (nextName == conversation.name && nextPrivate == conversation.private && nextJoint == conversation.joint) {
        return this
    }
    return copy(home = conversation.copy(name = nextName, private = nextPrivate, joint = nextJoint))
}

/**
 * Patches the conversation name on [ArtifactHome.Conversation] when this Artifact lives in the
 * renamed non-DM channel [targetChannelId]. Preserves bare name formatting (`#` is added at render time).
 */
@RaftCoreInternalApi fun ArtifactSummary.withChannelRenamed(
    targetChannelId: ChannelId,
    newName: String,
): ArtifactSummary = withChannelMetadata(targetChannelId = targetChannelId, newName = newName)

/**
 * Overlays canonical channel metadata from [SharedChannelEntityStore] onto same-server, non-DM,
 * non-Lounge [ArtifactHome.Conversation] homes. Strictly skips cross-server (`fromAnotherServer`),
 * DM (`dm`), Agent Lounge (`loungeAgent != null` or lounge slug), and shared-without-copy homes.
 */
@RaftCoreInternalApi fun ArtifactSummary.withCanonicalChannelEntities(
    serverId: String,
    entityState: ChannelEntityStoreState,
): ArtifactSummary {
    if (fromAnotherServer) return this
    val conversation = home as? ArtifactHome.Conversation ?: return this
    if (conversation.dm || conversation.loungeAgent != null || conversation.sharedChannelWithoutCopy) return this
    if (!conversation.joint && isAgentLoungeSlug(conversation.name)) return this
    val cleanId = conversation.channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return this
    val entity = entityState.entityOf(serverId, cleanId)
    val pending = if (entity == null) entityState.pendingPatchOf(serverId, cleanId) else null
    if (entity == null && pending == null) return this
    if (entity?.loungeAgentId != null) return this
    val nextName = (entity?.name ?: pending?.name)?.takeIf { it.isNotBlank() && !isAgentLoungeSlug(it) } ?: conversation.name
    val resolvedType = entity?.channelType ?: pending?.channelType
    val nextPrivate = if (resolvedType != null) resolvedType == "private" else conversation.private
    val nextJoint = if (resolvedType != null) resolvedType == "joint" else conversation.joint
    val nextArchived = entity?.archived ?: pending?.archived ?: conversation.archived
    if (
        nextName == conversation.name &&
        nextPrivate == conversation.private &&
        nextJoint == conversation.joint &&
        nextArchived == conversation.archived
    ) {
        return this
    }
    return copy(
        home =
            conversation.copy(
                name = nextName,
                private = nextPrivate,
                joint = nextJoint,
                archived = nextArchived,
            ),
    )
}

/** web `ArtifactSettled` as this client shows it: who settled it, when (ISO 8601) and at which version. */
data class ArtifactSettled(
    val by: ArtifactsHomeActor,
    val at: String,
    val version: Int,
)

/**
 * A deleted Artifact as its card shows it (web `artifactFacts.ts` `ArtifactDeletedShown`): the
 * title, who deleted it (display name, else handle; null when the answer names no one) and when
 * (ISO 8601, null when missing).
 */
data class ArtifactDeletedShown(
    val title: String,
    val deletedBy: String?,
    val deletedAt: String?,
)

/** One reference's answer. */
sealed interface ArtifactSummaryAnswer {
    data class Ok(val summary: ArtifactSummary) : ArtifactSummaryAnswer
    data object Unavailable : ArtifactSummaryAnswer

    /** Deleted, to a reader who could see it before (web `artifactDeletedOf`: only with a title). */
    data class Deleted(val deleted: ArtifactDeletedShown) : ArtifactSummaryAnswer

    /**
     * The last request for it failed and nothing is kept (web loader `error`): never stored, only
     * reported by [SharedArtifactSummaryState.answersFor] until it is asked again.
     */
    data object Failed : ArtifactSummaryAnswer
}

private val artifactSummariesJson = Json {
    ignoreUnknownKeys = true
}

/**
 * The ref by [ArtifactLinkTarget.canonicalId]: the summaries route reads `id` as written (slock
 * `webCards.ts` `parseArtifactObjectRef`, core `readObjectRefs` requires the same id back, and
 * `visibility.ts` `homesWhere` looks it up as `pt_<uuid>`), so a short id would answer `unavailable`.
 */
@RaftCoreInternalApi fun ArtifactLinkTarget.toWireRef(): ArtifactObjectRefWireDto = ArtifactObjectRefWireDto(id = canonicalId, version = version)

/** `kind` always written; an unpinned ref has no `version` key (never `null`). */
private val artifactSummariesRequestJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

@RaftCoreInternalApi fun encodeArtifactSummariesRequest(targets: List<ArtifactLinkTarget>): String =
    artifactSummariesRequestJson.encodeToString(
        ArtifactSummariesRequestWireDto.serializer(),
        ArtifactSummariesRequestWireDto(refs = targets.map { it.toWireRef() }),
    )

/**
 * Reads an answer to one summaries request, by [ArtifactLinkTarget.key]. Null when the answer as a
 * whole can't be read (a failed request). A summary this client can't read answers [Unavailable]:
 * the link stays a plain link.
 */
fun parseArtifactSummariesAnswer(bodyText: String?): Map<String, ArtifactSummaryAnswer>? =
    parseArtifactSummariesAnswerWithRawEntries(bodyText)?.mapValues { (_, pair) -> pair.first }

/**
 * Same as [parseArtifactSummariesAnswer], also returning each `Ok`/`Deleted` entry's raw JSON
 * object so [SharedArtifactSummaryStore] can persist summaries on disk for stale-while-revalidate.
 */
@RaftCoreInternalApi fun parseArtifactSummariesAnswerWithRawEntries(
    bodyText: String?,
): Map<String, Pair<ArtifactSummaryAnswer, String?>>? {
    val root = bodyText?.let { runCatching { artifactSummariesJson.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return null
    if ((root["kind"] as? JsonPrimitive)?.content != "artifact") return null
    val summaries = root["summaries"] as? kotlinx.serialization.json.JsonArray ?: return null
    val answers = LinkedHashMap<String, Pair<ArtifactSummaryAnswer, String?>>()
    for (element in summaries) {
        val entry = element as? JsonObject ?: continue
        val ref = entry["ref"]?.let { runCatching { artifactSummariesJson.decodeFromJsonElement(ArtifactObjectRefWireDto.serializer(), it) }.getOrNull() } ?: continue
        val key = ArtifactLinkTarget(ref.id, ref.version).key
        val answer = parseSingleArtifactSummaryJsonObject(entry)
        val raw = entry.toString().takeIf { answer is ArtifactSummaryAnswer.Ok || answer is ArtifactSummaryAnswer.Deleted }
        answers[key] = answer to raw
    }
    return answers
}

@RaftCoreInternalApi fun parsePersistedArtifactSummaryEntry(rawEntryJson: String): ArtifactSummaryAnswer? {
    val entry = runCatching { artifactSummariesJson.parseToJsonElement(rawEntryJson) }.getOrNull() as? JsonObject ?: return null
    return parseSingleArtifactSummaryJsonObject(entry).takeIf {
        it is ArtifactSummaryAnswer.Ok || it is ArtifactSummaryAnswer.Deleted
    }
}

private fun parseSingleArtifactSummaryJsonObject(entry: JsonObject): ArtifactSummaryAnswer {
    val ok = (entry["ok"] as? JsonPrimitive)?.booleanOrNull
    return when {
        ok == true -> entry["summary"]?.toArtifactSummaryOrNull()?.let(ArtifactSummaryAnswer::Ok) ?: ArtifactSummaryAnswer.Unavailable
        (entry["reason"] as? JsonPrimitive)?.content == "deleted" ->
            artifactDeletedShownOrNull(entry["deleted"])?.let(ArtifactSummaryAnswer::Deleted) ?: ArtifactSummaryAnswer.Unavailable
        // Any other reason, including one this client doesn't know.
        else -> ArtifactSummaryAnswer.Unavailable
    }
}

/**
 * web `artifactDeletedOf`: a deleted answer read into what its card shows; null without a title
 * (then drawn as unavailable). Who and when may be missing: the card then says less.
 */
@RaftCoreInternalApi fun artifactDeletedShownOrNull(answer: JsonElement?): ArtifactDeletedShown? {
    val deleted = answer as? JsonObject ?: return null
    val title = (deleted["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (title.isBlank()) return null
    val actor = deleted["deletedBy"] as? JsonObject
    val deletedBy =
        listOf("displayName", "name")
            .firstNotNullOfOrNull { field -> (actor?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } }
    val deletedAt = (deleted["deletedAt"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    return ArtifactDeletedShown(title = title, deletedBy = deletedBy, deletedAt = deletedAt)
}

private fun JsonElement.toArtifactSummaryOrNull(): ArtifactSummary? {
    val card =
        runCatching { artifactSummariesJson.decodeFromJsonElement(ArtifactCardWireDto.serializer(), this) }.getOrNull()
            ?: run {
                reportProjectionRowDropped("artifact_summary", "decode_failed")
                return null
            }
    return card.toArtifactSummaryOrNull()
}

/** The card as this client shows it; null for a home it can't read. */
@RaftCoreInternalApi fun ArtifactCardWireDto.toArtifactSummaryOrNull(): ArtifactSummary? {
    val card = this
    val home =
        when (card.home.kind) {
            "conversation" ->
                card.home.conversation?.let {
                    ArtifactHome.Conversation(
                        it.name,
                        dm = it.type == "dm",
                        private = it.type == "private",
                        peerDisplayName = it.peerDisplayName?.takeIf { peer -> peer.isNotBlank() },
                        archived = it.archived == true,
                        joint = it.type == "joint",
                        loungeAgent = it.loungeAgent?.normalized(),
                        channelId = it.id?.trim()?.takeIf { id -> id.isNotEmpty() },
                    )
                } ?: run {
                    reportProjectionRowDropped("artifact_summary", "conversation_home_missing")
                    return null
                }
            "server" -> ArtifactHome.Server
            "public" -> ArtifactHome.Public
            else -> {
                reportUnknownTypeDropped("artifact_summary", "home_kind", card.home.kind)
                return null
            }
        }
    val excerpt = card.preview?.takeIf { it.kind == "excerpt" }?.text?.takeIf { it.isNotBlank() }
    val description = card.description?.takeIf { it.isNotBlank() }
    val facts = card.facts
    return ArtifactSummary(
        id = card.id,
        title = card.title,
        description = description ?: excerpt,
        kind = ArtifactKind.fromWire(card.kind),
        version = card.version,
        pinned = card.pinned,
        latestVersion = card.latestVersion,
        home = home,
        descriptionIsExcerpt = description == null && excerpt != null,
        authorName = card.author.displayName,
        updatedAt = card.updatedAt,
        commentCount = card.commentCount,
        facts =
            ArtifactFacts(
                sizeBytes = facts?.sizeBytes ?: 0,
                pages = facts?.pages,
                rows = facts?.rows,
                columns = facts?.columns,
                columnNames = facts?.columnNames.orEmpty(),
                lines = facts?.lines,
                width = facts?.width,
                height = facts?.height,
            ),
        screenshot = card.preview?.screenshotOrNull(),
        coverPath = card.preview?.coverPathOrNull(),
        excerpt = card.preview?.excerptOrNull(),
        unseen = card.unseenOrNull(),
        settled = card.settledOrNull(),
        settledShown = card.settled.isPresent,
        following = card.following,
        fromAnotherServer = card.fromAnotherServer == true,
        author = card.author.toArtifactsHomeActor(),
    )
}

/**
 * The card's `settled` ([ArtifactCardWireDto.settled]) as this client shows it; null while it is
 * Working, where the card says nothing of Settled, and for a value this client can't read, which is
 * logged and drawn as no tag (the card itself still shows).
 */
@RaftCoreInternalApi fun ArtifactCardWireDto.settledOrNull(
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): ArtifactSettled? {
    val value = settled.valueOrNull() ?: return null
    val wire =
        runCatching { artifactSummariesJson.decodeFromJsonElement(ArtifactSettledWireDto.serializer(), value) }.getOrNull()
            ?: run {
                reportUnknownTypeDropped("artifact_summary", "settled", "unreadable", fallback = "no_settled_tag", diagnostics = diagnostics)
                return null
            }
    return ArtifactSettled(by = wire.by.toArtifactsHomeActor(), at = wire.at, version = wire.version)
}

/** Leniently parses [ArtifactCardWireDto.unseen]; null when absent, JSON null, or unreadable. */
@RaftCoreInternalApi fun ArtifactCardWireDto.unseenOrNull(): ArtifactCardUnseen? {
    val raw = unseen?.takeUnless { it is JsonNull } ?: return null
    val wire =
        runCatching { artifactSummariesJson.decodeFromJsonElement(ArtifactCardUnseenWireDto.serializer(), raw) }
            .getOrNull() ?: return null
    val count = wire.newComments.coerceAtLeast(0)
    return ArtifactCardUnseen(
        newerVersion = wire.newerVersion,
        newComments = count,
        firstNewComment = wire.firstNewComment?.trim()?.takeIf { it.isNotEmpty() },
    )
}

@RaftCoreInternalApi interface RaftArtifactSummariesApi {
    suspend fun summaries(serverId: String, targets: List<ArtifactLinkTarget>): HomeNetworkResponse
}

@RaftCoreInternalApi class NetworkRaftArtifactSummariesApi(private val networkClient: RaftNetworkClient) : RaftArtifactSummariesApi {
    override suspend fun summaries(serverId: String, targets: List<ArtifactLinkTarget>): HomeNetworkResponse =
        networkClient.request(
            // An on-screen message's own decoration, as App link previews.
            priority = DataRequestPriority.Visible,
            path = "objects/summaries",
            method = "POST",
            serverIdOverride = ServerId(serverId),
            bodyText = encodeArtifactSummariesRequest(targets),
        )
}
