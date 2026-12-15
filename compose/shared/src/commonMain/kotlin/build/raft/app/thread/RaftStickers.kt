package build.raft.app.thread

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import build.raft.app.withRaftFontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import build.raft.app.ComposerIconButton
import build.raft.app.RaftAppSpacing
import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.AttachmentUploadCapabilities
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPendingAttachmentItem
import build.raft.app.data.DataResult
import build.raft.app.data.runCatchingPreservingCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import org.jetbrains.compose.resources.imageResource
import build.raft.app.data.PlatformFile
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftMessageImageFit
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.MOBILE_STICKERS_V0_FEATURE_FLAG_KEY
import build.raft.app.model.ServerId

private const val OtterPrefix = "raft-sticker-otter-v1-"
private val poses = 0..8

// A filename is a display hint only. Always render the actual attachment on receipt.
internal fun raftStickerPose(name: String, mime: String?): Int? {
    val ext = when (mime?.substringBefore(';')?.trim()?.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        else -> return null
    }
    return poses.firstOrNull { name == "$OtterPrefix$it.$ext" }
}

internal expect fun encodeOtterWebp(bitmap: ImageBitmap, quality: Int): ByteArray

internal fun raftStickerBytes(encode: (Int) -> ByteArray): ByteArray {
    val original = encode(95)
    return if (original.size <= 256 * 1024) original else encode(80)
}

internal fun DataResult<AttachmentUploadCapabilities>.raftStickerCapabilities(): AttachmentUploadCapabilities? =
    (this as? DataResult.Content)?.data

internal fun ReplyCacheProvenance?.raftStickerOwner(server: String?, principal: String?): String? =
    this?.takeIf { it.serverId == server && it.principalId == principal }?.namespaceId

internal fun stickerFile(pose: Int, bytes: ByteArray) = PlatformFile(
    id = newThreadSendRandomId(),
    fileName = "$OtterPrefix$pose.webp",
    mimeType = "image/webp",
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
    val key = limits?.let {
        if (it.maxBytes < file.bytes.size || it.maxEdgePx < 512 || file.mimeType !in it.mimeTypes) return false
        val scope = build.raft.app.raftSha256Hex(
            "${expected.environmentId}|${expected.serverId}|${expected.accountId}".encodeToByteArray()
        )
        "raft.sticker.source.$scope.${build.raft.app.raftSha256Hex(file.bytes)}"
    }
    val source = key?.let { raftSharedPreferenceStore().getString(it) }
    val result = dataSource.uploadSticker(channel, file, source, expected)
    if (result !is DataResult.Content) return false
    val item = result.data.attachments.singleOrNull() ?: return false
    val id = item.id.value
    var admitted = false
    try {
        if (!valid()) return false
        val context = RaftThreadPendingSendContext(
            channelId = channel,
            body = threadComposerMessageBodyForSend("", 1),
            attachmentIds = listOf(id),
            stickerSourceKey = key,
            attachments = listOf(RaftPendingAttachmentItem(
                id = id, fileName = item.name, sizeBytes = item.sizeBytes, mimeType = item.mimeType
            )),
            mentionChannelId = composerSurface.mentionScopeChannelId,
            parentMessageId = composerSurface.parentMessageId,
            streamChannelId = composerSurface.streamChannelId,
            memberScopedMentions = payload.memberScopedMentions,
            randomId = randomId,
        )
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

private data class StickerArt(val bitmap: ImageBitmap, val plain: Boolean)
private data class Pick(val pose: Int?, val original: (() -> Unit)?)
private val LocalPick = compositionLocalOf<((Int?, (() -> Unit)?) -> Unit)?> { null }

@Composable
internal fun RaftStickerMenuItem(dismiss: () -> Unit) {
    val open = LocalPick.current ?: return
    build.raft.designsystem.components.RaftMenuItem(
        text = stringResource(Res.string.thread_otter_title),
        onClick = { dismiss(); open(null, null) },
    )
}

@Composable
internal fun RaftStickerButton(enabled: Boolean) {
    val open = LocalPick.current ?: return
    ComposerIconButton(
        icon = RaftLucideIconName.SmilePlus,
        enabled = enabled,
        contentDescription = stringResource(Res.string.thread_otter_title),
        onClick = { open(null, null) }
    )
}

@Composable
internal fun RaftStickerMessage(
    attachment: RaftThreadAttachmentItem,
    pose: Int?,
    pending: Boolean,
    view: () -> Unit,
) {
    val open = LocalPick.current
    Box(
        Modifier.size(132.dp)
            .raftClickable(enabled = !pending, onClick = { if (open != null && pose != null) open(pose, view) else view() })
    ) {
        ThreadImageAttachmentContent(attachment, RaftMessageImageFit.Contain)
    }
}

// Pre-upload rows exist only in this thread. Never journal a placeholder attachment ID.
internal data class RaftStickerUpload(
    val message: RaftThreadMessageItem,
    val bitmap: ImageBitmap,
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
    Column(verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs)) {
        androidx.compose.foundation.Image(
            bitmap = upload.bitmap, contentDescription = stringResource(Res.string.thread_otter_title),
            modifier = Modifier.size(132.dp), filterQuality = FilterQuality.High,
        )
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
        { pose: Int?, original: (() -> Unit)? -> pick = Pick(pose, original) }
    }
    CompositionLocalProvider(LocalPick provides open.takeIf { allowed }, LocalRaftStickerOutbox provides outbox) { content() }
    if (actions == null || outbox == null) return
    val latest by rememberUpdatedState(actions)
    key(outbox) {
        val encoded = remember { mutableMapOf<Int, ByteArray>() }
        // Survives closing the picker, but never crosses a route or account change.
        val scope = rememberCoroutineScope()
        val request = pick ?: return
        val prefs = "raft.stickers.otter.v1.${actions.currentServerId}.${actions.currentSession?.user?.id}"
        StickerSheet(request, prefs, dismiss = { pick = null }, attach = attach@{ pose, artwork ->
            if (pick !== request) return@attach
            val thread = actions.threadInstanceKey
            val channel = actions.payload.composerSendTargetChannelId()
            if (owner == null || channel == null || actions.stickerAuthority() == null || outbox.pending.size >= 8) {
                actions.bridge.toast(actions.genericThreadErrorLabel)
                return@attach
            }
            val localId = ThreadLocalSendNextId.next(actions.payload.instanceId)
            val randomId = newThreadSendRandomId()
            val context = RaftThreadPendingSendContext(
                channelId = channel, randomId = randomId, body = threadComposerMessageBodyForSend("", 1),
                streamChannelId = actions.composerSurface.streamChannelId,
                attachments = listOf(RaftPendingAttachmentItem(
                    id = localId, fileName = "$OtterPrefix$pose.webp", mimeType = "image/webp",
                )),
            )
            val row = buildThreadPendingSendMessage(
                localId, context, actions.currentSession,
                buildThreadPendingSendTimestampLabel(actions.bridge, actions.payload.nowEpochMillis),
            )
            val upload = RaftStickerUpload(row.copy(isStickerUploadPreview = true), artwork.bitmap)
            fun submit() {
                outbox.pending[localId] = upload
                scope.launch {
                    val sent = runCatchingPreservingCancellation {
                        outbox.uploads.withLock {
                            val cached = if (artwork.plain) encoded[pose] else null
                            val data = cached ?: withContext(Dispatchers.Default) {
                                raftStickerBytes { quality -> encodeOtterWebp(artwork.bitmap, quality) }
                            }.also { if (artwork.plain) encoded[pose] = it }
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
                            current.sendSticker(authority, stickerFile(pose, data), localId, randomId) { latest }
                        }
                    }.getOrDefault(false)
                    if (!sent) {
                        outbox.pending[localId] = upload.copy(
                            retry = { if (outbox.pending[localId]?.retry != null) submit() },
                            remove = { outbox.pending.remove(localId) },
                        )
                        latest.bridge.toast(latest.genericThreadErrorLabel)
                    }
                }
            }
            pick = null
            submit()
        })
    }
}

@Composable
private fun OtterTile(atlas: ImageBitmap, pose: Int, modifier: Modifier) {
    val label = stringResource(Res.string.thread_otter_pose, pose + 1)
    Canvas(modifier.semantics { contentDescription = label }) {
        drawOtter(atlas, pose, size.width.toInt())
    }
}

private fun DrawScope.drawOtter(atlas: ImageBitmap, pose: Int, side: Int) {
    val cell = atlas.width / 3
    if (cell <= 0 || atlas.height < 3 * cell) return
    drawImage(
        image = atlas,
        srcOffset = IntOffset((pose % 3) * cell, (pose / 3) * cell),
        srcSize = IntSize(cell, cell),
        dstSize = IntSize(side, side),
        dstOffset = IntOffset((size.width.toInt() - side) / 2, 0),
        filterQuality = FilterQuality.High,
    )
}

// Fixed artwork coordinates keep the saved lettering independent of display density and font scale.
@Composable
private fun stickerArtwork(atlas: ImageBitmap, pose: Int, caption: String): ImageBitmap {
    val measurer = rememberTextMeasurer()
    val style = RaftTheme.typography.headline.withRaftFontWeight(FontWeight.ExtraBold)
    return remember(atlas, pose, caption, style, measurer) {
        val scale = 6
        val side = 168 * scale
        val density = Density(scale.toFloat())
        val bitmap = ImageBitmap(side, side)
        CanvasDrawScope().draw(
            density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bitmap),
            Size(side.toFloat(), side.toFloat())
        ) {
            drawOtter(atlas, pose, if (caption.isEmpty()) side else 141 * scale)
            if (caption.isEmpty()) return@draw
            fun measure(points: Float) = measurer.measure(
                text = caption,
                style = style.copy(fontSize = points.sp, lineHeight = 34.sp),
                softWrap = false, maxLines = 1, density = density,
            )
            var points = 28f
            var text = measure(points)
            while (text.size.width > 140 * scale && points > 10f) {
                points = (points * 140 * scale / text.size.width - 0.1f).coerceAtLeast(10f)
                text = measure(points)
            }
            val width = text.size.width + 22.dp.toPx()
            val height = 44.dp.toPx()
            val center = Offset(size.width / 2, size.height - 8.dp.toPx() - height / 2)
            // Rotate the canvas before rasterization. Two filled paths avoid a dark hairline
            // from antialiasing a white stroke over a coincident dark outer edge.
            rotate(-5f, center) {
                fun capsule(inset: Float, color: Color) {
                    val radius = height / 2 - inset
                    drawRoundRect(
                        color, Offset(center.x - width / 2 + inset, center.y - radius),
                        Size(width - 2 * inset, 2 * radius), CornerRadius(radius)
                    )
                }
                capsule(0f, Color.White) // raft-color: fixed white outline in the exported sticker
                capsule(3.dp.toPx(), Color(0xFF231919)) // raft-color: exported caption background stays dark across themes
                drawText(text, color = Color.White, topLeft = Offset( // raft-color: white lettering on the fixed dark sticker background
                    center.x - text.size.width / 2f, center.y - text.size.height / 2f
                ))
            }
        }
        bitmap
    }
}

@Composable
private fun StickerSheet(
    request: Pick,
    prefs: String,
    dismiss: () -> Unit,
    attach: (Int, StickerArt) -> Unit,
) {
    val atlas = imageResource(Res.drawable.raft_sticker_otters)
    val store = remember { raftSharedPreferenceStore() }
    var saved by remember(prefs) {
        mutableStateOf(store.getString(prefs).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.filter { it in poses }.distinct())
    }
    var pose by remember { mutableStateOf(request.pose) }
    var caption by remember { mutableStateOf("") }

    val selected = pose
    val preview = selected?.let { stickerArtwork(atlas, it, caption.trim()) }
    val sendRaw: (Int) -> Unit = { n ->
        val raw = ImageBitmap(512, 512)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(raw), Size(512f, 512f)) {
            drawOtter(atlas, n, 512)
        }
        attach(n, StickerArt(raw, true))
    }
    RaftSheet(
        title = stringResource(Res.string.thread_otter_title),
        onDismissRequest = dismiss,
        showClose = true,
        rowActions = {
            if (selected != null && preview != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftButton(
                        text = stringResource(if (selected in saved) Res.string.thread_otter_unstar else Res.string.thread_otter_star),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            saved = if (selected in saved) saved - selected else listOf(selected) + saved
                            store.putString(prefs, saved.joinToString(","))
                        }
                    )
                    RaftButton(
                        text = stringResource(Res.string.common_send),
                        modifier = Modifier.weight(1.3f),
                        variant = RaftButtonVariant.Primary,
                        enabled = atlas.width >= 3,
                        onClick = { attach(selected, StickerArt(preview, caption.isBlank())) }
                    )
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (selected != null && preview != null) {
                val artwork = preview
                val label = stringResource(Res.string.thread_otter_pose, selected + 1)
                Canvas(
                    Modifier.size(168.dp).semantics { contentDescription = label }

                ) {
                    drawImage(
                        artwork, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = FilterQuality.High,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    poses.forEach { n ->
                        val shape = RoundedCornerShape(14.dp)
                        OtterTile(
                            atlas, n, Modifier.size(58.dp)
                                .then(if (selected == n) Modifier.border(2.dp, RaftTheme.colors.foreground, shape) else Modifier)
                                .raftClickable(shape = shape, onClick = { pose = n })
                                .padding(3.dp)
                        )
                    }
                }
                RaftTextField(
                    value = caption,
                    onValueChange = { if (it.length <= 8) caption = it.replace('\n', ' ') },
                    placeholder = stringResource(Res.string.thread_otter_caption),
                    modifier = Modifier.fillMaxWidth(),
                )
                request.original?.let { show ->
                    RaftButton(
                        text = stringResource(Res.string.thread_otter_original),
                        variant = RaftButtonVariant.Ghost,
                        onClick = { dismiss(); show() }
                    )
                }
            }
            if (selected == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RaftText(
                        stringResource(Res.string.thread_otter_hint),
                        style = RaftTheme.typography.callout,
                        modifier = Modifier.weight(1f),
                    )
                    RaftButton(
                        text = stringResource(Res.string.thread_otter_edit),
                        onClick = { pose = saved.firstOrNull() ?: poses.first },
                    )
                }
            }
            if (selected == null && saved.isNotEmpty()) {
                RaftText(stringResource(Res.string.thread_otter_saved), style = RaftTheme.typography.callout)
                StickerGrid(atlas, saved, sendRaw) { pose = it }
            }
            if (selected == null) StickerGrid(atlas, poses.toList(), sendRaw) { pose = it }
        }
    }
}

@Composable
private fun StickerGrid(atlas: ImageBitmap, items: List<Int>, send: (Int) -> Unit, choose: (Int) -> Unit) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            row.forEach { n ->
                OtterTile(atlas, n, Modifier.size(80.dp).raftClickable(onClick = { send(n) }, onLongClick = { choose(n) }))
            }
        }
    }
}
