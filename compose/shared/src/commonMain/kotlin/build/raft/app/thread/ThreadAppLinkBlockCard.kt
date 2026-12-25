package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.shell.LocalRaftLinkNavigator
import build.raft.app.RaftCachedImage
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLinkResult
import build.raft.app.data.CardElement
import build.raft.app.data.CardStack
import build.raft.app.data.RAFT_APP_LINK_CARD_MAX_DEPTH
import build.raft.app.data.RaftAppLinkCardV2
import build.raft.app.data.RaftLinkCardButtonAction
import build.raft.app.data.RaftLinkCardButtonVariant
import build.raft.app.data.RaftLinkCardV2Element
import build.raft.app.data.appLinkDomain
import build.raft.app.fill
import build.raft.app.markdown.raftAppLinkAsciiHost
import build.raft.app.raftArgbHex
import build.raft.app.shell.raftWindowWide
import build.raft.app.shell.raftWindowWidth
import build.raft.designsystem.components.RaftAppLinkCard
import build.raft.designsystem.components.RaftAppLinkCardActions
import build.raft.designsystem.components.RaftAppLinkCardBody
import build.raft.designsystem.components.RaftAppLinkCardDefaults
import build.raft.designsystem.components.RaftAppLinkCardHeader
import build.raft.designsystem.components.RaftAppLinkCardHost
import build.raft.designsystem.components.RaftAppLinkCardIcon
import build.raft.designsystem.components.RaftAppLinkCardName
import build.raft.designsystem.components.RaftAppLinkCardTitle
import build.raft.designsystem.components.RaftPreviewCardButton
import build.raft.designsystem.components.RaftPreviewCardButtonKind
import coil3.compose.AsyncImagePainter

/**
 * An App link's block card (raft-design #1010 "Block cards"; RFC 076 section 14): the card of a
 * version 3 answer that lists a `card` with `placement: "block"`, drawn in the message after the
 * link's paragraph ([build.raft.app.markdown.RaftMarkdownBlockCardHost]). Raft's header names the
 * App from what Raft stores (its icon and name, the link's host), then the App's title (it opens
 * the item), the card's elements as the hover card draws them, and the buttons: the App's
 * buttons in its order, its first two on the row whatever they do (an action pressed by touch,
 * with Raft's confirmation or an Undo window, or Refresh: [ThreadAppLinkCardPress]) and the rest
 * in the More menu, where frameless links to the item and Raft's fallback Open Link go (the title
 * opens the item; the App's first bordered link to the item goes last on the row when the row has
 * room and no other bordered button, web `linkCardRowLayout` / `slock#20013`). On a phone
 * it takes the message's width; a wide window caps it at 400dp, as the web does
 * ([threadAppLinkBlockCardMaxWidth]).
 */
@Composable
internal fun ThreadAppLinkBlockCard(
    card: AppLinkResult.Card,
    openUri: (String) -> Unit,
    modifier: Modifier = Modifier,
    actions: ThreadAppLinkCardActionHost? = null,
) {
    val block = card.block ?: return
    val maxWidth = threadAppLinkBlockCardMaxWidth(raftWindowWidth())
    val host = remember(card.url) { appLinkDomain(card.url)?.let(::raftAppLinkAsciiHost).orEmpty() }
    val linkNavigator = LocalRaftLinkNavigator.current
    linkNavigator?.installedAppRevisionFlow()?.collectAsState()
    val openLinkLeavesRaft = linkNavigator?.canOpenAppLinkCardInRaft(card.url, card.url) != true
    val openLink = raftAppLinkOpenLinkButton(leavesRaft = openLinkLeavesRaft) { openUri(card.url) }
    val press = rememberThreadAppLinkCardPress(card, actions)
    val buttons =
        block.card.blockCardButtons(
            card.url,
            openUri,
            openLink,
            leavesRaftForUrl = { targetUrl -> linkNavigator?.canOpenAppLinkCardInRaft(card.url, targetUrl) != true },
            read = press::readButton,
        ) { button, action -> press.button(button, action) }
    RaftDesignSystemTheme {
        // Between the paragraph and what follows: the gap a table or an image keeps in the text.
        Box(modifier.padding(top = 8.dp, bottom = 4.dp)) {
            RaftAppLinkCard(maxWidth = maxWidth, label = block.title) {
                // Raft's header: from what Raft stores for the App, never from the card.
                RaftAppLinkCardHeader {
                    RaftAppLinkCardIcon { ThreadAppLinkCardHeaderIcon(card.app.icon) }
                    RaftAppLinkCardName(card.app.name, Modifier.weight(1f, fill = false))
                    if (host.isNotEmpty()) RaftAppLinkCardHost(host, Modifier.weight(1f, fill = false))
                }
                RaftAppLinkCardBody {
                    RaftAppLinkCardTitle(
                        block.title,
                        onClick = { openUri(card.url) },
                        onClickLabel = stringResource(Res.string.thread_link_preview_open_link),
                    )
                    RaftAppLinkCardV2Body(block.card)
                }
                RaftAppLinkCardActions(buttons)
            }
            press.Confirmation()
        }
    }
}

/**
 * The block card's widest in a [windowWidth]-wide window: an item card's 400dp
 * ([RaftAppLinkCardDefaults.MaxWidth]) on a wide window ([raftWindowWide], from the app's wide
 * breakpoint; the web's cap starts at its `md`), and no cap on a phone, where the card is as wide
 * as the message.
 */
internal fun threadAppLinkBlockCardMaxWidth(windowWidth: Dp): Dp =
    if (raftWindowWide(windowWidth)) RaftAppLinkCardDefaults.MaxWidth else Dp.Unspecified

/** The App's registered icon at 16dp with 2dp corners, or the generic App mark when it has none or fails. */
@Composable
internal fun ThreadAppLinkCardHeaderIcon(icon: String?) {
    var broken by remember(icon) { mutableStateOf(false) }
    if (icon != null && !broken) {
        Box(Modifier.size(16.dp).clip(RoundedCornerShape(2.dp)), contentAlignment = Alignment.Center) {
            RaftCachedImage(
                source = icon,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onImageStateChange = { state -> if (state is AsyncImagePainter.State.Error) broken = true },
            )
        }
    } else {
        RaftLucideIcon(
            name = RaftLucideIconName.AppWindow,
            modifier = Modifier.size(14.dp),
            color = raftArgbHex(RaftColor.ForegroundMuted),
            strokeWidth = 2f,
        )
    }
}

/**
 * The buttons of a block card, in order: the App's `navigate` buttons as the card lists them (one to
 * [url] marked [RaftPreviewCardButton.opensItem]), its `read` buttons (Refresh) as [read] makes them
 * and its `execute` buttons as [execute] makes them (null: not drawn, such as one with no handle or
 * no way to read the card again), then Raft's [openLink] (a link to the item) unless an App button
 * already goes to [url].
 */
internal fun RaftAppLinkCardV2.blockCardButtons(
    url: String,
    openUri: (String) -> Unit,
    openLink: RaftPreviewCardButton,
    leavesRaftForUrl: (String) -> Boolean = { true },
    read: (RaftLinkCardV2Element.Button) -> RaftPreviewCardButton? = { null },
    execute: (RaftLinkCardV2Element.Button, RaftLinkCardButtonAction.Execute) -> RaftPreviewCardButton? = { _, _ -> null },
): List<RaftPreviewCardButton> {
    val app =
        buttonsInOrder().mapNotNull { button ->
            (button.action as? RaftLinkCardButtonAction.Execute)?.let { return@mapNotNull execute(button, it) }
            if (button.action == RaftLinkCardButtonAction.Read) return@mapNotNull read(button)
            val action = button.action as? RaftLinkCardButtonAction.Navigate ?: return@mapNotNull null
            RaftPreviewCardButton(
                label = button.label,
                kind = RaftPreviewCardButtonKind.Link,
                onClick = { openUri(action.url) },
                frameless = button.variant == RaftLinkCardButtonVariant.Ghost,
                leavesRaft = leavesRaftForUrl(action.url),
                disabledReason = button.disabledReason,
                opensItem = action.url == url,
            )
        }
    val goesToTheLink = buttonsInOrder().any { (it.action as? RaftLinkCardButtonAction.Navigate)?.url == url }
    // Raft's fallback Open Link is marked fromApp = false so it stays in ⋯ on block/popover cards
    // (never promoted as an App bordered open button, slock#20013) while keeping its border on
    // desktop hover cards where linkTakesEmptyRow = true.
    return if (goesToTheLink) app else app + openLink.copy(opensItem = true, fromApp = false)
}

/** The card's Buttons in the App's order: depth first from the root, a Stack's children as listed. */
internal fun RaftAppLinkCardV2.buttonsInOrder(): List<RaftLinkCardV2Element.Button> {
    val found = ArrayList<RaftLinkCardV2Element.Button>()
    fun walk(id: String, depth: Int) {
        if (depth > RAFT_APP_LINK_CARD_MAX_DEPTH) return
        val node: CardElement = elements[id] ?: return
        when (node) {
            is RaftLinkCardV2Element.Button -> found += node
            is CardStack -> node.childIds.forEach { walk(it, depth + 1) }
            else -> Unit
        }
    }
    walk(root, 0)
    return found
}
