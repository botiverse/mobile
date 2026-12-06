package build.raft.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.data.REFERRAL_SOURCE_OTHER_MAX_LENGTH
import build.raft.app.data.ReferralSourceOption
import build.raft.app.data.ReferralSourcePromptAction
import build.raft.app.data.ReferralSourcePromptGatingFacts
import build.raft.app.data.SharedReferralSourcePromptStore
import build.raft.app.data.shouldShowReferralSourcePrompt
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCardVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftCloseButtonSize
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

internal object ReferralSourcePromptTags {
    const val Card = "referral-source-prompt-card"
    const val Close = "referral-source-prompt-close"
    const val OtherInput = "referral-source-prompt-other-input"
    const val Skip = "referral-source-prompt-skip"
    const val Submit = "referral-source-prompt-submit"
    const val ErrorBanner = "referral-source-prompt-error"

    fun option(option: ReferralSourceOption): String = "referral-source-prompt-option:${option.wireValue}"
}

@Composable
private fun ReferralSourceOption.localizedLabel(): String =
    when (this) {
        ReferralSourceOption.TwitterX -> stringResource(Res.string.referral_prompt_option_twitter_x)
        ReferralSourceOption.LinkedIn -> stringResource(Res.string.referral_prompt_option_linkedin)
        ReferralSourceOption.FriendColleague -> stringResource(Res.string.referral_prompt_option_friend_colleague)
        ReferralSourceOption.Search -> stringResource(Res.string.referral_prompt_option_search)
        ReferralSourceOption.HnReddit -> stringResource(Res.string.referral_prompt_option_hn_reddit)
        ReferralSourceOption.PodcastBlogNewsletter -> stringResource(Res.string.referral_prompt_option_podcast_blog_newsletter)
        ReferralSourceOption.Other -> stringResource(Res.string.referral_prompt_option_other)
    }

/**
 * App-shell host for the non-modal "How did you hear about Raft?" card (`referral_source_prompt_v0`,
 * Parity #21a). Lazily reads `GET /api/auth/me` only while [flagEnabled] is true, and renders
 * nothing when gated off.
 */
@Composable
internal fun AppShellReferralSourcePromptHost(
    store: SharedReferralSourcePromptStore,
    flagEnabled: Boolean,
    accountId: String?,
    serverId: String?,
    serverRole: String?,
    setupAdmissionAllowsHome: Boolean,
    minBuildGateBlocking: Boolean,
    announcementBlocking: Boolean,
    userDialogActive: Boolean,
    onSettingsSurface: Boolean,
    pageVisible: Boolean,
    isWideLayout: Boolean,
    bottomBarClearance: Dp = 0.dp,
) {
    // Read LocalRaftPageActive inside this leaf so pushing a route over AppShell never
    // invalidates the enclosing RaftAppShellContent composition on frame 1.
    val pageVisibleAndActive = pageVisible && LocalRaftPageActive.current
    val cleanAccountId = accountId?.trim()?.takeIf(String::isNotEmpty)
    LaunchedEffect(flagEnabled, cleanAccountId) {
        if (flagEnabled && cleanAccountId != null) {
            store.ensureLoaded(cleanAccountId)
        }
    }
    val state by store.state.collectAsState()
    val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty)
    val matchingAccount = state.account?.takeIf { cleanAccountId != null && it.id == cleanAccountId }
    val shouldShow =
        shouldShowReferralSourcePrompt(
            ReferralSourcePromptGatingFacts(
                flagEnabled = flagEnabled,
                account = matchingAccount,
                nowMs = store.currentNowMs(),
                serverRole = serverRole,
                setupAdmissionAllowsHome = setupAdmissionAllowsHome,
                sawServerSetupThisSession = cleanServerId != null && cleanServerId in state.sawServerSetupIds,
                minBuildGateBlocking = minBuildGateBlocking,
                announcementBlocking = announcementBlocking,
                userDialogActive = userDialogActive,
                onSettingsSurface = onSettingsSurface,
                pageVisibleAndActive = pageVisibleAndActive,
                dismissedForUserId = state.dismissedForUserId,
            )
        )
    val activeAccountId = matchingAccount?.id ?: return
    if (!shouldShow) return

    key(activeAccountId) {
        ReferralSourcePromptCard(
            activeAction = state.activeAction,
            saveFailed = state.saveFailure != null,
            isWideLayout = isWideLayout,
            bottomBarClearance = bottomBarClearance,
            onClearSaveFailure = { store.clearSaveFailure() },
            onNotNow = { store.dismissForSession(activeAccountId) },
            onSkip = { store.skip(activeAccountId) },
            onSubmit = { source, otherText -> store.submit(activeAccountId, source, otherText) },
        )
    }
}

/**
 * Non-modal floating referral card (web `ReferralSourcePrompt.tsx`): does NOT block taps outside
 * the card, consumes taps on blank areas inside the card so they don't fall through to chat,
 * does not dim the screen, and supports Escape -> Not now on hardware keyboards.
 */
@Composable
internal fun ReferralSourcePromptCard(
    activeAction: ReferralSourcePromptAction?,
    saveFailed: Boolean,
    isWideLayout: Boolean,
    bottomBarClearance: Dp = 0.dp,
    onClearSaveFailure: () -> Unit = {},
    onNotNow: () -> Unit,
    onSkip: () -> Unit,
    onSubmit: (ReferralSourceOption, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedSource by remember { mutableStateOf<ReferralSourceOption?>(null) }
    var otherText by remember { mutableStateOf("") }
    val saving = activeAction != null
    val submitting = activeAction == ReferralSourcePromptAction.Submitting
    val title = stringResource(Res.string.referral_prompt_title)
    val notNowLabel = stringResource(Res.string.referral_prompt_not_now)
    val groupA11yLabel = stringResource(Res.string.referral_prompt_group_a11y)
    val otherPlaceholder = stringResource(Res.string.referral_prompt_other_placeholder)
    val saveFailedText = stringResource(Res.string.referral_prompt_save_failed)
    val skipLabel = stringResource(Res.string.referral_prompt_skip)
    val submitLabel =
        if (submitting) {
            stringResource(Res.string.referral_prompt_saving)
        } else {
            stringResource(Res.string.referral_prompt_submit)
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .imePadding()
                .padding(
                    start = if (isWideLayout) 16.dp else 12.dp,
                    end = if (isWideLayout) 16.dp else 12.dp,
                    bottom = (if (isWideLayout) 16.dp else 12.dp) + bottomBarClearance,
                    top = 12.dp,
                ),
        contentAlignment = if (isWideLayout) Alignment.BottomEnd else Alignment.BottomCenter,
    ) {
        RaftCard(
            variant = RaftCardVariant.Default,
            modifier =
                Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .testTag(ReferralSourcePromptTags.Card)
                    .pointerInput(Unit) {
                        // raw-click: tap sink on floating non-modal card body so blank-area taps do not fall through to chat; not a control
                        detectTapGestures {}
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                            onNotNow()
                            true
                        } else {
                            false
                        }
                    },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = title,
                        style = RaftTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                        color = RaftTheme.colors.foreground,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    RaftCloseButton(
                        onClick = onNotNow,
                        modifier = Modifier.testTag(ReferralSourcePromptTags.Close),
                        label = notNowLabel,
                        size = RaftCloseButtonSize.Dialog,
                    )
                }

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (saveFailed) {
                        RaftBanner(
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            description = saveFailedText,
                            modifier = Modifier.testTag(ReferralSourcePromptTags.ErrorBanner),
                        )
                    }

                    RaftRadioGroup(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = groupA11yLabel },
                    ) {
                        ReferralSourceOption.entries.forEach { option ->
                            RaftRadioRow(
                                label = option.localizedLabel(),
                                selected = selectedSource == option,
                                onClick = {
                                    if (!saving) {
                                        selectedSource = option
                                        if (saveFailed) onClearSaveFailure()
                                    }
                                },
                                enabled = !saving,
                                modifier = Modifier.testTag(ReferralSourcePromptTags.option(option)),
                            )
                        }
                    }

                    if (selectedSource == ReferralSourceOption.Other) {
                        RaftTextField(
                            value = otherText,
                            onValueChange = { next ->
                                otherText = next.take(REFERRAL_SOURCE_OTHER_MAX_LENGTH)
                            },
                            placeholder = otherPlaceholder,
                            enabled = !saving,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(ReferralSourcePromptTags.OtherInput),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftButton(
                        text = skipLabel,
                        onClick = onSkip,
                        enabled = !saving,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        modifier = Modifier.testTag(ReferralSourcePromptTags.Skip),
                    )
                    RaftButton(
                        text = submitLabel,
                        onClick = {
                            val chosen = selectedSource ?: return@RaftButton
                            onSubmit(chosen, otherText)
                        },
                        enabled = !saving && selectedSource != null,
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Md,
                        modifier = Modifier.testTag(ReferralSourcePromptTags.Submit),
                    )
                }
            }
        }
    }
}
