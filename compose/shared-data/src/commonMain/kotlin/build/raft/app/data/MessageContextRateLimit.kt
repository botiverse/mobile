package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/** The wait after a 429 from `GET /messages/context/:id` that named no readable `Retry-After`. */
@RaftCoreInternalApi const val MESSAGE_CONTEXT_RATE_LIMIT_DEFAULT_WAIT_MILLIS: Long = 60_000L

@RaftCoreInternalApi const val MESSAGE_CONTEXT_RATE_LIMIT_MIN_WAIT_MILLIS: Long = 1_000L

@RaftCoreInternalApi const val MESSAGE_CONTEXT_RATE_LIMIT_MAX_WAIT_MILLIS: Long = 600_000L

/**
 * How long an automatic reader leaves a message alone after a 429 from `GET /messages/context/:id`
 * (#proj-mobile:#737): the response's `Retry-After`, or a minute without one, within 1 s..10 min.
 */
@RaftCoreInternalApi fun messageContextRateLimitWaitMillis(retryAfterMillis: Long?): Long =
    (retryAfterMillis ?: MESSAGE_CONTEXT_RATE_LIMIT_DEFAULT_WAIT_MILLIS)
        .coerceIn(MESSAGE_CONTEXT_RATE_LIMIT_MIN_WAIT_MILLIS, MESSAGE_CONTEXT_RATE_LIMIT_MAX_WAIT_MILLIS)

/** True for `GET /messages/context/:id` ([path] without the API base), the read the server limits per person. */
@RaftCoreInternalApi fun isMessageContextRequest(path: String): Boolean =
    path.trim().trimStart('/').startsWith("messages/context/")
