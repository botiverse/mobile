package build.raft.app.data

import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.network.sync.CanonicalActionCardResultV2
import build.raft.app.network.sync.CanonicalActionMetadataV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageFoldInput
import build.raft.app.network.sync.CanonicalMessageFoldKind
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2DecodeResult
import build.raft.app.network.sync.CanonicalMessageV2EnvelopeConversion
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2ProductionCanary
import build.raft.app.network.sync.CanonicalMessageV2ScopeContinuity
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.ProductionFace
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.canonicalActionMetadataKindOrNull
import build.raft.app.network.sync.decodeCanonicalMessageV2
import build.raft.app.network.sync.decodeCanonicalMessageWire
import build.raft.app.network.sync.encodeCanonicalMessageV2
import build.raft.app.network.sync.toCanonicalMessageV2Conversion
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.showsFeedbackTicket
import build.raft.app.thread.threadActionCard
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task #43: a done action card keeps its result on the canonical V2 path.
 *
 * Before it, the V2 producer refused the whole card when its root, action or result had a key outside one
 * flat list (result: kind, id, name, channelId, channelName, addedHumanIds, addedAgentIds). A done feedback
 * card (`feedback:submit`: action feedbackType / message, result ticketId / reference / source) and a done
 * app card (result clientId, ...) were refused, so the REST page holding them was refused whole
 * (`canonical_v2_snapshot_not_full_v6`) and a realtime frame for them marked the window discontinuous: the
 * offline / cold-open copy of the channel stopped before the card, and the card was not there.
 *
 * Shapes: botiverse/slock staging 7cd67301 — `packages/shared/src/actionCards.ts` (`ActionCardMetadata`,
 * `ActionCardResult`, the action schemas), `actionCardsService.ts` result builders, and
 * `routes/productFeedback.ts` (`markFeedbackCardSubmitted`).
 */
class CanonicalMessageV2ActionCardResultTest {
    @Test
    fun aPageWithDoneFeedbackAppAndChannelCardsIsWrittenWithTheirResults() = runTest {
        val page = Json.parseToJsonElement(
            "[" + listOf(
                node("m1", 1, null),
                node("m2", 2, doneFeedbackCard),
                node("m3", 3, doneAppRegistrationCard),
                node("m4", 4, doneChannelCreateCard),
                node("m5", 5, doneOwnerRecoveryCard),
                node("m6", 6, doneAgentLoginCard),
            ).joinToString(",") + "]",
        ) as kotlinx.serialization.json.JsonArray
        val conversion = CanonicalMessageV2RestSnapshotFetcher(RecordingNetworkClient(canonicalV2TestPage())).convertPage(
            partition = partition,
            scopeId = "channel-1",
            channelType = "channel",
            rawMessages = page,
        )
        // The disappearance: this page used to be Refused("canonical_v2_snapshot_not_full_v6").
        val envelopes = assertIs<CanonicalMessageV2PageConversion.Converted>(conversion, conversion.toString()).envelopes
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5", "m6"), envelopes.map { it.fact.id })

        val feedback = envelopes.card("m2")
        assertEquals("executed", feedback.state)
        assertEquals("user-1", feedback.executedByUserId)
        assertEquals(
            CanonicalActionCardResultV2(kind = "product-feedback", ticketId = TICKET, reference = "FB-9", source = "android"),
            feedback.result,
        )
        assertEquals("feedback:submit", feedback.action.type)
        assertNotNull(feedback.presentation, "the server presentation renders the card")

        assertEquals(
            CanonicalActionCardResultV2(
                kind = "integration-app-registration",
                mode = "register",
                clientId = CLIENT_ID,
                clientKey = "acme-crm",
                clientName = "Acme CRM",
                returnUrl = "https://acme.example/callback",
                homepageUrl = null,
                agentManifestUrl = null,
                setupUrl = "https://acme.example/setup",
                setupDescription = "Connect your Acme workspace",
                scopes = listOf("messages:read", "channels:read"),
                unsafeDemoUrlOverride = false,
            ),
            envelopes.card("m3").result,
        )
        assertEquals(CanonicalActionCardResultV2(kind = "channel", id = CHANNEL_ID, name = "launch"), envelopes.card("m4").result)
        assertEquals(
            CanonicalActionCardResultV2(
                kind = "integration-app-owner-recovery",
                clientId = CLIENT_ID,
                clientKey = "acme-crm",
                clientName = "Acme CRM",
                ownerAgentId = AGENT_ID,
                ownerAgentName = "Friday",
            ),
            envelopes.card("m5").result,
        )
        assertEquals(
            CanonicalActionCardResultV2(
                kind = "agent-integration-login",
                requestId = REQUEST_ID,
                agentId = AGENT_ID,
                agentName = "Friday",
                clientId = CLIENT_ID,
                clientKey = "acme-crm",
                clientName = "Acme CRM",
                scopes = listOf("messages:read"),
                grantId = null,
            ),
            envelopes.card("m6").result,
        )

        // Every fact is valid on disk and round-trips byte for byte.
        envelopes.forEach { envelope ->
            val bytes = encodeCanonicalMessageV2(envelope, partition.serverId)
            val decoded = assertIs<CanonicalMessageV2DecodeResult.Accepted>(decodeCanonicalMessageV2(bytes, partition.serverId), bytes)
            assertEquals(envelope, decoded.envelope)
            assertEquals(bytes, encodeCanonicalMessageV2(decoded.envelope, partition.serverId))
        }
    }

    @Test
    fun theStoredCardsRenderTheirResultLikeRest() = runTest {
        val feedback = convert(doneFeedbackCard)
        val feedbackItem = assertNotNull(feedback.toThreadMessageItem(currentUserId = "user-1"))
        assertEquals("action-card", feedbackItem.metadata["actionCard.kind"])
        assertEquals("executed", feedbackItem.metadata["actionCard.state"])
        assertEquals("product-feedback", feedbackItem.metadata["actionCard.resultKind"])
        assertEquals("Ada", feedbackItem.metadata["actionCard.executedByUserName"])

        val app = assertNotNull(convert(doneAppRegistrationCard).toThreadMessageItem(currentUserId = null))
        assertEquals("integration-app-registration", app.metadata["actionCard.resultKind"])
        assertEquals(CLIENT_ID, app.metadata["actionCard.resultId"], "REST reads the result's clientId as its id")
        assertEquals("Acme CRM", app.metadata["actionCard.resultName"])

        val owner = assertNotNull(convert(doneOwnerRecoveryCard).toThreadMessageItem(currentUserId = null))
        assertEquals(CLIENT_ID, owner.metadata["actionCard.resultId"])
        assertEquals("Acme CRM", owner.metadata["actionCard.resultName"])

        val channel = assertNotNull(convert(doneChannelCreateCard).toThreadMessageItem(currentUserId = null))
        assertEquals("channel", channel.metadata["actionCard.resultKind"])
        assertEquals(CHANNEL_ID, channel.metadata["actionCard.resultId"])
        assertEquals("launch", channel.metadata["actionCard.resultName"])
    }

    @Test
    fun aDoneFeedbackCardReadFromV2ShowsViewInSettingsToItsSenderOnTheSameApp() = runTest {
        // S0.3: the cold-open / offline frame, before any REST page; the card as the server builds it
        // (vector result_open_feedback_ticket's result tree: the summary and "View in Settings").
        val stored = assertIs<CanonicalMessageV2DecodeResult.Accepted>(
            decodeCanonicalMessageV2(encodeCanonicalMessageV2(convert(doneFeedbackCardWithSpec), partition.serverId), partition.serverId),
        ).envelope
        val card = assertNotNull(assertNotNull(stored.toThreadMessageItem(currentUserId = "user-1")).threadActionCard())
        assertEquals(Triple("user-1", TICKET, "android"), Triple(card.executedByUserId, card.resultTicketId, card.resultSource))

        assertTrue(card.showsFeedbackTicket(viewerUserId = "user-1", clientOs = "android"))
        val shown = assertNotNull(
            card.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES, feedbackTicketVisible = true),
        )
        assertEquals(
            ActionCardSpecAction.Open(ActionCardSpecIntent.FeedbackTicket),
            (shown.result?.element("openTicket") as ActionCardSpecButton).action,
        )
        // Another viewer, or the iOS app (the ticket was filed into Android's): the summary alone.
        assertFalse(card.showsFeedbackTicket(viewerUserId = "user-2", clientOs = "android"))
        assertFalse(card.showsFeedbackTicket(viewerUserId = "user-1", clientOs = "ios"))
        val hidden = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, feedbackTicketVisible = false))
        assertNull(hidden.result?.element("openTicket"))
    }

    @Test
    fun aRealtimeDoneFrameConvertsInsteadOfBreakingTheWindow() = runTest {
        // message:updated when the card turns done (the canary's update path, allowPartial = true).
        val conversion = foldInput(doneFeedbackCard, ProductionFace.EnrichedUpdated, CanonicalMessageFoldKind.Updated)
            .toCanonicalMessageV2Conversion(partition, replyCount = 0, allowPartial = true)
        assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(conversion, conversion.toString())
    }

    @Test
    fun opaqueStoragePreservesExtraResultKeysAndRenderDegradesBadFieldTypesGracefully() = runTest {
        // Under schema v7, storage keeps actionMetadata as opaque JSON without kind allowlists;
        // render-time decoding (`WireActionCardMetadataSerializer`) drops incompatible field types
        // and unknown result kinds cleanly without dropping the card or message row.
        val channel = convert(
            doneChannelCreateCard.withResult(
                """{"kind":"channel","id":"$CHANNEL_ID","name":"launch","ticketId":"t","clientId":"c","somethingNew":1}""",
            ),
        )
        val channelItem = assertNotNull(channel.toThreadMessageItem(currentUserId = null))
        assertEquals("channel", channelItem.metadata["actionCard.resultKind"])
        assertEquals(CHANNEL_ID, channelItem.metadata["actionCard.resultId"])
        assertEquals("launch", channelItem.metadata["actionCard.resultName"])

        val typed = convert(
            doneAppRegistrationCard.withResult(
                """{"kind":"integration-app-registration","clientId":7,"clientName":"Acme CRM","scopes":"all","unsafeDemoUrlOverride":"yes"}""",
            ),
        )
        val typedItem = assertNotNull(typed.toThreadMessageItem(currentUserId = null))
        assertEquals("integration-app-registration", typedItem.metadata["actionCard.resultKind"])
        assertEquals("Acme CRM", typedItem.metadata["actionCard.resultName"])

        val future = convert(doneChannelCreateCard.withResult("""{"kind":"future-kind","id":"x","name":"y"}"""))
        val futureItem = assertNotNull(future.toThreadMessageItem(currentUserId = null))
        assertEquals("future-kind", futureItem.metadata["actionCard.resultKind"])

        val kindless = convert(doneFeedbackCard.withResult("""{"ticketId":"$TICKET"}"""))
        val kindlessItem = assertNotNull(kindless.toThreadMessageItem(currentUserId = null))
        assertEquals("executed", kindlessItem.metadata["actionCard.state"])
        assertNull(kindlessItem.metadata["actionCard.resultKind"])
    }

    @Test
    fun schemaV7DiskRejectsMissingOrBlankActionMetadataKindAndNonObjects() = runTest {
        val channel = convert(doneChannelCreateCard)
        val bytes = encodeCanonicalMessageV2(channel, partition.serverId)
        assertTrue(""""schemaVersion":7""" in bytes, bytes)
        assertTrue(""""kind":"action-card"""" in bytes, bytes)
        listOf(
            bytes.replace(""""kind":"action-card",""", ""),
            bytes.replace(""""kind":"action-card"""", """"kind":"  """"),
            bytes.replace(""""kind":"action-card"""", """"kind":123"""),
        ).forEach { tampered ->
            assertIs<CanonicalMessageV2DecodeResult.Rejected>(decodeCanonicalMessageV2(tampered, partition.serverId), tampered)
        }
    }

    private fun convert(actionMetadata: String): CanonicalMessageEnvelopeV2 {
        val conversion = foldInput(actionMetadata, ProductionFace.EnrichedUpdated, CanonicalMessageFoldKind.Updated)
            .toCanonicalMessageV2Conversion(partition, replyCount = 0)
        return assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(conversion, conversion.toString()).envelope
    }

    private fun foldInput(actionMetadata: String, face: ProductionFace, kind: CanonicalMessageFoldKind): CanonicalMessageFoldInput {
        val wire = Json.parseToJsonElement(node("m1", 1, actionMetadata, context = true)).jsonObject
        val carry = assertNotNull(decodeCanonicalMessageWire(wire, face))
        return CanonicalMessageFoldInput(kind, carry.row, MessageAggregateField.entries.toList())
    }

    /**
     * AppFather 11-05: every forward the server writes carries keys the V2 fact does not (root
     * `forwardedBy` / `forwardedAt` / `destinationTargetId`; per item `sourceIsThreadParent`,
     * `sourceMessageSeq`, `attachmentPolicy` and the source ids; attachment `id` / size / dimensions).
     * The exact-key check refused every forwarded message; now they are dropped and the bundle is kept.
     */
    @Test
    fun aForwardWithTheServersExtraKeysIsWrittenWithItsItems() = runTest {
        val page = Json.parseToJsonElement("[" + node("m1", 1, serverForward) + "]") as kotlinx.serialization.json.JsonArray
        val conversion = CanonicalMessageV2RestSnapshotFetcher(RecordingNetworkClient(canonicalV2TestPage())).convertPage(
            partition = partition,
            scopeId = "channel-1",
            channelType = "channel",
            rawMessages = page,
        )
        val envelope = assertIs<CanonicalMessageV2PageConversion.Converted>(conversion, conversion.toString()).envelopes.single()
        val bundle = assertIs<CanonicalActionMetadataV2.ForwardedBundle>(
            lenientCardJson.decodeFromJsonElement(CanonicalActionMetadataV2.serializer(), assertNotNull(envelope.fact.actionMetadata)),
        )
        val item = bundle.items.single()
        assertEquals("Ship it", item.content)
        assertEquals("Ada", item.author?.name)
        assertEquals("general", item.target?.label)
        assertEquals(listOf("notes.md"), item.attachments.map { it.filename })
    }

    @Test
    fun schemaV7PersistsEveryActionMetadataKindOpaquelyWithoutHolesAndFallsBackUnknownKinds() = runTest {
        val page = Json.parseToJsonElement(
            "[" + listOf(
                node("m1", 1, null),
                node("m2", 2, """{"kind":"message-card","revision":1,"card":{"version":1,"root":"r","elements":{"r":{"type":"Text","props":{"text":"hello"}}}}}"""),
                node("m3", 3, """{"kind":"task-assignment","taskNumber":7,"title":"Ship it","actor":{"type":"agent","id":"a1"},"assignee":{"type":"agent","id":"a2"}}"""),
                node("m4", 4, """{"kind":"task-status","version":1,"taskNumber":7,"status":"done","actor":{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"},"title":"Ship"}"""),
                node("m5", 5, """{"kind":"system-notice","version":1,"lines":[{"key":"systemNotice.test.plain","text":{"en":"Channel updated"}}]}"""),
                node("m6", 6, """{"kind":"future-unknown-kind","version":1,"payload":{"a":1}}"""),
                node("m7", 7, """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"}}"""),
                node("m8", 8, """{"kind":"channel-rename","version":1,"actor":{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"},"oldName":"old-room","newName":"new-room"}"""),
                node("m9", 9, """{"kind":"task-created-from-message","version":1,"actor":{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"},"channelName":"proj-mobile","tasks":[{"taskNumber":7,"title":"Ship"}]}"""),
                node("m10", 10, """{"kind":"worker-ended","version":1,"event":"ended","worker":"w3","parent":{"kind":"agent","id":"$AGENT_ID","fallback":"Reef"},"reason":"done","durationMs":180000,"note":"All checks pass","handedBack":1}"""),
            ).joinToString(",") + "]",
        ) as JsonArray
        val rows = CanonicalMessageV2RestSnapshotFetcher(RecordingNetworkClient(canonicalV2TestPage())).convertPageRows(
            partition = partition,
            scopeId = "channel-1",
            channelType = "channel",
            rawMessages = page,
        )

        // Zero holes: every row converts without landing in rejectedSeqs.
        assertTrue(rows.rejectedSeqs.isEmpty(), "expected zero rejected seqs, got ${rows.rejectedSeqs}")
        assertEquals(0, rows.rejectedWithoutSeq)
        assertNull(rows.firstRefusal)
        assertEquals(listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8", "m9", "m10"), rows.envelopes.map { it.fact.id })
        assertEquals(
            listOf(null, "message-card", "task-assignment", "task-status", "system-notice", "future-unknown-kind", "channel-membership", "channel-rename", "task-created-from-message", "worker-ended"),
            rows.envelopes.map { it.fact.actionMetadata?.canonicalActionMetadataKindOrNull() },
        )

        // Every row round-trips strictly through the v7 codec; known kinds project their metadata
        // and unknown kinds fall back cleanly to `message.content`.
        rows.envelopes.forEach { envelope ->
            val bytes = encodeCanonicalMessageV2(envelope, partition.serverId)
            val decoded = assertIs<CanonicalMessageV2DecodeResult.Accepted>(decodeCanonicalMessageV2(bytes, partition.serverId), bytes)
            assertEquals(envelope, decoded.envelope)
            val projected = assertNotNull(decoded.envelope.toThreadMessageItem(currentUserId = "user-1"))
            assertEquals("card ${envelope.fact.id}", projected.body)
            when (envelope.fact.id) {
                "m1", "m6" -> assertTrue(projected.metadata.isEmpty(), "expected fallback text for ${envelope.fact.id}")
                "m2" -> assertNotNull(projected.metadata["messageCard.card"])
                "m3" -> assertEquals("Ship it", assertNotNull(taskAssignmentNoticeOf(projected.metadata)).title)
                "m4" -> assertNotNull(taskStatusNoticeOf(projected.metadata))
                "m5" -> assertNotNull(systemNoticeOf(projected.metadata))
                "m7" -> assertNotNull(channelMembershipNoticeOf(projected.metadata))
                "m8" -> assertNotNull(channelRenameNoticeOf(projected.metadata))
                "m9" -> {
                    val created = assertNotNull(taskCreatedFromMessageNoticeOf(projected.metadata))
                    assertEquals("proj-mobile", created.channelName)
                    assertEquals(listOf(TaskCreatedFromMessageNoticeItem(7L, "Ship")), created.tasks)
                }
                "m10" -> {
                    val ended = assertIs<WorkerEndedNotice.Ended>(assertNotNull(workerEndedNoticeOf(projected.metadata)))
                    assertEquals("w3", ended.worker)
                    assertEquals("All checks pass", ended.note)
                    assertEquals(1L, ended.handedBack)
                }
            }
        }
    }

    @Test
    fun enterPageWithUnknownActionMetadataKindCommitsAtHeadAndRetainsOpaquePayload() = runTest {
        val pageJson =
            """{"messages":[""" +
                listOf(
                    node("m1", 1, null),
                    node("m2", 2, """{"kind":"message-card","revision":1,"card":{"version":1,"root":"r","elements":{}}}"""),
                    node("m3", 3, """{"kind":"future-unknown-kind","version":2}"""),
                ).joinToString(",") +
                """],"hasMore":false}"""
        val network = RecordingNetworkClient(pageJson)
        val store = RecordingStore()
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val canary = CanonicalMessageV2ProductionCanary(generationEngine = engine)
        canary.noteTransportEpoch(partition, 1L)
        canary.noteRoomsJoined(partition, 1L)
        val logs = mutableListOf<String>()
        val loader = CanonicalMessageV2EnteredScopeLoader(
            canary = canary,
            generationEngine = engine,
            fetcher = CanonicalMessageV2RestSnapshotFetcher(network, logs::add),
            logger = logs::add,
        )

        val ticket = assertNotNull(loader.beginEnter(partition, "channel-1", replyParent = null))
        val enteredPage = assertNotNull(enteredPageFromBody("channel-1", pageJson))
        loader.persistEnteredPage(ticket, enteredPage) { true }

        val scope = SyncScopeKey(partition, "channel-1", "channel")
        assertEquals(CanonicalMessageV2ScopeContinuity.Continuous, canary.continuityOf(scope))
        val committed = store.snapshots.single().envelopes
        assertEquals(listOf("m1", "m2", "m3"), committed.map { it.fact.id })
        assertEquals("message-card", committed[1].fact.actionMetadata?.canonicalActionMetadataKindOrNull())
        assertEquals("future-unknown-kind", committed[2].fact.actionMetadata?.canonicalActionMetadataKindOrNull())
        val fallbackItem = assertNotNull(committed[2].toThreadMessageItem(currentUserId = "user-1"))
        assertTrue(fallbackItem.metadata.isEmpty())
        assertEquals("card m3", fallbackItem.body)
    }

    @Test
    fun kindlessOrNonObjectActionMetadataStillFailsWriteGate() = runTest {
        val malformed = listOf(
            """{}""",
            """{"kind":"   "}""",
            """{"kind":42}""",
            """"not-an-object"""",
        )
        malformed.forEach { bad ->
            val conversion = foldInput(bad, ProductionFace.EnrichedUpdated, CanonicalMessageFoldKind.Updated)
                .toCanonicalMessageV2Conversion(partition, replyCount = 0)
            val refused = assertIs<CanonicalMessageV2EnvelopeConversion.NotFull>(conversion, "expected NotFull for $bad")
            assertEquals("invalid=actionMetadata", refused.detail)
        }
    }

    @Test
    fun realtimeFrameWithUnknownActionMetadataKindPersistsOpaquelyWithoutBreakingContinuity() = runTest {
        val conversion = foldInput(
            """{"kind":"future-widget","version":1}""",
            ProductionFace.EnrichedUpdated,
            CanonicalMessageFoldKind.Updated,
        ).toCanonicalMessageV2Conversion(partition, replyCount = 0, allowPartial = true)
        val converted = assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(conversion, conversion.toString())
        assertEquals("future-widget", converted.envelope.fact.actionMetadata?.canonicalActionMetadataKindOrNull())
        val item = assertNotNull(converted.envelope.toThreadMessageItem(currentUserId = "user-1"))
        assertTrue(item.metadata.isEmpty())
        assertEquals("card m1", item.body)
    }

    private val lenientCardJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun List<CanonicalMessageEnvelopeV2>.card(id: String) = single { it.fact.id == id }.card()

    private fun CanonicalMessageEnvelopeV2.card(): CanonicalActionMetadataV2.ActionCard =
        assertIs<CanonicalActionMetadataV2.ActionCard>(
            lenientCardJson.decodeFromJsonElement(CanonicalActionMetadataV2.serializer(), assertNotNull(fact.actionMetadata)),
        )

    private fun String.withResult(result: String): String {
        val card = Json.parseToJsonElement(this).jsonObject
        return JsonObject(card + ("result" to Json.parseToJsonElement(result))).toString()
    }

    /** One messages-page node in the server shape; [context] adds the realtime `conversationContext`. */
    private fun node(id: String, seq: Long, actionMetadata: String?, context: Boolean = false): String =
        """{"id":"$id","seq":$seq,"channelId":"channel-1","senderType":"agent","senderId":"$AGENT_ID",""" +
            """"content":"card $id","messageType":"chat","randomId":null,"threadId":null,""" +
            """"createdAt":"2026-10-26T08:00:${seq.toString().padStart(2, '0')}.000Z","senderName":"Friday","senderDescription":null,""" +
            """"senderMembershipStatus":null,"mentions":[],"attachments":[],"reactions":[],"commentRef":null,""" +
            """"actionMetadata":${actionMetadata ?: "null"}""" +
            (if (context) ""","conversationContext":{"channelType":"channel"}""" else "") + "}"

    private val partition = canonicalV2TestGrant().durablePartition(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)

    private companion object {
        const val TICKET = "6f1c2a52-8a1e-4c55-9f0e-2b7a43c1d001"
        const val CLIENT_ID = "0b6f4f0e-1d2c-4b3a-8e9f-7a6b5c4d3e21"
        const val AGENT_ID = "9d8c7b6a-5f4e-4d3c-8b2a-1f0e9d8c7b6a"
        const val CHANNEL_ID = "3c2b1a09-8f7e-4d6c-9b5a-4e3d2c1b0a99"
        const val REQUEST_ID = "7e6d5c4b-3a29-4f18-8e07-d6c5b4a39281"

        /** A forward as the server writes it today (slock staging, AppFather 11-05), every extra key included. */
        val serverForward =
            """{"kind":"forwarded-bundle","version":1,"forwardedBy":"user-1","forwardedAt":"2026-10-26T08:00:00.000Z",""" +
                """"destinationTargetId":"channel-1","forwardedItems":[{"index":0,"sourceMessageId":"src-1",""" +
                """"sourceIsThreadParent":false,"sourceMessageSeq":42,"attachmentPolicy":"snapshot",""" +
                """"sourceServerId":"server-a","sourceTargetId":"channel-9","sourceThreadId":null,"parentChannelId":null,""" +
                """"sourceTaskId":null,"sourceTaskNumber":null,"sourceTaskTitle":null,""" +
                """"sourceAuthorSnapshot":{"type":"user","id":"user-2","name":"Ada","uniqueName":"ada"},""" +
                """"sourceCreatedAt":"2026-10-25T08:00:00.000Z",""" +
                """"sourceTargetSnapshot":{"id":"channel-9","type":"channel","label":"general","labelVisibility":"visible"},""" +
                """"contentSnapshot":"Ship it","provenanceState":"verified",""" +
                """"attachmentSnapshots":[{"id":"att-1","filename":"notes.md","mimeType":"text/markdown","sizeBytes":12,"width":null,"height":null}]}]}"""

        /** The executed-card root every server path writes (`commitActionCardResult`). */
        fun done(action: String, result: String) =
            """{"kind":"action-card","sourceServerId":"server-a","targetServerName":"Raft HQ","action":$action,""" +
                """"presentation":{"title":"Done","confirmLabel":"Run","genericApprovalAllowed":false},""" +
                """"state":"executed","executedAt":"2026-10-26T08:01:00.000Z","executedByUserId":"user-1",""" +
                """"executedByUserName":"Ada","result":$result,"confirmationVersion":2}"""

        /** `feedback:submit`, completed by `markFeedbackCardSubmitted` from the Hands receipt. */
        val doneFeedbackCard = done(
            """{"type":"feedback:submit","feedbackType":"problem","message":"Search misses old threads","draftHint":"Edit before sending"}""",
            """{"kind":"product-feedback","ticketId":"$TICKET","reference":"FB-9","source":"android"}""",
        )

        /**
         * [doneFeedbackCard] with its `presentation.card` (S0.3 builder output, as the v4 vector's
         * `result_open_feedback_ticket`): no ticket id in the card; the result says it.
         */
        val doneFeedbackCardWithSpec = doneFeedbackCard.replace(
            """"genericApprovalAllowed":false}""",
            """"genericApprovalAllowed":false,"card":{"catalog":"action-card.v1","title":{"key":"actionCard.test.title","text":{"en":"Test card"}},""" +
                """"spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":["t"]},"t":{"type":"Text","props":{"text":"x"}}}},""" +
                """"result":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":["summary","openTicket"]},""" +
                """"summary":{"type":"Text","props":{"text":{"key":"actionCard.test.sent","text":{"en":"Sent to the Raft team."}}}},""" +
                """"openTicket":{"type":"Button","props":{"label":{"key":"actionCard.test.viewTicket","text":{"en":"View in Settings"}},""" +
                """"action":{"kind":"open","intent":"feedback_ticket"}}}}}}}""",
        )

        /** `integration:register_app` (`actionCardsService` register branch). */
        val doneAppRegistrationCard = done(
            """{"type":"integration:register_app","name":"Acme CRM","clientKey":"acme-crm","returnUrl":"https://acme.example/callback",""" +
                """"setupUrl":"https://acme.example/setup","setupDescription":"Connect your Acme workspace","scopes":["messages:read","channels:read"]}""",
            """{"kind":"integration-app-registration","mode":"register","clientId":"$CLIENT_ID","clientKey":"acme-crm",""" +
                """"clientName":"Acme CRM","returnUrl":"https://acme.example/callback","homepageUrl":null,"agentManifestUrl":null,""" +
                """"setupUrl":"https://acme.example/setup","setupDescription":"Connect your Acme workspace",""" +
                """"scopes":["messages:read","channels:read"],"unsafeDemoUrlOverride":false}""",
        )

        /** `channel:create` (`{ kind: "channel", id, name }`). */
        val doneChannelCreateCard = done(
            """{"type":"channel:create","name":"launch","visibility":"public","humans":[],"agents":[]}""",
            """{"kind":"channel","id":"$CHANNEL_ID","name":"launch"}""",
        )

        /** `integration:recover_app_owner` (action `targetAgent`; result `ownerAgentId`). */
        val doneOwnerRecoveryCard = done(
            """{"type":"integration:recover_app_owner","clientKey":"acme-crm","targetAgent":"@friday"}""",
            """{"kind":"integration-app-owner-recovery","clientId":"$CLIENT_ID","clientKey":"acme-crm","clientName":"Acme CRM",""" +
                """"ownerAgentId":"$AGENT_ID","ownerAgentName":"Friday"}""",
        )

        /** `integration:approve_agent_login`. */
        val doneAgentLoginCard = done(
            """{"type":"integration:approve_agent_login","requestId":"$REQUEST_ID","agentId":"$AGENT_ID","agentName":"Friday",""" +
                """"clientId":"$CLIENT_ID","clientKey":"acme-crm","clientName":"Acme CRM","scopes":["messages:read"]}""",
            """{"kind":"agent-integration-login","requestId":"$REQUEST_ID","agentId":"$AGENT_ID","agentName":"Friday",""" +
                """"clientId":"$CLIENT_ID","clientKey":"acme-crm","clientName":"Acme CRM","scopes":["messages:read"],"grantId":null}""",
        )
    }
}
