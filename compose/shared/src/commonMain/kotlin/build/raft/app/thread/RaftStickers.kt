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

internal expect fun encodeOtterWebp(bitmap: ImageBitmap): ByteArray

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
    val limits = (dataSource.attachmentUploadCapabilities(operation) as? DataResult.Content)?.data?.stickers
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
            randomId = newThreadSendRandomId(),
        )
        val localId = ThreadLocalSendNextId.next(payload.instanceId)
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

@Composable
internal fun RaftStickerHost(actions: ThreadRouteComposerActions?, active: Boolean, content: @Composable () -> Unit) {
    val owner = actions?.currentSession?.user?.id
    val server = actions?.currentServerId
    val target = actions?.threadInstanceKey
    val allowed = actions != null && active && actions.payload.canSend && !actions.threadLimitLocked && actions.renderSlice.writeActionsEnabled
    var pick by remember(owner, server, target, allowed) { mutableStateOf<Pick?>(null) }
    val open = remember(owner, server, target, allowed) {
        { pose: Int?, original: (() -> Unit)? -> pick = Pick(pose, original) }
    }
    CompositionLocalProvider(LocalPick provides open.takeIf { allowed }) { content() }
    if (actions == null) return
    val latest by rememberUpdatedState(actions)
    key(owner, server, target, allowed) {
        val encoded = remember { mutableMapOf<Int, ByteArray>() }
        val request = pick ?: return
        val scope = rememberCoroutineScope()
        val prefs = remember(owner, server) { "raft.stickers.otter.v1.$server.$owner" }
        var busy by remember { mutableStateOf(false) }
        StickerSheet(
            request, prefs, busy,
            dismiss = { if (!busy) pick = null },
            attach = { pose, artwork ->
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val sent = runCatchingPreservingCancellation {
                                val authority = actions.stickerAuthority() ?: return@runCatchingPreservingCancellation false
                                val bytes = if (artwork.plain) encoded[pose] else null
                                val data = bytes ?: withContext(Dispatchers.Default) {
                                    encodeOtterWebp(artwork.bitmap)
                                }.also { if (artwork.plain) encoded[pose] = it }
                                actions.sendSticker(authority, stickerFile(pose, data)) { latest }
                            }.getOrDefault(false)
                            if (sent) pick = null else actions.bridge.toast(actions.genericThreadErrorLabel)
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        )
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
                capsule(0f, Color.White)
                capsule(3.dp.toPx(), Color(0xFF231919))
                drawText(text, color = Color.White, topLeft = Offset(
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
    busy: Boolean,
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
        title = stringResource(if (busy) Res.string.thread_forward_sending else Res.string.thread_otter_title),
        onDismissRequest = dismiss,
        showClose = true,
        rowActions = {
            if (selected != null && preview != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftButton(
                        text = stringResource(if (selected in saved) Res.string.thread_otter_unstar else Res.string.thread_otter_star),
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                        onClick = {
                            saved = if (selected in saved) saved - selected else listOf(selected) + saved
                            store.putString(prefs, saved.joinToString(","))
                        }
                    )
                    RaftButton(
                        text = stringResource(Res.string.common_send),
                        modifier = Modifier.weight(1.3f),
                        variant = RaftButtonVariant.Primary,
                        enabled = atlas.width >= 3 && !busy,
                        loading = busy,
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
                                .raftClickable(enabled = !busy, shape = shape, onClick = { pose = n })
                                .padding(3.dp)
                        )
                    }
                }
                RaftTextField(
                    value = caption,
                    enabled = !busy,
                    onValueChange = { if (it.length <= 8) caption = it.replace('\n', ' ') },
                    placeholder = stringResource(Res.string.thread_otter_caption),
                    modifier = Modifier.fillMaxWidth(),
                )
                request.original?.let { show ->
                    RaftButton(
                        text = stringResource(Res.string.thread_otter_original),
                        variant = RaftButtonVariant.Ghost,
                        enabled = !busy,
                        onClick = { dismiss(); show() }
                    )
                }
            }
            if (selected == null && saved.isNotEmpty()) {
                RaftText(stringResource(Res.string.thread_otter_saved), style = RaftTheme.typography.callout)
                StickerGrid(atlas, saved, busy, sendRaw) { pose = it }
            }
            if (selected == null) StickerGrid(atlas, poses.toList(), busy, sendRaw) { pose = it }
        }
    }
}

@Composable
private fun StickerGrid(atlas: ImageBitmap, items: List<Int>, busy: Boolean, send: (Int) -> Unit, choose: (Int) -> Unit) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            row.forEach { n ->
                OtterTile(atlas, n, Modifier.size(80.dp).raftClickable(enabled = !busy, onClick = { send(n) }, onLongClick = { choose(n) }))
            }
        }
    }
}
