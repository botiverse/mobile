package build.raft.app

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetRangeOfComposedCharactersAtIndex
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPad
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.lifecycle.Lifecycle
import build.raft.app.data.PlatformFile
import build.raft.app.shell.AppShellChildPagePrewarmMode
import build.raft.app.thread.ThreadImeProgrammaticViewportPolicy

internal actual fun raftPlatformPageVisibleLifecycleState(): Lifecycle.State = Lifecycle.State.RESUMED

internal actual fun raftPlatformUsesNativeLucideIconRotation(): Boolean = false

internal actual fun raftPlatformThreadImeProgrammaticViewportPolicy():
    ThreadImeProgrammaticViewportPolicy =
    ThreadImeProgrammaticViewportPolicy.AllowWhileImeOpen

internal actual fun raftPlatformAppShellChildPagePrewarmMode(): AppShellChildPagePrewarmMode =
    AppShellChildPagePrewarmMode.Canary

// An iPad, or the iPad app on a Mac. An iPhone held sideways is still a phone.
internal actual fun raftPlatformLargeScreenPossible(): Boolean =
    raftIosIsAppOnMac || UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad

// Read at every call, not once: RaftIosHardwarePointerState.connected is snapshot state, so a
// thread page follows a Magic Keyboard trackpad or Bluetooth mouse being attached or detached.
internal actual fun raftPlatformMessageTextPointerSelectable(): Boolean =
    raftIosMessageTextPointerSelectable(
        onMac = raftIosIsAppOnMac,
        hardwarePointerConnected = RaftIosHardwarePointerState.connected,
    )

internal actual fun raftPlatformHasFinePointer(): Boolean = false

internal actual fun raftPlatformShortcutsUseCommand(): Boolean = true

internal actual fun raftPlatformSupportsEmbeddedOwnWebView(): Boolean = true

internal actual fun raftPlatformUsesEphemeralAuthWebView(): Boolean = false

internal actual fun raftPlatformSupportsIsolatedWebViewProfile(): Boolean = true

// Images and no text on the clipboard (a screenshot's "Copy and Delete"): the one rule for the edit
// menu and ⌘V (raftIosClipboardHoldsOnlyImages). Asking does not read
// the clipboard, so iOS shows no paste prompt for it.
internal actual fun raftPlatformClipboardHasAttachments(): Boolean = raftIosClipboardHoldsOnlyImages()

// Read, downscaled and encoded by the host (RaftIosImagePaste.swift); empty before it installs.
internal actual fun raftPlatformReadClipboardAttachments(): List<PlatformFile> =
    RaftIosComposerImagePasteHost.reader?.read().orEmpty().map { it.toPlatformFile() }

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun raftPlatformImagePasteClipEntry(): ClipEntry? =
    if (raftIosClipboardHoldsOnlyImages()) ClipEntry.withPlainText(ThreadComposerImagePastePlaceholder) else null

internal actual fun raftPlatformPastedImagesOpenEditor(): Boolean = true

// The composer's text field keeps the platform clipboard, as every other field does (and as in
// 1.23): text paste goes the way it always did. CMP 1.12's iOS text field asks the pasteboard
// itself whether Paste applies (`nativeClipboard.hasStrings`), so the placeholder never offered
// Paste for an image anyway; paste with only images on the clipboard is the host's hook on the
// editor view (RaftIosImagePaste.swift).
internal actual fun raftPlatformComposerUsesImagePasteClipboard(): Boolean = false

// ⌘V with only images is the system paste action's (RaftIosImagePaste.swift), never the key handler's.
internal actual fun raftPlatformComposerKeyHandlerPastesAttachments(): Boolean = false

internal actual fun raftPlatformComposerMinimumBottomPaddingDp(): Float = 0f

internal actual fun raftPlatformSupportsAppleSignIn(): Boolean = true

internal actual fun raftPlatformSupportsBackgroundRealtime(): Boolean = false

internal actual fun raftPlatformAutoPromptsNotificationPermissionAfterSignIn(): Boolean = false

internal actual fun raftPlatformWebLoginEndsOnResume(): Boolean = false

// Auth/server route rebuilds do not retain the Swift root's pageData. Keep the
// runtime gate in the platform default as well as ContentView so those rebuilt
// app-shell routes preserve Liquid Glass on iOS 26+ while older iOS versions
// still receive the shared fallback.
@OptIn(ExperimentalForeignApi::class)
internal actual fun raftPlatformDefaultAppTabBarRenderer(): String? =
    raftIosAppTabBarRendererForMajorVersion(
        NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion }
    )

internal fun raftIosAppTabBarRendererForMajorVersion(majorVersion: Long): String =
    if (majorVersion >= 26L) "iosLiquidGlass" else "sharedCompose"

// task #11: the iOS video host embeds AVPlayerViewController — the system's
// mature controller (scrub, ±15s, fullscreen) owns the surface, so the
// shared minimal controls stay out of its way (same switch as Android's
// Media3 PlayerView, task #556 phase 2).
internal actual fun raftPlatformUsesNativeVideoController(): Boolean = true

internal actual fun raftPlatformPlaysAudioOnlyMedia(): Boolean = true

// AVPlayer's containers, and with the app's VLC player registered, the rest (WebM, MKV, TS/PS,
// FLV) through MobileVLCKit (RaftIosVlcVideoPlayer.kt).
internal actual fun raftPlatformSupportsVideoAttachmentContainer(
    container: RaftPreviewableVideoContainer
): Boolean =
    raftVideoPlaybackEngineFor(
        profile = RaftVideoPlayerFormatProfile.IosAvPlayer,
        vlcAvailable = raftPlatformVlcVideoEngineAvailable(),
        container = container
    ) != null

// Stays AVPlayer: when VLC cannot open a file, the download card's note says what AVPlayer
// cannot play (raftFilePreviewUnplayableVideoNote).
internal actual fun raftPlatformVideoPlayerFormatProfile(): RaftVideoPlayerFormatProfile? =
    RaftVideoPlayerFormatProfile.IosAvPlayer

internal actual fun raftPlatformVlcVideoEngineAvailable(): Boolean = RaftIosVlcVideoHost.factory != null

internal actual fun raftPlatformSupportsPushPreviewPrivacySetting(): Boolean = true

internal actual fun raftPlatformSupportsSaveImageToPhotos(): Boolean = true

internal actual fun raftPlatformSupportsPublicAttachmentDownloadReadback(): Boolean = true

internal actual fun raftPlatformSupportsPrivateAttachmentExport(): Boolean = false

internal actual fun raftPlatformPreservesEncodedFontWeightForFallback(): Boolean = true

internal actual fun raftReleaseNotesAppSlug(): String = "raft-ios"

internal actual suspend fun raftRefreshReleaseNotesDocument(url: String): Boolean = false

internal actual fun raftPlatformHasStorageInfo(): Boolean = true

internal actual fun raftPlatformProductName(): String = "iOS"

// The current semantic metadata deliberately avoids Kuikly's legacy inline-code
// marker, so iOS receives the same ordinary wrapping background span as Android.
// TextKit wraps that span without shared U+200B compatibility characters.
internal actual fun raftInlineCodeCharWrapBridgeThreshold(): Int? = null

// Edge-only boxes provide the Web 4px inset while preserving the
// ordinary wrapping background span used by the shared renderer.
internal actual fun raftInlineCodeUsesEdgePaddingBridge(): Boolean = true

@OptIn(ExperimentalForeignApi::class)
internal actual fun raftFirstComposedCharacterEnd(text: String): Int? {
    if (text.isEmpty()) return null
    val cfText =
        CFStringCreateWithCString(
            kCFAllocatorDefault,
            text,
            kCFStringEncodingUTF8
        ) ?: return null
    return try {
        CFStringGetRangeOfComposedCharactersAtIndex(cfText, 0)
            .useContents { (location + length).toInt() }
            .takeIf { it in 1..text.length }
    } finally {
        CFRelease(cfText)
    }
}

// Cross-platform Hands contract: one shared 50MB feedback attachment cap.
internal actual fun raftFeedbackAttachmentMaxBytes(): Long = 50L * 1024L * 1024L

internal actual fun raftFeedbackWebViewClientKind(): String = "ios"

internal actual fun raftComposerCameraAvailable(): Boolean = true

internal actual fun raftSlugSlashCenteringOffsetDp(): Float = 0f

/** Native pop arbitration yields to paging while it can consume the drag. */
internal actual fun raftPlatformTabPagerStartEdgeInsetDp(): Float = 0f

/** Cupertino rubber band can stick at an offset when its spring is cancelled; see expect. */
internal actual fun raftPlatformTabPagerOverscrollEnabled(): Boolean = false

internal actual fun raftPlatformTabPagerSwipeEnabled(): Boolean = true

/** The system tab bar switches at once; see expect. */
internal actual fun raftPlatformAppShellTabFadeThrough(): Boolean = false

internal actual fun raftPlatformFollowsAppStoreBillingRules(): Boolean = true

internal actual fun raftPlatformSupportsAppShellServerStackPage(): Boolean = true
