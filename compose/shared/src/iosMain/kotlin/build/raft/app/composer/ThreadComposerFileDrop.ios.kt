@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.uikit.LocalUIViewController
import platform.Foundation.NSFileManager
import platform.UIKit.UIViewController

// iOS / iPadOS (and Designed for iPad on Apple Silicon Mac) file drops onto the composer:
// Compose Multiplatform does not bridge UIKit UIDropInteraction into Modifier.dragAndDropTarget on
// iOS, so each active ThreadComposerFileDropZone registers its live bounds in UIKit points (in its
// hosting ComposeUIViewController's coordinate space) with RaftIosComposerFileDropHost. The native
// UIDropInteraction attached to that UIViewController hit-tests drags, toggles the shared
// RaftComposerDropOverlay, copies dropped NSItemProvider files into a per-drop staging directory,
// and delivers them through the shared ThreadComposerFileDrop / threadAttachmentDrop path.
internal actual fun raftPlatformSupportsComposerFileDrop(): Boolean = true

internal actual fun raftDragAndDropEventHasFiles(event: DragAndDropEvent): Boolean = false

@Composable
internal actual fun rememberRaftComposerFileDropReader(): (DragAndDropEvent) -> ThreadComposerFileDrop? = { null }

@Composable
internal actual fun raftPlatformComposerFileDropModifier(
    state: ThreadComposerFileDropState,
    onDropFiles: (ThreadComposerFileDrop) -> Unit,
): Modifier {
    val viewController = LocalUIViewController.current
    val density = LocalDensity.current.density
    val currentOnDropFiles by rememberUpdatedState(onDropFiles)
    val zoneId = remember { RaftIosComposerFileDropHost.nextZoneId() }

    DisposableEffect(viewController, zoneId, state) {
        RaftIosComposerFileDropHost.registerZone(
            viewController = viewController,
            zoneId = zoneId,
            state = state,
            onDropFiles = { drop -> currentOnDropFiles(drop) },
        )
        onDispose {
            RaftIosComposerFileDropHost.unregisterZone(zoneId)
            state.onDragLeft()
        }
    }

    return Modifier.onGloballyPositioned { coordinates ->
        if (!coordinates.isAttached || density <= 0f) {
            RaftIosComposerFileDropHost.updateZoneBounds(zoneId, 0.0, 0.0, 0.0, 0.0)
            return@onGloballyPositioned
        }
        val rect = coordinates.boundsInRoot()
        RaftIosComposerFileDropHost.updateZoneBounds(
            zoneId = zoneId,
            left = rect.left.toDouble() / density.toDouble(),
            top = rect.top.toDouble() / density.toDouble(),
            right = rect.right.toDouble() / density.toDouble(),
            bottom = rect.bottom.toDouble() / density.toDouble(),
        )
    }
}

/** Test-only callback interface for XCTest verification of [RaftIosComposerFileDropHost] delivery. */
interface RaftIosComposerFileDropTestSink {
    fun onHighlightChanged(dragging: Boolean)

    fun onDropped(fileRefs: List<String>, folderCount: Int)
}

/**
 * Main-thread registry bridging active Compose [ThreadComposerFileDropZone] bounds on iOS/iPadOS
 * to the native UIKit `UIDropInteraction` attached to each `ComposeUIViewController`
 * (`RaftIosComposerFileDrop.swift`).
 */
object RaftIosComposerFileDropHost {
    private data class Zone(
        val viewController: UIViewController,
        val zoneId: String,
        val state: ThreadComposerFileDropState,
        val onDropFiles: (ThreadComposerFileDrop) -> Unit,
        var left: Double = 0.0,
        var top: Double = 0.0,
        var right: Double = 0.0,
        var bottom: Double = 0.0,
        val onHighlightOverride: ((Boolean) -> Unit)? = null,
    ) {
        fun contains(x: Double, y: Double): Boolean =
            right > left && bottom > top && x >= left && x <= right && y >= top && y <= bottom
    }

    private var nextId = 0L
    private val zones = mutableListOf<Zone>()

    internal fun nextZoneId(): String = "ios-drop-zone-${++nextId}"

    internal fun registerZone(
        viewController: UIViewController,
        zoneId: String,
        state: ThreadComposerFileDropState,
        onDropFiles: (ThreadComposerFileDrop) -> Unit,
    ) {
        zones.removeAll { it.zoneId == zoneId }
        zones += Zone(viewController = viewController, zoneId = zoneId, state = state, onDropFiles = onDropFiles)
    }

    internal fun updateZoneBounds(zoneId: String, left: Double, top: Double, right: Double, bottom: Double) {
        val zone = zones.firstOrNull { it.zoneId == zoneId } ?: return
        zone.left = left
        zone.top = top
        zone.right = right
        zone.bottom = bottom
    }

    /** Registers a synthetic zone for XCTest verification; returns its zoneId. */
    fun registerTestZone(
        viewController: UIViewController,
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        sink: RaftIosComposerFileDropTestSink,
    ): String {
        val zoneId = nextZoneId()
        val state = ThreadComposerFileDropState()
        zones +=
            Zone(
                viewController = viewController,
                zoneId = zoneId,
                state = state,
                onDropFiles = { drop ->
                    try {
                        sink.onDropped(drop.fileRefs, drop.folderCount)
                    } finally {
                        drop.release()
                    }
                },
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                onHighlightOverride = { dragging -> sink.onHighlightChanged(dragging) },
            )
        return zoneId
    }

    fun unregisterZone(zoneId: String) {
        zones.removeAll { it.zoneId == zoneId }
    }

    fun hasActiveZones(viewController: UIViewController): Boolean =
        zones.any { it.viewController === viewController && it.right > it.left && it.bottom > it.top }

    fun hitTestZoneId(viewController: UIViewController, x: Double, y: Double): String? =
        zones.lastOrNull { it.viewController === viewController && it.contains(x, y) }?.zoneId

    fun setHighlightedZone(viewController: UIViewController, zoneId: String?) {
        for (zone in zones) {
            if (zone.viewController !== viewController) continue
            val shouldHighlight = zoneId != null && zone.zoneId == zoneId
            val wasDragging = zone.state.dragging
            if (shouldHighlight) {
                zone.state.onDragEntered()
            } else {
                zone.state.onDragLeft()
            }
            if (wasDragging != zone.state.dragging) {
                zone.onHighlightOverride?.invoke(zone.state.dragging)
            }
        }
    }

    fun clearHighlight(viewController: UIViewController) {
        setHighlightedZone(viewController, null)
    }

    /**
     * Delivers staged dropped files and skipped folder count to [zoneId] on [viewController].
     * Always deletes [stagingDirPath] once the composer finishes reading or immediately if the
     * target zone is no longer active.
     */
    fun deliverDrop(
        viewController: UIViewController,
        zoneId: String,
        filePaths: List<String>,
        folderCount: Int,
        stagingDirPath: String?,
    ): Boolean {
        clearHighlight(viewController)
        val cleanup: () -> Unit = {
            stagingDirPath?.takeIf { it.isNotBlank() }?.let { path ->
                NSFileManager.defaultManager.removeItemAtPath(path, null)
            }
        }
        val zone = zones.firstOrNull { it.viewController === viewController && it.zoneId == zoneId }
        if (zone == null) {
            cleanup()
            return false
        }
        val items =
            filePaths.map { path -> ThreadComposerDroppedItem(fileRef = path, isFolder = false) } +
                List(folderCount.coerceAtLeast(0)) { index ->
                    ThreadComposerDroppedItem(fileRef = "ios-dropped-folder-$index", isFolder = true)
                }
        val drop = threadComposerFileDrop(items = items, release = cleanup)
        return zone.state.onDropped(drop, zone.onDropFiles)
    }
}
