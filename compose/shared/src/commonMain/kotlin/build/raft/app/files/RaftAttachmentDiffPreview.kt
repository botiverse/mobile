package build.raft.app.files

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.parseSharedAttachmentPreview
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.gesture.raftKeepsHorizontalDrags
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

private val DiffPatchMimeTypes = setOf("text/x-diff", "text/x-patch", "application/x-patch")

/**
 * Web `isDiffPatchAttachment` (`packages/shared/src/attachmentPreview.ts:14-18`): `.diff` or
 * `.patch` filename extension, or a diff/patch MIME type.
 */
internal fun isDiffPatchAttachment(name: String, mimeType: String?): Boolean {
    val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (normalizedMime in DiffPatchMimeTypes) return true
    val ext = name.substringAfterLast('.', "").trim().lowercase()
    return ext == "diff" || ext == "patch"
}

/** Result of looking up `GET attachments/:id/preview?view=summary` for a diff/patch card. */
internal sealed interface RaftDiffSummaryLookup {
    data object Loading : RaftDiffSummaryLookup
    data class Stats(val diff: AttachmentPreviewContent.Diff) : RaftDiffSummaryLookup
    data object None : RaftDiffSummaryLookup
}

private sealed interface CachedDiffSummary {
    data class Found(val diff: AttachmentPreviewContent.Diff) : CachedDiffSummary
    data object Absent : CachedDiffSummary
}

/**
 * Session-scoped, in-flight-deduplicated cache for `GET attachments/:id/preview?view=summary`
 * (mirrors web `attachmentPreviewSummaryCache.ts`). Transient errors and `reason == "unavailable"`
 * are never pinned so a subsequent render or retry can recover. Cancellation of one caller cleans
 * up under [NonCancellable] and lets any still-active waiter retry rather than getting stuck in
 * [RaftDiffSummaryLookup.Loading].
 */
internal class RaftThreadAttachmentDiffSummaryHost(
    private val networkClient: RaftNetworkClient,
) {
    private val mutex = Mutex()
    private val cached = mutableMapOf<String, CachedDiffSummary>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<AttachmentPreviewContent.Diff?>>()
    @Volatile
    private var cacheSnapshot: Map<String, CachedDiffSummary> = emptyMap()

    /** Lock-free read of an already-settled cache entry to avoid scroll-back flicker. */
    fun peekCached(attachmentId: String): RaftDiffSummaryLookup? {
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return RaftDiffSummaryLookup.None
        return when (val entry = cacheSnapshot[cleanId]) {
            is CachedDiffSummary.Found -> RaftDiffSummaryLookup.Stats(entry.diff)
            CachedDiffSummary.Absent -> RaftDiffSummaryLookup.None
            null -> null
        }
    }

    suspend fun loadDiffStats(attachmentId: String): AttachmentPreviewContent.Diff? {
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return null
        while (true) {
            var ownedDeferred: CompletableDeferred<AttachmentPreviewContent.Diff?>? = null
            val waitFor: CompletableDeferred<AttachmentPreviewContent.Diff?>? =
                mutex.withLock {
                    when (val entry = cached[cleanId]) {
                        is CachedDiffSummary.Found -> return entry.diff
                        CachedDiffSummary.Absent -> return null
                        null -> {
                            val existing = inFlight[cleanId]
                            if (existing != null) {
                                existing
                            } else {
                                val created = CompletableDeferred<AttachmentPreviewContent.Diff?>()
                                inFlight[cleanId] = created
                                ownedDeferred = created
                                null
                            }
                        }
                    }
                }
            if (waitFor != null) {
                try {
                    return waitFor.await()
                } catch (cancellation: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancellation
                    // Owner cancelled while we are still active; loop to take over or read cache.
                    continue
                }
            }
            val deferred = ownedDeferred ?: return null
            return try {
                val response =
                    networkClient.request(
                        priority = DataRequestPriority.Background,
                        path = "attachments/$cleanId/preview",
                        query = listOf("view" to "summary"),
                    )
                val parsed =
                    if (response.isSuccessful) {
                        response.bodyText?.let(::parseSharedAttachmentPreview)
                    } else {
                        null
                    }
                val diff = parsed?.takeIf { it.isOk }?.content as? AttachmentPreviewContent.Diff
                val pinTerminal =
                    when {
                        diff != null -> CachedDiffSummary.Found(diff)
                        parsed != null && parsed.reason != "unavailable" -> CachedDiffSummary.Absent
                        else -> null
                    }
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (pinTerminal != null) {
                            cached[cleanId] = pinTerminal
                            cacheSnapshot = cached.toMap()
                        }
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.complete(diff)
                }
                diff
            } catch (cancellation: CancellationException) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.cancel(cancellation)
                }
                throw cancellation
            } catch (_: Throwable) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.complete(null)
                }
                null
            }
        }
    }
}

internal val LocalThreadAttachmentDiffSummaryHost =
    staticCompositionLocalOf<RaftThreadAttachmentDiffSummaryHost?> { null }

@Composable
internal fun rememberThreadAttachmentDiffSummary(
    attachmentId: String,
    name: String,
    mimeType: String?,
    enabled: Boolean,
): RaftDiffSummaryLookup {
    val host = LocalThreadAttachmentDiffSummaryHost.current
    val isDiff = remember(name, mimeType) { isDiffPatchAttachment(name, mimeType) }
    val initial =
        remember(attachmentId, isDiff, enabled, host) {
            if (!enabled || !isDiff || host == null) {
                RaftDiffSummaryLookup.None
            } else {
                host.peekCached(attachmentId) ?: RaftDiffSummaryLookup.Loading
            }
        }
    var lookup by remember(attachmentId, isDiff, enabled, host) { mutableStateOf(initial) }
    LaunchedEffect(attachmentId, isDiff, enabled, host) {
        if (!enabled || !isDiff || host == null) {
            lookup = RaftDiffSummaryLookup.None
            return@LaunchedEffect
        }
        host.peekCached(attachmentId)?.let { settled ->
            lookup = settled
            return@LaunchedEffect
        }
        lookup = RaftDiffSummaryLookup.Loading
        val stats = host.loadDiffStats(attachmentId)
        lookup = if (stats != null) RaftDiffSummaryLookup.Stats(stats) else RaftDiffSummaryLookup.None
    }
    return lookup
}

@Composable
internal fun localizedDiffPatchStatsMeta(diff: AttachmentPreviewContent.Diff): String {
    val filesLabel =
        stringResource(
            if (diff.files == 1) Res.string.thread_attachment_diff_files_one else Res.string.thread_attachment_diff_files_other,
            diff.files,
        )
    val hunksLabel =
        stringResource(
            if (diff.hunks == 1) Res.string.thread_attachment_diff_hunks_one else Res.string.thread_attachment_diff_hunks_other,
            diff.hunks,
        )
    return stringResource(
        Res.string.thread_attachment_diff_stats,
        filesLabel,
        hunksLabel,
        diff.additions,
        diff.deletions,
    )
}

internal enum class RaftUnifiedDiffLineKind {
    FileHeader,
    HunkHeader,
    Addition,
    Deletion,
    Context,
}

internal fun classifyUnifiedDiffLine(line: String): RaftUnifiedDiffLineKind =
    when {
        line.startsWith("diff --git ") ||
            line.startsWith("Index: ") ||
            line.startsWith("+++ ") ||
            line.startsWith("--- ") -> RaftUnifiedDiffLineKind.FileHeader
        line.startsWith("@@") -> RaftUnifiedDiffLineKind.HunkHeader
        line.startsWith("+") -> RaftUnifiedDiffLineKind.Addition
        line.startsWith("-") -> RaftUnifiedDiffLineKind.Deletion
        else -> RaftUnifiedDiffLineKind.Context
    }

/**
 * Computes unified diff summary counts directly from raw `.diff`/`.patch` text, matching server
 * `buildDiffPatchPreview` (`diff --git `, `Index: `, `+++ ` excluding `/dev/null`, and fallback
 * to `1` file when hunks/additions/deletions exist without file headers).
 */
private val DiffGitHeaderRegex = Regex("""^diff --git\s+a/(.+?)\s+b/(.+)$""")

internal fun computeUnifiedDiffStats(rawDiff: String): AttachmentPreviewContent.Diff {
    val files = linkedSetOf<String>()
    var hunks = 0
    var additions = 0
    var deletions = 0
    rawDiff.lineSequence().forEach { line ->
        when {
            line.startsWith("diff --git ") -> {
                val match = DiffGitHeaderRegex.matchEntire(line)
                val path =
                    if (match != null) {
                        match.groupValues[2].trim()
                    } else {
                        val tokens = line.removePrefix("diff --git ").trim().split(' ').filter { it.isNotBlank() }
                        (tokens.lastOrNull() ?: line).removePrefix("b/").removePrefix("a/")
                    }
                if (path.isNotBlank()) files += path
            }
            line.startsWith("Index: ") -> {
                val path = line.removePrefix("Index: ").trim()
                if (path.isNotBlank()) files += path
            }
            line.startsWith("+++ ") -> {
                val rawPath = line.removePrefix("+++ ").trim().substringBefore('\t')
                if (rawPath.isNotBlank() && rawPath != "/dev/null") {
                    files += rawPath.removePrefix("b/").removePrefix("a/")
                }
            }
            line.startsWith("@@") -> hunks++
            line.startsWith("+") && !line.startsWith("+++") -> additions++
            line.startsWith("-") && !line.startsWith("---") -> deletions++
        }
    }
    val fileCount =
        if (files.isEmpty() && (hunks > 0 || additions > 0 || deletions > 0)) {
            1
        } else {
            files.size
        }
    return AttachmentPreviewContent.Diff(
        files = fileCount,
        hunks = hunks,
        additions = additions,
        deletions = deletions,
    )
}

/**
 * Structured unified-diff preview surface (Parity #23): stats header with colored `+N` / `-M`
 * totals above a horizontally & vertically scrollable monospace diff body with per-line styling.
 */
@Composable
internal fun RaftFilePreviewDiffPanel(
    stats: AttachmentPreviewContent.Diff,
    content: String,
    modifier: Modifier = Modifier,
) {
    val lines = remember(content) { content.lineSequence().toList() }
    val longestLine = remember(lines) { lines.maxByOrNull { it.length }.orEmpty() }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val monoStyle = RaftTheme.typography.monoCode
    val horizontalPadding = RaftAppSpacing.Md * 2
    val measuredLongestWidthDp =
        remember(longestLine, monoStyle, density, textMeasurer) {
            if (longestLine.isEmpty()) {
                0.dp
            } else {
                val px =
                    textMeasurer
                        .measure(
                            text = longestLine,
                            style = monoStyle.copy(fontWeight = FontWeight.SemiBold),
                            softWrap = false,
                            maxLines = 1,
                        )
                        .size
                        .width
                with(density) { px.toDp() } + horizontalPadding + 16.dp
            }
        }
    val horizontalScroll = rememberScrollState()
    val filesLabel =
        stringResource(
            if (stats.files == 1) Res.string.thread_attachment_diff_files_one else Res.string.thread_attachment_diff_files_other,
            stats.files,
        )
    val hunksLabel =
        stringResource(
            if (stats.hunks == 1) Res.string.thread_attachment_diff_hunks_one else Res.string.thread_attachment_diff_hunks_other,
            stats.hunks,
        )
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(RaftTheme.colors.layerCard)
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = RaftAppSpacing.Md, vertical = RaftAppSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                text = "$filesLabel · $hunksLabel",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.foregroundMuted,
            )
            RaftText(
                text = "+${stats.additions}",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.successStrong,
            )
            RaftText(
                text = "-${stats.deletions}",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.dangerStrong,
            )
        }
        RaftSeparator()
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .raftSafeAreaHorizontalPadding(),
        ) {
            val contentWidth = maxOf(maxWidth, measuredLongestWidthDp)
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .raftKeepsHorizontalDrags()
                        .horizontalScroll(horizontalScroll),
            ) {
                LazyColumn(
                    modifier = Modifier.width(contentWidth).fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = RaftAppSpacing.Sm),
                ) {
                    itemsIndexed(lines, key = { index, _ -> index }) { _, line ->
                        val kind = classifyUnifiedDiffLine(line)
                        val bg =
                            when (kind) {
                                RaftUnifiedDiffLineKind.FileHeader -> RaftTheme.colors.layerCard
                                RaftUnifiedDiffLineKind.HunkHeader -> RaftTheme.colors.infoSoft
                                RaftUnifiedDiffLineKind.Addition -> RaftTheme.colors.successSoft
                                RaftUnifiedDiffLineKind.Deletion -> RaftTheme.colors.dangerSoft
                                RaftUnifiedDiffLineKind.Context -> Color.Transparent
                            }
                        val fg =
                            when (kind) {
                                RaftUnifiedDiffLineKind.FileHeader -> RaftTheme.colors.foreground
                                RaftUnifiedDiffLineKind.HunkHeader -> RaftTheme.colors.infoStrong
                                RaftUnifiedDiffLineKind.Addition -> RaftTheme.colors.successStrong
                                RaftUnifiedDiffLineKind.Deletion -> RaftTheme.colors.dangerStrong
                                RaftUnifiedDiffLineKind.Context -> RaftTheme.colors.foreground
                            }
                        val weight =
                            if (kind == RaftUnifiedDiffLineKind.FileHeader) FontWeight.SemiBold else FontWeight.Normal
                        SelectionContainer {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(bg)
                                        .padding(horizontal = RaftAppSpacing.Md, vertical = 1.dp),
                            ) {
                                RaftText(
                                    text = line.ifEmpty { " " },
                                    style = monoStyle.copy(fontWeight = weight),
                                    color = fg,
                                    softWrap = false,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
