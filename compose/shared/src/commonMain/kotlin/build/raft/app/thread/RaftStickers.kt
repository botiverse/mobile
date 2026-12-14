package build.raft.app.thread

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import build.raft.app.withRaftFontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import build.raft.app.ComposerIconButton
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftViewCaptureRef
import org.jetbrains.compose.resources.imageResource
import build.raft.app.data.PlatformFile
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.raftCaptureRef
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
    if (mime?.substringBefore(';')?.trim()?.lowercase() != "image/png") return null
    return poses.firstOrNull { name == "$OtterPrefix$it.png" }
}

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
    pose: Int,
    pending: Boolean,
    view: () -> Unit,
) {
    val open = LocalPick.current
    Box(
        Modifier.size(132.dp)
            .raftClickable(enabled = !pending, onClick = { if (open != null) open(pose, view) else view() })
    ) {
        ThreadImageAttachmentContent(attachment, RaftMessageImageFit.Contain)
    }
}

@Composable
internal fun RaftStickerHost(actions: ThreadRouteComposerActions?, active: Boolean, content: @Composable () -> Unit) {
    val owner = actions?.currentSession?.user?.id
    val server = actions?.currentServerId
    val target = actions?.threadInstanceKey
    val allowed = actions != null && active && !actions.threadLimitLocked && actions.renderSlice.writeActionsEnabled
    var pick by remember(owner, server, target, allowed) { mutableStateOf<Pick?>(null) }
    val open = remember(owner, server, target, allowed) {
        { pose: Int?, original: (() -> Unit)? -> pick = Pick(pose, original) }
    }
    CompositionLocalProvider(LocalPick provides open.takeIf { allowed }) { content() }
    if (actions == null) return
    val request = pick ?: return
    val latest by rememberUpdatedState(actions)
    key(owner, server, target) {
        val scope = rememberCoroutineScope()
        val prefs = remember(owner, server) { "raft.stickers.otter.v1.$server.$owner" }
        var busy by remember { mutableStateOf(false) }
        StickerSheet(
            request, prefs, busy,
            dismiss = { if (!busy) pick = null },
            attach = { pose, capture ->
                val draft = actions.composerDraftViewModel.state.value.draftKey
                if (!busy && !draft.isNullOrBlank()) {
                    busy = true
                    scope.launch {
                        try {
                            val uri = capture.captureToPngFile().fileRef
                            if (uri == null) {
                                actions.bridge.toast(actions.genericThreadErrorLabel)
                                return@launch
                            }
                            val route = latest
                            if (route.composerDraftViewModel.state.value.draftKey != draft ||
                                !route.threadViewModel.state.value.writeActionsEnabled || route.threadLimitLocked ||
                                route.threadInstanceKey != target || route.currentSession?.user?.id != owner ||
                                route.currentServerId != server
                            ) {
                                actions.bridge.retireFilePreviewTemporaryFiles("sticker", listOf(uri))
                                return@launch
                            }
                            val file = PlatformFile(
                                id = uri.substringAfterLast('/').removeSuffix(".png"),
                                fileName = "$OtterPrefix$pose.png",
                                mimeType = "image/png",
                                fileRef = uri,
                                previewUri = uri,
                                source = "composer_image_editor",
                            )
                            // Stage through the same admission, retries, cleanup and send button as photos.
                            route.coroutineScope.launch {
                                if (!route.uploadComposerAttachmentFiles(listOf(file)) &&
                                    route.composerDraftViewModel.state.value.uploadedAttachments.none { it.fileRef == uri }
                                ) {
                                    route.bridge.retireFilePreviewTemporaryFiles("sticker", listOf(uri))
                                }
                            }
                            pick = null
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
        val cell = atlas.width / 3
        if (cell > 0 && atlas.height >= 3 * cell) {
            drawImage(
                image = atlas,
                srcOffset = IntOffset((pose % 3) * cell, (pose / 3) * cell),
                srcSize = IntSize(cell, cell),
                dstSize = IntSize(size.width.toInt(), size.height.toInt())
            )
        }
    }
}

@Composable
private fun StickerSheet(
    request: Pick,
    prefs: String,
    busy: Boolean,
    dismiss: () -> Unit,
    attach: (Int, RaftViewCaptureRef) -> Unit,
) {
    val atlas = imageResource(Res.drawable.raft_sticker_otters)
    val store = remember { raftSharedPreferenceStore() }
    var saved by remember(prefs) {
        mutableStateOf(store.getString(prefs).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.filter { it in poses }.distinct())
    }
    var pose by remember { mutableStateOf(request.pose) }
    var caption by remember { mutableStateOf("") }
    var capture by remember { mutableStateOf<RaftViewCaptureRef?>(null) }
    val selected = pose
    RaftSheet(
        title = stringResource(Res.string.thread_otter_title),
        onDismissRequest = dismiss,
        showClose = true,
        rowActions = {
            if (selected != null) {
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
                        text = stringResource(Res.string.thread_otter_attach),
                        modifier = Modifier.weight(1.3f),
                        variant = RaftButtonVariant.Primary,
                        enabled = capture != null && atlas.width >= 3 && !busy,
                        loading = busy,
                        onClick = { capture?.let { attach(selected, it) } }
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
            if (selected != null) {
                Box(
                    Modifier.size(168.dp).raftCaptureRef(onRef = { capture = it }),
                    contentAlignment = Alignment.TopCenter
                ) {
                    OtterTile(atlas, selected, Modifier.size(if (caption.isBlank()) 168.dp else 141.dp))
                    if (caption.isNotBlank()) {
                        // These colors belong to the exported artwork, even in dark mode.
                        val capsule = RoundedCornerShape(50)
                        RaftText(
                            text = caption.trim(),
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(start = 3.dp, end = 3.dp, bottom = 8.dp)
                                .rotate(-5f)
                                .background(Color(0xFF231919), capsule)
                                .border(3.dp, Color.White, capsule)
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                            color = Color.White,
                            style = RaftTheme.typography.headline.withRaftFontWeight(FontWeight.ExtraBold)
                                .copy(fontSize = 28.sp, lineHeight = 34.sp),
                            autoSize = TextAutoSize.StepBased(10.sp, 28.sp, 0.5.sp),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                    }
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
                StickerGrid(atlas, saved, busy) { pose = it }
            }
            if (selected == null) StickerGrid(atlas, poses.toList(), busy) { pose = it }
        }
    }
}

@Composable
private fun StickerGrid(atlas: ImageBitmap, items: List<Int>, busy: Boolean, choose: (Int) -> Unit) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            row.forEach { n ->
                OtterTile(atlas, n, Modifier.size(80.dp).raftClickable(enabled = !busy, onClick = { choose(n) }))
            }
        }
    }
}
