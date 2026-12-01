package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedVoiceDictationDictionaryStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.VOICE_DICTATION_DICTIONARY_MAX_WORDS
import build.raft.app.data.VOICE_DICTATION_DICTIONARY_SOURCE_MANUAL
import build.raft.app.data.VoiceDictationDictionaryFailure
import build.raft.app.data.VoiceDictationDictionaryInvalidReason
import build.raft.app.data.VoiceDictationDictionaryLimits
import build.raft.app.data.VoiceDictationDictionaryResult
import build.raft.app.data.VoiceDictationDictionaryTermValidation
import build.raft.app.data.validateVoiceDictationDictionaryTerm
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

// Settings › Voice dictation (语音输入) › Personal dictionary (个人词典), #wg-live:#47. The web puts
// the dictionary in its Settings › Voice dictation tab as the second card (botiverse/slock #17796,
// #wg-live:#48 Part A); the app has no microphone card, so the page holds the dictionary alone.
// Account-level: the dictionary follows the Raft account, not a server.

internal const val SettingsVoiceDictionaryAddFieldTag = "settings-voice-dictionary-add-field"
internal const val SettingsVoiceDictionaryAddButtonTag = "settings-voice-dictionary-add"
internal const val SettingsVoiceDictionaryClearButtonTag = "settings-voice-dictionary-clear"

/** The process store, or null before the shared stores exist (tests, previews). */
private fun voiceDictationDictionaryStoreOrNull(): SharedVoiceDictationDictionaryStore? =
    RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore

/** The current server first, then the account's other servers: where the flag is looked up. */
private fun StoredAuthSession?.voiceDictionaryServerIds(): Pair<String?, List<String>> {
    val current = this?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val others = this?.servers.orEmpty().map { it.id.trim() }.filter { it.isNotEmpty() && it != current }
    return current to others
}

/**
 * Whether Settings lists Voice dictation: the dictionary flag is on (current server first, then
 * any joined server), or the account already has entries, which stay viewable and deletable with
 * the flag off. With the flag off the entries are read once in the background to know.
 */
internal fun settingsVoiceDictationRowVisible(flagOn: Boolean, hasEntries: Boolean): Boolean = flagOn || hasEntries

@Composable
internal fun rememberSettingsVoiceDictationRowVisible(session: StoredAuthSession?): Boolean {
    val provider = remember { RaftSharedStoreRegistry.currentOrNull() } ?: return false
    val store = provider.voiceDictationDictionaryStore
    val flagRevision by provider.serverFeatureFlags.snapshotRevision.collectAsState()
    val state by store.state.collectAsState()
    val userId = session?.user?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val (current, others) = remember(session) { session.voiceDictionaryServerIds() }
    val flagOn = remember(flagRevision, current, others) { store.flagServerId(current, others) != null }
    LaunchedEffect(flagOn, userId) {
        if (!flagOn) store.load(DataRequestPriority.Background)
    }
    return settingsVoiceDictationRowVisible(flagOn = flagOn, hasEntries = state.userId == userId && state.hasEntries)
}

/** The page content: the Personal dictionary card. */
@Composable
internal fun SettingsVoiceDictationContent(
    session: StoredAuthSession?,
    bottomContentPadding: Dp,
) {
    val store = remember { voiceDictationDictionaryStoreOrNull() } ?: return
    val provider = remember { RaftSharedStoreRegistry.currentOrNull() } ?: return
    val flagRevision by provider.serverFeatureFlags.snapshotRevision.collectAsState()
    val state by store.state.collectAsState()
    val userId = session?.user?.id?.trim()?.takeIf { it.isNotEmpty() }
    val (current, others) = remember(session) { session.voiceDictionaryServerIds() }
    val flagServerId = remember(flagRevision, current, others) { store.flagServerId(current, others) }
    var serverSaysDisabled by remember(flagServerId) { mutableStateOf(false) }
    val canEdit = flagServerId != null && !serverSaysDisabled

    LaunchedEffect(userId) {
        if (userId != null) store.load(DataRequestPriority.Visible, force = true)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(RaftColor.Canvas).raftSafeAreaHorizontalPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(RaftTheme.controls.settingsCardGap),
    ) {
        item {
            val snapshot = state.snapshot?.takeIf { state.userId == userId }
            val loadFailure = state.loadFailure
            when {
                snapshot != null ->
                    SettingsVoiceDictionaryCard(
                        store = store,
                        snapshotSettingsEnabled = snapshot.settings.enabled,
                        autoLearnEnabled = snapshot.settings.autoLearnEnabled,
                        entries = snapshot.entries.map { it.id to it.term },
                        limits = snapshot.limits,
                        deletingIds = state.deletingIds,
                        adding = state.adding,
                        clearing = state.clearing,
                        savingSettings = state.savingSettings,
                        canEdit = canEdit,
                        flagServerId = flagServerId,
                        onServerSaysDisabled = { serverSaysDisabled = true },
                    )
                loadFailure != null && !state.loading ->
                    SettingsLoadStateCard(
                        iconName = RaftLucideIconName.BookOpenText,
                        title = stringResource(Res.string.settings_voice_dictionary_title),
                        detail = stringResource(Res.string.settings_voice_dictionary_load_failed),
                        retryLabel = stringResource(Res.string.common_retry),
                        onRetry = { store.load(DataRequestPriority.Foreground, force = true) },
                        traceId = loadFailure.traceId,
                    )
                else ->
                    SettingsLoadStateCard(
                        iconName = RaftLucideIconName.BookOpenText,
                        title = stringResource(Res.string.settings_voice_dictionary_title),
                        detail = stringResource(Res.string.settings_voice_dictionary_description),
                        retryLabel = null,
                        onRetry = {},
                        loading = true,
                    )
            }
        }
        item { Spacer(Modifier.height(bottomContentPadding)) }
    }
}

@Composable
private fun SettingsVoiceDictionaryCard(
    store: SharedVoiceDictationDictionaryStore,
    snapshotSettingsEnabled: Boolean,
    autoLearnEnabled: Boolean,
    entries: List<Pair<String, String>>,
    limits: VoiceDictationDictionaryLimits,
    deletingIds: Set<String>,
    adding: Boolean,
    clearing: Boolean,
    savingSettings: Boolean,
    canEdit: Boolean,
    flagServerId: String?,
    onServerSaysDisabled: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<VoiceDictationDictionaryFailure?>(null) }
    var localInvalid by remember { mutableStateOf<VoiceDictationDictionaryInvalidReason?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    fun <T> handle(result: VoiceDictationDictionaryResult<T>): Boolean =
        when (result) {
            is VoiceDictationDictionaryResult.Ok -> {
                failure = null
                true
            }
            is VoiceDictationDictionaryResult.Err -> {
                if (result.failure is VoiceDictationDictionaryFailure.Disabled) onServerSaysDisabled()
                failure = result.failure
                false
            }
        }

    fun submitDraft() {
        if (adding || !canEdit) return
        when (val validated = validateVoiceDictationDictionaryTerm(draft, limits.maxTermCodePoints)) {
            is VoiceDictationDictionaryTermValidation.Invalid -> localInvalid = validated.reason
            is VoiceDictationDictionaryTermValidation.Valid -> {
                localInvalid = null
                scope.launch {
                    if (handle(store.add(validated.term, VOICE_DICTATION_DICTIONARY_SOURCE_MANUAL, flagServerId))) draft = ""
                }
            }
        }
    }

    SettingsFormSectionCard(
        iconName = RaftLucideIconName.BookOpenText,
        title = stringResource(Res.string.settings_voice_dictionary_title),
    ) {
        SettingsFormDetailText(stringResource(Res.string.settings_voice_dictionary_description))
        SettingsFormDetailText(stringResource(Res.string.settings_voice_dictionary_provider_note))
        if (canEdit) {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                SettingsVoiceDictionarySwitchRow(
                    title = stringResource(Res.string.settings_voice_dictionary_enabled_title),
                    description = stringResource(Res.string.settings_voice_dictionary_enabled_description),
                    checked = snapshotSettingsEnabled,
                    enabled = !savingSettings,
                    divider = false,
                    onCheckedChange = { checked ->
                        scope.launch { handle(store.updateSettings(enabled = checked, flagServerId = flagServerId)) }
                    },
                )
                SettingsVoiceDictionarySwitchRow(
                    title = stringResource(Res.string.settings_voice_dictionary_auto_learn_title),
                    description = stringResource(Res.string.settings_voice_dictionary_auto_learn_description),
                    checked = autoLearnEnabled,
                    enabled = !savingSettings,
                    divider = true,
                    onCheckedChange = { checked ->
                        scope.launch { handle(store.updateSettings(autoLearnEnabled = checked, flagServerId = flagServerId)) }
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        localInvalid = null
                    },
                    placeholder = stringResource(Res.string.settings_voice_dictionary_add_placeholder),
                    invalid = localInvalid != null || failure is VoiceDictationDictionaryFailure.InvalidTerm,
                    enabled = !adding,
                    modifier = Modifier.weight(1f).testTag(SettingsVoiceDictionaryAddFieldTag),
                )
                RaftButton(
                    text = stringResource(Res.string.settings_voice_dictionary_add_action),
                    onClick = ::submitDraft,
                    enabled = draft.isNotBlank() && entries.size < limits.maxEntries,
                    loading = adding,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Plus) },
                    modifier = Modifier.testTag(SettingsVoiceDictionaryAddButtonTag),
                )
            }
        } else {
            SettingsFormDetailText(stringResource(Res.string.settings_voice_dictionary_disabled_note))
        }
        val message = localInvalid?.let { voiceDictionaryInvalidReasonMessage(it, limits) } ?: failure?.let { voiceDictionaryFailureMessage(it, limits) }
        if (message != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsFormErrorText(message)
                if (localInvalid == null) RaftTraceIdNote(failure?.traceId)
            }
        }
        SettingsFormDetailText(stringResource(Res.string.settings_voice_dictionary_count, entries.size, limits.maxEntries))
        if (entries.isEmpty()) {
            SettingsFormEmptyText(stringResource(Res.string.settings_voice_dictionary_empty))
        } else {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                entries.forEachIndexed { index, (id, term) ->
                    val deleting = id in deletingIds
                    RaftListRow(
                        title = term,
                        variant = RaftListRowVariant.Plain,
                        divider = index > 0,
                        titleMaxLines = 2,
                        trailing = {
                            RaftIconButton(
                                onClick = { scope.launch { handle(store.delete(id)) } },
                                tooltip = stringResource(Res.string.settings_voice_dictionary_delete, term),
                                variant = RaftButtonVariant.Ghost,
                                enabled = !deleting && !clearing,
                                loading = deleting,
                            ) { RaftSlotIcon(RaftLucideIconName.Trash2) }
                        },
                    )
                }
            }
            RaftButton(
                text = stringResource(Res.string.settings_voice_dictionary_clear_action),
                onClick = { confirmClear = true },
                enabled = !clearing,
                loading = clearing,
                size = RaftButtonSize.Md,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Trash2) },
                modifier = Modifier.testTag(SettingsVoiceDictionaryClearButtonTag),
            )
        }
    }

    if (confirmClear) {
        SettingsVoiceDictionaryClearDialog(
            count = entries.size,
            clearing = clearing,
            onConfirm = {
                scope.launch {
                    handle(store.clear())
                    confirmClear = false
                }
            },
            onDismiss = { if (!clearing) confirmClear = false },
        )
    }
}

@Composable
private fun SettingsVoiceDictionarySwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    divider: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        divider = divider,
        description = description,
        wrapDescription = true,
        titleMaxLines = Int.MAX_VALUE,
        trailing = { RaftSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, label = title) },
    )
}

/** Web ConfirmDialog for a destructive, irreversible action: Cancel (ghost), then the red Clear. */
@Composable
private fun SettingsVoiceDictionaryClearDialog(
    count: Int,
    clearing: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_voice_dictionary_clear_confirm_title),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !clearing,
            )
            RaftButton(
                text = stringResource(Res.string.settings_voice_dictionary_clear_confirm_action),
                onClick = { if (!clearing) onConfirm() },
                variant = RaftButtonVariant.Danger,
                size = RaftButtonSize.Lg,
                loading = clearing,
            )
        },
    ) {
        RaftText(
            stringResource(Res.string.settings_voice_dictionary_clear_confirm_message, count),
            style = RaftTheme.typography.subhead,
            color = RaftTheme.colors.foreground,
        )
    }
}

@Composable
internal fun voiceDictionaryInvalidReasonMessage(
    reason: VoiceDictationDictionaryInvalidReason,
    limits: VoiceDictationDictionaryLimits,
): String =
    when (reason) {
        VoiceDictationDictionaryInvalidReason.Empty -> stringResource(Res.string.settings_voice_dictionary_error_empty)
        VoiceDictationDictionaryInvalidReason.TooLong ->
            stringResource(Res.string.settings_voice_dictionary_error_too_long, limits.maxTermCodePoints)
        VoiceDictationDictionaryInvalidReason.ControlChars -> stringResource(Res.string.settings_voice_dictionary_error_control_chars)
        VoiceDictationDictionaryInvalidReason.ForbiddenChars -> stringResource(Res.string.settings_voice_dictionary_error_forbidden_chars)
        VoiceDictationDictionaryInvalidReason.TooManyWords ->
            stringResource(Res.string.settings_voice_dictionary_error_too_many_words, VOICE_DICTATION_DICTIONARY_MAX_WORDS)
        VoiceDictationDictionaryInvalidReason.NotUseful -> stringResource(Res.string.settings_voice_dictionary_error_not_useful)
    }

@Composable
internal fun voiceDictionaryFailureMessage(
    failure: VoiceDictationDictionaryFailure,
    limits: VoiceDictationDictionaryLimits,
): String =
    when (failure) {
        is VoiceDictationDictionaryFailure.InvalidTerm -> voiceDictionaryInvalidReasonMessage(failure.reason, limits)
        is VoiceDictationDictionaryFailure.LimitReached ->
            stringResource(Res.string.settings_voice_dictionary_error_limit, failure.maxEntries ?: limits.maxEntries)
        is VoiceDictationDictionaryFailure.Disabled -> stringResource(Res.string.settings_voice_dictionary_disabled_note)
        is VoiceDictationDictionaryFailure.RateLimited -> stringResource(Res.string.settings_voice_dictionary_error_rate_limited)
        is VoiceDictationDictionaryFailure.NotFound,
        is VoiceDictationDictionaryFailure.Failed,
        -> stringResource(Res.string.settings_voice_dictionary_error_failed)
    }
