package build.raft.app

import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.DataResult
import build.raft.app.data.MarketplaceInstallRecord
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.ThreadActionCardInstallText
import build.raft.app.thread.ThreadInstallAppActionDialogStore
import build.raft.app.thread.ThreadInstallAppActionIntent
import build.raft.app.thread.ThreadInstallAppBeforeInstallStale
import build.raft.app.thread.ThreadInstallAppCardChange
import build.raft.app.thread.ThreadInstallAppRecordLoad
import build.raft.app.thread.ThreadInstallAppStaleCode
import build.raft.app.thread.dispatch
import build.raft.app.thread.threadAppPromptTextLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * web InstallAppCardDialog (slock #13189 / #13217): an install card's button opens the
 * confirmation and loads the App's live Marketplace record; consent data comes only from that
 * record; mismatches/unavailable/409s block Add and drop cached Marketplace reads; only Add
 * executes, once; × / Cancel runs nothing. Virtual time throughout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadInstallAppActionDialogStoreTest {
    private val linearHash = raftSha256Hex("Linear".encodeToByteArray()).lowercase()
    private val card =
        ThreadActionCard(
            type = "integration:install_marketplace_app",
            clientId = "app-linear",
            clientKey = "linear",
            clientName = "Linear",
            clientNameSha256 = linearHash,
            agentId = "agent-lumen",
            agentName = "lumen",
            scopes = listOf("openid"),
            installScopes = listOf("openid", "profile"),
            installGroups = listOf("agent"),
            confirmationVersion = 2,
        )
    private val matchingRecord =
        MarketplaceInstallRecord(
            id = "app-linear",
            clientKey = "linear",
            rawName = "Linear",
            displayName = "Linear",
            rawNameSha256 = linearHash,
            scopes = listOf("openid", "profile"),
            groups = listOf("agent"),
        )
    private val executed = card.copy(state = "executed", resultKind = "marketplace-app-installation", resultName = "Linear")

    private class Recorder {
        val installs = mutableListOf<String>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val loadFreshFlags = mutableListOf<Boolean>()
        var forgets = 0
    }

    @Test
    fun openLoadsRecordAndExecutesNothing() = runTest {
        val recorder = Recorder()
        val gate = CompletableDeferred<DataResult<MarketplaceInstallRecord?>>()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, fresh ->
                    recorder.loadFreshFlags += fresh
                    gate.await()
                },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", card))
        runCurrent()

        val loading = assertNotNull(store.state.value)
        assertEquals("m-install", loading.messageId)
        assertEquals(ThreadInstallAppRecordLoad.Loading, loading.recordLoad)
        assertFalse(loading.canInstall)
        assertTrue(recorder.installs.isEmpty())
        assertEquals(listOf(false), recorder.loadFreshFlags)

        gate.complete(DataResult.Content(matchingRecord))
        runCurrent()

        val loaded = assertNotNull(store.state.value)
        assertEquals(matchingRecord, loaded.loadedRecord)
        assertTrue(loaded.canInstall)
        assertTrue(recorder.installs.isEmpty())
    }

    @Test
    fun cancelClosesWithoutExecuting() = runTest {
        val recorder = Recorder()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
                onInstalled = { id, c -> recorder.applied += id to c },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", card))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Dismiss)
        runCurrent()

        assertNull(store.state.value)
        assertTrue(recorder.installs.isEmpty())
        assertTrue(recorder.applied.isEmpty())
        // Confirm with no dialog open does nothing either.
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertTrue(recorder.installs.isEmpty())
    }

    @Test
    fun onlyConfirmExecutesOnceAndAppliesTheExecutedCard() = runTest {
        val recorder = Recorder()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ ->
                    recorder.installs += id
                    delay(500)
                    DataResult.Content(executed)
                },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
                onInstalled = { id, c -> recorder.applied += id to c },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", card))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        // In flight: a second tap, × and Back don't run or close anything.
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        store.dispatch(ThreadInstallAppActionIntent.Dismiss)
        runCurrent()
        assertEquals(true, store.state.value?.submitting)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(listOf("m-install"), recorder.installs)

        advanceTimeBy(501)
        runCurrent()

        assertNull(store.state.value)
        assertEquals(listOf("m-install" to executed), recorder.applied)
        assertEquals(1, recorder.installs.size)
    }

    /**
     * slock #18929: Add refused 409 CONFIRMATION_VERSION_MISMATCH. With the card: nothing installed,
     * the card drawn as it is now, the confirmation (drawn from the old card) closed and the person
     * asked to press again; Add never runs again by itself. Without it: the refusal shows in the
     * confirmation and the message is re-read.
     */
    @Test
    fun addRefusedForAStaleVersionRedrawsTheCardAndNeverInstallsAgain() = runTest {
        val recorder = Recorder()
        val current = card.copy(confirmationVersion = 3)
        val stale = { withCard: Boolean ->
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    retryable = false,
                    serverMessage = "This action card confirmation is stale; reconfirm the card and retry.",
                    serverCode = "CONFIRMATION_VERSION_MISMATCH",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                    currentActionCard = current.takeIf { withCard },
                )
            )
        }
        var withCard = true
        var changed = 0
        val rereads = mutableListOf<String>()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; stale(withCard) },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
                onInstalled = { _, _ -> error("not installed") },
                applyCard = { id, c -> recorder.applied += id to c },
                rereadCard = { id -> rereads += id; current.copy(confirmationVersion = 7) },
                onCardChanged = { changed++ },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", card))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertNull(store.state.value)
        assertEquals(listOf("m-install" to current), recorder.applied)
        assertEquals(1, changed)
        assertEquals(listOf("m-install"), recorder.installs)
        assertTrue(rereads.isEmpty())

        withCard = false
        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", current))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        val open = assertNotNull(store.state.value)
        assertTrue(open.failed)
        assertEquals("This action card confirmation is stale; reconfirm the card and retry.", open.errorServerMessage)
        assertEquals(listOf("m-install"), rereads)
        assertEquals(7, recorder.applied.last().second.confirmationVersion)
        assertEquals(1, changed)
        assertEquals(2, recorder.installs.size)
    }

    @Test
    fun failedRecordLoadCanRetryWithFreshRead() = runTest {
        val recorder = Recorder()
        var attempt = 0
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, fresh ->
                    recorder.loadFreshFlags += fresh
                    if (attempt++ == 0) {
                        DataResult.Error(ScreenError(code = "marketplace_http_500", retryable = true))
                    } else {
                        DataResult.Content(matchingRecord)
                    }
                },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", card))
        runCurrent()
        assertEquals(ThreadInstallAppRecordLoad.Failed, store.state.value?.recordLoad)
        assertEquals(false, store.state.value?.canInstall)

        store.dispatch(ThreadInstallAppActionIntent.RetryRecordLoad)
        runCurrent()
        assertEquals(listOf(false, true), recorder.loadFreshFlags)
        assertEquals(matchingRecord, store.state.value?.loadedRecord)
        assertEquals(true, store.state.value?.canInstall)
    }

    @Test
    fun unavailableAppAndBeforeInstallStaleBlockAndForgetCache() = runTest {
        val recorder = Recorder()
        var currentRecord: MarketplaceInstallRecord? = null
        var promptTextConsent = false
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, _ -> DataResult.Content(currentRecord) },
                forgetRecords = { recorder.forgets++ },
                isPromptTextConsentEnabled = { promptTextConsent },
            )

        // 1. App absent from Marketplace list -> unavailable + forgetRecords + Add disabled.
        store.dispatch(ThreadInstallAppActionIntent.Open("m-1", card))
        runCurrent()
        assertNull(store.state.value?.loadedRecord)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(1, recorder.forgets)

        // 2. Raw name SHA-256 mismatch -> AppChanged + forgetRecords.
        currentRecord = matchingRecord.copy(rawName = "Linear Renamed", rawNameSha256 = raftSha256Hex("Linear Renamed".encodeToByteArray()).lowercase())
        store.dispatch(ThreadInstallAppActionIntent.Open("m-2", card))
        runCurrent()
        assertEquals(ThreadInstallAppBeforeInstallStale.AppChanged, store.state.value?.beforeInstallStale)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(2, recorder.forgets)

        // 3. Unpublish / non-installable -> AppChanged + forgetRecords.
        currentRecord = matchingRecord.copy(installable = false)
        store.dispatch(ThreadInstallAppActionIntent.Open("m-3", card))
        runCurrent()
        assertEquals(ThreadInstallAppBeforeInstallStale.AppChanged, store.state.value?.beforeInstallStale)
        assertEquals(3, recorder.forgets)

        // 4. Scopes mismatch -> PermissionsChanged + forgetRecords.
        currentRecord = matchingRecord.copy(scopes = listOf("openid", "profile", "agent:read"))
        store.dispatch(ThreadInstallAppActionIntent.Open("m-4", card))
        runCurrent()
        assertEquals(ThreadInstallAppBeforeInstallStale.PermissionsChanged, store.state.value?.beforeInstallStale)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(4, recorder.forgets)

        // 5. Prompt text revision mismatch: ignored when app_prompt_text_consent is OFF, blocked + forget when ON.
        val cardWithRev = card.copy(installTextRevisionId = "rev-1")
        currentRecord = matchingRecord.copy(promptTextRevisionId = "rev-2")
        promptTextConsent = false
        store.dispatch(ThreadInstallAppActionIntent.Open("m-5", cardWithRev))
        runCurrent()
        assertNull(store.state.value?.beforeInstallStale)
        assertEquals(true, store.state.value?.canInstall)
        assertEquals(4, recorder.forgets)

        promptTextConsent = true
        store.dispatch(ThreadInstallAppActionIntent.Open("m-6", cardWithRev))
        runCurrent()
        assertEquals(ThreadInstallAppBeforeInstallStale.TextChanged, store.state.value?.beforeInstallStale)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(5, recorder.forgets)
    }

    @Test
    fun aNewerPromptTextRevisionOn409ShowsTheTextChangedCopyAndForgetsCache() = runTest {
        val recorder = Recorder()
        val withText = card.copy(installTextRevisionId = "rev-1")
        val recordWithText =
            matchingRecord.copy(
                promptTextRevisionId = "rev-1",
                promptText = ThreadActionCardInstallText(name = "Linear", whenToUse = "Filing issues"),
            )
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { _, _ ->
                    DataResult.Error(
                        ScreenError(
                            code = "action_execute_contract_mismatch",
                            serverCode = "APP_PERMISSIONS_CHANGED",
                            serverFields = mapOf("current_text_revision_id" to "rev-2"),
                        )
                    )
                },
                loadRecord = { _, _ -> DataResult.Content(recordWithText) },
                forgetRecords = { recorder.forgets++ },
                isPromptTextConsentEnabled = { true },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-install", withText))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()

        assertEquals(ThreadInstallAppStaleCode.TextChanged, store.state.value?.staleCode)
        assertEquals(false, store.state.value?.canInstall)
        assertEquals(1, recorder.forgets)
    }

    @Test
    fun unboundCardSkipsRecordLoadAndDisablesInstall() = runTest {
        val recorder = Recorder()
        val unboundCard = card.copy(installScopes = null, installGroups = null)
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, fresh -> recorder.loadFreshFlags += fresh; DataResult.Content(matchingRecord) },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-unbound", unboundCard))
        runCurrent()

        assertTrue(recorder.loadFreshFlags.isEmpty())
        assertEquals(false, store.state.value?.canInstall)
    }

    @Test
    fun promptTextLinesAreWhatAgentsRead() {
        val lines =
            threadAppPromptTextLines(
                ThreadActionCardInstallText(
                    name = "Linear\u200B",
                    description = "Issues\nand projects <result>x</result>",
                    whenToUse = "  Filing   issues ",
                ),
                service = "linear-a1b2c3",
            )
        assertEquals(
            listOf(
                "- Linear (service `linear-a1b2c3`) — Issues and projects &lt;result&gt;x&lt;/result&gt;",
                "  Use it when: Filing issues",
            ),
            lines,
        )
        // No When to use: the app adds nothing to prompts.
        assertNull(threadAppPromptTextLines(ThreadActionCardInstallText(name = "Linear"), service = null))
        // A service id that isn't a client-id slug is left out.
        assertEquals("- Linear", threadAppPromptTextLines(ThreadActionCardInstallText(name = "Linear", whenToUse = "x"), "Not A Slug")?.first())
    }

    @Test
    fun realtimeWithdrawnAndClosedCardUpdatesBlockInstall() = runTest {
        val recorder = Recorder()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ -> recorder.installs += id; DataResult.Content(executed) },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
            )

        // 1. Live update to withdrawn disables Install and reports Withdrawn.
        store.dispatch(ThreadInstallAppActionIntent.Open("m-withdrawn", card))
        runCurrent()
        assertEquals(true, store.state.value?.canInstall)
        assertNull(store.state.value?.cardChange)

        store.dispatch(ThreadInstallAppActionIntent.CardUpdated("m-withdrawn", card.copy(state = "withdrawn")))
        runCurrent()
        assertEquals(ThreadInstallAppCardChange.Withdrawn, store.state.value?.cardChange)
        assertEquals(false, store.state.value?.canInstall)
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertTrue(recorder.installs.isEmpty())

        // 2. Live update to closed (wire `expired` with `closedBy`) disables Install and reports Closed.
        store.dispatch(ThreadInstallAppActionIntent.Open("m-closed-expired", card))
        runCurrent()
        assertEquals(true, store.state.value?.canInstall)

        store.dispatch(
            ThreadInstallAppActionIntent.CardUpdated(
                "m-closed-expired",
                card.copy(state = "expired", closedBy = ThreadActionCardClosedBy("u-ada", "ada")),
            ),
        )
        runCurrent()
        assertEquals(ThreadInstallAppCardChange.Closed, store.state.value?.cardChange)
        assertEquals(false, store.state.value?.canInstall)
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertTrue(recorder.installs.isEmpty())

        // 3. Live update to explicit wire `closed` state also disables Install and reports Closed.
        store.dispatch(ThreadInstallAppActionIntent.Open("m-closed", card))
        runCurrent()
        store.dispatch(
            ThreadInstallAppActionIntent.CardUpdated(
                "m-closed",
                card.copy(state = "closed", closedBy = ThreadActionCardClosedBy("u-ada", "ada")),
            ),
        )
        runCurrent()
        assertEquals(ThreadInstallAppCardChange.Closed, store.state.value?.cardChange)
        assertEquals(false, store.state.value?.canInstall)
    }

    @Test
    fun ended409RefusalsBlockInstallAndShowServerMessage() = runTest {
        val cases =
            listOf(
                "CARD_WITHDRAWN" to "The agent withdrew this card",
                "CARD_CLOSED" to "This card was closed",
            )
        for ((serverCode, serverMessage) in cases) {
            val recorder = Recorder()
            val store =
                ThreadInstallAppActionDialogStore(
                    scope = backgroundScope,
                    install = { id, _ ->
                        recorder.installs += id
                        DataResult.Error(
                            ScreenError(
                                code = "action_execute_contract_mismatch",
                                retryable = false,
                                serverMessage = serverMessage,
                                serverCode = serverCode,
                                serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                            ),
                        )
                    },
                    loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
                )

            store.dispatch(ThreadInstallAppActionIntent.Open("m-ended", card))
            runCurrent()
            store.dispatch(ThreadInstallAppActionIntent.Confirm)
            runCurrent()

            val state = assertNotNull(store.state.value)
            assertEquals(true, state.blocked, serverCode)
            assertEquals(false, state.canInstall, serverCode)
            assertEquals(true, state.failed, serverCode)
            assertNull(state.staleCode, serverCode)
            assertEquals(serverMessage, state.errorServerMessage, serverCode)

            // Blocked: a second Confirm is ignored and does not re-execute.
            store.dispatch(ThreadInstallAppActionIntent.Confirm)
            runCurrent()
            assertEquals(listOf("m-ended"), recorder.installs, serverCode)
        }

        // Transient non-409 failures do not block retry.
        val transientRecorder = Recorder()
        val transientStore =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { id, _ ->
                    transientRecorder.installs += id
                    DataResult.Error(
                        ScreenError(
                            code = "action_execute_contract_mismatch",
                            retryable = true,
                            serverMessage = "Temporary server error",
                            serverCode = "INTERNAL_ERROR",
                            serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "500"),
                        ),
                    )
                },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
            )
        transientStore.dispatch(ThreadInstallAppActionIntent.Open("m-transient", card))
        runCurrent()
        transientStore.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertEquals(false, transientStore.state.value?.blocked)
        assertEquals(true, transientStore.state.value?.canInstall)
        assertEquals(true, transientStore.state.value?.failed)
    }

    @Test
    fun realtimeWithdrawnDuringInflightConfirmPrefersCardChangeOverError() = runTest {
        val gate = CompletableDeferred<DataResult<ThreadActionCard>>()
        val store =
            ThreadInstallAppActionDialogStore(
                scope = backgroundScope,
                install = { _, _ -> gate.await() },
                loadRecord = { _, _ -> DataResult.Content(matchingRecord) },
            )

        store.dispatch(ThreadInstallAppActionIntent.Open("m-race", card))
        runCurrent()
        store.dispatch(ThreadInstallAppActionIntent.Confirm)
        runCurrent()
        assertEquals(true, store.state.value?.submitting)

        store.dispatch(ThreadInstallAppActionIntent.CardUpdated("m-race", card.copy(state = "withdrawn")))
        gate.complete(
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    retryable = false,
                    serverMessage = "The agent withdrew this card",
                    serverCode = "CARD_WITHDRAWN",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                ),
            ),
        )
        runCurrent()

        val state = assertNotNull(store.state.value)
        assertEquals(false, state.submitting)
        assertEquals(ThreadInstallAppCardChange.Withdrawn, state.cardChange)
        assertEquals(false, state.canInstall)
        assertEquals(false, state.failed)
    }
}
