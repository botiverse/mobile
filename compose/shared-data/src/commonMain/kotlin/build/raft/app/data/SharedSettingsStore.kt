package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.KmmResourceLocaleRuntime
import build.raft.app.isConversationAccessLost
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ComputerPairingChangeKind
import build.raft.app.model.ComputerPairingChanged
import build.raft.app.model.ComputerRestartDone
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/** Destinations whose content belongs to the shell's selected server; they reload on a switch. */
@RaftCoreInternalApi val ServerScopedSettingsDestinations: Set<SharedSettingsDestination> =
    setOf(
        SharedSettingsDestination.Home,
        SharedSettingsDestination.Computers,
        SharedSettingsDestination.ComputerDetail,
        SharedSettingsDestination.Server,
        SharedSettingsDestination.Administration,
        SharedSettingsDestination.ConnectedApps,
        SharedSettingsDestination.Billing,
        // Notifications is not here: its server part (mute, push mode) is retired on an owner
        // change by the server-notification mutation guard and reloads when the page is reopened.
    )

/** Drops every server-owned projection, so nothing of the server the user left stays on screen. */
@RaftCoreInternalApi fun SharedSettingsState.withServerScopedContentCleared(): SharedSettingsState =
    copy(
        computers = ScreenLoadState.Loading,
        computerDetail = ScreenLoadState.Loading,
        server = ScreenLoadState.Loading,
        connectedApps = ScreenLoadState.Loading,
        billing = ScreenLoadState.Loading,
        refreshingDestinations = emptySet(),
        routeErrorCode = null,
        actionState = null,
        computerControl = SettingsComputerControlState(),
        addComputerDialog = null,
    )

enum class SharedSettingsDestination {
    Home,
    Account,
    Computers,
    ComputerDetail,
    Server,
    Administration,
    ConnectedApps,
    Billing,
    LanguageRegion,
    Appearance,
    Notifications,
    Mobile,
    Storage,
    About,
    OpenSourceLicenses,
    Developer,
    Diagnostics,
    Router
}

data class SharedSettingsRoute(
    val destination: SharedSettingsDestination = SharedSettingsDestination.Home,
    val itemId: String? = null
)

data class SharedSettingsState(
    val route: SharedSettingsRoute = SharedSettingsRoute(),
    val home: ScreenLoadState<SharedSettingsHomeSnapshot> = ScreenLoadState.Loading,
    val account: ScreenLoadState<AccountSettingsSnapshot> = ScreenLoadState.Loading,
    val computers: ScreenLoadState<SettingsComputersSnapshot> = ScreenLoadState.Loading,
    val computerDetail: ScreenLoadState<SettingsComputerDetailSnapshot> = ScreenLoadState.Loading,
    val server: ScreenLoadState<SettingsServerSnapshot> = ScreenLoadState.Loading,
    val connectedApps: ScreenLoadState<SettingsConnectedAppsSnapshot> = ScreenLoadState.Loading,
    val billing: ScreenLoadState<SettingsBillingSnapshot> = ScreenLoadState.Loading,
    val languageRegion: ScreenLoadState<SettingsLanguageRegionSnapshot> = ScreenLoadState.Loading,
    val appearance: ScreenLoadState<SettingsAppearanceSnapshot> = ScreenLoadState.Loading,
    val mobile: ScreenLoadState<SettingsMobileSnapshot> = ScreenLoadState.Loading,
    val storage: ScreenLoadState<SharedSettingsStorageSnapshot> = ScreenLoadState.Loading,
    val addComputerDialog: AddComputerDialogState? = null,
    val about: ScreenLoadState<SharedSettingsAboutSnapshot> = ScreenLoadState.Loading,
    val openSourceLicenses: ScreenLoadState<SharedSettingsOpenSourceLicensesSnapshot> = ScreenLoadState.Loading,
    val developer: ScreenLoadState<SharedSettingsDeveloperSnapshot> = ScreenLoadState.Loading,
    val diagnostics: ScreenLoadState<SharedSettingsDiagnosticsSnapshot> = ScreenLoadState.Loading,
    val refreshingDestinations: Set<SharedSettingsDestination> = emptySet(),
    val routeErrorCode: String? = null,
    val actionState: SharedSettingsActionState? = null,
    /** Restart / upgrade of the open managed Computer (web machineStore's per-machine operation state). */
    val computerControl: SettingsComputerControlState = SettingsComputerControlState(),
    /** The open "Verify it's you" dialog of a refused account action (SecondFactorStepUpCoordinator). */
    val secondFactorStepUp: SecondFactorStepUpDialogState? = null,
    val effect: SharedSettingsEffect? = null
)

enum class AddComputerStep { Type, Waiting, Connected }

enum class AddComputerType { Local, Cloud }

data class AddComputerDialogState(
    val step: AddComputerStep = AddComputerStep.Type,
    val machineType: AddComputerType = AddComputerType.Local,
    val name: String = "",
    val machineId: String? = null,
    val apiKeyPrefix: String? = null,
    /** The placeholder row the dialog registered; cleaned up when another row connects instead. */
    val registeredMachineId: String? = null,
    /** What the `raft-computer` connect commands are written for; null without a server slug. */
    val commandContext: SettingsComputerCommandContext? = null,
    /** The machine rows as they stood when the connect command was shown. */
    val baseline: List<AddComputerBaselineEntry> = emptyList(),
    /** "hostname — os" of the connected row. */
    val connectedDetail: String? = null,
    val connectedHostname: String? = null,
    val connectedRuntimes: List<String> = emptyList(),
    /** The connected Computer may not be the one just set up: Done waits for [confirmedMatch]. */
    val requiresConfirmation: Boolean = false,
    val confirmedMatch: Boolean = false,
    val errorMessage: String? = null,
    val screenError: ScreenError? = null,
    val permissionBlocker: PermissionBlocker? = null,
    val emptyReason: EmptyReason? = null,
    val registering: Boolean = false,
    val saving: Boolean = false,
    val canManage: Boolean = true,
    /**
     * Web `useAddsOwnComputer` (slock #20326): true when a non-admin member adds a Computer of
     * their own — the Add Computer dialog title says "Add a computer only you can use".
     */
    val addsOwnComputer: Boolean = false,
    val atLimit: Boolean = false,
    val computerCount: Int = 0,
    val maxComputers: Int = -1,
    val planDisplayName: String = "Free",
    /** "The terminal shows a code? Enter it here." under the command (AddComputerCode.kt). */
    val code: AddComputerCodeState = AddComputerCodeState(),
    /** The pairing the one-paste command carries, and what came of it (AddComputerPairing.kt). */
    val pairing: AddComputerPairingState = AddComputerPairingState(),
)

@RaftCoreInternalApi fun AddComputerDialogState.errorPresentationOrNull(): ErrorPresentation? =
    screenError?.errorPresentation()
        ?: permissionBlocker?.errorPresentation()
        ?: emptyReason?.errorPresentation()

data class SharedSettingsHomeSnapshot(
    val title: String = "Settings",
    val subtitle: String = "",
    val items: List<SharedSettingsNavItem> = emptyList()
)

data class SharedSettingsNavItem(
    val destination: SharedSettingsDestination,
    val title: String,
    val subtitle: String,
    val value: String? = null,
    val productVisible: Boolean = true
)

const val SETTINGS_STORAGE_TARGET_LOCAL_CACHE: String = "database"
const val SETTINGS_STORAGE_ROW_LOCAL_CACHE_DETAIL: String =
    "Messages, task metadata, and server snapshots stored on this device."
const val SETTINGS_STORAGE_FEEDBACK_LOCAL_CACHE_CLEARED: String =
    "Local cache cleared."

const val SETTINGS_STORAGE_TARGET_IN_APP_BROWSER: String = "inAppBrowser"
const val SETTINGS_STORAGE_ROW_IN_APP_BROWSER_DETAIL: String =
    "Cached web pages and cookies from websites opened in Raft."
const val SETTINGS_STORAGE_FEEDBACK_IN_APP_BROWSER_CLEARED: String =
    "In-app browser cache and cookies cleared."

data class SharedSettingsStorageSnapshot(
    /** Host-formatted fallback; [totalSizeBytes] wins when the host sends it. */
    val totalSizeLabel: String,
    val rows: List<SharedSettingsStorageRow>,
    val feedback: String? = null,
    val feedbackError: ErrorPresentation? = null,
    val totalSizeBytes: Long? = null
)

data class SharedSettingsStorageRow(
    val target: String,
    val title: String,
    val detail: String,
    /** Host-formatted fallback; [sizeBytes] wins when the host sends it. */
    val sizeLabel: String,
    val clearEnabled: Boolean = false,
    val clearInProgress: Boolean = false,
    val sizeBytes: Long? = null
)

data class SharedSettingsAboutSnapshot(
    val appName: String = "Raft",
    val versionLabel: String = "",
    val versionCodeLabel: String = "",
    val buildLabel: String = "",
    val sourceLabel: String = "",
    val packageName: String = "",
    val signedInUserLabel: String = "",
    val selectedServerLabel: String = "",
    val sessionStatusLabel: String = "",
    val socketStatusLabel: String = "",
    val notificationStatusLabel: String = "",
    val deviceLabel: String = "",
    val platformLabel: String = "",
    val sdkLabel: String = "",
    val installTimeLabel: String = "",
    val screenLabel: String = "",
    val densityLabel: String = "",
    val fontScaleLabel: String = "",
    val modelLabel: String = "",
    val buildTime: String = "",
    val gitCommit: String = ""
)

data class SharedSettingsOpenSourceLicensesSnapshot(
    val schemaVersion: Int = 1,
    val variant: String = "",
    val sourceConfiguration: String = "",
    val items: List<SharedSettingsOpenSourceLicenseItem> = emptyList()
)

data class SharedSettingsOpenSourceLicenseItem(
    val id: String,
    val group: String = "",
    val name: String,
    val version: String = "",
    val displayName: String = "",
    val licenseName: String,
    val licenseUrl: String = "",
    val sourceUrl: String = ""
)

data class SharedSettingsDeveloperSnapshot(
    val environmentKey: String = "",
    val environmentLabel: String = "",
    val apiBaseUrl: String = "",
    val socketBaseUrl: String = "",
    val webUrl: String = "",
    val updateCheck: SharedSettingsUpdateCheckSnapshot = SharedSettingsUpdateCheckSnapshot(),
    val options: List<SharedSettingsApiEnvironmentOption> = emptyList(),
    val feedback: String? = null
)

data class SharedSettingsUpdateCheckSnapshot(
    val supported: Boolean = false,
    val transactionState: SharedSettingsUpdateTransactionState = SharedSettingsUpdateTransactionState.Unknown,
    val transactionTargetVersionCode: Long = 0L,
    /**
     * Version name of [transactionTargetVersionCode] as the update transaction recorded it when the
     * update started from an offer ("1.38.0"). A transaction that downloads, prepares or waits to
     * install reports it even when the host skipped the network offer (Android: the Hands delta
     * patch downloading or patching) or restarted; blank when the host records none.
     */
    val transactionTargetVersionLabel: String = "",
    /** Release notes of [transactionTargetVersionCode] as the transaction recorded them; blank when none. */
    val transactionTargetChangelog: String = "",
    val transactionRetryable: Boolean = false,
    val statusLabel: String = "",
    val detail: String = "",
    val actionLabel: String = "",
    val updateAvailable: Boolean = false,
    val currentVersionLabel: String = "",
    val currentVersionCode: Long = 0L,
    val latestVersionLabel: String = "",
    val latestVersionCode: Long = 0L,
    val latestChangelog: String = "",
    val downloadUrl: String = "",
    val downloadProgressToken: String = "",
    val downloadSizesResolved: Boolean = false,
    val fullDownloadSizeBytes: Long = 0L,
    val patchDownloadSizeBytes: Long = 0L,
    val checkedAtLabel: String = "",
    val errorCode: String = "",
    val screenError: ScreenError? = null,
    /**
     * The store this update belongs to (`play`, `app_store`, `testflight`), either from a store
     * install's native in-app update bridge (Google Play) or from the store install-channel
     * lookup ([raftStoreUpdateCheckSnapshot]); blank for Hands APK builds.
     */
    val storeChannel: String = "",
    val forceUpdate: Boolean = false,
    val updatePriority: Int = 0,
    val stalenessDays: Int? = null,
    /** Effective update channel reported by the host (`main`, `beta`, server-configured early-access channel, `play`, etc.). */
    val updateChannel: String = "",
    /** True when the host supports runtime switching between `main` and the Early access channel (Android direct APK). */
    val updateChannelSwitchSupported: Boolean = false,
    /** Optional external early-access enrollment kind (`google_play_beta`, `ios_testflight_join`, `ios_testflight_active`). */
    val earlyAccessGuideKind: String = "",
    /** Optional external early-access enrollment URL. */
    val earlyAccessGuideUrl: String = ""
)

/** The build an update goes to, as [SharedSettingsUpdateCheckSnapshot.updateTarget] reads it. */
data class SharedSettingsUpdateTarget(
    val versionLabel: String = "",
    val versionCode: Long = 0L,
    val changelog: String = "",
)

/**
 * The build this update goes to. While a transaction is under way (checking, downloading,
 * preparing, waiting to install or restart) it is the transaction's own recorded target: the offer
 * may be missing (the check skipped it) or already name a newer build than the one being installed.
 * Otherwise it is the offer. A transaction that recorded only its build takes the offer's name and
 * notes when the offer is the same build, and shows no name otherwise (never a guessed one).
 */
fun SharedSettingsUpdateCheckSnapshot.updateTarget(): SharedSettingsUpdateTarget {
    val offer =
        SharedSettingsUpdateTarget(
            versionLabel = latestVersionLabel.trim(),
            versionCode = latestVersionCode.coerceAtLeast(0L),
            changelog = latestChangelog,
        )
    if (transactionTargetVersionCode <= 0L || !transactionState.hasUpdateUnderWay()) return offer
    val sameBuildAsOffer = offer.versionCode == transactionTargetVersionCode
    return SharedSettingsUpdateTarget(
        versionLabel =
            transactionTargetVersionLabel.trim().ifBlank { if (sameBuildAsOffer) offer.versionLabel else "" },
        versionCode = transactionTargetVersionCode,
        changelog = transactionTargetChangelog.ifBlank { if (sameBuildAsOffer) offer.changelog else "" },
    )
}

private fun SharedSettingsUpdateTransactionState.hasUpdateUnderWay(): Boolean =
    when (this) {
        SharedSettingsUpdateTransactionState.Checking,
        SharedSettingsUpdateTransactionState.Patching,
        SharedSettingsUpdateTransactionState.Downloading,
        SharedSettingsUpdateTransactionState.ReadyToInstall,
        SharedSettingsUpdateTransactionState.InstallerOpened,
        SharedSettingsUpdateTransactionState.ReadyToRestart -> true
        SharedSettingsUpdateTransactionState.Unknown,
        SharedSettingsUpdateTransactionState.Idle,
        SharedSettingsUpdateTransactionState.Failed,
        SharedSettingsUpdateTransactionState.Stale,
        SharedSettingsUpdateTransactionState.Installed -> false
    }

fun SharedSettingsUpdateCheckSnapshot.preservingChannelMetadataFrom(
    fallback: SharedSettingsUpdateCheckSnapshot
): SharedSettingsUpdateCheckSnapshot =
    copy(
        storeChannel = storeChannel.ifBlank { fallback.storeChannel },
        updateChannel = updateChannel.ifBlank { fallback.updateChannel },
        updateChannelSwitchSupported = updateChannelSwitchSupported || fallback.updateChannelSwitchSupported,
        earlyAccessGuideKind = earlyAccessGuideKind.ifBlank { fallback.earlyAccessGuideKind },
        earlyAccessGuideUrl = earlyAccessGuideUrl.ifBlank { fallback.earlyAccessGuideUrl },
    )

enum class SharedSettingsUpdateTransactionState(val wireValue: String) {
    Unknown(""),
    Idle("idle"),
    Checking("checking"),
    Patching("patching"),
    Downloading("downloading"),
    ReadyToInstall("ready_to_install"),
    InstallerOpened("installer_opened"),
    ReadyToRestart("ready_to_restart"),
    Failed("failed"),
    Stale("stale"),
    Installed("installed");

    companion object {
        fun fromWire(value: String?): SharedSettingsUpdateTransactionState =
            entries.firstOrNull { state ->
                state != Unknown && state.wireValue == value?.trim()?.lowercase()
            } ?: Unknown
    }
}

data class SharedSettingsApiEnvironmentOption(
    val key: String,
    val label: String,
    val apiBaseUrl: String,
    val socketBaseUrl: String,
    val webUrl: String
)

data class SharedSettingsApiEnvironmentRequest(
    val key: String,
    val label: String,
    val apiBaseUrl: String,
    val socketBaseUrl: String,
    val webUrl: String
)

@RaftCoreInternalApi fun sharedSettingsDefaultApiEnvironmentOptions(): List<SharedSettingsApiEnvironmentOption> =
    SharedApiEnvironmentStore.predefined

data class SharedSettingsDiagnosticsSnapshot(
    val about: SharedSettingsAboutSnapshot? = null,
    val entries: List<SharedSettingsDiagnosticsEntry> = emptyList(),
    val readStateV1: SharedSettingsReadStateV1DiagnosticSnapshot = SharedSettingsReadStateV1DiagnosticSnapshot(),
    val featureFlagOverrides: List<SharedSettingsDiagnosticFeatureFlagSnapshot> = emptyList(),
    /** Signed-out diagnostics toggle; see [SharedAuthRuntimeCapabilityStore]. */
    val appleSignInLocalOverride: Boolean = false,
    val appleSignInLocalOverrideAvailable: Boolean = false,
    val loadErrorMessage: String? = null,
    val loadErrors: List<SharedSettingsDiagnosticsLoadError> = emptyList()
)

data class SharedSettingsDiagnosticsHostSnapshot(
    val entries: List<SharedSettingsDiagnosticsEntry> = emptyList(),
    val readStateV1: SharedSettingsReadStateV1DiagnosticSnapshot = SharedSettingsReadStateV1DiagnosticSnapshot(),
    val featureFlagOverrides: List<SharedSettingsDiagnosticFeatureFlagSnapshot> = emptyList(),
)

data class SharedSettingsDiagnosticsLoadError(
    val label: String,
    val presentation: ErrorPresentation
)

data class SharedSettingsDiagnosticFeatureFlagSnapshot(
    val key: String = "",
    val supported: Boolean = false,
    val scopeKind: String = "unsupported",
    val entitled: Boolean = false,
    val clientOverride: String = "Server",
    val observedScope: String = "",
    val boundScope: String = "",
    val expiresAtMillis: Long? = null,
    val serverEffective: Boolean? = null,
    val finalEffective: Boolean? = null,
    val precedence: String = "not_observed",
    val exactScopeMatched: Boolean = false,
    val clearReason: String = "",
    val evidence: String = "",
)

data class SharedSettingsReadStateV1DiagnosticSnapshot(
    val entitled: Boolean = false,
    val clientOverride: String = "Server",
    val observedScope: String = "",
    val boundScope: String = "",
    val expiresAtMillis: Long? = null,
    val serverEffective: Boolean? = null,
    val finalEffective: Boolean? = null,
    val precedence: String = "not_observed",
    val exactScopeMatched: Boolean = false,
    val clearReason: String = "",
    val selectedScope: String = "",
    val witnessGeneration: Long? = null,
    val durableReadStateVersion: Long? = null,
    val durableMaxReadSeq: Long? = null,
    val latestAdjudication: String = "",
    val destinationPublication: String = "",
    val barrierState: String = "",
    val stalePublicationRejectedCount: Long = 0L,
)

data class SharedSettingsDiagnosticsEntry(
    val timestampLabel: String,
    val tag: String,
    val message: String
)

data class SharedSettingsActionState(
    val action: String,
    val itemId: String? = null,
    val inProgress: Boolean = false,
    val errorCode: String? = null,
    val screenError: ScreenError? = null,
    val permissionBlocker: PermissionBlocker? = null,
    val emptyReason: EmptyReason? = null
)

/**
 * Client-side progress of the Computer controls on the detail page, the way web `machineStore` keeps
 * `computerOperationProgress`, `computerUpgradeSubmitting` and `computerUpgradeAccepted`. Never a server
 * fact: the machines row (`upgradeRequest`, status, version) stays the authority.
 */
data class SettingsComputerControlState(
    val restart: SettingsComputerRestartProgress? = null,
    /** The machine whose Upgrade POST is in flight, and its target. */
    val upgradeSubmitting: SettingsComputerUpgradeRequest? = null,
    /** The upgrade request the server accepted for this page's click (kept until the row settles it). */
    val upgradeAccepted: SettingsComputerAcceptedUpgrade? = null,
    /** The last refused Upgrade click; it holds only while [SettingsComputerUpgradeRefusal.availabilityKey] matches. */
    val upgradeRefusal: SettingsComputerUpgradeRefusal? = null,
    /** Per-runtime saving and inline refusal state for Runtimes for Workers (slock #17012). */
    val workerRuntimes: SettingsComputerWorkerRuntimesState = SettingsComputerWorkerRuntimesState()
)

/**
 * Inline refusal / failure for one runtime row in Runtimes for Workers (web `ImmediateSaveStatus`),
 * cleared on the next change for that runtime or when switching computers/servers.
 */
data class SettingsComputerWorkerRuntimeError(
    val code: String? = null,
    val serverMessage: String? = null,
    val traceId: String? = null
)

/**
 * Per-machine saving switches and inline row errors for Runtimes for Workers
 * (web `MachineWorkerRuntimesSection` + `machineWorkerRuntimes.ts`).
 */
data class SettingsComputerWorkerRuntimesState(
    val machineId: String? = null,
    val savingRuntimes: Set<String> = emptySet(),
    val errorsByRuntime: Map<String, SettingsComputerWorkerRuntimeError> = emptyMap()
) {
    fun isSaving(machineId: String, runtime: String): Boolean =
        this.machineId == machineId && runtime in savingRuntimes

    fun errorFor(machineId: String, runtime: String): SettingsComputerWorkerRuntimeError? =
        if (this.machineId == machineId) errorsByRuntime[runtime] else null
}

/** A web restart: in flight until `computer:restart:done` (or the 60 s safety timeout), then briefly done. */
data class SettingsComputerRestartProgress(
    val machineId: String,
    val requestId: String? = null,
    val done: Boolean = false,
    /** A machine-readable failure: a route `code`, `restart_timed_out`, or the Computer's own error. */
    val errorCode: String? = null,
    val serverMessage: String? = null,
    val traceId: String? = null,
) {
    val failed: Boolean get() = done && errorCode != null
}

data class SettingsComputerAcceptedUpgrade(
    val machineId: String,
    val request: SettingsComputerUpgradeRequestSnapshot,
    val acceptedAtMillis: Long
)

data class SettingsComputerUpgradeRefusal(
    val machineId: String,
    val availabilityKey: String,
    /** The route's `code` (`remote_upgrade_disabled`, `computer_remote_upgrade_unsupported`, …). */
    val code: String?,
    val serverMessage: String? = null,
    val traceId: String? = null,
)

/**
 * Everything that decides whether the one-click upgrade is offered (web MachineDetailPanel
 * `upgradeAvailabilityKey`): a refused click holds only while none of these change.
 */
fun settingsComputerUpgradeAvailabilityKey(computer: SettingsComputerSnapshot): String =
    listOf(
        computer.id,
        computer.computerVersion.orEmpty(),
        computer.remoteUpgradeSupported?.toString().orEmpty(),
        computer.upgradeAvailable.toString(),
        computer.broadcastPolicy?.eligibility.orEmpty(),
        computer.broadcastPolicy?.reasonCode.orEmpty(),
        computer.broadcastPolicy?.policyRevision.orEmpty(),
        computer.broadcastPolicy?.targetVersion.orEmpty()
    ).joinToString("|")

/** The public guide to installing and connecting Raft Computer (web `COMPUTER_INSTALL_DOCS_URL`). */
@RaftCoreInternalApi const val COMPUTER_INSTALL_DOCS_URL = "https://docs.raft.build/features/server/computers/#connecting-a-computer"

@RaftCoreInternalApi const val COMPUTER_RESTART_TIMEOUT_MILLIS = 60_000L

/** #198: a foreground / reconnect catch-up shows the header indicator only past this age (Activity's rule). */
@RaftCoreInternalApi const val COMPUTERS_SHOWN_STALE_MILLIS: Long = ActivityHeaderRefreshStaleAfterMillis
@RaftCoreInternalApi const val COMPUTER_RESTART_DONE_DISPLAY_MILLIS = 3_000L
@RaftCoreInternalApi const val COMPUTER_RESTART_ERROR_DISPLAY_MILLIS = 4_000L
@RaftCoreInternalApi const val COMPUTER_RESTART_TIMED_OUT = "restart_timed_out"

@RaftCoreInternalApi fun SharedSettingsActionState.errorPresentationOrNull(): ErrorPresentation? =
    screenError?.errorPresentation()
        ?: permissionBlocker?.errorPresentation()
        ?: emptyReason?.errorPresentation()
        ?: errorCode?.let { ScreenError(it, retryable = false).errorPresentation() }

private data class ServerNotificationModeMutation(
    val generation: Long,
    val ownerKey: String?,
    val ownerRoute: SharedSettingsRoute,
    val previousMode: SettingsMobileSelectionSnapshot,
    val previousMute: SettingsMobileToggleSnapshot
)

sealed interface SharedSettingsIntent {
    data object Start : SharedSettingsIntent
    /**
     * Loads content for the Pager that already owns this store; it never performs navigation.
     * [itemId] names the item of an item page (the machine of [SharedSettingsDestination.ComputerDetail]).
     */
    data class LoadPageContent(
        val page: SharedSettingsDestination,
        val itemId: String? = null
    ) : SharedSettingsIntent
    data class OpenComputer(val machineId: String) : SharedSettingsIntent
    data object Back : SharedSettingsIntent
    data object Refresh : SharedSettingsIntent
    data object RefreshComputers : SharedSettingsIntent

    /**
     * The Computers list or a computer page follows machine pushes and missed some: the app
     * returned to the foreground or the realtime socket reconnected. Reloads the open Computers
     * page past the cache, keeps what is shown (also on failure) and joins any load or refresh
     * already in flight. Ignored on every other page.
     */
    data object CatchUpComputers : SharedSettingsIntent
    data class ScanComputerWorkspaces(val machineId: String) : SharedSettingsIntent
    data object Logout : SharedSettingsIntent
    /** Sign out and also clear the signed-out account's local SQLite cache & MMKV outbox (RFC v9 §6.3 Guardrail 2b). */
    data object LogoutAndClearLocalData : SharedSettingsIntent
    data object RequestNotificationPermission : SharedSettingsIntent
    data object OpenNotificationSettings : SharedSettingsIntent
    data object SendTestNotification : SharedSettingsIntent
    data class UpdateProfile(val request: AccountProfileUpdateRequest) : SharedSettingsIntent
    data object RequestAccountAvatarUpload : SharedSettingsIntent
    data class ChangeAccountPassword(val request: AccountPasswordChangeRequest) : SharedSettingsIntent
    data class ConnectAccountProvider(val request: AccountProviderLinkStartRequest) : SharedSettingsIntent
    /** Web Disconnect (after its confirm dialog): unlink the social sign-in [providerId]. */
    data class DisconnectAccountProvider(val providerId: String) : SharedSettingsIntent
    /** The "Verify it's you" dialog of a refused password change or sign-in method change. */
    data class SecondFactorStepUp(val intent: SecondFactorStepUpIntent) : SharedSettingsIntent
    /** Settings › Account "Share usage data" switch: optimistic, rolled back if the save fails. */
    data class SetShareUsageData(val enabled: Boolean) : SharedSettingsIntent
    /** The "Learn more" link under "Share usage data": the privacy policy, outside the app (web `target=_blank`). */
    data object OpenShareUsageDataPrivacy : SharedSettingsIntent
    data class RegisterConnectedApp(val request: SettingsConnectedAppRegisterRequest) : SharedSettingsIntent
    data class UpdateConnectedApp(val request: SettingsConnectedAppUpdateRequest) : SharedSettingsIntent
    data class RequestConnectedAppLogoUpload(val clientRecordId: String) : SharedSettingsIntent
    data class ClearConnectedAppLogo(val clientRecordId: String) : SharedSettingsIntent
    data class DeleteConnectedApp(val clientRecordId: String) : SharedSettingsIntent
    data class RequestConnectedAppPublish(val request: SettingsConnectedAppPublishRequest) : SharedSettingsIntent
    data class InstallMarketplaceApp(val clientRecordId: String) : SharedSettingsIntent
    data class UninstallMarketplaceApp(val clientRecordId: String) : SharedSettingsIntent
    data class UpdateServerProfile(val request: SettingsServerProfileUpdateRequest) : SharedSettingsIntent
    data object RequestServerAvatarUpload : SharedSettingsIntent
    data class CreateServerInvite(val request: SettingsServerInviteCreateRequest) : SharedSettingsIntent
    data class RevokeServerInvite(val inviteId: String) : SharedSettingsIntent
    data class CreateServerJoinLink(val request: SettingsServerJoinLinkCreateRequest = SettingsServerJoinLinkCreateRequest()) : SharedSettingsIntent
    data class RevokeServerJoinLink(val linkId: String) : SharedSettingsIntent
    data class RenameComputer(val request: SettingsComputerRenameRequest) : SharedSettingsIntent
    data class UpdateComputerDescription(val request: SettingsComputerDescriptionUpdateRequest) : SharedSettingsIntent
    data class DeleteComputer(val machineId: String) : SharedSettingsIntent
    /** Removes a Computer already deleted via revoke-computer-key / DeleteComputerDialog and reloads the list. */
    data class ForgetDeletedComputer(val machineId: String) : SharedSettingsIntent
    data class RotateComputerKey(val machineId: String) : SharedSettingsIntent
    /** Remote restart of a managed Computer (online only); progress lands in [SharedSettingsState.computerControl]. */
    data class RestartComputer(val machineId: String) : SharedSettingsIntent
    /** Remote upgrade v2 to the policy's exact [targetVersion]. */
    data class UpgradeComputer(val machineId: String, val targetVersion: String) : SharedSettingsIntent
    /** Computer owner v1: transfer, make Public (null), or Make it mine; the page reloads the Computer after. */
    data class SetComputerOwner(val request: SettingsComputerOwnerRequest) : SharedSettingsIntent
    /**
     * Worker v1 step 2 (slock #17012): turn [runtime] on or off for Workers on [machineId]
     * (`PUT …/worker-runtimes`), optimistic with rollback and per-runtime inline error on failure.
     */
    data class SetComputerWorkerRuntimes(
        val machineId: String,
        val runtime: String,
        val enabled: Boolean
    ) : SharedSettingsIntent
    /** Copies one of the computer detail page's terminal commands. */
    data class CopyComputerCommand(val command: String) : SharedSettingsIntent
    /** Opens the public Raft Computer install guide ([COMPUTER_INSTALL_DOCS_URL]). */
    data object OpenComputerInstallGuide : SharedSettingsIntent
    data class RegisterComputer(val request: SettingsComputerRegisterRequest) : SharedSettingsIntent
    data object ShowAddComputerDialog : SharedSettingsIntent
    data object DismissAddComputerDialog : SharedSettingsIntent
    data class SetAddComputerStep(val step: AddComputerStep) : SharedSettingsIntent
    data class SetAddComputerType(val machineType: AddComputerType) : SharedSettingsIntent
    data class SetAddComputerName(val name: String) : SharedSettingsIntent
    data class SetAddComputerRegistration(val machineId: String, val apiKeyPrefix: String) : SharedSettingsIntent
    data class SetAddComputerError(val message: String) : SharedSettingsIntent
    data class PollAddComputerMachineStatus(val machineId: String = "") : SharedSettingsIntent
    data class SetAddComputerConfirmedMatch(val confirmed: Boolean) : SharedSettingsIntent
    data object CompleteAddComputerDialog : SharedSettingsIntent
    /** "The terminal shows a code? Enter it here.": opens or closes the code field (web `useAddComputerCode.toggle`). */
    data object ToggleAddComputerCode : SharedSettingsIntent
    data class SetAddComputerCode(val code: String) : SharedSettingsIntent
    /** Continue: check the typed code (`POST /auth/device/describe`). */
    data object SubmitAddComputerCode : SharedSettingsIntent
    /** Add to server (Move it over) on the code's confirm screen, with the step-up when asked. */
    data object ApproveAddComputerCode : SharedSettingsIntent
    data object DenyAddComputerCode : SharedSettingsIntent
    /** Enter a different code: back to an empty, open field. */
    data object ResetAddComputerCode : SharedSettingsIntent
    /** A code the sheet doesn't approve: the device login page instead, never with the code in it. */
    data object OpenAddComputerDeviceLoginPage : SharedSettingsIntent
    /** Read the sheet's pairing now (its 10 s read while on screen; web `createVisiblePoll`). */
    data object PollAddComputerPairing : SharedSettingsIntent
    /** Done on "Already connected": the sheet closes and the attached computer opens (web `closeAlreadyAttached`). */
    data object FinishAddComputerAlreadyAttached : SharedSettingsIntent
    /**
     * #79: realtime event bridge for the Settings surface. Only used for
     * `RealtimeRefreshScope.Machines` events today. Listens to the same
     * `slockRealtimeEvent` flow that SharedHomeStore already drains from,
     * but routes the relevant subset into settings state so the
     * ComputerDetail page reflects machine:updated server events without a
     * full app refresh.
     */
    data class ApplyRealtimeEvent(
        val serverId: String,
        val event: RealtimeEvent
    ) : SharedSettingsIntent
    data class UpdateServerAgreement(val request: SettingsServerAgreementUpdateRequest) : SharedSettingsIntent
    data class UpdateServerOnboarding(val request: SettingsServerOnboardingUpdateRequest) : SharedSettingsIntent
    data class UpdateServerTranslation(val request: SettingsServerTranslationUpdateRequest) : SharedSettingsIntent
    data class UpdateServerSidebarOrder(val request: SettingsServerSidebarOrderUpdateRequest) : SharedSettingsIntent
    data class UpdateSystemChannelVisibility(val allChannelId: String, val hide: Boolean) : SharedSettingsIntent
    data object RestoreSystemChannel : SharedSettingsIntent
    data class UpdateServerMemberRole(val request: SettingsServerMemberRoleUpdateRequest) : SharedSettingsIntent
    data class RemoveServerMember(
        val memberId: String,
        val revokeComputerIds: List<String> = emptyList(),
    ) : SharedSettingsIntent
    data object LeaveServer : SharedSettingsIntent
    data class DeleteServer(val request: SettingsServerDeleteRequest) : SharedSettingsIntent
    data class RequestServerConfirmation(val action: String, val itemId: String? = null) : SharedSettingsIntent
    data class SetNotificationPreference(val enabled: Boolean) : SharedSettingsIntent
    data class SetForegroundKeepAlivePreference(val enabled: Boolean) : SharedSettingsIntent
    data class SetServerMute(val enabled: Boolean) : SharedSettingsIntent
    data class SetServerNotificationMode(val mode: String) : SharedSettingsIntent
    data class SetPushPreviewMode(val mode: String) : SharedSettingsIntent
    data class SetLanguageRegionServerTranslation(val enabled: Boolean) : SharedSettingsIntent
    data class SetTranslationMode(val mode: String) : SharedSettingsIntent
    data class SetTranslationTargetLanguage(val language: String) : SharedSettingsIntent
    data class UpdateLanguageRegionPreference(
        val request: SettingsLanguageRegionPreferenceUpdateRequest
    ) : SharedSettingsIntent
    data class UpdateAppearance(
        val request: SettingsAppearanceUpdateRequest
    ) : SharedSettingsIntent
    /** Settings › Appearance › Keyboard "Send messages with": optimistic, rolled back if the save fails. */
    data class UpdateComposerSendKey(
        val sendKey: RaftComposerSendKey
    ) : SharedSettingsIntent
    data class CompleteSystemNotificationAction(
        val action: String,
        val result: SystemNotificationActionResult
    ) : SharedSettingsIntent
    data class SetLocale(val localeTag: String) : SharedSettingsIntent
    data class SetMessageAlignment(
        val alignment: String,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetLinkOpenMode(
        val mode: String,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetCompactConsecutiveMessages(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetLongMessageCollapseEnabled(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetNewMessageMenuEnabled(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetForegroundMessageBanners(val enabled: Boolean) : SharedSettingsIntent
    data class SetComposerSendKey(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetMultiShellHostEnabled(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetDesktopModeOnLargeScreen(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data class SetServerDrawerEnabled(
        val enabled: Boolean,
        val surface: RaftAppSettingSurface = RaftAppSettingSurface.SettingsMobile,
    ) : SharedSettingsIntent
    data object RefreshStorage : SharedSettingsIntent
    data class ClearStorage(val target: String) : SharedSettingsIntent
    data class SetApiEnvironment(val environmentKey: String) : SharedSettingsIntent
    data class SaveApiEnvironment(val request: SharedSettingsApiEnvironmentRequest) : SharedSettingsIntent
    data object CheckHandsUpdate : SharedSettingsIntent
    /** Switch runtime Hands release channel (`main` vs `alpha`) on Android direct-install builds. */
    data class SetHandsUpdateChannel(val channel: String) : SharedSettingsIntent
    /** Live status refresh triggered by host Hands update events while an install/patch is in flight. */
    data object RefreshHandsUpdateStatus : SharedSettingsIntent
    data class CompleteStorageClear(
        val target: String,
        val ok: Boolean,
        val code: String? = null,
        val screenError: ScreenError? = null,
        val permissionBlocker: PermissionBlocker? = null,
        val emptyReason: EmptyReason? = null,
        val snapshot: SharedSettingsStorageSnapshot? = null
    ) : SharedSettingsIntent
    data object CopyDiagnostics : SharedSettingsIntent
    data object ShareDiagnostics : SharedSettingsIntent
    data object ClearDiagnostics : SharedSettingsIntent
    data class SetDiagnosticFeatureFlagOverride(val key: String, val mode: String) : SharedSettingsIntent
    data object SendFeedback : SharedSettingsIntent
    data object ConsumeEffect : SharedSettingsIntent
}

sealed interface SharedSettingsEffect {
    data object Logout : SharedSettingsEffect
    /** Sign out after wiping the active account's local cache & MMKV outbox partition (RFC v9 §6.3 Guardrail 2b). */
    data object LogoutAndClearLocalData : SharedSettingsEffect
    data class ApiEnvironmentChanged(val message: String) : SharedSettingsEffect
    data class OpenUrl(val url: String) : SharedSettingsEffect
    data object RequestNotificationPermission : SharedSettingsEffect
    data object OpenNotificationSettings : SharedSettingsEffect
    data object SendTestNotification : SharedSettingsEffect
    data class SetLocale(val localeTag: String) : SharedSettingsEffect
    data class SetMessageAlignment(val alignment: String) : SharedSettingsEffect
    data class ClearStorage(val target: String) : SharedSettingsEffect
    data object CopyDiagnostics : SharedSettingsEffect
    data class CopyText(val text: String) : SharedSettingsEffect
    data class OpenComputer(val machineId: String) : SharedSettingsEffect
    /**
     * The web's device login page ([deviceLoginWebUrl]) in a browser: Raft's own origin, where the
     * person's web sign-in and passkeys work (HostLinkCapability.openUrlInBrowser).
     */
    data class OpenDeviceLoginPage(val url: String) : SharedSettingsEffect
    data object ShareDiagnostics : SharedSettingsEffect
    data object ClearDiagnostics : SharedSettingsEffect
    data object SendFeedback : SharedSettingsEffect
    /** "Share usage data" could not be saved and the switch went back: show the save-failed toast. */
    data object ShareUsageDataSaveFailed : SharedSettingsEffect
}

interface SharedSettingsPlatformCapabilities {
    suspend fun pickAccountAvatarFile(): DataResult<PlatformFile> =
        DataResult.Error(ScreenError("settings_account_avatar_picker_unavailable", retryable = false))

    suspend fun pickServerAvatarFile(): DataResult<PlatformFile> =
        pickAccountAvatarFile()

    suspend fun pickConnectedAppLogoFile(clientRecordId: String): DataResult<PlatformFile> =
        DataResult.Error(ScreenError("settings_connected_app_logo_picker_unavailable", retryable = false))

    /**
     * Starts the platform-owned mobile OAuth account-link flow.
     *
     * [DataResult.Empty] is the only signal that the host does not implement the
     * mobile flow and that the repository Web flow may be used as a fallback.
     * A real platform error must stay an error: opening the Web flow after a
     * failed native start loses the app-owned auth/PKCE callback authority.
     */
    suspend fun startMobileOAuthAccountLink(providerId: String): DataResult<Unit> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun loadStorage(): DataResult<SharedSettingsStorageSnapshot> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun clearStorage(target: String): DataResult<SharedSettingsStorageSnapshot> =
        DataResult.Error(ScreenError("settings_storage_clear_unavailable", retryable = false))

    suspend fun loadAbout(): DataResult<SharedSettingsAboutSnapshot> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun loadOpenSourceLicenses(): DataResult<SharedSettingsOpenSourceLicensesSnapshot> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun loadDeveloper(): DataResult<SharedSettingsDeveloperSnapshot> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setApiEnvironment(environmentKey: String): DataResult<SharedSettingsDeveloperSnapshot> =
        DataResult.Error(ScreenError("settings_developer_environment_unavailable", retryable = false))

    suspend fun saveApiEnvironment(request: SharedSettingsApiEnvironmentRequest): DataResult<SharedSettingsDeveloperSnapshot> =
        setApiEnvironment(request.key)

    suspend fun checkHandsUpdate(): DataResult<SharedSettingsDeveloperSnapshot> =
        DataResult.Error(ScreenError("settings_hands_update_check_unavailable", retryable = false))

    suspend fun setHandsUpdateChannel(channel: String): DataResult<SharedSettingsDeveloperSnapshot> =
        DataResult.Error(ScreenError("settings_hands_update_channel_unavailable", retryable = false))

    suspend fun checkHandsUpdateStatus(): DataResult<SharedSettingsUpdateCheckSnapshot> =
        DataResult.Error(ScreenError("settings_hands_update_status_unavailable", retryable = false))

    /** Local download observation only; never checks the remote update offer. */
    suspend fun readHandsDownloadProgress(token: String): SharedUpdateDownloadProgress? = null

    suspend fun installHandsUpdate(): DataResult<SharedSettingsUpdateCheckSnapshot> =
        DataResult.Error(ScreenError("settings_hands_update_install_unavailable", retryable = false))

    suspend fun installHandsUpdateForToken(token: String): DataResult<SharedSettingsUpdateCheckSnapshot> =
        installHandsUpdate()

    suspend fun prefetchReleaseNotes(url: String): DataResult<Unit> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun onApiEnvironmentChanged(
        before: SharedSettingsApiEnvironmentOption,
        after: SharedSettingsApiEnvironmentOption
    ): DataResult<Unit> =
        DataResult.Content(Unit)

    suspend fun loadDiagnosticsHost(): DataResult<SharedSettingsDiagnosticsHostSnapshot> =
        DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setDiagnosticFeatureFlagOverride(key: String, mode: String): DataResult<Unit> =
        DataResult.Error(ScreenError("diagnostic_feature_flag_override_unavailable", retryable = false))

    suspend fun loadSystemNotificationPermission(): SettingsMobileActionSnapshot? = null
}

private data class AccountAvatarRetirementCapture(
    val userId: String,
    val capture: RaftAvatarSubjectRetirementCapture
)

private data class ServerAvatarRetirementCapture(
    val serverId: String,
    val capture: RaftAvatarSubjectRetirementCapture
)

class SharedSettingsDataSource(
    private val sessionStore: RaftAuthSessionStore,
    private val settingsRepository: SettingsRepository? = null,
    private val computersSource: SharedSettingsComputersSource? = null,
    private val serverMembersStore: SharedServerMembersStore? = null,
    private val notificationPreferenceRepository: NotificationPreferenceRepository? = null,
    private val localeRepository: LocaleRepository? = null,
    private val chatLayoutPreferenceRepository: ChatLayoutPreferenceRepository? = null,
    private val apiEnvironmentStore: SharedApiEnvironmentStore? = null,
    private val platformCapabilities: SharedSettingsPlatformCapabilities = object : SharedSettingsPlatformCapabilities {},
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    private val linkOpenPreferenceRepository: LinkOpenPreferenceRepository? = null,
    private val authRuntimeCapabilityStore: SharedAuthRuntimeCapabilityStore? = null,
    /**
     * The device's copy of the account-wide preview choice (slock docs/contracts/notifications.md
     * §1.5): the settings row, the Android notification poster and the in-app banners read it;
     * [RaftNotificationAccountSettingsStore] keeps it in step with the server.
     */
    private val pushPreviewModePreferenceStore: PushPreviewModePreferenceStore? = null,
    /**
     * Writes the preview choice to the account (`PATCH me/notification-settings`). True when saved,
     * false when the server refused, null when no account API is available (no signed-in runtime).
     */
    private val accountPreviewModeWriter: suspend (PushPreviewMode) -> Boolean? = { mode ->
        RaftNotificationAccountSettingsStore.updateOrNull(RaftNotificationAccountSettingsPatch(previewMode = mode))
    },
    /**
     * An older server (no account route): the choice is device-local as before, and the push
     * registration carries it, so re-send that.
     */
    private val onLegacyPreviewModeSaved: () -> Unit = { RaftPushRegistrationLifecycle.onDeviceStateChanged() },
    /** Reads the account settings (and so the preview choice) before the Notifications page shows. */
    private val accountSettingsLoader: suspend () -> Unit = { RaftNotificationAccountSettingsStore.load() },
    /**
     * The server accepted a new "Share usage data" choice: the product-events client must ask
     * `/product-events/config` again so turning it off stops sending at once.
     */
    private val onShareUsageDataChanged: () -> Unit = { RaftProductEvents.invalidateConsent() },
    private val serverVersionProbe: suspend (String) -> ServerVersionProbe = { SharedServerVersionGate.probe(it) },
    /**
     * User-initiated Settings › Storage action ("Clear in-app browser cache & cookies",
     * #proj-mobile:#396). Null where the host does not expose embedded WebView clearing.
     */
    private val clearInAppBrowserStorage: (suspend () -> Boolean)? = null,
    /**
     * User-initiated Settings › Storage action ("Clear local cache", RFC v9 §6.3 Guardrail 2a):
     * clears the active account's SQLite cache partition while preserving MMKV `slockPendingOutbox`.
     */
    private val clearLocalCache: (suspend () -> Boolean)? = null,
    /**
     * Transport factory used to send best-effort `POST /api/auth/logout` against `before.apiBaseUrl`
     * before persisting a new API environment and clearing local tokens.
     */
    private val apiEnvironmentLogoutTransportFactory: (String) -> RaftAuthTransport = { baseUrl ->
        SharedRaftAuthTransport(
            baseUrl = baseUrl,
            warningLogger = { diagnosticsLogger?.invoke(it) },
        )
    },
    private val clearWebViewAuthStorage: suspend () -> Unit = { RaftWebViewAuthStorageHooks.clearAuthStorage?.invoke() },
    /**
     * Optional override for the strictly device-local app font size store (tests). Null uses
     * [RaftAppFontSizeRuntime]. Never synced to or from the server.
     */
    private val appFontSizeStore: AppFontSizeLocalStore? = null,
    /**
     * Reloads `GET /servers` when an explicit user pull-to-refresh / retry runs while the cached
     * session still marks the current server as a guest, recovering from a missed
     * `server:member-updated` event (#proj-mobile:#750). Never called by background refreshes.
     */
    private val reloadServers: (suspend () -> StoredAuthSession?)? = null,
) {
    private fun readLocalAppFontSize(): String = appFontSizeStore?.read() ?: RaftAppFontSizeRuntime.selectedKey

    private fun writeLocalAppFontSize(tierKey: String): String =
        appFontSizeStore?.write(tierKey) ?: RaftAppFontSizeRuntime.select(tierKey)
    private var avatarCacheRuntime: RaftAvatarCacheRuntime? = null
    private var avatarCacheNativeCache: RaftAvatarNativeCache = UnsupportedRaftAvatarNativeCache

    /** See [BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS]; tests shorten it. */
    @RaftCoreInternalApi var apiEnvironmentLogoutTimeoutMillis: Long = BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS

    @RaftCoreInternalApi fun withAvatarCacheRuntime(
        runtime: RaftAvatarCacheRuntime?,
        nativeCache: RaftAvatarNativeCache
    ): SharedSettingsDataSource = apply {
        avatarCacheRuntime = runtime
        avatarCacheNativeCache = nativeCache
    }

    val authSessionEvents: SharedFlow<AuthSessionEvent>?
        get() = (sessionStore as? RaftAuthSessionEventSource)?.authSessionEvents

    /** The shell's (account, server), followed across server switches ([raftServerScopeFlow]). */
    @RaftCoreInternalApi fun serverScopeFlow(): Flow<RaftServerScopeKey?> = sessionStore.raftServerScopeFlow()

    suspend fun currentMobileSettingsOwnerKey(): String? =
        sessionStore.readSession()?.let { session ->
            "${session.user.id}\u001F${session.currentServerId.orEmpty()}"
        }

    suspend fun loadHome(): DataResult<SharedSettingsHomeSnapshot> {
        val session = sessionStore.readSession()
        return DataResult.Content(session.toSharedSettingsHomeSnapshot())
    }

    suspend fun loadAccount(): DataResult<AccountSettingsSnapshot> =
        settingsRepository?.getAccount()
            ?: sessionStore.readSession()?.toAccountSettingsSnapshot()?.let { DataResult.Content(it) }
            ?: DataResult.Error(ScreenError(code = "unauthenticated", retryable = false))

    suspend fun updateProfile(request: AccountProfileUpdateRequest): DataResult<AccountSettingsSnapshot> =
        settingsRepository?.updateProfile(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun changeAccountPassword(request: AccountPasswordChangeRequest): DataResult<AccountSettingsSnapshot> =
        settingsRepository?.changeAccountPassword(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /** Saves "Share usage data"; on success the product-events consent cache is dropped. */
    suspend fun updateShareUsageData(enabled: Boolean): DataResult<AccountUsageDataSnapshot> {
        val result =
            settingsRepository?.updateShareUsageData(enabled)
                ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (result is DataResult.Content) onShareUsageDataChanged()
        return result
    }

    suspend fun uploadAccountAvatar(): DataResult<AccountSettingsSnapshot> {
        val repository = settingsRepository ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        val avatarRetirement = captureCurrentAccountAvatarRetirement()
        return when (val picked = platformCapabilities.pickAccountAvatarFile()) {
            is DataResult.Content -> {
                val result =
                    withContext(Dispatchers.Default) {
                        repository.uploadAccountAvatar(AccountAvatarUploadRequest(picked.data))
                    }
                if (
                    result is DataResult.Content &&
                    avatarRetirement != null &&
                    result.data.profile.userId.trim() == avatarRetirement.userId
                ) {
                    retireCapturedAvatarSubject(
                        avatarRetirement.capture,
                        source = "account_avatar_upload"
                    )
                }
                result
            }
            is DataResult.Empty -> DataResult.Empty(picked.reason)
            is DataResult.Error -> DataResult.Error(picked.error)
            is DataResult.NoPermission -> DataResult.NoPermission(picked.blocker)
        }
    }

    suspend fun startAccountProviderLink(request: AccountProviderLinkStartRequest): DataResult<AccountProviderLinkStartResult> =
        when (val mobile = platformCapabilities.startMobileOAuthAccountLink(request.providerId)) {
            is DataResult.Content ->
                DataResult.Content(
                    AccountProviderLinkStartResult(
                        providerId = request.providerId,
                        url = null
                    )
                )
            is DataResult.Empty ->
                settingsRepository?.startAccountProviderLink(request)
                    ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)
            is DataResult.Error -> DataResult.Error(mobile.error)
            is DataResult.NoPermission -> DataResult.NoPermission(mobile.blocker)
        }

    suspend fun disconnectAccountProvider(providerId: String): DataResult<AccountSettingsSnapshot> =
        settingsRepository?.disconnectAccountProvider(providerId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun stepUpSecondFactor(answer: SecondFactorStepUpAnswer): SecondFactorStepUpResult =
        settingsRepository?.stepUpSecondFactor(answer)
            ?: SecondFactorStepUpResult.Failed(serverCode = "second_factor_step_up_unavailable")

    suspend fun secondFactorPasskeyAssertionOptions(rp: String?): SecondFactorPasskeyOptionsResult =
        settingsRepository?.secondFactorPasskeyAssertionOptions(rp)
            ?: SecondFactorPasskeyOptionsResult.Refused(SecondFactorStepUpResult.Failed(serverCode = "second_factor_step_up_unavailable"))

    suspend fun requestSecondFactorReset(email: String): SecondFactorRecoveryEmailResult =
        settingsRepository?.requestSecondFactorReset(email) ?: SecondFactorRecoveryEmailResult.Failed

    /** The signed-in person's own address, where the step-up's reset email goes. */
    suspend fun secondFactorRecoveryEmail(): String? = sessionStore.readSession()?.user?.email

    @RaftCoreInternalApi suspend fun appWebStepUpStart(body: AppWebStepUpStartBody): AppWebStepUpStartResult =
        settingsRepository?.appWebStepUpStart(body) ?: AppWebStepUpStartResult.Unavailable

    @RaftCoreInternalApi suspend fun appWebStepUpComplete(body: AppWebStepUpCompleteBody): AppWebStepUpCompleteResult =
        settingsRepository?.appWebStepUpComplete(body)
            ?: AppWebStepUpCompleteResult.Failed(serverCode = "second_factor_step_up_unavailable")

    suspend fun loadConnectedApps(): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.getConnectedApps() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun registerConnectedApp(request: SettingsConnectedAppRegisterRequest): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.registerConnectedApp(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateConnectedApp(request: SettingsConnectedAppUpdateRequest): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.updateConnectedApp(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun uploadConnectedAppLogo(clientRecordId: String): DataResult<SettingsConnectedAppsSnapshot> {
        val repository = settingsRepository ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        val id = clientRecordId.trim()
        if (id.isBlank()) return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        return when (val picked = platformCapabilities.pickConnectedAppLogoFile(id)) {
            is DataResult.Content ->
                withContext(Dispatchers.Default) {
                    repository.uploadConnectedAppLogo(SettingsConnectedAppLogoUploadRequest(id, picked.data))
                }
            is DataResult.Empty -> DataResult.Empty(picked.reason)
            is DataResult.Error -> DataResult.Error(picked.error)
            is DataResult.NoPermission -> DataResult.NoPermission(picked.blocker)
        }
    }

    suspend fun clearConnectedAppLogo(clientRecordId: String): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.clearConnectedAppLogo(clientRecordId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun deleteConnectedApp(clientRecordId: String): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.deleteConnectedApp(clientRecordId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun requestConnectedAppPublish(request: SettingsConnectedAppPublishRequest): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.requestConnectedAppPublish(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun installMarketplaceApp(clientRecordId: String): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.installMarketplaceApp(clientRecordId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun uninstallMarketplaceApp(clientRecordId: String): DataResult<SettingsConnectedAppsSnapshot> =
        settingsRepository?.uninstallMarketplaceApp(clientRecordId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun refreshServerRoleIfGuest(): StoredAuthSession? {
        val session = sessionStore.readSession() ?: return null
        val serverId = session.currentServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val role = session.servers.firstOrNull { it.id.trim() == serverId }?.role
        if (!isGuestServerRole(role)) return null
        return runCatchingPreservingCancellation { reloadServers?.invoke() }.getOrNull()
    }

    suspend fun loadComputers(forceComputers: Boolean = false): DataResult<SettingsComputersSnapshot> {
        val session = sessionStore.readSession()
        val serverId = session?.currentServerId
        val sharedResult =
            if (serverId != null && computersSource != null) {
                computersSource.loadSettingsComputersForServer(serverId, force = forceComputers)
            } else {
                null
            }
        val result = sharedResult ?: settingsRepository?.getComputers() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)
        val canManage = session.canManageCurrentServer()
        if (serverId != null && result is DataResult.Content) computersSource?.recordAddComputerGate(serverId, canManage)
        return result.withAddComputerGate(canManage).withRuntimeUsageGate(session).withComputersCommandContext(computerCommandContext(session))
    }

    /**
     * Cache-first page open (data-layer plan step 5): the current server's machine list as last
     * loaded under this account, without a network call; null when nothing is cached.
     */
    suspend fun cachedComputers(): DataResult<SettingsComputersSnapshot>? {
        val session = sessionStore.readSession()
        val serverId = session?.currentServerId ?: return null
        val cached = computersSource?.cachedSettingsComputersForServer(serverId) ?: return null
        return cached.withAddComputerGate(session.canManageCurrentServer()).withRuntimeUsageGate(session)
            .withComputersCommandContext(computerCommandContext(session))
    }

    /** Cache-first machine page: the last page loaded for [machineId] on the current server. */
    suspend fun cachedComputerDetail(machineId: String): DataResult<SettingsComputerDetailSnapshot>? {
        val session = sessionStore.readSession()
        val serverId = session?.currentServerId ?: return null
        val source = computersSource ?: return null
        val detail = source.cachedSettingsComputerDetail(serverId, machineId) ?: return null
        val serverComputers = source.currentSettingsComputersForServer(serverId)
        val liveForGroup = serverComputers.firstOrNull { it.id == detail.computer.id }
        val hydrated =
            if (liveForGroup != null) {
                detail.copy(sameMachinePeerNames = sameMachinePeerNames(liveForGroup, serverComputers))
            } else {
                detail
            }
        return DataResult.Content(hydrated)
    }

    /** Whether canonical machine list updates flow through a shared [SharedComputersStore]. */
    val hasSharedComputersSource: Boolean
        get() = computersSource != null

    /** Reactive canonical computer snapshots for [serverId] from [SharedComputersStore]. */
    fun observeComputersForServer(serverId: String): Flow<SettingsComputersLiveUpdate>? =
        computersSource?.observeSettingsComputersForServer(serverId)

    suspend fun currentServerIdForComputers(): String? =
        sessionStore.readSession()?.currentServerId?.trim()?.takeIf { it.isNotBlank() }

    suspend fun decorateLiveComputersSnapshot(
        serverId: String,
        snapshot: SettingsComputersSnapshot,
    ): SettingsComputersSnapshot? {
        val session = sessionStore.readSession() ?: return null
        if (session.currentServerId?.trim() != serverId.trim()) return null
        val canManage = session.canManageCurrentServer()
        computersSource?.recordAddComputerGate(serverId, canManage)
        val decorated =
            DataResult.Content(snapshot)
                .withAddComputerGate(canManage)
                .withRuntimeUsageGate(session)
                .withComputersCommandContext(computerCommandContext(session))
        return (decorated as? DataResult.Content)?.data
    }

    suspend fun decorateLiveComputerDetailSnapshot(
        serverId: String,
        current: SettingsComputerDetailSnapshot,
        computer: SettingsComputerSnapshot,
        computers: List<SettingsComputerSnapshot> = emptyList(),
    ): SettingsComputerDetailSnapshot? {
        val session = sessionStore.readSession() ?: return null
        if (session.currentServerId?.trim() != serverId.trim()) return null
        val nextPeerNames =
            if (computers.isNotEmpty()) {
                sameMachinePeerNames(computer, computers)
            } else {
                current.sameMachinePeerNames
            }
        val decorated =
            DataResult.Content(current.copy(computer = computer, sameMachinePeerNames = nextPeerNames))
                .withComputerManageGate(session)
                .withComputerCommandContext(computerCommandContext(session))
        val updated = (decorated as? DataResult.Content)?.data ?: return null
        computersSource?.recordSettingsComputerDetail(serverId, computer.id, updated)
        return updated
    }

    fun forgetCachedComputerDetail(serverId: String, machineId: String) {
        computersSource?.recordSettingsComputerDetail(serverId, machineId, null)
    }

    suspend fun loadComputerDetail(machineId: String, forceComputers: Boolean = false): DataResult<SettingsComputerDetailSnapshot> {
        val session = sessionStore.readSession()
        val serverId = session?.currentServerId
        val sharedComputer =
            if (serverId != null && computersSource != null) {
                computersSource.loadSettingsComputerSnapshotForServer(
                    serverId = serverId,
                    machineId = machineId,
                    force = forceComputers
                )
            } else {
                null
        }
        val rawResult =
            when (sharedComputer) {
                is DataResult.Content ->
                    settingsRepository?.getComputerDetailForComputer(sharedComputer.data)
                        ?: DataResult.Content(
                            SettingsComputerDetailSnapshot(
                                computer = sharedComputer.data,
                                workspaces = emptyList(),
                                agents = emptyList(),
                                sections = emptyList()
                            )
                        )
                is DataResult.Empty -> DataResult.Empty(sharedComputer.reason)
                is DataResult.Error -> DataResult.Error(sharedComputer.error)
                is DataResult.NoPermission -> DataResult.NoPermission(sharedComputer.blocker)
                null -> settingsRepository?.getComputerDetail(machineId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)
            }
        // Overlay the latest computer snapshot from SharedComputersStore in case a realtime/sync
        // update arrived while getComputerDetailForComputer was suspended fetching agents, and
        // resolve same-physical-machine peers from the current server's machine list.
        val overlaidResult =
            if (rawResult is DataResult.Content && serverId != null && computersSource != null) {
                val latestComputer = computersSource.currentSettingsComputerSnapshot(serverId, machineId) ?: rawResult.data.computer
                val serverComputers = computersSource.currentSettingsComputersForServer(serverId)
                val peerNames =
                    if (serverComputers.isNotEmpty()) {
                        sameMachinePeerNames(latestComputer, serverComputers)
                    } else {
                        rawResult.data.sameMachinePeerNames
                    }
                DataResult.Content(
                    rawResult.data.copy(
                        computer = latestComputer,
                        sameMachinePeerNames = peerNames
                    )
                )
            } else {
                rawResult
            }
        val result = overlaidResult.withComputerManageGate(session).withComputerCommandContext(computerCommandContext(session))
        if (serverId != null && computersSource != null) {
            when {
                result is DataResult.Content ->
                    computersSource.recordSettingsComputerDetail(serverId, machineId, result.data)
                // The machine is gone (deleted) or the account lost the server: never paint it again.
                result is DataResult.Empty || result.isConversationAccessLost() ->
                    computersSource.recordSettingsComputerDetail(serverId, machineId, null)
            }
        }
        if (result is DataResult.Content && serverId != null) {
            refreshServerMembersForSettingsStatus(serverId, force = forceComputers)
        }
        return result
    }

    suspend fun scanComputerWorkspaces(machineId: String): DataResult<List<SettingsComputerWorkspaceSnapshot>> =
        settingsRepository?.scanComputerWorkspaces(machineId)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    private suspend fun refreshServerMembersForSettingsStatus(serverId: String, force: Boolean) {
        val store = serverMembersStore ?: return
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return
        when (val result = store.refreshMembers(ServerId(cleanServerId), priority = DataRequestPriority.Background, force = force)) {
            is DataResult.Content ->
                diagnosticsLogger?.invoke(
                    "settings_member_status_refresh_result serverId=$cleanServerId result=content members=${store.currentServerMemberCount(ServerId(cleanServerId))}"
                )
            is DataResult.Empty ->
                diagnosticsLogger?.invoke(
                    "settings_member_status_refresh_result serverId=$cleanServerId result=empty reason=${result.reason}"
                )
            is DataResult.Error ->
                diagnosticsLogger?.invoke(
                    "settings_member_status_refresh_result serverId=$cleanServerId result=error code=${result.error.code}"
                )
            is DataResult.NoPermission ->
                diagnosticsLogger?.invoke(
                    "settings_member_status_refresh_result serverId=$cleanServerId result=no_permission code=${result.blocker.code}"
                )
        }
    }

    suspend fun renameComputer(request: SettingsComputerRenameRequest): DataResult<SettingsComputerSnapshot> =
        settingsRepository?.renameComputer(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateComputerDescription(request: SettingsComputerDescriptionUpdateRequest): DataResult<SettingsComputerSnapshot> =
        settingsRepository?.updateComputerDescription(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun deleteComputer(machineId: String): DataResult<SettingsComputerActionResult> =
        settingsRepository?.deleteComputer(machineId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun rotateComputerKey(machineId: String): DataResult<SettingsComputerKeyRotationResult> =
        settingsRepository?.rotateComputerKey(machineId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun restartComputer(machineId: String): DataResult<SettingsComputerRestartResult> =
        settingsRepository?.restartComputer(machineId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun upgradeComputer(request: SettingsComputerUpgradeRequest): DataResult<SettingsComputerUpgradeRequestSnapshot> =
        settingsRepository?.upgradeComputer(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setComputerOwner(request: SettingsComputerOwnerRequest): DataResult<SettingsComputerActionResult> =
        settingsRepository?.setComputerOwner(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setComputerWorkerRuntimes(
        request: SettingsComputerWorkerRuntimesRequest
    ): DataResult<SettingsComputerWorkerRuntimesResult> =
        settingsRepository?.setComputerWorkerRuntimes(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /**
     * Web `getComputerCommands(serverSlug, deploymentEnv, getServerUrl())`: the session's server slug,
     * the deployment of the selected API environment (a custom developer environment is the web's
     * `slockdev`) and its server origin.
     */
    private fun computerCommandContext(session: StoredAuthSession?): SettingsComputerCommandContext? {
        val slug = session.currentServerSlugForSettings()?.trim()?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return null
        val environment = apiEnvironmentStore?.current() ?: SharedApiEnvironmentStore.Production
        val deploymentEnv =
            when (environment.key) {
                SharedApiEnvironmentStore.Production.key -> "production"
                SharedApiEnvironmentStore.Staging.key -> "staging"
                else -> "slockdev"
            }
        return SettingsComputerCommandContext(
            serverSlug = slug,
            deploymentEnv = deploymentEnv,
            serverUrl = environment.socketBaseUrl.trim().trimEnd('/').takeIf { it.isNotBlank() }
        )
    }

    suspend fun registerComputer(request: SettingsComputerRegisterRequest): DataResult<SettingsComputerRegistrationResult> =
        settingsRepository?.registerComputer(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /**
     * [target]'s web page for "Verify it's you"'s Open on the web: the selected API environment's
     * web URL (AGENTS.md Environment Web Link URL Rule) and the session's server.
     */
    suspend fun secondFactorStepUpWebUrl(target: SecondFactorStepUpWebTarget): String =
        build.raft.app.data.secondFactorStepUpWebUrl(
            webBaseUrl = (apiEnvironmentStore?.current() ?: SharedApiEnvironmentStore.Production).webUrl,
            serverSlug = sessionStore.readSession().secondFactorStepUpWebServerSlug(),
            target = target,
        )

    /** The context of the Add Computer dialog's `raft-computer` connect commands. */
    suspend fun addComputerCommandContext(): SettingsComputerCommandContext? =
        computerCommandContext(sessionStore.readSession())

    /** The server Add Computer adds to (the one it registers in): the only one its code field approves for. */
    suspend fun addComputerServerId(): String? = sessionStore.readSession().settingsCurrentServer()?.id

    /** The current server plan's display name for Add Computer's limit banner (web `PLAN_CONFIG[plan].displayName`). */
    suspend fun addComputerPlanDisplayName(): String =
        settingsPlanDisplayName(sessionStore.readSession().settingsCurrentServer()?.plan)

    /** Web `useAddsOwnComputer` (slock #20326): `role != null && !capabilities.registerMachines`. */
    suspend fun addComputerAddsOwnComputer(): Boolean {
        val server = sessionStore.readSession().settingsCurrentServer() ?: return false
        val role = server.role?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return !server.toServerSummary().permissions.canManageMachines
    }

    /** `POST /auth/device/describe` for a code typed into Add Computer (DeviceLoginApprovalApi.kt). */
    suspend fun describeDeviceLogin(userCode: String): DataResult<DeviceLoginRequest> =
        settingsRepository?.describeDeviceLogin(userCode) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /** `POST /auth/device/approve` for [serverId] with describe's ticket. */
    suspend fun approveDeviceLogin(request: DeviceLoginRequest, serverId: String): DataResult<Unit> =
        settingsRepository?.approveDeviceLogin(request, serverId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /** `POST /auth/device/approve` with `approve: false`. */
    suspend fun denyDeviceLogin(request: DeviceLoginRequest): DataResult<Unit> =
        settingsRepository?.denyDeviceLogin(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    /** The device login page on the selected API environment's web URL (AGENTS.md Environment Web Link URL Rule). */
    /**
     * The server Add Computer's pairing is for, as the confirm screen names it (web
     * `pairingServer`): none without its id and slug.
     */
    suspend fun addComputerPairingServer(): DeviceLoginServer? {
        val server = sessionStore.readSession().settingsCurrentServer() ?: return null
        val slug = server.slug?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return DeviceLoginServer(server.id, slug, server.name)
    }

    suspend fun createComputerPairing(serverId: String, channel: String): DataResult<ComputerPairing> =
        settingsRepository?.createComputerPairing(serverId, channel) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun renewComputerPairing(pairingId: String): DataResult<Unit> =
        settingsRepository?.renewComputerPairing(pairingId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun cancelComputerPairing(pairingId: String): DataResult<Unit> =
        settingsRepository?.cancelComputerPairing(pairingId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun computerPairingStatus(pairingId: String): DataResult<ComputerPairingStatus> =
        settingsRepository?.computerPairingStatus(pairingId) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun resolveComputerPairing(pairingId: String, approve: Boolean, approvalTicket: String?): DataResult<Unit> =
        settingsRepository?.resolveComputerPairing(pairingId, approve, approvalTicket) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    fun deviceLoginPageUrl(): String = deviceLoginWebUrl((apiEnvironmentStore?.current() ?: SharedApiEnvironmentStore.Production).webUrl)

    suspend fun loadServer(): DataResult<SettingsServerSnapshot> =
        settingsRepository?.getServerSettings() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateServerProfile(request: SettingsServerProfileUpdateRequest): DataResult<SettingsServerSnapshot> =
        settingsRepository?.updateServerProfile(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun uploadServerAvatar(): DataResult<SettingsServerSnapshot> {
        val repository = settingsRepository ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        val avatarRetirement = captureCurrentServerAvatarRetirement()
        return when (val picked = platformCapabilities.pickServerAvatarFile()) {
            is DataResult.Content -> {
                val result =
                    withContext(Dispatchers.Default) {
                        repository.uploadServerAvatar(ServerAvatarUploadRequest(picked.data))
                    }
                if (
                    result is DataResult.Content &&
                    avatarRetirement != null &&
                    result.data.profile.serverId?.trim() == avatarRetirement.serverId
                ) {
                    retireCapturedAvatarSubject(
                        avatarRetirement.capture,
                        source = "server_avatar_upload"
                    )
                }
                result
            }
            is DataResult.Empty -> DataResult.Empty(picked.reason)
            is DataResult.Error -> DataResult.Error(picked.error)
            is DataResult.NoPermission -> DataResult.NoPermission(picked.blocker)
        }
    }

    suspend fun createServerInvite(request: SettingsServerInviteCreateRequest): DataResult<SettingsServerActionResult> =
        settingsRepository?.createServerInvite(request) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun revokeServerInvite(inviteId: String): DataResult<SettingsServerActionResult> =
        (settingsRepository as? SettingsServerActionRepository)?.revokeServerInvite(inviteId)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun createServerJoinLink(request: SettingsServerJoinLinkCreateRequest): DataResult<SettingsServerJoinLinkSnapshot> =
        (settingsRepository as? SettingsServerActionRepository)?.createServerJoinLink(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun revokeServerJoinLink(linkId: String): DataResult<SettingsServerActionResult> =
        (settingsRepository as? SettingsServerActionRepository)?.revokeServerJoinLink(linkId)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun deleteServer(request: SettingsServerDeleteRequest): DataResult<SettingsServerActionResult> {
        val serverId = sessionStore.readSession()?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
        val capture = captureCurrentAvatarOwnerRetirement()
        val result = settingsRepository?.deleteServer(request) ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (result is DataResult.Content && result.data.success) {
            VoiceDictationReusablePoolRegistry.invalidateServer(serverId, "server_deleted")
            retireCapturedAvatarOwners(capture, "delete_server")
        }
        return result
    }

    suspend fun updateServerAgreement(
        request: SettingsServerAgreementUpdateRequest
    ): DataResult<SettingsServerAgreementSnapshot> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateServerAgreement(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateServerOnboarding(
        request: SettingsServerOnboardingUpdateRequest
    ): DataResult<SettingsServerOnboardingSnapshot> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateServerOnboarding(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateServerTranslation(
        request: SettingsServerTranslationUpdateRequest
    ): DataResult<SettingsServerTranslationSnapshot> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateServerTranslationSettings(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateServerSidebarOrder(
        request: SettingsServerSidebarOrderUpdateRequest
    ): DataResult<SettingsServerSidebarOrderSnapshot> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateServerSidebarOrder(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateServerMemberRole(
        request: SettingsServerMemberRoleUpdateRequest
    ): DataResult<SettingsServerActionResult> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateServerMemberRole(request)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun removeServerMember(
        memberId: String,
        revokeComputerIds: List<String> = emptyList(),
    ): DataResult<SettingsServerActionResult> {
        val cleanMemberId = memberId.trim()
        val session = sessionStore.readSession()
        val serverId = session?.currentServerId?.trim().orEmpty()
        val memberKind =
            serverId.takeIf(String::isNotBlank)
                ?.let(::ServerId)
                ?.let { ownerServerId ->
                    serverMembersStore?.currentKnownMemberProfilesById(ownerServerId)?.get(cleanMemberId)?.kind
                }
                ?.takeIf { it == MemberKind.Human || it == MemberKind.Agent }
        val avatarRetirement =
            if (serverId.isNotBlank() && cleanMemberId.isNotBlank() && memberKind != null) {
                avatarCacheRuntime?.captureCurrentSubjectRetirement(
                    subject = RaftAvatarCacheSubject.Member(memberKind, cleanMemberId),
                    serverId = serverId
                )
            } else {
                null
            }
        val result =
            (settingsRepository as? SettingsServerManagementRepository)?.removeServerMember(memberId, revokeComputerIds)
                ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (result is DataResult.Content && result.data.success) {
            if (serverId.isNotBlank() && cleanMemberId.isNotBlank()) {
                serverMembersStore?.removeMember(
                    serverId = ServerId(serverId),
                    memberId = MemberId(cleanMemberId)
                )
            }
            avatarRetirement?.let { retireCapturedAvatarSubject(it, "remove_server_member") }
        }
        return result
    }

    suspend fun updateSystemChannelVisibility(
        allChannelId: String,
        hide: Boolean
    ): DataResult<SettingsServerActionResult> =
        (settingsRepository as? SettingsServerManagementRepository)?.updateSystemChannelVisibility(allChannelId, hide)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun restoreSystemChannel(): DataResult<SettingsServerActionResult> =
        (settingsRepository as? SettingsServerManagementRepository)?.restoreSystemChannel()
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun leaveServer(): DataResult<SettingsServerActionResult> {
        val serverId = sessionStore.readSession()?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
        val capture = captureCurrentAvatarOwnerRetirement()
        val result =
            (settingsRepository as? SettingsServerManagementRepository)?.leaveServer()
                ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        if (result is DataResult.Content && result.data.success) {
            VoiceDictationReusablePoolRegistry.invalidateServer(serverId, "server_left")
            retireCapturedAvatarOwners(capture, "leave_server")
        }
        return result
    }

    suspend fun loadBilling(): DataResult<SettingsBillingSnapshot> =
        settingsRepository?.getBilling() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun loadLanguageRegion(): DataResult<SettingsLanguageRegionSnapshot> =
        settingsRepository?.getLanguageRegionSettings()?.withLocalTranslationPreferences()
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun updateLanguageRegionPreference(
        request: SettingsLanguageRegionPreferenceUpdateRequest
    ): DataResult<SettingsLanguageRegionSnapshot> =
        settingsRepository?.updateLanguageRegionPreference(request)?.withLocalTranslationPreferences()
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setTranslationMode(modeKey: String): DataResult<SettingsLanguageRegionSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_translation_mode_unavailable", retryable = false))
        val mode =
            TranslationModePreference.entries.firstOrNull { it.storageKey == modeKey }
                ?: return DataResult.Error(ScreenError("settings_translation_mode_unknown", retryable = false))
        repository.setTranslationMode(mode)
        return loadLanguageRegion()
    }

    suspend fun setTranslationTargetLanguage(language: String): DataResult<SettingsLanguageRegionSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_translation_target_unavailable", retryable = false))
        val normalized = TranslationTargetLanguages.normalize(language)
        if (normalized == null && language != TranslationTargetLanguages.Browser) {
            return DataResult.Error(ScreenError("settings_translation_target_unknown", retryable = false))
        }
        repository.setTranslationTargetLanguage(normalized ?: TranslationTargetLanguages.Browser)
        return loadLanguageRegion()
    }

    suspend fun loadAppearance(): DataResult<SettingsAppearanceSnapshot> {
        val localFontSize = readLocalAppFontSize()
        return when (val result = settingsRepository?.getAppearanceSettings() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)) {
            is DataResult.Content ->
                // Never overwrite device-local font size from a server response.
                DataResult.Content(localFontSize.toSettingsAppearanceSnapshot(composerSendKey = result.data.composerSendKey))
            else -> result
        }
    }

    suspend fun updateAppearance(
        request: SettingsAppearanceUpdateRequest
    ): DataResult<SettingsAppearanceSnapshot> {
        // Strictly device-local: persist locally with ZERO network / repository calls.
        val selectedKey = writeLocalAppFontSize(request.preferredMessageBodyFontSize)
        val composerSendKey =
            sessionStore.readSession()?.user?.composerSendKey?.let(RaftComposerSendKey::fromWire)
                ?: RaftComposerSendKeyRuntime.sendKey
        return DataResult.Content(selectedKey.toSettingsAppearanceSnapshot(composerSendKey = composerSendKey))
    }

    suspend fun updateComposerSendKey(
        sendKey: RaftComposerSendKey
    ): DataResult<SettingsAppearanceSnapshot> =
        settingsRepository?.updateComposerSendKey(sendKey)
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

    suspend fun setLanguageRegionServerTranslation(enabled: Boolean): DataResult<SettingsLanguageRegionSnapshot> =
        when (val result =
            (settingsRepository as? SettingsServerManagementRepository)?.updateServerTranslationSettings(
                SettingsServerTranslationUpdateRequest(enabled)
            ) ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)) {
            is DataResult.Content -> loadLanguageRegion()
            is DataResult.Empty -> DataResult.Empty(result.reason)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }

    suspend fun loadMobile(): DataResult<SettingsMobileSnapshot> {
        val systemNotificationPermission = platformCapabilities.loadSystemNotificationPermission()
        runCatching { accountSettingsLoader() }
        return when (val result = settingsRepository?.getMobileSettings() ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)) {
            is DataResult.Content ->
                DataResult.Content(
                    result.data
                        .withLocalMobilePreferences()
                        .withSystemNotificationPermission(systemNotificationPermission)
                )
            is DataResult.Empty -> result
            is DataResult.Error -> result
            is DataResult.NoPermission -> result
        }
    }

    suspend fun loadMobilePreferences(): DataResult<SettingsMobileSnapshot> =
        DataResult.Content(
            localOnlyMobileSnapshot()
                .withLocalMobilePreferences()
                .withSystemNotificationPermission(platformCapabilities.loadSystemNotificationPermission())
        )

    suspend fun setNotificationPreference(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            notificationPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_notification_preference_unavailable", retryable = false))
        repository.setNotificationEnabled(enabled)
        return loadMobile()
    }

    suspend fun setForegroundKeepAlivePreference(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            notificationPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_notification_preference_unavailable", retryable = false))
        repository.setForegroundKeepAliveEnabled(enabled)
        return loadMobile()
    }

    suspend fun setServerMute(enabled: Boolean): DataResult<SettingsMobileSnapshot> =
        setServerNotificationMode(if (enabled) ServerPushMode.None.wireName else ServerPushMode.All.wireName)

    suspend fun setServerNotificationMode(mode: String): DataResult<SettingsMobileSnapshot> {
        val selectedMode =
            ServerPushMode.fromWire(mode)
                ?: return DataResult.Error(ScreenError("settings_server_notification_mode_unknown", retryable = false))
        val repository =
            settingsRepository as? SettingsServerActionRepository
                ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        return when (val result = repository.setServerNotificationMode(selectedMode)) {
            is DataResult.Content -> DataResult.Content(result.data.withLocalMobilePreferences())
            is DataResult.Empty -> result
            is DataResult.Error -> result
            is DataResult.NoPermission -> result
        }
    }

    /**
     * Saves the account-wide preview choice on the server, then the device copy in
     * [pushPreviewModePreferenceStore]. Returns the row as read back from the store, so the UI shows
     * what was persisted; a refused save keeps the previous choice.
     */
    suspend fun setPushPreviewMode(mode: String): DataResult<SettingsMobileSelectionSnapshot> {
        val selectedMode =
            PushPreviewMode.fromWire(mode)
                ?: return DataResult.Error(ScreenError("settings_push_preview_mode_unknown", retryable = false))
        val store =
            pushPreviewModePreferenceStore
                ?: return DataResult.Error(ScreenError("settings_push_preview_mode_unavailable", retryable = false))
        val savedOnAccount = accountPreviewModeWriter(selectedMode)
        if (savedOnAccount == false) {
            return DataResult.Error(ScreenError("settings_push_preview_mode_save_failed", retryable = true))
        }
        store.savePushPreviewMode(selectedMode.wireName)
        if (savedOnAccount == null) onLegacyPreviewModeSaved()
        diagnosticsLogger?.invoke("push_preview_mode_user_choice mode=${selectedMode.wireName} account=${savedOnAccount != null}")
        return DataResult.Content(store.pushPreviewModeSnapshot())
    }

    private fun PushPreviewModePreferenceStore.pushPreviewModeSnapshot(): SettingsMobileSelectionSnapshot =
        (PushPreviewMode.fromWire(readPushPreviewModeSync()) ?: PushPreviewMode.Full)
            .toSettingsMobileSelectionSnapshot(available = true)

    /** The preview row always shows the device-local choice; without a store it stays unavailable. */
    private fun SettingsMobileSnapshot.withPushPreviewModePreference(): SettingsMobileSnapshot {
        val store = pushPreviewModePreferenceStore ?: return this
        return copy(pushPreviewMode = store.pushPreviewModeSnapshot())
    }

    suspend fun setLocale(localeTag: String): DataResult<SettingsMobileSnapshot> {
        val repository =
            localeRepository
                ?: return DataResult.Error(ScreenError("settings_locale_unavailable", retryable = false))
        val locale =
            AppLocale.entries.firstOrNull { it.languageTag == localeTag || it.storageKey == localeTag }
                ?: return DataResult.Error(ScreenError("settings_locale_unknown", retryable = false))
        repository.selectLocale(locale)
        KmmResourceLocaleRuntime.publish(locale)
        return loadMobilePreferences()
    }

    suspend fun setMessageAlignment(alignmentKey: String): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_message_alignment_unavailable", retryable = false))
        val alignment =
            MyMessageAlignmentPreference.entries.firstOrNull {
                it.storageKey == alignmentKey || it.name.equals(alignmentKey, ignoreCase = true)
            } ?: return DataResult.Error(ScreenError("settings_message_alignment_unknown", retryable = false))
        repository.selectMyMessageAlignment(alignment)
        return loadMobilePreferences()
    }

    suspend fun setLinkOpenMode(modeKey: String): DataResult<SettingsMobileSnapshot> {
        val repository =
            linkOpenPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_link_open_mode_unavailable", retryable = false))
        val mode =
            LinkOpenMode.entries.firstOrNull {
                it.storageKey == modeKey || it.name.equals(modeKey, ignoreCase = true)
            } ?: return DataResult.Error(ScreenError("settings_link_open_mode_unknown", retryable = false))
        repository.selectLinkOpenMode(mode)
        return loadMobilePreferences()
    }

    suspend fun setCompactConsecutiveMessages(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_compact_messages_unavailable", retryable = false))
        repository.setCompactConsecutiveMessages(enabled)
        return loadMobilePreferences()
    }

    suspend fun setLongMessageCollapseEnabled(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_long_message_collapse_unavailable", retryable = false))
        repository.setLongMessageCollapseEnabled(enabled)
        return loadMobilePreferences()
    }

    suspend fun setNewMessageMenuEnabled(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_new_message_menu_unavailable", retryable = false))
        repository.setNewMessageMenuEnabled(enabled)
        return loadMobilePreferences()
    }

    suspend fun setForegroundMessageBanners(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_foreground_message_banners_unavailable", retryable = false))
        repository.setForegroundMessageBannersEnabled(enabled)
        // This control lives on the Notifications page beside server-owned
        // push mode. A local-only snapshot defaults that mode to unavailable
        // All and would overwrite the canonical server selection after the
        // foreground preference changes.
        return loadMobile()
    }

    suspend fun setComposerSendKey(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_composer_send_key_unavailable", retryable = false))
        repository.setComposerSendKeyEnabled(enabled)
        return loadMobilePreferences()
    }

    suspend fun setMultiShellHostEnabled(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_multi_shell_host_unavailable", retryable = false))
        repository.setMultiShellHostEnabled(enabled)
        return loadMobilePreferences()
    }

    fun hasChatLayoutPreferenceRepositoryForDiagnostics(): Boolean =
        chatLayoutPreferenceRepository != null

    suspend fun setDesktopModeOnLargeScreen(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_desktop_mode_unavailable", retryable = false))
        repository.setDesktopModeOnLargeScreen(enabled)
        return loadMobilePreferences()
    }

    suspend fun setServerDrawerEnabled(enabled: Boolean): DataResult<SettingsMobileSnapshot> {
        val repository =
            chatLayoutPreferenceRepository
                ?: return DataResult.Error(ScreenError("settings_server_drawer_unavailable", retryable = false))
        repository.setServerDrawerEnabled(enabled)
        return loadMobilePreferences()
    }

    suspend fun loadStorage(): DataResult<SharedSettingsStorageSnapshot> =
        platformCapabilities.loadStorage()
            .withLocalCacheClearActionIfAvailable()
            .withInAppBrowserRowIfAvailable()

    suspend fun clearStorage(target: String): DataResult<SharedSettingsStorageSnapshot> {
        if (target == SETTINGS_STORAGE_TARGET_LOCAL_CACHE && clearLocalCache != null) {
            val cleared =
                runCatchingPreservingCancellation { clearLocalCache.invoke() }
                    .getOrElse { false }
            if (!cleared) {
                return DataResult.Error(ScreenError("settings_storage_clear_failed", retryable = true))
            }
            return when (val refreshed = loadStorage()) {
                is DataResult.Content ->
                    DataResult.Content(
                        refreshed.data.copy(
                            feedback = SETTINGS_STORAGE_FEEDBACK_LOCAL_CACHE_CLEARED,
                            feedbackError = null,
                        ),
                    )
                else -> refreshed
            }
        }
        if (target == SETTINGS_STORAGE_TARGET_IN_APP_BROWSER) {
            val clearHook =
                clearInAppBrowserStorage
                    ?: return DataResult.Error(ScreenError("settings_storage_clear_unsupported", retryable = false))
            val cleared =
                runCatchingPreservingCancellation { clearHook() }
                    .getOrElse { false }
            if (!cleared) {
                return DataResult.Error(ScreenError("settings_storage_clear_failed", retryable = true))
            }
            return when (val refreshed = loadStorage()) {
                is DataResult.Content ->
                    DataResult.Content(
                        refreshed.data.copy(
                            feedback = SETTINGS_STORAGE_FEEDBACK_IN_APP_BROWSER_CLEARED,
                            feedbackError = null,
                        ),
                    )
                else -> refreshed
            }
        }
        val runtime = avatarCacheRuntime
        if (target != "imageCache" || runtime == null) {
            return platformCapabilities.clearStorage(target)
                .withLocalCacheClearActionIfAvailable()
                .withInAppBrowserRowIfAvailable()
        }
        var nativeResult: DataResult<SharedSettingsStorageSnapshot>? = null
        val receipt =
            runtime.clearAll {
                val result = platformCapabilities.clearStorage(target)
                nativeResult = result
                result is DataResult.Content
            }
        val result = nativeResult
            ?: return DataResult.Error(ScreenError("settings_storage_clear_failed", retryable = true))
        if (receipt is RaftAvatarCacheClearReceipt.Success) {
            return result.withLocalCacheClearActionIfAvailable().withInAppBrowserRowIfAvailable()
        }
        diagnosticsLogger?.invoke(
            "avatar_cache_clear result=failure stages=" +
                (receipt as RaftAvatarCacheClearReceipt.Failed).stages.joinToString(",") { it.name.lowercase() }
        )
        return when (result) {
            is DataResult.Content ->
                DataResult.Error(ScreenError("settings_avatar_cache_clear_incomplete", retryable = true))
            is DataResult.Empty -> DataResult.Empty(result.reason)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }
    }

    private fun DataResult<SharedSettingsStorageSnapshot>.withLocalCacheClearActionIfAvailable(): DataResult<SharedSettingsStorageSnapshot> {
        if (this !is DataResult.Content) return this
        if (clearLocalCache == null) return this
        val hasDatabaseRow = data.rows.any { it.target == SETTINGS_STORAGE_TARGET_LOCAL_CACHE }
        val updatedRows =
            if (hasDatabaseRow) {
                data.rows.map { row ->
                    if (row.target == SETTINGS_STORAGE_TARGET_LOCAL_CACHE) row.copy(clearEnabled = true) else row
                }
            } else {
                listOf(
                    SharedSettingsStorageRow(
                        target = SETTINGS_STORAGE_TARGET_LOCAL_CACHE,
                        title = "Local database",
                        detail = SETTINGS_STORAGE_ROW_LOCAL_CACHE_DETAIL,
                        sizeLabel = "",
                        clearEnabled = true,
                        sizeBytes = null,
                    ),
                ) + data.rows
            }
        return DataResult.Content(data.copy(rows = updatedRows))
    }

    private fun DataResult<SharedSettingsStorageSnapshot>.withInAppBrowserRowIfAvailable(): DataResult<SharedSettingsStorageSnapshot> {
        if (this !is DataResult.Content) return this
        if (clearInAppBrowserStorage == null) return this
        if (data.rows.any { it.target == SETTINGS_STORAGE_TARGET_IN_APP_BROWSER }) return this
        return DataResult.Content(
            data.copy(
                rows =
                    data.rows +
                        SharedSettingsStorageRow(
                            target = SETTINGS_STORAGE_TARGET_IN_APP_BROWSER,
                            title = "In-app browser",
                            detail = SETTINGS_STORAGE_ROW_IN_APP_BROWSER_DETAIL,
                            sizeLabel = "",
                            clearEnabled = true,
                            sizeBytes = null,
                        ),
            ),
        )
    }

    suspend fun loadAbout(): DataResult<SharedSettingsAboutSnapshot> {
        val sessionResult = runCatchingPreservingCancellation { sessionStore.readSession() }
        sessionResult.exceptionOrNull()?.let { throwable ->
            val diagnostics = throwable.toPersistenceFailureDiagnostics()
            diagnosticsLogger?.invoke(
                "about_session result=failure stage=session_read " +
                    "errorType=${diagnostics.errorType} sqliteCategory=${diagnostics.category} sqliteCode=${diagnostics.code ?: "none"}"
            )
        }
        return when (val result = platformCapabilities.loadAbout()) {
            is DataResult.Content -> DataResult.Content(result.data.withCanonicalSession(sessionResult))
            is DataResult.Empty -> result
            is DataResult.Error -> result
            is DataResult.NoPermission -> result
        }
    }

    suspend fun loadOpenSourceLicenses(): DataResult<SharedSettingsOpenSourceLicensesSnapshot> =
        platformCapabilities.loadOpenSourceLicenses()

    suspend fun loadDeveloper(): DataResult<SharedSettingsDeveloperSnapshot> {
        val envSnapshot = apiEnvironmentStore?.developerSnapshot() ?: return platformCapabilities.loadDeveloper()
        val hostDeveloper = (platformCapabilities.loadDeveloper() as? DataResult.Content)?.data
        return DataResult.Content(
            if (hostDeveloper != null) {
                envSnapshot.copy(updateCheck = hostDeveloper.updateCheck)
            } else {
                envSnapshot
            }
        )
    }

    suspend fun setApiEnvironment(environmentKey: String): DataResult<SharedSettingsDeveloperSnapshot> =
        apiEnvironmentStore?.let { store ->
            val before = store.current()
            val target =
                store.resolveSelection(environmentKey)
                    ?: return DataResult.Error(ScreenError("settings_developer_environment_unknown", retryable = false))
            return applyApiEnvironmentChange(store = store, before = before, target = target) {
                store.select(environmentKey)
            }
        } ?: platformCapabilities.setApiEnvironment(environmentKey)

    suspend fun saveApiEnvironment(request: SharedSettingsApiEnvironmentRequest): DataResult<SharedSettingsDeveloperSnapshot> =
        apiEnvironmentStore?.let { store ->
            if (SharedApiEnvironmentStore.predefined.none { it.key == request.key }) {
                when (serverVersionProbe(request.apiBaseUrl)) {
                    is ServerVersionProbe.Compatible, ServerVersionProbe.Unversioned -> Unit
                    is ServerVersionProbe.Incompatible, ServerVersionProbe.MissingVersion ->
                        return DataResult.Error(ScreenError("settings_environment_server_outdated", retryable = false))
                    ServerVersionProbe.Unreachable ->
                        return DataResult.Error(ScreenError("settings_environment_server_unreachable", retryable = true))
                }
            }
            val before = store.current()
            val target =
                store.resolve(request)
                    ?: return DataResult.Error(ScreenError("settings_developer_environment_unknown", retryable = false))
            return applyApiEnvironmentChange(store = store, before = before, target = target) {
                store.save(request)
            }
        } ?: platformCapabilities.saveApiEnvironment(request)

    suspend fun checkHandsUpdate(): DataResult<SharedSettingsDeveloperSnapshot> =
        platformCapabilities.checkHandsUpdate()

    suspend fun setHandsUpdateChannel(channel: String): DataResult<SharedSettingsDeveloperSnapshot> =
        platformCapabilities.setHandsUpdateChannel(channel)

    suspend fun checkHandsUpdateStatus(): DataResult<SharedSettingsUpdateCheckSnapshot> =
        platformCapabilities.checkHandsUpdateStatus()

    suspend fun installHandsUpdate(): DataResult<SharedSettingsUpdateCheckSnapshot> =
        platformCapabilities.installHandsUpdate()

    private suspend fun applyApiEnvironmentChange(
        store: SharedApiEnvironmentStore,
        before: SharedSettingsApiEnvironmentOption,
        target: SharedSettingsApiEnvironmentOption,
        persist: () -> SharedSettingsApiEnvironmentOption?,
    ): DataResult<SharedSettingsDeveloperSnapshot> {
        val willChange = before != target
        if (!willChange) {
            val after =
                persist()
                    ?: return DataResult.Error(ScreenError("settings_developer_environment_unknown", retryable = false))
            return DataResult.Content(
                store.developerSnapshot(feedback = "${after.label} is already selected.")
            )
        }
        return withContext(NonCancellable) {
            val previousSession =
                runCatchingPreservingCancellation { sessionStore.readSession() }.getOrNull()
            if (previousSession != null) {
                revokeAuthSessionAtBaseUrlBestEffort(
                    apiBaseUrl = before.apiBaseUrl,
                    session = previousSession,
                    timeoutMillis = apiEnvironmentLogoutTimeoutMillis,
                    diagnosticsLogger = { diagnosticsLogger?.invoke(it) },
                    source = "settings_api_environment_changed",
                    transportFactory = apiEnvironmentLogoutTransportFactory,
                )
            }
            val after =
                persist()
                    ?: return@withContext DataResult.Error(
                        ScreenError("settings_developer_environment_unknown", retryable = false)
                    )
            val changed = before != after
            if (changed) {
                val avatarRetirement =
                    avatarCacheRuntime?.captureSessionRetirement(
                        environmentId = before.apiBaseUrl,
                        session = sessionStore.readSession()
                    )
                sessionStore.clearSession(reason = "api_environment_changed", source = "settings_store")
                retireCapturedAvatarOwners(avatarRetirement, "api_environment_changed")
                runCatchingPreservingCancellation { RaftImageCacheHooks.clearImageCaches() }
                    .onFailure { diagnosticsLogger?.invoke("image_cache_clear result=failure source=api_environment_changed") }
                runCatchingPreservingCancellation { clearWebViewAuthStorage() }
                    .onFailure { diagnosticsLogger?.invoke("webview_storage_clear result=failure source=api_environment_changed") }
                RaftShareSuggestionsHostProvider.clear("api_environment_changed")
                when (val result = platformCapabilities.onApiEnvironmentChanged(before, after)) {
                    is DataResult.Content -> Unit
                    is DataResult.Empty -> Unit
                    is DataResult.Error -> diagnosticsLogger?.invoke("api_environment_changed_hook_error code=${result.error.code}")
                    is DataResult.NoPermission -> diagnosticsLogger?.invoke("api_environment_changed_hook_no_permission code=${result.blocker.code}")
                }
            }
            DataResult.Content(
                store.developerSnapshot(
                    feedback =
                        if (changed) {
                            "API server switched to ${after.label}. Sign in again to use this environment."
                        } else {
                            "${after.label} is already selected."
                        }
                )
            )
        }
    }

    private suspend fun captureCurrentAvatarOwnerRetirement(): RaftAvatarOwnerRetirementCapture? {
        val environmentId = apiEnvironmentStore?.current()?.apiBaseUrl ?: return null
        val session = sessionStore.readSession() ?: return null
        val currentServerId = session.currentServerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val owner =
            raftCurrentAvatarCacheOwner(
                environmentId = environmentId,
                session = session,
                requestedServerId = currentServerId
            ) ?: return null
        return RaftAvatarOwnerRetirementCapture(setOf(owner))
    }

    private suspend fun captureCurrentAccountAvatarRetirement(): AccountAvatarRetirementCapture? {
        val runtime = avatarCacheRuntime ?: return null
        val session = sessionStore.readSession() ?: return null
        val userId = session.user.id.trim().takeIf(String::isNotEmpty) ?: return null
        val serverId = session.currentServerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val capture =
            runtime.captureCurrentSubjectRetirement(
                subject = RaftAvatarCacheSubject.Member(MemberKind.Human, userId),
                serverId = serverId
            ) ?: return null
        return AccountAvatarRetirementCapture(userId = userId, capture = capture)
    }

    private suspend fun captureCurrentServerAvatarRetirement(): ServerAvatarRetirementCapture? {
        val runtime = avatarCacheRuntime ?: return null
        val session = sessionStore.readSession() ?: return null
        val serverId = session.currentServerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val capture =
            runtime.captureCurrentSubjectRetirement(
                subject = RaftAvatarCacheSubject.Server(serverId),
                serverId = serverId
            ) ?: return null
        return ServerAvatarRetirementCapture(serverId = serverId, capture = capture)
    }

    private suspend fun retireCapturedAvatarOwners(
        capture: RaftAvatarOwnerRetirementCapture?,
        source: String
    ) {
        val runtime = avatarCacheRuntime ?: return
        val captured = capture ?: return
        when (val receipt = runtime.retireOwners(captured, avatarCacheNativeCache)) {
            RaftAvatarCacheClearReceipt.Success -> Unit
            is RaftAvatarCacheClearReceipt.Failed ->
                diagnosticsLogger?.invoke(
                    "avatar_cache_retire result=failure source=$source stages=" +
                        receipt.stages.joinToString(",") { it.name.lowercase() }
                )
        }
    }

    private suspend fun retireCapturedAvatarSubject(
        capture: RaftAvatarSubjectRetirementCapture,
        source: String
    ) {
        val runtime = avatarCacheRuntime ?: return
        when (val receipt = runtime.retireSubject(capture, avatarCacheNativeCache)) {
            RaftAvatarCacheClearReceipt.Success -> Unit
            is RaftAvatarCacheClearReceipt.Failed ->
                diagnosticsLogger?.invoke(
                    "avatar_cache_retire result=failure source=$source stages=" +
                        receipt.stages.joinToString(",") { it.name.lowercase() }
                )
        }
    }

    suspend fun loadDiagnostics(): DataResult<SharedSettingsDiagnosticsSnapshot> =
        loadDiagnosticsSnapshot()

    suspend fun setDiagnosticFeatureFlagOverride(
        key: String,
        mode: String,
    ): DataResult<SharedSettingsDiagnosticsSnapshot> {
        return when (val result = platformCapabilities.setDiagnosticFeatureFlagOverride(key, mode)) {
            is DataResult.Content -> loadDiagnosticsSnapshot()
            is DataResult.Empty -> DataResult.Empty(result.reason)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }
    }

    /**
     * Signed-out diagnostics Apple-login toggle. This only changes local capability
     * projection (which provider buttons the login surface renders); the backend
     * `platform=mobile` gate still decides whether an Apple start call succeeds.
     */
    suspend fun setAppleSignInLocalOverride(enabled: Boolean): DataResult<SharedSettingsDiagnosticsSnapshot> {
        val store = authRuntimeCapabilityStore
            ?: return DataResult.Error(ScreenError("apple_signin_override_unavailable", retryable = false))
        store.setLocalAppleSignInOverride(enabled)
        diagnosticsLogger?.invoke("apple_signin_local_override enabled=$enabled")
        return loadDiagnosticsSnapshot()
    }

    private suspend fun SettingsMobileSnapshot.withLocalMobilePreferences(): SettingsMobileSnapshot {
        val notificationPreference = notificationPreferenceRepository?.getNotificationPreference()
        val locale = localeRepository?.getLocale()
        val chatLayout = chatLayoutPreferenceRepository?.getChatLayoutPreference()
        val linkOpenMode = linkOpenPreferenceRepository?.getLinkOpenMode()
        return copy(
            pushNotifications =
                pushNotifications.copy(
                    enabled = notificationPreference?.enabled ?: pushNotifications.enabled,
                    available = notificationPreferenceRepository != null && pushNotifications.available,
                    statusLabel =
                        when {
                            notificationPreferenceRepository == null -> "Unsupported"
                            notificationPreference?.enabled == true -> "Enabled"
                            else -> "Off"
                        },
                    detail =
                        if (notificationPreferenceRepository == null) {
                            "Local notification preference is not available on this platform."
                        } else {
                            pushNotifications.detail
                        }
                ),
            notificationPermission =
                notificationPermission.takeIf { it.available }
                    ?: SettingsMobileActionSnapshot(
                        available = true,
                        statusLabel = "Request",
                        detail = "Ask the platform for notification permission."
                    ),
            notificationSettings =
                notificationSettings.takeIf { it.available }
                    ?: SettingsMobileActionSnapshot(
                        available = true,
                        statusLabel = "Open",
                        detail = "Open system notification settings for this app."
                    ),
            testNotification =
                testNotification.copy(
                    available = sendTestEnabled,
                    statusLabel = if (sendTestEnabled) "Send" else "Disabled",
                    detail =
                        if (sendTestEnabled) {
                            "Post a local system notification to verify delivery."
                        } else {
                            testNotification.detail
                        }
                ),
            localePreference =
                locale?.toSettingsMobileSelectionSnapshot()
                    ?: localePreference.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Language preference is not available on this platform."
                    ),
            messageAlignmentPreference =
                chatLayout?.toSettingsMobileSelectionSnapshot()
                    ?: messageAlignmentPreference.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Message alignment preference is not available on this platform."
                    ),
            linkOpenMode =
                linkOpenMode?.toSettingsMobileLinkOpenModeSnapshot()
                    ?: this.linkOpenMode.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Link opening preference is not available on this platform."
                    ),
            compactConsecutiveMessages =
                chatLayout?.toSettingsMobileCompactMessagesSnapshot()
                    ?: compactConsecutiveMessages.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Compact message layout preference is not available on this platform."
                    ),
            longMessageCollapse =
                chatLayout?.toSettingsMobileLongMessageCollapseSnapshot()
                    ?: longMessageCollapse.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Long message collapse preference is not available on this platform."
                    ),
            newMessageMenu =
                chatLayout?.toSettingsMobileNewMessageMenuSnapshot()
                    ?: newMessageMenu.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "The compact message menu is not available on this platform."
                    ),
            foregroundMessageBanners =
                chatLayout?.toSettingsMobileForegroundMessageBannersSnapshot()
                    ?: foregroundMessageBanners.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Foreground message banner preference is not available on this platform."
                    ),
            composerSendKey =
                chatLayout?.toSettingsMobileComposerSendKeySnapshot()
                    ?: composerSendKey.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Composer keyboard action preference is not available on this platform."
                    ),
            multiShellHost =
                chatLayout?.toSettingsMobileMultiShellHostSnapshot()
                    ?: multiShellHost.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "Multiple app windows are not available on this platform."
                    ),
            serverDrawer =
                chatLayout?.toSettingsMobileServerDrawerSnapshot()
                    ?: serverDrawer.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "The multi-server Home drawer is not available on this platform."
                    ),
            desktopModeOnLargeScreen =
                chatLayout?.toSettingsMobileDesktopModeSnapshot()
                    ?: desktopModeOnLargeScreen.copy(
                        available = false,
                        statusLabel = "Unsupported",
                        detail = "The large-screen desktop mode preference is not available on this platform."
                    ),
        ).withPushPreviewModePreference()
    }

    private fun SettingsMobileSnapshot.withSystemNotificationPermission(
        permission: SettingsMobileActionSnapshot?
    ): SettingsMobileSnapshot =
        permission?.let { copy(notificationPermission = it) } ?: this

    private suspend fun DataResult<SettingsLanguageRegionSnapshot>.withLocalTranslationPreferences(): DataResult<SettingsLanguageRegionSnapshot> =
        when (this) {
            is DataResult.Content -> {
                val preferences = chatLayoutPreferenceRepository?.getChatLayoutPreference()
                DataResult.Content(
                    data.withLocalTranslationPreferences(
                        mode = preferences?.translationMode ?: TranslationModePreference.Default,
                        targetLanguage = preferences?.translationTargetLanguage ?: TranslationTargetLanguages.Browser
                    )
                )
            }
            is DataResult.Empty -> this
            is DataResult.Error -> this
            is DataResult.NoPermission -> this
        }

    private fun localOnlyMobileSnapshot(): SettingsMobileSnapshot =
        SettingsMobileSnapshot(
            pushNotifications =
                SettingsMobileToggleSnapshot(
                    enabled = false,
                    available = false,
                    statusLabel = "Moved",
                    detail = "Notification controls are available from Settings > Notifications."
                ),
            muteServer =
                SettingsMobileToggleSnapshot(
                    enabled = false,
                    available = false,
                    statusLabel = "Moved",
                    detail = "Workspace mute is available from Settings > Notifications."
                ),
            sendTestEnabled = false
        )

    private suspend fun loadDiagnosticsSnapshot(): DataResult<SharedSettingsDiagnosticsSnapshot> {
        val aboutResult = loadAbout()
        val hostResult = platformCapabilities.loadDiagnosticsHost()
        val about =
            when (aboutResult) {
                is DataResult.Content -> aboutResult.data
                is DataResult.Empty,
                is DataResult.Error,
                is DataResult.NoPermission -> null
            }
        val entries =
            when (hostResult) {
                is DataResult.Content -> hostResult.data.entries
                is DataResult.Empty,
                is DataResult.Error,
                is DataResult.NoPermission -> emptyList()
            }
        val loadErrors =
            listOfNotNull(
                aboutResult.settingsDiagnosticsLoadError("about"),
                hostResult.settingsDiagnosticsLoadError("logs")
            )
        return DataResult.Content(
            SharedSettingsDiagnosticsSnapshot(
                about = about,
                entries = entries,
                readStateV1 = (hostResult as? DataResult.Content)?.data?.readStateV1
                    ?: SharedSettingsReadStateV1DiagnosticSnapshot(),
                featureFlagOverrides =
                    (hostResult as? DataResult.Content)?.data?.featureFlagOverrides.orEmpty(),
                appleSignInLocalOverride = authRuntimeCapabilityStore?.current()?.localAppleSignInOverride == true,
                // Apple is always offered on iOS; the old local test toggle has no effect.
                appleSignInLocalOverrideAvailable = false,
                loadErrors = loadErrors
            )
        )
    }

    private fun <T> DataResult<T>.settingsDiagnosticsLoadError(
        label: String
    ): SharedSettingsDiagnosticsLoadError? =
        when (this) {
            is DataResult.Content -> null
            is DataResult.Empty -> SharedSettingsDiagnosticsLoadError(label, reason.errorPresentation())
            is DataResult.Error -> SharedSettingsDiagnosticsLoadError(label, error.errorPresentation())
            is DataResult.NoPermission -> SharedSettingsDiagnosticsLoadError(label, blocker.errorPresentation())
        }
}

@RaftCoreInternalApi class SharedSettingsPageContentOwner {
    private var page: SharedSettingsDestination? = null

    fun admits(candidate: SharedSettingsDestination): Boolean {
        val current = page
        if (current != null) return current == candidate
        page = candidate
        return true
    }
}

class SharedSettingsViewModel(
    dataSource: SharedSettingsDataSource,
    private val diagnosticsLogger: (String) -> Unit = {}
) : ViewModel() {
    private val pageContentOwner = SharedSettingsPageContentOwner()
    private val storeDelegate =
        lazy {
            SharedSettingsStore(
                dataSource = dataSource,
                scope = viewModelScope,
                diagnosticsLogger = diagnosticsLogger,
                standaloneNavigation = true
            )
        }
    private val contractDelegate =
        lazy {
            SharedSettingsStoreContract(
                store = storeDelegate.value,
                scope = viewModelScope
            )
        }
    val state: StateFlow<SharedSettingsState>
        get() =
            if (contractDelegate.isInitialized()) contractDelegate.value.state
            else storeDelegate.value.state

    fun dispatch(intent: SharedSettingsIntent) {
        if (!admitsPageContent(intent)) return
        if (contractDelegate.isInitialized()) {
            contractDelegate.value.dispatch(intent)
        } else {
            storeDelegate.value.dispatch(intent)
        }
    }

    suspend fun accept(intent: SharedSettingsIntent) {
        if (!admitsPageContent(intent)) return
        storeDelegate.value.accept(intent)
    }

    private fun admitsPageContent(intent: SharedSettingsIntent): Boolean {
        val page =
            when (intent) {
                SharedSettingsIntent.Start -> SharedSettingsDestination.Home
                is SharedSettingsIntent.LoadPageContent -> intent.page
                is SharedSettingsIntent.OpenComputer -> {
                    diagnosticsLogger("settings_viewmodel_navigation_intent_rejected intent=OpenComputer")
                    return false
                }
                SharedSettingsIntent.Back -> {
                    diagnosticsLogger("settings_viewmodel_navigation_intent_rejected intent=Back")
                    return false
                }
                else -> return true
            }
        val admitted = pageContentOwner.admits(page)
        if (!admitted) {
            diagnosticsLogger("settings_page_content_rebind_rejected page=${page.name}")
        }
        return admitted
    }

    override fun onCleared() {
        if (storeDelegate.isInitialized()) {
            storeDelegate.value.clear()
        }
        super.onCleared()
    }
}

private fun SharedSettingsAboutSnapshot.withCanonicalSession(
    sessionResult: Result<StoredAuthSession?>
): SharedSettingsAboutSnapshot =
    sessionResult.fold(
        onSuccess = { session ->
            if (session != null) {
                copy(
                    signedInUserLabel = session.user.bestDisplayName,
                    selectedServerLabel = session.aboutServerLabel(),
                    sessionStatusLabel = "Signed in"
                )
            } else {
                copy(
                    signedInUserLabel = "Signed out",
                    selectedServerLabel = "No selected server",
                    sessionStatusLabel = "Signed out"
                )
            }
        },
        onFailure = {
            copy(
                signedInUserLabel = "Local storage unavailable",
                selectedServerLabel = "Local storage unavailable",
                sessionStatusLabel = "Local storage unavailable"
            )
        }
    )

private fun StoredAuthSession.aboutServerLabel(): String =
    selectedServerId
        ?.let { serverId -> servers.firstOrNull { it.id == serverId }?.name?.takeIf { it.isNotBlank() } ?: serverId }
        ?: selectedServerSlug
            ?.let { serverSlug -> servers.firstOrNull { it.slug == serverSlug }?.name?.takeIf { it.isNotBlank() } ?: serverSlug }
        ?: servers.firstOrNull()?.name?.takeIf { it.isNotBlank() }
        ?: "No selected server"

class SharedSettingsStore(
    private val dataSource: SharedSettingsDataSource,
    private val scope: CoroutineScope,
    initialState: SharedSettingsState = SharedSettingsState(),
    private val diagnosticsLogger: (String) -> Unit = {},
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val diagnosticsRefreshDelay: suspend (Long) -> Unit = { delay(it) },
    /**
     * Each standalone settings page owns one destination; navigating is the host's job. A store in
     * this mode never switches its own route to another page, it only emits the navigation effect.
     */
    private val standaloneNavigation: Boolean = false,
    /** `app_setting_changed` (setting, previous, value, surface); tests record it instead. */
    private val onAppSettingChanged:
        (RaftAppSettingKey, RaftAppSettingValue, RaftAppSettingValue, RaftAppSettingSurface) -> Unit =
        RaftProductEvents::appSettingChanged,
    /** Process-wide cached update snapshot; injectable for unit test isolation. */
    private val cachedUpdateSnapshotProvider: () -> SharedSettingsUpdateCheckSnapshot? = {
        RaftAppUpdates.coordinator.state.value.snapshot
    },
) {
    // Add Computer's pairing (AddComputerPairing.kt): declared before the state, whose every write reads them.
    /** Holds the sheet's pairing: create, then renew until cancelled (closed, left the command, replaced). */
    private var addComputerPairingJob: Job? = null
    /** A pairing was asked for this showing of the command (a refused create is not asked again until it leaves). */
    private var addComputerPairingHeld = false
    private var addComputerPairingStatusJob: Job? = null
    private var addComputerPairingStatusPending = false

    /**
     * The store's state. Every write goes through [SettingsStateCell.value], so the Add Computer
     * pairing's hold follows the sheet wherever it changes: an intent, a server switch clearing the
     * page, a computers load advancing it to Connected.
     */
    private inner class SettingsStateCell(initial: SharedSettingsState) {
        val flow = MutableStateFlow(initial)
        var value: SharedSettingsState
            get() = flow.value
            set(next) {
                flow.value = next
                syncAddComputerPairing()
            }
    }

    private val _state = SettingsStateCell(initialState)
    val state: StateFlow<SharedSettingsState> = _state.flow.asStateFlow()

    private val secondFactorStepUp =
        SecondFactorStepUpCoordinator(
            stepUp = { answer -> dataSource.stepUpSecondFactor(answer) },
            onStateChange = { dialog -> _state.value = _state.value.copy(secondFactorStepUp = dialog) },
            requestTwoStepReset = { email -> dataSource.requestSecondFactorReset(email) },
            recoveryEmail = { dataSource.secondFactorRecoveryEmail() },
            passkeyOptions = { rp -> dataSource.secondFactorPasskeyAssertionOptions(rp) },
            webUrl = { target -> dataSource.secondFactorStepUpWebUrl(target) },
            webStepUp =
                secondFactorWebStepUp(
                    start = { body -> dataSource.appWebStepUpStart(body) },
                    complete = { body -> dataSource.appWebStepUpComplete(body) },
                ),
        )

    private var loadJob: Job? = null
    private var pendingCatchUpComputers = false
    private var computersObservationJob: Job? = null
    private var observedComputersServerId: String? = null
    private val pendingMachineRealtimeIds = LinkedHashSet<String>()
    private var machineRealtimeDrainActive = false
    private var serverNotificationRealtimeDrainActive = false
    private var serverNotificationRealtimeReloadPending = false
    private var computerRestartGeneration = 0L
    /** Numbers each Add Computer code request, so a late answer can't land on a newer one. */
    private var addComputerCodeRequests = 0L
    private var diagnosticsRefreshJob: Job? = null
    private var diagnosticsRefreshToken: Long = 0L
    private var authOwnerObservationJob: Job? = null
    private var serverScopeObservationJob: Job? = null
    private var observedServerScope: RaftServerScopeKey? = null
    private var serverNotificationModeMutationGeneration: Long = 0L
    private var serverNotificationModeMutation: ServerNotificationModeMutation? = null
    private var shareUsageDataMutation: ShareUsageDataMutation? = null
    private var composerSendKeyMutationGeneration: Long = 0L
    private var composerSendKeyMutation: ComposerSendKeyMutation? = null
    /** #587 site 7 (slock #16502): last scanned workspaces per (serverId, machineId) for the session. */
    private val scannedWorkspacesByKey = mutableMapOf<Pair<String, String>, List<SettingsComputerWorkspaceSnapshot>>()
    /** #587 site 7 (slock #16502): in-flight workspace scan per (serverId, machineId) so a second click/pull joins it. */
    private val workspaceScansInFlight = mutableMapOf<Pair<String, String>, CompletableDeferred<Unit>>()
    /** Worker v1 step 2: in-flight optimistic toggles keyed by (machineId, runtime) -> desired enabled state. */
    private val pendingWorkerRuntimeToggles = mutableMapOf<Pair<String, String>, Boolean>()
    private var workerRuntimesScopeGeneration: Long = 0L
    /** Bumped by explicit update check / channel-switch actions so older status checks cannot clobber them. */
    private var handsUpdateMutationGeneration: Long = 0L

    init {
        authOwnerObservationJob =
            dataSource.authSessionEvents?.let { events ->
                scope.launch {
                    events.collect(::onAuthSessionEvent)
                }
            }
        serverScopeObservationJob =
            dataSource.authSessionEvents?.let {
                scope.launch {
                    dataSource.serverScopeFlow().collect { next -> onServerScope(next) }
                }
            }
    }

    /**
     * A settings page showing one server's data (Computers, the server's profile, its
     * notifications, …) can stay on screen across a server switch: the wide layout keeps it beside
     * the server rail. When the shell moves to another server, the rows of the server the user left
     * are dropped and the page loads again for the new one, like web's server-keyed stores.
     */
    private fun onServerScope(next: RaftServerScopeKey?) {
        val previous = observedServerScope
        observedServerScope = next
        if (previous == null || next == null || previous == next) return
        val destination = _state.value.route.destination
        if (destination !in ServerScopedSettingsDestinations) return
        diagnosticsLogger(
            "settings_server_scope_changed destination=${destination.name} " +
                "from=${previous.serverId ?: "_"} to=${next.serverId ?: "_"}"
        )
        pendingMachineRealtimeIds.clear()
        pendingCatchUpComputers = false
        workerRuntimesScopeGeneration += 1L
        pendingWorkerRuntimeToggles.clear()
        stopComputersObservation()
        _state.value = _state.value.withServerScopedContentCleared()
        loadJob?.cancel()
        loadJob = scope.launch {
            syncComputersObservation(destination, next.serverId)
            loadCurrentRoute(forceComputers = true)
            drainPendingCatchUpComputers()
        }
    }

    fun dispatch(intent: SharedSettingsIntent) {
        // Single-flight: a refresh (header button, pull-to-refresh) while the same page is already
        // refreshing joins that refresh instead of cancelling and restarting it.
        if (intent == SharedSettingsIntent.CatchUpComputers) {
            val destination = _state.value.route.destination
            if (destination != SharedSettingsDestination.Computers &&
                destination != SharedSettingsDestination.ComputerDetail
            ) {
                diagnosticsLogger("settings_computers_catch_up_skip destination=${destination.name} reason=route")
                return
            }
            if (loadJob?.isActive == true) {
                pendingCatchUpComputers = true
                diagnosticsLogger("settings_computers_catch_up_coalesce destination=${destination.name} reason=in_flight")
                return
            }
        }
        val refreshDestination = intent.refreshDestination()
        if (refreshDestination != null && _state.value.isRefreshing(refreshDestination)) {
            diagnosticsLogger("settings_refresh_skip destination=${refreshDestination.name} reason=in_flight")
            return
        }
        if (intent.loadsSettingsContent) {
            loadJob?.cancel()
            loadJob =
                scope.launch {
                    accept(intent)
                    drainPendingCatchUpComputers()
                }
        } else {
            scope.launch {
                accept(intent)
            }
        }
    }

    fun clear() {
        loadJob?.cancel()
        loadJob = null
        pendingCatchUpComputers = false
        workerRuntimesScopeGeneration += 1L
        pendingWorkerRuntimeToggles.clear()
        stopComputersObservation()
        cancelDiagnosticsExpiryRefresh()
        authOwnerObservationJob?.cancel()
        authOwnerObservationJob = null
        serverScopeObservationJob?.cancel()
        serverScopeObservationJob = null
        retireServerNotificationModeMutation()
        // The screen went with the sheet open: its pairing is let go (the cancel survives the scope).
        stopAddComputerPairing()
    }

    private suspend fun drainPendingCatchUpComputers() {
        while (pendingCatchUpComputers) {
            pendingCatchUpComputers = false
            val destination = _state.value.route.destination
            if (destination != SharedSettingsDestination.Computers &&
                destination != SharedSettingsDestination.ComputerDetail
            ) {
                return
            }
            catchUpComputers()
        }
    }

    private fun stopComputersObservation() {
        computersObservationJob?.cancel()
        computersObservationJob = null
        observedComputersServerId = null
    }

    private suspend fun syncComputersObservation(
        destination: SharedSettingsDestination,
        serverIdOverride: String? = null,
    ) {
        if (destination != SharedSettingsDestination.Computers &&
            destination != SharedSettingsDestination.ComputerDetail
        ) {
            stopComputersObservation()
            return
        }
        val serverId = serverIdOverride?.trim()?.takeIf { it.isNotBlank() } ?: dataSource.currentServerIdForComputers()
        if (serverId == null) {
            stopComputersObservation()
            return
        }
        if (observedComputersServerId == serverId && computersObservationJob?.isActive == true) return
        stopComputersObservation()
        val liveFlow = dataSource.observeComputersForServer(serverId) ?: return
        observedComputersServerId = serverId
        computersObservationJob =
            scope.launch {
                liveFlow.collect { update ->
                    applyLiveComputersUpdate(serverId, update)
                }
            }
    }

    private suspend fun applyLiveComputersUpdate(
        serverId: String,
        update: SettingsComputersLiveUpdate,
    ) {
        if (observedComputersServerId != serverId) return
        val destination = _state.value.route.destination
        if (destination != SharedSettingsDestination.Computers &&
            destination != SharedSettingsDestination.ComputerDetail
        ) {
            return
        }
        if (update.hasSnapshot && update.snapshot != null) {
            val decorated = dataSource.decorateLiveComputersSnapshot(serverId, update.snapshot) ?: return
            if (observedComputersServerId != serverId) return
            val confirmedFresh = !update.seededFromDurable && !update.refreshing && update.error == null
            when (_state.value.route.destination) {
                SharedSettingsDestination.Computers -> {
                    val nextError = if (confirmedFresh) null else _state.value.routeErrorCode
                    val preservedDecorated =
                        if (pendingWorkerRuntimeToggles.isEmpty()) {
                            decorated
                        } else {
                            decorated.copy(
                                computers = decorated.computers.map { it.preservingPendingWorkerRuntimeToggles(it.id) }
                            )
                        }
                    _state.value =
                        _state.value.copy(
                            computers = ScreenLoadState.Content(preservedDecorated),
                            routeErrorCode = nextError,
                        )
                    if (confirmedFresh) computersValidatedAtMillis = nowMillis()
                    maybeAdvanceAddComputerDialogFromMachines()
                }
                SharedSettingsDestination.ComputerDetail -> {
                    val openMachineId = _state.value.route.itemId.orEmpty().trim()
                    if (openMachineId.isBlank()) return
                    val liveComputer = decorated.computers.firstOrNull { it.id == openMachineId }
                    if (liveComputer != null) {
                        when (val currentDetail = _state.value.computerDetail) {
                            is ScreenLoadState.Content -> {
                                val updatedDetail =
                                    dataSource.decorateLiveComputerDetailSnapshot(
                                        serverId,
                                        currentDetail.data,
                                        liveComputer.preservingPendingWorkerRuntimeToggles(openMachineId),
                                        decorated.computers
                                    )
                                        ?: return
                                if (
                                    observedComputersServerId != serverId ||
                                    _state.value.route.destination != SharedSettingsDestination.ComputerDetail ||
                                    _state.value.route.itemId.orEmpty().trim() != openMachineId
                                ) {
                                    return
                                }
                                val nextError = if (confirmedFresh) null else _state.value.routeErrorCode
                                _state.value =
                                    _state.value.copy(
                                        computerDetail = ScreenLoadState.Content(updatedDetail),
                                        routeErrorCode = nextError,
                                    )
                                if (confirmedFresh) computerDetailValidatedAt = openMachineId to nowMillis()
                            }
                            is ScreenLoadState.Error,
                            is ScreenLoadState.Empty,
                            is ScreenLoadState.NoPermission -> {
                                if (confirmedFresh && loadJob?.isActive != true) {
                                    loadJob = scope.launch {
                                        loadComputerDetail(openMachineId, forceComputers = false)
                                        drainPendingCatchUpComputers()
                                    }
                                }
                            }
                            ScreenLoadState.Loading -> Unit
                        }
                    } else if (
                        confirmedFresh &&
                        _state.value.computerDetail is ScreenLoadState.Content &&
                        _state.value.actionState?.inProgress != true
                    ) {
                        dataSource.forgetCachedComputerDetail(serverId, openMachineId)
                        _state.value =
                            _state.value.copy(
                                computerDetail = ScreenLoadState.Empty(EmptyReason.NoSettingsAvailable),
                            )
                    }
                }
                else -> Unit
            }
        } else if (!update.hasSnapshot && update.error != null && !update.error.retryable) {
            when (_state.value.route.destination) {
                SharedSettingsDestination.Computers -> {
                    _state.value =
                        _state.value.copy(
                            computers = ScreenLoadState.Error(update.error),
                            routeErrorCode = update.error.code,
                        )
                }
                SharedSettingsDestination.ComputerDetail -> {
                    _state.value =
                        _state.value.copy(
                            computerDetail = ScreenLoadState.Error(update.error),
                            routeErrorCode = update.error.code,
                        )
                }
                else -> Unit
            }
        }
    }

    suspend fun accept(intent: SharedSettingsIntent) {
        val change = intent.appSettingChange() ?: return acceptIntent(intent)
        val before = (_state.value.mobile as? ScreenLoadState.Content)?.data?.appSettingValue(change.first)
        acceptIntent(intent)
        val after = (_state.value.mobile as? ScreenLoadState.Content)?.data?.appSettingValue(change.first)
        // Only a saved write moves the snapshot: a failed one keeps the previous content.
        if (before != null && after != null && before != after) {
            onAppSettingChanged(change.first, before, after, change.second)
        }
    }

    private suspend fun acceptIntent(intent: SharedSettingsIntent) {
        when (intent) {
            SharedSettingsIntent.Start -> loadHome()
            is SharedSettingsIntent.LoadPageContent -> {
                cancelDiagnosticsExpiryRefresh()
                if (intent.page != SharedSettingsDestination.Notifications) {
                    retireServerNotificationModeMutation()
                }
                _state.value =
                    _state.value.copy(
                        route = SharedSettingsRoute(intent.page, intent.itemId?.trim()?.takeIf { it.isNotBlank() }),
                        routeErrorCode = null
                    )
                syncComputersObservation(intent.page)
                loadCurrentRoute()
            }
            is SharedSettingsIntent.OpenComputer -> {
                cancelDiagnosticsExpiryRefresh()
                _state.value =
                    _state.value.copy(
                        route = SharedSettingsRoute(SharedSettingsDestination.ComputerDetail, intent.machineId),
                        routeErrorCode = null
                    )
                syncComputersObservation(SharedSettingsDestination.ComputerDetail)
                loadComputerDetail(intent.machineId)
            }
            SharedSettingsIntent.Back -> {
                cancelDiagnosticsExpiryRefresh()
                retireServerNotificationModeMutation()
                stopComputersObservation()
                _state.value =
                    _state.value.copy(
                        route = SharedSettingsRoute(SharedSettingsDestination.Home),
                        routeErrorCode = null,
                        actionState = null
                    )
                loadHome()
            }
            // An explicit refresh bypasses the computers cache (the in-memory computers slice), and
            // when the local role is still guest re-reads `GET /servers` first so a user pull/retry
            // recovers from a missed `server:member-updated` event (#proj-mobile:#750).
            SharedSettingsIntent.Refresh ->
                whileRefreshing(_state.value.route.destination) {
                    when (_state.value.route.destination) {
                        SharedSettingsDestination.Computers,
                        SharedSettingsDestination.ComputerDetail,
                        SharedSettingsDestination.Server,
                        SharedSettingsDestination.Administration -> dataSource.refreshServerRoleIfGuest()
                        else -> Unit
                    }
                    loadCurrentRoute(forceComputers = true)
                }
            SharedSettingsIntent.RefreshComputers ->
                whileRefreshing(SharedSettingsDestination.Computers) {
                    dataSource.refreshServerRoleIfGuest()
                    refreshComputers()
                }
            SharedSettingsIntent.CatchUpComputers -> catchUpComputers()
            is SharedSettingsIntent.ScanComputerWorkspaces -> scanComputerWorkspaces(intent.machineId)
            SharedSettingsIntent.Logout ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState("logout", inProgress = true),
                        effect = SharedSettingsEffect.Logout
                    )
            SharedSettingsIntent.LogoutAndClearLocalData ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState("logout", inProgress = true),
                        effect = SharedSettingsEffect.LogoutAndClearLocalData
                    )
            SharedSettingsIntent.RequestNotificationPermission ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_PERMISSION, inProgress = true),
                        effect = SharedSettingsEffect.RequestNotificationPermission
                    )
            SharedSettingsIntent.OpenNotificationSettings ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_SETTINGS, inProgress = true),
                        effect = SharedSettingsEffect.OpenNotificationSettings
                    )
            SharedSettingsIntent.SendTestNotification ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_TEST_NOTIFICATION, inProgress = true),
                        effect = SharedSettingsEffect.SendTestNotification
                    )
            is SharedSettingsIntent.UpdateProfile -> {
                runAction(ACCOUNT_ACTION_PROFILE_SAVE) {
                    dataSource.updateProfile(intent.request).applyAccountActionResult(ACCOUNT_ACTION_PROFILE_SAVE)
                }
            }
            SharedSettingsIntent.RequestAccountAvatarUpload -> {
                runAction(ACCOUNT_ACTION_AVATAR_UPLOAD) {
                    dataSource.uploadAccountAvatar().applyAccountActionResult(ACCOUNT_ACTION_AVATAR_UPLOAD)
                }
            }
            is SharedSettingsIntent.ChangeAccountPassword -> {
                runAction(ACCOUNT_ACTION_PASSWORD_CHANGE) {
                    withSecondFactorStepUp(ACCOUNT_ACTION_PASSWORD_CHANGE) {
                        dataSource.changeAccountPassword(intent.request)
                    }?.applyAccountActionResult(ACCOUNT_ACTION_PASSWORD_CHANGE)
                }
            }
            is SharedSettingsIntent.SetShareUsageData -> setShareUsageData(intent.enabled)
            SharedSettingsIntent.OpenShareUsageDataPrivacy ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.OpenUrl(SHARE_USAGE_DATA_PRIVACY_URL))
            is SharedSettingsIntent.ConnectAccountProvider -> {
                runAction(ACCOUNT_ACTION_PROVIDER_CONNECT, intent.request.providerId) {
                    withSecondFactorStepUp(ACCOUNT_ACTION_PROVIDER_CONNECT, intent.request.providerId) {
                        dataSource.startAccountProviderLink(intent.request)
                    }?.applyAccountProviderLinkResult(intent.request.providerId)
                }
            }
            is SharedSettingsIntent.DisconnectAccountProvider -> {
                runAction(ACCOUNT_ACTION_PROVIDER_DISCONNECT, intent.providerId) {
                    withSecondFactorStepUp(ACCOUNT_ACTION_PROVIDER_DISCONNECT, intent.providerId) {
                        dataSource.disconnectAccountProvider(intent.providerId)
                    }?.applyAccountActionResult(ACCOUNT_ACTION_PROVIDER_DISCONNECT, intent.providerId)
                }
            }
            is SharedSettingsIntent.SecondFactorStepUp -> {
                secondFactorStepUp.accept(intent.intent)
                if (intent.intent == SecondFactorStepUpIntent.SignInAgain) accept(SharedSettingsIntent.Logout)
            }
            is SharedSettingsIntent.RegisterConnectedApp -> {
                runAction(CONNECTED_APPS_ACTION_REGISTER) {
                    dataSource.registerConnectedApp(intent.request)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_REGISTER)
                }
            }
            is SharedSettingsIntent.UpdateConnectedApp -> {
                runAction(CONNECTED_APPS_ACTION_UPDATE, intent.request.id) {
                    dataSource.updateConnectedApp(intent.request)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_UPDATE, intent.request.id)
                }
            }
            is SharedSettingsIntent.RequestConnectedAppLogoUpload -> {
                runAction(CONNECTED_APPS_ACTION_LOGO_UPLOAD, intent.clientRecordId) {
                    dataSource.uploadConnectedAppLogo(intent.clientRecordId)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_LOGO_UPLOAD, intent.clientRecordId)
                }
            }
            is SharedSettingsIntent.ClearConnectedAppLogo -> {
                runAction(CONNECTED_APPS_ACTION_LOGO_CLEAR, intent.clientRecordId) {
                    dataSource.clearConnectedAppLogo(intent.clientRecordId)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_LOGO_CLEAR, intent.clientRecordId)
                }
            }
            is SharedSettingsIntent.DeleteConnectedApp -> {
                runAction(CONNECTED_APPS_ACTION_DELETE, intent.clientRecordId) {
                    dataSource.deleteConnectedApp(intent.clientRecordId)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_DELETE, intent.clientRecordId)
                }
            }
            is SharedSettingsIntent.RequestConnectedAppPublish -> {
                runAction(CONNECTED_APPS_ACTION_PUBLISH, intent.request.id) {
                    dataSource.requestConnectedAppPublish(intent.request)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_PUBLISH, intent.request.id)
                }
            }
            is SharedSettingsIntent.InstallMarketplaceApp -> {
                runAction(CONNECTED_APPS_ACTION_INSTALL, intent.clientRecordId) {
                    dataSource.installMarketplaceApp(intent.clientRecordId)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_INSTALL, intent.clientRecordId)
                }
            }
            is SharedSettingsIntent.UninstallMarketplaceApp -> {
                runAction(CONNECTED_APPS_ACTION_UNINSTALL, intent.clientRecordId) {
                    dataSource.uninstallMarketplaceApp(intent.clientRecordId)
                        .applyConnectedAppsActionResult(CONNECTED_APPS_ACTION_UNINSTALL, intent.clientRecordId)
                }
            }
            is SharedSettingsIntent.UpdateServerProfile -> {
                val action = intent.request.serverProfileActionKey
                runAction(action) {
                    dataSource.updateServerProfile(intent.request).applyServerSnapshotActionResult(action)
                }
            }
            SharedSettingsIntent.RequestServerAvatarUpload -> {
                runAction(SERVER_ACTION_AVATAR_UPLOAD) {
                    dataSource.uploadServerAvatar().applyServerSnapshotActionResult(SERVER_ACTION_AVATAR_UPLOAD)
                }
            }
            is SharedSettingsIntent.CreateServerInvite -> {
                runAction(SERVER_ACTION_INVITE_CREATE) {
                    dataSource.createServerInvite(intent.request).applyServerActionResult(SERVER_ACTION_INVITE_CREATE)
                }
            }
            is SharedSettingsIntent.RevokeServerInvite -> {
                runAction(SERVER_ACTION_INVITE_REVOKE, intent.inviteId) {
                    dataSource.revokeServerInvite(intent.inviteId).applyServerActionResult(SERVER_ACTION_INVITE_REVOKE, intent.inviteId)
                }
            }
            is SharedSettingsIntent.CreateServerJoinLink -> {
                runAction(SERVER_ACTION_JOIN_LINK_CREATE) {
                    dataSource.createServerJoinLink(intent.request).applyServerSnapshotReloadResult(SERVER_ACTION_JOIN_LINK_CREATE)
                }
            }
            is SharedSettingsIntent.RevokeServerJoinLink -> {
                runAction(SERVER_ACTION_JOIN_LINK_REVOKE, intent.linkId) {
                    dataSource.revokeServerJoinLink(intent.linkId).applyServerActionResult(SERVER_ACTION_JOIN_LINK_REVOKE, intent.linkId)
                }
            }
            is SharedSettingsIntent.RenameComputer -> {
                runAction(COMPUTER_ACTION_RENAME, intent.request.machineId) {
                    dataSource.renameComputer(intent.request).applyComputerSnapshotActionResult(COMPUTER_ACTION_RENAME, intent.request.machineId)
                }
            }
            is SharedSettingsIntent.UpdateComputerDescription -> {
                runAction(COMPUTER_ACTION_DESCRIPTION, intent.request.machineId) {
                    dataSource.updateComputerDescription(intent.request).applyComputerSnapshotActionResult(COMPUTER_ACTION_DESCRIPTION, intent.request.machineId)
                }
            }
            is SharedSettingsIntent.DeleteComputer -> {
                runAction(COMPUTER_ACTION_DELETE, intent.machineId) {
                    dataSource.deleteComputer(intent.machineId).applyComputerDeleteActionResult(COMPUTER_ACTION_DELETE, intent.machineId)
                }
            }
            is SharedSettingsIntent.ForgetDeletedComputer -> {
                val current = _state.value.computers
                if (current is ScreenLoadState.Content) {
                    val remaining = current.data.computers.filterNot { it.id == intent.machineId }
                    if (remaining.size != current.data.computers.size) {
                        _state.value =
                            _state.value.copy(
                                computers = ScreenLoadState.Content(current.data.copy(computers = remaining))
                            )
                    }
                }
                DataResult.Content(
                    SettingsComputerActionResult(machineId = intent.machineId, success = true, action = "delete")
                ).applyComputerDeleteActionResult(COMPUTER_ACTION_DELETE, intent.machineId)
            }
            is SharedSettingsIntent.RestartComputer -> restartComputer(intent.machineId)
            is SharedSettingsIntent.UpgradeComputer -> upgradeComputer(intent.machineId, intent.targetVersion)
            is SharedSettingsIntent.SetComputerOwner -> {
                runAction(COMPUTER_ACTION_OWNER, intent.request.machineId) {
                    dataSource.setComputerOwner(intent.request).applyComputerActionReloadResult(COMPUTER_ACTION_OWNER, intent.request.machineId)
                }
            }
            is SharedSettingsIntent.SetComputerWorkerRuntimes ->
                setComputerWorkerRuntimes(intent.machineId, intent.runtime, intent.enabled)
            is SharedSettingsIntent.CopyComputerCommand -> {
                val command = intent.command.trim().takeIf { it.isNotBlank() } ?: return
                _state.value = _state.value.copy(effect = SharedSettingsEffect.CopyText(command))
            }
            SharedSettingsIntent.OpenComputerInstallGuide ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.OpenUrl(COMPUTER_INSTALL_DOCS_URL))
            is SharedSettingsIntent.RotateComputerKey -> {
                runAction(COMPUTER_ACTION_ROTATE_KEY, intent.machineId) {
                    withSecondFactorStepUp(COMPUTER_ACTION_ROTATE_KEY, intent.machineId) {
                        dataSource.rotateComputerKey(intent.machineId)
                    }?.applyComputerRotateKeyActionResult(COMPUTER_ACTION_ROTATE_KEY, intent.machineId)
                }
            }
            is SharedSettingsIntent.RegisterComputer -> {
                runAction(COMPUTER_ACTION_REGISTER) {
                    // The rows as they stand before the user can run the command (web connection baseline).
                    val baseline =
                        (_state.value.computers as? ScreenLoadState.Content)?.data?.computers.orEmpty()
                            .map { it.toAddComputerBaselineEntry() }
                    _state.value = _state.value.copy(
                        addComputerDialog = _state.value.addComputerDialog?.copy(
                            registering = true,
                            errorMessage = null,
                            screenError = null,
                            permissionBlocker = null,
                            emptyReason = null,
                            baseline = baseline
                        )
                    )
                    // Two-step verification on: "Verify it's you" first, then the same registration
                    // once more (web machineStore `withSecondFactorStepUp`). Closing it ends quietly.
                    val result =
                        withSecondFactorStepUp(COMPUTER_ACTION_REGISTER) { dataSource.registerComputer(intent.request) }
                            ?: run {
                                _state.value = _state.value.copy(
                                    addComputerDialog = _state.value.addComputerDialog?.copy(registering = false)
                                )
                                return@runAction
                            }
                    when (result) {
                        is DataResult.Content -> {
                            val state = _state.value.addComputerDialog
                            val commandContext = dataSource.addComputerCommandContext()
                            _state.value = _state.value.copy(
                                addComputerDialog = state?.copy(
                                    step = AddComputerStep.Waiting,
                                    machineId = result.data.machine.id,
                                    registeredMachineId = result.data.machine.id,
                                    apiKeyPrefix = result.data.apiKeyPrefix,
                                    commandContext = commandContext,
                                    registering = false,
                                    errorMessage = null,
                                    screenError = null,
                                    permissionBlocker = null,
                                    emptyReason = null
                                )
                            )
                            dataSource.loadComputers(forceComputers = true).applyToComputersListState()
                            result.applyComputerRegisterActionResult(result.data.machine.id)
                        }
                        is DataResult.Empty -> {
                            _state.value = _state.value.copy(
                                addComputerDialog = _state.value.addComputerDialog?.copy(
                                    registering = false,
                                    errorMessage = null,
                                    screenError = null,
                                    permissionBlocker = null,
                                    emptyReason = result.reason
                                )
                            )
                            result.applyComputerRegisterActionResult()
                        }
                        is DataResult.Error -> {
                            _state.value = _state.value.copy(
                                addComputerDialog = _state.value.addComputerDialog?.copy(
                                    registering = false,
                                    errorMessage = null,
                                    screenError = result.error,
                                    permissionBlocker = null,
                                    emptyReason = null
                                )
                            )
                            result.applyComputerRegisterActionResult()
                        }
                        is DataResult.NoPermission -> {
                            _state.value = _state.value.copy(
                                addComputerDialog = _state.value.addComputerDialog?.copy(
                                    registering = false,
                                    errorMessage = null,
                                    screenError = null,
                                    permissionBlocker = result.blocker,
                                    emptyReason = null
                                )
                            )
                            result.applyComputerRegisterActionResult()
                        }
                    }
                }
            }
            is SharedSettingsIntent.ShowAddComputerDialog -> {
                if (_state.value.addComputerDialog == null) {
                    val snapshot = (_state.value.computers as? ScreenLoadState.Content)?.data
                    val commandContext = snapshot?.commandContext ?: dataSource.addComputerCommandContext()
                    val planDisplayName = dataSource.addComputerPlanDisplayName()
                    val addsOwnComputer = dataSource.addComputerAddsOwnComputer()
                    _state.value = _state.value.copy(
                        addComputerDialog =
                            _state.value.addComputerDialog
                                ?: _state.value.computers.toAddComputerDialogState(
                                    commandContext = commandContext,
                                    planDisplayName = planDisplayName,
                                    addsOwnComputer = addsOwnComputer,
                                )
                    )
                }
            }
            is SharedSettingsIntent.DismissAddComputerDialog -> dismissAddComputerDialog(cleanupPendingMachine = true)
            is SharedSettingsIntent.SetAddComputerStep -> {
                val current = _state.value.addComputerDialog
                if (current != null) {
                    val enteringWaiting = intent.step == AddComputerStep.Waiting && current.step != AddComputerStep.Waiting
                    val snapshot = (_state.value.computers as? ScreenLoadState.Content)?.data
                    val commandContext =
                        if (enteringWaiting) {
                            current.commandContext ?: snapshot?.commandContext ?: dataSource.addComputerCommandContext()
                        } else {
                            current.commandContext
                        }
                    val baseline =
                        if (enteringWaiting && current.baseline.isEmpty()) {
                            snapshot?.computers.orEmpty().map { it.toAddComputerBaselineEntry() }
                        } else {
                            current.baseline
                        }
                    _state.value = _state.value.copy(
                        addComputerDialog =
                            current.copy(
                                step = intent.step,
                                commandContext = commandContext,
                                baseline = baseline,
                                confirmedMatch = if (enteringWaiting) false else current.confirmedMatch,
                            )
                    )
                }
            }
            is SharedSettingsIntent.SetAddComputerType ->
                _state.value = _state.value.copy(
                    addComputerDialog = _state.value.addComputerDialog?.copy(machineType = intent.machineType)
                )
            is SharedSettingsIntent.SetAddComputerName ->
                _state.value = _state.value.copy(
                    addComputerDialog = _state.value.addComputerDialog?.copy(name = intent.name)
                )
            is SharedSettingsIntent.SetAddComputerRegistration ->
                _state.value = _state.value.copy(
                    addComputerDialog = _state.value.addComputerDialog?.copy(
                        machineId = intent.machineId,
                        apiKeyPrefix = intent.apiKeyPrefix,
                        step = AddComputerStep.Waiting
                    )
                )
            is SharedSettingsIntent.SetAddComputerError ->
                _state.value = _state.value.copy(
                    addComputerDialog =
                        _state.value.addComputerDialog?.copy(
                            errorMessage = intent.message,
                            screenError = null,
                            permissionBlocker = null,
                            emptyReason = null
                        )
                )
            is SharedSettingsIntent.PollAddComputerMachineStatus ->
                scope.launch {
                    dataSource.loadComputers(forceComputers = true).applyToComputersListState()
                    maybeAdvanceAddComputerDialogFromMachines()
                }
            is SharedSettingsIntent.SetAddComputerConfirmedMatch ->
                _state.value = _state.value.copy(
                    addComputerDialog = _state.value.addComputerDialog?.copy(confirmedMatch = intent.confirmed)
                )
            SharedSettingsIntent.CompleteAddComputerDialog ->
                scope.launch { completeAddComputerDialog() }
            SharedSettingsIntent.ToggleAddComputerCode -> updateAddComputerCode { it.toggled() }
            is SharedSettingsIntent.SetAddComputerCode -> updateAddComputerCode { it.typed(intent.code) }
            SharedSettingsIntent.SubmitAddComputerCode -> describeAddComputerCode()
            SharedSettingsIntent.ApproveAddComputerCode -> resolveAddComputerCode(approve = true)
            SharedSettingsIntent.DenyAddComputerCode -> resolveAddComputerCode(approve = false)
            SharedSettingsIntent.ResetAddComputerCode -> updateAddComputerCode { it.differentCode() }
            SharedSettingsIntent.OpenAddComputerDeviceLoginPage -> {
                // Web openDeviceLoginPage: the window closes and the page opens, the code typed there again.
                if (_state.value.addComputerDialog == null) return
                dismissAddComputerDialog(cleanupPendingMachine = true)
                _state.value = _state.value.copy(effect = SharedSettingsEffect.OpenDeviceLoginPage(dataSource.deviceLoginPageUrl()))
            }
            SharedSettingsIntent.PollAddComputerPairing -> readAddComputerPairingStatus()
            SharedSettingsIntent.FinishAddComputerAlreadyAttached -> {
                val dialog = _state.value.addComputerDialog ?: return
                val machineId = dialog.alreadyAttached?.machine?.id
                dismissAddComputerDialog(cleanupPendingMachine = true)
                if (machineId != null) _state.value = _state.value.copy(effect = SharedSettingsEffect.OpenComputer(machineId))
            }
            is SharedSettingsIntent.ApplyRealtimeEvent -> applyRealtimeEvent(intent.serverId, intent.event)
            is SharedSettingsIntent.UpdateServerAgreement -> {
                runAction(SERVER_ACTION_AGREEMENT_SAVE) {
                    dataSource.updateServerAgreement(intent.request).applyServerSnapshotReloadResult(SERVER_ACTION_AGREEMENT_SAVE)
                }
            }
            is SharedSettingsIntent.UpdateServerOnboarding -> {
                runAction(SERVER_ACTION_ONBOARDING_SAVE) {
                    dataSource.updateServerOnboarding(intent.request).applyServerSnapshotReloadResult(SERVER_ACTION_ONBOARDING_SAVE)
                }
            }
            is SharedSettingsIntent.UpdateServerTranslation -> {
                runAction(SERVER_ACTION_TRANSLATION_TOGGLE) {
                    dataSource.updateServerTranslation(intent.request).applyServerSnapshotReloadResult(SERVER_ACTION_TRANSLATION_TOGGLE)
                }
            }
            is SharedSettingsIntent.UpdateServerSidebarOrder -> {
                runAction(SERVER_ACTION_SIDEBAR_ORDER) {
                    dataSource.updateServerSidebarOrder(intent.request).applyServerSnapshotReloadResult(SERVER_ACTION_SIDEBAR_ORDER)
                }
            }
            is SharedSettingsIntent.UpdateServerMemberRole -> {
                runAction(SERVER_ACTION_MEMBER_ROLE, intent.request.memberId) {
                    dataSource.updateServerMemberRole(intent.request).applyServerActionResult(SERVER_ACTION_MEMBER_ROLE, intent.request.memberId)
                }
            }
            is SharedSettingsIntent.UpdateSystemChannelVisibility -> {
                runAction(SERVER_ACTION_SYSTEM_CHANNEL_HIDE) {
                    dataSource.updateSystemChannelVisibility(intent.allChannelId, intent.hide).applyServerSnapshotReloadResult(SERVER_ACTION_SYSTEM_CHANNEL_HIDE)
                }
            }
            is SharedSettingsIntent.RestoreSystemChannel -> {
                runAction(SERVER_ACTION_SYSTEM_CHANNEL_RESTORE) {
                    dataSource.restoreSystemChannel().applyServerSnapshotReloadResult(SERVER_ACTION_SYSTEM_CHANNEL_RESTORE)
                }
            }
            is SharedSettingsIntent.RemoveServerMember -> {
                runAction(SERVER_ACTION_MEMBER_REMOVE, intent.memberId) {
                    dataSource.removeServerMember(intent.memberId, intent.revokeComputerIds)
                        .applyServerActionResult(SERVER_ACTION_MEMBER_REMOVE, intent.memberId)
                }
            }
            SharedSettingsIntent.LeaveServer -> {
                runAction(SERVER_ACTION_LEAVE) {
                    when (val result = dataSource.leaveServer()) {
                        // Left: the server is no longer this account's to read, so its snapshot is
                        // not reloaded (that read would fail and read as a failed leave); the page
                        // reloads the server list and closes.
                        is DataResult.Content ->
                            _state.value =
                                _state.value.copy(actionState = SharedSettingsActionState(SERVER_ACTION_LEAVE, inProgress = false))
                        else -> result.applyServerActionResult(SERVER_ACTION_LEAVE)
                    }
                }
            }
            is SharedSettingsIntent.DeleteServer -> {
                runAction(SERVER_ACTION_DELETE) {
                    when (val result = dataSource.deleteServer(intent.request)) {
                        // Deleted (web serverStore `deleteServer`: DELETE /servers/:id, then the same
                        // membership-removed path as leaving): the server is gone, so its snapshot is
                        // not reloaded (that read would fail and read as a failed delete); the page
                        // reloads the server list and closes, as after Leave.
                        is DataResult.Content ->
                            _state.value =
                                _state.value.copy(actionState = SharedSettingsActionState(SERVER_ACTION_DELETE, inProgress = false))
                        else -> result.applyServerActionResult(SERVER_ACTION_DELETE)
                    }
                }
            }
            is SharedSettingsIntent.RequestServerConfirmation ->
                _state.value =
                    _state.value.copy(
                        actionState =
                            SharedSettingsActionState(
                                SERVER_ACTION_CONFIRM,
                                itemId = serverConfirmationItemId(intent.action, intent.itemId),
                                inProgress = false
                            )
                    )
            is SharedSettingsIntent.CompleteSystemNotificationAction ->
                completeSystemNotificationAction(intent.action, intent.result)
            is SharedSettingsIntent.SetNotificationPreference -> {
                if (serverNotificationModeMutation != null) return
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_NOTIFICATION_PREFERENCE, inProgress = true)
                    )
                dataSource.setNotificationPreference(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_NOTIFICATION_PREFERENCE)
            }
            is SharedSettingsIntent.SetForegroundKeepAlivePreference -> {
                if (serverNotificationModeMutation != null) return
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_FOREGROUND_KEEP_ALIVE, inProgress = true)
                    )
                dataSource.setForegroundKeepAlivePreference(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_FOREGROUND_KEEP_ALIVE)
            }
            is SharedSettingsIntent.SetServerMute -> {
                if (serverNotificationModeMutation != null) return
                val shownMute = (_state.value.mobile as? ScreenLoadState.Content)?.data?.muteServer
                if (shownMute != null && !shownMute.available) return
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_SERVER_MUTE, inProgress = true)
                    )
                dataSource.setServerMute(intent.enabled).applyMobileActionResult(MOBILE_ACTION_SERVER_MUTE)
            }
            is SharedSettingsIntent.SetServerNotificationMode -> {
                setServerNotificationMode(intent.mode)
            }
            is SharedSettingsIntent.SetPushPreviewMode -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_PUSH_PREVIEW_MODE, inProgress = true)
                    )
                val nextMobile: DataResult<SettingsMobileSnapshot> =
                    when (val result = dataSource.setPushPreviewMode(intent.mode)) {
                        // Only the preview row changes; the rest of the visible snapshot stays as loaded.
                        is DataResult.Content ->
                            (_state.value.mobile as? ScreenLoadState.Content)?.data
                                ?.let { visible -> DataResult.Content(visible.copy(pushPreviewMode = result.data)) }
                                ?: dataSource.loadMobilePreferences()
                        is DataResult.Empty -> DataResult.Empty(result.reason)
                        is DataResult.Error -> DataResult.Error(result.error)
                        is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
                    }
                nextMobile.applyMobileActionResult(MOBILE_ACTION_PUSH_PREVIEW_MODE)
            }
            is SharedSettingsIntent.SetLanguageRegionServerTranslation -> {
                runAction(LANGUAGE_REGION_ACTION_SERVER_TRANSLATION) {
                    dataSource.setLanguageRegionServerTranslation(intent.enabled)
                        .applyLanguageRegionActionResult(LANGUAGE_REGION_ACTION_SERVER_TRANSLATION)
                }
            }
            is SharedSettingsIntent.SetTranslationMode -> {
                runAction(LANGUAGE_REGION_ACTION_TRANSLATION_DISPLAY) {
                    dataSource.setTranslationMode(intent.mode)
                        .applyLanguageRegionActionResult(LANGUAGE_REGION_ACTION_TRANSLATION_DISPLAY)
                }
            }
            is SharedSettingsIntent.SetTranslationTargetLanguage -> {
                runAction(LANGUAGE_REGION_ACTION_LANGUAGE) {
                    dataSource.setTranslationTargetLanguage(intent.language)
                        .applyLanguageRegionActionResult(LANGUAGE_REGION_ACTION_LANGUAGE)
                }
            }
            is SharedSettingsIntent.UpdateLanguageRegionPreference -> {
                val action = intent.request.toLanguageRegionAction()
                runAction(action) {
                    dataSource.updateLanguageRegionPreference(intent.request).applyLanguageRegionActionResult(action)
                }
            }
            is SharedSettingsIntent.UpdateAppearance -> {
                runAction(APPEARANCE_ACTION_MESSAGE_FONT_SIZE) {
                    dataSource.updateAppearance(intent.request)
                        .preservingPendingComposerSendKey()
                        .applyAppearanceActionResult(APPEARANCE_ACTION_MESSAGE_FONT_SIZE)
                }
            }
            is SharedSettingsIntent.UpdateComposerSendKey -> updateComposerSendKey(intent.sendKey)
            is SharedSettingsIntent.SetLocale -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_LANGUAGE, inProgress = true)
                    )
                dataSource.setLocale(intent.localeTag).applyMobileActionResult(MOBILE_ACTION_LANGUAGE)
            }
            is SharedSettingsIntent.SetMessageAlignment -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_MESSAGE_ALIGNMENT, inProgress = true)
                    )
                dataSource.setMessageAlignment(intent.alignment)
                    .applyMobileActionResult(MOBILE_ACTION_MESSAGE_ALIGNMENT)
            }
            is SharedSettingsIntent.SetLinkOpenMode -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_LINK_OPEN_MODE, inProgress = true)
                    )
                dataSource.setLinkOpenMode(intent.mode)
                    .applyMobileActionResult(MOBILE_ACTION_LINK_OPEN_MODE)
            }
            is SharedSettingsIntent.SetCompactConsecutiveMessages -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_COMPACT_MESSAGES, inProgress = true)
                    )
                dataSource.setCompactConsecutiveMessages(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_COMPACT_MESSAGES)
            }
            is SharedSettingsIntent.SetLongMessageCollapseEnabled -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_LONG_MESSAGE_COLLAPSE, inProgress = true)
                    )
                dataSource.setLongMessageCollapseEnabled(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_LONG_MESSAGE_COLLAPSE)
            }
            is SharedSettingsIntent.SetNewMessageMenuEnabled -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_NEW_MESSAGE_MENU, inProgress = true)
                    )
                dataSource.setNewMessageMenuEnabled(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_NEW_MESSAGE_MENU)
            }
            is SharedSettingsIntent.SetForegroundMessageBanners -> {
                if (serverNotificationModeMutation != null) return
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS, inProgress = true)
                    )
                dataSource.setForegroundMessageBanners(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS)
            }
            is SharedSettingsIntent.SetComposerSendKey -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_COMPOSER_SEND_KEY, inProgress = true)
                    )
                dataSource.setComposerSendKey(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_COMPOSER_SEND_KEY)
            }
            is SharedSettingsIntent.SetMultiShellHostEnabled -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_MULTI_SHELL_HOST, inProgress = true)
                    )
                dataSource.setMultiShellHostEnabled(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_MULTI_SHELL_HOST)
            }
            is SharedSettingsIntent.SetDesktopModeOnLargeScreen -> {
                diagnosticsLogger(
                    "settings_desktop_mode_dispatch enabled=${intent.enabled} " +
                        "hasRepository=${dataSource.hasChatLayoutPreferenceRepositoryForDiagnostics()}"
                )
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_DESKTOP_MODE, inProgress = true)
                    )
                val result = dataSource.setDesktopModeOnLargeScreen(intent.enabled)
                diagnosticsLogger(
                    "settings_desktop_mode_result result=${result.settingsStoreDiagnosticsResult()}"
                )
                result.applyMobileActionResult(MOBILE_ACTION_DESKTOP_MODE)
            }
            is SharedSettingsIntent.SetServerDrawerEnabled -> {
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState(MOBILE_ACTION_SERVER_DRAWER, inProgress = true)
                    )
                dataSource.setServerDrawerEnabled(intent.enabled)
                    .applyMobileActionResult(MOBILE_ACTION_SERVER_DRAWER)
            }
            SharedSettingsIntent.RefreshStorage -> {
                _state.value = _state.value.copy(route = SharedSettingsRoute(SharedSettingsDestination.Storage))
                loadStorage()
            }
            is SharedSettingsIntent.ClearStorage ->
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState("clearStorage", itemId = intent.target, inProgress = true),
                        effect = SharedSettingsEffect.ClearStorage(intent.target)
                    )
            is SharedSettingsIntent.SetApiEnvironment -> {
                val changedMessage = apiEnvironmentChangedMessage(intent.environmentKey)
                runAction(DEVELOPER_ACTION_API_ENVIRONMENT, intent.environmentKey) {
                    dataSource.setApiEnvironment(intent.environmentKey)
                        .applyDeveloperActionResult(
                            DEVELOPER_ACTION_API_ENVIRONMENT,
                            intent.environmentKey,
                            changedMessage
                        )
                }
            }
            is SharedSettingsIntent.SaveApiEnvironment -> {
                val changedMessage = apiEnvironmentChangedMessage(intent.request)
                runAction(DEVELOPER_ACTION_API_ENVIRONMENT, intent.request.key) {
                    dataSource.saveApiEnvironment(intent.request)
                        .applyDeveloperActionResult(
                            DEVELOPER_ACTION_API_ENVIRONMENT,
                            intent.request.key,
                            changedMessage
                        )
                }
            }
            SharedSettingsIntent.CheckHandsUpdate -> {
                handsUpdateMutationGeneration += 1L
                runAction(DEVELOPER_ACTION_HANDS_UPDATE_CHECK) {
                    dataSource.checkHandsUpdate()
                        .applyDeveloperActionResult(DEVELOPER_ACTION_HANDS_UPDATE_CHECK)
                }
            }
            is SharedSettingsIntent.SetHandsUpdateChannel -> {
                handsUpdateMutationGeneration += 1L
                runAction(DEVELOPER_ACTION_HANDS_UPDATE_CHANNEL) {
                    dataSource.setHandsUpdateChannel(intent.channel)
                        .applyDeveloperActionResult(DEVELOPER_ACTION_HANDS_UPDATE_CHANNEL)
                }
            }
            SharedSettingsIntent.RefreshHandsUpdateStatus -> {
                val updateGeneration = handsUpdateMutationGeneration
                val updateResult = dataSource.checkHandsUpdateStatus()
                if (updateResult is DataResult.Content && handsUpdateMutationGeneration == updateGeneration) {
                    val currentDeveloper =
                        (_state.value.developer as? ScreenLoadState.Content)?.data
                            ?: (dataSource.loadDeveloper() as? DataResult.Content)?.data
                    if (currentDeveloper != null) {
                        _state.value =
                            _state.value.copy(
                                developer =
                                    ScreenLoadState.Content(
                                        currentDeveloper.copy(
                                            updateCheck = updateResult.data.preservingChannelMetadataFrom(currentDeveloper.updateCheck)
                                        )
                                    )
                            )
                    }
                }
            }
            is SharedSettingsIntent.CompleteStorageClear ->
                completeStorageClear(intent)
            SharedSettingsIntent.CopyDiagnostics ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.CopyDiagnostics)
            SharedSettingsIntent.ShareDiagnostics ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.ShareDiagnostics)
            SharedSettingsIntent.ClearDiagnostics ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.ClearDiagnostics)
            is SharedSettingsIntent.SetDiagnosticFeatureFlagOverride -> {
                cancelDiagnosticsExpiryRefresh()
                _state.value =
                    _state.value.copy(
                        actionState = SharedSettingsActionState("diagnosticFeatureFlagOverride:${intent.key}", inProgress = true)
                    )
                dataSource.setDiagnosticFeatureFlagOverride(intent.key, intent.mode)
                    .applyDiagnosticsActionResult("diagnosticFeatureFlagOverride:${intent.key}")
            }
            SharedSettingsIntent.SendFeedback ->
                _state.value = _state.value.copy(effect = SharedSettingsEffect.SendFeedback)
            SharedSettingsIntent.ConsumeEffect ->
                _state.value = _state.value.copy(effect = null)
        }
    }

    private suspend fun loadHome() {
        dataSource.loadHome().applyToState(SharedSettingsDestination.Home) { copy(home = it) }
    }

    private suspend fun loadCurrentRoute(forceComputers: Boolean = false) {
        when (val destination = _state.value.route.destination) {
            SharedSettingsDestination.Home -> loadHome()
            SharedSettingsDestination.Account ->
                dataSource.loadAccount().preservingPendingShareUsageData().applyToState(destination) { copy(account = it) }
            SharedSettingsDestination.Computers -> {
                // Cache-first: paint the last known list at once, then validate it once.
                val cached = if (forceComputers) null else dataSource.cachedComputers()
                cached?.applyToState(destination) { copy(computers = it) }
                val fresh = dataSource.loadComputers(forceComputers = forceComputers || cached != null)
                fresh.applyToState(destination) { copy(computers = it) }
                if (fresh is DataResult.Content) computersValidatedAtMillis = nowMillis()
                // Lost access (403 / 404) evicted the cached list: the stale rows must not stay.
                if (cached != null && fresh !is DataResult.Content && dataSource.cachedComputers() == null) {
                    _state.value = _state.value.copy(computers = fresh.toScreenLoadState())
                }
            }
            SharedSettingsDestination.ComputerDetail -> {
                val machineId = _state.value.route.itemId.orEmpty()
                val serverKey = dataSource.currentServerIdForComputers().orEmpty()
                val cached =
                    if (forceComputers || machineId.isBlank()) null else dataSource.cachedComputerDetail(machineId)?.withRememberedWorkspaces(serverKey)
                if (cached == null) {
                    loadComputerDetail(machineId, forceComputers = forceComputers)
                } else {
                    cached.applyToState(destination) { copy(computerDetail = it) }
                    val fresh = dataSource.loadComputerDetail(machineId, forceComputers = true).withRememberedWorkspaces(serverKey)
                    fresh.applyToState(destination) { copy(computerDetail = it) }
                    if (fresh is DataResult.Content) computerDetailValidatedAt = machineId to nowMillis()
                    // The machine was deleted or access was lost: its cached page was forgotten.
                    if (fresh !is DataResult.Content && dataSource.cachedComputerDetail(machineId) == null) {
                        _state.value = _state.value.copy(computerDetail = fresh.toScreenLoadState())
                    }
                }
            }
            SharedSettingsDestination.Server ->
                dataSource.loadServer().applyToState(destination) { copy(server = it) }
            SharedSettingsDestination.Administration ->
                dataSource.loadServer().applyToState(destination) { copy(server = it) }
            SharedSettingsDestination.ConnectedApps ->
                dataSource.loadConnectedApps().applyToState(destination) { copy(connectedApps = it) }
            SharedSettingsDestination.Billing ->
                dataSource.loadBilling().applyToState(destination) { copy(billing = it) }
            SharedSettingsDestination.LanguageRegion -> {
                dataSource.loadMobilePreferences().applyToState(destination) { copy(mobile = it) }
                dataSource.loadLanguageRegion().applyToState(destination) { copy(languageRegion = it) }
            }
            SharedSettingsDestination.Appearance -> {
                // The desktop app shows the app preferences (Mobile's cards) under Appearance, like the web.
                dataSource.loadMobilePreferences().applyToState(destination) { copy(mobile = it) }
                dataSource.loadAppearance().preservingPendingComposerSendKey().applyToState(destination) { copy(appearance = it) }
            }
            SharedSettingsDestination.Notifications ->
                dataSource.loadMobile().preservingPendingServerNotificationMode()
                    .applyToState(destination) { copy(mobile = it) }
            SharedSettingsDestination.Mobile ->
                dataSource.loadMobilePreferences().applyToState(destination) { copy(mobile = it) }
            SharedSettingsDestination.Storage -> loadStorage()
            SharedSettingsDestination.About ->
                loadAboutWithUpdateStatus()
            SharedSettingsDestination.OpenSourceLicenses ->
                dataSource.loadOpenSourceLicenses().applyToState(destination) { copy(openSourceLicenses = it) }
            SharedSettingsDestination.Developer ->
                dataSource.loadDeveloper().applyToState(destination) { copy(developer = it) }
            SharedSettingsDestination.Diagnostics ->
                loadDiagnostics()
            SharedSettingsDestination.Router -> loadHome()
        }
    }

    private fun SharedSettingsIntent.refreshDestination(): SharedSettingsDestination? =
        when (this) {
            SharedSettingsIntent.Refresh -> _state.value.route.destination
            SharedSettingsIntent.RefreshComputers -> SharedSettingsDestination.Computers
            SharedSettingsIntent.CatchUpComputers -> _state.value.route.destination
            else -> null
        }

    /**
     * An explicit refresh of a page that already shows content reports `refreshing` for the whole
     * request (not only once its answer arrives), so the header spinner and pull-to-refresh hold
     * while it runs and a second refresh is skipped as in flight. Cancellation clears it too.
     */
    private suspend fun whileRefreshing(destination: SharedSettingsDestination, block: suspend () -> Unit) {
        _state.value = _state.value.markRefreshing(destination)
        try {
            block()
        } finally {
            _state.value = _state.value.finishRefreshing(destination)
        }
    }

    private suspend fun refreshComputers() {
        val fresh = dataSource.loadComputers(forceComputers = true)
        fresh.applyToState(SharedSettingsDestination.Computers) { copy(computers = it) }
        // Only a read that succeeded confirms the list: a failed one keeps the rows, not their age.
        if (fresh is DataResult.Content) computersValidatedAtMillis = nowMillis()
    }

    /**
     * #198 (raft-design freshness rule 3): the app came back or the socket reconnected. The page
     * re-reads silently; the header indicator shows only when what it shows is old
     * ([COMPUTERS_SHOWN_STALE_MILLIS], Activity's rule) or was never confirmed by the server.
     */
    private suspend fun catchUpComputers() {
        val destination = _state.value.route.destination
        val validatedAt =
            when (destination) {
                SharedSettingsDestination.ComputerDetail ->
                    computerDetailValidatedAt?.takeIf { it.first == _state.value.route.itemId.orEmpty() }?.second
                else -> computersValidatedAtMillis
            }
        val ageMillis = validatedAt?.let { nowMillis() - it }
        if (ageMillis != null && ageMillis < COMPUTERS_SHOWN_STALE_MILLIS) {
            diagnosticsLogger("settings_computers_catch_up mode=silent destination=${destination.name} ageMs=$ageMillis")
            loadCurrentRoute(forceComputers = true)
        } else {
            diagnosticsLogger("settings_computers_catch_up mode=indicator destination=${destination.name} ageMs=${ageMillis ?: -1}")
            whileRefreshing(destination) { loadCurrentRoute(forceComputers = true) }
        }
    }

    /** When the computers list was last confirmed by the server (a fresh, successful read). */
    private var computersValidatedAtMillis: Long? = null

    /** The same for a computer page: its machine id and when the server last confirmed it. */
    private var computerDetailValidatedAt: Pair<String, Long>? = null

    private suspend fun loadComputerDetail(machineId: String, forceComputers: Boolean = false) {
        if (machineId.isBlank()) {
            _state.value =
                _state.value.copy(
                    computerDetail = ScreenLoadState.Error(ScreenError("settings_computer_required", retryable = false)),
                    routeErrorCode = "settings_computer_required"
                )
            return
        }
        val serverKey = dataSource.currentServerIdForComputers().orEmpty()
        val result = dataSource.loadComputerDetail(machineId, forceComputers = forceComputers).withRememberedWorkspaces(serverKey)
        result.applyToState(SharedSettingsDestination.ComputerDetail) { copy(computerDetail = it) }
        if (result is DataResult.Content) computerDetailValidatedAt = machineId to nowMillis()
    }

    private fun DataResult<SettingsComputerDetailSnapshot>.withRememberedWorkspaces(
        serverKey: String,
    ): DataResult<SettingsComputerDetailSnapshot> {
        if (this !is DataResult.Content || data.workspacesScanned) return this
        val currentDetail = (_state.value.computerDetail as? ScreenLoadState.Content)?.data
        val sameMachine = currentDetail?.computer?.id == data.computer.id
        val remembered = scannedWorkspacesByKey[serverKey to data.computer.id]
        return when {
            remembered != null ->
                DataResult.Content(
                    data.copy(
                        workspaces = remembered,
                        workspacesScanned = true,
                        workspacesError = if (sameMachine) currentDetail?.workspacesError else null,
                    )
                )
            sameMachine && currentDetail?.workspacesScanned == true ->
                DataResult.Content(
                    data.copy(
                        workspaces = currentDetail.workspaces,
                        workspacesScanned = true,
                        workspacesError = currentDetail.workspacesError,
                    )
                )
            sameMachine && currentDetail?.workspacesError != null ->
                DataResult.Content(data.copy(workspacesError = currentDetail.workspacesError))
            else -> this
        }
    }

    private suspend fun scanComputerWorkspaces(machineId: String) {
        val serverKey = dataSource.currentServerIdForComputers().orEmpty()
        val key = serverKey to machineId
        workspaceScansInFlight[key]?.let { existing ->
            existing.await()
            return
        }
        val gate = CompletableDeferred<Unit>()
        workspaceScansInFlight[key] = gate
        _state.value =
            _state.value.copy(
                actionState = SharedSettingsActionState(COMPUTER_ACTION_SCAN_WORKSPACES, machineId, inProgress = true)
            )
        try {
            val result = dataSource.scanComputerWorkspaces(machineId)
            val currentServerKey = dataSource.currentServerIdForComputers().orEmpty()
            if (currentServerKey == serverKey) {
                result.applyComputerWorkspacesActionResult(machineId, serverKey)
            }
        } finally {
            if (workspaceScansInFlight[key] === gate) workspaceScansInFlight.remove(key)
            gate.complete(Unit)
        }
    }

    private suspend fun loadAboutWithUpdateStatus() {
        dataSource.loadAbout().applyToState(SharedSettingsDestination.About) { copy(about = it) }
        val developerResult = dataSource.loadDeveloper()
        if (developerResult is DataResult.Content) {
            val initialDeveloper =
                developerResult.data.copy(
                    updateCheck =
                        developerResult.data.updateCheck.overlayCachedUpdateSnapshot(
                            cachedUpdateSnapshotProvider()
                        )
                )
            _state.value = _state.value.copy(developer = ScreenLoadState.Content(initialDeveloper))
        }
        val updateGeneration = handsUpdateMutationGeneration
        val updateResult = dataSource.checkHandsUpdateStatus()
        if (handsUpdateMutationGeneration != updateGeneration) return
        val baseDeveloper =
            (_state.value.developer as? ScreenLoadState.Content)?.data
                ?: (developerResult as? DataResult.Content)?.data
                ?: return
        val developer =
            when (updateResult) {
                is DataResult.Content ->
                    baseDeveloper.copy(
                        updateCheck = updateResult.data.preservingChannelMetadataFrom(baseDeveloper.updateCheck)
                    )
                is DataResult.Empty ->
                    baseDeveloper.copy(
                        updateCheck =
                            SharedSettingsUpdateCheckSnapshot(
                                supported = baseDeveloper.updateCheck.supported,
                                statusLabel = "Check failed",
                                detail = "Update check returned no data. Try again later.",
                                errorCode = "update_check_empty"
                            ).preservingChannelMetadataFrom(baseDeveloper.updateCheck)
                    )
                is DataResult.Error ->
                    baseDeveloper.copy(
                        updateCheck =
                            SharedSettingsUpdateCheckSnapshot(
                                supported = baseDeveloper.updateCheck.supported,
                                statusLabel = "Check failed",
                                detail = "",
                                errorCode =
                                    updateResult.error.code.ifBlank {
                                        "update_check_failed"
                                    },
                                screenError = updateResult.error
                            ).preservingChannelMetadataFrom(baseDeveloper.updateCheck)
                    )
                is DataResult.NoPermission -> baseDeveloper
            }
        _state.value = _state.value.copy(developer = ScreenLoadState.Content(developer))
    }

    private fun SharedSettingsUpdateCheckSnapshot.overlayCachedUpdateSnapshot(
        cached: SharedSettingsUpdateCheckSnapshot?,
    ): SharedSettingsUpdateCheckSnapshot {
        if (cached == null || !cached.supported) return this
        val localChannel = updateChannel.trim().lowercase()
        val cachedChannel = cached.updateChannel.trim().lowercase()
        val channelMatches =
            localChannel.isEmpty() || cachedChannel.isEmpty() || cachedChannel == localChannel
        if (!channelMatches) return this
        return cached.preservingChannelMetadataFrom(this)
    }

    /**
     * #79: realtime event bridge for the Settings surface. Handles
     * `RealtimeRefreshScope.Machines` events, `computer:restart:done` and the
     * viewer's server notification preference (`notification_prefs:updated`
     * with a server mode); other events are ignored here because
     * SharedHomeStore already drains them for the home / members / agent
     * detail surfaces. Behavior:
     *
     * - Active route is Notifications and the event names this store's
     *   server: refetch the page (single-flight; the last-known copy is
     *   written by the repository on success).
     * - Active route is ComputerDetail and the event's subjectId matches the
     *   open machineId: reload the detail snapshot so status / daemonVersion /
     *   runtimes / lastHeartbeat reflect the latest server state.
     * - Active route is Computers (list): reload the list so card status dots
     *   flip live.
     * - Any other route: ignored (no excessive refresh).
     */
    private suspend fun applyRealtimeEvent(serverId: String, event: RealtimeEvent) {
        if (event is ComputerPairingChanged) {
            applyComputerPairingEvent(event)
            return
        }
        if (event is ServerNotificationPreferencesChanged) {
            if (event.serverId.value != serverId) return
            if (_state.value.route.destination != SharedSettingsDestination.Notifications) return
            // The payload is not trusted: the open page refetches the viewer's own preference. A burst of
            // events coalesces into the in-flight reload plus at most one follow-up.
            if (serverNotificationRealtimeDrainActive) {
                serverNotificationRealtimeReloadPending = true
                diagnosticsLogger("settings_server_notification_realtime_coalesce serverId=$serverId")
                return
            }
            serverNotificationRealtimeDrainActive = true
            try {
                do {
                    serverNotificationRealtimeReloadPending = false
                    if (_state.value.route.destination != SharedSettingsDestination.Notifications) break
                    dataSource.loadMobile().preservingPendingServerNotificationMode()
                        .applyToState(SharedSettingsDestination.Notifications) { copy(mobile = it) }
                } while (serverNotificationRealtimeReloadPending)
            } finally {
                serverNotificationRealtimeDrainActive = false
                serverNotificationRealtimeReloadPending = false
            }
            return
        }
        if (event is ComputerRestartDone) {
            applyComputerRestartDone(event)
            return
        }
        if (event !is RealtimeRefreshRequired) return
        if (event.scope != RealtimeRefreshScope.Machines) return
        if (event.serverId?.value != null && event.serverId.value != serverId) return
        val machineId = event.subjectId?.takeIf { it.isNotBlank() } ?: return
        when (_state.value.route.destination) {
            SharedSettingsDestination.ComputerDetail -> {
                val openId = _state.value.route.itemId.orEmpty()
                if (openId.isBlank() || openId != machineId) return
            }
            SharedSettingsDestination.Computers -> Unit
            else -> return
        }
        // Single-flight: a burst of machine:status / machine:updated frames coalesces into one
        // in-flight reload plus at most one follow-up that covers every machine seen meanwhile.
        pendingMachineRealtimeIds += machineId
        if (machineRealtimeDrainActive) {
            diagnosticsLogger("settings_machines_realtime_coalesce machineId=$machineId")
            return
        }
        machineRealtimeDrainActive = true
        try {
            while (pendingMachineRealtimeIds.isNotEmpty()) {
                val machineIds = pendingMachineRealtimeIds.toList()
                pendingMachineRealtimeIds.clear()
                when (_state.value.route.destination) {
                    SharedSettingsDestination.ComputerDetail -> {
                        val openId = _state.value.route.itemId.orEmpty()
                        if (openId.isNotBlank() && openId in machineIds) {
                            val serverKey = dataSource.currentServerIdForComputers().orEmpty()
                            dataSource
                                .loadComputerDetail(openId, forceComputers = true)
                                .withRememberedWorkspaces(serverKey)
                                .applyToState(SharedSettingsDestination.ComputerDetail) { copy(computerDetail = it) }
                        }
                    }
                    SharedSettingsDestination.Computers -> {
                        dataSource.loadComputers(forceComputers = true).applyToComputersListState()
                        maybeAdvanceAddComputerDialogFromMachines()
                    }
                    else -> Unit
                }
            }
        } finally {
            machineRealtimeDrainActive = false
            pendingMachineRealtimeIds.clear()
        }
    }

    private fun updateAddComputerCode(transform: (AddComputerCodeState) -> AddComputerCodeState) {
        val dialog = _state.value.addComputerDialog ?: return
        val next = transform(dialog.code)
        if (next != dialog.code) _state.value = _state.value.copy(addComputerDialog = dialog.copy(code = next))
    }

    /** [transform] for the answer of request [token]; a closed sheet, or a newer request, drops it. */
    private fun applyAddComputerCode(token: Long, transform: (AddComputerCodeState) -> AddComputerCodeState) {
        val dialog = _state.value.addComputerDialog ?: return
        if (dialog.code.token != token) return
        _state.value = _state.value.copy(addComputerDialog = dialog.copy(code = transform(dialog.code)))
    }

    /** Continue: describe the typed code, in the body only (web `useAddComputerCode.submit`). */
    private suspend fun describeAddComputerCode() {
        val code = _state.value.addComputerDialog?.code ?: return
        if (!code.canSubmit) return
        val token = ++addComputerCodeRequests
        updateAddComputerCode { it.describing(token) }
        val serverId = dataSource.addComputerServerId()
        val result = dataSource.describeDeviceLogin(normalizeDeviceLoginUserCode(code.code))
        applyAddComputerCode(token) { it.described(result, serverId) }
    }

    /**
     * Add to server or Deny on the confirm screen for the sheet's server (the screen for anything
     * else approves nothing here). Two-step verification on and this sign-in not verified: "Verify
     * it's you" over the sheet, then the same approve once more (web `steppedUp`); closing it
     * leaves the confirm screen as it was.
     */
    private suspend fun resolveAddComputerCode(approve: Boolean) {
        val code = _state.value.addComputerDialog?.code ?: return
        val review = code.review ?: return
        val target = review.target ?: return
        if (code.submitting != null) return
        // A request the sheet's pairing showed is approved through that pairing (web `resolve`).
        val pairingRef = review.pairingRef
        val pairing =
            if (pairingRef != null) {
                // Its pairing ended meanwhile (replaced by a new command): the stale screen goes, not a silent tap.
                _state.value.addComputerDialog?.pairing?.current?.takeIf { it.pairingRef == pairingRef } ?: run {
                    val dialog = _state.value.addComputerDialog ?: return
                    _state.value = _state.value.copy(addComputerDialog = dialog.withoutStalePairingReview(pairingRef))
                    return
                }
            } else {
                null
            }
        val token = ++addComputerCodeRequests
        updateAddComputerCode { it.resolving(token, approve) }
        val result =
            when {
                approve && pairing != null ->
                    withSecondFactorStepUp(COMPUTER_ACTION_APPROVE_DEVICE_CODE) {
                        dataSource.resolveComputerPairing(pairing.pairingId, approve = true, approvalTicket = review.request.approvalTicket)
                    } ?: return applyAddComputerCode(token) { it.stepUpClosed() }
                approve ->
                    withSecondFactorStepUp(COMPUTER_ACTION_APPROVE_DEVICE_CODE) { dataSource.approveDeviceLogin(review.request, target.id) }
                        ?: return applyAddComputerCode(token) { it.stepUpClosed() }
                pairing != null -> dataSource.resolveComputerPairing(pairing.pairingId, approve = false, approvalTicket = null)
                else -> dataSource.denyDeviceLogin(review.request)
            }
        applyAddComputerCode(token) { it.resolved(result, approve, review.request, target, paired = pairing != null) }
        val refusal = (result as? DataResult.Error)?.error?.serverCode
        if (pairingRef != null && refusal != null && _state.value.addComputerDialog?.code?.token == token) {
            applyAddComputerPairingUpdate { it.computerPairingApprovalRefused(pairingRef, refusal) }
        }
    }

    // region Add Computer pairing (AddComputerPairing.kt, ComputerPairingApi.kt)

    /**
     * After every state write: a pairing while the sheet shows the command, none otherwise (web:
     * created on open, cancelled on close or leaving the command; a server change closes the sheet).
     */
    private fun syncAddComputerPairing() {
        val live = _state.value.addComputerDialog?.pairingLive == true
        if (live && !addComputerPairingHeld) startAddComputerPairing()
        if (!live && addComputerPairingHeld) stopAddComputerPairing()
    }

    private fun stopAddComputerPairing() {
        // Cleared before cancelling: a cancel that runs the job's `finally` at once writes the state,
        // and the sync that write runs may start the next pairing, which must stay.
        val job = addComputerPairingJob
        val statusJob = addComputerPairingStatusJob
        addComputerPairingHeld = false
        addComputerPairingJob = null
        addComputerPairingStatusJob = null
        addComputerPairingStatusPending = false
        job?.cancel()
        statusJob?.cancel()
    }

    /** A new command: the current pairing cancelled, a new one made (web `replace`). */
    private fun replaceAddComputerPairing() {
        stopAddComputerPairing()
        syncAddComputerPairing()
    }

    private fun startAddComputerPairing() {
        val dialog = _state.value.addComputerDialog ?: return
        if (addComputerPairingHeld) return
        addComputerPairingHeld = true
        addComputerPairingJob =
            scope.launch {
                val server = dataSource.addComputerPairingServer() ?: return@launch
                // The channel the one-paste command installs from: the server pairs only when its Computer takes --pair.
                val channel = computerPairingInstallChannel((dialog.commandContext ?: dataSource.addComputerCommandContext())?.deploymentEnv)
                // The answer is read even when the sheet closed meanwhile, so that pairing is cancelled too.
                val created = withContext(NonCancellable) { dataSource.createComputerPairing(server.id, channel) }
                // Not allowed here, too many sheets, a server without pairing, or a channel whose Computer
                // doesn't take --pair yet: today's command, and the code field still works.
                val pairing = (created as? DataResult.Content)?.data ?: return@launch
                val sheet = _state.value.addComputerDialog
                if (!isActive || sheet == null || !sheet.pairingLive) {
                    withContext(NonCancellable) { dataSource.cancelComputerPairing(pairing.pairingId) }
                    return@launch
                }
                // The server it was made for is the one its confirm screen names and approves for.
                _state.value = _state.value.copy(addComputerDialog = sheet.withComputerPairing(pairing, server))
                diagnosticsLogger("settings_add_computer_pairing_created ref=${pairing.pairingRef}")
                try {
                    while (true) {
                        delay(COMPUTER_PAIRING_RENEW_MS)
                        val renewed = dataSource.renewComputerPairing(pairing.pairingId)
                        val code = (renewed as? DataResult.Error)?.error?.serverCode ?: continue
                        applyAddComputerPairingUpdate { it.computerPairingRefused(pairing, code) }
                    }
                } finally {
                    _state.value.addComputerDialog?.let { open ->
                        val next = open.withoutComputerPairing(pairing)
                        if (next != open) _state.value = _state.value.copy(addComputerDialog = next)
                    }
                    // Also when the store's scope itself ended (the screen went with the sheet open).
                    withContext(NonCancellable) { dataSource.cancelComputerPairing(pairing.pairingId) }
                }
            }
    }

    /** [transform] on the open sheet; a pairing it ends is replaced by a new one. */
    private fun applyAddComputerPairingUpdate(transform: (AddComputerDialogState) -> AddComputerPairingUpdate) {
        val dialog = _state.value.addComputerDialog ?: return
        val update = transform(dialog)
        if (update.dialog != dialog) _state.value = _state.value.copy(addComputerDialog = update.dialog)
        if (update.replace) replaceAddComputerPairing() else syncAddComputerPairing()
    }

    /** Read the pairing's status; one read at a time, a request meanwhile reads once more after it. */
    private fun readAddComputerPairingStatus() {
        if (_state.value.addComputerDialog?.pairing?.current == null) return
        if (addComputerPairingStatusJob?.isActive == true) {
            addComputerPairingStatusPending = true
            return
        }
        addComputerPairingStatusJob =
            scope.launch {
                do {
                    addComputerPairingStatusPending = false
                    val sheetPairing = _state.value.addComputerDialog?.pairing ?: break
                    val read = sheetPairing.current ?: break
                    // The server the pairing was made for, not the one selected now.
                    val server = sheetPairing.server ?: break
                    when (val result = dataSource.computerPairingStatus(read.pairingId)) {
                        is DataResult.Content -> applyAddComputerPairingUpdate { it.computerPairingStatusApplied(read, result.data, server) }
                        is DataResult.Error -> applyAddComputerPairingUpdate { it.computerPairingRefused(read, result.error.serverCode) }
                        else -> Unit
                    }
                } while (addComputerPairingStatusPending)
            }
    }

    /**
     * `computer_pairing:*` on the person's own sockets, matched by the pairing's row id: a request
     * linked or an attached Computer reported is read at once; a second request voids it as a conflict.
     */
    private fun applyComputerPairingEvent(event: ComputerPairingChanged) {
        val pairing = _state.value.addComputerDialog?.pairing?.current ?: return
        if (event.pairingRef != pairing.pairingRef) return
        if (event.kind == ComputerPairingChangeKind.Voided && event.reason == "conflict") {
            applyAddComputerPairingUpdate { it.computerPairingVoidedByConflict(pairing.pairingRef) }
        } else {
            readAddComputerPairingStatus()
        }
    }

    // endregion

    private fun dismissAddComputerDialog(cleanupPendingMachine: Boolean) {
        val dialog = _state.value.addComputerDialog ?: return
        _state.value = _state.value.copy(addComputerDialog = null)
        // Only a placeholder row explicitly registered by this dialog is cleaned up on dismiss;
        // never delete a real Computer row created/resumed by `raft-computer setup` (slock #12602).
        val machineId = dialog.registeredMachineId?.takeIf { it.isNotBlank() } ?: return
        if (!cleanupPendingMachine) return
        val connected = dialog.step == AddComputerStep.Connected && (!dialog.requiresConfirmation || dialog.confirmedMatch)
        if (connected && dialog.machineId == machineId) return
        scope.launch {
            dataSource.deleteComputer(machineId)
            dataSource.loadComputers(forceComputers = true).applyToComputersListState()
        }
    }

    private suspend fun completeAddComputerDialog() {
        val dialog = _state.value.addComputerDialog ?: return
        if (dialog.requiresConfirmation && !dialog.confirmedMatch) return
        val machineId = dialog.machineId?.takeIf { it.isNotBlank() } ?: run {
            dismissAddComputerDialog(cleanupPendingMachine = false)
            return
        }
        _state.value =
            _state.value.copy(
                addComputerDialog =
                    dialog.copy(
                        saving = true,
                        errorMessage = null,
                        screenError = null,
                        permissionBlocker = null,
                        emptyReason = null
                    )
            )
        val finalName = dialog.name.trim()
        if (finalName.isNotBlank() && finalName != "my-computer") {
            dataSource.renameComputer(SettingsComputerRenameRequest(machineId = machineId, name = finalName))
        }
        // The Computer setup made its own row: the placeholder registered for this dialog goes.
        dialog.registeredMachineId?.takeIf { it.isNotBlank() && it != machineId }?.let { dataSource.deleteComputer(it) }
        dataSource.loadComputers(forceComputers = true).applyToComputersListState()
        if (standaloneNavigation) {
            // The list page stays the list; the host opens the new machine's own detail page.
            _state.value =
                _state.value.copy(
                    addComputerDialog = null,
                    effect = SharedSettingsEffect.OpenComputer(machineId)
                )
            return
        }
        _state.value =
            _state.value.copy(
                addComputerDialog = null,
                route = SharedSettingsRoute(SharedSettingsDestination.ComputerDetail, machineId),
                effect = SharedSettingsEffect.OpenComputer(machineId)
            )
        loadComputerDetail(machineId)
    }

    private fun maybeAdvanceAddComputerDialogFromMachines() {
        val dialog = _state.value.addComputerDialog ?: return
        if (dialog.step != AddComputerStep.Waiting) return
        val machines = (_state.value.computers as? ScreenLoadState.Content)?.data ?: return
        val match = resolveAddComputerConnectedMachine(machines.computers, dialog.registeredMachineId ?: dialog.machineId, dialog.baseline) ?: return
        val machine = match.machine
        val hostname = machine.hostname?.takeIf { it.isNotBlank() }
        // Web: "hostname — os", only when the computer reported its hostname.
        val connectedDetail = hostname?.let { "$it — ${machine.platform?.takeIf { os -> os.isNotBlank() } ?: "Unknown OS"}" }
        _state.value = _state.value.copy(
            addComputerDialog = dialog.copy(
                step = AddComputerStep.Connected,
                machineId = machine.id,
                name = hostname ?: machine.name.takeIf { it.isNotBlank() } ?: dialog.name,
                connectedDetail = connectedDetail,
                connectedHostname = hostname,
                connectedRuntimes = machine.runtimes,
                requiresConfirmation = match.requiresConfirmation,
                confirmedMatch = false
            )
        )
    }

    private fun DataResult<SettingsComputersSnapshot>.applyToComputersListState() {
        val next = toScreenLoadState()
        _state.value =
            _state.value.copy(
                computers =
                    when (next) {
                        is ScreenLoadState.Content -> next
                        else -> _state.value.computers
                    },
                routeErrorCode = next.routeErrorCode()
            )
    }

    private suspend fun loadStorage() {
        dataSource.loadStorage().applyToState(SharedSettingsDestination.Storage) { copy(storage = it) }
    }

    private fun completeStorageClear(intent: SharedSettingsIntent.CompleteStorageClear) {
        val actionState =
            SharedSettingsActionState(
                action = "clearStorage",
                itemId = intent.target,
                inProgress = false,
                errorCode = intent.code.takeUnless { intent.ok },
                screenError = intent.screenError.takeUnless { intent.ok },
                permissionBlocker = intent.permissionBlocker.takeUnless { intent.ok },
                emptyReason = intent.emptyReason.takeUnless { intent.ok }
            )
        val completionMessage = "Storage cleared.".takeIf { intent.ok }
        val completionError =
            if (intent.ok) {
                null
            } else {
                actionState.errorPresentationOrNull()
                    ?: ScreenError("settings_storage_clear_failed", retryable = false).errorPresentation()
            }
        val currentStorage = _state.value.storage
        val updatedStorage =
            if (intent.snapshot != null) {
                ScreenLoadState.Content(
                    intent.snapshot.copy(
                        feedback =
                            intent.snapshot.feedback?.takeIf { it.isNotBlank() }
                                ?: completionMessage,
                        feedbackError =
                            completionError.takeUnless { !intent.snapshot.feedback.isNullOrBlank() }
                    )
                )
            } else if (currentStorage is ScreenLoadState.Content) {
                ScreenLoadState.Content(
                    currentStorage.data.copy(
                        feedback =
                            completionMessage,
                        feedbackError = completionError
                    )
                )
            } else {
                currentStorage
            }
        _state.value =
            _state.value.copy(
                storage = updatedStorage,
                actionState = actionState,
                routeErrorCode = intent.code.takeUnless { intent.ok },
                effect = null
            )
    }

    private fun completeSystemNotificationAction(action: String, result: SystemNotificationActionResult) {
        val current = _state.value.mobile
        val updatedMobile =
            if (current is ScreenLoadState.Content) {
                ScreenLoadState.Content(current.data.withSystemNotificationResult(action, result))
            } else {
                current
            }
        _state.value =
            _state.value.copy(
                mobile = updatedMobile,
                actionState =
                    SharedSettingsActionState(
                        action = action,
                        inProgress = false,
                        errorCode =
                            result.code.takeIf {
                                result.status == SystemNotificationActionStatus.Error
                            },
                        screenError =
                            result.takeIf { it.status == SystemNotificationActionStatus.Error }
                                ?.let {
                                    ScreenError(
                                        code = it.code,
                                        retryable = true,
                                        serverMessage = it.message.takeIf { message -> message.isNotBlank() }
                                    )
                                }
                    ),
                effect = null
            )
    }

    private fun updateComputerControl(transform: SettingsComputerControlState.() -> SettingsComputerControlState) {
        _state.value = _state.value.copy(computerControl = _state.value.computerControl.transform())
    }

    /**
     * Worker v1 step 2 (web `MachineWorkerRuntimesSection` + `setMachineWorkerRuntimes`):
     * toggles [runtime] in the Computer's `workerRuntimesTurnedOn` optimistically, sends the whole
     * list via `PUT …/worker-runtimes`, applies the server's returned machine on success, or rolls
     * [runtime] back and records a per-runtime inline error on refusal/failure.
     */
    private suspend fun setComputerWorkerRuntimes(machineId: String, runtime: String, enabled: Boolean) {
        val cleanMachineId = machineId.trim()
        val cleanRuntime = runtime.trim()
        if (cleanMachineId.isBlank() || cleanRuntime.isBlank()) return
        val key = cleanMachineId to cleanRuntime
        if (key in pendingWorkerRuntimeToggles) return
        val currentComputer =
            (_state.value.computerDetail as? ScreenLoadState.Content)?.data?.computer?.takeIf { it.id == cleanMachineId }
                ?: (_state.value.computers as? ScreenLoadState.Content)?.data?.computers?.firstOrNull { it.id == cleanMachineId }
                ?: return
        val currentTurnedOn = currentComputer.workerRuntimesTurnedOn ?: return
        val wasEnabled = cleanRuntime in currentTurnedOn
        if (wasEnabled == enabled) return
        val nextRuntimes =
            if (enabled) {
                (currentTurnedOn + cleanRuntime).distinct()
            } else {
                currentTurnedOn.filterNot { it == cleanRuntime }
            }
        val generation = workerRuntimesScopeGeneration
        pendingWorkerRuntimeToggles[key] = enabled
        applyWorkerRuntimesToComputerState(cleanMachineId) { computer ->
            computer.copy(workerRuntimesTurnedOn = nextRuntimes)
        }
        updateWorkerRuntimesControl(cleanMachineId) { current ->
            current.copy(
                machineId = cleanMachineId,
                savingRuntimes = current.savingRuntimes + cleanRuntime,
                errorsByRuntime = current.errorsByRuntime - cleanRuntime,
            )
        }
        val result =
            try {
                dataSource.setComputerWorkerRuntimes(
                    SettingsComputerWorkerRuntimesRequest(
                        machineId = cleanMachineId,
                        runtimes = nextRuntimes,
                    )
                )
            } catch (cancellation: CancellationException) {
                if (generation == workerRuntimesScopeGeneration) {
                    pendingWorkerRuntimeToggles.remove(key)
                    updateWorkerRuntimesControl(cleanMachineId) { current ->
                        current.copy(savingRuntimes = current.savingRuntimes - cleanRuntime)
                    }
                }
                throw cancellation
            } catch (_: Throwable) {
                DataResult.Error(ScreenError(code = "worker_runtimes_save_failed", retryable = true))
            }
        if (generation != workerRuntimesScopeGeneration) return
        pendingWorkerRuntimeToggles.remove(key)
        when (result) {
            is DataResult.Content -> {
                val returnedMachine = result.data.machine
                if (returnedMachine != null) {
                    applyWorkerRuntimesToComputerState(cleanMachineId) { existing ->
                        mergeReturnedWorkerRuntimesMachine(existing, returnedMachine)
                            .preservingPendingWorkerRuntimeToggles(cleanMachineId)
                    }
                }
                updateWorkerRuntimesControl(cleanMachineId) { current ->
                    current.copy(
                        machineId = cleanMachineId,
                        savingRuntimes = current.savingRuntimes - cleanRuntime,
                        errorsByRuntime = current.errorsByRuntime - cleanRuntime,
                    )
                }
            }
            is DataResult.Error -> {
                rollbackWorkerRuntimeToggle(cleanMachineId, cleanRuntime, wasEnabled)
                updateWorkerRuntimesControl(cleanMachineId) { current ->
                    current.copy(
                        machineId = cleanMachineId,
                        savingRuntimes = current.savingRuntimes - cleanRuntime,
                        errorsByRuntime =
                            current.errorsByRuntime + (
                                cleanRuntime to
                                    SettingsComputerWorkerRuntimeError(
                                        code = result.error.serverCode ?: result.error.code,
                                        serverMessage = result.error.serverMessage,
                                        traceId = result.error.traceId,
                                    )
                                ),
                    )
                }
            }
            is DataResult.NoPermission -> {
                rollbackWorkerRuntimeToggle(cleanMachineId, cleanRuntime, wasEnabled)
                updateWorkerRuntimesControl(cleanMachineId) { current ->
                    current.copy(
                        machineId = cleanMachineId,
                        savingRuntimes = current.savingRuntimes - cleanRuntime,
                        errorsByRuntime =
                            current.errorsByRuntime + (
                                cleanRuntime to
                                    SettingsComputerWorkerRuntimeError(
                                        code = result.blocker.serverCode ?: result.blocker.code,
                                        serverMessage = result.blocker.serverMessage,
                                        traceId = result.blocker.traceId,
                                    )
                                ),
                    )
                }
            }
            is DataResult.Empty -> {
                rollbackWorkerRuntimeToggle(cleanMachineId, cleanRuntime, wasEnabled)
                updateWorkerRuntimesControl(cleanMachineId) { current ->
                    current.copy(
                        machineId = cleanMachineId,
                        savingRuntimes = current.savingRuntimes - cleanRuntime,
                        errorsByRuntime =
                            current.errorsByRuntime + (
                                cleanRuntime to
                                    SettingsComputerWorkerRuntimeError(code = "worker_runtimes_save_failed")
                                ),
                    )
                }
            }
        }
    }

    private fun updateWorkerRuntimesControl(
        machineId: String,
        transform: (SettingsComputerWorkerRuntimesState) -> SettingsComputerWorkerRuntimesState
    ) {
        updateComputerControl {
            val base =
                if (workerRuntimes.machineId == machineId) {
                    workerRuntimes
                } else {
                    SettingsComputerWorkerRuntimesState(machineId = machineId)
                }
            copy(workerRuntimes = transform(base))
        }
    }

    private fun applyWorkerRuntimesToComputerState(
        machineId: String,
        transform: (SettingsComputerSnapshot) -> SettingsComputerSnapshot
    ) {
        val currentState = _state.value
        val nextDetail =
            when (val detail = currentState.computerDetail) {
                is ScreenLoadState.Content ->
                    if (detail.data.computer.id == machineId) {
                        ScreenLoadState.Content(detail.data.copy(computer = transform(detail.data.computer)))
                    } else {
                        detail
                    }
                else -> detail
            }
        val nextComputers =
            when (val computers = currentState.computers) {
                is ScreenLoadState.Content ->
                    if (computers.data.computers.any { it.id == machineId }) {
                        ScreenLoadState.Content(
                            computers.data.copy(
                                computers =
                                    computers.data.computers.map { computer ->
                                        if (computer.id == machineId) transform(computer) else computer
                                    }
                            )
                        )
                    } else {
                        computers
                    }
                else -> computers
            }
        _state.value = currentState.copy(computerDetail = nextDetail, computers = nextComputers)
    }

    private fun rollbackWorkerRuntimeToggle(machineId: String, runtime: String, wasEnabled: Boolean) {
        applyWorkerRuntimesToComputerState(machineId) { computer ->
            val current = computer.workerRuntimesTurnedOn ?: return@applyWorkerRuntimesToComputerState computer
            val restored =
                if (wasEnabled) {
                    (current + runtime).distinct()
                } else {
                    current.filterNot { it == runtime }
                }
            computer.copy(workerRuntimesTurnedOn = restored)
        }
    }

    private fun mergeReturnedWorkerRuntimesMachine(
        existing: SettingsComputerSnapshot,
        returned: SettingsComputerSnapshot,
    ): SettingsComputerSnapshot =
        returned.copy(
            latestComputerVersion = returned.latestComputerVersion ?: existing.latestComputerVersion,
            latestComputerReleaseNotes = returned.latestComputerReleaseNotes ?: existing.latestComputerReleaseNotes,
            canViewRuntimeUsage = existing.canViewRuntimeUsage,
            canManage = existing.canManage,
        )

    private fun SettingsComputerSnapshot.preservingPendingWorkerRuntimeToggles(
        machineId: String
    ): SettingsComputerSnapshot {
        val base = workerRuntimesTurnedOn ?: return this
        val pending = pendingWorkerRuntimeToggles.entries.filter { it.key.first == machineId }
        if (pending.isEmpty()) return this
        var merged = base
        for ((key, desiredEnabled) in pending) {
            val runtimeId = key.second
            merged =
                if (desiredEnabled) {
                    (merged + runtimeId).distinct()
                } else {
                    merged.filterNot { it == runtimeId }
                }
        }
        return if (merged == base) this else copy(workerRuntimesTurnedOn = merged)
    }

    /**
     * Web `handleComputerRestart`: enter the restart progress before the POST returns, keep it until
     * `computer:restart:done` (or [COMPUTER_RESTART_TIMEOUT_MILLIS]), then show the outcome briefly.
     */
    private suspend fun restartComputer(machineId: String) {
        val id = machineId.trim().takeIf { it.isNotBlank() } ?: return
        val current = _state.value.computerControl.restart
        if (current != null && current.machineId == id && !current.done) return
        val generation = ++computerRestartGeneration
        updateComputerControl { copy(restart = SettingsComputerRestartProgress(machineId = id)) }
        diagnosticsLogger("settings_computer_restart_start machineId=$id")
        scope.launch {
            delay(COMPUTER_RESTART_TIMEOUT_MILLIS)
            val progress = _state.value.computerControl.restart
            if (generation == computerRestartGeneration && progress != null && !progress.done) {
                finishComputerRestart(generation, progress.copy(done = true, errorCode = COMPUTER_RESTART_TIMED_OUT))
            }
        }
        when (val result = dataSource.restartComputer(id)) {
            is DataResult.Content -> {
                val progress = _state.value.computerControl.restart
                if (generation == computerRestartGeneration && progress != null && !progress.done) {
                    updateComputerControl { copy(restart = progress.copy(requestId = result.data.requestId)) }
                }
            }
            is DataResult.Error -> failComputerRestart(generation, result.error.code, result.error.serverMessage, result.error.traceId)
            is DataResult.NoPermission -> failComputerRestart(generation, result.blocker.code, result.blocker.serverMessage, result.blocker.traceId)
            is DataResult.Empty -> failComputerRestart(generation, "settings_unavailable")
        }
    }

    private fun failComputerRestart(
        generation: Long,
        code: String,
        serverMessage: String? = null,
        traceId: String? = null,
    ) {
        val progress = _state.value.computerControl.restart ?: return
        if (generation != computerRestartGeneration || progress.done) return
        diagnosticsLogger("settings_computer_restart_failed machineId=${progress.machineId} code=$code")
        finishComputerRestart(
            generation,
            progress.copy(done = true, errorCode = code, serverMessage = serverMessage, traceId = traceId),
        )
    }

    /** Shows the finished restart, then drops it so the buttons come back (web: 3 s done, 4 s error). */
    private fun finishComputerRestart(generation: Long, finished: SettingsComputerRestartProgress) {
        updateComputerControl { copy(restart = finished) }
        scope.launch {
            delay(if (finished.errorCode != null) COMPUTER_RESTART_ERROR_DISPLAY_MILLIS else COMPUTER_RESTART_DONE_DISPLAY_MILLIS)
            if (generation == computerRestartGeneration && _state.value.computerControl.restart == finished) {
                updateComputerControl { copy(restart = null) }
            }
        }
    }

    /** `computer:restart:done`: only the client that initiated the restart reloads immediately on success (`slock#20321`). */
    private suspend fun applyComputerRestartDone(event: ComputerRestartDone) {
        val progress = _state.value.computerControl.restart
        val ownRestart =
            progress != null && progress.machineId == event.machineId && !progress.done &&
                (progress.requestId == null || progress.requestId == event.requestId)
        if (ownRestart) {
            diagnosticsLogger("settings_computer_restart_done machineId=${event.machineId} ok=${event.ok}")
            finishComputerRestart(
                computerRestartGeneration,
                progress.copy(requestId = event.requestId, done = true, errorCode = if (event.ok) null else event.error ?: "restart_failed")
            )
            if (event.ok) {
                if (dataSource.hasSharedComputersSource) {
                    // Process-level computerRestartDoneSink already runs the single immediate `/machines`
                    // re-read into SharedComputersStore (and observeComputersForServer paints both
                    // Computers and ComputerDetail); only ComputerDetail needs its agents section reloaded.
                    if (
                        _state.value.route.destination == SharedSettingsDestination.ComputerDetail &&
                        _state.value.route.itemId == event.machineId
                    ) {
                        dataSource.loadComputerDetail(event.machineId, forceComputers = false)
                            .applyToState(SharedSettingsDestination.ComputerDetail) { copy(computerDetail = it) }
                    }
                } else {
                    reloadComputerAfterControl(event.machineId)
                }
            }
        }
    }

    /** Re-reads the machine a restart or upgrade touched: its detail page, or the Computers page's cards. */
    private suspend fun reloadComputerAfterControl(machineId: String) {
        when (_state.value.route.destination) {
            SharedSettingsDestination.ComputerDetail ->
                if (_state.value.route.itemId == machineId) {
                    dataSource.loadComputerDetail(machineId, forceComputers = true)
                        .applyToState(SharedSettingsDestination.ComputerDetail) { copy(computerDetail = it) }
                }
            SharedSettingsDestination.Computers ->
                dataSource.loadComputers(forceComputers = true).applyToComputersListState()
            else -> Unit
        }
    }

    /**
     * Web `handleRemoteUpgradeV2`: one POST per click, the accepted request kept until the machines row
     * settles it, a refusal kept (by its availability key) so the card can offer the commands instead.
     */
    private suspend fun upgradeComputer(machineId: String, targetVersion: String) {
        val id = machineId.trim().takeIf { it.isNotBlank() } ?: return
        val target = targetVersion.trim().takeIf { it.isNotBlank() } ?: return
        if (_state.value.computerControl.upgradeSubmitting?.machineId == id) return
        // The detail page's computer, or the Computers page's card (its next step upgrades too).
        val availabilityKey =
            ((_state.value.computerDetail as? ScreenLoadState.Content)?.data?.computer?.takeIf { it.id == id }
                ?: (_state.value.computers as? ScreenLoadState.Content)?.data?.computers?.firstOrNull { it.id == id })
                ?.let(::settingsComputerUpgradeAvailabilityKey)
        val request = SettingsComputerUpgradeRequest(machineId = id, targetVersion = target)
        updateComputerControl { copy(upgradeSubmitting = request, upgradeRefusal = null) }
        diagnosticsLogger("settings_computer_upgrade_start machineId=$id target=$target")
        val result = dataSource.upgradeComputer(request)
        when (result) {
            is DataResult.Content ->
                updateComputerControl {
                    copy(upgradeAccepted = SettingsComputerAcceptedUpgrade(id, result.data, nowMillis()))
                }
            else -> {
                val code =
                    when (result) {
                        is DataResult.Error -> result.error.code
                        is DataResult.NoPermission -> result.blocker.code
                        else -> null
                    }
                val serverMessage =
                    when (result) {
                        is DataResult.Error -> result.error.serverMessage
                        is DataResult.NoPermission -> result.blocker.serverMessage
                        else -> null
                    }
                val traceId =
                    when (result) {
                        is DataResult.Error -> result.error.traceId
                        is DataResult.NoPermission -> result.blocker.traceId
                        else -> null
                    }
                diagnosticsLogger("settings_computer_upgrade_refused machineId=$id code=${code ?: "none"}")
                if (availabilityKey != null) {
                    updateComputerControl {
                        copy(
                            upgradeRefusal =
                                SettingsComputerUpgradeRefusal(
                                    machineId = id,
                                    availabilityKey = availabilityKey,
                                    code = code,
                                    serverMessage = serverMessage,
                                    traceId = traceId,
                                )
                        )
                    }
                }
            }
        }
        // Hold the in-flight state until the refreshed row (with the server's pending request) lands.
        reloadComputerAfterControl(id)
        updateComputerControl { copy(upgradeSubmitting = null) }
    }

    /**
     * Web `UsageDataSettingsCard`: the switch moves at once, the PATCH runs, and a failure puts the
     * previous choice back with the save-failed toast. One save at a time (the switch is disabled while
     * it runs, like web's `saving`); a tap that matches what is shown is a no-op.
     */
    private suspend fun setShareUsageData(enabled: Boolean) {
        if (shareUsageDataMutation != null) return
        val account = (_state.value.account as? ScreenLoadState.Content)?.data ?: return
        val previous = account.usageData ?: return
        if (previous.sharing == enabled) return
        shareUsageDataMutation = ShareUsageDataMutation(enabled = enabled, previous = previous)
        _state.value =
            _state.value.copy(
                account = ScreenLoadState.Content(account.copy(usageData = AccountUsageDataSnapshot(choice = enabled))),
                actionState = SharedSettingsActionState(ACCOUNT_ACTION_SHARE_USAGE_DATA, inProgress = true),
                routeErrorCode = null
            )
        val result =
            runCatchingPreservingCancellation { dataSource.updateShareUsageData(enabled) }
                .getOrElse { DataResult.Error(ScreenError("settings_share_usage_data_failed")) }
        shareUsageDataMutation = null
        val latest = (_state.value.account as? ScreenLoadState.Content)?.data
        when (result) {
            is DataResult.Content -> {
                _state.value =
                    _state.value.copy(
                        account =
                            latest?.takeIf { it.usageData != null }
                                ?.let { ScreenLoadState.Content(it.copy(usageData = result.data)) }
                                ?: _state.value.account,
                        actionState = SharedSettingsActionState(ACCOUNT_ACTION_SHARE_USAGE_DATA, inProgress = false)
                    )
            }
            is DataResult.Empty,
            is DataResult.Error,
            is DataResult.NoPermission -> {
                _state.value =
                    _state.value.copy(
                        account =
                            latest?.takeIf { it.usageData != null }
                                ?.let { ScreenLoadState.Content(it.copy(usageData = previous)) }
                                ?: _state.value.account,
                        actionState = result.toScreenLoadState().toSettingsActionState(ACCOUNT_ACTION_SHARE_USAGE_DATA),
                        effect = SharedSettingsEffect.ShareUsageDataSaveFailed
                    )
            }
        }
    }

    /** An Account reload while a "Share usage data" save runs keeps the switch where the user put it. */
    private fun DataResult<AccountSettingsSnapshot>.preservingPendingShareUsageData(): DataResult<AccountSettingsSnapshot> {
        val pending = shareUsageDataMutation ?: return this
        if (this !is DataResult.Content || data.usageData == null) return this
        return DataResult.Content(data.copy(usageData = AccountUsageDataSnapshot(choice = pending.enabled)))
    }

    /**
     * Web `ComposerSendKeySetting` / `saveComposerSendKey` (#triage:#210): applies immediately,
     * sends `PATCH /api/auth/me` `{ composerSendKey }`, and on failure puts the previous choice
     * back (unless a newer change replaced it) with a SaveStatus error.
     */
    private suspend fun updateComposerSendKey(sendKey: RaftComposerSendKey) {
        val currentAppearance = (_state.value.appearance as? ScreenLoadState.Content)?.data
        val previous = composerSendKeyMutation?.previous ?: currentAppearance?.composerSendKey ?: RaftComposerSendKeyRuntime.sendKey
        if (currentAppearance != null && currentAppearance.composerSendKey == sendKey && composerSendKeyMutation == null) {
            return
        }
        val generation = ++composerSendKeyMutationGeneration
        composerSendKeyMutation = ComposerSendKeyMutation(sendKey = sendKey, previous = previous)
        RaftComposerSendKeyRuntime.setInMemory(sendKey)
        _state.value =
            _state.value.copy(
                appearance =
                    currentAppearance?.let { ScreenLoadState.Content(it.copy(composerSendKey = sendKey)) }
                        ?: _state.value.appearance,
                actionState =
                    _state.value.actionState?.takeUnless { it.action == APPEARANCE_ACTION_COMPOSER_SEND_KEY },
                routeErrorCode = null,
            )
        val result =
            runCatchingPreservingCancellation { dataSource.updateComposerSendKey(sendKey) }
                .getOrElse { DataResult.Error(ScreenError("settings_composer_send_key_failed")) }
        if (generation != composerSendKeyMutationGeneration) return
        composerSendKeyMutation = null
        val latest = (_state.value.appearance as? ScreenLoadState.Content)?.data
        when (result) {
            is DataResult.Content -> {
                RaftComposerSendKeyRuntime.setSendKey(result.data.composerSendKey)
                _state.value =
                    _state.value.copy(
                        appearance =
                            latest?.let { ScreenLoadState.Content(it.copy(composerSendKey = result.data.composerSendKey)) }
                                ?: ScreenLoadState.Content(result.data),
                        actionState = SharedSettingsActionState(APPEARANCE_ACTION_COMPOSER_SEND_KEY, inProgress = false),
                        routeErrorCode = null,
                    )
            }
            is DataResult.Empty,
            is DataResult.Error,
            is DataResult.NoPermission -> {
                RaftComposerSendKeyRuntime.setInMemory(previous)
                _state.value =
                    _state.value.copy(
                        appearance =
                            latest?.let { ScreenLoadState.Content(it.copy(composerSendKey = previous)) }
                                ?: _state.value.appearance,
                        actionState = result.toScreenLoadState().toSettingsActionState(APPEARANCE_ACTION_COMPOSER_SEND_KEY),
                        routeErrorCode = result.toScreenLoadState().routeErrorCode(),
                    )
            }
        }
    }

    /** An Appearance reload while a send-key save runs keeps the segmented control where the user put it. */
    private fun DataResult<SettingsAppearanceSnapshot>.preservingPendingComposerSendKey(): DataResult<SettingsAppearanceSnapshot> {
        val pending = composerSendKeyMutation ?: return this
        if (this !is DataResult.Content) return this
        return DataResult.Content(data.copy(composerSendKey = pending.sendKey))
    }

    /**
     * [request], and after a passed step-up the same request once more. Null when the dialog was
     * closed: the action then ends without an error.
     */
    private suspend fun <T> withSecondFactorStepUp(
        action: String,
        itemId: String? = null,
        request: suspend () -> DataResult<T>
    ): DataResult<T>? =
        when (
            val outcome =
                secondFactorStepUp.run(
                    settingsSecondFactorStepUpWebTarget(action, itemId),
                    settingsSecondFactorStepUpAction(action),
                    request,
                )
        ) {
            is SecondFactorStepUpOutcome.Completed -> outcome.result
            SecondFactorStepUpOutcome.Cancelled -> {
                _state.value = _state.value.copy(actionState = SharedSettingsActionState(action, itemId, inProgress = false))
                null
            }
        }

    private suspend fun runAction(
        action: String,
        itemId: String? = null,
        block: suspend () -> Unit
    ) {
        val currentAction = _state.value.actionState
        if (currentAction?.action == action && currentAction.itemId == itemId && currentAction.inProgress) {
            return
        }
        _state.value = _state.value.copy(actionState = SharedSettingsActionState(action, itemId, inProgress = true))
        block()
    }

    private suspend fun setServerNotificationMode(mode: String) {
        val selectedMode = ServerPushMode.fromWire(mode) ?: run {
            _state.value =
                _state.value.copy(
                    actionState =
                        SharedSettingsActionState(
                            action = MOBILE_ACTION_SERVER_MUTE,
                            inProgress = false,
                            errorCode = "settings_server_notification_mode_unknown"
                        ),
                    routeErrorCode = "settings_server_notification_mode_unknown"
                )
            return
        }
        val current = (_state.value.mobile as? ScreenLoadState.Content)?.data ?: return
        // Unknown or last-known-only (fetch failed): the live value is not on screen, so it cannot be changed.
        if (!current.serverNotificationMode.available) return
        if (current.serverNotificationMode.selectedKey == selectedMode.wireName) return
        if (_state.value.actionState?.let { it.action == MOBILE_ACTION_SERVER_MUTE && it.inProgress } == true) return

        val ownerResult = runCatchingPreservingCancellation { dataSource.currentMobileSettingsOwnerKey() }
        if (ownerResult.isFailure) {
            _state.value =
                _state.value.copy(
                    actionState =
                        SharedSettingsActionState(
                            action = MOBILE_ACTION_SERVER_MUTE,
                            inProgress = false,
                            errorCode = "settings_server_notification_mode_owner_unavailable"
                        ),
                    routeErrorCode = "settings_server_notification_mode_owner_unavailable"
                )
            return
        }
        val ownerKey = ownerResult.getOrNull()

        val generation = ++serverNotificationModeMutationGeneration
        val ownerRoute = _state.value.route
        val previousMode = current.serverNotificationMode
        val previousMute = current.muteServer
        serverNotificationModeMutation =
            ServerNotificationModeMutation(
                generation = generation,
                ownerKey = ownerKey,
                ownerRoute = ownerRoute,
                previousMode = previousMode,
                previousMute = previousMute
            )
        _state.value =
            _state.value.copy(
                mobile =
                    ScreenLoadState.Content(
                        current.withServerNotificationModeProjection(selectedMode)
                    ),
                actionState =
                    SharedSettingsActionState(
                        action = MOBILE_ACTION_SERVER_MUTE,
                        itemId = selectedMode.wireName,
                        inProgress = true
                    ),
                routeErrorCode = null
            )
        val result =
            runCatchingPreservingCancellation {
                dataSource.setServerNotificationMode(selectedMode.wireName)
            }.getOrElse {
                DataResult.Error(ScreenError("settings_server_notification_mode_failed"))
            }
        applyServerNotificationModeMutationResult(
            result = result,
            generation = generation
        )
    }

    private suspend fun applyServerNotificationModeMutationResult(
        result: DataResult<SettingsMobileSnapshot>,
        generation: Long
    ) {
        val mutation = serverNotificationModeMutation?.takeIf { it.generation == generation } ?: return
        if (_state.value.route != mutation.ownerRoute) {
            retireServerNotificationModeMutation()
            return
        }
        val currentOwnerResult =
            runCatchingPreservingCancellation { dataSource.currentMobileSettingsOwnerKey() }
        if (serverNotificationModeMutation?.generation != generation ||
            _state.value.route != mutation.ownerRoute
        ) {
            retireServerNotificationModeMutation()
            return
        }
        val currentOwner =
            currentOwnerResult.getOrElse {
                retireServerNotificationModeMutation()
                return
            }
        if (currentOwner != mutation.ownerKey) {
            retireServerNotificationModeMutation()
            return
        }

        when (result) {
            is DataResult.Content -> {
                serverNotificationModeMutation = null
                _state.value =
                    _state.value.copy(
                        mobile = ScreenLoadState.Content(result.data),
                        actionState =
                            SharedSettingsActionState(
                                action = MOBILE_ACTION_SERVER_MUTE,
                                itemId = result.data.serverNotificationMode.selectedKey,
                                inProgress = false
                            ),
                        routeErrorCode = null
                    )
            }
            is DataResult.Empty,
            is DataResult.Error,
            is DataResult.NoPermission -> {
                val errorCode = result.toScreenLoadState().routeErrorCode()
                val visible = (_state.value.mobile as? ScreenLoadState.Content)?.data
                serverNotificationModeMutation = null
                _state.value =
                    _state.value.copy(
                        mobile =
                            visible?.copy(
                                serverNotificationMode = mutation.previousMode,
                                muteServer = mutation.previousMute
                            )?.let { ScreenLoadState.Content(it) } ?: _state.value.mobile,
                        actionState =
                            result.toSettingsActionState(
                                action = MOBILE_ACTION_SERVER_MUTE,
                                itemId = mutation.previousMode.selectedKey
                            ),
                        routeErrorCode = errorCode
                    )
            }
        }
    }

    private suspend fun onAuthSessionEvent(event: AuthSessionEvent) {
        if (event is AuthSessionEvent.TokensRotated) return
        scannedWorkspacesByKey.clear()
        val mutation = serverNotificationModeMutation ?: return
        val currentOwnerResult =
            runCatchingPreservingCancellation { dataSource.currentMobileSettingsOwnerKey() }
        val activeMutation =
            serverNotificationModeMutation?.takeIf { it.generation == mutation.generation }
                ?: return
        if (currentOwnerResult.isFailure || currentOwnerResult.getOrNull() != activeMutation.ownerKey) {
            retireServerNotificationModeMutation(invalidateServerOwnedProjection = true)
        }
    }

    private fun retireServerNotificationModeMutation(
        invalidateServerOwnedProjection: Boolean = false
    ) {
        if (serverNotificationModeMutation == null) return
        serverNotificationModeMutation = null
        val currentMobile = (_state.value.mobile as? ScreenLoadState.Content)?.data
        _state.value =
            _state.value.copy(
                mobile =
                    if (invalidateServerOwnedProjection && currentMobile != null) {
                        ScreenLoadState.Content(
                            currentMobile.copy(
                                muteServer =
                                    currentMobile.muteServer.copy(
                                        enabled = false,
                                        available = false,
                                        statusLabel = "Unavailable"
                                    ),
                                serverNotificationMode = unknownServerNotificationModeSelectionSnapshot()
                            )
                        )
                    } else {
                        _state.value.mobile
                    },
                actionState = _state.value.actionState.takeUnless { it?.action == MOBILE_ACTION_SERVER_MUTE }
            )
    }

    private fun DataResult<SettingsMobileSnapshot>.applyMobileActionResult(
        action: String,
        itemId: String? = null
    ) {
        val nextMobile = preservingPendingServerNotificationMode().toScreenLoadState()
        val errorCode = nextMobile.routeErrorCode()
        _state.value =
            _state.value.copy(
                mobile =
                    when (nextMobile) {
                        is ScreenLoadState.Content -> nextMobile
                        else -> _state.value.mobile
                    },
                actionState = nextMobile.toSettingsActionState(action, itemId),
                routeErrorCode = errorCode
            )
    }

    private fun DataResult<SettingsMobileSnapshot>.preservingPendingServerNotificationMode(): DataResult<SettingsMobileSnapshot> {
        if (serverNotificationModeMutation == null || this !is DataResult.Content) return this
        val visible = (_state.value.mobile as? ScreenLoadState.Content)?.data ?: return this
        return DataResult.Content(
            data.copy(
                serverNotificationMode = visible.serverNotificationMode,
                muteServer = visible.muteServer
            )
        )
    }

    private fun DataResult<SettingsLanguageRegionSnapshot>.applyLanguageRegionActionResult(action: String) {
        val nextLanguageRegion = toScreenLoadState()
        _state.value =
            _state.value.copy(
                languageRegion =
                    when (nextLanguageRegion) {
                        is ScreenLoadState.Content -> nextLanguageRegion
                        else -> _state.value.languageRegion
                    },
                actionState = nextLanguageRegion.toSettingsActionState(action),
                routeErrorCode = nextLanguageRegion.routeErrorCode()
            )
    }

    private fun DataResult<SettingsAppearanceSnapshot>.applyAppearanceActionResult(action: String) {
        val nextAppearance = toScreenLoadState()
        _state.value =
            _state.value.copy(
                appearance =
                    when (nextAppearance) {
                        is ScreenLoadState.Content -> nextAppearance
                        else -> _state.value.appearance
                    },
                actionState = nextAppearance.toSettingsActionState(action),
                routeErrorCode = nextAppearance.routeErrorCode()
            )
    }

    private fun DataResult<AccountSettingsSnapshot>.applyAccountActionResult(action: String, itemId: String? = null) {
        val nextAccount = toScreenLoadState()
        _state.value =
            _state.value.copy(
                account =
                    when (nextAccount) {
                        is ScreenLoadState.Content -> nextAccount
                        else -> _state.value.account
                    },
                actionState = nextAccount.toSettingsActionState(action, itemId),
                routeErrorCode = nextAccount.routeErrorCode()
            )
    }

    private fun DataResult<AccountProviderLinkStartResult>.applyAccountProviderLinkResult(providerId: String) {
        val resultState = toScreenLoadState()
        _state.value =
            _state.value.copy(
                actionState = resultState.toSettingsActionState(ACCOUNT_ACTION_PROVIDER_CONNECT, providerId),
                routeErrorCode = resultState.routeErrorCode(),
                effect = (this as? DataResult.Content)?.data?.url?.let(SharedSettingsEffect::OpenUrl)
            )
    }

    private fun DataResult<SettingsConnectedAppsSnapshot>.applyConnectedAppsActionResult(
        action: String,
        itemId: String? = null
    ) {
        val nextConnectedApps = toScreenLoadState()
        _state.value =
            _state.value.copy(
                connectedApps =
                    when (nextConnectedApps) {
                        is ScreenLoadState.Content -> nextConnectedApps
                        else -> _state.value.connectedApps
                    },
                actionState = nextConnectedApps.toSettingsActionState(action, itemId),
                routeErrorCode = nextConnectedApps.routeErrorCode()
            )
    }

    private fun DataResult<SettingsServerSnapshot>.applyServerSnapshotActionResult(action: String, itemId: String? = null) {
        val nextServer = toScreenLoadState()
        _state.value =
            _state.value.copy(
                server =
                    when (nextServer) {
                        is ScreenLoadState.Content -> nextServer
                        else -> _state.value.server
                    },
                actionState = nextServer.toSettingsActionState(action, itemId),
                routeErrorCode = nextServer.routeErrorCode()
            )
    }

    private suspend fun DataResult<SettingsServerActionResult>.applyServerActionResult(action: String, itemId: String? = null) {
        when (this) {
            is DataResult.Content ->
                dataSource.loadServer().applyServerSnapshotActionResult(action, itemId)
            is DataResult.Empty ->
                DataResult.Empty(reason).applyServerSnapshotActionResult(action, itemId)
            is DataResult.Error ->
                DataResult.Error(error).applyServerSnapshotActionResult(action, itemId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyServerSnapshotActionResult(action, itemId)
        }
    }

    private suspend fun <T> DataResult<T>.applyServerSnapshotReloadResult(action: String, itemId: String? = null) {
        when (this) {
            is DataResult.Content ->
                dataSource.loadServer().applyServerSnapshotActionResult(action, itemId)
            is DataResult.Empty ->
                DataResult.Empty(reason).applyServerSnapshotActionResult(action, itemId)
            is DataResult.Error ->
                DataResult.Error(error).applyServerSnapshotActionResult(action, itemId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyServerSnapshotActionResult(action, itemId)
        }
    }

    /**
     * After a successful computer snapshot-affecting action (rename, rotate-key),
     * reload the computer detail snapshot so the page reflects the new server state
     * without a full app refresh. The new snapshot replaces [computerDetail] when
     * it is content; otherwise the existing computerDetail state is kept so a
     * partial reload failure doesn't wipe the user's view of the machine.
     */
    private suspend fun DataResult<SettingsComputerSnapshot>.applyComputerSnapshotActionResult(
        action: String,
        machineId: String
    ) {
        when (this) {
            is DataResult.Content ->
                dataSource.loadComputerDetail(machineId, forceComputers = true).applyComputerDetailActionResult(action, machineId)
            is DataResult.Empty ->
                DataResult.Empty(reason).applyComputerDetailActionResult(action, machineId)
            is DataResult.Error ->
                DataResult.Error(error).applyComputerDetailActionResult(action, machineId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyComputerDetailActionResult(action, machineId)
        }
    }

    /** Like [applyComputerSnapshotActionResult] for an action whose answer is not the snapshot (owner). */
    private suspend fun DataResult<SettingsComputerActionResult>.applyComputerActionReloadResult(
        action: String,
        machineId: String
    ) {
        when (this) {
            is DataResult.Content ->
                dataSource.loadComputerDetail(machineId, forceComputers = true).applyComputerDetailActionResult(action, machineId)
            is DataResult.Empty ->
                DataResult.Empty(reason).applyComputerDetailActionResult(action, machineId)
            is DataResult.Error ->
                DataResult.Error(error).applyComputerDetailActionResult(action, machineId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyComputerDetailActionResult(action, machineId)
        }
    }

    /**
     * After a successful computer delete action, clear the page route + reload the
     * list so the deleted machine disappears from the list, and surface the
     * typed error (e.g. `computer_has_agents` for 409) on failure without
     * dropping the existing detail view.
     */
    private suspend fun DataResult<SettingsComputerActionResult>.applyComputerDeleteActionResult(
        action: String,
        machineId: String
    ) {
        when (this) {
            is DataResult.Content -> {
                val computers = dataSource.loadComputers(forceComputers = true).toScreenLoadState()
                _state.value =
                    _state.value.copy(
                        computers =
                            when (computers) {
                                is ScreenLoadState.Content -> computers
                                else -> _state.value.computers
                            },
                        computerDetail = ScreenLoadState.Loading,
                        route = SharedSettingsRoute(SharedSettingsDestination.Computers),
                        actionState = SharedSettingsActionState(action, itemId = machineId, inProgress = false),
                        routeErrorCode = computers.routeErrorCode()
                    )
            }
            is DataResult.Empty ->
                DataResult.Empty(reason).applyComputerDetailActionResult(action, machineId)
            is DataResult.Error ->
                DataResult.Error(error).applyComputerDetailActionResult(action, machineId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyComputerDetailActionResult(action, machineId)
        }
    }

    private suspend fun DataResult<SettingsComputerRegistrationResult>.applyComputerRegisterActionResult(
        machineId: String? = null
    ) {
        when (this) {
            is DataResult.Content -> {
                _state.value = _state.value.copy(
                    actionState = SharedSettingsActionState(
                        action = COMPUTER_ACTION_REGISTER,
                        itemId = machineId ?: data.machine.id,
                        inProgress = false
                    )
                )
            }
            is DataResult.Empty ->
                _state.value = _state.value.copy(
                    actionState = toSettingsActionState(COMPUTER_ACTION_REGISTER)
                )
            is DataResult.Error ->
                _state.value = _state.value.copy(
                    actionState = toSettingsActionState(COMPUTER_ACTION_REGISTER)
                )
            is DataResult.NoPermission ->
                _state.value = _state.value.copy(
                    actionState = toSettingsActionState(COMPUTER_ACTION_REGISTER)
                )
        }
    }

    private suspend fun DataResult<SettingsComputerKeyRotationResult>.applyComputerRotateKeyActionResult(
        action: String,
        machineId: String
    ) {
        when (this) {
            is DataResult.Content ->
                dataSource.loadComputerDetail(machineId, forceComputers = true).applyComputerDetailActionResult(action, machineId)
            is DataResult.Empty ->
                DataResult.Empty(reason).applyComputerDetailActionResult(action, machineId)
            is DataResult.Error ->
                DataResult.Error(error).applyComputerDetailActionResult(action, machineId)
            is DataResult.NoPermission ->
                DataResult.NoPermission(blocker).applyComputerDetailActionResult(action, machineId)
        }
    }

    private fun DataResult<SettingsComputerDetailSnapshot>.applyComputerDetailActionResult(
        action: String,
        machineId: String
    ) {
        val currentDetail = (_state.value.computerDetail as? ScreenLoadState.Content)?.data
        val next =
            when (this) {
                is DataResult.Content -> {
                    val detail =
                        if (
                            currentDetail?.computer?.id == data.computer.id &&
                            currentDetail.workspacesScanned &&
                            !data.workspacesScanned
                        ) {
                            data.copy(
                                workspaces = currentDetail.workspaces,
                                workspacesScanned = true,
                                workspacesError = currentDetail.workspacesError
                            )
                        } else {
                            data
                        }
                    ScreenLoadState.Content(detail)
                }
                else -> toScreenLoadState()
            }
        _state.value =
            _state.value.copy(
                computerDetail =
                    when (next) {
                        is ScreenLoadState.Content -> next
                        else -> _state.value.computerDetail
                    },
                actionState = next.toSettingsActionState(action, machineId),
                routeErrorCode = next.routeErrorCode()
            )
    }

    private fun DataResult<List<SettingsComputerWorkspaceSnapshot>>.applyComputerWorkspacesActionResult(
        machineId: String,
        serverKey: String,
    ) {
        when (this) {
            is DataResult.Content -> scannedWorkspacesByKey[serverKey to machineId] = data
            is DataResult.Empty -> scannedWorkspacesByKey[serverKey to machineId] = emptyList()
            is DataResult.Error,
            is DataResult.NoPermission -> Unit
        }
        val current = (_state.value.computerDetail as? ScreenLoadState.Content)?.data
        if (current == null || current.computer.id != machineId) {
            _state.value =
                _state.value.copy(
                    actionState = SharedSettingsActionState(
                        action = COMPUTER_ACTION_SCAN_WORKSPACES,
                        itemId = machineId,
                        inProgress = false,
                        errorCode = "settings_computer_required"
                    )
                )
            return
        }
        // #587 site 7 (slock #16502): a failed scan keeps any list already shown and does not mark
        // an unscanned computer as scanned; the warning banner renders above it with Retry.
        val nextDetail =
            when (this) {
                is DataResult.Content ->
                    current.copy(
                        workspaces = data,
                        workspacesScanned = true,
                        workspacesError = null
                    )
                is DataResult.Empty ->
                    current.copy(
                        workspaces = emptyList(),
                        workspacesScanned = true,
                        workspacesError = null
                    )
                is DataResult.Error ->
                    current.copy(
                        workspacesError =
                            SettingsSectionErrorSnapshot(
                                code = error.code,
                                retryable = error.retryable,
                                screenError = error
                            )
                    )
                is DataResult.NoPermission ->
                    current.copy(
                        workspacesError =
                            SettingsSectionErrorSnapshot(
                                code = blocker.code,
                                retryable = false,
                                permissionBlocker = blocker
                            )
                    )
            }
        _state.value =
            _state.value.copy(
                computerDetail = ScreenLoadState.Content(nextDetail),
                actionState =
                    if (this is DataResult.Empty) {
                        SharedSettingsActionState(
                            action = COMPUTER_ACTION_SCAN_WORKSPACES,
                            itemId = machineId,
                            inProgress = false
                        )
                    } else {
                        toSettingsActionState(COMPUTER_ACTION_SCAN_WORKSPACES, machineId)
                    }
            )
    }

    private fun DataResult<SharedSettingsDiagnosticsSnapshot>.applyDiagnosticsActionResult(action: String) {
        val nextDiagnostics = toScreenLoadState()
        _state.value =
            _state.value.copy(
                diagnostics =
                    when (nextDiagnostics) {
                        is ScreenLoadState.Content -> nextDiagnostics
                        else -> _state.value.diagnostics
                    },
                actionState = nextDiagnostics.toSettingsActionState(action),
                routeErrorCode = nextDiagnostics.routeErrorCode(),
                effect = null
            )
        (_state.value.diagnostics as? ScreenLoadState.Content)?.data?.let(::scheduleDiagnosticsExpiryRefresh)
    }

    private suspend fun loadDiagnostics(expectedRefreshToken: Long? = null) {
        if (expectedRefreshToken == null) cancelDiagnosticsExpiryRefresh()
        val result = dataSource.loadDiagnostics()
        if (expectedRefreshToken != null && expectedRefreshToken != diagnosticsRefreshToken) return
        result.applyToState(SharedSettingsDestination.Diagnostics) { copy(diagnostics = it) }
        if (expectedRefreshToken != null && expectedRefreshToken != diagnosticsRefreshToken) return
        (_state.value.diagnostics as? ScreenLoadState.Content)?.data?.let(::scheduleDiagnosticsExpiryRefresh)
    }

    private fun scheduleDiagnosticsExpiryRefresh(snapshot: SharedSettingsDiagnosticsSnapshot) {
        val nextExpiry = snapshot.featureFlagOverrides.mapNotNull { it.expiresAtMillis }.minOrNull()
        cancelDiagnosticsExpiryRefresh()
        if (nextExpiry == null || _state.value.route.destination != SharedSettingsDestination.Diagnostics) return
        val token = diagnosticsRefreshToken
        diagnosticsRefreshJob =
            scope.launch {
                diagnosticsRefreshDelay((nextExpiry - nowMillis()).coerceAtLeast(0L))
                if (token != diagnosticsRefreshToken || _state.value.route.destination != SharedSettingsDestination.Diagnostics) return@launch
                loadDiagnostics(expectedRefreshToken = token)
            }
    }

    private fun cancelDiagnosticsExpiryRefresh() {
        diagnosticsRefreshToken += 1L
        diagnosticsRefreshJob?.cancel()
        diagnosticsRefreshJob = null
    }

    private fun DataResult<SharedSettingsDeveloperSnapshot>.applyDeveloperActionResult(
        action: String,
        itemId: String? = null,
        apiEnvironmentChangedMessage: String? = null
    ) {
        val nextDeveloper = toScreenLoadState()
        _state.value =
            _state.value.copy(
                developer =
                    when (nextDeveloper) {
                        is ScreenLoadState.Content -> nextDeveloper
                        else -> _state.value.developer
                    },
                actionState = nextDeveloper.toSettingsActionState(action, itemId),
                routeErrorCode = nextDeveloper.routeErrorCode(),
                effect =
                    apiEnvironmentChangedMessage
                        ?.takeIf { nextDeveloper is ScreenLoadState.Content }
                        ?.let(SharedSettingsEffect::ApiEnvironmentChanged)
            )
    }

    private fun apiEnvironmentChangedMessage(environmentKey: String): String? {
        val developer = (_state.value.developer as? ScreenLoadState.Content)?.data ?: return null
        if (developer.environmentKey == environmentKey) return null
        val label =
            developer.options.firstOrNull { it.key == environmentKey }?.label
                ?: environmentKey
        return apiEnvironmentChangedMessageForLabel(label)
    }

    private fun apiEnvironmentChangedMessage(request: SharedSettingsApiEnvironmentRequest): String? {
        val developer = (_state.value.developer as? ScreenLoadState.Content)?.data ?: return apiEnvironmentChangedMessageForLabel(request.label)
        val changed =
            developer.environmentKey != request.key ||
                developer.environmentLabel != request.label ||
                developer.apiBaseUrl != request.apiBaseUrl ||
                developer.socketBaseUrl != request.socketBaseUrl ||
                developer.webUrl != request.webUrl
        if (!changed) return null
        return apiEnvironmentChangedMessageForLabel(request.label)
    }

    private fun apiEnvironmentChangedMessageForLabel(label: String): String =
        "API server switched to ${label.ifBlank { "selected environment" }}. Sign in again to continue."

    private suspend fun <T> DataResult<T>.applyToState(
        destination: SharedSettingsDestination,
        update: SharedSettingsState.(ScreenLoadState<T>) -> SharedSettingsState
    ) {
        val startedAt = TimeSource.Monotonic.markNow()
        _state.value = _state.value.markRefreshing(destination)
        try {
            val nextState = toScreenLoadState()
            _state.value =
                when (nextState) {
                    is ScreenLoadState.Content -> _state.value.update(nextState).finishRefreshing(destination)
                    is ScreenLoadState.Empty,
                    is ScreenLoadState.Error,
                    is ScreenLoadState.NoPermission ->
                        if (_state.value.hasContent(destination)) {
                            _state.value.finishRefreshing(destination).copy(routeErrorCode = nextState.routeErrorCode())
                        } else {
                            _state.value.update(nextState).finishRefreshing(destination).copy(routeErrorCode = nextState.routeErrorCode())
                        }
                    ScreenLoadState.Loading -> _state.value.update(nextState)
                }
            diagnosticsLogger(
                "store_load domain=settings destination=${destination.name} result=${this.settingsStoreDiagnosticsResult()} " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            val error = ScreenLoadState.Error(ScreenError(code = "settings_network", retryable = true))
            _state.value =
                if (_state.value.hasContent(destination)) {
                    _state.value.finishRefreshing(destination).copy(routeErrorCode = "settings_network")
                } else {
                    _state.value.update(error).finishRefreshing(destination).copy(routeErrorCode = "settings_network")
                }
            diagnosticsLogger(
                "store_load domain=settings destination=${destination.name} result=exception code=settings_network " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        }
    }
}

private fun DataResult<*>.settingsStoreDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

private val SharedSettingsIntent.loadsSettingsContent: Boolean
    get() =
        when (this) {
            SharedSettingsIntent.Start,
            is SharedSettingsIntent.LoadPageContent,
            is SharedSettingsIntent.OpenComputer,
            SharedSettingsIntent.Back,
            SharedSettingsIntent.Refresh,
            SharedSettingsIntent.RefreshComputers,
            SharedSettingsIntent.CatchUpComputers,
            SharedSettingsIntent.RefreshStorage -> true
            SharedSettingsIntent.Logout,
            SharedSettingsIntent.LogoutAndClearLocalData,
            SharedSettingsIntent.RequestNotificationPermission,
            SharedSettingsIntent.OpenNotificationSettings,
            SharedSettingsIntent.SendTestNotification,
            is SharedSettingsIntent.UpdateProfile,
            SharedSettingsIntent.RequestAccountAvatarUpload,
            is SharedSettingsIntent.ChangeAccountPassword,
            is SharedSettingsIntent.ConnectAccountProvider,
            is SharedSettingsIntent.DisconnectAccountProvider,
            is SharedSettingsIntent.SecondFactorStepUp,
            is SharedSettingsIntent.SetShareUsageData,
            SharedSettingsIntent.OpenShareUsageDataPrivacy,
            is SharedSettingsIntent.RegisterConnectedApp,
            is SharedSettingsIntent.UpdateConnectedApp,
            is SharedSettingsIntent.RequestConnectedAppLogoUpload,
            is SharedSettingsIntent.ClearConnectedAppLogo,
            is SharedSettingsIntent.DeleteConnectedApp,
            is SharedSettingsIntent.RequestConnectedAppPublish,
            is SharedSettingsIntent.InstallMarketplaceApp,
            is SharedSettingsIntent.UninstallMarketplaceApp,
            is SharedSettingsIntent.UpdateServerProfile,
            SharedSettingsIntent.RequestServerAvatarUpload,
            is SharedSettingsIntent.CreateServerInvite,
            is SharedSettingsIntent.RevokeServerInvite,
            is SharedSettingsIntent.CreateServerJoinLink,
            is SharedSettingsIntent.RevokeServerJoinLink,
            is SharedSettingsIntent.UpdateServerAgreement,
            is SharedSettingsIntent.UpdateServerOnboarding,
            is SharedSettingsIntent.UpdateServerTranslation,
            is SharedSettingsIntent.UpdateServerSidebarOrder,
            is SharedSettingsIntent.UpdateServerMemberRole,
            is SharedSettingsIntent.UpdateSystemChannelVisibility,
            SharedSettingsIntent.RestoreSystemChannel,
            is SharedSettingsIntent.RemoveServerMember,
            SharedSettingsIntent.LeaveServer,
            is SharedSettingsIntent.DeleteServer,
            is SharedSettingsIntent.RequestServerConfirmation,
            is SharedSettingsIntent.SetNotificationPreference,
            is SharedSettingsIntent.SetForegroundKeepAlivePreference,
            is SharedSettingsIntent.SetServerMute,
            is SharedSettingsIntent.SetServerNotificationMode,
            is SharedSettingsIntent.SetPushPreviewMode,
            is SharedSettingsIntent.SetLanguageRegionServerTranslation,
            is SharedSettingsIntent.SetTranslationMode,
            is SharedSettingsIntent.SetTranslationTargetLanguage,
            is SharedSettingsIntent.UpdateLanguageRegionPreference,
            is SharedSettingsIntent.UpdateAppearance,
            is SharedSettingsIntent.UpdateComposerSendKey,
            is SharedSettingsIntent.CompleteSystemNotificationAction,
            is SharedSettingsIntent.SetLocale,
            is SharedSettingsIntent.SetMessageAlignment,
            is SharedSettingsIntent.SetLinkOpenMode,
            is SharedSettingsIntent.SetCompactConsecutiveMessages,
            is SharedSettingsIntent.SetLongMessageCollapseEnabled,
            is SharedSettingsIntent.SetNewMessageMenuEnabled,
            is SharedSettingsIntent.SetForegroundMessageBanners,
            is SharedSettingsIntent.SetComposerSendKey,
            is SharedSettingsIntent.SetMultiShellHostEnabled,
            is SharedSettingsIntent.SetDesktopModeOnLargeScreen,
            is SharedSettingsIntent.SetServerDrawerEnabled,
            is SharedSettingsIntent.ClearStorage,
            is SharedSettingsIntent.SetApiEnvironment,
            is SharedSettingsIntent.SaveApiEnvironment,
            SharedSettingsIntent.CheckHandsUpdate,
            is SharedSettingsIntent.SetHandsUpdateChannel,
            SharedSettingsIntent.RefreshHandsUpdateStatus,
            is SharedSettingsIntent.CompleteStorageClear,
            SharedSettingsIntent.CopyDiagnostics,
            SharedSettingsIntent.ShareDiagnostics,
            SharedSettingsIntent.ClearDiagnostics,
            is SharedSettingsIntent.SetDiagnosticFeatureFlagOverride,
            SharedSettingsIntent.SendFeedback,
            is SharedSettingsIntent.ScanComputerWorkspaces,
            is SharedSettingsIntent.RenameComputer,
            is SharedSettingsIntent.UpdateComputerDescription,
            is SharedSettingsIntent.DeleteComputer,
            is SharedSettingsIntent.ForgetDeletedComputer,
            is SharedSettingsIntent.RotateComputerKey,
            is SharedSettingsIntent.RegisterComputer,
            is SharedSettingsIntent.RestartComputer,
            is SharedSettingsIntent.UpgradeComputer,
            is SharedSettingsIntent.SetComputerOwner,
            is SharedSettingsIntent.SetComputerWorkerRuntimes,
            is SharedSettingsIntent.CopyComputerCommand,
            SharedSettingsIntent.OpenComputerInstallGuide,
            SharedSettingsIntent.ShowAddComputerDialog,
            SharedSettingsIntent.DismissAddComputerDialog,
            is SharedSettingsIntent.SetAddComputerStep,
            is SharedSettingsIntent.SetAddComputerType,
            is SharedSettingsIntent.SetAddComputerName,
            is SharedSettingsIntent.SetAddComputerRegistration,
            is SharedSettingsIntent.SetAddComputerError,
            is SharedSettingsIntent.PollAddComputerMachineStatus,
            is SharedSettingsIntent.SetAddComputerConfirmedMatch,
            SharedSettingsIntent.CompleteAddComputerDialog,
            SharedSettingsIntent.ToggleAddComputerCode,
            is SharedSettingsIntent.SetAddComputerCode,
            SharedSettingsIntent.SubmitAddComputerCode,
            SharedSettingsIntent.ApproveAddComputerCode,
            SharedSettingsIntent.DenyAddComputerCode,
            SharedSettingsIntent.ResetAddComputerCode,
            SharedSettingsIntent.OpenAddComputerDeviceLoginPage,
            SharedSettingsIntent.PollAddComputerPairing,
            SharedSettingsIntent.FinishAddComputerAlreadyAttached,
            is SharedSettingsIntent.DeleteComputer,
            is SharedSettingsIntent.RotateComputerKey,
            is SharedSettingsIntent.ApplyRealtimeEvent,
            SharedSettingsIntent.ConsumeEffect -> false
        }

private fun <T> DataResult<T>.toScreenLoadState(): ScreenLoadState<T> =
    when (this) {
        is DataResult.Content -> ScreenLoadState.Content(data)
        is DataResult.Empty -> ScreenLoadState.Empty(reason)
        is DataResult.Error -> ScreenLoadState.Error(error)
        is DataResult.NoPermission -> ScreenLoadState.NoPermission(blocker)
    }

private fun DataResult<SettingsComputersSnapshot>.withAddComputerGate(
    canManageServer: Boolean
): DataResult<SettingsComputersSnapshot> =
    when (this) {
        is DataResult.Content -> {
            val effectiveCanAdd = data.serverCanAddComputer ?: canManageServer
            DataResult.Content(
                data.copy(
                    canAddComputer = effectiveCanAdd,
                    canManageServer = canManageServer,
                    addComputerUnavailableReason =
                        if (effectiveCanAdd) null else data.addComputerUnavailableReason ?: "server_admin_required"
                )
            )
        }
        is DataResult.Empty -> this
        is DataResult.Error -> this
        is DataResult.NoPermission -> this
    }

/**
 * Marks each machine the viewer may read runtime account usage of, by the detail page's rule
 * ([settingsComputerPermissions] `canEdit`), so the Computers page skips the others' reads; and
 * each one they may manage (restart / upgrade), so only theirs show a card's next step.
 */
private fun DataResult<SettingsComputersSnapshot>.withRuntimeUsageGate(
    session: StoredAuthSession?
): DataResult<SettingsComputersSnapshot> {
    if (this !is DataResult.Content) return this
    val role = session.settingsCurrentServer()?.role
    val userId = session?.user?.id
    return DataResult.Content(
        data.copy(
            computers =
                data.computers.map { computer ->
                    val permissions = settingsComputerPermissions(serverRole = role, currentUserId = userId, computer = computer)
                    computer.copy(
                        canViewRuntimeUsage = permissions.canEdit,
                        canManage = permissions.canEdit || permissions.canRemove
                    )
                }
        )
    )
}

private fun DataResult<SettingsComputersSnapshot>.withComputersCommandContext(
    context: SettingsComputerCommandContext?
): DataResult<SettingsComputersSnapshot> =
    if (this is DataResult.Content && context != null) DataResult.Content(data.copy(commandContext = context)) else this

private fun DataResult<SettingsComputerDetailSnapshot>.withComputerCommandContext(
    context: SettingsComputerCommandContext?
): DataResult<SettingsComputerDetailSnapshot> =
    if (this is DataResult.Content && context != null) DataResult.Content(data.copy(commandContext = context)) else this

private fun DataResult<SettingsComputerDetailSnapshot>.withComputerManageGate(
    session: StoredAuthSession?
): DataResult<SettingsComputerDetailSnapshot> =
    when (this) {
        is DataResult.Content -> {
            val permissions =
                settingsComputerPermissions(
                    serverRole = session.settingsCurrentServer()?.role,
                    currentUserId = session?.user?.id,
                    computer = data.computer
                )
            val owner =
                settingsComputerOwnerPermissions(
                    serverRole = session.settingsCurrentServer()?.role,
                    currentUserId = session?.user?.id,
                    computer = data.computer
                )
            val canControl =
                settingsComputerCanControl(
                    serverRole = session.settingsCurrentServer()?.role,
                    currentUserId = session?.user?.id,
                    computer = data.computer
                )
            DataResult.Content(
                data.copy(
                    canManageMachines = permissions.canEdit || permissions.canRemove,
                    canEditMachine = permissions.canEdit,
                    canRemoveMachine = permissions.canRemove,
                    canControlComputer = canControl,
                    canTransferOwner = owner.canTransfer,
                    canClaimOwner = owner.canClaim,
                    currentUserId = session?.user?.id?.trim()?.takeIf { it.isNotBlank() }
                )
            )
        }
        is DataResult.Empty -> this
        is DataResult.Error -> this
        is DataResult.NoPermission -> this
    }

@RaftCoreInternalApi data class SettingsComputerPermissions(val canEdit: Boolean, val canRemove: Boolean)

@RaftCoreInternalApi data class SettingsComputerOwnerPermissions(val canTransfer: Boolean, val canClaim: Boolean)

/**
 * Computer owner v1 (slock #13344 `ComputerOwnerField`, the server's computerOwnerService rule):
 * Transfer owner for the current owner and a server owner/admin (`editMachines`); Make it mine for
 * whoever connected a Public Computer (the attacher of a managed Computer, the machine row's
 * registrant for a raw daemon). The owner has no other rights.
 */
@RaftCoreInternalApi fun settingsComputerOwnerPermissions(
    serverRole: String?,
    currentUserId: String?,
    computer: SettingsComputerSnapshot
): SettingsComputerOwnerPermissions {
    val role = serverRole?.trim()
    val userId = currentUserId?.trim()?.takeIf { it.isNotBlank() }
    val ownerUserId = computer.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
    val connector =
        userId != null &&
            if (computer.isComputer) computer.attachedByCurrentUser else computer.creatorUserId?.trim() == userId
    return SettingsComputerOwnerPermissions(
        // Web ComputerOwnerField / useClaimComputer (slock #20326): a member's own Computer
        // (`placementEditor == "attacher"`) never transfers or claims owner; Hand over moves it.
        canTransfer = !computer.isMemberOwnComputer && (role == "owner" || role == "admin" || (userId != null && ownerUserId == userId)),
        canClaim = !computer.isMemberOwnComputer && ownerUserId == null && connector
    )
}

/**
 * Mirrors the server gate `canManageMachineResource` (slock packages/server/src/routes/servers.ts):
 * the machine creator (`machines.userId`) or a role holding `editMachines` (PATCH) /
 * `removeMachines` (DELETE). Per packages/shared/src/serverPermissions.ts only owner and admin hold
 * those capabilities. Like the web detail panel, attaching the backing Computer also counts.
 *
 * Since slock #15002 the server's gate is the machine's controller (`computerControllerUserId`), and
 * the machine list says whether that is the viewer (`controlledByCurrentUser`): it stays with the
 * person who attached the Computer after its key is revoked. When the server sends it, the viewer
 * owns the machine as web `isMachineController` decides (that flag, the Computer's attacher, or its
 * `creator`), never by `machines.userId`, which an adoption leaves pointing at the previous owner.
 * Older servers leave it out and keep the rule above.
 */
@RaftCoreInternalApi fun settingsComputerPermissions(
    serverRole: String?,
    currentUserId: String?,
    computer: SettingsComputerSnapshot
): SettingsComputerPermissions {
    val role = serverRole?.trim()
    val roleGrantsMachineCapabilities = role == "owner" || role == "admin"
    val userId = currentUserId?.trim()?.takeIf { it.isNotBlank() }
    val ownsMachine =
        when (computer.controlledByCurrentUser) {
            null -> (userId != null && computer.creatorUserId?.trim() == userId) || computer.attachedByCurrentUser
            else ->
                computer.controlledByCurrentUser ||
                    computer.attachedByCurrentUser ||
                    (userId != null && computer.creator?.id?.trim() == userId) ||
                    computer.isOwnMemberComputer(userId)
        }
    return SettingsComputerPermissions(
        canEdit = roleGrantsMachineCapabilities || ownsMachine,
        canRemove = roleGrantsMachineCapabilities || ownsMachine
    )
}

/**
 * Mirrors web `canControlComputer` (`packages/web/src/utils/canManageMachine.ts`): server owner/admin
 * (`controlComputers`), live Computer attacher (`attachedByCurrentUser`), managed Computer creator,
 * or `controlledByCurrentUser` while `isComputer` is still true (never a revoked Computer or a raw
 * daemon registered by a non-admin member).
 */
@RaftCoreInternalApi fun settingsComputerCanControl(
    serverRole: String?,
    currentUserId: String?,
    computer: SettingsComputerSnapshot
): Boolean {
    val role = serverRole?.trim()
    val roleGrantsControl = role == "owner" || role == "admin"
    val userId = currentUserId?.trim()?.takeIf { it.isNotBlank() }
    return roleGrantsControl ||
        computer.attachedByCurrentUser ||
        (userId != null && computer.creator?.id?.trim() == userId) ||
        (computer.isComputer && computer.controlledByCurrentUser == true)
}

private fun settingsPlanDisplayName(plan: String?): String =
    when (plan?.trim()?.lowercase()) {
        "pro" -> "Pro"
        "founder" -> "Founder"
        "partner" -> "Partner"
        else -> "Free"
    }

private fun ScreenLoadState<SettingsComputersSnapshot>.toAddComputerDialogState(
    commandContext: SettingsComputerCommandContext?,
    planDisplayName: String,
    addsOwnComputer: Boolean = false,
): AddComputerDialogState {
    val snapshot = (this as? ScreenLoadState.Content)?.data
    val canManage = snapshot?.canAddComputer ?: false
    val computers = snapshot?.computers.orEmpty()
    val maxComputers = snapshot?.maxComputers ?: -1
    val atLimit = maxComputers != -1 && computers.size >= maxComputers
    // Web AddMachineDialog `initialStep` (botiverse/slock #14251): mobile has only one choice
    // ("Your own computer"), so open straight on the connect command when under the plan limit and
    // allowed to add; stay on the choice step when at limit or without permission. Nothing is
    // registered on the server until a machine actually connects (botiverse/slock #12602).
    val openOnCommand = canManage && !atLimit
    return AddComputerDialogState(
        step = if (openOnCommand) AddComputerStep.Waiting else AddComputerStep.Type,
        machineType = AddComputerType.Local,
        name = "my-computer",
        commandContext = if (openOnCommand) snapshot?.commandContext ?: commandContext else null,
        baseline = if (openOnCommand) computers.map { it.toAddComputerBaselineEntry() } else emptyList(),
        canManage = canManage,
        addsOwnComputer = addsOwnComputer,
        atLimit = atLimit,
        computerCount = computers.size,
        maxComputers = maxComputers,
        planDisplayName = planDisplayName,
        permissionBlocker =
            if (canManage) {
                null
            } else {
                PermissionBlocker(
                    code = snapshot?.addComputerUnavailableReason ?: "server_admin_required",
                    requiredCapability = "manage_machines"
                )
            }
    )
}

/**
 * The server the settings route is scoped to. Never another server: without a current server id
 * (or with an id the session no longer lists) there is no server, so no role and no add/manage
 * authority is borrowed from whichever server happens to be first.
 */
private fun StoredAuthSession?.settingsCurrentServer(): StoredAuthServer? {
    val session = this ?: return null
    val selectedId = session.currentServerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return session.servers.firstOrNull { it.id == selectedId }
}

private fun StoredAuthSession?.canManageCurrentServer(): Boolean =
    settingsCurrentServer()?.role.let { it == "owner" || it == "admin" }

/**
 * Where on the web a Settings action refused for a fresh second step is done (Open on the web):
 * Account's for the password and sign-in providers, the Computers page for adding a computer (its
 * Add Computer), the computer's page for a new machine key.
 */
@RaftCoreInternalApi fun settingsSecondFactorStepUpWebTarget(action: String, itemId: String?): SecondFactorStepUpWebTarget? =
    when (action) {
        ACCOUNT_ACTION_PASSWORD_CHANGE,
        ACCOUNT_ACTION_PROVIDER_CONNECT,
        ACCOUNT_ACTION_PROVIDER_DISCONNECT -> SecondFactorStepUpWebTarget.Account
        // Adding a computer, and approving a terminal's code from Add Computer (the web's Add
        // Computer has the same code field).
        COMPUTER_ACTION_REGISTER,
        COMPUTER_ACTION_APPROVE_DEVICE_CODE -> SecondFactorStepUpWebTarget.Computers
        COMPUTER_ACTION_ROTATE_KEY ->
            itemId?.takeIf { it.isNotBlank() }?.let(SecondFactorStepUpWebTarget::Computer) ?: SecondFactorStepUpWebTarget.Computers
        else -> null
    }

/**
 * Fallback `StepUpAction` key (slock `stepUpGate.ts`) of a Settings action for Continue in browser
 * when an older server's 403 omits `action` (slock docs/contracts/app-web-step-up.md). Approver
 * routes such as [COMPUTER_ACTION_APPROVE_DEVICE_CODE] stay null here so older servers that refuse
 * `"approval"` do not offer Continue in browser; newer servers (slock#19823) send `action: "approval"`
 * in the 403 itself.
 */
@RaftCoreInternalApi fun settingsSecondFactorStepUpAction(action: String): String? =
    when (action) {
        ACCOUNT_ACTION_PASSWORD_CHANGE -> "password_change"
        ACCOUNT_ACTION_PROVIDER_CONNECT -> "identity_link"
        ACCOUNT_ACTION_PROVIDER_DISCONNECT -> "identity_unlink"
        COMPUTER_ACTION_REGISTER -> "computer_attach"
        COMPUTER_ACTION_ROTATE_KEY -> "machine_key_rotate"
        else -> null
    }

private fun StoredAuthSession?.currentServerSlugForSettings(): String? {
    val session = this ?: return null
    return session.selectedServerSlug?.takeIf { it.isNotBlank() }
        ?: session.settingsCurrentServer()?.slug?.takeIf { it.isNotBlank() }
}

private fun ScreenLoadState<*>.routeErrorCode(): String? =
    when (this) {
        is ScreenLoadState.Empty -> reason.name
        is ScreenLoadState.Error -> error.code
        is ScreenLoadState.NoPermission -> blocker.code
        is ScreenLoadState.Content,
        ScreenLoadState.Loading -> null
    }

private fun ScreenLoadState<*>.toSettingsActionState(
    action: String,
    itemId: String? = null
): SharedSettingsActionState =
    SharedSettingsActionState(
        action = action,
        itemId = itemId,
        inProgress = false,
        errorCode = routeErrorCode(),
        screenError = (this as? ScreenLoadState.Error)?.error,
        permissionBlocker = (this as? ScreenLoadState.NoPermission)?.blocker,
        emptyReason = (this as? ScreenLoadState.Empty)?.reason
    )

private fun DataResult<*>.toSettingsActionState(
    action: String,
    itemId: String? = null
): SharedSettingsActionState =
    toScreenLoadState().toSettingsActionState(action, itemId)

fun serverConfirmationItemId(action: String, itemId: String? = null): String =
    if (itemId.isNullOrBlank()) action else "$action:$itemId"

private fun SharedSettingsState.markRefreshing(destination: SharedSettingsDestination): SharedSettingsState =
    if (hasContent(destination)) {
        copy(refreshingDestinations = refreshingDestinations + destination, routeErrorCode = null)
    } else {
        copy(refreshingDestinations = refreshingDestinations - destination, routeErrorCode = null)
    }

private fun SharedSettingsState.finishRefreshing(destination: SharedSettingsDestination): SharedSettingsState =
    copy(refreshingDestinations = refreshingDestinations - destination)

fun SharedSettingsState.isRefreshing(destination: SharedSettingsDestination): Boolean =
    destination in refreshingDestinations

private fun SharedSettingsState.hasContent(destination: SharedSettingsDestination): Boolean =
    when (destination) {
        SharedSettingsDestination.Home -> home is ScreenLoadState.Content
        SharedSettingsDestination.Account -> account is ScreenLoadState.Content
        SharedSettingsDestination.Computers -> computers is ScreenLoadState.Content
        SharedSettingsDestination.ComputerDetail -> computerDetail is ScreenLoadState.Content
        SharedSettingsDestination.Server -> server is ScreenLoadState.Content
        SharedSettingsDestination.Administration -> server is ScreenLoadState.Content
        SharedSettingsDestination.ConnectedApps -> connectedApps is ScreenLoadState.Content
        SharedSettingsDestination.Billing -> billing is ScreenLoadState.Content
        SharedSettingsDestination.LanguageRegion -> languageRegion is ScreenLoadState.Content
        SharedSettingsDestination.Appearance -> appearance is ScreenLoadState.Content
        SharedSettingsDestination.Notifications -> mobile is ScreenLoadState.Content
        SharedSettingsDestination.Mobile -> mobile is ScreenLoadState.Content
        SharedSettingsDestination.Storage -> storage is ScreenLoadState.Content
        SharedSettingsDestination.About -> about is ScreenLoadState.Content
        SharedSettingsDestination.OpenSourceLicenses -> openSourceLicenses is ScreenLoadState.Content
        SharedSettingsDestination.Developer -> developer is ScreenLoadState.Content
        SharedSettingsDestination.Diagnostics -> diagnostics is ScreenLoadState.Content
        SharedSettingsDestination.Router -> home is ScreenLoadState.Content
    }

@RaftCoreInternalApi const val MOBILE_ACTION_NOTIFICATION_PREFERENCE = "notificationPreference"
@RaftCoreInternalApi const val MOBILE_ACTION_FOREGROUND_KEEP_ALIVE = "foregroundKeepAlive"
@RaftCoreInternalApi const val MOBILE_ACTION_SERVER_MUTE = "serverMute"
@RaftCoreInternalApi const val MOBILE_ACTION_PUSH_PREVIEW_MODE = "pushPreviewMode"
@RaftCoreInternalApi const val MOBILE_ACTION_PERMISSION = "notificationPermission"
@RaftCoreInternalApi const val MOBILE_ACTION_SETTINGS = "openNotificationSettings"
@RaftCoreInternalApi const val DEVELOPER_ACTION_API_ENVIRONMENT = "apiEnvironment"
@RaftCoreInternalApi const val DEVELOPER_ACTION_HANDS_UPDATE_CHECK = "handsUpdateCheck"
@RaftCoreInternalApi const val DEVELOPER_ACTION_HANDS_UPDATE_CHANNEL = "setHandsUpdateChannel"
@RaftCoreInternalApi const val MOBILE_ACTION_TEST_NOTIFICATION = "sendTestNotification"
@RaftCoreInternalApi const val MOBILE_ACTION_LANGUAGE = "language"
@RaftCoreInternalApi const val MOBILE_ACTION_MESSAGE_ALIGNMENT = "messageAlignment"
@RaftCoreInternalApi const val MOBILE_ACTION_LINK_OPEN_MODE = "linkOpenMode"
@RaftCoreInternalApi const val MOBILE_ACTION_COMPACT_MESSAGES = "compactMessages"
@RaftCoreInternalApi const val MOBILE_ACTION_LONG_MESSAGE_COLLAPSE = "longMessageCollapse"
@RaftCoreInternalApi const val MOBILE_ACTION_NEW_MESSAGE_MENU = "newMessageMenu"
@RaftCoreInternalApi const val MOBILE_ACTION_FOREGROUND_MESSAGE_BANNERS = "foregroundMessageBanners"
@RaftCoreInternalApi const val MOBILE_ACTION_COMPOSER_SEND_KEY = "composerSendKey"
@RaftCoreInternalApi const val MOBILE_ACTION_MULTI_SHELL_HOST = "multiShellHost"
@RaftCoreInternalApi const val MOBILE_ACTION_SERVER_DRAWER = "serverDrawer"
@RaftCoreInternalApi const val MOBILE_ACTION_DESKTOP_MODE = "desktopModeOnLargeScreen"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_SERVER_TRANSLATION = "languageRegionServerTranslation"
@RaftCoreInternalApi const val COMPUTER_ACTION_RENAME = "renameComputer"
/** Computer owner v1: transfer owner, make Public, or Make it mine. */
@RaftCoreInternalApi const val COMPUTER_ACTION_OWNER = "setComputerOwner"
@RaftCoreInternalApi const val COMPUTER_ACTION_DESCRIPTION = "updateComputerDescription"
@RaftCoreInternalApi const val COMPUTER_ACTION_DELETE = "deleteComputer"
@RaftCoreInternalApi const val COMPUTER_ACTION_ROTATE_KEY = "rotateComputerKey"
@RaftCoreInternalApi const val COMPUTER_ACTION_REGISTER = "registerComputer"
/**
 * Approving a terminal's device code from Add Computer. Checked by the server with
 * `approverSecondFactorCheck`: since slock#19823 the 403 carries `action: "approval"`, so "Verify
 * it's you" offers Continue in browser on iOS against newer servers while keeping no client
 * fallback for older servers (which reject `"approval"` with 400 `invalid_action`).
 */
@RaftCoreInternalApi const val COMPUTER_ACTION_APPROVE_DEVICE_CODE = "approveComputerDeviceCode"
@RaftCoreInternalApi const val COMPUTER_ACTION_SCAN_WORKSPACES = "scanComputerWorkspaces"
@RaftCoreInternalApi const val COMPUTER_ACTION_AT_LIMIT = "atLimit"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_AUTO_TRANSLATION = "languageRegionAutoTranslation"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_LANGUAGE = "languageRegionLanguage"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_TIMEZONE = "languageRegionTimezone"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_TIME_FORMAT = "languageRegionTimeFormat"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_TRANSLATION_DISPLAY = "languageRegionTranslationDisplay"
@RaftCoreInternalApi const val LANGUAGE_REGION_ACTION_TRANSLATION_DEFAULT_VIEW = "languageRegionTranslationDefaultView"
@RaftCoreInternalApi const val APPEARANCE_ACTION_MESSAGE_FONT_SIZE = "appearanceMessageFontSize"
@RaftCoreInternalApi const val APPEARANCE_ACTION_COMPOSER_SEND_KEY = "appearanceComposerSendKey"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_REGISTER = "connectedAppsRegister"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_UPDATE = "connectedAppsUpdate"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_LOGO_UPLOAD = "connectedAppsLogoUpload"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_LOGO_CLEAR = "connectedAppsLogoClear"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_DELETE = "connectedAppsDelete"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_PUBLISH = "connectedAppsPublish"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_INSTALL = "connectedAppsInstall"
@RaftCoreInternalApi const val CONNECTED_APPS_ACTION_UNINSTALL = "connectedAppsUninstall"
@RaftCoreInternalApi const val ACCOUNT_ACTION_PROFILE_SAVE = "saveProfile"
@RaftCoreInternalApi const val ACCOUNT_ACTION_AVATAR_UPLOAD = "accountAvatarUpload"
@RaftCoreInternalApi const val ACCOUNT_ACTION_PASSWORD_CHANGE = "accountPasswordChange"
@RaftCoreInternalApi const val ACCOUNT_ACTION_PROVIDER_CONNECT = "accountProviderConnect"
@RaftCoreInternalApi const val ACCOUNT_ACTION_PROVIDER_DISCONNECT = "accountProviderDisconnect"
@RaftCoreInternalApi const val ACCOUNT_ACTION_SHARE_USAGE_DATA = "accountShareUsageData"

/** slock `packages/shared/src/legalAcceptance.ts` `PRIVACY_URL`: web's "Learn more" under "Share usage data". */
@RaftCoreInternalApi const val SHARE_USAGE_DATA_PRIVACY_URL = "https://raft.build/privacy"

private data class ShareUsageDataMutation(
    val enabled: Boolean,
    val previous: AccountUsageDataSnapshot
)

private data class ComposerSendKeyMutation(
    val sendKey: RaftComposerSendKey,
    val previous: RaftComposerSendKey,
)
@RaftCoreInternalApi const val SERVER_ACTION_PROFILE_SAVE = "serverProfileSave"
@RaftCoreInternalApi const val SERVER_ACTION_AVATAR_UPLOAD = "serverAvatarUpload"
@RaftCoreInternalApi const val SERVER_ACTION_INVITE_CREATE = "serverInviteCreate"
@RaftCoreInternalApi const val SERVER_ACTION_INVITE_REVOKE = "serverInviteRevoke"
@RaftCoreInternalApi const val SERVER_ACTION_JOIN_LINK_CREATE = "serverJoinLinkCreate"
@RaftCoreInternalApi const val SERVER_ACTION_JOIN_LINK_REVOKE = "serverJoinLinkRevoke"
@RaftCoreInternalApi const val SERVER_ACTION_ONBOARDING_TOGGLE = "serverOnboardingToggle"
@RaftCoreInternalApi const val SERVER_ACTION_ONBOARDING_SAVE = "serverOnboardingSave"
@RaftCoreInternalApi const val SERVER_ACTION_AGREEMENT_SAVE = "serverAgreementSave"
@RaftCoreInternalApi const val SERVER_ACTION_MEMBER_PERMISSIONS_SAVE = "serverMemberPermissionsSave"
@RaftCoreInternalApi const val SERVER_ACTION_TRANSLATION_TOGGLE = "serverTranslationToggle"
@RaftCoreInternalApi const val SERVER_ACTION_SIDEBAR_ORDER = "serverSidebarOrder"
@RaftCoreInternalApi const val SERVER_ACTION_MEMBER_ROLE = "serverMemberRole"
@RaftCoreInternalApi const val SERVER_ACTION_MEMBER_REMOVE = "serverMemberRemove"
@RaftCoreInternalApi const val SERVER_ACTION_LEAVE = "serverLeave"
@RaftCoreInternalApi const val SERVER_ACTION_DELETE = "serverDelete"
@RaftCoreInternalApi const val SERVER_ACTION_CONFIRM = "serverConfirm"
@RaftCoreInternalApi const val SERVER_ACTION_SYSTEM_CHANNEL_HIDE = "serverSystemChannelHide"
@RaftCoreInternalApi const val SERVER_ACTION_SYSTEM_CHANNEL_RESTORE = "serverSystemChannelRestore"
@RaftCoreInternalApi const val DIAGNOSTICS_ACTION_APPLE_SIGNIN_LOCAL_OVERRIDE = "diagnosticsAppleSignInLocalOverride"

private fun SettingsLanguageRegionPreferenceUpdateRequest.toLanguageRegionAction(): String =
    when {
        preferredLanguage != null || clearPreferredLanguage -> LANGUAGE_REGION_ACTION_LANGUAGE
        preferredTimezone != null || clearPreferredTimezone -> LANGUAGE_REGION_ACTION_TIMEZONE
        preferredTimeFormat != null || clearPreferredTimeFormat -> LANGUAGE_REGION_ACTION_TIME_FORMAT
        autoTranslationEnabled != null -> LANGUAGE_REGION_ACTION_AUTO_TRANSLATION
        preferredTranslationDisplay != null -> LANGUAGE_REGION_ACTION_TRANSLATION_DEFAULT_VIEW
        else -> "languageRegionPreference"
    }

@RaftCoreInternalApi val SettingsServerProfileUpdateRequest.serverProfileActionKey: String
    get() =
        if (hideHumansFromMembers != null && name == null) {
            SERVER_ACTION_MEMBER_PERMISSIONS_SAVE
        } else {
            SERVER_ACTION_PROFILE_SAVE
        }

private fun LocaleSnapshot.toSettingsMobileSelectionSnapshot(): SettingsMobileSelectionSnapshot =
    SettingsMobileSelectionSnapshot(
        selectedKey = current.languageTag,
        selectedLabel = current.mobileLabel(),
        statusLabel = current.mobileLabel(),
        detail = "Tap to switch language on this device.",
        options =
            supported.map {
                SettingsMobileSelectionOptionSnapshot(
                    key = it.languageTag,
                    label = it.mobileLabel()
                )
            }
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileSelectionSnapshot(): SettingsMobileSelectionSnapshot =
    SettingsMobileSelectionSnapshot(
        selectedKey = myMessageAlignment.storageKey,
        selectedLabel = myMessageAlignment.mobileLabel(),
        statusLabel = myMessageAlignment.mobileLabel(),
        detail = "Tap to switch how your own messages align in conversations.",
        options =
            supportedAlignments.map {
                SettingsMobileSelectionOptionSnapshot(
                    key = it.storageKey,
                    label = it.mobileLabel()
                )
            }
    )

private fun SettingsMobileSnapshot.withServerNotificationModeProjection(
    mode: ServerPushMode
): SettingsMobileSnapshot {
    val label =
        serverNotificationMode.options
            .firstOrNull { it.key == mode.wireName }
            ?.label
            ?.takeIf { it.isNotBlank() }
            ?: mode.wireName
    return copy(
        muteServer =
            muteServer.copy(
                enabled = mode == ServerPushMode.None,
                statusLabel = if (mode == ServerPushMode.None) "Muted" else "Not muted"
            ),
        serverNotificationMode =
            serverNotificationMode.copy(
                selectedKey = mode.wireName,
                selectedLabel = label,
                statusLabel = label
            )
    )
}

private fun LinkOpenMode.toSettingsMobileLinkOpenModeSnapshot(): SettingsMobileSelectionSnapshot =
    SettingsMobileSelectionSnapshot(
        selectedKey = storageKey,
        selectedLabel = mobileLabel(),
        statusLabel = mobileLabel(),
        detail = "Choose whether web links open in the default browser or inside Raft.",
        options =
            LinkOpenMode.entries.map {
                SettingsMobileSelectionOptionSnapshot(
                    key = it.storageKey,
                    label = it.mobileLabel()
                )
            }
    )

private fun SettingsLanguageRegionSnapshot.withLocalTranslationPreferences(
    mode: TranslationModePreference,
    targetLanguage: String
): SettingsLanguageRegionSnapshot =
    copy(
        browserLanguage =
            SettingsMobileSelectionSnapshot(
                selectedKey = targetLanguage,
                selectedLabel =
                    TranslationTargetLanguages.options.firstOrNull { it.key == targetLanguage }?.label
                        ?: TranslationTargetLanguages.options.first().label,
                statusLabel =
                    TranslationTargetLanguages.options.firstOrNull { it.key == targetLanguage }?.label
                        ?: TranslationTargetLanguages.options.first().label,
                detail = "Stored locally on this device and used as the target for message translation.",
                options =
                    TranslationTargetLanguages.options.map {
                        SettingsMobileSelectionOptionSnapshot(it.key, it.label)
                    },
                available = true
            ),
        translationDisplay =
            SettingsMobileSelectionSnapshot(
                selectedKey = mode.storageKey,
                selectedLabel = mode.mobileLabel(),
                statusLabel = mode.mobileLabel(),
                detail = "Stored locally on this device. Controls whether Thread requests translations automatically, manually, or keeps messages original.",
                options =
                    TranslationModePreference.entries.map {
                        SettingsMobileSelectionOptionSnapshot(
                            key = it.storageKey,
                            label = it.mobileLabel()
                        )
                    },
                available = true
            )
    )

private fun TranslationModePreference.mobileLabel(): String =
    when (this) {
        TranslationModePreference.Automatic -> "Auto"
        TranslationModePreference.Manual -> "Manual"
        TranslationModePreference.Original -> "Off"
    }

private fun LinkOpenMode.mobileLabel(): String =
    when (this) {
        LinkOpenMode.SystemBrowser -> "Default browser"
        LinkOpenMode.InAppBrowser -> "In-app browser"
    }

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileCompactMessagesSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = compactConsecutiveMessages,
        available = true,
        statusLabel = if (compactConsecutiveMessages) "Enabled" else "Off",
        detail = "Hide repeated avatars for consecutive messages from the same sender. Message times appear while pressing a row."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileLongMessageCollapseSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = longMessageCollapseEnabled,
        available = true,
        statusLabel = if (longMessageCollapseEnabled) "Enabled" else "Off",
        detail = RAFT_LONG_MESSAGE_COLLAPSE_SETTINGS_DETAIL
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileNewMessageMenuSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = newMessageMenuEnabled,
        available = true,
        statusLabel = if (newMessageMenuEnabled) "Enabled" else "Off",
        detail = "Long-press a message to show quick reactions and common actions in a compact two-row menu. Turn it off to use the classic message menu."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileForegroundMessageBannersSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = foregroundMessageBannersEnabled,
        available = true,
        statusLabel = if (foregroundMessageBannersEnabled) "Enabled" else "Off",
        detail = "Show an in-app banner for new messages while Raft is open. When off, foreground messages stay quiet."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileComposerSendKeySnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = composerSendKeyEnabled,
        available = true,
        statusLabel = if (composerSendKeyEnabled) "Send" else "New line",
        detail = "Choose what the keyboard action key does in the message composer. Long-pressing the input still offers Insert newline."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileMultiShellHostSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = multiShellHostEnabled,
        available = true,
        statusLabel = if (multiShellHostEnabled) "Enabled" else "Off",
        detail = "Open different workspaces in separate Android app windows. Existing windows remain open until you close them."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileDesktopModeSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = desktopModeOnLargeScreen,
        available = true,
        statusLabel = if (desktopModeOnLargeScreen) "Enabled" else "Off",
        detail = "On large screens, show the left rail with the list and detail side by side. Turn off to keep the single-pane mobile layout with the bottom tab bar."
    )

private fun ChatLayoutPreferenceSnapshot.toSettingsMobileServerDrawerSnapshot(): SettingsMobileToggleSnapshot =
    SettingsMobileToggleSnapshot(
        enabled = serverDrawerEnabled,
        available = true,
        statusLabel = if (serverDrawerEnabled) "Enabled" else "Off",
        detail = "Use the new multi-server left drawer on Home. When off, keep the current server switcher popover."
    )


private fun AppLocale.mobileLabel(): String =
    if (nativeLabel == englishLabel) {
        englishLabel
    } else {
        "$englishLabel / $nativeLabel"
    }

private fun MyMessageAlignmentPreference.mobileLabel(): String =
    when (this) {
        MyMessageAlignmentPreference.Left -> "Left"
        MyMessageAlignmentPreference.Right -> "Right"
    }

private fun SettingsMobileSnapshot.withSystemNotificationResult(
    action: String,
    result: SystemNotificationActionResult
): SettingsMobileSnapshot {
    val statusLabel = result.mobileStatusLabel(action)
    val detail = result.message.ifBlank { result.mobileDetail(action) }
    val available =
        result.status != SystemNotificationActionStatus.Unsupported &&
            !(action == MOBILE_ACTION_PERMISSION &&
                result.status in setOf(
                    SystemNotificationActionStatus.PermissionDenied,
                    SystemNotificationActionStatus.NotificationsDisabled
                ))
    val snapshot = SettingsMobileActionSnapshot(available = available, statusLabel = statusLabel, detail = detail)
    return when (action) {
        MOBILE_ACTION_PERMISSION -> copy(notificationPermission = snapshot)
        MOBILE_ACTION_SETTINGS -> copy(notificationSettings = snapshot)
        MOBILE_ACTION_TEST_NOTIFICATION -> copy(testNotification = snapshot)
        else -> this
    }
}

private fun SystemNotificationActionResult.mobileStatusLabel(action: String): String =
    when (status) {
        SystemNotificationActionStatus.Ok ->
            when (action) {
                MOBILE_ACTION_SETTINGS -> "Opened"
                MOBILE_ACTION_TEST_NOTIFICATION -> "Sent"
                MOBILE_ACTION_PERMISSION ->
                    when (code) {
                        "permission_authorized", "permission_granted", "permission_ephemeral" -> "Allowed"
                        "permission_provisional" -> "Provisional"
                        else -> "Done"
                    }
                else -> "Done"
            }
        SystemNotificationActionStatus.Requested -> "Requested"
        SystemNotificationActionStatus.PermissionDenied -> "Denied"
        SystemNotificationActionStatus.NotificationsDisabled -> "Disabled"
        SystemNotificationActionStatus.ChannelBlocked -> "Blocked"
        SystemNotificationActionStatus.Unsupported -> "Unsupported"
        SystemNotificationActionStatus.Error -> "Error"
    }

private fun SystemNotificationActionResult.mobileDetail(action: String): String =
    when (status) {
        SystemNotificationActionStatus.Ok ->
            when (action) {
                MOBILE_ACTION_SETTINGS -> "System notification settings were opened."
                MOBILE_ACTION_TEST_NOTIFICATION -> "A test notification was posted."
                else -> "Notification permission request completed."
            }
        SystemNotificationActionStatus.Requested -> "System notification permission dialog was opened. Recheck after responding."
        SystemNotificationActionStatus.PermissionDenied -> "Notification permission is denied or still disabled."
        SystemNotificationActionStatus.NotificationsDisabled -> "System notifications are disabled for Raft."
        SystemNotificationActionStatus.ChannelBlocked -> "The notification channel is blocked in system settings."
        SystemNotificationActionStatus.Unsupported -> "This notification action is not supported on this platform."
        SystemNotificationActionStatus.Error -> code.ifBlank { "Notification action failed." }
    }

private fun StoredAuthSession?.toSharedSettingsHomeSnapshot(): SharedSettingsHomeSnapshot {
    val server = this?.currentServer()
    return SharedSettingsHomeSnapshot(
        subtitle = "",
        items =
            listOf(
                nav(SharedSettingsDestination.Account, "Account", "Profile, email, password, connected accounts", this?.user?.bestDisplayName),
                nav(SharedSettingsDestination.LanguageRegion, "Language & Region", "Language, timezone, translation", null),
                nav(SharedSettingsDestination.Appearance, "Appearance", "Font size and display preferences", null),
                nav(SharedSettingsDestination.Notifications, "Notifications", "Push status and workspace mute", null),
                nav(SharedSettingsDestination.Storage, "Storage", "Local cache and temporary files", null),
                nav(SharedSettingsDestination.Server, "Server Profile", "Workspace name, slug, role", server?.role?.titleLabel()),
                nav(SharedSettingsDestination.Billing, "Billing", "Plan and usage", server?.plan?.titleLabel()),
                nav(SharedSettingsDestination.Administration, "Administration", "Admins, invites, join links, agreements", null),
                nav(SharedSettingsDestination.ConnectedApps, "Connected Apps", "Marketplace, installed apps, OAuth clients", null),
                nav(SharedSettingsDestination.Computers, "Computers", "Connected machines and workspaces", null),
                nav(SharedSettingsDestination.About, "About", "Version and build information", null)
            )
    )
}

private fun nav(
    destination: SharedSettingsDestination,
    title: String,
    subtitle: String,
    value: String?,
): SharedSettingsNavItem =
    SharedSettingsNavItem(
        destination = destination,
        title = title,
        subtitle = subtitle,
        value = value,
    )

private fun StoredAuthSession.toAccountSettingsSnapshot(): AccountSettingsSnapshot =
    AccountSettingsSnapshot(
        profile =
            AccountProfileSnapshot(
                userId = user.id,
                displayName = user.bestDisplayName,
                handle = user.email,
                email = user.email,
                avatarLabel = user.bestDisplayName.take(2).uppercase(),
                avatarUrl = user.avatarUrl,
                verified = user.emailVerified == true,
                roleLabel = currentServer()?.role
        ),
        connectedAccounts =
            listOf(
                ConnectedAccountSnapshot(
                    providerId = "password",
                    provider = "Email password",
                    identifier = user.email,
                    status = ConnectedAccountStatus.Connected,
                    canConnect = false
                )
            ),
        canEditProfile = false
    )

private fun String.titleLabel(): String =
    replaceFirstChar { it.uppercase() }

private fun StoredAuthSession.currentServer(): StoredAuthServer? =
    currentServerId?.let { serverId -> servers.firstOrNull { it.id == serverId } }
        ?: servers.firstOrNull()

/** The `app_setting_changed` setting and surface an intent writes, or null for any other intent. */
private fun SharedSettingsIntent.appSettingChange(): Pair<RaftAppSettingKey, RaftAppSettingSurface>? =
    when (this) {
        is SharedSettingsIntent.SetMessageAlignment -> RaftAppSettingKey.MessageAlignment to surface
        is SharedSettingsIntent.SetLinkOpenMode -> RaftAppSettingKey.LinkOpenMode to surface
        is SharedSettingsIntent.SetCompactConsecutiveMessages -> RaftAppSettingKey.CompactMessages to surface
        is SharedSettingsIntent.SetLongMessageCollapseEnabled -> RaftAppSettingKey.LongMessageCollapse to surface
        is SharedSettingsIntent.SetNewMessageMenuEnabled -> RaftAppSettingKey.NewMessageMenu to surface
        is SharedSettingsIntent.SetComposerSendKey -> RaftAppSettingKey.ComposerEnterSends to surface
        is SharedSettingsIntent.SetMultiShellHostEnabled -> RaftAppSettingKey.MultiShellHost to surface
        is SharedSettingsIntent.SetDesktopModeOnLargeScreen -> RaftAppSettingKey.DesktopModeLargeScreen to surface
        is SharedSettingsIntent.SetServerDrawerEnabled -> RaftAppSettingKey.ServerDrawer to surface
        else -> null
    }

/** The value [setting] shows in this snapshot, in `app_setting_changed` terms; null when it is not shown here. */
@RaftCoreInternalApi fun SettingsMobileSnapshot.appSettingValue(setting: RaftAppSettingKey): RaftAppSettingValue? =
    when (setting) {
        RaftAppSettingKey.MessageAlignment ->
            messageAlignmentPreference.takeIf { it.available }?.let {
                raftAppSettingValueOf(MyMessageAlignmentPreference.fromStorageKey(it.selectedKey).toRaftAppSetting())
            }
        RaftAppSettingKey.LinkOpenMode ->
            linkOpenMode.takeIf { it.available }?.let {
                raftAppSettingValueOf(LinkOpenMode.fromStorageKey(it.selectedKey).toRaftAppSetting())
            }
        RaftAppSettingKey.CompactMessages -> compactConsecutiveMessages.appSettingToggleValue()
        RaftAppSettingKey.LongMessageCollapse -> longMessageCollapse.appSettingToggleValue()
        RaftAppSettingKey.NewMessageMenu -> newMessageMenu.appSettingToggleValue()
        RaftAppSettingKey.ComposerEnterSends -> composerSendKey.appSettingToggleValue()
        RaftAppSettingKey.MultiShellHost -> multiShellHost.appSettingToggleValue()
        RaftAppSettingKey.DesktopModeLargeScreen -> desktopModeOnLargeScreen.appSettingToggleValue()
        RaftAppSettingKey.ServerDrawer -> serverDrawer.appSettingToggleValue()
        // Not in this snapshot: the card writes RaftIosNativeNavFlag itself and reports its own change.
        RaftAppSettingKey.IosNativeNav -> null
        // No longer settings: task status on Activity and the Home workspace avatar are always on
        // (1.27.0); the iOS conversation forward gesture Beta was removed (1.31.0).
        RaftAppSettingKey.ActivityTaskStatusBadges,
        RaftAppSettingKey.HomeServerAvatar,
        RaftAppSettingKey.ConversationForwardGesture -> null
    }

private fun SettingsMobileToggleSnapshot.appSettingToggleValue(): RaftAppSettingValue? =
    takeIf { it.available }?.let { raftAppSettingToggleValue(it.enabled) }
