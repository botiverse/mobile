package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.cmp.RaftCmpToasts
import build.raft.app.components.raftLookOverlaySurface
import build.raft.app.data.RaftDataStoreRegistry
import build.raft.app.data.ServiceNoticeKind
import build.raft.app.data.ServiceNoticeStore
import build.raft.app.resources.Res
import build.raft.app.resources.service_notice_primary_unavailable
import build.raft.app.resources.service_notice_signed_out_server_unconfirmed
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.rememberRaftStableWindowInsets
import build.raft.designsystem.tokens.RaftRadius
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.compose.resources.stringResource

internal const val ServiceNoticeBannerTag = "service-notice-banner"

/**
 * Process-wide binding to the single [ServiceNoticeStore] owned by `RaftSharedStoreProvider`, plus
 * active-root arbitration so stacked `RaftCmpRoot`s (shell + pushed page) render the global banner
 * once and consume the unconfirmed-sign-out toast once.
 */
internal object RaftServiceNoticeOverlayHost {
    private val mutableStore = MutableStateFlow<ServiceNoticeStore?>(null)
    val store: StateFlow<ServiceNoticeStore?> = mutableStore.asStateFlow()

    private val nextToken = atomic(0L)
    private val hostLock = SynchronizedObject()
    private val activeStack = mutableListOf<Long>()
    private val mutableActiveHostToken = MutableStateFlow<Long?>(null)
    val activeHostToken: StateFlow<Long?> = mutableActiveHostToken.asStateFlow()

    fun bind(store: ServiceNoticeStore?) {
        mutableStore.value = store
    }

    fun nextHostToken(): Long = nextToken.incrementAndGet()

    fun activateHost(token: Long) {
        synchronized(hostLock) {
            activeStack.remove(token)
            activeStack.add(token)
            mutableActiveHostToken.value = activeStack.lastOrNull()
        }
    }

    fun deactivateHost(token: Long) {
        synchronized(hostLock) {
            activeStack.remove(token)
            mutableActiveHostToken.value = activeStack.lastOrNull()
        }
    }
}

/**
 * Mounted globally inside every `RaftCmpRoot` via `RaftCmpRouter.installOverlayProvider`.
 * Only the single active foreground root renders [RaftServiceNoticeBanner] and posts any pending
 * `signedOutServerUnconfirmed` warning toast.
 */
@Composable
internal fun RaftServiceNoticeRootOverlay() {
    val lifecycleOwner = LocalLifecycleOwner.current
    val hostToken = remember { RaftServiceNoticeOverlayHost.nextHostToken() }

    var lifecycleState by remember(lifecycleOwner) { mutableStateOf(lifecycleOwner.lifecycle.currentState) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> lifecycleState = event.targetState }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    DisposableEffect(hostToken, isResumed) {
        if (isResumed) {
            RaftServiceNoticeOverlayHost.activateHost(hostToken)
        } else {
            RaftServiceNoticeOverlayHost.deactivateHost(hostToken)
        }
        onDispose {
            RaftServiceNoticeOverlayHost.deactivateHost(hostToken)
        }
    }

    val activeHostToken by RaftServiceNoticeOverlayHost.activeHostToken.collectAsState()
    val isOwner = isResumed && activeHostToken == hostToken
    if (!isOwner) return

    val boundStore by RaftServiceNoticeOverlayHost.store.collectAsState()
    val noticeStore = boundStore ?: RaftDataStoreRegistry.currentOrNull()?.serviceNoticeStore ?: return

    val kind by noticeStore.kind.collectAsState()
    val pendingSignedOutUnconfirmed by noticeStore.pendingSignedOutServerUnconfirmed.collectAsState()
    val signedOutMessage = stringResource(Res.string.service_notice_signed_out_server_unconfirmed)
    val latestSignedOutMessage by rememberUpdatedState(signedOutMessage)
    val toastHost = LocalRaftToastHostState.current

    LaunchedEffect(noticeStore, pendingSignedOutUnconfirmed, toastHost) {
        if (pendingSignedOutUnconfirmed && noticeStore.consumeSignedOutServerUnconfirmed()) {
            if (toastHost != null) {
                toastHost.show(
                    title = latestSignedOutMessage,
                    intent = RaftToastIntent.Warning,
                    // Stays until dismissed: the one place the user sees server confirmation is pending.
                    durationMillis = 0L,
                )
            } else {
                RaftCmpToasts.post(
                    message = latestSignedOutMessage,
                    intent = RaftToastIntent.Warning,
                    durationMillis = 0L,
                )
            }
        }
    }

    RaftServiceNoticeBanner(kind = kind)
}

/**
 * Floating top-of-screen warning banner matching web `ServiceNoticeBanner.tsx` (`#proj-deploy:#50`):
 * - Uses Raft Design System [RaftBanner] (`Warning`, `Sm`, leading icon, polite live region).
 * - Non-dismissible: clears automatically once the server answers again (held at least 5s).
 * - Floats over page content below the top safe area without shifting layout or intercepting taps.
 */
@Composable
internal fun RaftServiceNoticeBanner(
    kind: ServiceNoticeKind?,
    modifier: Modifier = Modifier,
) {
    if (kind == null) return
    val message =
        when (kind) {
            ServiceNoticeKind.PrimaryUnavailable -> stringResource(Res.string.service_notice_primary_unavailable)
        }
    val topHorizontalSafe =
        rememberRaftStableWindowInsets(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        )
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(topHorizontalSafe)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier =
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .raftLookOverlaySurface(radius = RaftRadius.Container)
                    .testTag(ServiceNoticeBannerTag),
        ) {
            RaftBanner(
                description = message,
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                showIcon = true,
                onDismiss = null,
            )
        }
    }
}
