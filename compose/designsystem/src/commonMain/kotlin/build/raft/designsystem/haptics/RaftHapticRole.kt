package build.raft.designsystem.haptics

/**
 * One of [RaftHaptics]'s kinds as a value, for a component that buzzes on a caller's behalf
 * (`Modifier.raftClickable(haptic = …)`). [None] is the default everywhere: a plain tap is
 * silent, and only the moment something takes effect buzzes
 * (https://raft-design.botiverse.build/design/foundations/haptics#where-raft-vibrates).
 */
enum class RaftHapticRole {
    /** No buzz: plain taps, sending, opening, most menu items. */
    None,

    /** [RaftHaptics.longPress]: a long press that opens a menu or lifts an item. */
    LongPress,

    /** [RaftHaptics.threshold]: a gesture crossing its trigger. */
    Threshold,

    /** [RaftHaptics.tick]: a step of a stepped control; completing a task. */
    Tick,

    /** [RaftHaptics.result] (true): an action whose outcome isn't otherwise shown succeeded, such as Copy. */
    Success,

    /** [RaftHaptics.result] (false): it failed after the finger left. */
    Failure,
}

/** Plays [role] ([RaftHapticRole.None] plays nothing). */
fun RaftHaptics.play(role: RaftHapticRole) {
    when (role) {
        RaftHapticRole.None -> Unit
        RaftHapticRole.LongPress -> longPress()
        RaftHapticRole.Threshold -> threshold()
        RaftHapticRole.Tick -> tick()
        RaftHapticRole.Success -> result(true)
        RaftHapticRole.Failure -> result(false)
    }
}
