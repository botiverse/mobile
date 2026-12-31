package build.raft.app.thread

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AGENT_CREATE_NAME_CONFUSABLE
import build.raft.app.data.AGENT_CREATE_NAME_TAKEN
import build.raft.app.data.STORED_ACTION_CARD_ACTION_TYPES
import build.raft.app.data.ThreadActionCard
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftMessageActionCard
import build.raft.designsystem.components.RaftMessageActionCardDefaults
import build.raft.designsystem.components.RaftMessageActionCardHeaderDescription
import build.raft.designsystem.components.RaftMessageActionCardNotice
import build.raft.designsystem.components.RaftMessageActionCardProperties
import build.raft.designsystem.components.RaftMessageActionCardProperty
import build.raft.designsystem.components.RaftMessageActionCardStatusTone
import build.raft.designsystem.theme.RaftTheme

/**
 * View-only fallback for an action card with no spec this build can read (matching web
 * `UnknownActionCard` in `packages/web/src/components/actions/ActionCard.tsx`, D5 cleanup):
 * never executes and renders no action buttons, keeping every commit on the spec path.
 *
 * Header line under the title:
 * - done: who ran it and when (`executedByUserName` + [executedTimeLabel]);
 * - ended (`expired` / `closed`): [actionCardEndedLine];
 * - known type in [STORED_ACTION_CARD_ACTION_TYPES] (e.g. a retired type the server could not build
 *   a spec for): "This kind of request is no longer available. Ask the agent to send a new request.";
 * - unknown type (shipped after this build, or a spec from a newer catalog):
 *   "Update the app to see this request.".
 *
 * Collapsed by default; expanding shows only `presentation.warning` and `presentation.displayItems`.
 */
@Composable
internal fun ThreadActionCardView(
    card: ThreadActionCard,
    executedTimeLabel: String? = null,
    modifier: Modifier = Modifier,
) {
    val title =
        card.presentationTitle?.takeIf { it.isNotBlank() }
            ?: stringResource(Res.string.thread_action_card_unknown_title)
    val knownType = card.type.trim().lowercase() in STORED_ACTION_CARD_ACTION_TYPES
    var expanded by remember(card.type, card.state) { mutableStateOf(false) }

    val committedBy =
        if (card.isExecuted) {
            card.executedByUserName?.takeIf { it.isNotBlank() }?.let { who ->
                val base =
                    if (card.type.equals(build.raft.app.data.ChannelInviteExternalActionCardType, ignoreCase = true)) {
                        stringResource(Res.string.thread_action_card_invite_external_handled_by, who)
                    } else {
                        stringResource(Res.string.thread_action_card_committed_by, who)
                    }
                executedTimeLabel?.takeIf { it.isNotBlank() }?.let { "$base · $it" } ?: base
            }
        } else {
            null
        }
    val endedLine = if (!card.isExecuted && (card.isExpired || card.isClosed || card.isWithdrawn)) card.actionCardEndedLine() else null
    val fallbackLine =
        when {
            card.isExecuted -> null
            card.hasEnded -> endedLine
            knownType -> stringResource(Res.string.thread_action_card_unknown_retired)
            else -> stringResource(Res.string.thread_action_card_unknown_update)
        }

    val status =
        when {
            card.isExecuted -> stringResource(Res.string.common_done)
            card.isDeclined -> stringResource(Res.string.thread_action_card_status_declined)
            card.isClosed || card.isUnrunnablePreparedRequest -> stringResource(Res.string.thread_action_card_status_closed)
            card.isExpired -> stringResource(Res.string.thread_action_card_status_expired)
            card.isHandled -> stringResource(Res.string.action_card_question_status_handled)
            card.isWithdrawn -> stringResource(Res.string.thread_action_card_status_withdrawn)
            card.isFrozen -> stringResource(Res.string.thread_action_card_frozen)
            else -> stringResource(Res.string.thread_action_card_view_only)
        }
    val statusTone =
        if (card.isExecuted) {
            RaftMessageActionCardStatusTone.Success
        } else {
            RaftMessageActionCardStatusTone.Neutral
        }

    RaftDesignSystemTheme {
        RaftMessageActionCard(
            title = title,
            modifier = modifier,
            icon = {
                RaftLucideIcon(
                    name = RaftLucideIconName.CircleQuestionMark,
                    color = raftArgbHex(RaftTheme.colors.foregroundMuted),
                    modifier = Modifier.size(RaftMessageActionCardDefaults.HeaderGlyphSize),
                )
            },
            description =
                committedBy?.let { line -> { RaftMessageActionCardHeaderDescription(line, check = true) } }
                    ?: fallbackLine?.let { line -> { RaftMessageActionCardHeaderDescription(line) } },
            status = status,
            statusTone = statusTone,
            expanded = expanded,
            onExpandedChange = { expanded = it },
            toggleLabel = stringResource(Res.string.thread_action_card_toggle_details),
        ) {
            card.presentationWarning?.takeIf { it.isNotBlank() }?.let { warning ->
                RaftMessageActionCardNotice(warning)
            }
            if (card.metadataItems.isNotEmpty()) {
                val hidden = stringResource(Res.string.thread_action_card_hidden_value)
                RaftMessageActionCardProperties {
                    card.metadataItems.forEach { item ->
                        RaftMessageActionCardProperty(
                            label = item.key,
                            value = if (item.redacted) hidden else item.value,
                            valueColor = if (item.redacted) RaftTheme.colors.foregroundHint else Color.Unspecified,
                        )
                    }
                }
            }
        }
    }
}

internal fun humanizeActionCardMetadataKey(raw: String): String {
    val clean = raw.trim()
    val words =
        buildString {
            clean.forEachIndexed { index, char ->
                when {
                    char == '_' || char == '-' || char == '.' -> append(' ')
                    char.isUpperCase() && index > 0 && clean[index - 1].isLowerCase() -> {
                        append(' ')
                        append(char)
                    }
                    else -> append(char)
                }
            }
        }.trim().replace(Regex("\\s+"), " ")
    return words
        .split(' ')
        .filter { it.isNotBlank() }
        .mapIndexed { index, word ->
            when (word.lowercase()) {
                "url" -> "URL"
                "id" -> "ID"
                "uuid" -> "UUID"
                "api" -> "API"
                "oauth" -> "OAuth"
                else -> {
                    val normalized = word.lowercase()
                    if (index == 0) {
                        normalized.replaceFirstChar { first -> first.titlecase() }
                    } else {
                        normalized
                    }
                }
            }
        }
        .joinToString(" ")
}

internal fun humanizeActionCardType(raw: String): String =
    humanizeActionCardMetadataKey(raw.substringAfter(':', raw))

@Composable
internal fun threadCreateAgentDialogErrorCopy(code: String, serverMessage: String? = null): String =
    when (code) {
        "agent_name_required",
        "action_card_agent_name_missing" -> stringResource(Res.string.thread_action_card_error_agent_name_required)
        // The card's API is not wired in this host: nothing was created, so say that (no build detail).
        "action_card_agents_api_missing",
        "action_card_actions_api_missing" -> stringResource(Res.string.thread_action_card_error_agent_not_created)
        "action_card_mark_executed_empty",
        "action_mark_executed_contract_mismatch" -> stringResource(Res.string.thread_action_card_error_mark_done)
        "agent_create_empty" -> stringResource(Res.string.thread_action_card_error_agent_not_created)
        AGENT_CREATE_NAME_TAKEN ->
            stringResource(Res.string.agent_create_error_name_taken)
        AGENT_CREATE_NAME_CONFUSABLE ->
            stringResource(Res.string.agent_create_error_name_confusable)
        "agent_create_form_refresh_required" ->
            stringResource(Res.string.thread_action_card_error_agent_form_refresh_required)
        "agent_create_form_refresh_failed" ->
            stringResource(Res.string.thread_action_card_error_agent_form_refresh_failed)
        // task #193 honest-states: unmapped code -> raw server reason first,
        // localized generic-with-code only when the server sent no text.
        else ->
            serverMessage?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.thread_action_card_error_agent_create, code)
    }
