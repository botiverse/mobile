package build.raft.designsystem.vcase

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftQuote
import build.raft.designsystem.components.RaftSiteDomain
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import dev.vcase.VCase

/**
 * [RaftQuote] (raft-ui 0.107.4 Quote): one line, the writer's line breaks and blank line, a long
 * paragraph that wraps, a word too long for the line, and the quote at the size of the text
 * around it (callout, footnote) under a line of that text.
 */
@VCase("ds.quote.gallery")
@Composable
fun QuoteGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Caption("One line, body")
        CanvasSurface(padded = true) {
            RaftQuote("Can we ship the sync fix today?")
        }
        Caption("The writer's line breaks")
        CanvasSurface(padded = true) {
            RaftQuote("First, pull the latest main.\nThen run the migration.\n\nPing me if it fails.")
        }
        Caption("Wraps to its line")
        CanvasSurface(padded = true) {
            RaftQuote(
                "The quote takes its whole line and wraps like the text around it, so a long " +
                    "paragraph someone wrote stays readable beside the bar.",
            )
        }
        Caption("A word too long for the line")
        CanvasSurface(padded = true) {
            RaftQuote("See botiverse-mobile-sync-staging-environment-configuration-reference")
        }
        Caption("Takes the surrounding size: callout, footnote")
        CanvasSurface(padded = true) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftText("Artin wrote:", style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundMuted)
                RaftQuote("Looks good.\nMerge it.", style = RaftTheme.typography.callout)
                RaftText("From the thread:", style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
                RaftQuote("Two lines\nat footnote size.", style = RaftTheme.typography.footnote)
            }
        }
    }
}

/**
 * [RaftSiteDomain] (raft-ui 0.107.4 SiteDomain): a domain that fits (starts at the left), one with
 * a port, a punycode domain, and a long look-alike domain cut at its start so its real end shows,
 * at the web panel bar's callout 500 and a tab row's muted caption, and inside a column sized by
 * its intrinsic width, as a menu is.
 */
@VCase("ds.site-domain.gallery")
@Composable
fun SiteDomainGallery() {
    val callout = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Medium)
    Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Caption("Fits")
        CanvasSurface(padded = true) {
            RaftSiteDomain("example.com", style = callout, color = RaftTheme.colors.foreground)
        }
        Caption("With a port")
        CanvasSurface(padded = true) {
            RaftSiteDomain("localhost:3000", style = callout, color = RaftTheme.colors.foreground)
        }
        Caption("Internationalized (punycode)")
        CanvasSurface(padded = true) {
            RaftSiteDomain("xn--bcher-kva.example", style = callout, color = RaftTheme.colors.foreground)
        }
        Caption("Too long: loses its start")
        CanvasSurface(padded = true) {
            RaftSiteDomain(
                "accounts.google.com.sign-in.account-recovery.evil-example.net",
                style = callout,
                color = RaftTheme.colors.foreground,
            )
        }
        Caption("Too long, in a narrow slot, caption muted")
        CanvasSurface(padded = true) {
            Box(Modifier.width(120.dp)) {
                RaftSiteDomain(
                    "docs.staging.internal.botiverse.build:8443",
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }
        }
        Caption("Sized like a menu (IntrinsicSize.Max)")
        CanvasSurface(padded = true) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                RaftText("Open in browser", style = RaftTheme.typography.callout)
                RaftSiteDomain("github.com", style = RaftTheme.typography.caption, color = RaftTheme.colors.foregroundMuted)
            }
        }
    }
}
