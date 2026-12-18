package build.raft.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** iPad with a mouse/trackpad and Designed-for-iPad on Mac enable pointer drag-to-select; touch-only stays off. */
class RaftIosHardwarePointerTest {
    @Test
    fun touchOnlyIosDisablesPointerTextSelection() {
        assertFalse(
            raftIosMessageTextPointerSelectable(onMac = false, hardwarePointerConnected = false),
            "touch-only iPhone or iPad without a pointer keeps touch action sheet only",
        )
    }

    @Test
    fun ipadWithConnectedMouseOrTrackpadEnablesPointerTextSelection() {
        assertTrue(
            raftIosMessageTextPointerSelectable(onMac = false, hardwarePointerConnected = true),
            "iPad with a Magic Keyboard trackpad or Bluetooth mouse enables pointer drag-to-select",
        )
    }

    @Test
    fun designedForIpadOnMacAlwaysEnablesPointerTextSelection() {
        assertTrue(
            raftIosMessageTextPointerSelectable(onMac = true, hardwarePointerConnected = false),
            "Designed-for-iPad on Mac enables pointer drag-to-select even before GCMouse reports a mouse",
        )
        assertTrue(
            raftIosMessageTextPointerSelectable(onMac = true, hardwarePointerConnected = true),
        )
    }
}
