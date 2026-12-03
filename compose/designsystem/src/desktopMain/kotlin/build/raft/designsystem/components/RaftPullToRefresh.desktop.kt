package build.raft.designsystem.components

// No pull gesture on desktop: wheel / trackpad overscroll must not drag a pull indicator in.
actual fun raftPlatformPullToRefreshStyle(): RaftPullToRefreshStyle = RaftPullToRefreshStyle.None
