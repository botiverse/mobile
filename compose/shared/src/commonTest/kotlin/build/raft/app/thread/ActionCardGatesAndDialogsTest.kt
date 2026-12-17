package build.raft.app.thread

import build.raft.app.data.ACTION_CARD_TYPES_WITHOUT_AUTHORITY
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecElement
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.CardStack
import build.raft.app.data.CreateAgentBody
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.buildCreateAgentBody
import build.raft.app.data.evaluateThreadActionCardAccess
import build.raft.app.data.expiredAsOf
import build.raft.app.data.isActionCardOperableFromPeerServer
import build.raft.app.data.isPastExpiry
import build.raft.app.data.isQuestionCardGuestAddressee
import build.raft.app.data.isQuestionCardPastDeadline
import build.raft.app.data.isOutsideActionCardCarrier
import build.raft.app.data.isPeerServerCarrierEligible
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionCardGatesAndDialogsTest {
    @Test
    fun agentCreateActionCardRoundTripsHostingAndModelAndRejectsUnknownHosting() {
        val wire =
            WireActionCardMetadata(
                kind = "action-card",
                state = "prepared",
                action =
                    JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("agent:create"),
                            "name" to JsonPrimitive("CloudHelper"),
                            "hosting" to JsonPrimitive("Antiproton"),
                            "model" to JsonPrimitive("claude-sonnet-4-5"),
                        )
                    ),
            )
        val parsed = wire.toThreadActionCard()!!
        assertEquals("antiproton", parsed.hosting)
        assertEquals("claude-sonnet-4-5", parsed.model)

        val roundTripped = actionCardFromMessageMetadata(parsed.toMessageMetadata())!!
        assertEquals("antiproton", roundTripped.hosting)
        assertEquals("claude-sonnet-4-5", roundTripped.model)

        val badHosting =
            WireActionCardMetadata(
                kind = "action-card",
                state = "prepared",
                action =
                    JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("agent:create"),
                            "hosting" to JsonPrimitive("unknown-host"),
                        )
                    ),
            ).toThreadActionCard()!!
        assertNull(badHosting.hosting)
    }

    @Test
    fun createAgentBodyOmitsNullActionCardFieldsAndIncludesWhenPresent() {
        val plain = buildCreateAgentBody(CreateAgentBody(name = "Bot"))
        assertFalse(plain.contains("actionCardMessageId"))
        assertFalse(plain.contains("actionCardConfirmationVersion"))

        val bound =
            buildCreateAgentBody(
                CreateAgentBody(
                    name = "Bot",
                    external = true,
                    provider = "antiproton",
                    hostedModel = "claude-sonnet-4-5",
                    actionCardMessageId = "msg-42",
                    actionCardConfirmationVersion = 3,
                )
            )
        assertTrue(bound.contains(""""actionCardMessageId":"msg-42""""))
        assertTrue(bound.contains(""""actionCardConfirmationVersion":3"""))
    }

    @Test
    fun evaluateThreadActionCardAccessFollowsWebPriorityOrder() {
        fun eval(
            card: ThreadActionCard,
            viewerServerId: String? = "srv-1",
            viewerUserId: String? = "u-viewer",
            viewerServerRole: String? = "member",
            carrierArchived: Boolean = false,
            carrierJoined: Boolean = true,
            carrierIsDm: Boolean = false,
            carrierIsLounge: Boolean = false,
            carrierChannelName: String? = "general",
            canMigrateAgent: Boolean? = null,
            migrateAgentName: String? = null,
            canFederateChannels: Boolean? = null,
            preparedRequestAddressedToViewer: Boolean = true,
            preparedRequestAddresseeName: String? = null,
        ): ThreadActionCardBlockedReason? =
            evaluateThreadActionCardAccess(
                card = card,
                viewerServerId = viewerServerId,
                viewerUserId = viewerUserId,
                viewerServerRole = viewerServerRole,
                carrierArchived = carrierArchived,
                carrierJoined = carrierJoined,
                carrierIsDirectMessage = carrierIsDm,
                carrierIsLounge = carrierIsLounge,
                carrierChannelName = carrierChannelName,
                canMigrateAgent = canMigrateAgent,
                migrateAgentName = migrateAgentName,
                canFederateChannels = canFederateChannels,
                preparedRequestAddressedToViewer = preparedRequestAddressedToViewer,
                preparedRequestAddresseeName = preparedRequestAddresseeName,
            )

        // 1. Cross-server wins over archived / guest
        val crossServer =
            eval(
                card = ThreadActionCard(type = "channel:create", sourceServerId = "srv-other", targetServerName = "Other"),
                viewerServerRole = "guest",
                carrierArchived = true,
            )
        assertEquals(ThreadActionCardBlockedReason.TargetServer("Other"), crossServer)

        // 2. Archived wins over guest / member
        assertEquals(
            ThreadActionCardBlockedReason.Archived,
            eval(card = ThreadActionCard(type = "question:ask"), viewerServerRole = "guest", carrierArchived = true),
        )

        // 3. Guest blocked on channel:create even when joined; allowed on authority-exempt question:ask when joined
        assertEquals(
            ThreadActionCardBlockedReason.Guest,
            eval(card = ThreadActionCard(type = "channel:create"), viewerServerRole = "guest", carrierJoined = true),
        )
        assertNull(
            eval(card = ThreadActionCard(type = "question:ask"), viewerServerRole = "guest", carrierJoined = true),
        )
        assertEquals(
            ThreadActionCardBlockedReason.Guest,
            eval(card = ThreadActionCard(type = "question:ask"), viewerServerRole = "guest", carrierJoined = false),
        )
        assertEquals(5, ACTION_CARD_TYPES_WITHOUT_AUTHORITY.size)

        // 4. Outside carrier blocks non-admin unjoined member, not owner/admin/DM/lounge
        assertEquals(
            ThreadActionCardBlockedReason.NotMember("general"),
            eval(card = ThreadActionCard(type = "channel:create"), viewerServerRole = "member", carrierJoined = false),
        )
        assertFalse(isOutsideActionCardCarrier(isDirectMessage = true, isLounge = false, joined = false, viewerServerRole = "member"))
        assertFalse(isOutsideActionCardCarrier(isDirectMessage = false, isLounge = true, joined = false, viewerServerRole = "member"))
        assertFalse(isOutsideActionCardCarrier(isDirectMessage = false, isLounge = false, joined = false, viewerServerRole = "admin"))

        // 5. agent:create requires owner/admin
        assertEquals(
            ThreadActionCardBlockedReason.NeedCreateAgents,
            eval(card = ThreadActionCard(type = "agent:create"), viewerServerRole = "member"),
        )
        assertNull(eval(card = ThreadActionCard(type = "agent:create"), viewerServerRole = "admin"))
        assertNull(eval(card = ThreadActionCard(type = "agent:create"), viewerServerRole = "owner"))
        // 5. agent:create_external (slock #18640): the same Create Agents authority; members get the
        // needCreateAgents line instead of Create agent.
        assertEquals(
            ThreadActionCardBlockedReason.NeedCreateAgents,
            eval(card = ThreadActionCard(type = "agent:create_external"), viewerServerRole = "member"),
        )
        assertNull(eval(card = ThreadActionCard(type = "agent:create_external"), viewerServerRole = "admin"))
        assertNull(eval(card = ThreadActionCard(type = "agent:create_external"), viewerServerRole = "owner"))

        // 8. seats:add requires owner (admin is blocked!)
        assertEquals(
            ThreadActionCardBlockedReason.OwnerOnly,
            eval(card = ThreadActionCard(type = "seats:add"), viewerServerRole = "admin"),
        )
        assertNull(eval(card = ThreadActionCard(type = "seats:add"), viewerServerRole = "owner"))

        // 9. question:ask / request:prepare addressed to someone else (higher-priority NotMember wins)
        assertEquals(
            ThreadActionCardBlockedReason.QuestionWaiting("Mei Lin"),
            eval(
                card = ThreadActionCard(type = "question:ask", questionAddresseeUserId = "u-mei"),
                viewerUserId = "u-viewer",
                preparedRequestAddresseeName = "Mei Lin",
            ),
        )
        assertNull(
            eval(
                card = ThreadActionCard(type = "question:ask", questionAddresseeUserId = "u-viewer"),
                viewerUserId = "u-viewer",
                preparedRequestAddresseeName = "Viewer",
            ),
        )
        assertEquals(
            ThreadActionCardBlockedReason.NotMember("general"),
            eval(
                card = ThreadActionCard(type = "question:ask", questionAddresseeUserId = "u-mei"),
                viewerUserId = "u-viewer",
                carrierJoined = false,
                preparedRequestAddresseeName = "Mei Lin",
            ),
        )

        // 10. Own request blocked when requesterUserId matches viewerUserId
        assertEquals(
            ThreadActionCardBlockedReason.OwnRequest,
            eval(card = ThreadActionCard(type = "seats:add", requesterUserId = "u-viewer"), viewerServerRole = "owner"),
        )
    }

    @Test
    fun peerViewJointQuestionCardOperabilityMatchesSlock17716() {
        val targetServerId = "server-peer"
        val activeJointServers = setOf("server-host", targetServerId)

        // isActionCardOperableFromPeerServer: question:ask only, non-guest member of target on active joint carrier.
        assertTrue(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = targetServerId,
                targetServerRole = "member",
                carrierIsJoint = true,
                carrierActiveJointServerIds = activeJointServers,
            ),
        )
        assertFalse(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = targetServerId,
                targetServerRole = null,
                carrierIsJoint = true,
                carrierActiveJointServerIds = activeJointServers,
            ),
        )
        assertFalse(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = targetServerId,
                targetServerRole = "guest",
                carrierIsJoint = true,
                carrierActiveJointServerIds = activeJointServers,
            ),
        )
        assertFalse(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = null,
                targetServerRole = "member",
                carrierIsJoint = true,
                carrierActiveJointServerIds = activeJointServers,
            ),
        )
        for (actionType in listOf(
            "channel:create",
            "agent:create",
            "agent:migrate",
            "channel:invite_external",
            "seats:add",
            "plan:upgrade",
            "feedback:submit",
            "request:prepare",
            "assistant:owner_action",
        )) {
            assertFalse(
                isActionCardOperableFromPeerServer(
                    actionType = actionType,
                    targetServerId = targetServerId,
                    targetServerRole = "member",
                    carrierIsJoint = true,
                    carrierActiveJointServerIds = activeJointServers,
                ),
                "expected $actionType not operable from peer view",
            )
        }
        assertFalse(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = targetServerId,
                targetServerRole = "member",
                carrierIsJoint = true,
                carrierActiveJointServerIds = emptySet(),
                carrierJointPeerServerId = targetServerId,
                carrierJointPeerStatus = "pending",
            ),
        )
        assertTrue(
            isActionCardOperableFromPeerServer(
                actionType = "question:ask",
                targetServerId = targetServerId,
                targetServerRole = "member",
                carrierIsJoint = true,
                carrierActiveJointServerIds = emptySet(),
                carrierJointPeerServerId = targetServerId,
                carrierJointPeerStatus = "active",
            ),
        )
        assertFalse(
            isPeerServerCarrierEligible(
                targetServerId = targetServerId,
                targetServerRole = "member",
                carrierIsJoint = false,
                carrierActiveJointServerIds = activeJointServers,
            ),
        )

        fun evalPeer(
            card: ThreadActionCard,
            viewerServerRole: String? = "member",
            targetServerRole: String? = "member",
            carrierIsJoint: Boolean = true,
            carrierActiveJointServerIds: Set<String> = activeJointServers,
            carrierJoined: Boolean = true,
            carrierArchived: Boolean = false,
            viewerUserId: String? = "u-viewer",
            addresseeName: String? = null,
        ): ThreadActionCardBlockedReason? =
            evaluateThreadActionCardAccess(
                card = card,
                viewerServerId = "server-host",
                viewerUserId = viewerUserId,
                viewerServerRole = viewerServerRole,
                carrierArchived = carrierArchived,
                carrierJoined = carrierJoined,
                carrierIsDirectMessage = false,
                carrierIsLounge = false,
                carrierChannelName = "joint-room",
                canMigrateAgent = true,
                migrateAgentName = "Bot",
                canFederateChannels = true,
                preparedRequestAddressedToViewer = true,
                preparedRequestAddresseeName = addresseeName,
                targetServerRole = targetServerRole,
                carrierIsJoint = carrierIsJoint,
                carrierActiveJointServerIds = carrierActiveJointServerIds,
            )

        val peerQuestion = ThreadActionCard(type = "question:ask", sourceServerId = targetServerId, targetServerName = "Peer Co")
        // Eligible non-guest target member can answer from peer view (even if guest on the viewed server).
        assertNull(evalPeer(card = peerQuestion, viewerServerRole = "guest", targetServerRole = "member"))
        // Unjoined member is blocked as NotMember, while unjoined owner/admin on target server can still answer.
        assertEquals(
            ThreadActionCardBlockedReason.NotMember("joint-room"),
            evalPeer(card = peerQuestion, targetServerRole = "member", carrierJoined = false),
        )
        assertNull(evalPeer(card = peerQuestion, viewerServerRole = "member", targetServerRole = "admin", carrierJoined = false))
        // Archived joint channel still blocks.
        assertEquals(ThreadActionCardBlockedReason.Archived, evalPeer(card = peerQuestion, carrierArchived = true))
        // Question addressed to someone else shows QuestionWaiting instead of TargetServer.
        assertEquals(
            ThreadActionCardBlockedReason.QuestionWaiting("Mei Lin"),
            evalPeer(
                card = peerQuestion.copy(questionAddresseeUserId = "u-mei"),
                addresseeName = "Mei Lin",
            ),
        )
        // Non-member or Guest on target server keeps TargetServer copy.
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Peer Co"),
            evalPeer(card = peerQuestion, targetServerRole = null),
        )
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Peer Co"),
            evalPeer(card = peerQuestion, targetServerRole = "guest"),
        )
        // Other card types tell an eligible target-server member to switch there; ineligible/non-joint keep TargetServer/SourceWorkspace.
        val peerCreateChannel = ThreadActionCard(type = "channel:create", sourceServerId = targetServerId, targetServerName = "Peer Co")
        assertEquals(
            ThreadActionCardBlockedReason.SwitchToTargetServer("Peer Co"),
            evalPeer(card = peerCreateChannel, targetServerRole = "member"),
        )
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Peer Co"),
            evalPeer(card = peerCreateChannel, targetServerRole = "member", carrierIsJoint = false),
        )
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Peer Co"),
            evalPeer(card = peerCreateChannel, targetServerRole = null),
        )
        assertEquals(
            ThreadActionCardBlockedReason.SourceWorkspace,
            evalPeer(card = peerCreateChannel.copy(targetServerName = null), targetServerRole = "member"),
        )
    }

    @Test
    fun withoutUpgradeAndSeatsButtonsDropsBillingActionsAndKeepsLinks() {
        val tree =
            ActionCardSpecTree(
                root = "root",
                elements =
                    mapOf<String, ActionCardSpecElement>(
                        "root" to CardStack(children = listOf("add-seats", "upgrade", "keep-web")),
                        "add-seats" to
                            ActionCardSpecButton(
                                label = ActionCardSpecMsg(key = "add", text = mapOf("en" to "Add seats")),
                                action = ActionCardSpecAction.Open(intent = ActionCardSpecIntent.AddSeats),
                            ),
                        "upgrade" to
                            ActionCardSpecButton(
                                label = ActionCardSpecMsg(key = "up", text = mapOf("en" to "Upgrade")),
                                action = ActionCardSpecAction.Open(intent = ActionCardSpecIntent.UpgradeDialog, gate = "history_30d"),
                            ),
                        "keep-web" to
                            ActionCardSpecButton(
                                label = ActionCardSpecMsg(key = "web", text = mapOf("en" to "Open in web")),
                                action = ActionCardSpecAction.OpenInWeb,
                            ),
                    ),
            )
        val stripped = tree.withoutUpgradeAndSeatsButtons()
        assertFalse("add-seats" in stripped.elements)
        assertFalse("upgrade" in stripped.elements)
        assertTrue("keep-web" in stripped.elements)
        val rootStack = assertIs<CardStack>(stripped.elements["root"])
        assertEquals(listOf("keep-web"), rootStack.children)
    }

    @Test
    fun resolveChannelAddMembersCandidatesFiltersExistingAndGuestsAndDedupes() {
        val members =
            listOf(
                MemberProfile(id = MemberId("u-1"), displayName = "Alice", handle = "alice", kind = MemberKind.Human, serverRole = "member"),
                MemberProfile(id = MemberId("u-existing"), displayName = "Bob", handle = "bob", kind = MemberKind.Human, serverRole = "member"),
                MemberProfile(id = MemberId("u-guest"), displayName = "Guest User", handle = "guest", kind = MemberKind.Human, serverRole = "guest"),
                MemberProfile(id = MemberId("a-1"), displayName = "Reef", handle = "Reef", kind = MemberKind.Agent),
            )
        val candidates =
            resolveChannelAddMembersCandidates(
                humanIds = listOf("u-1", "u-existing", "u-guest", "u-1"),
                agentIds = listOf("a-1", "a-1"),
                existingMemberKeys = setOf(MemberKind.Human to "u-existing"),
                serverMembers = members,
            )
        assertEquals(listOf(MemberKind.Agent to "a-1", MemberKind.Human to "u-1"), candidates.map { it.kind to it.id })
        assertEquals(listOf("Reef", "Alice"), candidates.map { it.displayName })
    }

    @Test
    fun softExpiredQuestionCardKeepsAccessAndFrameStatusOpenWhileNonQuestionHardEnds() {
        val deadline = "2026-12-05T10:00:00.000Z"
        val after = requireNotNull(parseRaftTimestampEpochMillisOrNull(deadline)) + 60_000L

        val softExpiredQuestion =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                expiresAt = deadline,
                questionAddresseeUserId = "u-viewer",
                answererCanClose = true,
            )
        val effectiveQuestion = softExpiredQuestion.expiredAsOf(after)
        assertTrue(softExpiredQuestion.isQuestionCardPastDeadline(after))
        assertFalse(softExpiredQuestion.isPastExpiry(after))
        assertFalse(effectiveQuestion.hasEnded)
        assertEquals(RaftActionCardStatus.Prepared, effectiveQuestion.actionCardSpecStatus())
        assertTrue(effectiveQuestion.questionAnswererCanClose(canAnswer = true, nowMillis = after))
        assertNull(
            evaluateThreadActionCardAccess(
                card = effectiveQuestion,
                viewerServerId = "srv-1",
                viewerUserId = "u-viewer",
                viewerServerRole = "member",
                carrierArchived = false,
                carrierJoined = true,
                carrierIsDirectMessage = false,
                carrierIsLounge = false,
                carrierChannelName = "general",
                canMigrateAgent = null,
                migrateAgentName = null,
                canFederateChannels = null,
                preparedRequestAddressedToViewer = true,
                preparedRequestAddresseeName = null,
            ),
        )

        // Stored state == "expired" question:ask is still hard-ended.
        val storedExpiredQuestion = softExpiredQuestion.copy(state = "expired")
        assertFalse(storedExpiredQuestion.isQuestionCardPastDeadline(after))
        assertTrue(storedExpiredQuestion.expiredAsOf(after).hasEnded)
        assertEquals(RaftActionCardStatus.Expired, storedExpiredQuestion.expiredAsOf(after).actionCardSpecStatus())
        assertFalse(storedExpiredQuestion.questionAnswererCanClose(canAnswer = true, nowMillis = after))

        // Non-question card past expiresAt hard-ends immediately as before.
        val expiredApproval =
            ThreadActionCard(
                type = "channel:create",
                state = "prepared",
                expiresAt = deadline,
            )
        assertTrue(expiredApproval.isPastExpiry(after))
        assertFalse(expiredApproval.isQuestionCardPastDeadline(after))
        assertTrue(expiredApproval.expiredAsOf(after).hasEnded)
        assertEquals(RaftActionCardStatus.Expired, expiredApproval.expiredAsOf(after).actionCardSpecStatus())
    }

    @Test
    fun isQuestionCardGuestAddresseeMatchesWebSlock19391() {
        val personId = "3B2F1A00-0000-4000-8000-000000000001"
        val named =
            ThreadActionCard(
                type = "question:ask",
                questionAddresseeUserId = personId,
                questionAddresseeHandle = "alice",
                questionAsksAnyone = false,
            )

        // Named person from another server (case-insensitive + trimmed id).
        assertTrue(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = "  ${personId.lowercase()}  ",
                viewedFromAnotherServer = true,
                memberOfTargetServer = false,
                viewerIsGuest = false,
            ),
        )
        // Named Guest of the card's server.
        assertTrue(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = personId,
                viewedFromAnotherServer = false,
                memberOfTargetServer = false,
                viewerIsGuest = true,
            ),
        )
        // Member of the viewed server on the card's own server: members' rule decides.
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = personId,
                viewedFromAnotherServer = false,
                memberOfTargetServer = false,
                viewerIsGuest = false,
            ),
        )
        // Also a non-guest member of the card's target server on an inactive carrier: keep target-server guidance.
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = personId,
                viewedFromAnotherServer = true,
                memberOfTargetServer = true,
                viewerIsGuest = false,
            ),
        )
        // Member of the card's target server who is a Guest of the server viewed from.
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = personId,
                viewedFromAnotherServer = true,
                memberOfTargetServer = true,
                viewerIsGuest = true,
            ),
        )
        // Different user / missing or blank viewer id.
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = "0e0e0e0e-0000-4000-8000-000000000000",
                viewedFromAnotherServer = true,
                memberOfTargetServer = false,
                viewerIsGuest = false,
            ),
        )
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = null,
                viewedFromAnotherServer = true,
                memberOfTargetServer = false,
                viewerIsGuest = false,
            ),
        )
        assertFalse(
            isQuestionCardGuestAddressee(
                card = named,
                viewerUserId = "   ",
                viewedFromAnotherServer = false,
                memberOfTargetServer = false,
                viewerIsGuest = true,
            ),
        )
        // Card asked of anyone or with no named user addressee.
        assertFalse(
            isQuestionCardGuestAddressee(
                card = ThreadActionCard(type = "question:ask", questionAsksAnyone = true),
                viewerUserId = personId,
                viewedFromAnotherServer = false,
                memberOfTargetServer = false,
                viewerIsGuest = true,
            ),
        )
        assertFalse(
            isQuestionCardGuestAddressee(
                card = ThreadActionCard(type = "question:ask", questionAddresseeUserId = personId, questionAsksAnyone = true),
                viewerUserId = personId,
                viewedFromAnotherServer = true,
                memberOfTargetServer = false,
                viewerIsGuest = true,
            ),
        )
        assertFalse(
            isQuestionCardGuestAddressee(
                card = ThreadActionCard(type = "question:ask", questionAddresseeUserId = null, questionAsksAnyone = false),
                viewerUserId = personId,
                viewedFromAnotherServer = true,
                memberOfTargetServer = false,
                viewerIsGuest = true,
            ),
        )
        // Non-question card types stay blocked even when naming the viewer.
        for (otherType in listOf("request:prepare", "channel:create", "agent:approve_call", "integration:connect_mcp")) {
            assertFalse(
                isQuestionCardGuestAddressee(
                    card = ThreadActionCard(type = otherType, questionAddresseeUserId = personId),
                    viewerUserId = personId,
                    viewedFromAnotherServer = true,
                    memberOfTargetServer = false,
                    viewerIsGuest = true,
                ),
                "expected $otherType not eligible for guest question answer",
            )
        }
    }

    @Test
    fun evaluateThreadActionCardAccessEnablesNamedGuestAddresseeOnQuestionAsk() {
        val hostServerId = "server-host"
        val peerServerId = "server-peer"
        val guestId = "U-GUEST-42"

        fun eval(
            card: ThreadActionCard,
            viewerServerId: String? = peerServerId,
            viewerUserId: String? = guestId,
            viewerServerRole: String? = "member",
            targetServerRole: String? = null,
            carrierArchived: Boolean = false,
            carrierJoined: Boolean = true,
            carrierIsJoint: Boolean = true,
            carrierActiveJointServerIds: Set<String> = setOf(hostServerId, peerServerId),
            addresseeName: String? = "Alice",
        ): ThreadActionCardBlockedReason? =
            evaluateThreadActionCardAccess(
                card = card,
                viewerServerId = viewerServerId,
                viewerUserId = viewerUserId,
                viewerServerRole = viewerServerRole,
                carrierArchived = carrierArchived,
                carrierJoined = carrierJoined,
                carrierIsDirectMessage = false,
                carrierIsLounge = false,
                carrierChannelName = "joint-room",
                canMigrateAgent = false,
                migrateAgentName = "Bot",
                canFederateChannels = false,
                preparedRequestAddressedToViewer = card.preparedRequestAddressedToViewer(viewerUserId),
                preparedRequestAddresseeName = addresseeName,
                targetServerRole = targetServerRole,
                carrierIsJoint = carrierIsJoint,
                carrierActiveJointServerIds = carrierActiveJointServerIds,
            )

        val crossServerQuestion =
            ThreadActionCard(
                type = "question:ask",
                sourceServerId = hostServerId,
                targetServerName = "Host Co",
                questionAddresseeUserId = "u-guest-42",
                questionAddresseeHandle = "alice",
                questionAsksAnyone = false,
            )

        // Cross-server named guest (not a member of host server): enabled with case-insensitive trimmed match.
        assertNull(eval(card = crossServerQuestion, viewerUserId = "  U-GUEST-42  ", targetServerRole = null))
        // Cross-server named guest who is also a Guest on the host server: enabled.
        assertNull(eval(card = crossServerQuestion, viewerUserId = "u-guest-42", targetServerRole = "guest"))
        // Archived channel stays blocked even for cross-server named guest.
        assertEquals(
            ThreadActionCardBlockedReason.Archived,
            eval(card = crossServerQuestion, carrierArchived = true),
        )

        // Same-server local Guest named on question:ask (both joined and unjoined, with matching or null sourceServerId).
        val sameServerQuestion = crossServerQuestion.copy(sourceServerId = hostServerId)
        assertNull(
            eval(
                card = sameServerQuestion,
                viewerServerId = hostServerId,
                viewerUserId = "u-guest-42",
                viewerServerRole = "guest",
                targetServerRole = "guest",
                carrierJoined = true,
            ),
        )
        assertNull(
            eval(
                card = sameServerQuestion.copy(sourceServerId = null),
                viewerServerId = hostServerId,
                viewerUserId = "U-GUEST-42",
                viewerServerRole = "guest",
                carrierJoined = false,
            ),
        )
        // Archived channel stays blocked even for same-server local Guest addressee.
        assertEquals(
            ThreadActionCardBlockedReason.Archived,
            eval(
                card = sameServerQuestion,
                viewerServerId = hostServerId,
                viewerUserId = "u-guest-42",
                viewerServerRole = "guest",
                carrierArchived = true,
            ),
        )

        // Cross-server different addressee, "anyone", or missing addressee stay blocked as TargetServer.
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Host Co"),
            eval(card = crossServerQuestion.copy(questionAddresseeUserId = "u-other")),
        )
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Host Co"),
            eval(card = crossServerQuestion.copy(questionAddresseeUserId = null, questionAsksAnyone = true)),
        )
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Host Co"),
            eval(card = crossServerQuestion.copy(questionAddresseeUserId = null, questionAsksAnyone = false)),
        )

        // Same-server local Guest on card for someone else or "anyone" when unjoined stays blocked.
        assertEquals(
            ThreadActionCardBlockedReason.QuestionWaiting("Alice"),
            eval(
                card = sameServerQuestion.copy(questionAddresseeUserId = "u-other"),
                viewerServerId = hostServerId,
                viewerServerRole = "guest",
                carrierJoined = true,
            ),
        )
        assertEquals(
            ThreadActionCardBlockedReason.Guest,
            eval(
                card = sameServerQuestion.copy(questionAddresseeUserId = null, questionAsksAnyone = true),
                viewerServerId = hostServerId,
                viewerServerRole = "guest",
                carrierJoined = false,
            ),
        )

        // Non-question:ask cards stay blocked for guests (cross-server and same-server).
        for (otherType in listOf("request:prepare", "channel:create", "agent:create", "agent:approve_call", "integration:connect_mcp")) {
            assertEquals(
                ThreadActionCardBlockedReason.TargetServer("Host Co"),
                eval(card = crossServerQuestion.copy(type = otherType)),
                "cross-server $otherType must stay blocked for guest",
            )
        }
        assertEquals(
            ThreadActionCardBlockedReason.Guest,
            eval(
                card = sameServerQuestion.copy(type = "channel:create"),
                viewerServerId = hostServerId,
                viewerServerRole = "guest",
                carrierJoined = true,
            ),
        )
        assertEquals(
            ThreadActionCardBlockedReason.Guest,
            eval(
                card = sameServerQuestion.copy(type = "request:prepare"),
                viewerServerId = hostServerId,
                viewerServerRole = "guest",
                carrierJoined = false,
            ),
        )

        // Non-guest member of target server on an inactive / non-joint carrier keeps TargetServer guidance
        // (even if they are a Guest on the viewed server).
        assertEquals(
            ThreadActionCardBlockedReason.TargetServer("Host Co"),
            eval(
                card = crossServerQuestion,
                viewerServerRole = "guest",
                targetServerRole = "member",
                carrierIsJoint = false,
            ),
        )
    }
}
