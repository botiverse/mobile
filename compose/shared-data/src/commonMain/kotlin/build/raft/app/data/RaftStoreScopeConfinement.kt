package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs [block] on the dispatcher of this store scope and suspends the caller until it finishes.
 *
 * Provider-owned stores run on [RaftStoreThreading.newScope] (the serial store dispatcher), so a
 * public suspend entry point that writes store state must not run those writes on whatever thread
 * its caller happens to be on: under CMP that is the main thread (composition, `LaunchedEffect`),
 * under Kuikly it was Kuikly's context thread. Unit tests construct stores on their own scope
 * (`Dispatchers.Unconfined`, test dispatchers), which this keeps.
 */
@RaftCoreInternalApi suspend fun <T> CoroutineScope.raftWithStoreScope(block: suspend CoroutineScope.() -> T): T =
    withContext(this.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext, block)

/**
 * Runs [block] on this store scope's serial store dispatcher when the store is confined to
 * [RaftStoreThreading.dispatcher] and the caller is currently off it; otherwise runs [block]
 * inline.
 *
 * Provider-owned stores run on [RaftStoreThreading.newScope], so synchronous entry points invoked
 * from the platform main thread (UI intents, local optimistic sends) or parallel worker threads
 * (`DefaultDispatcher-worker-*`, send confirmations, read-state projections) hop onto the serial
 * store dispatcher instead of mutating `raftStoreState` off-dispatcher. Callers already executing
 * on the store dispatcher, and unit tests constructed on test/unconfined scopes, run inline
 * synchronously without altering scheduling.
 */
@RaftCoreInternalApi fun CoroutineScope.raftRunOnStoreScope(block: () -> Unit) {
    if (this.coroutineContext[ContinuationInterceptor] === RaftStoreThreading.dispatcher && !RaftStoreThreading.isOnStoreDispatcher) {
        this.launch { block() }
    } else {
        block()
    }
}
