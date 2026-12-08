package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.IM_BRIDGE_CODE_CONVERSATION_TAKEN
import build.raft.app.data.IM_BRIDGE_CODE_CONVERSATION_UNAVAILABLE
import build.raft.app.data.IM_BRIDGE_CODE_FEISHU_STATEMENT_REQUIRED
import build.raft.app.data.IM_BRIDGE_CODE_LINK_CHANGED
import build.raft.app.data.IM_BRIDGE_PROVIDER_FEISHU
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.IM_BRIDGE_REASON_CONNECTION_CHANGED
import build.raft.app.data.ImBridgeApiError
import build.raft.app.data.ImBridgeApiResult
import build.raft.app.data.ImBridgeChannelClient
import build.raft.app.data.ImBridgeChannelLinkOutcome
import build.raft.app.data.ImBridgeChannelLinkRequest
import build.raft.app.data.ImBridgeChannelLinkResult
import build.raft.app.data.ImBridgeChannelProvider
import build.raft.app.data.ImBridgeChannelState
import build.raft.app.data.ImBridgeChannelUnusableReason
import build.raft.app.data.ImBridgeConversationOption
import build.raft.app.data.ImBridgeConversationsPage
import build.raft.app.data.ImBridgeLink
import build.raft.app.data.ImBridgeLinkRef
import build.raft.app.data.ImBridgeLinkStatus
import build.raft.app.data.ImBridgeProviderCapabilities
import build.raft.app.data.ImBridgeRemoteConversation
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * State-machine and display tests for Channel Settings' unified IM bridge row and dialog
 * (`botiverse/slock` `origin/staging` `caa599f52`, including `#18682` stale-response guards).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChannelImBridgeControllerTest {
    private val slackProvider =
        ImBridgeChannelProvider(
            id = IM_BRIDGE_PROVIDER_SLACK,
            displayName = "Slack",
            usable = true,
            accountName = "Botiverse",
            capabilities = ImBridgeProviderCapabilities(pausable = false, reauthorize = true),
        )

    private val feishuProvider =
        ImBridgeChannelProvider(
            id = IM_BRIDGE_PROVIDER_FEISHU,
            displayName = "Feishu",
            usable = true,
            accountName = "Acme Corp",
            capabilities = ImBridgeProviderCapabilities(pausable = true, replaceCredentials = true),
        )

    private fun sampleLink(
        provider: String = IM_BRIDGE_PROVIDER_SLACK,
        conversationId: String = "C1",
        conversationName: String? = "triage",
        status: ImBridgeLinkStatus = ImBridgeLinkStatus.Syncing,
        reason: String? = null,
        bindingId: String = "b-1",
        bindingEpoch: Long = 1L,
    ) = ImBridgeLink(
        provider = provider,
        raftChannelId = "ch-1",
        remoteConversation = ImBridgeRemoteConversation(id = conversationId, name = conversationName),
        status = status,
        reason = reason,
        bindingId = bindingId,
        bindingEpoch = bindingEpoch,
    )

    private fun channelRow(
        type: String = "channel",
        kind: ConversationKind = ConversationKind.Channel,
        archived: Boolean = false,
    ) = HomeChannelRow(
        threadId = ThreadId("ch-1"),
        channelId = ChannelId("ch-1"),
        channelType = type,
        kind = kind,
        name = "triage",
        archived = archived,
    )

    @Test
    fun readableGateBlocksGuestsArchivedJointDmAndEmptyProviders() {
        assertTrue(channelImBridgeReadable(channelRow("channel"), listOf(IM_BRIDGE_PROVIDER_SLACK), "owner"))
        assertTrue(channelImBridgeReadable(channelRow("private"), listOf(IM_BRIDGE_PROVIDER_FEISHU), "member"))
        assertFalse(channelImBridgeReadable(channelRow("channel"), emptyList(), "owner"))
        assertFalse(channelImBridgeReadable(channelRow("channel"), listOf(IM_BRIDGE_PROVIDER_SLACK), "guest"))
        assertFalse(channelImBridgeReadable(channelRow("channel"), listOf(IM_BRIDGE_PROVIDER_SLACK), null))
        assertFalse(channelImBridgeReadable(channelRow("channel", archived = true), listOf(IM_BRIDGE_PROVIDER_SLACK), "owner"))
        assertFalse(channelImBridgeReadable(channelRow("joint", kind = ConversationKind.Joint), listOf(IM_BRIDGE_PROVIDER_SLACK), "owner"))
        assertFalse(channelImBridgeReadable(channelRow("dm", kind = ConversationKind.DirectMessage), listOf(IM_BRIDGE_PROVIDER_SLACK), "owner"))
    }

    @Test
    fun rowShownFollowsChannelImBridgeRowShownRulesForManagersAndMembers() {
        assertFalse(channelImBridgeRowShown(ChannelImBridgeLoadState.Loading, canManageHint = true))
        assertTrue(channelImBridgeRowShown(ChannelImBridgeLoadState.Failed, canManageHint = true))
        assertFalse(channelImBridgeRowShown(ChannelImBridgeLoadState.Failed, canManageHint = false))

        val linkedForMember =
            ChannelImBridgeLoadState.Ready(
                ImBridgeChannelState(
                    channelId = "ch-1",
                    canManage = false,
                    link = sampleLink(),
                    providers = listOf(slackProvider),
                )
            )
        assertTrue(channelImBridgeRowShown(linkedForMember, canManageHint = false))

        val unlinkedForMember =
            ChannelImBridgeLoadState.Ready(
                ImBridgeChannelState(
                    channelId = "ch-1",
                    canManage = false,
                    link = null,
                    providers = listOf(slackProvider),
                )
            )
        assertFalse(channelImBridgeRowShown(unlinkedForMember, canManageHint = false))

        val unlinkedNotConnectedForManager =
            ChannelImBridgeLoadState.Ready(
                ImBridgeChannelState(
                    channelId = "ch-1",
                    canManage = true,
                    link = null,
                    providers =
                        listOf(
                            slackProvider.copy(usable = false, unusableReason = ImBridgeChannelUnusableReason.NotConnected),
                        ),
                )
            )
        assertTrue(channelImBridgeRowShown(unlinkedNotConnectedForManager, canManageHint = true))

        val allDisabled =
            ChannelImBridgeLoadState.Ready(
                ImBridgeChannelState(
                    channelId = "ch-1",
                    canManage = true,
                    link = null,
                    providers =
                        listOf(
                            slackProvider.copy(usable = false, unusableReason = ImBridgeChannelUnusableReason.Disabled),
                        ),
                )
            )
        assertFalse(channelImBridgeRowShown(allDisabled, canManageHint = true))
    }

    @Test
    fun readControllerDropsStaleResponseWhenAskChangesOrNewerReadSupersedes() = runTest {
        val firstGate = CompletableDeferred<ImBridgeApiResult<ImBridgeChannelState>>()
        val secondGate = CompletableDeferred<ImBridgeApiResult<ImBridgeChannelState>>()
        val client = FakeImBridgeChannelClient()
        client.stateGates.addLast(firstGate)
        client.stateGates.addLast(secondGate)

        val reader = ChannelImBridgeReadController(client, this)
        reader.setAsk(ChannelId("ch-1"), enabled = true, readKey = "slack")
        runCurrent()
        assertEquals(ChannelImBridgeLoadState.Loading, reader.state.value.loadState)

        // Flag changes while first read is in flight: drops immediately and starts second read.
        reader.setAsk(ChannelId("ch-1"), enabled = true, readKey = "slack,feishu")
        runCurrent()
        assertEquals(ChannelImBridgeLoadState.Loading, reader.state.value.loadState)

        val newerState = ImBridgeChannelState("ch-1", true, null, listOf(slackProvider, feishuProvider))
        val olderState = ImBridgeChannelState("ch-1", true, null, listOf(slackProvider))

        // Second read finishes first, then the late first read returns: older response must be ignored!
        secondGate.complete(ImBridgeApiResult.Success(newerState))
        runCurrent()
        assertEquals(ChannelImBridgeLoadState.Ready(newerState), reader.state.value.loadState)

        firstGate.complete(ImBridgeApiResult.Success(olderState))
        runCurrent()
        assertEquals(ChannelImBridgeLoadState.Ready(newerState), reader.state.value.loadState)

        // Turning disabled drops the shown state immediately so stale actions are never clickable.
        reader.setAsk(ChannelId("ch-1"), enabled = false, readKey = "")
        runCurrent()
        assertEquals(ChannelImBridgeLoadState.Loading, reader.state.value.loadState)
        reader.clear()
    }

    @Test
    fun singleProviderHidesChooserAndMultiProviderShowsBothAndCancelsStaleConversationFetch() = runTest {
        val slackConvosGate = CompletableDeferred<ImBridgeApiResult<ImBridgeConversationsPage>>()
        val feishuConvosGate = CompletableDeferred<ImBridgeApiResult<ImBridgeConversationsPage>>()
        val client = FakeImBridgeChannelClient()
        client.stateResults.addLast(
            ImBridgeApiResult.Success(
                ImBridgeChannelState("ch-1", true, null, listOf(slackProvider))
            )
        )
        client.conversationsGates.addLast(slackConvosGate)

        val single = ImBridgeLinkDialogController(client, ChannelId("ch-1"), this)
        runCurrent()
        assertEquals(IM_BRIDGE_PROVIDER_SLACK, single.state.value.sole?.id)
        assertEquals(1, single.state.value.offered.size)
        single.clear()

        // Multi-provider: switch from Slack to Feishu before Slack's conversations resolve.
        val multiClient = FakeImBridgeChannelClient()
        multiClient.stateResults.addLast(
            ImBridgeApiResult.Success(
                ImBridgeChannelState("ch-1", true, null, listOf(slackProvider, feishuProvider))
            )
        )
        val slowSlack = CompletableDeferred<ImBridgeApiResult<ImBridgeConversationsPage>>()
        multiClient.conversationsGates.addLast(slowSlack)
        multiClient.conversationsGates.addLast(feishuConvosGate)

        val multi = ImBridgeLinkDialogController(multiClient, ChannelId("ch-1"), this)
        runCurrent()
        assertNull(multi.state.value.sole)
        assertEquals(IM_BRIDGE_PROVIDER_SLACK, multi.state.value.selectedProvider?.id)

        multi.chooseProvider(IM_BRIDGE_PROVIDER_FEISHU)
        runCurrent()
        assertEquals(IM_BRIDGE_PROVIDER_FEISHU, multi.state.value.selectedProvider?.id)

        val feishuPage =
            ImBridgeConversationsPage(
                IM_BRIDGE_PROVIDER_FEISHU,
                listOf(ImBridgeConversationOption("oc_1", "Ops Group", available = true)),
            )
        feishuConvosGate.complete(ImBridgeApiResult.Success(feishuPage))
        runCurrent()
        assertEquals(
            ImBridgeConversationsLoadState.Ready(feishuPage.conversations),
            multi.state.value.conversationsState,
        )

        // Late Slack response must NOT overwrite Feishu's conversation list!
        slowSlack.complete(
            ImBridgeApiResult.Success(
                ImBridgeConversationsPage(
                    IM_BRIDGE_PROVIDER_SLACK,
                    listOf(ImBridgeConversationOption("C99", "stale", available = true)),
                )
            )
        )
        runCurrent()
        assertEquals(
            ImBridgeConversationsLoadState.Ready(feishuPage.conversations),
            multi.state.value.conversationsState,
        )
        multi.clear()
    }

    @Test
    fun atomicReplaceSendsReplacesCoordinatesAndHandles409RefusalsAndClearingOnSelectionChange() = runTest {
        val currentLink = sampleLink(provider = IM_BRIDGE_PROVIDER_SLACK, conversationId = "C1", bindingId = "b-old", bindingEpoch = 4L)
        val initialState = ImBridgeChannelState("ch-1", true, currentLink, listOf(slackProvider, feishuProvider))
        val client = FakeImBridgeChannelClient()
        client.defaultState = ImBridgeApiResult.Success(initialState)
        client.defaultConversations = { provider ->
            ImBridgeApiResult.Success(
                ImBridgeConversationsPage(
                    provider = provider,
                    conversations =
                        if (provider == IM_BRIDGE_PROVIDER_SLACK) {
                            listOf(
                                ImBridgeConversationOption("C1", "triage", available = true, current = true),
                                ImBridgeConversationOption("C2", "alerts", available = true),
                                ImBridgeConversationOption("C3", "eng", available = true),
                            )
                        } else {
                            listOf(ImBridgeConversationOption("oc_1", "Feishu Ops", available = true))
                        },
                )
            )
        }

        val dialog = ImBridgeLinkDialogController(client, ChannelId("ch-1"), this)
        runCurrent()

        // Selecting C2 on an already-linked channel requires replace confirmation.
        dialog.chooseConversation("C2", "#alerts")
        dialog.submit()
        assertNotNull(dialog.state.value.confirmingReplace)

        // 1) 409 already taken -> clears conversationChoice, refreshes list, shows Taken notice.
        client.linkResults.addLast(
            ImBridgeApiResult.Failure(
                ImBridgeApiError(httpStatus = 409, code = IM_BRIDGE_CODE_CONVERSATION_TAKEN)
            )
        )
        dialog.confirmReplace()
        runCurrent()
        val sentReplace = client.linkRequests.last()
        assertEquals(ImBridgeLinkRef("b-old", 4L), sentReplace.replaces)
        assertEquals(ImBridgeDialogNotice.Taken("#alerts"), dialog.state.value.notice)
        assertNull(dialog.state.value.conversationChoice)

        // Selecting another conversation MUST immediately clear the Taken notice!
        dialog.chooseConversation("C3", "#eng")
        assertNull(dialog.state.value.notice)

        // 2) 409 conversation unavailable -> shows Unavailable notice, cleared on provider switch!
        client.linkResults.addLast(
            ImBridgeApiResult.Failure(
                ImBridgeApiError(httpStatus = 409, code = IM_BRIDGE_CODE_CONVERSATION_UNAVAILABLE)
            )
        )
        dialog.submit()
        dialog.confirmReplace()
        runCurrent()
        assertEquals(ImBridgeDialogNotice.Unavailable, dialog.state.value.notice)

        dialog.chooseProvider(IM_BRIDGE_PROVIDER_FEISHU)
        runCurrent()
        assertNull(dialog.state.value.notice)

        // 3) 409 link_changed with reason=connection_changed -> ConnectionChanged(feishu) and keeps choice!
        dialog.chooseConversation("oc_1", "Feishu Ops")
        client.linkResults.addLast(
            ImBridgeApiResult.Failure(
                ImBridgeApiError(
                    httpStatus = 409,
                    code = IM_BRIDGE_CODE_LINK_CHANGED,
                    reason = IM_BRIDGE_REASON_CONNECTION_CHANGED,
                )
            )
        )
        dialog.submit()
        dialog.confirmReplace()
        runCurrent()
        assertEquals(ImBridgeDialogNotice.ConnectionChanged(IM_BRIDGE_PROVIDER_FEISHU), dialog.state.value.notice)
        assertEquals("oc_1", dialog.state.value.conversationChoice)

        // 4) 409 feishu_group_msg_statement_required -> providerNeedsAttention becomes true!
        client.linkResults.addLast(
            ImBridgeApiResult.Failure(
                ImBridgeApiError(httpStatus = 409, code = IM_BRIDGE_CODE_FEISHU_STATEMENT_REQUIRED)
            )
        )
        dialog.submit()
        dialog.confirmReplace()
        runCurrent()
        assertTrue(dialog.state.value.providerNeedsAttention)

        // Switching back to Slack clears refusedFor.
        dialog.chooseProvider(IM_BRIDGE_PROVIDER_SLACK)
        runCurrent()
        assertFalse(dialog.state.value.providerNeedsAttention)

        // 5) Generic 409 link_changed -> forgets choices and shows Changed notice.
        dialog.chooseConversation("C3", "#eng")
        client.linkResults.addLast(
            ImBridgeApiResult.Failure(
                ImBridgeApiError(httpStatus = 409, code = IM_BRIDGE_CODE_LINK_CHANGED)
            )
        )
        dialog.submit()
        dialog.confirmReplace()
        runCurrent()
        assertEquals(ImBridgeDialogNotice.Changed, dialog.state.value.notice)
        assertNull(dialog.state.value.conversationChoice)

        dialog.clear()
    }

    @Test
    fun pauseResumeAndDisconnectSendExpectedCoordinatesAndCloseOnDisconnect() = runTest {
        val syncingFeishu = sampleLink(provider = IM_BRIDGE_PROVIDER_FEISHU, conversationId = "oc_1", conversationName = "Ops", status = ImBridgeLinkStatus.Syncing, bindingId = "b-f", bindingEpoch = 2L)
        val pausedFeishu = syncingFeishu.copy(status = ImBridgeLinkStatus.Paused, reason = "manager_paused", bindingEpoch = 3L)
        val client = FakeImBridgeChannelClient()
        client.stateResults.addLast(ImBridgeApiResult.Success(ImBridgeChannelState("ch-1", true, syncingFeishu, listOf(feishuProvider))))
        client.stateResults.addLast(ImBridgeApiResult.Success(ImBridgeChannelState("ch-1", true, pausedFeishu, listOf(feishuProvider))))
        client.stateResults.addLast(ImBridgeApiResult.Success(ImBridgeChannelState("ch-1", true, syncingFeishu.copy(bindingEpoch = 4L), listOf(feishuProvider))))
        client.defaultConversations = {
            ImBridgeApiResult.Success(ImBridgeConversationsPage(IM_BRIDGE_PROVIDER_FEISHU, listOf(ImBridgeConversationOption("oc_1", "Ops", available = true, current = true))))
        }

        var parentChanges = 0
        val dialog = ImBridgeLinkDialogController(client, ChannelId("ch-1"), this, onChanged = { parentChanges += 1 })
        runCurrent()
        assertTrue(dialog.state.value.pausable)

        // Pause
        dialog.togglePauseOrResume()
        runCurrent()
        assertEquals(listOf(ImBridgeLinkRef("b-f", 2L)), client.pauseRefs)
        assertEquals(ImBridgeLinkStatus.Paused, dialog.state.value.link?.status)

        // Resume
        dialog.togglePauseOrResume()
        runCurrent()
        assertEquals(listOf(ImBridgeLinkRef("b-f", 3L)), client.resumeRefs)
        assertEquals(ImBridgeLinkStatus.Syncing, dialog.state.value.link?.status)

        // Disconnect asks confirmation then calls unlink with latest epoch and closes dialog.
        dialog.askDisconnect()
        assertNotNull(dialog.state.value.confirmingDisconnect)
        dialog.confirmDisconnect()
        runCurrent()
        assertEquals(listOf(ImBridgeLinkRef("b-f", 4L)), client.unlinkRefs)
        assertEquals(ImBridgeDialogEffect.Close, dialog.state.value.effect)
        assertEquals(3, parentChanges)
        dialog.clear()
    }

    @Test
    fun lostConnectResponseSettlesViaFreshRead() = runTest {
        val committed = sampleLink(provider = IM_BRIDGE_PROVIDER_SLACK, conversationId = "C2", conversationName = "alerts", status = ImBridgeLinkStatus.Syncing, bindingId = "b-new", bindingEpoch = 1L)
        val client = FakeImBridgeChannelClient()
        client.stateResults.addLast(ImBridgeApiResult.Success(ImBridgeChannelState("ch-1", true, null, listOf(slackProvider))))
        // Fresh read after lost PUT response finds the committed syncing link.
        client.stateResults.addLast(ImBridgeApiResult.Success(ImBridgeChannelState("ch-1", true, committed, listOf(slackProvider))))
        client.defaultConversations = {
            ImBridgeApiResult.Success(ImBridgeConversationsPage(IM_BRIDGE_PROVIDER_SLACK, listOf(ImBridgeConversationOption("C2", "alerts", available = true))))
        }
        client.linkResults.addLast(ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 0, code = "im_bridge_network", retryable = true)))

        val dialog = ImBridgeLinkDialogController(client, ChannelId("ch-1"), this)
        runCurrent()
        dialog.chooseConversation("C2", "#alerts")
        dialog.submit()
        runCurrent()

        val effect = assertIs<ImBridgeDialogEffect.LinkedAndClose>(dialog.state.value.effect)
        assertEquals(IM_BRIDGE_PROVIDER_SLACK, effect.provider)
        assertEquals("alerts", effect.remoteName)
        assertNull(dialog.state.value.notice)
        dialog.clear()
    }

    @Test
    fun waitingAndPausedDisplayMappingsMatchWebContract() {
        // Pending groups 1..5
        assertEquals(5, imBridgeWaitingDisplay(null).group)
        assertEquals(ImBridgeLinkAction.Enable, imBridgeWaitingDisplay("provisioning_preflight_pending").action)
        assertEquals(2, imBridgeWaitingDisplay("feishu_group_msg_statement_required").group)
        assertEquals(ImBridgeLinkAction.OpenConnection, imBridgeWaitingDisplay("callback_unverified").action)
        assertEquals(ImBridgeReasonKind.SlackAppNotInChannel, imBridgeWaitingDisplay("preflight_audience").reason)
        assertEquals(ImBridgeReasonKind.FeishuBotNotInGroup, imBridgeWaitingDisplay("bot_not_in_chat").reason)
        assertEquals(ImBridgeLinkAction.Change, imBridgeWaitingDisplay("external").action)
        assertEquals(ImBridgeLinkAction.Disconnect, imBridgeWaitingDisplay("channel_archived").action)
        assertEquals(1, imBridgeWaitingDisplay("future_unknown_code").group)

        // Paused display
        val managerPaused = imBridgeLinkDisplay(sampleLink(status = ImBridgeLinkStatus.Paused, reason = "manager_paused"), pausable = true)
        assertFalse(managerPaused.needsManager)
        assertNull(managerPaused.action)

        val feishuRemoved = imBridgeLinkDisplay(sampleLink(provider = IM_BRIDGE_PROVIDER_FEISHU, status = ImBridgeLinkStatus.Paused, reason = "provider_bot_removed"), pausable = true)
        assertEquals(ImBridgeLinkAction.Resume, feishuRemoved.action)
        assertTrue(feishuRemoved.needsManager)

        val slackRemoved = imBridgeLinkDisplay(sampleLink(provider = IM_BRIDGE_PROVIDER_SLACK, status = ImBridgeLinkStatus.Paused, reason = "provider_bot_removed"), pausable = false)
        assertEquals(ImBridgeLinkAction.OpenConnection, slackRemoved.action)

        val stuck = imBridgeLinkDisplay(sampleLink(status = ImBridgeLinkStatus.Stuck), pausable = true)
        assertEquals(ImBridgeReasonKind.Stuck, stuck.reason)
        assertEquals(ImBridgeLinkAction.OpenConnection, stuck.action)
    }

    private class FakeImBridgeChannelClient : ImBridgeChannelClient {
        val stateGates = ArrayDeque<CompletableDeferred<ImBridgeApiResult<ImBridgeChannelState>>>()
        val stateResults = ArrayDeque<ImBridgeApiResult<ImBridgeChannelState>>()
        var defaultState: ImBridgeApiResult<ImBridgeChannelState> =
            ImBridgeApiResult.Failure(ImBridgeApiError(httpStatus = 500, code = "unset"))

        val conversationsGates = ArrayDeque<CompletableDeferred<ImBridgeApiResult<ImBridgeConversationsPage>>>()
        var defaultConversations: (String) -> ImBridgeApiResult<ImBridgeConversationsPage> = { provider ->
            ImBridgeApiResult.Success(ImBridgeConversationsPage(provider, emptyList()))
        }

        val linkResults = ArrayDeque<ImBridgeApiResult<ImBridgeChannelLinkResult>>()
        val linkRequests = mutableListOf<ImBridgeChannelLinkRequest>()
        val pauseRefs = mutableListOf<ImBridgeLinkRef>()
        val resumeRefs = mutableListOf<ImBridgeLinkRef>()
        val unlinkRefs = mutableListOf<ImBridgeLinkRef>()

        override suspend fun channelState(channelId: ChannelId): ImBridgeApiResult<ImBridgeChannelState> {
            stateGates.removeFirstOrNull()?.let { return it.await() }
            stateResults.removeFirstOrNull()?.let { return it }
            return defaultState
        }

        override suspend fun conversations(channelId: ChannelId, provider: String): ImBridgeApiResult<ImBridgeConversationsPage> {
            conversationsGates.removeFirstOrNull()?.let { return it.await() }
            return defaultConversations(provider)
        }

        override suspend fun link(channelId: ChannelId, request: ImBridgeChannelLinkRequest): ImBridgeApiResult<ImBridgeChannelLinkResult> {
            linkRequests += request
            linkResults.removeFirstOrNull()?.let { return it }
            return ImBridgeApiResult.Success(
                ImBridgeChannelLinkResult(
                    outcome = ImBridgeChannelLinkOutcome.Linked,
                    waitingReason = null,
                    link =
                        ImBridgeLink(
                            provider = request.provider,
                            raftChannelId = channelId.value,
                            remoteConversation = ImBridgeRemoteConversation(request.conversationId, request.conversationId),
                            status = ImBridgeLinkStatus.Syncing,
                            reason = null,
                            bindingId = "b-created",
                            bindingEpoch = 1L,
                        ),
                )
            )
        }

        override suspend fun unlink(channelId: ChannelId, seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> {
            unlinkRefs += seen
            return ImBridgeApiResult.Success(ImBridgeChannelLinkResult(ImBridgeChannelLinkOutcome.Unlinked, null, null))
        }

        override suspend fun pause(channelId: ChannelId, seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> {
            pauseRefs += seen
            return ImBridgeApiResult.Success(ImBridgeChannelLinkResult(ImBridgeChannelLinkOutcome.Paused, null, null))
        }

        override suspend fun resume(channelId: ChannelId, seen: ImBridgeLinkRef): ImBridgeApiResult<ImBridgeChannelLinkResult> {
            resumeRefs += seen
            return ImBridgeApiResult.Success(ImBridgeChannelLinkResult(ImBridgeChannelLinkOutcome.Resumed, null, null))
        }
    }
}
