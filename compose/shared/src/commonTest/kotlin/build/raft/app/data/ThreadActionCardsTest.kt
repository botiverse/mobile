package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

class ThreadActionCardsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Test
    fun registerAppCardKeepsSafeUnknownMetadataAcrossMessageProjection() {
        // Canonical action shape from packages/shared/src/actionCards.ts.
        // clientSecret is deliberately hostile/unknown: it must never survive
        // the wire -> domain -> message metadata projection.
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "state":"prepared",
                  "action":{
                    "type":"integration:register_app",
                    "name":"Build Monitor",
                    "description":"Shows CI status",
                    "homepageUrl":"https://build.example",
                    "returnUrl":"https://build.example/oauth/callback",
                    "agentManifestUrl":"https://build.example/.well-known/agent.json",
                    "scopes":["identity","profile"],
                    "unsafeDemoUrlOverride":false,
                    "clientSecret":"must-never-persist",
                    "advanced":{"mode":"safe","accessToken":"nested-must-never-persist"},
                    "draftHint":"Please review this app registration."
                  }
                }
                """.trimIndent()
            )

        val card = assertNotNull(wire.toThreadActionCard())
        val projected = actionCardFromMessageMetadata(card.toMessageMetadata())

        assertEquals("integration:register_app", projected?.type)
        assertEquals("Build Monitor", projected?.name)
        assertEquals(listOf("identity", "profile"), projected?.scopes)
        assertEquals(
            "https://build.example/oauth/callback",
            projected?.metadataItems?.firstOrNull { it.key == "returnUrl" }?.value
        )
        assertEquals(
            "identity, profile",
            projected?.metadataItems?.firstOrNull { it.key == "scopes" }?.value
        )
        val secretItem = projected?.metadataItems?.firstOrNull { it.key == "clientSecret" }
        assertEquals(true, secretItem?.redacted)
        assertEquals("Hidden", secretItem?.value)
        assertFalse(card.toMessageMetadata().values.any { it.contains("must-never-persist") })
        assertFalse(card.toMessageMetadata().values.any { it.contains("nested-must-never-persist") })
        assertTrue(card.isSupportedCommitAction())
        assertTrue(card.isGenericInlineCommitAction())
    }

    @Test
    fun conversionStateTargetServerAndConfirmationVersionSurviveTheMessageProjection() {
        // packages/shared/src/actionCards.ts ActionCardMetadata: `state` "frozen" /
        // "reconfirm_required", `targetServerName`, `confirmationVersion`.
        for ((state, frozen, reconfirm) in listOf(Triple("frozen", true, false), Triple("reconfirm_required", false, true))) {
            val wire =
                json.decodeFromString<WireActionCardMetadata>(
                    """
                    {
                      "kind":"action-card",
                      "sourceServerId":"server-a",
                      "targetServerName":"Raft HQ",
                      "state":"$state",
                      "confirmationVersion":4,
                      "action":{"type":"channel:create","name":"launch","visibility":"public"}
                    }
                    """.trimIndent()
                )
            val card = assertNotNull(wire.toThreadActionCard())
            val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
            for (it in listOf(card, projected)) {
                assertEquals(frozen, it.isFrozen)
                assertEquals(reconfirm, it.needsReconfirmation)
                assertFalse(it.isExecuted)
                assertEquals("Raft HQ", it.targetServerName)
                assertEquals(4, it.confirmationVersion)
                assertEquals("server-a", it.sourceServerId)
            }
        }
    }

    @Test
    fun futureServerCardUsesGenericApprovalWithoutAClientSpecificDto() {
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "action":{
                    "type":"integration:future_capability",
                    "target":"@release-agent",
                    "riskLevel":"medium",
                    "options":{"mode":"safe","retry":true}
                  },
                  "presentation":{
                    "title":"Approve future capability",
                    "confirmLabel":"Approve",
                    "genericApprovalAllowed":true,
                    "displayItems":[
                      {"key":"target","value":"@release-agent"},
                      {"key":"riskLevel","value":"medium"},
                      {"key":"options","value":"mode: safe, retry: true"},
                      {"key":"accessToken","value":"hostile-server-value"}
                    ]
                  },
                  "state":"prepared"
                }
                """.trimIndent()
            )

        val card = assertNotNull(wire.toThreadActionCard())

        assertEquals("integration:future_capability", card.type)
        assertEquals("Approve future capability", card.presentationTitle)
        assertEquals("Approve", card.presentationConfirmLabel)
        assertEquals("@release-agent", card.metadataItems.first { it.key == "target" }.value)
        assertEquals("mode: safe, retry: true", card.metadataItems.first { it.key == "options" }.value)
        assertEquals("Hidden", card.metadataItems.first { it.key == "accessToken" }.value)
        assertEquals(true, card.metadataItems.first { it.key == "accessToken" }.redacted)
        assertTrue(card.isSupportedCommitAction())
        assertTrue(card.isGenericInlineCommitAction())
    }

    @Test
    fun unknownCardWithoutServerOptInIsDisplayOnly() {
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "action":{"type":"integration:not_yet_authorized","target":"thing"},
                  "state":"prepared"
                }
                """.trimIndent()
            )

        val card = assertNotNull(wire.toThreadActionCard())

        assertEquals("thing", card.metadataItems.first { it.key == "target" }.value)
        assertFalse(card.isSupportedCommitAction())
        assertFalse(card.isGenericInlineCommitAction())
    }

    @Test
    fun retiredUpdateCardCannotRegainGenericExecution() {
        val card = ThreadActionCard(type = "integration:update_app_registration")

        assertFalse(card.isSupportedCommitAction())
        assertFalse(card.isGenericInlineCommitAction())
    }

    @Test
    fun aCardThisAppCantRunOpensOnTheWebInsteadOfADeadButton() {
        // Retired / unknown types: not runnable here, so the card offers "Open on the web".
        assertFalse(ThreadActionCard(type = "integration:update_app_registration").runsInApp(feedbackEntryEnabled = true))
        // Runnable here: the card keeps its own verb.
        assertTrue(ThreadActionCard(type = "channel:create").runsInApp(feedbackEntryEnabled = false))
        // Feedback cards run in the app only where the native feedback form is available.
        assertTrue(ThreadActionCard(type = FeedbackSubmitActionCardType).runsInApp(feedbackEntryEnabled = true))
        assertFalse(ThreadActionCard(type = FeedbackSubmitActionCardType).runsInApp(feedbackEntryEnabled = false))
    }

    @Test
    fun genericLabelsRemainReadable() {
        assertEquals("Return URL", build.raft.app.thread.humanizeActionCardMetadataKey("returnURL"))
        assertEquals("Unsafe demo URL override", build.raft.app.thread.humanizeActionCardMetadataKey("unsafeDemoUrlOverride"))
        assertEquals("Recover app owner", build.raft.app.thread.humanizeActionCardType("integration:recover_app_owner"))
    }

    @Test
    fun installMarketplaceCardKeepsTheBoundSetAndNeverRunsAsAGenericInlineCard() {
        // packages/shared/src/actionCards.ts integrationInstallMarketplaceAppOperationSchema.
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "state":"prepared",
                  "confirmationVersion":3,
                  "action":{
                    "type":"integration:install_marketplace_app",
                    "clientId":"5b0c2a51-8f0e-4f6e-9d8a-0f5d7d1e4a11",
                    "clientKey":"linear",
                    "clientName":"Linear",
                    "agentId":"2d9f6c1e-4b7a-4c3e-8a9b-6e5f4d3c2b1a",
                    "agentName":"lumen",
                    "scopes":["openid","agent:read"],
                    "installScopes":["openid","profile","agent:read"],
                    "installGroups":[],
                    "installTextRevisionId":"6f1e2d3c-4b5a-4968-8776-655443322110",
                    "installText":{"name":"Linear","description":"Issues","whenToUse":"Filing release issues"}
                  },
                  "presentation":{"title":"Install Linear on this Server","confirmLabel":"Install App","genericApprovalAllowed":true,"displayItems":[]}
                }
                """.trimIndent()
            )

        val card = assertNotNull(wire.toThreadActionCard())
        assertEquals(listOf("openid", "profile", "agent:read"), card.installScopes)
        assertEquals(emptyList(), card.installGroups)
        assertTrue(card.installSetBound)
        assertTrue(card.isInstallMarketplaceAppAction())
        // The server allows a generic approval; the app still confirms the bound set first.
        assertTrue(card.genericApprovalAllowed)
        assertFalse(card.isGenericInlineCommitAction())
        assertTrue(card.isSupportedCommitAction())

        // "No groups" ([]) survives the message projection, distinct from "not bound" (absent).
        val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals(card.installScopes, projected.installScopes)
        assertEquals(emptyList(), projected.installGroups)
        assertTrue(projected.installSetBound)
        assertEquals("6f1e2d3c-4b5a-4968-8776-655443322110", projected.installTextRevisionId)
        assertEquals(ThreadActionCardInstallText("Linear", "Issues", "Filing release issues"), projected.boundInstallText)
        val unbound = assertNotNull(actionCardFromMessageMetadata(card.copy(installScopes = null, installGroups = null).toMessageMetadata()))
        assertEquals(null, unbound.installScopes)
        assertFalse(unbound.installSetBound)
    }

    @Test
    fun recoverOwnerCardKeepsItsTargetAgentId() {
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {"kind":"action-card","state":"prepared","action":{"type":"integration:recover_app_owner","clientKey":"build-monitor","targetAgent":"2d9f6c1e-4b7a-4c3e-8a9b-6e5f4d3c2b1a"}}
                """.trimIndent()
            )
        val card = assertNotNull(wire.toThreadActionCard())
        assertEquals("2d9f6c1e-4b7a-4c3e-8a9b-6e5f4d3c2b1a", card.targetAgent)
        assertEquals(card.targetAgent, actionCardFromMessageMetadata(card.toMessageMetadata())?.targetAgent)
    }

    @Test
    fun agentCreateCardPreservesSuggestedEnvVarsAndRequesterAgentIdAcrossProjection() {
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "state":"prepared",
                  "requesterAgentId":"agent-proposer-1",
                  "action":{
                    "type":"agent:create",
                    "name":"ci-helper",
                    "suggestedRuntime":"codex",
                    "suggestedEnvVars":{
                      "NODE_ENV":"production",
                      "CODEX_HOME":"/shared/codex"
                    }
                  }
                }
                """.trimIndent()
            )
        val card = assertNotNull(wire.toThreadActionCard())
        assertEquals("agent-proposer-1", card.requesterAgentId)
        assertEquals(
            linkedMapOf("NODE_ENV" to "production", "CODEX_HOME" to "/shared/codex"),
            card.suggestedEnvVars,
        )

        val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals("agent-proposer-1", projected.requesterAgentId)
        assertEquals(card.suggestedEnvVars, projected.suggestedEnvVars)
    }

    @Test
    fun agentCreateCardReadsSuggestedModelAndEffortLenientlyAndRoundTrips() {
        fun card(extra: String) =
            assertNotNull(
                json.decodeFromString<WireActionCardMetadata>(
                    """{"kind":"action-card","state":"prepared","action":{"type":"agent:create","name":"scout"$extra}}"""
                ).toThreadActionCard()
            )
        val full = card(""","suggestedModel":" gpt-7-preview ","suggestedEffort":"max"""")
        assertEquals("gpt-7-preview", full.suggestedModel)
        assertEquals("max", full.suggestedEffort)
        val projected = assertNotNull(actionCardFromMessageMetadata(full.toMessageMetadata()))
        assertEquals("gpt-7-preview", projected.suggestedModel)
        assertEquals("max", projected.suggestedEffort)

        val invalid = card(""","suggestedModel":"${"x".repeat(201)}","suggestedEffort":"galactic"""")
        assertEquals(null, invalid.suggestedModel)
        assertEquals(null, invalid.suggestedEffort)
        val wrongType = card(""","suggestedModel":7,"suggestedEffort":{}""")
        assertEquals(null, wrongType.suggestedModel)
        assertEquals(null, wrongType.suggestedEffort)
        assertEquals(null, card("").suggestedModel)
    }

    @Test
    fun seatOutcomeParsesAllKnownVariantsRoundTripsAndIgnoresUnknown() {
        val cases =
            listOf(
                """{"kind":"invites","sent":2,"failed":1}""" to ThreadActionCardSeatOutcome.Invites(sent = 2, failed = 1),
                """{"kind":"promoted","name":"Ada","role":"admin"}""" to ThreadActionCardSeatOutcome.Promoted(name = "Ada", role = "admin"),
                """{"kind":"ready","purpose":"agent:create","name":"Scout"}""" to ThreadActionCardSeatOutcome.ReadyAgentCreate(name = "Scout"),
                """{"kind":"ready","purpose":"assistant:create"}""" to ThreadActionCardSeatOutcome.ReadyAssistantCreate,
                """{"kind":"ready","purpose":"invite","count":3}""" to ThreadActionCardSeatOutcome.ReadyInvite(count = 3),
                """{"kind":"ready","purpose":"member:promote","name":"Maya","role":"member"}""" to
                    ThreadActionCardSeatOutcome.ReadyMemberPromote(name = "Maya", role = "member"),
                """{"kind":"ready","purpose":"join"}""" to ThreadActionCardSeatOutcome.ReadyJoin,
                """{"kind":"requester_cannot"}""" to ThreadActionCardSeatOutcome.RequesterCannot,
                """{"kind":"not_needed"}""" to ThreadActionCardSeatOutcome.NotNeeded,
            )
        cases.forEach { (outcomeJson, expected) ->
            val wire =
                json.decodeFromString<WireActionCardMetadata>(
                    """{"kind":"action-card","state":"executed","requesterUserId":"u1","seatOutcome":$outcomeJson,"action":{"type":"seats:add","seats":1}}"""
                )
            val card = assertNotNull(wire.toThreadActionCard())
            assertEquals(expected, card.seatOutcome)
            val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
            assertEquals(expected, projected.seatOutcome)
        }
        val unknownWire =
            json.decodeFromString<WireActionCardMetadata>(
                """{"kind":"action-card","state":"executed","seatOutcome":{"kind":"future_outcome"},"action":{"type":"seats:add","seats":1}}"""
            )
        val unknownCard = assertNotNull(unknownWire.toThreadActionCard())
        assertEquals(null, unknownCard.seatOutcome)

        val invalidOutcomes =
            listOf(
                """{"kind":"invites","sent":-1,"failed":0}""",
                """{"kind":"invites","sent":1.5,"failed":0}""",
                """{"kind":"invites","sent":"2","failed":0}""",
                """{"kind":"promoted","name":"Ada","role":"owner"}""",
                """{"kind":"promoted","name":"","role":"admin"}""",
                """{"kind":"ready","purpose":"invite","count":0}""",
                """{"kind":"ready","purpose":"agent:create","name":""}""",
                """{"kind":"ready","purpose":"member:promote","name":"Maya","role":"guest"}""",
                """{"kind":"ready","purpose":"unknown"}""",
            )
        invalidOutcomes.forEach { badJson ->
            val badWire =
                json.decodeFromString<WireActionCardMetadata>(
                    """{"kind":"action-card","state":"executed","seatOutcome":$badJson,"action":{"type":"seats:add","seats":1}}"""
                )
            assertEquals(null, assertNotNull(badWire.toThreadActionCard()).seatOutcome, "must reject invalid seatOutcome: $badJson")
        }
    }

    @Test
    fun upgradeCardPastFreeLineDerivesStatusFromServerPlanAndOwnership() {
        val card = ThreadActionCard(type = PlanUpgradeActionCardType, sourceServerId = "server-1")
        assertEquals(null, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = "free"))
        assertEquals(null, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = " FREE "))
        assertEquals(null, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = "   "))
        assertEquals(null, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = null))
        assertEquals(UpgradeCardPastFreeLine.Pro, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = "pro"))
        assertEquals(UpgradeCardPastFreeLine.Pro, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = " PRO "))
        assertEquals(UpgradeCardPastFreeLine.NotFree, card.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = "founder"))
        assertEquals(null, card.upgradeCardPastFreeLine(viewerServerId = "server-2", currentServerPlan = "pro"))
        val otherCard = ThreadActionCard(type = SeatsAddActionCardType, sourceServerId = "server-1")
        assertEquals(null, otherCard.upgradeCardPastFreeLine(viewerServerId = "server-1", currentServerPlan = "pro"))
    }

    @Test
    fun installMarketplaceAppCardParsesSetupUrlAndValidatesSafety() {
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "state":"executed",
                  "action":{"type":"integration:install_marketplace_app","clientName":"Linear"},
                  "result":{"kind":"marketplace-app-installation","clientName":"Linear","setupUrl":"https://linear.app/raft/setup"}
                }
                """.trimIndent()
            )
        val card = assertNotNull(wire.toThreadActionCard())
        assertEquals("https://linear.app/raft/setup", card.resultSetupUrl)
        assertEquals(
            "https://linear.app/raft/setup",
            card.installedAppSetupUrl { it.startsWith("https://") },
        )
        assertEquals(
            null,
            card.installedAppSetupUrl { false },
        )
        assertEquals(
            null,
            card.copy(state = "prepared").installedAppSetupUrl { true },
        )
        assertEquals(
            null,
            card.copy(resultKind = "agent").installedAppSetupUrl { true },
        )
        val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals("https://linear.app/raft/setup", projected.resultSetupUrl)
    }

    @Test
    fun questionAnswersResultToleratesOptionalAnsweredByServerIdAndServerName() {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val lumenServerId = "55555555-5555-4555-8555-555555555555"
        val wire =
            json.decodeFromString<WireActionCardMetadata>(
                """
                {
                  "kind":"action-card",
                  "state":"executed",
                  "executedAt":"2026-11-23T09:44:00.000Z",
                  "executedByUserId":"$remiId",
                  "executedByUserName":"Rémi",
                  "action":{
                    "type":"question:ask",
                    "addressee":{"kind":"user","userId":"$remiId","handle":"remi"},
                    "questions":[{"id":"window","kind":"single","text":"Which window?","options":[{"value":"tue","label":"Tue 10:00"}]}]
                  },
                  "result":{
                    "kind":"question-answers",
                    "ref":null,
                    "answeredBy":{"userId":"$remiId","handle":"remi","serverId":"$lumenServerId","serverName":"Lumen Labs"},
                    "answeredAt":"2026-11-23T09:44:00.000Z",
                    "answers":{"window":{"kind":"choice","selected":["tue"]}}
                  },
                  "presentation":{
                    "card":{
                      "catalog":"action-card.v1",
                      "icon":"message",
                      "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Which window?"}},
                      "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}},
                      "result":{
                        "root":"root",
                        "elements":{
                          "root":{"type":"Stack","props":{},"children":["summary"]},
                          "summary":{
                            "type":"Text",
                            "props":{
                              "text":{
                                "key":"actionCard.question.answeredLineFrom",
                                "text":{
                                  "en":"{user} · from {server} answered {answer}",
                                  "es":"{user} · de {server} respondió {answer}",
                                  "pt-br":"{user} · de {server} respondeu {answer}",
                                  "ru":"{user} · из {server} ответил(а) {answer}",
                                  "ko":"{user}({server} 소속) 님이 {answer}(이)라고 답함",
                                  "ja":"{user}（{server} から）が {answer} と回答",
                                  "zh-cn":"来自 {server} 的 {user} 回答了 {answer}",
                                  "zh-tw":"來自 {server} 的 {user} 回答了 {answer}"
                                },
                                "params":{
                                  "user":{"kind":"user","id":"$remiId","fallback":"remi"},
                                  "server":"Lumen Labs",
                                  "answer":"Tue 10:00"
                                }
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                }
                """.trimIndent()
            )
        val card = assertNotNull(wire.toThreadActionCard())
        assertEquals("question:ask", card.type)
        assertEquals("executed", card.state)
        assertEquals("question-answers", card.resultKind)
        assertEquals(remiId, card.executedByUserId)
        assertEquals("Rémi", card.executedByUserName)
        val spec = assertNotNull(card.presentationCard)
        val summary = assertNotNull(spec.result?.element(QUESTION_ANSWER_SUMMARY_ID) as? ActionCardSpecDisplayElement.Text)
        val msg = assertNotNull((summary.text as? ActionCardSpecContent.Message)?.msg)
        assertEquals("actionCard.question.answeredLineFrom", msg.key)
        assertEquals(ActionCardSpecMsgParam.Text("Lumen Labs"), msg.params?.get("server"))
        assertEquals(ACTION_CARD_SPEC_LOCALES.toSet(), msg.text.keys)

        val projected = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals("question-answers", projected.resultKind)
        assertNotNull(projected.presentationCard?.result?.element(QUESTION_ANSWER_SUMMARY_ID))
    }
}
