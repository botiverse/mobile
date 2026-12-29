package build.raft.app

import build.raft.app.data.AuthSessionClearReason
import build.raft.app.data.AuthSessionEvent
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageViewer
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.SettingsComputerCreatorSnapshot
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedComputersServerSlice
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersRuntimeAccountUsageOwnerTracker
import build.raft.app.members.changesRuntimeAccountUsageOwner
import build.raft.app.members.clearsRuntimeAccountUsageOwnerImmediately
import build.raft.app.members.membersAgentCanEditMachineResource
import build.raft.app.members.membersAgentRuntimeUsageCanViewMachine
import build.raft.app.members.membersAgentRuntimeUsageKey
import build.raft.app.members.membersAgentShouldLoadRuntimeModels
import build.raft.app.members.membersRuntimeAccountUsageKey
import build.raft.app.members.membersRuntimeUsageStatusVariant
import build.raft.app.members.offersRuntimeAccountUsage
import build.raft.app.members.runtimeAccountUsageNeedsAttention
import build.raft.app.members.shownRuntimeAccountUsage
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.model.ServerId
import build.raft.app.thread.key
import build.raft.designsystem.components.RaftStatusVariant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async

class MembersAgentRuntimeUsageTest {
    private val owner = SharedComputersOwner("https://api.example", "user-1", "gen-1")

    @Test
    fun noReadSubjectWithoutAccessIdentityServerMachineOrSupportedRuntime() {
        val access = access(owner, "s1")
        assertNull(membersRuntimeAccountUsageKey(null, "claude", "m1"))
        assertNull(membersRuntimeAccountUsageKey(access(null, "s1"), "claude", "m1"))
        assertNull(membersRuntimeAccountUsageKey(access(owner, null), "claude", "m1"))
        assertNull(membersRuntimeAccountUsageKey(access(owner, " "), "claude", "m1"))
        assertNull(membersRuntimeAccountUsageKey(access, "claude", null))
        assertNull(membersRuntimeAccountUsageKey(access, "claude", "  "))
        assertNull(membersRuntimeAccountUsageKey(access, "builtin", "m1"))
        val key = membersRuntimeAccountUsageKey(access, "kimi-sdk", " m1 ")
        assertEquals(RuntimeAccountUsageProvider.Kimi, key?.provider)
        assertEquals("m1", key?.machineId)
        assertEquals("s1", key?.serverId)
    }

    @Test
    fun switchingIdentityServerOrMachineChangesTheReadSubject() {
        val base = membersRuntimeAccountUsageKey(access(owner, "s1"), "claude", "m1")
        // The chip's state and LaunchedEffect are keyed on this value, so any change resets the
        // shown content and cancels the old read before it can backfill.
        assertNotEquals(base, membersRuntimeAccountUsageKey(access(owner.copy(accountId = "user-2"), "s1"), "claude", "m1"))
        assertNotEquals(base, membersRuntimeAccountUsageKey(access(owner.copy(sessionGeneration = "gen-2"), "s1"), "claude", "m1"))
        assertNotEquals(base, membersRuntimeAccountUsageKey(access(owner, "s2"), "claude", "m1"))
        assertNotEquals(base, membersRuntimeAccountUsageKey(access(owner, "s1"), "claude", "m2"))
        assertNotEquals(base, membersRuntimeAccountUsageKey(access(owner, "s1"), "codex", "m1"))
        assertEquals(base, membersRuntimeAccountUsageKey(access(owner, "s1"), "claude", "m1"))
    }

    @Test
    fun runtimeUsageStatusDotMatchesWebHealthSemantics() {
        assertNull(membersRuntimeUsageStatusVariant(offered = false, attention = false))
        assertEquals(RaftStatusVariant.Success, membersRuntimeUsageStatusVariant(offered = true, attention = false))
        assertEquals(RaftStatusVariant.Warning, membersRuntimeUsageStatusVariant(offered = true, attention = true))
    }

    @Test
    fun entryIsOfferedOnlyAfterANon403Read() {
        assertFalse(null.offersRuntimeAccountUsage())
        assertFalse(RuntimeAccountUsageLoad.Forbidden.offersRuntimeAccountUsage())
        assertTrue(RuntimeAccountUsageLoad.Failed("server_unavailable", true).offersRuntimeAccountUsage())
        assertTrue(RuntimeAccountUsageLoad.Loaded(RuntimeAccountUsageRead.Missing).offersRuntimeAccountUsage())
        assertFalse(RuntimeAccountUsageLoad.Forbidden.runtimeAccountUsageNeedsAttention())
    }

    @Test
    fun aReadForAnIdentityThatIsNoLongerSignedInShowsNothing() {
        assertNull(RuntimeAccountUsageLoad.Superseded.shownRuntimeAccountUsage())
        assertFalse(RuntimeAccountUsageLoad.Superseded.offersRuntimeAccountUsage())
        assertFalse(RuntimeAccountUsageLoad.Superseded.runtimeAccountUsageNeedsAttention())
        val loaded = RuntimeAccountUsageLoad.Loaded(RuntimeAccountUsageRead.Missing)
        assertEquals(loaded, loaded.shownRuntimeAccountUsage())
        assertEquals(RuntimeAccountUsageLoad.Forbidden, RuntimeAccountUsageLoad.Forbidden.shownRuntimeAccountUsage())
    }

    @Test
    fun finishedReadThenAccountSwitchNeverLetsTheOldCardOpen() = runPortableCoroutineTest<Unit> {
        // Account A reads usage and the page stays composed; then the user switches to B.
        val accountB = owner.copy(accountId = "user-2", sessionGeneration = "gen-b")
        var signedIn: SharedComputersOwner? = owner
        val resolveGate = CompletableDeferred<Unit>()
        var gateResolves = false
        val tracker = MembersRuntimeAccountUsageOwnerTracker {
            if (gateResolves) resolveGate.await()
            signedIn
        }
        val usage = SharedRuntimeAccountUsageStore(
            client = RaftComputersApiClient(UsageOkApi()),
            currentIdentity = { signedIn },
            clock = { 0L }
        )
        tracker.refresh()
        val keyA = membersRuntimeAccountUsageKey(access(tracker.owner.value, "s1"), "claude", "m1")!!
        assertIs<RuntimeAccountUsageLoad.Loaded>(usage.read(keyA))

        signedIn = accountB
        gateResolves = true
        val switching = async(start = CoroutineStart.UNDISPATCHED) {
            tracker.onAuthSessionEvent(AuthSessionEvent.Authenticated(generation = 2))
        }
        // Before B is even resolved the owner is gone, so the chip's key is null: the loaded A
        // state is dropped (state is keyed on the key) and the entry is not offered.
        assertNull(tracker.owner.value)
        assertNull(membersRuntimeAccountUsageKey(access(tracker.owner.value, "s1"), "claude", "m1"))
        resolveGate.complete(Unit)
        switching.await()

        val keyB = membersRuntimeAccountUsageKey(access(tracker.owner.value, "s1"), "claude", "m1")!!
        assertEquals(accountB, keyB.owner)
        assertNotEquals(keyA, keyB)
        // B never sees A's cached usage, and A's key is refused outright now.
        assertNull(usage.peek(keyB))
        assertEquals(RuntimeAccountUsageLoad.Superseded, usage.read(keyA))
    }

    @Test
    fun tokenRotationKeepsTheOwnerAndOtherAuthEventsReResolveIt() = runPortableCoroutineTest<Unit> {
        var signedIn: SharedComputersOwner? = owner
        val tracker = MembersRuntimeAccountUsageOwnerTracker { signedIn }
        tracker.refresh()
        assertFalse(AuthSessionEvent.TokensRotated(generation = 1).changesRuntimeAccountUsageOwner())
        signedIn = owner.copy(sessionGeneration = "gen-2")
        tracker.onAuthSessionEvent(AuthSessionEvent.TokensRotated(generation = 1))
        assertEquals(owner, tracker.owner.value)
        assertTrue(AuthSessionEvent.BindingMetadataChanged(generation = 2).changesRuntimeAccountUsageOwner())
        assertFalse(AuthSessionEvent.BindingMetadataChanged(generation = 2).clearsRuntimeAccountUsageOwnerImmediately())
        signedIn = null
        tracker.onAuthSessionEvent(AuthSessionEvent.BindingMetadataChanged(generation = 2))
        assertNull(tracker.owner.value)
    }

    @Test
    fun bindingMetadataChangedWithSameOwnerNeverFlashesNull() = runPortableCoroutineTest<Unit> {
        var signedIn: SharedComputersOwner? = owner
        val resolveGate = CompletableDeferred<Unit>()
        var gateResolves = false
        val tracker = MembersRuntimeAccountUsageOwnerTracker {
            if (gateResolves) resolveGate.await()
            signedIn
        }
        tracker.refresh()
        assertEquals(owner, tracker.owner.value)

        // Foreground return metadata refreshes (auth/me, appearance catch-up) emit BindingMetadataChanged
        // without changing the signed-in account: owner must never flash null mid-resolve and cancel an
        // active runtime OAuth sign-in dialog.
        gateResolves = true
        val refreshing = async(start = CoroutineStart.UNDISPATCHED) {
            tracker.onAuthSessionEvent(AuthSessionEvent.BindingMetadataChanged(generation = 2))
        }
        assertEquals(owner, tracker.owner.value)
        resolveGate.complete(Unit)
        refreshing.await()
        assertEquals(owner, tracker.owner.value)

        // Sign-out (Cleared) still clears the owner immediately before resolve completes.
        val clearGate = CompletableDeferred<Unit>()
        var blockClearResolve = false
        val clearTracker = MembersRuntimeAccountUsageOwnerTracker {
            if (blockClearResolve) clearGate.await()
            signedIn
        }
        clearTracker.refresh()
        assertEquals(owner, clearTracker.owner.value)
        signedIn = null
        blockClearResolve = true
        val clearing = async(start = CoroutineStart.UNDISPATCHED) {
            clearTracker.onAuthSessionEvent(AuthSessionEvent.Cleared(generation = 3, reason = AuthSessionClearReason.Logout))
        }
        assertNull(clearTracker.owner.value)
        clearGate.complete(Unit)
        clearing.await()
        assertNull(clearTracker.owner.value)
    }

    @Test
    fun applyShellRuntimeAccountUsageAuthEventRefreshesMetadataInPlaceAndClearsOnAuthChange() = runPortableCoroutineTest<Unit> {
        val actions = mutableListOf<String>()
        applyShellRuntimeAccountUsageAuthEvent(
            event = AuthSessionEvent.TokensRotated(generation = 1),
            clearImmediateAndRead = { actions += "clear" },
            refreshInPlace = { actions += "refresh" },
        )
        assertEquals(emptyList(), actions)

        applyShellRuntimeAccountUsageAuthEvent(
            event = AuthSessionEvent.BindingMetadataChanged(generation = 2),
            clearImmediateAndRead = { actions += "clear" },
            refreshInPlace = { actions += "refresh" },
        )
        assertEquals(listOf("refresh"), actions)

        applyShellRuntimeAccountUsageAuthEvent(
            event = AuthSessionEvent.Authenticated(generation = 3),
            clearImmediateAndRead = { actions += "clear" },
            refreshInPlace = { actions += "refresh" },
        )
        applyShellRuntimeAccountUsageAuthEvent(
            event = AuthSessionEvent.Cleared(generation = 4, reason = AuthSessionClearReason.Logout),
            clearImmediateAndRead = { actions += "clear" },
            refreshInPlace = { actions += "refresh" },
        )
        assertEquals(listOf("refresh", "clear", "clear"), actions)
    }

    @Test
    fun agentRuntimeUsageChipKeyFailsClosedWithoutMachineUsageAuthority() {
        val memberViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = false)
        val adminViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = true)

        // Unknown viewer fails closed even with owner + server + machine.
        val noViewer = MembersRuntimeAccountUsageAccess(store = store, owner = owner, serverId = "s1", viewer = null)
        assertFalse(membersAgentRuntimeUsageCanViewMachine(noViewer, "m1"))
        assertNull(membersAgentRuntimeUsageKey(noViewer, "claude", "m1"))

        // Owner/admin (canEditMachines) is allowed even before computersState finishes loading.
        val adminAccess = MembersRuntimeAccountUsageAccess(store = store, owner = owner, serverId = "s1", viewer = adminViewer)
        assertTrue(membersAgentRuntimeUsageCanViewMachine(adminAccess, "m1"))
        assertEquals(RuntimeAccountUsageProvider.Claude, membersAgentRuntimeUsageKey(adminAccess, "claude", "m1")?.provider)
        assertNull(membersAgentRuntimeUsageKey(adminAccess, "builtin", "m1"))

        // Plain member without loaded machine slice fails closed (no 403 probe).
        val memberAccess = MembersRuntimeAccountUsageAccess(store = store, owner = owner, serverId = "s1", viewer = memberViewer)
        assertFalse(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = null))
        assertNull(membersAgentRuntimeUsageKey(memberAccess, "claude", "m1", computersState = null))

        // Plain member on someone else's Computer is refused (no 403 probe).
        val otherMachine = sampleMachine(id = "m1", attachedByCurrentUser = false, creatorUserId = "user-other")
        val otherState = computersState("s1", otherMachine)
        assertFalse(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = otherState))
        assertNull(membersAgentRuntimeUsageKey(memberAccess, "claude", "m1", computersState = otherState))

        // Plain member who attached the Computer is allowed.
        val attachedState = computersState("s1", sampleMachine(id = "m1", attachedByCurrentUser = true, creatorUserId = "user-other"))
        assertTrue(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = attachedState))
        assertEquals("m1", membersAgentRuntimeUsageKey(memberAccess, "claude", "m1", computersState = attachedState)?.machineId)

        // Legacy registrant (`machines.userId` / `creatorUserId`) without live Computer attachment
        // (`attachedByCurrentUser == false` and `creator == null`) is refused by slock with 403
        // and must fail closed.
        val registrantOnlyState = computersState("s1", sampleMachine(id = "m1", attachedByCurrentUser = false, creatorUserId = "user-1"))
        assertFalse(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = registrantOnlyState))
        assertNull(membersAgentRuntimeUsageKey(memberAccess, "codex", "m1", computersState = registrantOnlyState))

        // Adopted Computer: another user is the live attacher (`creator.id`), even though `creatorUserId` is me.
        val adoptedByOtherState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    attachedByCurrentUser = false,
                    creatorUserId = "user-1",
                    creator = SettingsComputerCreatorSnapshot(id = "user-other", name = "u2", displayName = "U2", avatarUrl = null),
                ),
            )
        assertFalse(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = adoptedByOtherState))
        assertNull(membersAgentRuntimeUsageKey(memberAccess, "claude", "m1", computersState = adoptedByOtherState))

        // Live Computer attacher identified via `creator.id` is allowed even when `creatorUserId` is someone else.
        val creatorSnapshotState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    attachedByCurrentUser = false,
                    creatorUserId = "user-other",
                    creator = SettingsComputerCreatorSnapshot(id = "user-1", name = "u1", displayName = "U1", avatarUrl = null),
                ),
            )
        assertTrue(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = creatorSnapshotState))
        assertEquals("m1", membersAgentRuntimeUsageKey(memberAccess, "codex", "m1", computersState = creatorSnapshotState)?.machineId)

        // Account-switch race: stale computersState belonging to Account A must never authorize Account B.
        val staleOwnerState =
            SharedComputersState(
                owner = owner.copy(accountId = "user-prev", sessionGeneration = "gen-prev"),
                serverSlices = attachedState.serverSlices,
            )
        assertFalse(membersAgentRuntimeUsageCanViewMachine(memberAccess, "m1", computersState = staleOwnerState))
        assertNull(membersAgentRuntimeUsageKey(memberAccess, "claude", "m1", computersState = staleOwnerState))

        // Explicit test override takes precedence in both directions.
        val deniedOverride =
            MembersRuntimeAccountUsageAccess(
                store = store,
                owner = owner,
                serverId = "s1",
                viewer = adminViewer,
                canViewMachine = { _, _ -> false },
            )
        assertFalse(membersAgentRuntimeUsageCanViewMachine(deniedOverride, "m1"))
        assertNull(membersAgentRuntimeUsageKey(deniedOverride, "claude", "m1"))

        val allowedOverride =
            MembersRuntimeAccountUsageAccess(
                store = store,
                owner = owner,
                serverId = "s1",
                viewer = null,
                canViewMachine = { server, machine -> server == "s1" && machine == "m1" },
            )
        assertTrue(membersAgentRuntimeUsageCanViewMachine(allowedOverride, "m1"))
        assertEquals("m1", membersAgentRuntimeUsageKey(allowedOverride, "claude", "m1")?.machineId)
    }

    @Test
    fun canEditMachineResourceHonorsControlledByCurrentUserAndFailsClosedOnStaleState() {
        val memberViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = false)
        val adminViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = true)

        // Explicit server `controlledByCurrentUser = true` grants access even when older fields are absent.
        val controlledTrueState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    attachedByCurrentUser = false,
                    creatorUserId = "user-other",
                    controlledByCurrentUser = true,
                ),
            )
        assertTrue(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = controlledTrueState,
            ),
        )

        // Explicit server `controlledByCurrentUser = false` refuses non-admin viewers even if legacy
        // fields disagree, while admins (`canEditMachines = true`) are still allowed.
        val controlledFalseState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    attachedByCurrentUser = true,
                    creatorUserId = "user-1",
                    creator = SettingsComputerCreatorSnapshot(id = "user-1", name = "u1", displayName = "U1", avatarUrl = null),
                    controlledByCurrentUser = false,
                ),
            )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = controlledFalseState,
            ),
        )
        assertTrue(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = adminViewer,
                owner = owner,
                computersState = controlledFalseState,
            ),
        )

        // Account-switch race: stale `computersState.owner` fails closed even when an explicit
        // `computer` snapshot (e.g., from AgentProfileV2) is also passed.
        val attachedMachine = sampleMachine(id = "m1", attachedByCurrentUser = true, creatorUserId = "user-1")
        val staleOwnerState =
            SharedComputersState(
                owner = owner.copy(accountId = "user-prev", sessionGeneration = "gen-prev"),
                serverSlices = mapOf("s1" to SharedComputersServerSlice(machines = listOf(attachedMachine))),
            )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = staleOwnerState,
                computer = attachedMachine,
            ),
        )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = null,
                computersState = staleOwnerState,
                computer = attachedMachine,
            ),
        )

        // Direct `computer` fallback rejects mismatched machine ids.
        val otherMachine = sampleMachine(id = "m-other", attachedByCurrentUser = true, creatorUserId = "user-1")
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = null,
                computer = otherMachine,
            ),
        )

        // Unloaded computersState fails closed for non-admin, while admin is allowed immediately.
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = null,
            ),
        )
        assertTrue(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = adminViewer,
                owner = owner,
                computersState = null,
            ),
        )

        // Revoked Computer (`isComputer = false, controlledByCurrentUser = false`) refuses non-admin,
        // allows admin.
        val revokedState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    isComputer = false,
                    attachedByCurrentUser = false,
                    creatorUserId = "user-1",
                    controlledByCurrentUser = false,
                ),
            )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = revokedState,
            ),
        )
        assertTrue(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = adminViewer,
                owner = owner,
                computersState = revokedState,
            ),
        )

        // Raw daemon registered by member (`isComputer = false`, only legacy `creatorUserId` matches)
        // refuses non-admin, allows admin.
        val rawDaemonState =
            computersState(
                "s1",
                sampleMachine(
                    id = "m1",
                    isComputer = false,
                    attachedByCurrentUser = false,
                    creatorUserId = "user-1",
                    creator = null,
                    controlledByCurrentUser = null,
                ),
            )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = rawDaemonState,
            ),
        )
        assertTrue(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = adminViewer,
                owner = owner,
                computersState = rawDaemonState,
            ),
        )

        // Loaded snapshot (`hasSnapshot = true`) proving the machine was deleted must not fall back
        // to a stale `computer` parameter.
        val deletedSnapshotState =
            SharedComputersState(
                owner = owner,
                serverSlices = mapOf("s1" to SharedComputersServerSlice(machines = emptyList(), hasSnapshot = true)),
            )
        assertFalse(
            membersAgentCanEditMachineResource(
                serverId = "s1",
                machineId = "m1",
                viewer = memberViewer,
                owner = owner,
                computersState = deletedSnapshotState,
                computer = attachedMachine,
            ),
        )
    }

    @Test
    fun shouldLoadRuntimeModelsGatesOnMachineAuthorityAndSuppressesBlockedRetries() {
        val key = "m1" to "claude"

        // Never sends without machine edit authority, even on forced retry.
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = false,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = emptySet(),
            ),
        )
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = false,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = true,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = emptySet(),
            ),
        )

        // Blank ids are rejected.
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = " ",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = emptySet(),
            ),
        )

        // Allowed for authorized viewers when unloaded, not in flight, and not 403-blocked.
        assertTrue(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = emptySet(),
            ),
        )

        // Suppresses duplicate / in-flight / 403-blocked automatic calls.
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = setOf(key),
                inFlightKeys = emptySet(),
                blockedKeys = emptySet(),
            ),
        )
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = emptySet(),
                inFlightKeys = setOf(key),
                blockedKeys = emptySet(),
            ),
        )
        assertFalse(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = false,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = setOf(key),
            ),
        )

        // Forced reload bypasses blockedKeys only when still authorized.
        assertTrue(
            membersAgentShouldLoadRuntimeModels(
                canEditMachine = true,
                serverId = "s1",
                machineId = "m1",
                runtime = "claude",
                force = true,
                loadedKeys = emptySet(),
                inFlightKeys = emptySet(),
                blockedKeys = setOf(key),
            ),
        )
    }

    private fun computersState(serverId: String, vararg machines: ComputerSummary): SharedComputersState =
        SharedComputersState(
            serverSlices = mapOf(serverId to SharedComputersServerSlice(machines = machines.toList()))
        )

    private fun sampleMachine(
        id: String,
        attachedByCurrentUser: Boolean,
        creatorUserId: String?,
        creator: SettingsComputerCreatorSnapshot? = null,
        controlledByCurrentUser: Boolean? = null,
        isComputer: Boolean = true,
    ): ComputerSummary =
        ComputerSummary(
            id = id,
            name = "Mac mini",
            status = ComputerStatus.Online,
            statusVersion = 1L,
            apiKeyPrefix = null,
            runtimes = listOf("claude", "codex"),
            daemonVersion = "1.0.0",
            computerVersion = "1.0.0",
            isComputer = isComputer,
            hostname = "mac-mini",
            os = "darwin",
            description = null,
            lastHeartbeat = null,
            createdAt = null,
            creatorUserId = creatorUserId,
            attachedByCurrentUser = attachedByCurrentUser,
            controlledByCurrentUser = controlledByCurrentUser,
            creator = creator,
        )

    private class UsageOkApi : RaftComputersApi {
        override suspend fun runtimeAccountUsage(serverId: ServerId, machineId: String, provider: String): HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"state":"fresh","snapshot":{"provider":"claude","accounts":[{"accountKey":"a","health":"ok","windows":[]}]}}"""
            )
        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse =
            error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse =
            error("unused")
    }

    private fun access(owner: SharedComputersOwner?, serverId: String?) =
        MembersRuntimeAccountUsageAccess(store = store, owner = owner, serverId = serverId)

    private fun loaded(stale: Boolean, account: RuntimeAccountUsageAccount) =
        RuntimeAccountUsageLoad.Loaded(
            RuntimeAccountUsageRead.Available(
                stale = stale,
                snapshot = RuntimeAccountUsageSnapshot(provider = "claude", collectedAt = null, accounts = listOf(account))
            )
        )

    private fun account(
        health: RuntimeAccountUsageHealth = RuntimeAccountUsageHealth.Ok,
        window: RuntimeAccountUsageWindow = window(RuntimeAccountUsageWindowStatus.Ok, 0.4)
    ) = RuntimeAccountUsageAccount("a", "Max", null, health, listOf(window))

    private fun window(status: RuntimeAccountUsageWindowStatus, ratio: Double?) =
        RuntimeAccountUsageWindow(id = "w", label = "5h", status = status, usedRatio = ratio, resetsAt = null)

    private companion object {
        // Never called in these pure tests; the access object only needs a store instance.
        val store = SharedRuntimeAccountUsageStore(
            currentIdentity = { null },
            client = RaftComputersApiClient(object : RaftComputersApi {
                override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
                override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
                override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
                override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
                override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
                override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
                override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse =
                    error("unused")
                override suspend fun deleteMachineWorkspace(
                    serverId: ServerId,
                    machineId: String,
                    directoryName: String
                ): HomeNetworkResponse = error("unused")
            })
        )
    }
}
