package build.raft.designsystem.vcase

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftMessageActionCard
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftMessageActionCardDefaults
import build.raft.designsystem.components.RaftMessageActionCardHeaderDescription
import build.raft.designsystem.components.RaftMessageActionCardHeaderMeta
import build.raft.designsystem.components.RaftMessageActionCardHint
import build.raft.designsystem.components.RaftMessageActionCardNotice
import build.raft.designsystem.components.RaftMessageActionCardProperties
import build.raft.designsystem.components.RaftMessageActionCardProperty
import build.raft.designsystem.components.RaftMessageActionCardScope
import build.raft.designsystem.components.RaftMessageActionCardScopeList
import build.raft.designsystem.components.RaftMessageActionCardStatusTone
import build.raft.designsystem.screenshot.AppIcon
import build.raft.designsystem.screenshot.AppIconImage
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import dev.vcase.VCase

// raft-ui MessageActionCard (raft-design `message-action-card`, its doc fixtures): one channel
// card in every state (waiting open with its buttons; paused and confirm-again open with the
// note beside disabled or re-labelled buttons; done, declined and view-only folded to the
// header with the line under the title), an agent card done and opened again, and an app
// login card with its notice, reason and scrolling permission list. The properties switch on
// the card's own content width: one column in a phone's 360dp card (336dp of content), two
// columns in a card at its 440dp cap.
// These replace MessageActionCardScreenshotTest (message_action_card_states,
// message_action_card_header_meta, message_action_card_content, each _light/_dark).

@VCase("ds.message-action-card.states")
@Composable
fun MessageActionCardStates() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Waiting")
        ChannelCard(note = null)
        Caption("Paused")
        ChannelCard(
            status = "Paused",
            note = "Paused while this channel is being converted to a Joint channel.",
            enabled = false,
        )
        Caption("Confirm again")
        ChannelCard(
            status = "Confirm again",
            tone = RaftMessageActionCardStatusTone.Accent,
            note = "This channel became a Joint channel. Confirm again to continue.",
            verb = "Reconfirm",
        )
        Caption("Done, declined, view only (folded)")
        FoldedChannelCard("Done", RaftMessageActionCardStatusTone.Success, "Created by Ada · 10:51 → #release-review", check = true)
        FoldedChannelCard("Declined", RaftMessageActionCardStatusTone.Neutral, "Declined by Ada. Nothing was changed.")
        FoldedChannelCard("View only", RaftMessageActionCardStatusTone.Neutral, "Join this channel to act on this card.")
    }
}

/**
 * A card waiting on someone else, as another reader sees it (design B, #proj-raft-ui:#337), in a
 * 390dp phone column: the header's status is the short "Waiting", so a long title keeps its width;
 * "Waiting on {name} to answer" is the last row, where the buttons would be, from the content's
 * start edge, the name bold and whole (raft-design #1542). The words around the name wrap whole,
 * as web's `keep-all` (slock #17680, #proj-raft-ui:#339): in Chinese at the phone's 358dp card a
 * long name pushes "回答" to the next line together, never "回" | "答"; a name with no spaces at
 * all still wraps inside the card.
 */
@VCase("ds.message-action-card.waiting-on")
@Composable
fun MessageActionCardWaitingOn() {
    Column(Modifier.width(390.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Short title and name")
        WaitingCard("Use Martin's Notion account", "Martin")
        Caption("Long title, long name")
        WaitingCard(
            "qa52-c wants to use WA member's Notion account for the integration review",
            "Maximilian Alexander Hohenzollern-Wittelsbach",
        )
        Caption("Long name with no spaces: it wraps inside the card")
        WaitingCard(
            "qa52-c wants to use WA member's Notion account for the integration review",
            "Maximilian_Alexander_Hohenzollern_Wittelsbach_von_Bayern_und_Pfalz",
        )
        Caption("Chinese at the phone's 358dp card: 回答 moves to the next line whole")
        Column(Modifier.width(358.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WaitingCard("qa52-c 想用 WA member 的 Notion 账号做季度集成评审", "Maximilian Alexander Hohenzollern-Wittelsbach", Chinese)
            WaitingCard("qa52-c 想用 WA member 的 Notion 账号做季度集成评审", "Maximilian_Alexander_Hohenzollern_Wittelsbach_von_Bayern", Chinese)
            WaitingCard("qa52-c 想用 WA member 的 Notion 账号做季度集成评审", "马克西米利安亚历山大霍亨索伦维特尔斯巴赫冯巴伐利亚和普法尔茨选帝侯家族第三十七代继承人", Chinese)
        }
        Caption("Folded: the header's word alone")
        RaftMessageActionCard(
            title = "qa52-c wants to use WA member's Notion account for the integration review",
            icon = { RaftGlyphIcon(RaftGlyph.Lock, size = RaftMessageActionCardDefaults.HeaderGlyphSize) },
            status = "Waiting",
            expanded = false,
            onExpandedChange = {},
            toggleLabel = "Show or hide details",
            waitingOn = waitingOn("Maximilian Alexander Hohenzollern-Wittelsbach"),
        ) {
            WaitingProperties()
        }
    }
}

@Composable
private fun WaitingCard(title: String, name: String, words: WaitingWords = English) {
    RaftMessageActionCard(
        title = title,
        icon = { RaftGlyphIcon(RaftGlyph.Lock, size = RaftMessageActionCardDefaults.HeaderGlyphSize) },
        status = words.status,
        expanded = true,
        onExpandedChange = {},
        toggleLabel = "Show or hide details",
        waitingOn = waitingOn(name, words),
    ) {
        WaitingProperties()
    }
}

/**
 * The app's words around the name (`action_card_question_waiting_for_answer`), as the app's
 * `waitingOnWords` hands them over: no-break spaces inside, a word joiner (U+2060) between CJK
 * letters, the spaces beside the name breakable.
 */
private class WaitingWords(val status: String, val before: String, val after: String)

private val English = WaitingWords("Waiting", "Waiting\u00A0on ", " to\u00A0answer")

private val Chinese = WaitingWords("等待中", "等 ", " 回\u2060答")

/** "Waiting on **{name}** to answer", the name as web's `MessageReferenceText variant="secondary"`. */
@Composable
private fun waitingOn(name: String, words: WaitingWords = English): AnnotatedString =
    buildAnnotatedString {
        append(words.before)
        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = RaftTheme.colors.foreground)) { append(name) }
        append(words.after)
    }

@Composable
private fun WaitingProperties() {
    RaftMessageActionCardProperties {
        RaftMessageActionCardProperty("App", "Notion")
        RaftMessageActionCardProperty("Account", "WA member's Notion")
    }
}

/** raft-ui `MessageActionCardHeaderMeta`: a slim card's time on a line of its own under the title (web TaskHandoffCard). */
@VCase("ds.message-action-card.header-meta")
@Composable
fun MessageActionCardHeaderMeta() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Caption("Slim card: title, its time, the body")
        RaftMessageActionCard(
            title = "@otter → @xxchan",
            showIcon = false,
            description = { RaftMessageActionCardHeaderMeta("10:51") },
        ) {
            RaftText(
                "Your call: ship Friday or Monday? The numbers are in the sheet.",
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foreground,
            )
        }
    }
}

@VCase("ds.message-action-card.content")
@Composable
fun MessageActionCardContent() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Done, opened again; a long title wraps")
            RaftMessageActionCard(
                title = "Create agent @Folio for the documentation and its publishing pipeline",
                icon = { AppIconImage(AppIcon.Bot, RaftMessageActionCardDefaults.HeaderGlyphSize) },
                description = { RaftMessageActionCardHeaderDescription("Submitted by RC · 10/20 23:09 → @Folio", check = true) },
                status = "Done",
                statusTone = RaftMessageActionCardStatusTone.Success,
                expanded = true,
                onExpandedChange = {},
                toggleLabel = "Show or hide details",
            ) {
                RaftMessageActionCardProperties {
                    RaftMessageActionCardProperty(
                        "Description",
                        "Documentation DRI — owns how Raft's written docs are shaped and kept current.",
                    )
                    RaftMessageActionCardProperty("Suggested computer", "build-mac-01", mono = true)
                }
                RaftMessageActionCardHint("For stdrc — a dedicated agent for writing docs.", label = "Reason")
            }
            Caption("App login: notice, reason, permissions (default icon)")
            RaftMessageActionCard(title = "Approve Linear for @lumen") {
                RaftMessageActionCardNotice(
                    "@lumen acts as you in Linear with these permissions.",
                    icon = { RaftGlyphIcon(RaftGlyph.Info, size = 14.dp) },
                )
                RaftMessageActionCardProperties {
                    RaftMessageActionCardProperty("App", "Linear")
                    RaftMessageActionCardProperty("Agent", "@lumen")
                }
                RaftMessageActionCardHint("I need to file the issues you listed in this morning's triage.", label = "Reason")
                RaftMessageActionCardScopeList("Permissions (4)", viewportDescription = "Permissions") {
                    Scope("openid", "Signs you in with Raft and issues a stable identity token. Authentication only.")
                    Scope("profile", "Reads your basic profile fields. No access to messages, files, or agents.")
                    Scope("agent:read", "Reads the IDs, handles, names and avatars of agents in the Server you authorize.")
                    Scope("agent:event:write", "Sends structured event messages to the one agent you authorize.")
                }
                RaftMessageActionCardActions {
                    RaftButton("Decline", onClick = {}, variant = RaftButtonVariant.Ghost)
                    RaftButton("Approve", onClick = {})
                }
            }
        }
        Caption("A card at its 440dp cap (416dp of content): properties in two columns")
        Column(Modifier.width(440.dp)) {
            RaftMessageActionCard(
                title = "Add 3 members to #general",
                icon = { RaftGlyphIcon(RaftGlyph.Plus, size = RaftMessageActionCardDefaults.HeaderGlyphSize) },
            ) {
                RaftMessageActionCardProperties {
                    RaftMessageActionCardProperty("People", "Ada, Will")
                    RaftMessageActionCardProperty("Agents", "Lumen")
                    RaftMessageActionCardProperty("Hidden value", "••••", valueColor = RaftTheme.colors.foregroundHint)
                }
                RaftMessageActionCardActions { RaftButton("Add Members", onClick = {}) }
            }
        }
    }
}

@Composable
private fun ChannelCard(
    status: String? = null,
    tone: RaftMessageActionCardStatusTone = RaftMessageActionCardStatusTone.Neutral,
    note: String?,
    enabled: Boolean = true,
    verb: String = "Create Channel",
) {
    RaftMessageActionCard(
        title = "Create private channel #release-review",
        icon = { RaftGlyphIcon(RaftGlyph.Hash, size = RaftMessageActionCardDefaults.HeaderGlyphSize) },
        status = status,
        statusTone = tone,
        expanded = true,
        onExpandedChange = if (status != null) ({}) else null,
        toggleLabel = "Show or hide details",
    ) {
        ChannelProperties()
        RaftMessageActionCardHint("You asked for a private space for the release review.", label = "Reason")
        RaftMessageActionCardActions(note = note) {
            RaftButton("Decline", onClick = {}, variant = RaftButtonVariant.Ghost, enabled = enabled)
            RaftButton(verb, onClick = {}, enabled = enabled)
        }
    }
}

@Composable
private fun FoldedChannelCard(status: String, tone: RaftMessageActionCardStatusTone, line: String, check: Boolean = false) {
    RaftMessageActionCard(
        title = "Create private channel #release-review",
        icon = { RaftGlyphIcon(RaftGlyph.Hash, size = RaftMessageActionCardDefaults.HeaderGlyphSize) },
        description = { RaftMessageActionCardHeaderDescription(line, check = check) },
        status = status,
        statusTone = tone,
        expanded = false,
        onExpandedChange = {},
        toggleLabel = "Show or hide details",
    ) {
        ChannelProperties()
    }
}

@Composable
private fun ChannelProperties() {
    RaftMessageActionCardProperties {
        RaftMessageActionCardProperty("Description", "Coordinate the final release review.")
        RaftMessageActionCardProperty("People", "Ada, Will")
        RaftMessageActionCardProperty("Agents", "Atlas")
    }
}

@Composable
private fun Scope(name: String, description: String) = RaftMessageActionCardScope(name, description)
