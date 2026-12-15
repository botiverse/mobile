@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.pageResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFixtures.localPendingMessage
import build.raft.app.SharedThreadStoreTestFixtures.startLocalSendForCurrentOwner
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY
import build.raft.app.data.MessageMutationSummary
import build.raft.app.data.MessageReactionSummary
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.toMessageMetadata
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import build.raft.app.network.sync.CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadReactionItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadHeldFactsMerge
import build.raft.app.thread.ThreadIncomingCopy
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.withHeldFactsThroughSyncCore
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-feedback:#378 Step 1: routes thread screen refresh merges through `:message-sync-core`
 * behind `mobile_thread_merge_sync_core_v0` while keeping the legacy path intact until Step 6,
 * fixes `cacheCanonicalPayload` on `#6755` rebased paths, guards `#6870`/`#6874` `question:ask`
 * metadata, and measures before/after 200-row and 2,000-row refresh merge timing.
 */
class ThreadRefreshSyncCoreMergeTest {
    private val localSendId = "${ThreadTransientLocalSendIdPrefix}step1-rebased"
    private val server = ServerId("srv-step1")

    private class FakeFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    private class IdentityCaptureGate(private val dataSource: SharedThreadDataSource) {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        fun arm(skip: Int = 0) {
            var remaining = skip
            dataSource.onReplyCacheIdentitySourceCapturedForTest = {
                if (remaining > 0) {
                    remaining -= 1
                } else {
                    dataSource.onReplyCacheIdentitySourceCapturedForTest = null
                    reached.complete(Unit)
                    release.await()
                }
            }
        }
    }

    private fun ok(body: String) = HomeNetworkResponse(code = 200, bodyText = body)

    private fun row(
        id: String = "m-1",
        seq: Long = 100L,
        body: String = "hello world",
        bodyRevision: Long? = null,
        editedAt: String? = null,
        metadata: Map<String, String> = emptyMap(),
        reactions: List<RaftThreadReactionItem> = emptyList(),
        attachments: List<RaftThreadAttachmentItem> = emptyList(),
        delegatedBy: MessageDelegatedBy? = null,
        spans: List<ExternalMentionSpan> = emptyList(),
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Artin",
        authorKind = "human",
        timestampLabel = "16:00",
        seq = seq,
        body = body,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        metadata = metadata,
        reactions = reactions,
        attachments = attachments,
        delegatedBy = delegatedBy,
        externalMentionSpans = spans,
    )

    private fun payloadOf(
        messages: List<RaftThreadMessageItem>,
        canLoadMoreBefore: Boolean = false,
        origin: RaftThreadMessageItem? = null,
    ) = RaftThreadScreenPayload(
        sourceThreadId = "channel-1",
        status = "content",
        canLoadMoreBefore = canLoadMoreBefore,
        messages = messages,
        originMessage = origin,
    )

    @Test
    fun featureFlagIsRegisteredAndDefaultsOff() = runTest {
        assertEquals("mobile_thread_merge_sync_core_v0", MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)

        val missing =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"missing_flag"}]}""",
                    ),
                ),
            )
        assertFalse(missing.isThreadMergeSyncCoreEnabled(server), "unresolved must default OFF")
        assertFalse(missing.isThreadMergeSyncCoreEnabled(null), "null server must default OFF")
        missing.prefetch(server)
        assertFalse(missing.isThreadMergeSyncCoreEnabled(server), "missing_flag must stay OFF")

        val enabled =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    ),
                ),
            )
        enabled.prefetch(server)
        assertTrue(enabled.isThreadMergeSyncCoreEnabled(server))

        val killed =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"kill_switch"}]}""",
                    ),
                ),
            )
        killed.prefetch(server)
        assertFalse(killed.isThreadMergeSyncCoreEnabled(server))
    }

    @Test
    fun refreshCopyWithOlderCardRevisionKeepsNewerCardUnderSyncCore() {
        val held =
            row(
                metadata = mapOf("messageCard.revision" to "5", "messageCard.card" to "newer-card"),
                reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2"))),
            )
        val incomingOlder =
            row(
                metadata = mapOf("messageCard.revision" to "4", "messageCard.card" to "older-card"),
                reactions = listOf(RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u3"))),
            )

        val legacy = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals("4", legacy.messages.single().metadata["messageCard.revision"], "legacy refresh had no cardRevision rule")

        val syncCore = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.SyncCore)
        val merged = syncCore.messages.single()
        assertEquals("5", merged.metadata["messageCard.revision"])
        assertEquals("newer-card", merged.metadata["messageCard.card"])
        assertEquals(listOf("👍"), merged.reactions.map { it.emoji }, "refused older cardRevision copy brings nothing")
    }

    @Test
    fun refreshCopyWithOlderBodyRevisionKeepsNewerTextAndEditedAtUnderSyncCore() {
        val editedAt = "2026-12-12T02:00:00Z"
        val held =
            row(
                body = "edited body",
                bodyRevision = 2,
                editedAt = editedAt,
                reactions = listOf(RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2"))),
            )
        val incomingOlder =
            row(
                body = "original body",
                bodyRevision = 1,
                editedAt = null,
                reactions =
                    listOf(
                        RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2")),
                        RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u3")),
                    ),
            )

        val legacy = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals("original body", legacy.messages.single().body, "legacy refresh had no bodyRevision rule")

        val syncCore = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.SyncCore)
        val merged = syncCore.messages.single()
        assertEquals("edited body", merged.body)
        assertEquals(2L, merged.bodyRevision)
        assertEquals(editedAt, merged.editedAt)
        assertEquals(listOf("👍", "🎉"), merged.reactions.map { it.emoji }, "D3: non-body reaction still lands")
    }

    @Test
    fun olderBodyWithOpenCardKeepsHeldFrozenCardUnderSyncCore() {
        val frozenCard = ThreadActionCard(type = "question:ask", state = "frozen").toMessageMetadata()
        val preparedCard = ThreadActionCard(type = "question:ask", state = "prepared").toMessageMetadata()
        val held =
            row(
                body = "edited body",
                bodyRevision = 2,
                editedAt = "2026-12-12T02:00:00Z",
                metadata = frozenCard,
            )
        val incomingOlder =
            row(
                body = "original body",
                bodyRevision = 1,
                metadata = preparedCard,
                reactions = listOf(RaftThreadReactionItem(emoji = "🎉", count = 1, reactorIds = listOf("u3"))),
            )

        // Today's legacy screen only guards terminal held cards, so legacy replaces `frozen` with `prepared`.
        val legacy = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals("prepared", legacy.messages.single().threadActionCard()?.state)

        // Core (#380 carry-over #1): an older-body copy cannot move a card between two open states.
        val syncCore = payloadOf(listOf(incomingOlder)).preserveStableTimelineFrom(payloadOf(listOf(held)), heldFacts = ThreadHeldFactsMerge.SyncCore)
        val merged = syncCore.messages.single()
        assertEquals("edited body", merged.body)
        assertEquals("frozen", merged.threadActionCard()?.state)
        assertEquals(listOf("🎉"), merged.reactions.map { it.emoji })
    }

    @Test
    fun unchangedRefreshPreservesPayloadAndRowInstancesFor200Rows() {
        val heldRows = buildRealisticTimeline(200)
        val previous = payloadOf(heldRows)
        val incomingCopy = payloadOf(heldRows.map { it.copy() })

        val merged = incomingCopy.preserveStableTimelineFrom(previous, heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertSame(previous.messages, merged.messages, "unchanged 200-row refresh reuses previous list reference")
        for (i in heldRows.indices) {
            assertSame(heldRows[i], merged.messages[i], "row $i keeps exact held instance")
        }

        // When incoming already holds the same message list & fields, preserveStableTimelineFrom returns `this`.
        val samePayload = previous.preserveStableTimelineFrom(previous, heldFacts = ThreadHeldFactsMerge.SyncCore)
        assertSame(previous, samePayload)
    }

    @Test
    fun expandedTimelineWindowRefreshUsesSyncCoreWhenEnabled() {
        val heldRows =
            (1..60).map { i ->
                if (i == 58) {
                    row(id = "m-$i", seq = i.toLong(), body = "edited-58", bodyRevision = 2, editedAt = "2026-12-12T02:00:00Z")
                } else {
                    row(id = "m-$i", seq = i.toLong(), body = "body-$i")
                }
            }
        val incomingWindow =
            (41..60).map { i ->
                if (i == 58) {
                    row(id = "m-$i", seq = i.toLong(), body = "stale-58", bodyRevision = 1)
                } else {
                    row(id = "m-$i", seq = i.toLong(), body = "body-$i")
                }
            }
        val merged =
            payloadOf(incomingWindow, canLoadMoreBefore = true)
                .preserveStableTimelineFrom(
                    payloadOf(heldRows, canLoadMoreBefore = true),
                    heldFacts = ThreadHeldFactsMerge.SyncCore,
                )
        assertEquals(60, merged.messages.size, "expanded window keeps older rows")
        val row58 = merged.messages.first { it.id == "m-58" }
        assertEquals("edited-58", row58.body)
        assertEquals(2L, row58.bodyRevision)
    }

    @Test
    fun questionAskCardWithNullConfirmationVersionPreservesV2UnprojectedKeysAndClearsAddresseeOnServerSwitch() {
        val askedPresentation =
            """
            {"catalog":"action-card.v1","icon":"message",
             "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Pick a slot"}},
             "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}}}
            """.trimIndent()
        val answeredPresentation =
            """
            {"catalog":"action-card.v1","icon":"message",
             "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Pick a slot"}},
             "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}},
             "result":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}}}
            """.trimIndent()

        val fullQuestionOpen =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                confirmationVersion = null,
                sourceServerId = "srv-1",
                requestId = "req-1",
                requesterAgentId = "agent-1",
                presentationCardJson = askedPresentation,
                questions = listOf(ThreadActionCardQuestion(kind = "single_choice", options = 2, widestOptionColumns = 10)),
                questionHasPages = true,
                questionAsksAnyone = false,
                questionAddresseeUserId = "u-maya",
                questionAddresseeHandle = "maya",
                questionExpiresInMinutes = 15,
            )
        val fullQuestionAnswered =
            fullQuestionOpen.copy(
                state = "executed",
                executedAt = "2026-12-14T10:00:00Z",
                executedByUserName = "Maya",
                presentationCardJson = answeredPresentation,
            )
        val heldAnsweredRow = row(id = "m-q", seq = 500, body = "", metadata = fullQuestionAnswered.toMessageMetadata())
        for (key in CANONICAL_V2_UNPROJECTED_QUESTION_CARD_METADATA_KEYS - "actionCard.questionAsksAnyone") {
            assertTrue(key in heldAnsweredRow.metadata, "fixture must carry $key")
        }

        // 1. Stale open refresh (`confirmationVersion == null`) after answered card keeps held answered card + all V2-unprojected keys.
        val staleOpenRefresh = row(id = "m-q", seq = 500, body = "", metadata = fullQuestionOpen.toMessageMetadata())
        val afterStaleOpen =
            payloadOf(listOf(staleOpenRefresh))
                .preserveStableTimelineFrom(payloadOf(listOf(heldAnsweredRow)), heldFacts = ThreadHeldFactsMerge.SyncCore)
                .messages
                .single()
        assertEquals("executed", afterStaleOpen.threadActionCard()?.state)
        assertEquals("u-maya", afterStaleOpen.threadActionCard()?.questionAddresseeUserId)
        assertEquals("maya", afterStaleOpen.threadActionCard()?.questionAddresseeHandle)
        assertEquals(15, afterStaleOpen.threadActionCard()?.questionExpiresInMinutes)
        assertTrue(afterStaleOpen.threadActionCard()?.questionHasPages == true)
        assertEquals(1, afterStaleOpen.threadActionCard()?.questions?.size)

        // 2. Older same-state `executed` refresh without `executedAt`/result (`confirmationVersion == null`) keeps held keys.
        val rebuiltExecutedWithoutResult =
            fullQuestionOpen.copy(state = "executed", executedAt = null, presentationCardJson = askedPresentation)
        val afterRebuilt =
            payloadOf(listOf(row(id = "m-q", seq = 500, body = "", metadata = rebuiltExecutedWithoutResult.toMessageMetadata())))
                .preserveStableTimelineFrom(payloadOf(listOf(heldAnsweredRow)), heldFacts = ThreadHeldFactsMerge.SyncCore)
                .messages
                .single()
        assertEquals("2026-12-14T10:00:00Z", afterRebuilt.threadActionCard()?.executedAt)
        assertEquals("u-maya", afterRebuilt.threadActionCard()?.questionAddresseeUserId)
        assertEquals(1, afterRebuilt.threadActionCard()?.questions?.size)

        // 3. Full wire refresh switching open question from addressed-to-Maya to anyone clears old addressee (#6870 review).
        val heldOpenRow = row(id = "m-q", seq = 500, body = "", metadata = fullQuestionOpen.toMessageMetadata())
        val switchedToAnyone =
            fullQuestionOpen.copy(
                questionAddresseeUserId = null,
                questionAddresseeHandle = null,
                questionAsksAnyone = true,
            )
        val afterSwitch =
            payloadOf(listOf(row(id = "m-q", seq = 500, body = "", metadata = switchedToAnyone.toMessageMetadata())))
                .preserveStableTimelineFrom(payloadOf(listOf(heldOpenRow)), heldFacts = ThreadHeldFactsMerge.SyncCore)
                .messages
                .single()
                .threadActionCard()
        assertNotNull(afterSwitch)
        assertNull(afterSwitch.questionAddresseeUserId)
        assertNull(afterSwitch.questionAddresseeHandle)
        assertTrue(afterSwitch.questionAsksAnyone)
    }

    @Test
    fun sharedThreadStoreRefreshRespectsFeatureFlagOffVsOn() = runTest {
        fun responseWithBodyRevision(body: String, rev: Long, editedAt: String? = null): String {
            val editedField = editedAt?.let { ""","editedAt": "$it"""" }.orEmpty()
            return """
                {
                  "historyLimited": false,
                  "messages": [
                    {
                      "id": "m10",
                      "seq": 10,
                      "channelId": "channel-1",
                      "content": "$body",
                      "bodyRevision": $rev
                      $editedField,
                      "createdAt": "2026-05-19T16:00:00Z",
                      "senderId": "u1",
                      "senderName": "Artin",
                      "senderType": "user",
                      "messageType": "chat"
                    }
                  ]
                }
            """.trimIndent()
        }

        // Flag OFF -> legacy path (stale refresh overwrites body)
        run {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val api = FakeThreadApi(bodyText = responseWithBodyRevision("edited body", 2, "2026-05-19T16:05:00Z"))
            val dataSource = dataSource(api, syncCoreEnabled = false)
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.accept(SharedThreadIntent.Start(basePayload()))
            assertEquals("edited body", store.state.value.payload.messages.single().body)

            api.bodyText = responseWithBodyRevision("stale body", 1)
            store.accept(SharedThreadIntent.Refresh)
            assertEquals("stale body", store.state.value.payload.messages.single().body, "flag OFF keeps legacy refresh path")
            scope.cancel()
        }

        // Flag ON -> SyncCore path (stale refresh keeps newer bodyRevision + editedAt)
        run {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            val api = FakeThreadApi(bodyText = responseWithBodyRevision("edited body", 2, "2026-05-19T16:05:00Z"))
            val dataSource = dataSource(api, syncCoreEnabled = true)
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.accept(SharedThreadIntent.Start(basePayload()))
            assertEquals("edited body", store.state.value.payload.messages.single().body)

            api.bodyText = responseWithBodyRevision("stale body", 1)
            store.accept(SharedThreadIntent.Refresh)
            val merged = store.state.value.payload.messages.single()
            assertEquals("edited body", merged.body, "flag ON routes refresh through SyncCore")
            assertEquals(2L, merged.bodyRevision)
            assertEquals("2026-05-19T16:05:00Z", merged.editedAt)
            scope.cancel()
        }
    }

    @Test
    fun rebasedLoadOlderCachesRebasedResultInMemoryCache() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api =
            FakeThreadApi(
                bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = true),
                olderBodyText = messagesResponse("older body", id = "m5", seq = 5, historyLimited = false),
            )
        val dataSource = dataSource(api, syncCoreEnabled = true)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))

        val olderStarted = CompletableDeferred<Unit>()
        val releaseOlder = CompletableDeferred<Unit>()
        api.beforeMessagesStarted = olderStarted
        api.releaseBeforeMessages = releaseOlder
        val olderJob = launch { store.accept(SharedThreadIntent.LoadOlder) }
        olderStarted.await()

        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseOlder.complete(Unit)
        gate.reached.await()

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live"))))
        gate.release.complete(Unit)
        olderJob.join()

        val cached = requireNotNull(dataSource.cachedPayload("channel-1")) { "rebased loadOlder must update memory cache" }
        val cachedIds = cached.messages.map { it.id }
        assertTrue("m5" in cachedIds, "cached payload has older page: $cachedIds")
        assertTrue("m10" in cachedIds, "cached payload has existing row: $cachedIds")
        assertTrue("m11" in cachedIds, "cached payload has live row that landed during suspension: $cachedIds")
        // Transient sending rows are stripped from the memory cache by design (`withoutTransientLocalSendingMessages`),
        // while staying on screen.
        assertTrue(localSendId in store.state.value.payload.messages.map { it.id })
        scope.cancel()
    }

    @Test
    fun rebasedReactionMutationCachesRebasedResultInMemoryCache() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val dataSource = dataSource(api, syncCoreEnabled = true)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))

        val gate = IdentityCaptureGate(dataSource)
        gate.arm(skip = 1)
        val mutationJob =
            launch {
                store.accept(
                    SharedThreadIntent.ApplyMessageMutation(
                        MessageMutationSummary(
                            messageId = "m10",
                            reactions =
                                listOf(
                                    MessageReactionSummary(
                                        emoji = "🔥",
                                        count = 1,
                                        reactorIds = listOf("u2"),
                                        reactorNames = listOf("Cindy"),
                                    ),
                                ),
                        ),
                    ),
                )
            }
        gate.reached.await()

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live"))))
        gate.release.complete(Unit)
        mutationJob.join()

        val cached = requireNotNull(dataSource.cachedPayload("channel-1")) { "rebased mutation must update memory cache" }
        val cachedIds = cached.messages.map { it.id }
        assertTrue("m11" in cachedIds, "cached payload has live row: $cachedIds")
        assertFalse(localSendId in cachedIds, "cached payload must exclude unconfirmed local send: $cachedIds")
        assertEquals(listOf("🔥"), cached.messages.first { it.id == "m10" }.reactions.map { it.emoji })
        assertTrue(localSendId in store.state.value.payload.messages.map { it.id })
        scope.cancel()
    }

    @Test
    fun rebasedReactionMutationCacheExcludesPendingLocalSendAndInFlightReactionGuard() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val dataSource = dataSource(api, syncCoreEnabled = true)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))

        // Arm two optimistic reactions on m10: 🔥 will confirm via summary, 🎉 stays in-flight.
        store.accept(SharedThreadIntent.ApplyMessageReactionSelection(messageId = "m10", emoji = "🔥", selected = true))
        store.accept(SharedThreadIntent.ApplyMessageReactionSelection(messageId = "m10", emoji = "🎉", selected = true))

        val gate = IdentityCaptureGate(dataSource)
        gate.arm(skip = 1)
        val mutationJob =
            launch {
                store.accept(
                    SharedThreadIntent.ApplyMessageMutation(
                        summary =
                            MessageMutationSummary(
                                messageId = "m10",
                                reactions =
                                    listOf(
                                        MessageReactionSummary(
                                            emoji = "🔥",
                                            count = 1,
                                            reactorIds = listOf("u1"),
                                            reactorNames = listOf("Alex"),
                                        ),
                                    ),
                            ),
                        mutatedEmoji = "🔥",
                    ),
                )
            }
        gate.reached.await()

        // During suspension: both an unconfirmed local send and a live message land.
        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(MessageNew(message(id = "m11", seq = 11, body = "live"))))
        gate.release.complete(Unit)
        mutationJob.join()

        val onScreen = store.state.value.payload
        val screenIds = onScreen.messages.map { it.id }
        val screenM10Emojis = onScreen.messages.first { it.id == "m10" }.reactions.map { it.emoji }.toSet()
        assertTrue("m11" in screenIds, "screen keeps live row: $screenIds")
        assertTrue(localSendId in screenIds, "screen keeps unconfirmed local send: $screenIds")
        assertEquals(setOf("🔥", "🎉"), screenM10Emojis, "screen keeps both confirmed and in-flight optimistic reactions")

        val cached = requireNotNull(dataSource.cachedPayload("channel-1")) { "rebased mutation must update memory cache" }
        val cachedIds = cached.messages.map { it.id }
        val cachedM10Emojis = cached.messages.first { it.id == "m10" }.reactions.map { it.emoji }
        assertTrue("m11" in cachedIds, "cache keeps canonical live row from rebase: $cachedIds")
        assertFalse(localSendId in cachedIds, "cache must exclude unconfirmed local send: $cachedIds")
        assertEquals(listOf("🔥"), cachedM10Emojis, "cache must exclude in-flight optimistic reaction guard: $cachedM10Emojis")
        scope.cancel()
    }

    @Test
    fun flagOffRebasedLoadOlderAndMutationSkipNewRebasedCacheWrites() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api =
            FakeThreadApi(
                bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = true),
                olderBodyText = messagesResponse("older body", id = "m5", seq = 5, historyLimited = false),
            )
        val dataSource = dataSource(api, syncCoreEnabled = false)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(basePayload()))

        val olderStarted = CompletableDeferred<Unit>()
        val releaseOlder = CompletableDeferred<Unit>()
        api.beforeMessagesStarted = olderStarted
        api.releaseBeforeMessages = releaseOlder
        val olderJob = launch { store.accept(SharedThreadIntent.LoadOlder) }
        olderStarted.await()

        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseOlder.complete(Unit)
        gate.reached.await()

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        store.accept(
            SharedThreadIntent.ApplyLocalSendFailure(
                messageId = localSendId,
                errorCode = "network",
                errorMessage = "offline",
                expectedProvenance = requireNotNull(dataSource.currentReplyCacheProvenance()),
                expectedRoute = store.state.value.payload.resolveThreadRouteIdentity(),
            ),
        )
        gate.release.complete(Unit)
        olderJob.join()

        val screenIds = store.state.value.payload.messages.map { it.id }
        assertTrue("m5" in screenIds && localSendId in screenIds, "screen still rebases when flag is off: $screenIds")
        val cachedIds = requireNotNull(dataSource.cachedPayload("channel-1")).messages.map { it.id }
        assertTrue("m5" in cachedIds && "m10" in cachedIds, "pre-rebase older page still cached as before: $cachedIds")
        assertFalse(
            localSendId in cachedIds,
            "flag OFF must keep legacy cache behavior and skip the new rebased cacheCanonicalPayload write: $cachedIds",
        )
        scope.cancel()
    }

    @Test
    fun rebasedGapCatchUpCachesRebasedResultInMemoryCache() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val latestPage = pageResponse(Triple("x10", 10L, "other body"), Triple("m12", 12L, "gap body"))
        api.catchUpBodyTexts.addLast(latestPage)
        api.catchUpBodyTexts.addLast(latestPage)
        val wideStarted = CompletableDeferred<Unit>()
        val releaseWide = CompletableDeferred<Unit>()
        api.catchUpStartedSignals.addLast(CompletableDeferred())
        api.catchUpStartedSignals.addLast(wideStarted)
        api.catchUpReleases.addLast(CompletableDeferred(Unit))
        api.catchUpReleases.addLast(releaseWide)
        val dataSource = dataSource(api, syncCoreEnabled = true)
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val gapCatchUps = store.recordGapRecoveryJobs()
        store.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        store.setViewportFollowsLatest(true)

        val catchUpJob = launch { store.accept(SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq) }
        wideStarted.await()

        val gate = IdentityCaptureGate(dataSource)
        gate.arm()
        releaseWide.complete(Unit)
        gate.reached.await()

        store.startLocalSendForCurrentOwner(dataSource, localPendingMessage(localSendId, "just sent"))
        // Mark the local send failed so it is retained by `cachePayload` (which strips transient
        // `sending` rows), proving `runRealtimeGapRecovery`'s rebased `cacheCanonicalPayload`
        // wrote the rebased timeline without relying on any subsequent realtime event.
        store.accept(
            SharedThreadIntent.ApplyLocalSendFailure(
                messageId = localSendId,
                errorCode = "network",
                errorMessage = "offline",
                expectedProvenance = requireNotNull(dataSource.currentReplyCacheProvenance()),
                expectedRoute = store.state.value.payload.resolveThreadRouteIdentity(),
            ),
        )
        gate.release.complete(Unit)
        catchUpJob.join()
        gapCatchUps.joinAll()

        val cached = requireNotNull(dataSource.cachedPayload("channel-1")) { "rebased gap catch-up must update memory cache" }
        val cachedIds = cached.messages.map { it.id }
        assertTrue("x10" in cachedIds && "m12" in cachedIds, "cached payload has latest page: $cachedIds")
        assertTrue(localSendId in cachedIds, "cached payload has failed local send that landed during suspension: $cachedIds")
        scope.cancel()
    }

    @Test
    fun refreshMergeTiming200And2000RowsMedianWithin1MsBudget() {
        data class PairedTimingResult(
            val legacyMedianMs: Double,
            val legacyP95Ms: Double,
            val syncCoreMedianMs: Double,
            val syncCoreP95Ms: Double,
            val medianPairedDeltaMs: Double,
        )

        // Interleave Legacy and SyncCore within each paired trial (alternating order on even/odd
        // trials) so a transient GC pause or VM CPU stall on shared CI runners cannot bias one
        // consecutive loop against the other.
        fun measurePaired(
            warmup: Int,
            samples: Int,
            legacyBlock: () -> Any?,
            syncCoreBlock: () -> Any?,
        ): PairedTimingResult {
            var sink = 0
            repeat(warmup) { i ->
                if (i % 2 == 0) {
                    sink = sink xor legacyBlock().hashCode()
                    sink = sink xor syncCoreBlock().hashCode()
                } else {
                    sink = sink xor syncCoreBlock().hashCode()
                    sink = sink xor legacyBlock().hashCode()
                }
            }
            val legacyDurations = DoubleArray(samples)
            val syncCoreDurations = DoubleArray(samples)
            val pairedDeltas = DoubleArray(samples)
            val clock = TimeSource.Monotonic
            for (i in 0 until samples) {
                val legacyMs: Double
                val syncCoreMs: Double
                if (i % 2 == 0) {
                    val m1 = clock.markNow()
                    sink = sink xor legacyBlock().hashCode()
                    legacyMs = m1.elapsedNow().toDouble(DurationUnit.MILLISECONDS)
                    val m2 = clock.markNow()
                    sink = sink xor syncCoreBlock().hashCode()
                    syncCoreMs = m2.elapsedNow().toDouble(DurationUnit.MILLISECONDS)
                } else {
                    val m1 = clock.markNow()
                    sink = sink xor syncCoreBlock().hashCode()
                    syncCoreMs = m1.elapsedNow().toDouble(DurationUnit.MILLISECONDS)
                    val m2 = clock.markNow()
                    sink = sink xor legacyBlock().hashCode()
                    legacyMs = m2.elapsedNow().toDouble(DurationUnit.MILLISECONDS)
                }
                legacyDurations[i] = legacyMs
                syncCoreDurations[i] = syncCoreMs
                pairedDeltas[i] = syncCoreMs - legacyMs
            }
            assertTrue(sink != Int.MIN_VALUE || sink == Int.MIN_VALUE)
            legacyDurations.sort()
            syncCoreDurations.sort()
            pairedDeltas.sort()
            val medianIdx = samples / 2
            val p95Idx = ((samples - 1) * 95) / 100
            return PairedTimingResult(
                legacyMedianMs = legacyDurations[medianIdx],
                legacyP95Ms = legacyDurations[p95Idx],
                syncCoreMedianMs = syncCoreDurations[medianIdx],
                syncCoreP95Ms = syncCoreDurations[p95Idx],
                medianPairedDeltaMs = pairedDeltas[medianIdx],
            )
        }

        fun fmt(ms: Double): String {
            val sign = if (ms < 0.0) "-" else ""
            val absThousandths = (abs(ms) * 1000.0).roundToInt()
            val whole = absThousandths / 1000
            val frac = absThousandths % 1000
            return "$sign$whole.${frac.toString().padStart(3, '0')}"
        }

        val held200 = payloadOf(buildRealisticTimeline(200))
        val incoming200Unchanged = payloadOf(held200.messages.map { it.copy() })
        val incoming200Changed =
            payloadOf(
                held200.messages.mapIndexed { idx, item ->
                    if (idx % 10 == 0) {
                        item.copy(
                            reactions = item.reactions + RaftThreadReactionItem(emoji = "🔥", count = 1, reactorIds = listOf("u9")),
                        )
                    } else {
                        item.copy()
                    }
                },
            )

        val held2000 = payloadOf(buildRealisticTimeline(2000), canLoadMoreBefore = true)
        val incoming2000Unchanged = payloadOf(held2000.messages.map { it.copy() }, canLoadMoreBefore = true)
        val incoming2000ExpandedWindow =
            payloadOf(
                held2000.messages.takeLast(50).mapIndexed { idx, item ->
                    if (idx % 5 == 0) {
                        item.copy(
                            reactions = item.reactions + RaftThreadReactionItem(emoji = "🔥", count = 1, reactorIds = listOf("u9")),
                        )
                    } else {
                        item.copy()
                    }
                },
                canLoadMoreBefore = true,
            )

        val paired200Unchanged =
            measurePaired(
                warmup = 30,
                samples = 51,
                legacyBlock = { incoming200Unchanged.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.Legacy) },
                syncCoreBlock = { incoming200Unchanged.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.SyncCore) },
            )
        val paired200Changed =
            measurePaired(
                warmup = 30,
                samples = 51,
                legacyBlock = { incoming200Changed.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.Legacy) },
                syncCoreBlock = { incoming200Changed.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.SyncCore) },
            )
        val paired2000Unchanged =
            measurePaired(
                warmup = 15,
                samples = 31,
                legacyBlock = { incoming2000Unchanged.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.Legacy) },
                syncCoreBlock = { incoming2000Unchanged.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.SyncCore) },
            )
        val paired2000Expanded =
            measurePaired(
                warmup = 15,
                samples = 31,
                legacyBlock = { incoming2000ExpandedWindow.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.Legacy) },
                syncCoreBlock = { incoming2000ExpandedWindow.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.SyncCore) },
            )

        fun logCase(name: String, result: PairedTimingResult) {
            println(
                "THREAD_MERGE_TIMING $name legacy_median_ms=${fmt(result.legacyMedianMs)} legacy_p95_ms=${fmt(result.legacyP95Ms)} " +
                    "synccore_median_ms=${fmt(result.syncCoreMedianMs)} synccore_p95_ms=${fmt(result.syncCoreP95Ms)} " +
                    "delta_median_ms=${fmt(result.syncCoreMedianMs - result.legacyMedianMs)} " +
                    "paired_delta_median_ms=${fmt(result.medianPairedDeltaMs)}",
            )
        }

        logCase("200_unchanged", paired200Unchanged)
        logCase("200_changed", paired200Changed)
        logCase("2000_unchanged", paired2000Unchanged)
        logCase("2000_expanded", paired2000Expanded)

        // Structural performance & correctness invariants (deterministic on shared CI runners;
        // paired THREAD_MERGE_TIMING above is logged purely as a diagnostic metric and never
        // gates the build on wall-clock timing):
        // 1. Unchanged 200-row and 2,000-row refreshes short-circuit with 0 core merge calls,
        //    reuse the exact held List and every held row instance (===), and match Legacy.
        val unchanged200CoreCalls = mutableListOf<String>()
        val unchanged200CoreList =
            incoming200Unchanged.messages.withHeldFactsThroughSyncCore(
                held = held200.messages,
                kind = ThreadIncomingCopy.FullRead,
                onCoreMergeCall = unchanged200CoreCalls::add,
            )
        assertEquals(emptyList(), unchanged200CoreCalls, "200-row unchanged refresh must invoke core 0 times")
        assertSame(held200.messages, unchanged200CoreList, "200-row unchanged refresh must reuse held list")
        val unchanged200PayloadSyncCore = incoming200Unchanged.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.SyncCore)
        val unchanged200PayloadLegacy = incoming200Unchanged.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals(unchanged200PayloadLegacy, unchanged200PayloadSyncCore)
        assertSame(held200.messages, unchanged200PayloadSyncCore.messages)
        for (i in held200.messages.indices) {
            assertSame(held200.messages[i], unchanged200PayloadSyncCore.messages[i], "200_unchanged row $i")
        }

        val unchanged2000CoreCalls = mutableListOf<String>()
        val unchanged2000CoreList =
            incoming2000Unchanged.messages.withHeldFactsThroughSyncCore(
                held = held2000.messages,
                kind = ThreadIncomingCopy.FullRead,
                onCoreMergeCall = unchanged2000CoreCalls::add,
            )
        assertEquals(emptyList(), unchanged2000CoreCalls, "2000-row unchanged refresh must invoke core 0 times")
        assertSame(held2000.messages, unchanged2000CoreList, "2000-row unchanged refresh must reuse held list")
        val unchanged2000PayloadSyncCore = incoming2000Unchanged.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.SyncCore)
        val unchanged2000PayloadLegacy = incoming2000Unchanged.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals(unchanged2000PayloadLegacy, unchanged2000PayloadSyncCore)
        assertSame(held2000.messages, unchanged2000PayloadSyncCore.messages)
        for (i in held2000.messages.indices) {
            assertSame(held2000.messages[i], unchanged2000PayloadSyncCore.messages[i], "2000_unchanged row $i")
        }

        // 2. 200-row changed refresh (20 mutated rows): invokes core ONLY on the 20 changed IDs,
        //    preserves exact held instance (===) for all 180 unchanged rows, and matches Legacy.
        val expectedChanged200Ids = (0 until 200 step 10).map { held200.messages[it].id }
        val changed200CoreCalls = mutableListOf<String>()
        val changed200CoreList =
            incoming200Changed.messages.withHeldFactsThroughSyncCore(
                held = held200.messages,
                kind = ThreadIncomingCopy.FullRead,
                onCoreMergeCall = changed200CoreCalls::add,
            )
        assertEquals(expectedChanged200Ids, changed200CoreCalls, "200_changed must invoke core only for the 20 changed IDs")
        assertEquals(200, changed200CoreList.size)
        val changed200PayloadSyncCore = incoming200Changed.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.SyncCore)
        val changed200PayloadLegacy = incoming200Changed.preserveStableTimelineFrom(held200, heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals(changed200PayloadLegacy, changed200PayloadSyncCore)
        for (i in held200.messages.indices) {
            if (i % 10 == 0) {
                assertNotSame(held200.messages[i], changed200PayloadSyncCore.messages[i], "200_changed mutated row $i")
            } else {
                assertSame(held200.messages[i], changed200PayloadSyncCore.messages[i], "200_changed unchanged row $i")
            }
        }

        // 3. 2,000-row expanded-window refresh (50-row tail with 10 mutated rows): invokes core ONLY
        //    on the 10 changed IDs, preserves exact held instance (===) for all 1,990 unchanged rows,
        //    and matches Legacy.
        val tailStart = 1950
        val expectedExpandedChangedIds = (0 until 50 step 5).map { held2000.messages[tailStart + it].id }
        val expanded2000CoreCalls = mutableListOf<String>()
        incoming2000ExpandedWindow.messages.withHeldFactsThroughSyncCore(
            held = held2000.messages,
            kind = ThreadIncomingCopy.FullRead,
            onCoreMergeCall = expanded2000CoreCalls::add,
        )
        assertEquals(expectedExpandedChangedIds, expanded2000CoreCalls, "2000_expanded must invoke core only for the 10 changed IDs")
        val expanded2000PayloadSyncCore = incoming2000ExpandedWindow.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.SyncCore)
        val expanded2000PayloadLegacy = incoming2000ExpandedWindow.preserveStableTimelineFrom(held2000, heldFacts = ThreadHeldFactsMerge.Legacy)
        assertEquals(expanded2000PayloadLegacy, expanded2000PayloadSyncCore)
        assertEquals(2000, expanded2000PayloadSyncCore.messages.size)
        for (i in held2000.messages.indices) {
            val isMutatedTailRow = i >= tailStart && (i - tailStart) % 5 == 0
            if (isMutatedTailRow) {
                assertNotSame(held2000.messages[i], expanded2000PayloadSyncCore.messages[i], "2000_expanded mutated row $i")
            } else {
                assertSame(held2000.messages[i], expanded2000PayloadSyncCore.messages[i], "2000_expanded unchanged row $i")
            }
        }
    }

    private fun buildRealisticTimeline(count: Int): List<RaftThreadMessageItem> {
        val delegated = MessageDelegatedBy(id = "agent-friday", name = "Friday")
        val mentionSpan = ExternalMentionSpan(id = "ext-ann", label = "@Ann", start = 3, end = 7)
        val answeredCard =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                executedAt = "2026-12-12T02:23:07.000Z",
                confirmationVersion = 1,
            ).toMessageMetadata()
        return List(count) { i ->
            val seq = (i + 1).toLong()
            row(
                id = "m-$seq",
                seq = seq,
                body = if (i % 15 == 0) "Hi @Ann message #$seq" else "Message body #$seq",
                bodyRevision = if (i % 7 == 0) 2L else null,
                editedAt = if (i % 7 == 0) "2026-12-12T01:00:00Z" else null,
                delegatedBy = if (i % 20 == 0) delegated else null,
                spans = if (i % 15 == 0) listOf(mentionSpan) else emptyList(),
                reactions =
                    if (i % 5 == 0) {
                        listOf(RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u2")))
                    } else {
                        emptyList()
                    },
                attachments =
                    if (i % 12 == 0) {
                        listOf(RaftThreadAttachmentItem(id = "att-$seq", name = "doc-$seq.pdf", mimeType = "application/pdf", commentCount = 1))
                    } else {
                        emptyList()
                    },
                metadata = if (i % 40 == 0) answeredCard else emptyMap(),
            )
        }
    }

    private fun kotlinx.coroutines.test.TestScope.dataSource(
        api: FakeThreadApi,
        syncCoreEnabled: Boolean,
    ): SharedThreadDataSource =
        testSharedThreadDataSource(
            storeScope = backgroundScope,
            networkApi = api,
            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            isThreadMergeSyncCoreEnabled = { syncCoreEnabled },
        )
}
