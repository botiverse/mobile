package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

/**
 * iOS alias for the shared [RaftConnectionRecyclePolicy] used by both `RaftDarwinLane` (iOS
 * `NSURLSession` rotation, Hands 43837e84) and `RaftOkHttpLanes` (Android/JVM `ConnectionPool`
 * rotation, Hands 4d56f4cf).
 */
@RaftCoreInternalApi typealias RaftDarwinSessionRecyclePolicy = RaftConnectionRecyclePolicy
