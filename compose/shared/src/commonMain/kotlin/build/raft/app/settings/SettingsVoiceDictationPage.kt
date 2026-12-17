package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import build.raft.app.compat.ui.rememberRaftImeAwareContentPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.raftDismissKeyboardOnScroll
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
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
import build.raft.app.data.normalizeVoiceDictationDictionaryKey
import build.raft.app.data.validateVoiceDictationDictionaryTerm
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.app.voice.GameControllerPushToTalkPreferences
import build.raft.app.voice.GameControllerPushToTalkRuntime
import build.raft.app.voice.raftPlatformSupportsGameControllerPushToTalk
import build.raft.designsystem.components.RaftRemovableTag

// Settings › Voice dictation (语音输入) › Personal dictionary (个人词典), #wg-live:#47. The web puts
// the dictionary in its Settings › Voice dictation tab as the second card (botiverse/slock #17796,
// #wg-live:#48 Part A); the app has no microphone card, so the page holds the dictionary alone.
// Account-level: the dictionary follows the Raft account, not a server.

internal const val SettingsVoiceDictionaryAddFieldTag = "settings-voice-dictionary-add-field"
internal const val SettingsVoiceDictionaryAddButtonTag = "settings-voice-dictionary-add"
internal const val SettingsVoiceDictionaryClearButtonTag = "settings-voice-dictionary-clear"
internal const val SettingsVoiceDictionaryCountTag = "settings-voice-dictionary-count"
internal const val SettingsVoiceDictionaryTagsTag = "settings-voice-dictionary-tags"
internal const val SettingsControllerPttCardTag = "settings-controller-ptt-card"
internal const val SettingsControllerPttEnabledTag = "settings-controller-ptt-enabled"
internal const val SettingsControllerPttAutoSendTag = "settings-controller-ptt-auto-send"
internal const val SettingsControllerPttBindButtonTag = "settings-controller-ptt-bind"
internal const val SettingsControllerPttResetButtonTag = "settings-controller-ptt-reset"

/**
 * The personal dictionary's words (web PersonalDictionaryVoiceDictationCard, slock #19210): each a
 * removable tag (a soft Badge with its ×, [RaftRemovableTag]) in a wrapping row, 6dp apart, in a
 * `line-hairline` box on `layer-canvas` at container radius with 10dp inside. [removing] fades a
 * word's × while it (or the whole dictionary) is being removed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsVoiceDictionaryTags(
    entries: List<Pair<String, String>>,
    removing: (id: String) -> Boolean,
    onRemove: (id: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    FlowRow(
        modifier
            .fillMaxWidth()
            .testTag(SettingsVoiceDictionaryTagsTag)
            .border(RaftStroke.Hairline, colors.lineHairline, shape)
            .background(colors.layerCanvas, shape)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        entries.forEach { (id, term) ->
            RaftRemovableTag(
                text = term,
                removeLabel = stringResource(Res.string.settings_voice_dictionary_remove, term),
                onRemove = { onRemove(id) },
                removeEnabled = !removing(id),
            )
        }
    }
}

/** The process store, or null before the shared stores exist (tests, previews). */
private fun voiceDictationDictionaryStoreOrNull(): SharedVoiceDictationDictionaryStore? =
    RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore

/** The current server first, then the account's other servers (`X-Server-Id` context for POST/PATCH). */
private fun StoredAuthSession?.voiceDictionaryServerIds(): Pair<String?, List<String>> {
    val current = this?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val others = this?.servers.orEmpty().map { it.id.trim() }.filter { it.isNotEmpty() && it != current }
    return current to others
}

/**
 * Whether Settings lists Voice dictation: always visible for a signed-in account (`voice_dictation_dictionary_v0`
 * retired in 1.41).
 */
@Composable
internal fun rememberSettingsVoiceDictationRowVisible(session: StoredAuthSession?): Boolean {
    remember { RaftSharedStoreRegistry.currentOrNull() } ?: return false
    return !session?.user?.id?.trim().isNullOrEmpty()
}

/**
 * Whether Settings › Voice dictation shows the Game Controller Push-to-Talk card:
 * hidden on unsupported platforms and for disconnected users on untouched defaults,
 * immediately shown whenever a controller is connected, and kept visible while disconnected
 * if the user explicitly customized any setting (`!enabled`, `!autoSendOnRelease`, or a
 * custom button binding) so they can re-enable or reset it anytime.
 */
internal fun shouldShowGameControllerPushToTalkSettings(
    platformSupported: Boolean,
    hasConnectedController: Boolean,
    preferences: GameControllerPushToTalkPreferences,
): Boolean =
    platformSupported &&
        (hasConnectedController || preferences != GameControllerPushToTalkPreferences())

/** The page content: the Personal dictionary card and, when relevant, Game Controller Push-to-Talk. */
@Composable
internal fun SettingsVoiceDictationContent(
    session: StoredAuthSession?,
    bottomContentPadding: Dp,
) {
    val store = remember { voiceDictationDictionaryStoreOrNull() } ?: return
    val state by store.state.collectAsState()
    val userId = session?.user?.id?.trim()?.takeIf { it.isNotEmpty() }
    val (current, others) = remember(session) { session.voiceDictionaryServerIds() }
    val preferredServerId = remember(current, others) { store.preferredServerId(current, others) }
    var serverSaysDisabled by remember(userId, preferredServerId) { mutableStateOf(false) }
    val canEdit = !serverSaysDisabled
    val controllerPlatformSupported = raftPlatformSupportsGameControllerPushToTalk()
    val controllerPrefs by GameControllerPushToTalkRuntime.preferences.collectAsState()
    val controllerState by GameControllerPushToTalkRuntime.state.collectAsState()
    val showControllerPushToTalk =
        shouldShowGameControllerPushToTalkSettings(
            platformSupported = controllerPlatformSupported,
            hasConnectedController = controllerState.hasConnectedController,
            preferences = controllerPrefs,
        )

    LaunchedEffect(userId) {
        if (userId != null) {
            store.markNoticeSeenFromSettings(userId)
            store.load(DataRequestPriority.Visible, force = true)
        }
    }
    if (controllerPlatformSupported) {
        LaunchedEffect(Unit) {
            GameControllerPushToTalkRuntime.ensureLoaded()
        }
    }

    LazyColumn(
        state = rememberSettingsSearchListState(),
        modifier =
            Modifier
                .fillMaxSize()
                .background(RaftColor.Canvas)
                .raftSafeAreaHorizontalPadding()
                .raftDismissKeyboardOnScroll()
                .padding(horizontal = settingsPageHorizontalPadding()),
        contentPadding = rememberRaftImeAwareContentPadding(top = 16.dp, bottom = bottomContentPadding.coerceAtLeast(16.dp)),
        verticalArrangement = Arrangement.spacedBy(RaftTheme.controls.settingsCardGap),
    ) {
        item {
            val snapshot = state.snapshot?.takeIf { state.userId == userId }
            val loadFailure = state.loadFailure
            when {
                snapshot != null ->
                    Box(Modifier.fillMaxWidth().settingsSearchAnchor("voice-dictation-personal-dictionary", SettingsSearchSectionShape)) {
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
                            flagServerId = preferredServerId,
                            onServerSaysDisabled = { serverSaysDisabled = true },
                        )
                    }
                loadFailure != null && !state.loading ->
                    Box(Modifier.fillMaxWidth().settingsSearchAnchor("voice-dictation-personal-dictionary", SettingsSearchSectionShape)) {
                        SettingsLoadStateCard(
                            iconName = RaftLucideIconName.BookOpenText,
                            title = stringResource(Res.string.settings_voice_dictionary_title),
                            detail = stringResource(Res.string.settings_voice_dictionary_load_failed),
                            retryLabel = stringResource(Res.string.common_retry),
                            onRetry = { store.load(DataRequestPriority.Foreground, force = true) },
                            traceId = loadFailure.traceId,
                        )
                    }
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
        if (showControllerPushToTalk) {
            item(key = "settings-controller-ptt") {
                SettingsGameControllerPushToTalkCard()
            }
        }
        item { Spacer(Modifier.height(bottomContentPadding)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsGameControllerPushToTalkCard() {
    LaunchedEffect(Unit) {
        GameControllerPushToTalkRuntime.ensureLoaded()
    }
    DisposableEffect(Unit) {
        onDispose {
            GameControllerPushToTalkRuntime.cancelBindMode()
        }
    }

    val prefs by GameControllerPushToTalkRuntime.preferences.collectAsState()
    val runtimeState by GameControllerPushToTalkRuntime.state.collectAsState()
    LaunchedEffect(runtimeState.hasConnectedController) {
        if (!runtimeState.hasConnectedController && runtimeState.bindModeActive) {
            GameControllerPushToTalkRuntime.cancelBindMode()
        }
    }
    val customButton = prefs.customButton
    val triggerLabel =
        when {
            runtimeState.bindModeActive -> stringResource(Res.string.settings_controller_ptt_bind_waiting)
            customButton != null -> customButton.displayLabel()
            else -> stringResource(Res.string.settings_controller_ptt_button_default)
        }

    SettingsFormSectionCard(
        iconName = RaftLucideIconName.Mic,
        title = stringResource(Res.string.settings_controller_ptt_title),
        modifier = Modifier.testTag(SettingsControllerPttCardTag),
    ) {
        SettingsFormDetailText(stringResource(Res.string.settings_controller_ptt_description))
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            SettingsVoiceDictionarySwitchRow(
                title = stringResource(Res.string.settings_controller_ptt_enabled_title),
                description = null,
                checked = prefs.enabled,
                enabled = true,
                divider = false,
                onCheckedChange = { checked ->
                    if (!checked) {
                        GameControllerPushToTalkRuntime.cancelBindMode()
                    }
                    GameControllerPushToTalkRuntime.setEnabled(checked)
                },
                modifier = Modifier.testTag(SettingsControllerPttEnabledTag),
            )
            SettingsVoiceDictionarySwitchRow(
                title = stringResource(Res.string.settings_controller_ptt_auto_send_title),
                description = stringResource(Res.string.settings_controller_ptt_auto_send_description),
                checked = prefs.autoSendOnRelease,
                enabled = prefs.enabled,
                divider = true,
                onCheckedChange = { checked ->
                    GameControllerPushToTalkRuntime.setAutoSendOnRelease(checked)
                },
                modifier = Modifier.testTag(SettingsControllerPttAutoSendTag),
            )
            RaftListRow(
                title = stringResource(Res.string.settings_controller_ptt_button_title),
                variant = RaftListRowVariant.Plain,
                divider = true,
                description = triggerLabel,
                wrapDescription = true,
                titleMaxLines = Int.MAX_VALUE,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RaftButton(
                text =
                    stringResource(
                        if (runtimeState.bindModeActive) {
                            Res.string.settings_controller_ptt_bind_cancel
                        } else {
                            Res.string.settings_controller_ptt_bind_action
                        },
                    ),
                onClick = {
                    if (runtimeState.bindModeActive) {
                        GameControllerPushToTalkRuntime.cancelBindMode()
                    } else {
                        GameControllerPushToTalkRuntime.startBindMode()
                    }
                },
                variant = if (runtimeState.bindModeActive) RaftButtonVariant.Ghost else RaftButtonVariant.Default,
                enabled = prefs.enabled,
                size = RaftButtonSize.Md,
                modifier = Modifier.testTag(SettingsControllerPttBindButtonTag),
            )
            if (customButton != null) {
                RaftButton(
                    text = stringResource(Res.string.settings_controller_ptt_reset_action),
                    onClick = {
                        GameControllerPushToTalkRuntime.cancelBindMode()
                        GameControllerPushToTalkRuntime.resetCustomButton()
                    },
                    variant = RaftButtonVariant.Ghost,
                    enabled = prefs.enabled,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RotateCcw) },
                    modifier = Modifier.testTag(SettingsControllerPttResetButtonTag),
                )
            }
        }
    }
}

/**
 * Whether adding [term] is refused locally for a full dictionary: only a new term is; re-adding an
 * existing one (normalized match) updates its casing on the server and does not count (slock #17788).
 */
internal fun voiceDictionaryAddBlockedByLimit(term: String, existingTerms: List<String>, maxEntries: Int): Boolean {
    if (existingTerms.size < maxEntries) return false
    val key = normalizeVoiceDictationDictionaryKey(term)
    return existingTerms.none { normalizeVoiceDictationDictionaryKey(it) == key }
}

/** Which action failed: the same refusal reads differently for an add, a delete or a setting. */
internal enum class VoiceDictionaryAction { Add, Delete, Clear, Settings }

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
    var failure by remember { mutableStateOf<Pair<VoiceDictionaryAction, VoiceDictationDictionaryFailure>?>(null) }
    var localInvalid by remember { mutableStateOf<VoiceDictationDictionaryInvalidReason?>(null) }
    var localFull by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun <T> handle(action: VoiceDictionaryAction, result: VoiceDictationDictionaryResult<T>): Boolean =
        when (result) {
            is VoiceDictationDictionaryResult.Ok -> {
                failure = null
                true
            }
            is VoiceDictationDictionaryResult.Err -> {
                if (result.failure is VoiceDictationDictionaryFailure.Disabled) onServerSaysDisabled()
                failure = action to result.failure
                false
            }
        }

    fun submitDraft() {
        if (adding || !canEdit) return
        failure = null
        localFull = false
        when (val validated = validateVoiceDictationDictionaryTerm(draft, limits.maxTermCodePoints)) {
            is VoiceDictationDictionaryTermValidation.Invalid -> localInvalid = validated.reason
            is VoiceDictationDictionaryTermValidation.Valid -> {
                localInvalid = null
                // Full: the Add button stays enabled so a tap says why (web).
                if (voiceDictionaryAddBlockedByLimit(validated.term, entries.map { it.second }, limits.maxEntries)) {
                    localFull = true
                    return
                }
                scope.launch {
                    if (handle(VoiceDictionaryAction.Add, store.add(validated.term, VOICE_DICTATION_DICTIONARY_SOURCE_MANUAL, flagServerId))) draft = ""
                }
            }
        }
    }

    SettingsFormSectionCard(
        iconName = RaftLucideIconName.BookOpenText,
        title = stringResource(Res.string.settings_voice_dictionary_title),
    ) {
        SettingsFormDetailText(
            stringResource(
                if (canEdit) Res.string.settings_voice_dictionary_description else Res.string.settings_voice_dictionary_disabled_description,
            ),
        )
        if (canEdit) {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                SettingsVoiceDictionarySwitchRow(
                    title = stringResource(Res.string.settings_voice_dictionary_enabled_title),
                    description = null,
                    checked = snapshotSettingsEnabled,
                    enabled = !savingSettings,
                    divider = false,
                    onCheckedChange = { checked ->
                        scope.launch { handle(VoiceDictionaryAction.Settings, store.updateSettings(enabled = checked, flagServerId = flagServerId)) }
                    },
                )
                SettingsVoiceDictionarySwitchRow(
                    title = stringResource(Res.string.settings_voice_dictionary_auto_learn_title),
                    description = stringResource(Res.string.settings_voice_dictionary_auto_learn_description),
                    checked = autoLearnEnabled,
                    enabled = !savingSettings,
                    divider = true,
                    onCheckedChange = { checked ->
                        scope.launch { handle(VoiceDictionaryAction.Settings, store.updateSettings(autoLearnEnabled = checked, flagServerId = flagServerId)) }
                    },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                text = stringResource(Res.string.settings_voice_dictionary_terms_title),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foreground,
                modifier = Modifier.weight(1f),
            )
            // Plain muted "12 / 200", tabular figures, no box (web `tabular-nums`).
            RaftText(
                text = stringResource(Res.string.settings_voice_dictionary_count, entries.size, limits.maxEntries),
                style = RaftTheme.typography.footnote.copy(fontFeatureSettings = "tnum"),
                color = RaftTheme.colors.foregroundMuted,
                modifier = Modifier.testTag(SettingsVoiceDictionaryCountTag),
            )
        }
        if (canEdit) {
            val dismissKeyboard = rememberRaftKeyboardDismiss()
            val termEditor =
                rememberRaftDesignSystemEditor(
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions =
                        KeyboardActions(
                            onDone = {
                                dismissKeyboard()
                                if (draft.isNotBlank()) submitDraft()
                            }
                        ),
                    keyboardHeightChange = {},
                    focusRequester = remember { FocusRequester() },
                    autoFocus = false,
                    onFocus = {},
                    onBlur = {},
                )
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
                        localFull = false
                    },
                    placeholder = stringResource(Res.string.settings_voice_dictionary_add_placeholder),
                    invalid = localInvalid != null || localFull || failure?.first == VoiceDictionaryAction.Add,
                    enabled = !adding,
                    keyboardOptions = termEditor.keyboardOptions,
                    keyboardActions = termEditor.keyboardActions,
                    modifier = Modifier.weight(1f).testTag(SettingsVoiceDictionaryAddFieldTag).then(termEditor.modifier),
                )
                RaftButton(
                    text = stringResource(Res.string.settings_voice_dictionary_add_action),
                    onClick = ::submitDraft,
                    // Disabled only while submitting or empty (web): a full dictionary says so on tap.
                    enabled = draft.isNotBlank(),
                    loading = adding,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Plus) },
                    modifier = Modifier.testTag(SettingsVoiceDictionaryAddButtonTag),
                )
            }
        }
        val message =
            when {
                localInvalid != null -> voiceDictionaryInvalidReasonMessage(localInvalid!!, limits)
                localFull -> stringResource(Res.string.settings_voice_dictionary_error_full, limits.maxEntries)
                else -> failure?.let { (action, cause) -> voiceDictionaryFailureMessage(cause, limits, action) }
            }
        if (message != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsFormErrorText(message)
                if (localInvalid == null && !localFull) RaftTraceIdNote(failure?.second?.traceId)
            }
        }
        if (entries.isEmpty()) {
            SettingsFormEmptyText(stringResource(Res.string.settings_voice_dictionary_empty))
        } else {
            SettingsVoiceDictionaryTags(
                entries = entries,
                removing = { id -> id in deletingIds || clearing },
                onRemove = { id -> scope.launch { handle(VoiceDictionaryAction.Delete, store.delete(id)) } },
            )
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
                    handle(VoiceDictionaryAction.Clear, store.clear())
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
    description: String?,
    checked: Boolean,
    enabled: Boolean,
    divider: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        divider = divider,
        description = description,
        wrapDescription = description != null,
        titleMaxLines = Int.MAX_VALUE,
        trailing = { RaftSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, label = title) },
        modifier = modifier,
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
    action: VoiceDictionaryAction? = null,
): String =
    when (failure) {
        is VoiceDictationDictionaryFailure.InvalidTerm -> voiceDictionaryInvalidReasonMessage(failure.reason, limits)
        is VoiceDictationDictionaryFailure.LimitReached ->
            stringResource(Res.string.settings_voice_dictionary_error_full, failure.maxEntries ?: limits.maxEntries)
        is VoiceDictationDictionaryFailure.Disabled -> stringResource(Res.string.settings_voice_dictionary_error_disabled)
        is VoiceDictationDictionaryFailure.RateLimited -> stringResource(Res.string.settings_voice_dictionary_error_rate_limited)
        // AutoLearnDisabled answers only a silent learned add, which shows nothing; listed for completeness.
        is VoiceDictationDictionaryFailure.NotFound,
        is VoiceDictationDictionaryFailure.AutoLearnDisabled,
        is VoiceDictationDictionaryFailure.Failed,
        ->
            when (action) {
                VoiceDictionaryAction.Delete, VoiceDictionaryAction.Clear -> stringResource(Res.string.settings_voice_dictionary_delete_failed)
                VoiceDictionaryAction.Settings -> stringResource(Res.string.settings_voice_dictionary_save_failed)
                VoiceDictionaryAction.Add, null -> stringResource(Res.string.settings_voice_dictionary_add_failed)
            }
    }
