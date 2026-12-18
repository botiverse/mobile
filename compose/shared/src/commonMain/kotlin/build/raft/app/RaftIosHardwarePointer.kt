package build.raft.app

/*
 * An iPad with a hardware mouse or trackpad attached (Magic Keyboard trackpad, Bluetooth mouse),
 * or the iPad app running on a Mac ("Designed for iPad"). The iOS actual reads GameController's
 * `GCMouse` state at runtime (RaftIosHardwarePointerState in :shared-data iosMain) and
 * `raftIosIsAppOnMac`, passing them here so the decision is unit-tested.
 */

/**
 * Whether message text on iOS enables in-place pointer drag-to-select (click-and-drag,
 * double-click word selection, Cmd+C, "Quote | Copy" toolbar): enabled on Mac ("Designed for
 * iPad") and while a hardware mouse or trackpad is connected on iPad. Touch-only iPhone/iPad
 * returns false; even when true, finger touch gestures keep their standard mobile behavior.
 */
internal fun raftIosMessageTextPointerSelectable(
    onMac: Boolean,
    hardwarePointerConnected: Boolean,
): Boolean = onMac || hardwarePointerConnected
