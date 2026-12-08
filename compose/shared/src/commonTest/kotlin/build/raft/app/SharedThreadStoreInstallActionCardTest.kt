package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MarketplaceInstallRecord
import build.raft.app.data.RaftIntegrationsActionsPushApiClient
import build.raft.app.data.ThreadActionCard
import build.raft.app.thread.ThreadInstallAppActionIntent
import build.raft.app.thread.ThreadInstallAppStaleCode
import build.raft.app.thread.dispatch
import build.raft.app.thread.threadInstallAppActionDialogStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `integration:install_marketplace_app` through [SharedThreadDataSource] (web InstallAppCardDialog):
 * the card's own commit never executes it; the confirmation's Install does, with nothing but the
 * card's state and confirmation version; a stale-card 409 keeps the server's code.
 */
class SharedThreadStoreInstallActionCardTest {
    private val linearHash = raftSha256Hex("Linear".encodeToByteArray()).lowercase()

    private fun installCard(bound: Boolean = true) =
        ThreadActionCard(
            type = "integration:install_marketplace_app",
            clientId = "app-linear",
            clientKey = "linear",
            clientName = "Linear",
            clientNameSha256 = linearHash,
            agentName = "lumen",
            scopes = listOf("openid"),
            installScopes = if (bound) listOf("openid", "profile") else null,
            installGroups = if (bound) emptyList() else null,
            genericApprovalAllowed = true,
            confirmationVersion = 4,
        )

    private val linearRecord =
        MarketplaceInstallRecord(
            id = "app-linear",
            clientKey = "linear",
            rawName = "Linear",
            displayName = "Linear",
            rawNameSha256 = linearHash,
            scopes = listOf("openid", "profile"),
            groups = emptyList(),
        )

    @Test
    fun installMarketplaceCardNeverExecutesFromTheCardButton() = runTest {
        val actionCardsApi = SharedThreadStoreMembersAndActionCardsTest.RecordingActionCardsApi()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = SharedThreadStoreTest.FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(SharedThreadStoreTest.sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                actionCardsApiClient = RaftIntegrationsActionsPushApiClient(actionCardsApi)
            )

        val result = dataSource.commitThreadActionCard(SharedThreadStoreTest.basePayload(), "m-install", installCard())

        assertTrue(result is DataResult.Error)
        assertEquals("action_card_install_confirm_required", result.error.code)
        assertTrue(actionCardsApi.calls.isEmpty())
    }

    @Test
    fun installMarketplaceConfirmationExecutesTheBoundCard() = runTest {
        val actionCardsApi = SharedThreadStoreMembersAndActionCardsTest.RecordingActionCardsApi()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = SharedThreadStoreTest.FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(SharedThreadStoreTest.sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                actionCardsApiClient = RaftIntegrationsActionsPushApiClient(actionCardsApi)
            )

        val unbound = dataSource.confirmInstallMarketplaceAppActionCard("m-install", installCard(bound = false))
        assertTrue(unbound is DataResult.Error)
        assertEquals("action_card_install_unbound", unbound.error.code)
        assertTrue(actionCardsApi.calls.isEmpty())

        val result = dataSource.confirmInstallMarketplaceAppActionCard("m-install", installCard())

        assertTrue(result is DataResult.Content)
        // web InstallAppCardDialog: no expected_* scopes; the server installs the set it bound.
        assertEquals(1, actionCardsApi.calls.size)
        val body =
            Json.parseToJsonElement(
                actionCardsApi.calls.single().substringAfter("execute body=")
            ) as JsonObject
        assertEquals("prepared", (body["expectedState"] as JsonPrimitive).content)
        assertEquals("4", (body["expectedConfirmationVersion"] as JsonPrimitive).content)
        assertEquals(setOf("expectedState", "expectedConfirmationVersion"), body.keys)
    }

    private fun dataSourceAnswering(storeScope: CoroutineScope, response: HomeNetworkResponse) =
        testSharedThreadDataSource(
            storeScope = storeScope,
            networkApi = SharedThreadStoreTest.FakeThreadApi(),
            sessionStore = InMemoryRaftAuthSessionStore(SharedThreadStoreTest.sampleSession()),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            actionCardsApiClient = RaftIntegrationsActionsPushApiClient(SharedThreadStoreMembersAndActionCardsTest.RecordingActionCardsApi(executeResponse = response))
        )

    @Test
    fun theServersStaleCardRefusalsBlockInstallWithTheirOwnCopy() = runTest {
        // botiverse/slock actionCardsService install refusals, as routes/actions.ts handleError sends
        // them (`{ error, errorCode }`). Read as `code`, they all fell to the generic failure with
        // Install still enabled.
        val refusals =
            mapOf(
                "APP_PERMISSIONS_CHANGED" to ThreadInstallAppStaleCode.PermissionsChanged,
                "MARKETPLACE_APP_CHANGED" to ThreadInstallAppStaleCode.AppChanged,
                "SCOPE_BINDING_CHANGED" to ThreadInstallAppStaleCode.ScopesChanged,
                "AGENT_BINDING_CHANGED" to ThreadInstallAppStaleCode.AgentChanged,
            )
        for ((errorCode, expected) in refusals) {
            var forgets = 0
            val store =
                threadInstallAppActionDialogStore(
                    scope = backgroundScope,
                    dataSource =
                        dataSourceAnswering(
                            backgroundScope,
                            HomeNetworkResponse(
                                code = 409,
                                bodyText = null,
                                errorBodyText = """{"error":"Marketplace app identity changed; prepare a fresh login request","errorCode":"$errorCode"}"""
                            )
                        ),
                    loadRecord = { _, _ -> DataResult.Content(linearRecord) },
                    forgetRecords = { forgets++ },
                    applyCard = { _, _ -> },
                    toastInstalled = {},
                    routeAuthRequired = { false },
                )
            store.dispatch(ThreadInstallAppActionIntent.Open("m-install", installCard()))
            store.state.first { it?.loadedRecord != null }
            store.dispatch(ThreadInstallAppActionIntent.Confirm)
            val state = store.state.first { it == null || (!it.submitting && (it.staleCode != null || it.failed)) }

            assertEquals(expected, state?.staleCode, errorCode)
            assertEquals(true to false, state?.blocked to state?.canInstall, errorCode)
            assertEquals(1, forgets, errorCode)
        }
    }

    @Test
    fun endedCard409RefusalsBlockInstallWithServerMessage() = runTest {
        val withdrawnMeta =
            """{"kind":"action-card","state":"withdrawn","withdrawnAt":"2026-12-08T04:00:00Z","action":{"type":"integration:install_marketplace_app"}}"""
        val closedMeta =
            """{"kind":"action-card","state":"expired","closedAt":"2026-12-08T04:01:00Z","closedBy":{"userId":"u-ada","handle":"ada"},"action":{"type":"integration:install_marketplace_app"}}"""
        val refusals =
            listOf(
                Triple("CARD_WITHDRAWN", "The agent withdrew this card", withdrawnMeta),
                Triple("CARD_CLOSED", "This card was closed", closedMeta),
            )
        for ((errorCode, serverMessage, meta) in refusals) {
            val actionCardsApi =
                SharedThreadStoreMembersAndActionCardsTest.RecordingActionCardsApi(
                    executeResponse =
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = null,
                            errorBodyText = """{"error":"$serverMessage","code":"$errorCode","errorCode":"$errorCode","metadata":$meta}""",
                        ),
                )
            val dataSource =
                testSharedThreadDataSource(
                    storeScope = backgroundScope,
                    networkApi = SharedThreadStoreTest.FakeThreadApi(),
                    sessionStore = InMemoryRaftAuthSessionStore(SharedThreadStoreTest.sampleSession()),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    actionCardsApiClient = RaftIntegrationsActionsPushApiClient(actionCardsApi),
                )
            val store =
                threadInstallAppActionDialogStore(
                    scope = backgroundScope,
                    dataSource = dataSource,
                    loadRecord = { _, _ -> DataResult.Content(linearRecord) },
                    applyCard = { _, _ -> },
                    toastInstalled = {},
                    routeAuthRequired = { false },
                )
            store.dispatch(ThreadInstallAppActionIntent.Open("m-install", installCard()))
            store.state.first { it?.loadedRecord != null }
            store.dispatch(ThreadInstallAppActionIntent.Confirm)
            val state = store.state.first { it == null || (!it.submitting && (it.staleCode != null || it.failed)) }

            assertNull(state?.staleCode, errorCode)
            assertEquals(true, state?.blocked, errorCode)
            assertFalse(state?.canInstall ?: true, errorCode)
            assertEquals(true, state?.failed, errorCode)
            assertEquals(serverMessage, state?.errorServerMessage, errorCode)

            // Blocked: pressing Confirm again does not send another execute request.
            store.dispatch(ThreadInstallAppActionIntent.Confirm)
            assertEquals(1, actionCardsApi.calls.size, errorCode)
        }
    }
}
