package build.raft.app.thread

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftCachedImage
import build.raft.app.RaftPendingAttachmentItem
import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.AttachmentUploadCapabilities
import build.raft.app.data.DataResult
import build.raft.app.data.MOBILE_STICKERS_V0_FEATURE_FLAG_KEY
import build.raft.app.data.PlatformFile
import build.raft.app.data.ResolvedSticker
import build.raft.app.data.STICKER_PACKS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StickerCaptionPlacement
import build.raft.app.data.StickerPackItem
import build.raft.app.data.StickerPackManifest
import build.raft.app.data.StickerRef
import build.raft.app.data.StickerTextInput
import build.raft.app.data.formatStickerText
import build.raft.app.data.messageTextBesideAttachments
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.resolveSticker
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.data.stickerCaptionPlacement
import build.raft.app.data.validateStickerRef
import build.raft.app.model.ServerId
import build.raft.app.resources.Res
import build.raft.app.resources.common_remove
import build.raft.app.resources.common_retry
import build.raft.app.resources.common_send
import build.raft.app.resources.rememberRaftUiLocaleTag
import build.raft.app.resources.stringResource
import build.raft.app.resources.thread_otter_caption
import build.raft.app.resources.thread_otter_edit
import build.raft.app.resources.thread_otter_hint
import build.raft.app.resources.thread_otter_original
import build.raft.app.resources.thread_otter_saved
import build.raft.app.resources.thread_otter_star
import build.raft.app.resources.thread_otter_title
import build.raft.app.resources.thread_otter_unstar
import build.raft.app.withRaftFontWeight
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftMessageImageFit
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val LegacyOtterPrefix = "raft-sticker-otter-v1-"
private const val LegacyOtterPackId = "raft.otters"
private const val LegacyOtterPackVersion = 1
private const val StickerCaptionMaxChars = 200

private val LegacyOtterStickerIds =
    listOf(
        "thumbs-up",
        "typing",
        "heart",
        "look",
        "tired",
        "celebrate",
        "stop",
        "tea",
        "shock",
    )

// A filename is a display hint only. Always render the actual attachment on receipt for legacy stickers.
internal fun raftStickerPose(name: String, mime: String?): Int? {
    val ext = when (mime?.substringBefore(';')?.trim()?.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        else -> return null
    }
    return LegacyOtterStickerIds.indices.firstOrNull { name == "$LegacyOtterPrefix$it.$ext" }
}

internal fun legacyOtterPoseToStickerRef(pose: Int): StickerRef? =
    LegacyOtterStickerIds.getOrNull(pose)?.let { stickerId ->
        StickerRef(packId = LegacyOtterPackId, version = LegacyOtterPackVersion, stickerId = stickerId)
    }

internal fun RaftThreadAttachmentItem.resolvedStickerRefOrNull(): StickerRef? =
    sticker ?: raftStickerPose(name, mimeType)?.let(::legacyOtterPoseToStickerRef)

internal fun StickerPackManifest.localizedName(locale: String): String {
    val normalized = locale.trim().lowercase().replace('_', '-')
    return names[normalized] ?: names["en"] ?: packId
}

internal fun StickerPackItem.localizedLabel(locale: String): String {
    val normalized = locale.trim().lowercase().replace('_', '-')
    return labels[normalized] ?: labels["en"] ?: id
}

internal fun StickerPackItem.accessibleTileLabel(locale: String): String =
    "$emoji ${localizedLabel(locale)}"

internal fun stickerOverlayCaptionOrNull(body: String?): String? {
    val trimmed = messageTextBesideAttachments(body.orEmpty(), 1).trim()
    if (trimmed.isEmpty()) return null
    return if (stickerCaptionPlacement(trimmed) == StickerCaptionPlacement.Overlay) trimmed else null
}

internal fun RaftThreadMessageItem.stickerPreviewTextOrNull(locale: String): String? {
    val attachment =
        attachments.singleOrNull()?.takeIf { it.presentation == "sticker" && it.isImageAttachment() } ?: return null
    return formatStickerText(
        StickerTextInput(
            body = body,
            sticker = attachment.sticker,
            legacySticker = true,
        ),
        locale = locale,
    )
}

internal fun defaultBundledStickerPacks(): List<StickerPackManifest> {
    val latestByPackId = linkedMapOf<String, StickerPackManifest>()
    for (pack in STICKER_PACKS) {
        val existing = latestByPackId[pack.packId]
        if (existing == null || pack.version > existing.version) {
            latestByPackId[pack.packId] = pack
        }
    }
    return latestByPackId.values.toList()
}

internal fun availableStickerPacksForCapabilities(capabilities: AttachmentUploadCapabilities?): List<StickerPackManifest> =
    capabilities?.stickers?.supportedStickerPacks() ?: defaultBundledStickerPacks()

internal fun encodeSavedStickerRefs(refs: List<StickerRef>): String =
    refs.distinct().joinToString(",") { "${it.packId}@${it.version}:${it.stickerId}" }

internal fun decodeSavedStickerRefs(raw: String?): List<StickerRef> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(',').mapNotNull { token ->
        val trimmed = token.trim()
        val at = trimmed.indexOf('@')
        val colon = trimmed.indexOf(':', startIndex = (at + 1).coerceAtLeast(0))
        if (at <= 0 || colon <= at + 1 || colon >= trimmed.lastIndex) return@mapNotNull null
        val packId = trimmed.substring(0, at)
        val version = trimmed.substring(at + 1, colon).toIntOrNull() ?: return@mapNotNull null
        val stickerId = trimmed.substring(colon + 1)
        validateStickerRef(packId = packId, version = version, stickerId = stickerId)
            ?.takeIf { resolveSticker(it) != null }
    }.distinct()
}

internal fun migrateLegacyOtterFavorites(raw: String?): List<StickerRef> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(',')
        .mapNotNull { it.trim().toIntOrNull()?.let(::legacyOtterPoseToStickerRef) }
        .distinct()
}

internal fun DataResult<AttachmentUploadCapabilities>.raftStickerCapabilities(): AttachmentUploadCapabilities? =
    (this as? DataResult.Content)?.data

internal fun ReplyCacheProvenance?.raftStickerOwner(server: String?, principal: String?): String? =
    this?.takeIf { it.serverId == server && it.principalId == principal }?.namespaceId

internal fun stickerCanonicalFile(item: StickerPackItem, bytes: ByteArray): PlatformFile = PlatformFile(
    id = newThreadSendRandomId(),
    fileName = "${item.id}.webp",
    mimeType = item.mimeType,
    sizeBytes = bytes.size.toLong(),
    bytes = bytes,
)

private fun ThreadRouteComposerActions.stickerAuthority() =
    if (payload.canSend && !threadLimitLocked && renderSlice.writeActionsEnabled)
        dataSource.captureThreadLocalSendAuthority(threadViewModel.state.value, replyCacheProvenance)
    else null

// Use the same optimistic row, journal and retry as a regular send, without taking
// ownership of the composer's draft, queued files, mentions, or task mode.
private suspend fun ThreadRouteComposerActions.sendSticker(
    authority: ThreadLocalSendAuthority,
    ref: StickerRef,
    item: StickerPackItem,
    captionBody: String,
    file: PlatformFile,
    localId: String,
    randomId: String,
    current: () -> ThreadRouteComposerActions,
): Boolean {
    val channel = payload.composerSendTargetChannelId() ?: return false
    fun valid(): Boolean {
        val now = current()
        return now.threadInstanceKey == threadInstanceKey && now.currentServerId == currentServerId &&
            now.currentSession?.user?.id == currentSession?.user?.id &&
            now.payload.composerSendTargetChannelId() == channel && now.stickerAuthority() == authority
    }
    if (!valid()) return false
    val expected = dataSource.captureExternalShareSendAuthority() ?: return false
    if (expected.accountId != currentSession?.user?.id || expected.serverId != currentServerId || !valid()) return false
    val operation = dataSource.captureDirectAttachmentUploadOperation()?.takeIf { it.authority == expected } ?: return false
    val capabilities = dataSource.attachmentUploadCapabilities(operation).raftStickerCapabilities() ?: return false
    val limits = capabilities.stickers
    if (!valid()) return false
    val maxSide = maxOf(item.width, item.height)
    val key = limits?.let {
        if (it.maxBytes < file.bytes.size || it.maxEdgePx < maxSide || file.mimeType !in it.mimeTypes) return false
        val scope = build.raft.app.raftSha256Hex(
            "${expected.environmentId}|${expected.serverId}|${expected.accountId}".encodeToByteArray()
        )
        "raft.sticker.source.$scope.${build.raft.app.raftSha256Hex(file.bytes)}"
    }
    // Only send `attachmentStickers` when the server advertises support for this pack & version
    // (`slock#19290`). Older servers omit `stickers.packs` and accept `attachmentPresentations` alone.
    val negotiatedStickerRef = ref.takeIf { limits?.supportsSticker(it) == true }
    val source = key?.let { raftSharedPreferenceStore().getString(it) }
    val result = dataSource.uploadSticker(channel, file, source, expected)
    if (result !is DataResult.Content) return false
    val uploaded = result.data.attachments.singleOrNull() ?: return false
    val id = uploaded.id.value
    var admitted = false
    try {
        if (!valid()) return false
        val context = RaftThreadPendingSendContext(
            channelId = channel,
            body = threadComposerMessageBodyForSend(captionBody, 1),
            attachmentIds = listOf(id),
            stickerSourceKey = key,
            stickerRef = negotiatedStickerRef,
            attachments = listOf(
                RaftPendingAttachmentItem(
                    id = id,
                    fileName = uploaded.name,
                    sizeBytes = uploaded.sizeBytes,
                    mimeType = uploaded.mimeType,
                )
            ),
            mentionChannelId = composerSurface.mentionScopeChannelId,
            parentMessageId = composerSurface.parentMessageId,
            streamChannelId = composerSurface.streamChannelId,
            memberScopedMentions = payload.memberScopedMentions,
            randomId = randomId,
        )
        // Seed the local image cache before send admission so the canonical echo renders directly
        // from local bytes without needing a remote download even if the network drops right after
        // send or retry (#proj-mobile:#692).
        build.raft.app.image.RaftSentAttachmentLocalImages.registry.registerBytes(id, file.bytes, file.mimeType)
        val message = buildThreadPendingSendMessage(
            localId, context, currentSession, buildThreadPendingSendTimestampLabel(bridge, payload.nowEpochMillis)
        )
        admitted = threadViewModel.admitLocalSend(message, authority.provenance, authority.route)
        if (admitted) sendPendingLocalMessage(localId, context, startedFromComposer = false, authority = authority)
        return admitted
    } finally {
        if (!admitted) withContext(NonCancellable) { dataSource.discardDraftAttachment(currentServerId, id) }
    }
}

private data class Pick(val initialRef: StickerRef?, val original: (() -> Unit)?)
private val LocalPick = compositionLocalOf<((StickerRef?, (() -> Unit)?) -> Unit)?> { null }

@Composable
internal fun raftStickerPickerAction(): (() -> Unit)? {
    val open = LocalPick.current ?: return null
    return { open(null, null) }
}

@Composable
internal fun RaftStickerMessage(
    attachment: RaftThreadAttachmentItem,
    messageBody: String,
    overlayCaption: String?,
    pending: Boolean,
    view: () -> Unit,
) {
    val open = LocalPick.current
    val locale = rememberRaftUiLocaleTag()
    val resolvedBundled = remember(attachment.sticker) { attachment.sticker?.let(::resolveSticker) }
    val pickerRef = remember(attachment.sticker, attachment.name, attachment.mimeType) {
        attachment.resolvedStickerRefOrNull()?.takeIf { resolveSticker(it) != null }
    }
    // When the caption is overlaid on the sticker, the separate message body block is hidden, so
    // the sticker's accessible description carries both the user's words (first) and the sticker's
    // meaning. When the body is rendered separately, describe the sticker alone to avoid reading
    // the body twice.
    val accessibleText =
        remember(overlayCaption, messageBody, attachment.sticker, attachment.presentation, locale) {
            formatStickerText(
                StickerTextInput(
                    body = if (overlayCaption != null) messageBody else null,
                    sticker = attachment.sticker,
                    legacySticker = attachment.presentation == "sticker",
                ),
                locale = locale,
            )
        }
    Box(
        Modifier.size(132.dp)
            .semantics(mergeDescendants = true) { contentDescription = accessibleText }
            .raftClickable(
                enabled = !pending,
                onClick = { if (open != null && pickerRef != null) open(pickerRef, view) else view() },
            )
    ) {
        RaftStickerArtwork(
            size = 132.dp,
            overlayCaption = overlayCaption,
            image = { imageModifier ->
                if (resolvedBundled != null) {
                    RaftCachedImage(
                        source = resolvedBundled.item.bundledFile.imageUrl,
                        contentDescription = null,
                        modifier = imageModifier,
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Box(imageModifier) {
                        ThreadImageAttachmentContent(attachment, RaftMessageImageFit.Contain)
                    }
                }
            },
        )
    }
}

@Composable
private fun RaftStickerArtwork(
    size: Dp,
    overlayCaption: String?,
    image: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = size.value / 168f
    val imageSize = if (overlayCaption == null) size else (141f * scale).dp
    val measurer = rememberTextMeasurer()
    val baseStyle = RaftTheme.typography.headline.withRaftFontWeight(FontWeight.ExtraBold)
    Box(modifier.size(size)) {
        image(Modifier.size(imageSize).align(Alignment.TopCenter))
        if (overlayCaption != null) {
            Canvas(Modifier.fillMaxSize()) {
                val maxTextWidthPx = size.toPx() * (140f / 168f)
                fun measure(points: Float) = measurer.measure(
                    text = overlayCaption,
                    style = baseStyle.copy(fontSize = (points * scale).sp, lineHeight = (34f * scale).sp),
                    softWrap = false,
                    maxLines = 1,
                )
                var points = 28f
                var text = measure(points)
                while (text.size.width > maxTextWidthPx && points > 10f) {
                    points = (points * maxTextWidthPx / text.size.width - 0.1f).coerceAtLeast(10f)
                    text = measure(points)
                }
                val capsuleWidth = text.size.width + (22f * scale).dp.toPx()
                val capsuleHeight = (44f * scale).dp.toPx()
                val center = Offset(
                    this.size.width / 2f,
                    this.size.height - (8f * scale).dp.toPx() - capsuleHeight / 2f,
                )
                rotate(-5f, center) {
                    fun capsule(inset: Float, color: Color) {
                        val radius = capsuleHeight / 2f - inset
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(center.x - capsuleWidth / 2f + inset, center.y - radius),
                            size = Size(capsuleWidth - 2f * inset, 2f * radius),
                            cornerRadius = CornerRadius(radius),
                        )
                    }
                    capsule(0f, Color.White) // raft-color: fixed white outline on sticker caption pill
                    capsule((3f * scale).dp.toPx(), Color(0xFF231919)) // raft-color: caption pill background stays dark across themes
                    drawText(
                        textLayoutResult = text,
                        color = Color.White, // raft-color: white lettering on fixed dark sticker caption pill
                        topLeft = Offset(
                            center.x - text.size.width / 2f,
                            center.y - text.size.height / 2f,
                        ),
                    )
                }
            }
        }
    }
}

// Pre-upload rows exist only in this thread. Never journal a placeholder attachment ID.
internal data class RaftStickerUpload(
    val message: RaftThreadMessageItem,
    val resolved: ResolvedSticker,
    val overlayCaption: String? = null,
    val observedInStore: Boolean = false,
    val retry: (() -> Unit)? = null,
    val remove: (() -> Unit)? = null,
)

internal class RaftStickerOutbox {
    val pending = mutableStateMapOf<String, RaftStickerUpload>()
    val uploads = Mutex()
}

internal val LocalRaftStickerOutbox = compositionLocalOf<RaftStickerOutbox?> { null }

@Composable
internal fun rememberRaftStickerOutbox(
    flags: SharedServerFeatureFlags, provenance: ReplyCacheProvenance?, thread: String,
): RaftStickerOutbox? {
    val owner = provenance?.namespaceId ?: return null
    val server = provenance.serverId
    val revision = rememberServerFeatureFlagRevision(flags)
    val enabled = remember(flags, server, revision) {
        flags.isEnabled(ServerId(server), MOBILE_STICKERS_V0_FEATURE_FLAG_KEY)
    }
    return remember(enabled, server, owner, thread) { if (enabled) RaftStickerOutbox() else null }
}

internal fun List<RaftThreadAttachmentItem>.raftStickerOrNull(enabled: Boolean): RaftThreadAttachmentItem? =
    if (enabled) singleOrNull()?.takeIf { it.presentation == "sticker" && it.isImageAttachment() } else null

internal fun RaftThreadMessageItem.matchesRaftSticker(local: RaftThreadMessageItem): Boolean =
    id == local.id || (local.randomId != null && randomId == local.randomId && authorId == local.authorId)

@Composable
internal fun ThreadTimelineSlice.withRaftStickerPreviews(outbox: RaftStickerOutbox?): ThreadTimelineSlice {
    if (outbox == null || outbox.pending.isEmpty()) return this
    val extra = mutableListOf<RaftThreadMessageItem>()
    for ((id, upload) in outbox.pending) {
        val actual = messages.firstOrNull { it.matchesRaftSticker(upload.message) }
        when {
            actual == null && !upload.observedInStore -> extra.add(upload.message)
            actual == null || !actual.isSendingLocalSend() -> SideEffect { outbox.pending.remove(id) }
            !upload.observedInStore -> SideEffect { outbox.pending[id] = upload.copy(observedInStore = true) }
        }
    }
    if (extra.isEmpty()) return this
    return copy(status = "content", messages = messages + extra.sortedBy { it.localSendOrder })
}

@Composable
internal fun RaftStickerPreview(upload: RaftStickerUpload) {
    val locale = rememberRaftUiLocaleTag()
    val ref = StickerRef(upload.resolved.pack.packId, upload.resolved.pack.version, upload.resolved.item.id)
    val accessibleText = remember(upload.overlayCaption, upload.message.body, ref, locale) {
        formatStickerText(
            StickerTextInput(
                body = if (upload.overlayCaption != null) upload.message.body else null,
                sticker = ref,
                legacySticker = true,
            ),
            locale = locale,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs)) {
        Box(
            Modifier.size(132.dp).semantics(mergeDescendants = true) { contentDescription = accessibleText }
        ) {
            RaftStickerArtwork(
                size = 132.dp,
                overlayCaption = upload.overlayCaption,
                image = { imageModifier ->
                    RaftCachedImage(
                        source = upload.resolved.item.bundledFile.imageUrl,
                        contentDescription = null,
                        modifier = imageModifier,
                        contentScale = ContentScale.Fit,
                    )
                },
            )
        }
        if (upload.retry != null && upload.remove != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs)) {
                RaftButton(text = stringResource(Res.string.common_retry), onClick = upload.retry)
                RaftButton(text = stringResource(Res.string.common_remove), onClick = upload.remove)
            }
        }
    }
}

@Composable
internal fun RaftStickerHost(
    outbox: RaftStickerOutbox?, actions: ThreadRouteComposerActions?, active: Boolean, content: @Composable () -> Unit,
) {
    val owner = actions?.replyCacheProvenance.raftStickerOwner(actions?.currentServerId, actions?.currentSession?.user?.id)
    val allowed = owner != null && outbox != null && actions != null && active && actions.payload.canSend &&
        !actions.threadLimitLocked && actions.renderSlice.writeActionsEnabled
    var pick by remember(outbox, allowed) { mutableStateOf<Pick?>(null) }
    val open = remember(outbox, allowed) {
        { ref: StickerRef?, original: (() -> Unit)? -> pick = Pick(ref, original) }
    }
    CompositionLocalProvider(LocalPick provides open.takeIf { allowed }, LocalRaftStickerOutbox provides outbox) { content() }
    if (actions == null || outbox == null) return
    val latest by rememberUpdatedState(actions)
    key(outbox) {
        val bundledBytes = remember { mutableMapOf<String, ByteArray>() }
        // Survives closing the picker, but never crosses a route or account change.
        val scope = rememberCoroutineScope()
        val request = pick ?: return
        var capabilities by remember(actions.currentServerId) { mutableStateOf<AttachmentUploadCapabilities?>(null) }
        LaunchedEffect(request, actions.currentServerId) {
            val op = latest.dataSource.captureDirectAttachmentUploadOperation() ?: return@LaunchedEffect
            capabilities = latest.dataSource.attachmentUploadCapabilities(op).raftStickerCapabilities()
        }
        val availablePacks = remember(capabilities) { availableStickerPacksForCapabilities(capabilities) }
        val prefsV2 = "raft.stickers.v2.saved.${actions.currentServerId}.${actions.currentSession?.user?.id}"
        val prefsLegacy = "raft.stickers.otter.v1.${actions.currentServerId}.${actions.currentSession?.user?.id}"
        StickerSheet(
            request = request,
            availablePacks = availablePacks,
            prefsV2 = prefsV2,
            prefsLegacy = prefsLegacy,
            dismiss = { pick = null },
            attach = attach@{ ref, resolved, captionBody ->
                if (pick !== request) return@attach
                val thread = actions.threadInstanceKey
                val channel = actions.payload.composerSendTargetChannelId()
                if (owner == null || channel == null || actions.stickerAuthority() == null || outbox.pending.size >= 8) {
                    actions.bridge.toast(actions.genericThreadErrorLabel)
                    return@attach
                }
                val localId = ThreadLocalSendNextId.next(actions.payload.instanceId)
                val randomId = newThreadSendRandomId()
                val normalizedBody = threadComposerMessageBodyForSend(captionBody, 1)
                val context = RaftThreadPendingSendContext(
                    channelId = channel,
                    randomId = randomId,
                    body = normalizedBody,
                    stickerRef = ref,
                    streamChannelId = actions.composerSurface.streamChannelId,
                    attachments = listOf(
                        RaftPendingAttachmentItem(
                            id = localId,
                            fileName = "${resolved.item.id}.webp",
                            mimeType = resolved.item.mimeType,
                        )
                    ),
                )
                val row = buildThreadPendingSendMessage(
                    localId, context, actions.currentSession,
                    buildThreadPendingSendTimestampLabel(actions.bridge, actions.payload.nowEpochMillis),
                )
                val overlayCaption = stickerOverlayCaptionOrNull(normalizedBody)
                val upload = RaftStickerUpload(
                    message = row.copy(isStickerUploadPreview = true),
                    resolved = resolved,
                    overlayCaption = overlayCaption,
                )
                fun submit() {
                    outbox.pending[localId] = upload
                    scope.launch {
                        val sent = runCatchingPreservingCancellation {
                            outbox.uploads.withLock {
                                val data = bundledBytes[resolved.item.bundledFile.path] ?: withContext(Dispatchers.Default) {
                                    Res.readBytes(resolved.item.bundledFile.path)
                                }.also { bundledBytes[resolved.item.bundledFile.path] = it }
                                // Recapture after waiting for other uploads and on each retry. Token
                                // refresh is allowed, changing the destination or account is not.
                                val current = latest
                                if (current.threadInstanceKey != thread ||
                                    current.payload.composerSendTargetChannelId() != channel ||
                                    current.replyCacheProvenance.raftStickerOwner(
                                        current.currentServerId, current.currentSession?.user?.id,
                                    ) != owner
                                ) return@withLock false
                                val authority = current.stickerAuthority() ?: return@withLock false
                                current.sendSticker(
                                    authority = authority,
                                    ref = ref,
                                    item = resolved.item,
                                    captionBody = captionBody,
                                    file = stickerCanonicalFile(resolved.item, data),
                                    localId = localId,
                                    randomId = randomId,
                                ) { latest }
                            }
                        }.getOrDefault(false)
                        if (!sent) {
                            outbox.pending[localId] = upload.copy(
                                retry = { if (outbox.pending[localId]?.retry != null) submit() },
                                remove = { outbox.pending.remove(localId) },
                            )
                        }
                    }
                }
                pick = null
                submit()
            },
        )
    }
}

@Composable
private fun StickerTile(
    item: StickerPackItem,
    locale: String,
    modifier: Modifier,
) {
    val label = remember(item, locale) { item.accessibleTileLabel(locale) }
    Box(modifier.semantics(mergeDescendants = true) { contentDescription = label }) {
        RaftCachedImage(
            source = item.bundledFile.imageUrl,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun StickerSheet(
    request: Pick,
    availablePacks: List<StickerPackManifest>,
    prefsV2: String,
    prefsLegacy: String,
    dismiss: () -> Unit,
    attach: (StickerRef, ResolvedSticker, String) -> Unit,
) {
    val locale = rememberRaftUiLocaleTag()
    val store = remember { raftSharedPreferenceStore() }
    var saved by remember(prefsV2, prefsLegacy) {
        val rawV2 = store.getString(prefsV2)
        val loaded =
            if (rawV2 != null) {
                decodeSavedStickerRefs(rawV2)
            } else {
                migrateLegacyOtterFavorites(store.getString(prefsLegacy)).also { migrated ->
                    if (migrated.isNotEmpty()) {
                        store.putString(prefsV2, encodeSavedStickerRefs(migrated))
                    }
                }
            }
        mutableStateOf(loaded)
    }
    val availablePackKeys = remember(availablePacks) {
        availablePacks.map { "${it.packId}@${it.version}" }.toSet()
    }
    var activePackIndex by remember(availablePacks) { mutableStateOf(0) }
    val activePack = availablePacks.getOrNull(activePackIndex) ?: availablePacks.firstOrNull()
    var selectedRef by remember(request) {
        mutableStateOf(
            request.initialRef?.takeIf { ref ->
                "${ref.packId}@${ref.version}" in availablePackKeys && resolveSticker(ref) != null
            }
        )
    }
    var caption by remember(request) { mutableStateOf("") }

    val selectedResolved = remember(selectedRef) { selectedRef?.let(::resolveSticker) }
    val visibleSaved = remember(saved, availablePackKeys) {
        saved.filter { "${it.packId}@${it.version}" in availablePackKeys }
    }
    val trimmedCaption = caption.trim()
    val overlayCaption = remember(trimmedCaption) { stickerOverlayCaptionOrNull(trimmedCaption) }
    val sendPlain: (StickerRef) -> Unit = { ref ->
        resolveSticker(ref)?.let { resolved -> attach(ref, resolved, "") }
    }
    RaftSheet(
        title = activePack?.localizedName(locale) ?: stringResource(Res.string.thread_otter_title),
        onDismissRequest = dismiss,
        showClose = true,
        rowActions = {
            val currentRef = selectedRef
            val currentResolved = selectedResolved
            if (currentRef != null && currentResolved != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftButton(
                        text = stringResource(if (currentRef in saved) Res.string.thread_otter_unstar else Res.string.thread_otter_star),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            saved = if (currentRef in saved) saved - currentRef else listOf(currentRef) + saved
                            store.putString(prefsV2, encodeSavedStickerRefs(saved))
                        },
                    )
                    RaftButton(
                        text = stringResource(Res.string.common_send),
                        modifier = Modifier.weight(1.3f),
                        variant = RaftButtonVariant.Primary,
                        onClick = { attach(currentRef, currentResolved, caption) },
                    )
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (availablePacks.size > 1) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availablePacks.forEachIndexed { index, pack ->
                        RaftButton(
                            text = pack.localizedName(locale),
                            variant = if (index == activePackIndex) RaftButtonVariant.Primary else RaftButtonVariant.Ghost,
                            onClick = {
                                activePackIndex = index
                                selectedRef = null
                            },
                        )
                    }
                }
            }
            val currentRef = selectedRef
            val currentResolved = selectedResolved
            if (currentRef != null && currentResolved != null) {
                val previewDescription = remember(trimmedCaption, currentRef, locale) {
                    formatStickerText(
                        StickerTextInput(body = trimmedCaption, sticker = currentRef, legacySticker = true),
                        locale = locale,
                    )
                }
                Box(Modifier.semantics(mergeDescendants = true) { contentDescription = previewDescription }) {
                    RaftStickerArtwork(
                        size = 168.dp,
                        overlayCaption = overlayCaption,
                        image = { imageModifier ->
                            RaftCachedImage(
                                source = currentResolved.item.bundledFile.imageUrl,
                                contentDescription = null,
                                modifier = imageModifier,
                                contentScale = ContentScale.Fit,
                            )
                        },
                    )
                }
                if (overlayCaption == null && trimmedCaption.isNotEmpty()) {
                    RaftText(
                        text = trimmedCaption,
                        style = RaftTheme.typography.callout,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                RaftText(
                    text = currentResolved.item.accessibleTileLabel(locale),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    currentResolved.pack.items.forEach { item ->
                        val itemRef = StickerRef(currentResolved.pack.packId, currentResolved.pack.version, item.id)
                        val shape = RoundedCornerShape(14.dp)
                        StickerTile(
                            item = item,
                            locale = locale,
                            modifier = Modifier.size(58.dp)
                                .then(if (currentRef == itemRef) Modifier.border(2.dp, RaftTheme.colors.foreground, shape) else Modifier)
                                .raftClickable(shape = shape, onClick = { selectedRef = itemRef })
                                .padding(3.dp),
                        )
                    }
                }
                RaftTextField(
                    value = caption,
                    onValueChange = { if (it.length <= StickerCaptionMaxChars) caption = it },
                    placeholder = stringResource(Res.string.thread_otter_caption),
                    modifier = Modifier.fillMaxWidth(),
                )
                request.original?.let { show ->
                    RaftButton(
                        text = stringResource(Res.string.thread_otter_original),
                        variant = RaftButtonVariant.Ghost,
                        onClick = { dismiss(); show() },
                    )
                }
            }
            if (currentRef == null && activePack != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RaftText(
                        stringResource(Res.string.thread_otter_hint),
                        style = RaftTheme.typography.callout,
                        modifier = Modifier.weight(1f),
                    )
                    val firstRef = visibleSaved.firstOrNull()
                        ?: activePack.items.firstOrNull()?.let { StickerRef(activePack.packId, activePack.version, it.id) }
                    if (firstRef != null) {
                        RaftButton(
                            text = stringResource(Res.string.thread_otter_edit),
                            onClick = { selectedRef = firstRef },
                        )
                    }
                }
                if (visibleSaved.isNotEmpty()) {
                    RaftText(stringResource(Res.string.thread_otter_saved), style = RaftTheme.typography.callout)
                    StickerGrid(
                        items = visibleSaved.mapNotNull { ref -> resolveSticker(ref)?.let { ref to it.item } },
                        locale = locale,
                        send = sendPlain,
                        choose = { selectedRef = it },
                    )
                }
                StickerGrid(
                    items = activePack.items.map { item -> StickerRef(activePack.packId, activePack.version, item.id) to item },
                    locale = locale,
                    send = sendPlain,
                    choose = { selectedRef = it },
                )
            }
        }
    }
}

@Composable
private fun StickerGrid(
    items: List<Pair<StickerRef, StickerPackItem>>,
    locale: String,
    send: (StickerRef) -> Unit,
    choose: (StickerRef) -> Unit,
) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            row.forEach { (ref, item) ->
                StickerTile(
                    item = item,
                    locale = locale,
                    modifier = Modifier.size(80.dp).raftClickable(onClick = { send(ref) }, onLongClick = { choose(ref) }),
                )
            }
        }
    }
}
