package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.nav.RaftIosNativeNavFlag
import build.raft.app.raftPlatformSupportsInAppBrowser
import build.raft.app.raftPlatformSupportsMultiShellHost
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which Settings > Mobile cards this platform shows: a hidden card's setting is absent from the snapshot. */
@RaftCoreInternalApi data class RaftAppSettingsPlatform(
    val linkOpenMode: Boolean,
    val iosNativeNav: Boolean,
    val multiShellHost: Boolean,
)

@RaftCoreInternalApi fun currentRaftAppSettingsPlatform(): RaftAppSettingsPlatform =
    RaftAppSettingsPlatform(
        linkOpenMode = false,
        iosNativeNav = RaftIosNativeNavFlag.hostSupported,
        multiShellHost = raftPlatformSupportsMultiShellHost(),
    )

@RaftCoreInternalApi fun MyMessageAlignmentPreference.toRaftAppSetting(): RaftAppSettingMessageAlignment =
    when (this) {
        MyMessageAlignmentPreference.Left -> RaftAppSettingMessageAlignment.Left
        MyMessageAlignmentPreference.Right -> RaftAppSettingMessageAlignment.Right
    }

@RaftCoreInternalApi fun LinkOpenMode.toRaftAppSetting(): RaftAppSettingLinkOpenMode =
    when (this) {
        LinkOpenMode.SystemBrowser -> RaftAppSettingLinkOpenMode.SystemBrowser
        LinkOpenMode.InAppBrowser -> RaftAppSettingLinkOpenMode.InAppBrowser
    }

/**
 * Whether every value the snapshot carries is known. On an iPhone whose person never set the iOS
 * native navigation switch, its value is the server flag, written only once the app has read the
 * flags after sign-in ([RaftIosNativeNavFlag.recordServerEvaluation]); before that it would read
 * off, and that day would not be reported again.
 */
@RaftCoreInternalApi fun raftAppSettingsSnapshotReady(
    store: SharedPreferenceStore,
    platform: RaftAppSettingsPlatform = currentRaftAppSettingsPlatform(),
): Boolean =
    !platform.iosNativeNav ||
        RaftIosNativeNavFlag.localOverrideSetting(store) != null ||
        store.getString(RaftIosNativeNavFlag.KEY_SERVER_LAST) != null

/** `app_settings_snapshot` from the stored preferences (the same keys the app preference rows under Settings > Appearance write). */
@RaftCoreInternalApi fun raftAppSettingsSnapshotProperties(
    store: SharedPreferenceStore,
    platform: RaftAppSettingsPlatform = currentRaftAppSettingsPlatform(),
): RaftAppSettingsSnapshotProperties {
    val chat = KeyValueChatLayoutPreferenceStore(store)
    return RaftAppSettingsSnapshotProperties(
        messageAlignment = chat.readMyMessageAlignmentSync().toRaftAppSetting(),
        linkOpenMode =
            if (platform.linkOpenMode) KeyValueLinkOpenPreferenceStore(store).readLinkOpenModeSync().toRaftAppSetting() else null,
        compactMessages = chat.readCompactConsecutiveMessagesSync(),
        longMessageCollapse = chat.readLongMessageCollapseEnabledSync(),
        newMessageMenu = chat.readNewMessageMenuEnabledSync(),
        conversationForwardGesture = null,
        iosNativeNav = if (platform.iosNativeNav) RaftIosNativeNavFlag.stored(store, supported = true) else null,
        iosNativeNavChosen = if (platform.iosNativeNav) RaftIosNativeNavFlag.localOverrideSetting(store) != null else null,
        // No longer a setting (settings cleanup, 1.27.0): Activity always shows task status, the
        // Home header always the workspace avatar. The wire fields stay required, so they say so.
        activityTaskStatusBadges = true,
        composerEnterSends = chat.readComposerSendKeyEnabledSync(),
        multiShellHost = if (platform.multiShellHost) chat.readMultiShellHostEnabledSync() else null,
        desktopModeLargeScreen = chat.readDesktopModeOnLargeScreenSync(),
        serverDrawer = chat.readServerDrawerEnabledSync(),
        homeServerAvatar = true,
    )
}

/**
 * `app_settings_snapshot`, at most once per install per UTC day (Nova, 2026-11-14): tried after
 * sign-in and on each return to the app, sent alone with [RaftProductEvents.sendAppSettingsSnapshot].
 * The day is marked only when the server took it (or the account does not share usage data), so an
 * offline start tries again later the same day. Per install, not per account: another account the
 * same day sends nothing new; the row goes to the server signed in when it is sent.
 *
 * Ordering on an iPhone: sign-in, then the feature flags are read and the iOS native navigation
 * flag is stored, then [onIosNativeNavFlagRead] tries again. Until that flag is known (and the
 * person never set the switch) nothing is sent and no day is marked ([raftAppSettingsSnapshotReady]).
 */
object RaftAppSettingsSnapshotReport {
    private const val SentDayKey = "productEvents:appSettingsSnapshot:utcDay"
    private const val DayMillis = 86_400_000L
    private const val RetryBaseMillis = 30_000L
    private const val MaxAttemptsPerRun = 3
    /** After a run that ended pending (offline, analytics off), the next one waits this long. */
    private const val RunGapMillis = 30 * 60_000L

    private val lock = SynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var signedIn = false
    private var running = false
    private var runGeneration = 0L
    private var lastRunStartedAtMillis: Long? = null
    private var lastSentUtcDay: String? = null
    private var recheckPending = false

    @RaftCoreInternalApi fun onSignedIn() {
        synchronized(lock) { signedIn = true }
        maybeSend()
    }

    @RaftCoreInternalApi fun onSignedOut() {
        synchronized(lock) { signedIn = false }
    }

    @RaftCoreInternalApi fun onAppForeground() {
        maybeSend()
    }

    /** The feature flags just stored the iOS native navigation flag: the snapshot may be complete now. */
    fun onIosNativeNavFlagRead() {
        maybeSend()
    }

    private fun preferenceStore(): SharedPreferenceStore? = runCatching { raftSharedPreferenceStore() }.getOrNull()

    private fun now(): Long = ProcessRaftDatetimeFoundationOwner.nowEpochMillis()

    private fun utcDay(millis: Long): String = (millis / DayMillis).toString()

    private fun maybeSend() {
        val now = now()
        val today = utcDay(now)
        val generation: Long =
            synchronized(lock) {
                if (!signedIn) return
                if (lastSentUtcDay == today) return
                if (running) {
                    recheckPending = true
                    return
                }
                val last = lastRunStartedAtMillis
                if (last != null && now - last < RunGapMillis) return
                running = true
                recheckPending = false
                runGeneration += 1L
                runGeneration
            }
        try {
            scope.launch { checkAndAttempt(generation) }
        } catch (error: Throwable) {
            synchronized(lock) {
                if (runGeneration == generation) {
                    running = false
                }
            }
            throw error
        }
    }

    /**
     * Reads [SharedPreferenceStore] off the caller's thread (main on Android/iOS foreground return,
     * `#proj-mobile:#687`) and caches the sent UTC day in memory so subsequent returns today exit
     * without launching a coroutine or hitting disk.
     */
    private suspend fun checkAndAttempt(generation: Long) {
        try {
            while (true) {
                val startedAt = now()
                val today = utcDay(startedAt)
                if (!shouldContinueAttempt(generation, startedAt, today)) return
                val store = preferenceStore()
                if (store == null) {
                    if (consumeRecheckOrStop(generation)) continue else return
                }
                if (store.getString(SentDayKey) == today) {
                    synchronized(lock) { lastSentUtcDay = today }
                    if (consumeRecheckOrStop(generation)) continue else return
                }
                // Not a run: wait for the flag (onIosNativeNavFlagRead) without starting the gap.
                if (!raftAppSettingsSnapshotReady(store)) {
                    if (consumeRecheckOrStop(generation)) continue else return
                }
                val admitted =
                    synchronized(lock) {
                        if (!signedIn || lastSentUtcDay == today) {
                            false
                        } else {
                            val last = lastRunStartedAtMillis
                            if (last != null && startedAt - last < RunGapMillis) {
                                false
                            } else {
                                lastRunStartedAtMillis = startedAt
                                recheckPending = false
                                true
                            }
                        }
                    }
                if (admitted) {
                    attempt(store)
                }
                if (consumeRecheckOrStop(generation)) continue else return
            }
        } finally {
            synchronized(lock) {
                if (runGeneration == generation) {
                    running = false
                }
            }
        }
    }

    private fun shouldContinueAttempt(generation: Long, nowMillis: Long, today: String): Boolean =
        synchronized(lock) {
            if (!signedIn || lastSentUtcDay == today) {
                recheckPending = false
                if (runGeneration == generation) running = false
                false
            } else {
                val last = lastRunStartedAtMillis
                if (last != null && nowMillis - last < RunGapMillis) {
                    recheckPending = false
                    if (runGeneration == generation) running = false
                    false
                } else {
                    true
                }
            }
        }

    private fun consumeRecheckOrStop(generation: Long): Boolean =
        synchronized(lock) {
            val nowMillis = now()
            val today = utcDay(nowMillis)
            val last = lastRunStartedAtMillis
            val inGap = last != null && nowMillis - last < RunGapMillis
            if (recheckPending && signedIn && lastSentUtcDay != today && !inGap) {
                recheckPending = false
                true
            } else {
                recheckPending = false
                if (runGeneration == generation) running = false
                false
            }
        }

    private suspend fun attempt(store: SharedPreferenceStore) {
        repeat(MaxAttemptsPerRun) { index ->
            if (index > 0) delay(RetryBaseMillis shl (index - 1))
            val day = utcDay(now())
            if (synchronized(lock) { !signedIn } || store.getString(SentDayKey) == day) return
            val result =
                runCatching {
                    val properties = raftAppSettingsSnapshotProperties(store)
                    RaftProductEvents.sendAppSettingsSnapshot(properties) { synchronized(lock) { signedIn } }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    RaftProductEventOnceResult.Pending
                }
            when (result) {
                RaftProductEventOnceResult.Delivered,
                RaftProductEventOnceResult.NotShared -> {
                    store.putString(SentDayKey, day)
                    synchronized(lock) {
                        lastSentUtcDay = day
                        lastRunStartedAtMillis = null
                    }
                    build.raft.app.raftLogInfo("RaftAppSettingsSnapshot", "app_settings_snapshot_reported result=$result")
                    return
                }
                RaftProductEventOnceResult.Pending ->
                    build.raft.app.raftLogInfo("RaftAppSettingsSnapshot", "app_settings_snapshot_pending attempt=${index + 1}")
            }
        }
    }
}
