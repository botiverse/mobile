@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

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
import platform.Foundation.NSMapTable
import platform.UIKit.UIViewController

// iOS / iPadOS (and Designed for iPad on Apple Silicon Mac) file drops onto the composer:
// Compose Multiplatform does not bridge UIKit UIDropInteraction into Modifier.dragAndDropTarget on
// iOS, so each active ThreadComposerFileDropZone registers its live bounds in UIKit points (in its
// hosting ComposeUIViewController's coordinate space) with RaftIosComposerFileDropHost. The native
// UIDropInteraction attached on demand to that UIViewController hit-tests drags, toggles the shared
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
    val lastBounds = remember(viewController) { DoubleArray(4) }

    DisposableEffect(viewController, zoneId, state) {
        RaftIosComposerFileDropHost.registerZone(
            viewController = viewController,
            zoneId = zoneId,
            state = state,
            onDropFiles = { drop -> currentOnDropFiles(drop) },
            left = lastBounds[0],
            top = lastBounds[1],
            right = lastBounds[2],
            bottom = lastBounds[3],
        )
        onDispose {
            RaftIosComposerFileDropHost.unregisterZone(zoneId)
            state.onDragLeft()
        }
    }

    return Modifier.onGloballyPositioned { coordinates ->
        if (!coordinates.isAttached || density <= 0f) {
            lastBounds[0] = 0.0
            lastBounds[1] = 0.0
            lastBounds[2] = 0.0
            lastBounds[3] = 0.0
            RaftIosComposerFileDropHost.updateZoneBounds(zoneId, 0.0, 0.0, 0.0, 0.0)
            return@onGloballyPositioned
        }
        val rect = coordinates.boundsInRoot()
        val left = rect.left.toDouble() / density.toDouble()
        val top = rect.top.toDouble() / density.toDouble()
        val right = rect.right.toDouble() / density.toDouble()
        val bottom = rect.bottom.toDouble() / density.toDouble()
        lastBounds[0] = left
        lastBounds[1] = top
        lastBounds[2] = right
        lastBounds[3] = bottom
        RaftIosComposerFileDropHost.updateZoneBounds(
            zoneId = zoneId,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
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
 * to the native UIKit `UIDropInteraction` attached on demand to each hosting `UIViewController`
 * (`RaftIosComposerFileDrop.swift`). Holds only weak references to `UIViewController` so disposed
 * pages are never retained by this singleton.
 */
object RaftIosComposerFileDropHost {
    /**
     * Installed once by the iOS host (`RaftPageControllerFactory.configureIfNeeded`) to attach
     * `UIDropInteraction` lazily when a page first mounts an active composer drop zone (never
     * forcing `UIViewController.view` to load before `viewDidLoad`).
     */
    var onViewControllerZoneRegistered: ((UIViewController) -> Unit)? = null

    private data class Zone(
        val vcToken: String,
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

    // Native Objective-C ARC zeroing weak-key table (`UIViewController` -> monotonic token).
    // Kotlin/Native's `kotlin.native.ref.WeakReference<UIViewController>` tracks only the transient
    // Kotlin interop wrapper (which can be collected immediately and does not share `===` identity
    // across Swift/Kotlin calls); `NSMapTable.weakToStrongObjectsMapTable()` uses true ObjC weak
    // references and real ObjC `UIViewController` identity without retaining any controller.
    private val vcTokens = NSMapTable.weakToStrongObjectsMapTable()
    private var nextId = 0L
    private var nextVcTokenId = 0L
    private val zones = mutableListOf<Zone>()

    private fun existingToken(viewController: UIViewController): String? =
        vcTokens.objectForKey(viewController) as? String

    private fun tokenFor(viewController: UIViewController): String {
        existingToken(viewController)?.let { return it }
        val token = "ios-drop-vc-${++nextVcTokenId}"
        vcTokens.setObject(token, forKey = viewController)
        return token
    }

    private fun pruneDeadZones() {
        if (zones.isEmpty()) return
        val liveTokens = HashSet<String>()
        val keys = vcTokens.keyEnumerator()
        while (keys != null) {
            val key = keys.nextObject() ?: break
            val token = vcTokens.objectForKey(key) as? String
            if (token != null) liveTokens += token
        }
        zones.removeAll { it.vcToken !in liveTokens }
    }

    private fun pruneUnusedTokens() {
        val activeTokens = zones.mapTo(HashSet()) { it.vcToken }
        val unusedKeys = mutableListOf<Any>()
        val keys = vcTokens.keyEnumerator()
        while (keys != null) {
            val key = keys.nextObject() ?: break
            val token = vcTokens.objectForKey(key) as? String
            if (token == null || token !in activeTokens) {
                unusedKeys += key
            }
        }
        for (key in unusedKeys) {
            vcTokens.removeObjectForKey(key)
        }
    }

    internal fun nextZoneId(): String = "ios-drop-zone-${++nextId}"

    internal fun registerZone(
        viewController: UIViewController,
        zoneId: String,
        state: ThreadComposerFileDropState,
        onDropFiles: (ThreadComposerFileDrop) -> Unit,
        left: Double = 0.0,
        top: Double = 0.0,
        right: Double = 0.0,
        bottom: Double = 0.0,
    ) {
        pruneDeadZones()
        val vcToken = tokenFor(viewController)
        zones.removeAll { it.zoneId == zoneId }
        zones +=
            Zone(
                vcToken = vcToken,
                zoneId = zoneId,
                state = state,
                onDropFiles = onDropFiles,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
            )
        onViewControllerZoneRegistered?.invoke(viewController)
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
        pruneDeadZones()
        val vcToken = tokenFor(viewController)
        val zoneId = nextZoneId()
        val state = ThreadComposerFileDropState()
        zones +=
            Zone(
                vcToken = vcToken,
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
        onViewControllerZoneRegistered?.invoke(viewController)
        return zoneId
    }

    fun unregisterZone(zoneId: String) {
        zones.removeAll { it.zoneId == zoneId }
        pruneDeadZones()
        pruneUnusedTokens()
    }

    /** Test-only helper: collects Kotlin/Native interop wrappers and prunes dead VC zones. */
    fun collectAndPruneForTest() {
        kotlin.native.runtime.GC.collect()
        pruneDeadZones()
        pruneUnusedTokens()
    }

    fun hasActiveZones(viewController: UIViewController): Boolean {
        pruneDeadZones()
        val vcToken = existingToken(viewController) ?: return false
        return zones.any { it.vcToken == vcToken && it.right > it.left && it.bottom > it.top }
    }

    fun hitTestZoneId(viewController: UIViewController, x: Double, y: Double): String? {
        pruneDeadZones()
        val vcToken = existingToken(viewController) ?: return null
        return zones.lastOrNull { it.vcToken == vcToken && it.contains(x, y) }?.zoneId
    }

    fun setHighlightedZone(viewController: UIViewController, zoneId: String?) {
        pruneDeadZones()
        val vcToken = existingToken(viewController) ?: return
        for (zone in zones) {
            if (zone.vcToken != vcToken) continue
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
        val vcToken = existingToken(viewController)
        val zone = vcToken?.let { token -> zones.firstOrNull { it.vcToken == token && it.zoneId == zoneId } }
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
