package build.raft.app

import androidx.compose.ui.Modifier

/**
 * Excludes the image crop stage from Android 10+ edge back-swipe system gestures while Crop mode
 * is active (matching `CanHub/Android-Image-Cropper`'s `setSystemGestureExclusionRects`) so
 * dragging the left or right crop edge is never stolen by system back navigation.
 */
internal expect fun Modifier.raftCropSystemGestureExclusion(enabled: Boolean): Modifier
