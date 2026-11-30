package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.shell.rememberRaftLinkOpensInRaft
import build.raft.app.thread.RaftConnectedAppLogo
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Compact shared row for an App on the Agent profile's Apps tab (v33 D2 `agent-penny`,
 * `#wg-apps-ux:#45`, parity with `botiverse/slock#17617` `AgentAppRow.tsx`):
 * App logo + name (linking to its homepage when present), optional actions on the right,
 * and under it which account the App uses ("Team account", "Bob's account", "Signs in as itself")
 * with an optional attention badge and one caption line.
 */

internal fun membersAgentAppRowNameTag(rowKey: String): String = "agent-app-name-$rowKey"

internal fun membersAgentAppAccountTag(rowKey: String): String = "agent-app-account-$rowKey"

internal fun membersAgentAppAccountLineTag(rowKey: String): String = "agent-app-account-line-$rowKey"

internal fun membersAgentAppAttentionTag(rowKey: String): String = "agent-app-attention-$rowKey"

/** A state of an App's account worth a badge beside it; a working one has none (v33 D2: no "Active"). */
internal data class MembersAgentAppRowAttention(
    val label: String,
    val variant: RaftBadgeVariant,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MembersAgentAppRow(
    rowTag: String,
    rowKey: String,
    name: String,
    logoUrl: String?,
    homepageUrl: String?,
    account: String,
    accountLine: String?,
    attention: MembersAgentAppRowAttention?,
    onOpenUrl: (String) -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val cleanHomepageUrl = homepageUrl?.trim()?.takeIf { it.isNotEmpty() }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag(rowTag),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.padding(end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftConnectedAppLogo(
                    name = name,
                    logoUrl = logoUrl,
                    size = RaftAvatarSize.Sm,
                )
                if (cleanHomepageUrl != null) {
                    val leavesRaft = !rememberRaftLinkOpensInRaft(cleanHomepageUrl)
                    RaftTextLink(
                        text = name,
                        onClick = { onOpenUrl(cleanHomepageUrl) },
                        variant = RaftTextLinkVariant.Strong,
                        style = typography.callout,
                        maxLines = 2,
                        leavesRaft = leavesRaft,
                        modifier = Modifier.testTag(membersAgentAppRowNameTag(rowKey)),
                    )
                } else {
                    RaftText(
                        text = name,
                        style = typography.callout,
                        color = colors.foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(membersAgentAppRowNameTag(rowKey)),
                    )
                }
            }
            if (actions != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = account,
                    style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    modifier = Modifier.testTag(membersAgentAppAccountTag(rowKey)),
                )
                if (attention != null) {
                    RaftBadge(
                        text = attention.label,
                        appearance = RaftBadgeAppearance.Soft,
                        variant = attention.variant,
                        modifier = Modifier.testTag(membersAgentAppAttentionTag(rowKey)),
                    )
                }
            }
            if (!accountLine.isNullOrBlank()) {
                RaftText(
                    text = accountLine,
                    style = typography.caption,
                    color = colors.foregroundHint,
                    modifier = Modifier.testTag(membersAgentAppAccountLineTag(rowKey)),
                )
            }
        }
    }
}
