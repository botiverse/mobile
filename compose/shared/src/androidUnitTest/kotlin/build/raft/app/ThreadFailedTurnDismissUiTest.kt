package build.raft.app

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentFailedTurnDismissResult
import build.raft.app.data.AgentFailedTurnRetryResult
import build.raft.app.data.FailedTurnConversationTarget
import build.raft.app.data.SharedConversationFailedTurnStore
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadFailedTurnsUi
import build.raft.app.thread.rememberThreadFailedTurns
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dismissing the only failed-turn notice of a conversation empties the line at once, while the
 * request is still out (#wg-mobile-sync:8c118b21: that used to cancel the request, so × did nothing).
 */
@OptIn(ExperimentalTestApi::class, RaftCoreInternalApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h700dp")
class ThreadFailedTurnDismissUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val answer = CompletableDeferred<AgentFailedTurnDismissResult>()
    private val finished = mutableListOf<AgentFailedTurnDismissResult>()
    private val errorToastTraceIds = mutableListOf<String?>()
    private var shown: ThreadFailedTurnsUi? = null

    private val notice =
        AgentFailedTurnNotice(
            turnId = "turn-niko",
            agentId = MemberId("agent-niko"),
            serverId = ServerId("srv-1"),
            channelId = ChannelId("ch-1"),
            parentMessageId = null,
            failureClass = AgentFailedTurnFailureClass.RuntimeError,
            resetsAt = null,
            partialOutput = false,
            canRetry = true,
            canManage = true,
            managerDisplayName = null,
            providerName = "Claude",
            runtimeName = "Claude Code",
            authKind = null,
            createdAt = "2026-12-02T10:00:00.000Z",
            canDismiss = true,
        )

    private val store =
        SharedConversationFailedTurnStore(
            scope = storeScope,
            fetchNotices = { _, _ -> listOf(notice) },
            fetchDetail = { _, _, _ -> null },
            dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
            dispatchDismiss = { _, _ -> answer.await().also { finished += it } },
        )

    @After
    fun tearDown() {
        storeScope.cancel()
    }

    private fun dismissTheOnlyNotice(then: ComposeUiTest.() -> Unit) =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    shown =
                        rememberThreadFailedTurns(
                            store = store,
                            server = "srv-1",
                            target = FailedTurnConversationTarget(channelId = "ch-1"),
                            quotaResetAutoResumeEnabled = false,
                            payload =
                                RaftThreadScreenPayload(
                                    instanceId = "shared-shell-thread-ch-1",
                                    sourceThreadId = "ch-1",
                                    showComposer = true,
                                    joined = true,
                                    channelArchived = false,
                                ),
                            serverMembersStore = null,
                            realtimeEvents = null,
                            onShowToast = {},
                            onShowErrorToast = { _, traceId -> errorToastTraceIds += traceId },
                            onCopyText = {},
                            openAgent = {},
                            resetSession = {},
                        )
                }
            }
            waitForIdle()
            val turns = assertNotNull(shown, "the notice shows")
            runOnIdle { turns.onDismiss(turns.rows.single().notice, "Niko") }
            waitForIdle()
            assertNull(shown, "the line is gone and stays gone while the request is out")
            then()
        }

    @Test
    fun theRequestRunsToItsEndAndTheNoticeStaysHidden() =
        dismissTheOnlyNotice {
            runOnIdle { answer.complete(AgentFailedTurnDismissResult.Success) }
            waitForIdle()
            assertEquals(listOf<AgentFailedTurnDismissResult>(AgentFailedTurnDismissResult.Success), finished)
            assertNull(shown)
            assertEquals(emptyList(), errorToastTraceIds)
        }

    @Test
    fun aRefusedRequestBringsTheNoticeBackWithAnErrorToast() =
        dismissTheOnlyNotice {
            val traceId = "0123456789abcdef0123456789abcdef"
            runOnIdle { answer.complete(AgentFailedTurnDismissResult.Failed(traceId)) }
            waitForIdle()
            assertNotNull(shown, "the notice is back")
            assertEquals(listOf<String?>(traceId), errorToastTraceIds)
        }
}
