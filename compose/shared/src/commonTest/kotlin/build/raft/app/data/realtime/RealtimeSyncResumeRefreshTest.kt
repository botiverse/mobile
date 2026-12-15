@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data.realtime

import build.raft.app.data.MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.data.message
import build.raft.app.model.ChannelId
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageReaction
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.SyncResumeResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for the `sync:resume` held-message refresh arm (`#wg-mobile-sync:#536`,
 * `botiverse/slock` `#19142` / `#19146`, `#triage:#853`), gated behind default-OFF
 * [MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY].
 */
class RealtimeSyncResumeRefreshTest {
    private val server = "server-resume-refresh"
    private val open = "channel-open"
    private val c = "channel-c"
    private val d = "channel-d"

    private fun uuid(channelCode: String, seq: Long): String =
        "00000000-0000-4000-800$channelCode-${seq.toString().padStart(12, '0')}"

    private fun held(channelCode: String, seq: Long, localOnly: Boolean = false): SyncResumeHeldMessage =
        SyncResumeHeldMessage(id = uuid(channelCode, seq), seq = seq, isLocalOnly = localOnly)

    private fun range(channelCode: String, from: Long, to: Long): List<SyncResumeHeldMessage> =
        (from..to).map { seq -> held(channelCode, seq) }

    private class FakeRefreshHost(
        var enabledByServer: MutableMap<String, Boolean> = mutableMapOf(),
        var conversationsByServer: MutableMap<String, List<SyncResumeHeldConversation>> = mutableMapOf(),
        var visibleByServer: MutableMap<String, Set<String>> = mutableMapOf(),
    ) : SyncResumeRefreshHost {
        val connectHolds = mutableListOf<Pair<String, Set<String>>>()
        val settlements = mutableListOf<Triple<String, Boolean, Set<String>?>>()
        val cachedUpdatedApplied = mutableListOf<Pair<String, List<Message>>>()
        val clearedGapServers = mutableListOf<String>()
        var clearedAllGaps = 0

        override fun isEnabled(serverId: String): Boolean = enabledByServer[serverId] == true

        override fun snapshotHeldConversations(serverId: String): List<SyncResumeHeldConversation> =
            conversationsByServer[serverId].orEmpty()

        override fun visibleConversationIds(serverId: String): Set<String> =
            visibleByServer[serverId].orEmpty()

        override fun holdLoadedConversationsForConnect(serverId: String, visibleConversationIds: Set<String>) {
            connectHolds += serverId to visibleConversationIds
        }

        override fun settleLoadedConversationsAfterResume(
            serverId: String,
            complete: Boolean,
            coveredConversationIds: Set<String>?,
        ) {
            settlements += Triple(serverId, complete, coveredConversationIds)
        }

        override fun applyUpdatedRowsToCachedConversations(serverId: String, updated: List<Message>) {
            cachedUpdatedApplied += serverId to updated
        }

        override fun clearConnectInPlaceGapsForServer(serverId: String) {
            clearedGapServers += serverId
        }

        override fun clearAllConnectInPlaceGaps() {
            clearedAllGaps += 1
        }
    }

    @Test
    fun featureFlagIsRegisteredAndDefaultOff() {
        assertEquals("mobile_sync_resume_refresh_v0", MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
    }

    @Test
    fun flagOffOmitsRefreshIdsAndPerformsZeroExtraWork() {
        val host =
            FakeRefreshHost(
                enabledByServer = mutableMapOf(server to false),
                conversationsByServer =
                    mutableMapOf(
                        server to listOf(
                            SyncResumeHeldConversation(open, listOf(held("a", 5), held("a", 9)), visible = true),
                            SyncResumeHeldConversation(c, listOf(held("c", 10)), visible = false),
                        )
                    ),
                visibleByServer = mutableMapOf(server to setOf(open)),
            )
        val coordinator = SyncResumeRefreshCoordinator(host)

        coordinator.onSocketConnected(server)
        assertTrue(host.connectHolds.isEmpty(), "flag OFF must not set connect gap marks")

        val idsWithHorizon = coordinator.prepareResume(server, withHorizon = true)
        assertTrue(idsWithHorizon.isEmpty(), "flag OFF must never send refreshIds")

        val idsWithoutHorizon = coordinator.prepareResume(server, withHorizon = false)
        assertTrue(idsWithoutHorizon.isEmpty())

        val rawResponse =
            SyncResumeResponse(
                messages = emptyList(),
                currentSeq = 37L,
                hasMore = false,
                horizon = "1300",
                refreshUnavailable = true,
            )
        val settled = coordinator.settleResumeResponse(server, rawResponse)
        assertEquals(emptySet(), settled.refreshHeldRowsConversationIds, "flag OFF triggers zero extra reads")
        assertTrue(host.settlements.isEmpty(), "flag OFF must not settle connect gap marks")
        assertTrue(host.cachedUpdatedApplied.isEmpty())
    }

    @Test
    fun resumeRequestSerializesRefreshIdsOnlyWithSinceHorizon() {
        val ids = listOf(uuid("a", 9), uuid("a", 5))
        val withoutHorizon = RealtimeResumeRequest(lastSeq = 37L, sinceHorizon = null, refreshIds = ids).toWireMap()
        assertFalse(RealtimeSyncHorizon.RefreshIdsKey in withoutHorizon, "never send refreshIds without sinceHorizon")

        val emptyIds = RealtimeResumeRequest(lastSeq = 37L, sinceHorizon = "1200", refreshIds = emptyList()).toWireMap()
        assertFalse(RealtimeSyncHorizon.RefreshIdsKey in emptyIds, "omit refreshIds when empty")

        val withBoth = RealtimeResumeRequest(lastSeq = 37L, sinceHorizon = "1200", refreshIds = ids).toWireMap()
        assertEquals("1200", withBoth[RealtimeSyncHorizon.SinceHorizonKey])
        assertEquals(ids, withBoth[RealtimeSyncHorizon.RefreshIdsKey])
    }

    @Test
    fun refreshAskPrioritizesVisibleFirstThenNewestListsNewestFirstAndExcludesLocalOnlyIds() {
        val sharedId = uuid("a", 5)
        val ask =
            computeSyncResumeRefreshAsk(
                listOf(
                    SyncResumeHeldConversation(c, listOf(held("c", 10), held("c", 37)), visible = false),
                    SyncResumeHeldConversation(
                        d,
                        listOf(
                            held("d", 20),
                            SyncResumeHeldMessage("optimistic-1", seq = 0L, isLocalOnly = false),
                            SyncResumeHeldMessage(uuid("d", 99), seq = 99L, isLocalOnly = true),
                            SyncResumeHeldMessage("local-pending-123", seq = 50L, isLocalOnly = true),
                        ),
                        visible = false,
                    ),
                    SyncResumeHeldConversation(
                        open,
                        listOf(
                            SyncResumeHeldMessage(sharedId, seq = 5L),
                            held("a", 9),
                            SyncResumeHeldMessage(sharedId, seq = 5L),
                        ),
                        visible = true,
                    ),
                    SyncResumeHeldConversation("empty", emptyList(), visible = false),
                )
            )

        assertEquals(
            listOf(uuid("a", 9), uuid("a", 5), uuid("c", 37), uuid("c", 10), uuid("d", 20)),
            ask.ids,
        )
        assertEquals(setOf(open, c, d), ask.covered)
    }

    @Test
    fun refreshAskStopsAtCapAndDoesNotCoverCutShortOrRemainingLists() {
        assertEquals(200, RealtimeSyncHorizon.RefreshIdsCap)
        val ask =
            computeSyncResumeRefreshAsk(
                conversations =
                    listOf(
                        SyncResumeHeldConversation(open, range("a", 1, 3), visible = true),
                        SyncResumeHeldConversation(c, range("c", 10, 14), visible = false),
                        SyncResumeHeldConversation(d, range("d", 1, 2), visible = false),
                    ),
                cap = 6,
            )
        assertEquals(
            listOf(uuid("a", 3), uuid("a", 2), uuid("a", 1), uuid("c", 14), uuid("c", 13), uuid("c", 12)),
            ask.ids,
        )
        assertEquals(setOf(open), ask.covered, "C did not fit, nor D after it")
    }

    @Test
    fun refreshAskEnforces200CapOnDefaultCall() {
        val ask =
            computeSyncResumeRefreshAsk(
                listOf(
                    SyncResumeHeldConversation(open, range("a", 1, 205), visible = true),
                    SyncResumeHeldConversation(c, range("c", 1, 5), visible = false),
                )
            )
        assertEquals(200, ask.ids.size)
        assertEquals(uuid("a", 205), ask.ids.first())
        assertEquals(uuid("a", 6), ask.ids.last())
        assertTrue(ask.covered.isEmpty(), "open had 205 > 200 so neither open nor C is covered")
    }

    @Test
    fun mapperParsesUpdatedRowsRefreshUnavailableAndOlderServerResponses() {
        val mapper = RealtimeEventMapper()
        val msgId1 = uuid("a", 5)
        val msgId2 = uuid("c", 37)

        // 1. Older server (neither `updated` nor `refreshUnavailable`)
        val older =
            assertIs<SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """{"messages":[],"currentSeq":37,"hasMore":false,"horizon":"1300"}""",
                )
            )
        assertNull(older.updated)
        assertFalse(older.refreshUnavailable)

        // 2. New server, empty `updated: []` (vouched, 0 changes)
        val emptyUpdated =
            assertIs<SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """{"messages":[],"currentSeq":37,"hasMore":false,"horizon":"1300","updated":[]}""",
                )
            )
        val emptyUpdatedList = assertNotNull(emptyUpdated.updated)
        assertTrue(emptyUpdatedList.isEmpty())
        assertFalse(emptyUpdated.refreshUnavailable)

        // 3. New server, `updated` with edit, reaction clearing (explicit null), retraction
        val withUpdated =
            assertIs<SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """
                    {
                      "messages": [],
                      "currentSeq": 37,
                      "hasMore": false,
                      "horizon": "1300",
                      "updated": [
                        {
                          "id": "$msgId1",
                          "channelId": "$open",
                          "seq": 5,
                          "content": "m5 edited",
                          "editedAt": "2026-12-15T01:05:00.000Z",
                          "messageType": "chat",
                          "senderType": "user",
                          "senderId": "u1",
                          "senderName": "Ada",
                          "reactions": null
                        },
                        {
                          "id": "$msgId2",
                          "channelId": "$c",
                          "seq": 37,
                          "content": "",
                          "deletedAt": "2026-12-15T01:06:00.000Z",
                          "messageType": "chat",
                          "senderType": "user",
                          "senderId": "u2",
                          "senderName": "Bob",
                          "reactions": [{"emoji": "👍", "count": 1, "reactorIds": ["u1"], "reactorNames": ["Ada"]}]
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            )
        assertFalse(withUpdated.refreshUnavailable)
        val updatedRows = assertNotNull(withUpdated.updated)
        assertEquals(2, updatedRows.size)
        assertEquals("m5 edited", updatedRows[0].body)
        assertEquals("2026-12-15T01:05:00.000Z", updatedRows[0].editedAt)
        assertEquals(emptyList(), updatedRows[0].reactions, "explicit null reactions clears reactions")
        assertEquals("2026-12-15T01:06:00.000Z", updatedRows[1].deletedAt)
        assertEquals(
            listOf(MessageReaction(emoji = "👍", count = 1, reactorIds = listOf("u1"), reactorNames = listOf("Ada"))),
            updatedRows[1].reactions,
        )

        // 4. `refreshUnavailable: true`
        val unavailable =
            assertIs<SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """{"messages":[],"currentSeq":37,"hasMore":false,"horizon":"1300","refreshUnavailable":true}""",
                )
            )
        assertTrue(unavailable.refreshUnavailable)
        assertNull(unavailable.updated)

        // 5. Malformed row in `updated` degrades safely to `refreshUnavailable = true` without dropping response
        val malformed =
            assertIs<SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """{"messages":[],"currentSeq":37,"hasMore":false,"horizon":"1300","updated":[{"bad":"row"}]}""",
                )
            )
        assertTrue(malformed.refreshUnavailable)
        assertNull(malformed.updated)
        assertEquals("1300", malformed.horizon)
    }

    @Test
    fun settlementCoversVouchedListsKeepsUncoveredRefreshesOnUnavailablePartialFitAndFirstNoHorizon() {
        val host =
            FakeRefreshHost(
                enabledByServer = mutableMapOf(server to true),
                conversationsByServer =
                    mutableMapOf(
                        server to listOf(
                            SyncResumeHeldConversation(open, listOf(held("a", 5), held("a", 9)), visible = true),
                            SyncResumeHeldConversation(c, listOf(held("c", 10), held("c", 37)), visible = false),
                            SyncResumeHeldConversation(d, listOf(held("d", 20)), visible = false),
                        )
                    ),
                visibleByServer = mutableMapOf(server to setOf(open)),
            )
        val coordinator = SyncResumeRefreshCoordinator(host)

        // 1. Happy path: all fit under cap -> updated applied to cache, covered = {open, c, d}, zero rereads.
        coordinator.onSocketConnected(server)
        assertEquals(listOf(server to setOf(open)), host.connectHolds)
        val sentIds = coordinator.prepareResume(server, withHorizon = true)
        assertEquals(5, sentIds.size)
        val updatedRow = message(id = uuid("c", 37), seq = 37L, body = "edited in C").copy(channelId = ChannelId(c))
        val okResponse =
            SyncResumeResponse(
                messages = emptyList(),
                currentSeq = 37L,
                hasMore = false,
                horizon = "1300",
                updated = listOf(updatedRow),
            )
        val settledOk = coordinator.settleResumeResponse(server, okResponse)
        assertEquals(emptySet(), settledOk.refreshHeldRowsConversationIds)
        assertEquals(Triple(server, true, setOf(open, c, d)), host.settlements.last())
        assertEquals(listOf(server to listOf(updatedRow)), host.cachedUpdatedApplied)

        // Same event instance fanned out to a second owner (e.g. shell owner after process owner) is idempotent.
        val settledAgain = coordinator.settleResumeResponse(server, okResponse)
        assertEquals(settledOk, settledAgain)
        assertEquals(1, host.settlements.size, "must not double-settle")

        // 2. refreshUnavailable: nothing vouched for (covered = emptySet, complete = false), open refreshed in place.
        coordinator.prepareResume(server, withHorizon = true)
        val settledUnavailable =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(
                    messages = emptyList(),
                    currentSeq = 37L,
                    hasMore = false,
                    horizon = "1300",
                    refreshUnavailable = true,
                ),
            )
        assertEquals(setOf(open), settledUnavailable.refreshHeldRowsConversationIds)
        assertEquals(Triple(server, false, emptySet()), host.settlements.last())

        // 3. Older server (neither `updated` nor `refreshUnavailable`): settles as before, marks lifted, zero rereads.
        coordinator.prepareResume(server, withHorizon = true)
        val settledOlder =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(messages = emptyList(), currentSeq = 37L, hasMore = false, horizon = "1300"),
            )
        assertEquals(emptySet(), settledOlder.refreshHeldRowsConversationIds)
        assertEquals(Triple(server, true, null), host.settlements.last())

        // 4. Partial-fit (> 200 IDs on open): open is not covered -> refreshed in place; C/D keep marks.
        host.conversationsByServer[server] =
            listOf(
                SyncResumeHeldConversation(open, range("a", 1, 201), visible = true),
                SyncResumeHeldConversation(c, range("c", 1, 5), visible = false),
            )
        val cappedIds = coordinator.prepareResume(server, withHorizon = true)
        assertEquals(200, cappedIds.size)
        val settledPartial =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(
                    messages = emptyList(),
                    currentSeq = 37L,
                    hasMore = false,
                    horizon = "1400",
                    updated = emptyList(),
                ),
            )
        assertEquals(setOf(open), settledPartial.refreshHeldRowsConversationIds)
        assertEquals(Triple(server, true, emptySet()), host.settlements.last())
    }

    @Test
    fun noHorizonRefreshRunsOncePerSyncStartAndResetsOnServerSwitch() {
        val host =
            FakeRefreshHost(
                enabledByServer = mutableMapOf(server to true),
                conversationsByServer =
                    mutableMapOf(
                        server to listOf(SyncResumeHeldConversation(open, listOf(held("a", 9)), visible = true))
                    ),
                visibleByServer = mutableMapOf(server to setOf(open)),
            )
        val coordinator = SyncResumeRefreshCoordinator(host)

        // First no-horizon resume refreshes open once.
        assertTrue(coordinator.prepareResume(server, withHorizon = false).isEmpty())
        val first =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(messages = emptyList(), currentSeq = 37L, hasMore = false),
            )
        assertEquals(setOf(open), first.refreshHeldRowsConversationIds)

        // Second no-horizon resume in the same sync start (e.g. older server) does NOT refresh again.
        coordinator.clearPending(server) // disconnect keeps the once-per-sync-start latch
        assertTrue(coordinator.prepareResume(server, withHorizon = false).isEmpty())
        val second =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(messages = emptyList(), currentSeq = 37L, hasMore = false),
            )
        assertEquals(emptySet(), second.refreshHeldRowsConversationIds)

        // Server switch / reset forgets pending ask and resets the no-horizon latch.
        coordinator.prepareResume(server, withHorizon = false)
        coordinator.resetServer(server)
        assertEquals(listOf(server), host.clearedGapServers)
        val lateAfterReset =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(messages = emptyList(), currentSeq = 37L, hasMore = false),
            )
        assertEquals(emptySet(), lateAfterReset.refreshHeldRowsConversationIds, "late answer after reset refreshes nothing")

        // A brand-new sync start after reset gets its one no-horizon refresh again.
        coordinator.prepareResume(server, withHorizon = false)
        val freshStart =
            coordinator.settleResumeResponse(
                server,
                SyncResumeResponse(messages = emptyList(), currentSeq = 37L, hasMore = false),
            )
        assertEquals(setOf(open), freshStart.refreshHeldRowsConversationIds)
    }

    @Test
    fun domainEventOwnerDoesNotDeduplicateDistinctUpdatedOrUnavailableResumeResponses() {
        val host =
            FakeRefreshHost(
                enabledByServer = mutableMapOf(server to true),
                conversationsByServer =
                    mutableMapOf(
                        server to listOf(SyncResumeHeldConversation(open, listOf(held("a", 5)), visible = true))
                    ),
                visibleByServer = mutableMapOf(server to setOf(open)),
            )
        val coordinator = SyncResumeRefreshCoordinator(host)
        val owner = SharedRealtimeDomainEventOwner(syncResumeRefresh = coordinator)
        val delivered = mutableListOf<RealtimeEvent>()
        owner.registerActiveThreadSink { _, event -> delivered += event }

        coordinator.prepareResume(server, withHorizon = true)
        owner.accept(
            server,
            SyncResumeResponse(
                messages = emptyList(),
                currentSeq = 37L,
                hasMore = false,
                horizon = "1300",
                updated = emptyList(),
            ),
        )
        coordinator.prepareResume(server, withHorizon = true)
        owner.accept(
            server,
            SyncResumeResponse(
                messages = emptyList(),
                currentSeq = 37L,
                hasMore = false,
                horizon = "1400",
                updated = listOf(message(id = uuid("a", 5), seq = 5L, body = "edited").copy(channelId = ChannelId(open))),
            ),
        )
        coordinator.prepareResume(server, withHorizon = true)
        owner.accept(
            server,
            SyncResumeResponse(
                messages = emptyList(),
                currentSeq = 37L,
                hasMore = false,
                horizon = "1400",
                refreshUnavailable = true,
            ),
        )

        assertEquals(3, delivered.size, "distinct updated / refreshUnavailable responses must not be deduped")
        assertEquals(setOf(open), (delivered[2] as SyncResumeResponse).refreshHeldRowsConversationIds)
    }
}
