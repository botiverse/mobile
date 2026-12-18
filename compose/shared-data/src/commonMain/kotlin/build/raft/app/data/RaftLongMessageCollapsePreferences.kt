package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Two independent long-message folding preferences (`#proj-chat:#76`, `raft-design#1713`):
 *
 * 1. Device-local Settings -> Appearance switch ("Fold long messages", stored at
 *    `chatLayout:long_message_collapse_enabled`, default OFF): enables the high-threshold
 *    wall-of-text fold (`600dp / 80%`), independent chat code-block fold (`360dp / 60%`), and
 *    bottom sticky Collapse bar.
 * 2. Per-channel / per-DM "Fold messages sooner" (`compactMode`, `320dp`, ~15 lines, default OFF):
 *    synced via the account's `message-display-settings` (`collapseLongMessages`) with a
 *    device-local fallback keyed by server + channel id (`chatLayout:long_message_collapse_override:`).
 *    Toggling Appearance "Fold long messages" never turns on 320dp mode in channels and never voids
 *    per-channel state.
 */
@RaftCoreInternalApi const val RAFT_LONG_MESSAGE_COLLAPSE_DEFAULT_ENABLED: Boolean = false

/** English fallback detail of the Appearance switch (the Settings card renders the localized string). */
@RaftCoreInternalApi const val RAFT_LONG_MESSAGE_COLLAPSE_SETTINGS_DETAIL =
    "Messages taller than a screen and long code blocks fold until you open them."

/**
 * Persisted key prefix of a per-conversation device-local "Fold messages sooner" setting (fallback
 * when account-synced `message-display-settings` is unavailable or before migration). Stores `"on"`
 * when enabled (or legacy `"on@<rev>"` / `"off@<rev>"`); absent = OFF.
 */
@RaftCoreInternalApi const val RAFT_LONG_MESSAGE_COLLAPSE_OVERRIDE_KEY_PREFIX = "chatLayout:long_message_collapse_override:"

/** Historical revision key kept only to avoid resurrecting already-voided legacy `"on@<rev>"` entries. */
@RaftCoreInternalApi const val RAFT_LONG_MESSAGE_COLLAPSE_GLOBAL_REVISION_KEY = "chatLayout:long_message_collapse_global_revision"

private const val OVERRIDE_ON = "on"
private const val OVERRIDE_OFF = "off"

@RaftCoreInternalApi fun SharedPreferenceStore.raftLongMessageCollapseGlobalRevision(): Long =
    getString(RAFT_LONG_MESSAGE_COLLAPSE_GLOBAL_REVISION_KEY)?.toLongOrNull() ?: 0L

@RaftCoreInternalApi data class RaftLongMessageCollapseStoredOverride(val enabled: Boolean, val globalRevision: Long)

@RaftCoreInternalApi fun raftLongMessageCollapseOverrideKey(serverId: String, channelId: String): String =
    "$RAFT_LONG_MESSAGE_COLLAPSE_OVERRIDE_KEY_PREFIX${serverId.trim()}:${channelId.trim()}"

@RaftCoreInternalApi fun raftLongMessageCollapseParseOverride(raw: String?): RaftLongMessageCollapseStoredOverride? {
    val parts = raw?.trim()?.split('@') ?: return null
    if (parts.size !in 1..2) return null
    val enabled =
        when (parts[0]) {
            OVERRIDE_ON -> true
            OVERRIDE_OFF -> false
            else -> return null
        }
    val revision = if (parts.size == 1) 0L else parts[1].toLongOrNull() ?: return null
    return RaftLongMessageCollapseStoredOverride(enabled, revision)
}

/**
 * Per-conversation device-local fallback for "Fold messages sooner" (320dp), independent of the
 * Appearance "Fold long messages" switch ([globalEnabled]).
 */
@RaftCoreInternalApi data class RaftLongMessageCollapseConversationPreference(
    val globalEnabled: Boolean = RAFT_LONG_MESSAGE_COLLAPSE_DEFAULT_ENABLED,
    val channelOverride: Boolean? = null,
) {
    /** Whether this conversation has device-local 320dp compact folding enabled (default OFF). */
    val localChannelEnabled: Boolean get() = channelOverride == true

    /** Effective device-local per-conversation 320dp compact-fold value (never inherits [globalEnabled]). */
    val effective: Boolean get() = localChannelEnabled
}

/**
 * Process-wide change signal. Every write (Appearance switch or a conversation switch) bumps it so
 * an open thread or settings page re-reads the stored values without its own subscription plumbing.
 */
@RaftCoreInternalApi object RaftLongMessageCollapsePreferenceRevision {
    private val state = MutableStateFlow(0L)
    val revision: StateFlow<Long> = state.asStateFlow()

    fun bump() {
        state.value = state.value + 1L
    }
}

@RaftCoreInternalApi class RaftLongMessageCollapsePreferenceStore(
    private val store: SharedPreferenceStore
) {
    private val chatLayout = KeyValueChatLayoutPreferenceStore(store)

    fun readGlobalEnabled(): Boolean = chatLayout.readLongMessageCollapseEnabledSync()

    /**
     * Reads this conversation's device-local "Fold messages sooner" flag (pure read, default false).
     * Independent of [readGlobalEnabled]: toggling Appearance never alters or voids this value.
     * Legacy `"on@<rev>"` entries remain live if their revision matches the stored historical
     * revision (so already-voided legacy entries do not resurrect); current writes store `"on"` or
     * clear the key.
     */
    fun readLocalChannelEnabled(serverId: String?, channelId: String?): Boolean {
        val key = overrideKeyOrNull(serverId, channelId) ?: return false
        val raw = store.getString(key)?.trim() ?: return false
        if (raw == OVERRIDE_ON) return true
        val stored = raftLongMessageCollapseParseOverride(raw) ?: return false
        if (!stored.enabled) return false
        return stored.globalRevision == store.raftLongMessageCollapseGlobalRevision()
    }

    /**
     * Returns `true` when this conversation has device-local 320dp folding enabled, or `null`
     * when off/unset.
     */
    fun readChannelOverride(serverId: String?, channelId: String?): Boolean? =
        if (readLocalChannelEnabled(serverId, channelId)) true else null

    /** Deletes a stale/legacy `"off@..."` or voided `"on@..."` entry (housekeeping; reads ignore it). */
    fun pruneVoidOverride(serverId: String?, channelId: String?) {
        val key = overrideKeyOrNull(serverId, channelId) ?: return
        if (store.getString(key) != null && !readLocalChannelEnabled(serverId, channelId)) {
            store.putString(key, null)
        }
    }

    private fun overrideKeyOrNull(serverId: String?, channelId: String?): String? {
        val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val channel = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raftLongMessageCollapseOverrideKey(server, channel)
    }

    fun readConversation(serverId: String?, channelId: String?): RaftLongMessageCollapseConversationPreference =
        RaftLongMessageCollapseConversationPreference(
            globalEnabled = readGlobalEnabled(),
            channelOverride = readChannelOverride(serverId, channelId)
        )

    /**
     * Moves this conversation's explicit device-local 320dp setting to the account once (see
     * [raftLongMessageCollapseMigrationWrite]); the local key is dropped after, since the account
     * holds it. Never migrates the Appearance "Fold long messages" setting into per-channel 320dp
     * `collapseLongMessages`.
     */
    suspend fun migrateToAccountOnce(serverId: String, channelId: String, account: RaftMessageDisplayPrefs) {
        val migratedKey = raftLongMessageCollapseMigratedKey(serverId, channelId)
        if (store.getString(migratedKey) != null) return
        val write = raftLongMessageCollapseMigrationWrite(readLocalChannelEnabled(serverId, channelId), account)
        if (write != null) {
            val result = RaftMessageDisplayPrefsStore.setCollapseLongMessages(serverId, channelId, write)
            if (result !is RaftMessageDisplayPrefsResult.Loaded) return
        }
        store.putString(migratedKey, "1")
        if (store.getString(raftLongMessageCollapseOverrideKey(serverId, channelId)) != null) {
            store.putString(raftLongMessageCollapseOverrideKey(serverId, channelId), null)
            RaftLongMessageCollapsePreferenceRevision.bump()
        }
    }

    /** Sets this conversation's device-local "Fold messages sooner" (320dp) switch independently of Appearance. */
    fun setConversationEnabled(
        serverId: String?,
        channelId: String?,
        enabled: Boolean
    ): RaftLongMessageCollapseConversationPreference {
        val server = serverId?.trim()?.takeIf { it.isNotEmpty() }
        val channel = channelId?.trim()?.takeIf { it.isNotEmpty() }
        if (server == null || channel == null) return readConversation(serverId, channelId)
        store.putString(
            raftLongMessageCollapseOverrideKey(server, channel),
            if (enabled) OVERRIDE_ON else null,
        )
        RaftLongMessageCollapsePreferenceRevision.bump()
        return readConversation(server, channel)
    }
}
