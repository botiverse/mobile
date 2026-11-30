package build.raft.app

import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.InboxItem
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.isRegressingActionCardState
import build.raft.app.data.isTerminalState
import build.raft.app.data.parseSharedChannelMessages
import build.raft.app.data.readMessageCardFromMetadata
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActivityOpenSeedSource
import build.raft.app.thread.actionCardFrameButtonState
import build.raft.app.thread.actionCardSpecStatus
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.mergeRealtimeUpdate
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.app.thread.threadActivityOpenSeedMessages
import build.raft.app.thread.withActivityOpenSeed
import build.raft.app.thread.withActivitySeedBodiesFrom
import build.raft.app.thread.withLocalFullMessages
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end forward-compatibility contract tests (`dm:@artin:#181`) ensuring future server-defined
 * cards (`action-card.v1` and `message-card`) render, act, degrade, and fold without requiring
 * per-type mobile UI rewrites or dropping messages when wire schemas evolve.
 */
class ActionCardProtocolForwardCompatTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun futureCardSpecJson(
        includeUnknownIntent: Boolean = false,
        includeUnknownFieldForm: Boolean = false,
        includeResult: Boolean = false,
    ): String {
        val unknownIntentBtn =
            if (includeUnknownIntent) {
                ""","futureBtn":{"type":"Button","props":{"label":{"key":"actionCard.future.open","text":{"en":"Open Future"}},"emphasis":"secondary","action":{"kind":"open","intent":"future_native_screen_v9"}}}"""
            } else {
                ""
            }
        val extraForm =
            if (includeUnknownFieldForm) {
                """
                ,"futureForm":{
                  "title":{"key":"actionCard.future.f","text":{"en":"Future form"}},
                  "submitLabel":{"key":"actionCard.future.s","text":{"en":"Save"}},
                  "fields":[
                    {"type":"DateRangePicker","name":"window","label":{"key":"actionCard.future.w","text":{"en":"Window"}}}
                  ]
                }
                """.trimIndent()
            } else {
                ""
            }
        val extraFormBtn =
            if (includeUnknownFieldForm) {
                ""","futureFormBtn":{"type":"Button","props":{"label":{"key":"actionCard.future.fbtn","text":{"en":"Pick Dates"}},"emphasis":"secondary","action":{"kind":"open_form","form":"futureForm"}}}"""
            } else {
                ""
            }
        val children =
            buildList {
                add("\"summary\"")
                add("\"approve\"")
                if (includeUnknownIntent) add("\"futureBtn\"")
                if (includeUnknownFieldForm) add("\"futureFormBtn\"")
            }.joinToString(",")
        val resultPart =
            if (includeResult) {
                ""","result":{"root":"res","elements":{"res":{"type":"Text","props":{"text":{"key":"actionCard.future.done","text":{"en":"Rolled out to prod","zh-cn":"已发布到生产"}}}}}}"""
            } else {
                ""
            }
        return """
        {
          "catalog":"action-card.v1",
          "icon":"future_unknown_icon_v99",
          "title":{"key":"actionCard.future.title","text":{"en":"Approve future rollout","zh-cn":"审批未来发布"}},
          "futureEnvelopeFlag":true,
          "spec":{
            "root":"root",
            "elements":{
              "root":{"type":"Stack","props":{"gap":"sm","futureStackProp":123},"children":[$children]},
              "summary":{"type":"Field","props":{"label":{"key":"actionCard.future.env","text":{"en":"Target"}},"value":"production","futureFieldProp":"ok"}},
              "approve":{"type":"Button","props":{"label":{"key":"actionCard.future.go","text":{"en":"Approve"}},"emphasis":"primary","action":{"kind":"open_form","form":"decide"}}}
              $unknownIntentBtn
              $extraFormBtn
            }
          },
          "forms":{
            "decide":{
              "title":{"key":"actionCard.future.decide","text":{"en":"Confirm rollout"}},
              "submitLabel":{"key":"actionCard.future.submit","text":{"en":"Submit"}},
              "fields":[
                {"type":"Choice","name":"decision","label":{"key":"actionCard.future.decision","text":{"en":"Decision"}},"multiple":false,"options":[
                  {"value":"approve","label":{"key":"actionCard.future.yes","text":{"en":"Approve"}}},
                  {"value":"decline","label":{"key":"actionCard.future.no","text":{"en":"Decline"}}}
                ]},
                {"type":"TextArea","name":"note","label":{"key":"actionCard.future.note","text":{"en":"Note"}},"maxLength":500}
              ]
            }
            $extraForm
          }
          $resultPart
        }
        """.trimIndent()
    }

    @Test
    fun futureCardTypeWithCollidingActionResultAndPresentationFieldShapesSurvivesMessageParseAndRendersSpec() {
        val pageJson =
            """
            {
              "messages":[
                {
                  "id":"m-future-1",
                  "seq":42,
                  "channelId":"ch-1",
                  "senderType":"agent",
                  "senderId":"agent-1",
                  "senderName":"DeployBot",
                  "content":"Approve future rollout (fallback text)",
                  "messageType":"chat",
                  "createdAt":"2026-11-30T06:00:00.000Z",
                  "actionMetadata":{
                    "kind":"action-card",
                    "version":2,
                    "state":"prepared",
                    "futureTopLevel":{"nested":true},
                    "action":{
                      "type":"future:deploy_release",
                      "channel":{"id":"ch-1","name":"ops"},
                      "agents":[{"id":"a-1","name":"DeployBot"}],
                      "humans":{"count":3},
                      "model":{"provider":"openai","id":"gpt-9"},
                      "scopes":{"read":true,"write":false},
                      "name":12345,
                      "installScopes":"not-a-list"
                    },
                    "result":{
                      "kind":"future-deployment",
                      "id":99999,
                      "name":{"en":"prod"},
                      "addresses":["ops@example.com"],
                      "outcome":"pending"
                    },
                    "presentation":{
                      "title":"Approve future rollout",
                      "displayItems":"unexpected-shape",
                      "card":${futureCardSpecJson(includeUnknownIntent = true)}
                    }
                  }
                }
              ]
            }
            """.trimIndent()

        val payload = parseSharedChannelMessages(pageJson, ThreadId("ch-1"))
        assertFalse(payload.decodeFailed)
        assertEquals(1, payload.messages.size, "message must never be dropped on colliding future field types")

        val card = assertNotNull(actionCardFromMessageMetadata(payload.messages.single().metadata))
        assertEquals("future:deploy_release", card.type)
        assertEquals(RaftActionCardStatus.Prepared, card.actionCardSpecStatus())

        val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        // Supported open_form button stays native (`Store`), unknown open intent degrades cleanly to `OpenInWeb`.
        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(card, spec, "approve"))
        val degradedBtn = assertIs<ActionCardSpecButton>(spec.spec.element("futureBtn"))
        assertEquals(ActionCardSpecAction.OpenInWeb, degradedBtn.action)
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(card, spec, "futureBtn"))
    }

    @Test
    fun futureFormWithUnknownFieldDegradesOnlyThatButtonToOpenInWeb() {
        val wireJson =
            """
            {
              "kind":"action-card",
              "state":"prepared",
              "action":{"type":"future:schedule_window"},
              "presentation":{"card":${futureCardSpecJson(includeUnknownFieldForm = true)}}
            }
            """.trimIndent()
        val card = assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), wireJson).toThreadActionCard())
        val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))

        // Standard Choice+TextArea form stays native; DateRangePicker form degrades only its own button.
        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(card, spec, "approve"))
        val unknownFormBtn = assertIs<ActionCardSpecButton>(spec.spec.element("futureFormBtn"))
        assertEquals(ActionCardSpecAction.OpenInWeb, unknownFormBtn.action)
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(card, spec, "futureFormBtn"))
    }

    @Test
    fun futureCardTypeHandlesDeclinedClosedWithdrawnAndUnknownStatesGenerically() {
        fun decodeCard(extra: String): build.raft.app.data.ThreadActionCard {
            val raw =
                """{"kind":"action-card","action":{"type":"future:custom_request"},"presentation":{"card":${futureCardSpecJson(includeResult = true)}},$extra}"""
            val decoded = assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), raw).toThreadActionCard())
            return assertNotNull(actionCardFromMessageMetadata(decoded.toMessageMetadata()))
        }

        val open = decodeCard(""""state":"prepared"""")

        // Served-as-expired declined card (RFC 085 §4.4 `ACTION_CARD_STATES_SERVED_AS.declined = "expired"`).
        val servedDeclined = decodeCard(""""state":"expired","result":{"kind":"prepared-request","outcome":"declined"}""")
        assertTrue(servedDeclined.isDeclined)
        assertFalse(servedDeclined.isExpired)
        assertTrue(servedDeclined.hasEnded)
        assertTrue(servedDeclined.isTerminalState)
        assertEquals(RaftActionCardStatus.Declined, servedDeclined.actionCardSpecStatus())
        assertTrue(isRegressingActionCardState(servedDeclined.toMessageMetadata(), open.toMessageMetadata()))

        // Direct `declined` state on a future card type.
        val directDeclined = decodeCard(""""state":"declined"""")
        assertTrue(directDeclined.isDeclined)
        assertTrue(directDeclined.isTerminalState)
        assertEquals(RaftActionCardStatus.Declined, directDeclined.actionCardSpecStatus())

        // Direct `withdrawn` state on a future card type.
        val withdrawn = decodeCard(""""state":"withdrawn"""")
        assertTrue(withdrawn.isWithdrawn)
        assertTrue(withdrawn.isTerminalState)
        assertEquals(RaftActionCardStatus.Withdrawn, withdrawn.actionCardSpecStatus())
        assertTrue(isRegressingActionCardState(withdrawn.toMessageMetadata(), open.toMessageMetadata()))

        // Served-as-expired closed card with `closedBy` on a future card type.
        val servedClosed = decodeCard(""""state":"expired","closedBy":{"userId":"u-1","handle":"artin"}""")
        assertTrue(servedClosed.isClosed)
        assertFalse(servedClosed.isExpired)
        assertTrue(servedClosed.isTerminalState)
        assertEquals(RaftActionCardStatus.Closed, servedClosed.actionCardSpecStatus())
        assertTrue(isRegressingActionCardState(servedClosed.toMessageMetadata(), open.toMessageMetadata()))

        // Completely unknown future state fails closed: folded, ended, view-only, changing button hidden.
        val unknownFuture = decodeCard(""""state":"superseded_v99"""")
        assertTrue(unknownFuture.isUnknownState)
        assertTrue(unknownFuture.hasEnded)
        assertEquals(RaftActionCardStatus.Ended, unknownFuture.actionCardSpecStatus())
        val spec = assertNotNull(unknownFuture.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        val approve = assertIs<ActionCardSpecButton>(spec.spec.element("approve"))
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.Declined), "approve", approve),
        )
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.Ended), "approve", approve),
        )
    }

    @Test
    fun messageCardAndUnknownFutureMetadataKindsNeverDropMessageRows() {
        val pageJson =
            """
            {
              "messages":[
                {
                  "id":"m-card-1",
                  "seq":10,
                  "channelId":"ch-1",
                  "senderType":"agent",
                  "senderId":"agent-1",
                  "senderName":"AppBot",
                  "content":"Fallback text for message card",
                  "messageType":"chat",
                  "createdAt":"2026-11-30T06:00:00.000Z",
                  "actionMetadata":{
                    "kind":"message-card",
                    "revision":1,
                    "updatedAt":"2026-11-30T06:00:00.000Z",
                    "state":{"unexpected":true},
                    "card":{
                      "version":1,
                      "root":"r",
                      "elements":{"r":{"type":"Text","props":{"text":"Hello from card"}}}
                    }
                  }
                },
                {
                  "id":"m-unknown-kind",
                  "seq":11,
                  "channelId":"ch-1",
                  "senderType":"system",
                  "senderId":"system",
                  "senderName":"System",
                  "content":"Future structured notice fallback text",
                  "messageType":"system",
                  "createdAt":"2026-11-30T06:01:00.000Z",
                  "actionMetadata":{
                    "kind":"future-notice-v2",
                    "version":"2.0",
                    "action":"not-an-object",
                    "result":["not","an","object"],
                    "presentation":123
                  }
                }
              ]
            }
            """.trimIndent()
        val payload = parseSharedChannelMessages(pageJson, ThreadId("ch-1"))
        assertFalse(payload.decodeFailed)
        assertEquals(2, payload.messages.size)
        assertNotNull(readMessageCardFromMetadata(payload.messages[0].metadata))
        assertEquals("Future structured notice fallback text", payload.messages[1].body)

        // Even a strict Json decoder (`ignoreUnknownKeys = false`) survives unknown future keys and wrong field shapes.
        val strictDecoded =
            Json { ignoreUnknownKeys = false }.decodeFromString(
                WireActionCardMetadata.serializer(),
                """{"kind":"future-notice-v2","version":"2.0","futureKey":{"a":1},"action":"bad","result":42,"presentation":true}""",
            )
        assertEquals("future-notice-v2", strictDecoded.kind)
    }

    @Test
    fun shortNonTruncatedActivitySeedForActionCardUpgradesImmediatelyFromLocalOrSupersededCanonicalCopy() {
        val inboxItem =
            InboxItem(
                key = "dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "AppFather",
                lastMessageId = MessageId("790ba727"),
                // Short (<140 chars) card fallback preview, exactly like `request:prepare` in `260986.jpg`.
                lastMessagePreview = "Request for @artin to confirm: agent:start",
                lastMessageAt = "2026-11-30T06:00:00Z",
                lastMessageSenderId = "agent-1",
                lastMessageSenderName = "AppFather",
                lastMessageSenderKind = MemberKind.Agent,
            )
        val route =
            RaftThreadScreenPayload(
                instanceId = "shared-shell-thread-dm-1",
                title = "AppFather",
                sourceThreadId = "dm-1",
                streamChannelId = "dm-1",
                channelKind = "dm",
                status = "loading",
            )
        val seeded =
            threadActivityOpenSeedMessages(
                ThreadActivityOpenSeedSource(ownerServerId = "srv-1", ownerUserId = "u-artin", items = listOf(inboxItem)),
                route.resolveThreadRouteIdentity(),
                serverId = "srv-1",
                principalId = "u-artin",
            ).single()
        assertFalse(seeded.activityPreviewTruncated, "42-char preview is not length-truncated")
        assertTrue(seeded.activityPreviewSeed, "must be flagged as an Activity preview stand-in")
        assertTrue(seeded.metadata.isEmpty())

        val cardMeta =
            json.decodeFromString(
                WireActionCardMetadata.serializer(),
                """{"kind":"action-card","state":"withdrawn","action":{"type":"request:prepare"},"presentation":{"card":${futureCardSpecJson()}}}""",
            ).toMessageItemMetadata()
        val canonicalCardMessage =
            RaftThreadMessageItem(
                id = "790ba727",
                authorId = "agent-1",
                authorName = "AppFather",
                authorKind = "agent",
                timestampLabel = "2026-11-30T06:00:00Z",
                seq = 100L,
                body = "Request for @artin to confirm: agent:start",
                metadata = cardMeta,
            )

        // 1. Hot memory / durable cache replaces the short stand-in with the real card message.
        val upgradedList = listOf(seeded).withLocalFullMessages(listOf(canonicalCardMessage))
        assertEquals(cardMeta, upgradedList.single().metadata)
        assertFalse(upgradedList.single().activityPreviewSeed)

        // 2. A superseded canonical network response immediately replaces the short Activity stand-in.
        val seededFrame = route.withActivityOpenSeed(listOf(seeded))
        val supersededCanonical = route.copy(status = "content", messages = listOf(canonicalCardMessage))
        val upgradedFrame = seededFrame.withActivitySeedBodiesFrom(supersededCanonical)
        assertEquals(cardMeta, upgradedFrame.messages.single().metadata)
        assertFalse(upgradedFrame.messages.single().activityPreviewSeed)

        // 3. A realtime update carrying card metadata clears the stand-in flag and attaches the card.
        val realtimeUpdated = seeded.mergeRealtimeUpdate(canonicalCardMessage)
        assertEquals(cardMeta, realtimeUpdated.metadata)
        assertFalse(realtimeUpdated.activityPreviewSeed)
    }
}
