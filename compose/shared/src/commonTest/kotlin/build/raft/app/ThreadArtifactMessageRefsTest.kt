package build.raft.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import build.raft.app.data.ArtifactCardUnseen
import build.raft.app.data.ArtifactDeletedShown
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactSummaryAnswer
import build.raft.app.data.artifactWebUrl
import build.raft.app.links.planRaftMessageLinks
import build.raft.app.markdown.lucideIcon
import build.raft.app.resources.*
import build.raft.app.thread.ArtifactCardMenuAction
import build.raft.app.thread.ArtifactCardMenuItemSpec
import build.raft.app.thread.ArtifactCardMenuTags
import build.raft.app.thread.ArtifactCardUnseenMarks
import build.raft.app.thread.ArtifactFactPart
import build.raft.app.thread.ThreadArtifactMessageRef
import build.raft.app.thread.ThreadArtifactMessageRefsView
import build.raft.app.thread.artifactCardFactParts
import build.raft.app.thread.artifactKindFactParts
import build.raft.app.thread.artifactCardKeyboardMenuAnchorPx
import build.raft.app.thread.artifactCardMenuItems
import build.raft.app.thread.artifactCardOpensContextMenuForKey
import build.raft.app.thread.artifactCardOpensContextMenuForPointer
import build.raft.app.thread.artifactCardPointerMenuAnchorPx
import build.raft.app.thread.artifactMessageCardUnseenMarks
import build.raft.app.thread.cardOpenOpening
import build.raft.app.thread.commentsOpening
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.openTarget
import build.raft.app.thread.threadArtifactMessageRefsView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The cards under a message (web `ArtifactMessageRefs.tsx` `artifactLinkOf` + the default export,
 * `artifactFacts.ts` `formatArtifactFacts` / `formatArtifactCardFacts`; botiverse/slock staging
 * 84e41d9be).
 */
class ThreadArtifactMessageRefsTest {
    private val hosts = listOf("app.raft.build")
    private val a = "pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11"
    private val b = "pt_7f3c2a10-5b9e-4d61-8c2f-1a2b3c4d5e6f"
    private val c = "pt_11111111-2222-4333-8444-555555555555"

    private fun summary(
        id: String = a,
        kind: ArtifactKind = ArtifactKind.Html,
        version: Int = 4,
        pinned: Boolean = false,
        latestVersion: Int = 4,
        facts: ArtifactFacts = ArtifactFacts(sizeBytes = 2048),
    ) = ArtifactSummary(
        id = id,
        title = "Q3 report",
        description = null,
        kind = kind,
        version = version,
        pinned = pinned,
        latestVersion = latestVersion,
        home = ArtifactHome.Conversation("proj-workspace", dm = false),
        facts = facts,
    )

    private val deleted = ArtifactDeletedShown("Old plan", "Martin", "2026-10-30T10:00:00Z")

    @Test
    fun okAndDeletedAreDrawnInMessageOrderUnavailableAndFailedAddNothing() {
        val content =
            "First https://app.raft.build/artifacts/$b then https://app.raft.build/artifacts/$a/v/2, " +
                "hidden https://app.raft.build/artifacts/$c and https://app.raft.build/artifacts/pt_failed " +
                "and https://app.raft.build/artifacts/$b again"
        val targets = planRaftMessageLinks(content, hosts).objectTargets
        assertEquals(listOf(b, "$a;version=2", c, "pt_failed"), targets.map { it.key }, "each reference once, in order")
        val pinned = summary(version = 2, pinned = true)
        val view =
            threadArtifactMessageRefsView(
                targets,
                mapOf(
                    b to ArtifactSummaryAnswer.Deleted(deleted),
                    "$a;version=2" to ArtifactSummaryAnswer.Ok(pinned),
                    c to ArtifactSummaryAnswer.Unavailable,
                    "pt_failed" to ArtifactSummaryAnswer.Failed,
                ),
            )
        val refs = assertIs<ThreadArtifactMessageRefsView.Cards>(view).refs
        assertEquals(2, refs.size)
        assertEquals(deleted, assertIs<ThreadArtifactMessageRef.Deleted>(refs[0]).deleted)
        val card = assertIs<ThreadArtifactMessageRef.Card>(refs[1])
        assertEquals(pinned, card.summary)
        assertEquals("$a@2#1", card.key)
        assertEquals(ArtifactLinkTarget(a, 2), card.summary.openTarget(), "a pinned card opens its version")
    }

    @Test
    fun anUnpinnedCardOpensTheLatest() {
        assertEquals(ArtifactLinkTarget(a, null), summary(version = 4).openTarget())
    }

    @Test
    fun aPinnedCardBehindTheLatestSaysSoFirst() {
        assertEquals(
            listOf(ArtifactFactPart.LatestIs(5), ArtifactFactPart.Pages(2)),
            artifactCardFactParts(summary(kind = ArtifactKind.Pdf, version = 3, pinned = true, latestVersion = 5, facts = ArtifactFacts(pages = 2))),
        )
        assertEquals(listOf(ArtifactFactPart.LatestIs(5)), artifactCardFactParts(summary(version = 3, pinned = true, latestVersion = 5)))
        assertEquals(emptyList(), artifactCardFactParts(summary(version = 3, pinned = false, latestVersion = 5)), "unpinned shows the latest")
    }

    @Test
    fun feedArtifactUsesFeedBadgeFileTextIconAndNoRawSizeFact() {
        assertEquals(ArtifactKind.Feed, ArtifactKind.fromWire("feed"))
        assertEquals("FEED", ArtifactKind.Feed.badge)
        assertEquals(RaftLucideIconName.FileText, ArtifactKind.Feed.lucideIcon())
        assertEquals(RaftArtifactSplashIcon.Doc, raftArtifactSplashIcon(ArtifactKind.Feed))
        assertEquals(
            emptyList(),
            artifactKindFactParts(summary(kind = ArtifactKind.Feed, facts = ArtifactFacts(sizeBytes = 2048))),
        )
        assertEquals(
            listOf(ArtifactFactPart.LatestIs(5)),
            artifactCardFactParts(summary(kind = ArtifactKind.Feed, version = 2, pinned = true, latestVersion = 5, facts = ArtifactFacts(sizeBytes = 2048))),
        )
    }

    @Test
    fun artifactCardMenuItemsMatchMobileOrderIconsAndSeparatorWithoutSettle() {
        val items = artifactCardMenuItems()
        assertEquals(
            listOf(
                ArtifactCardMenuItemSpec(
                    action = ArtifactCardMenuAction.Open,
                    label = Res.string.common_open,
                    icon = RaftLucideIconName.PanelRightOpen,
                    testTag = ArtifactCardMenuTags.Open,
                    dividerBefore = false,
                ),
                ArtifactCardMenuItemSpec(
                    action = ArtifactCardMenuAction.CopyLink,
                    label = Res.string.artifacts_menu_copy_link,
                    icon = RaftLucideIconName.Link,
                    testTag = ArtifactCardMenuTags.CopyLink,
                    dividerBefore = true,
                ),
            ),
            items,
        )

        val withUnfollow = artifactCardMenuItems(following = true, showFollow = true)
        assertEquals(
            listOf(ArtifactCardMenuAction.Open, ArtifactCardMenuAction.CopyLink, ArtifactCardMenuAction.Follow),
            withUnfollow.map { it.action },
        )
        assertEquals(Res.string.artifacts_menu_unfollow, withUnfollow[2].label)
        assertEquals(RaftLucideIconName.UnfollowArtifact, withUnfollow[2].icon)
        assertFalse(withUnfollow[2].dividerBefore, "Follow/Unfollow shares the Copy link group without a separator")
        assertTrue(withUnfollow[2].enabled)

        val withPendingFollow = artifactCardMenuItems(following = false, showFollow = true, followPending = true)
        assertEquals(Res.string.artifacts_menu_follow, withPendingFollow[2].label)
        assertEquals(RaftLucideIconName.FollowArtifact, withPendingFollow[2].icon)
        assertFalse(withPendingFollow[2].enabled)

        // Unknown following state or showFollow = false omits the Follow item.
        assertEquals(2, artifactCardMenuItems(following = null, showFollow = true).size)
        assertEquals(2, artifactCardMenuItems(following = true, showFollow = false).size)

        // When multi-scene standalone Artifact windows are supported (#proj-mobile:#742),
        // "Open in new window" sits right under "Open" in the top group before the Copy link separator.
        val withNewWindow = artifactCardMenuItems(following = true, showFollow = true, showOpenInNewWindow = true)
        assertEquals(
            listOf(
                ArtifactCardMenuAction.Open,
                ArtifactCardMenuAction.OpenInNewWindow,
                ArtifactCardMenuAction.CopyLink,
                ArtifactCardMenuAction.Follow,
            ),
            withNewWindow.map { it.action },
        )
        assertEquals(Res.string.artifacts_card_open_in_new_window, withNewWindow[1].label)
        assertEquals(RaftLucideIconName.ExternalLink, withNewWindow[1].icon)
        assertEquals(ArtifactCardMenuTags.OpenInNewWindow, withNewWindow[1].testTag)
        assertFalse(withNewWindow[1].dividerBefore, "Open in new window shares the top Open group")
        assertTrue(withNewWindow[2].dividerBefore, "Separator remains before Copy link")
    }

    @Test
    fun artifactCardContextMenuPointerAndKeyboardGatesFollowWebRules() {
        assertTrue(artifactCardOpensContextMenuForPointer(PointerType.Mouse, secondaryButtonPressed = true, pressStarted = true, menuEnabled = true))
        assertTrue(artifactCardOpensContextMenuForPointer(PointerType.Stylus, secondaryButtonPressed = true, pressStarted = true, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForPointer(PointerType.Touch, secondaryButtonPressed = true, pressStarted = true, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForPointer(PointerType.Mouse, secondaryButtonPressed = false, pressStarted = true, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForPointer(PointerType.Mouse, secondaryButtonPressed = true, pressStarted = false, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForPointer(PointerType.Mouse, secondaryButtonPressed = true, pressStarted = true, menuEnabled = false))
        assertFalse(
            artifactCardOpensContextMenuForPointer(
                PointerType.Mouse,
                secondaryButtonPressed = true,
                pressStarted = true,
                menuEnabled = true,
                hasTextSelectionInCard = true,
            ),
        )

        assertTrue(artifactCardOpensContextMenuForKey(KeyEventType.KeyDown, Key.Menu, shiftPressed = false, menuEnabled = true))
        assertTrue(artifactCardOpensContextMenuForKey(KeyEventType.KeyDown, Key.F10, shiftPressed = true, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForKey(KeyEventType.KeyDown, Key.F10, shiftPressed = false, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForKey(KeyEventType.KeyUp, Key.Menu, shiftPressed = false, menuEnabled = true))
        assertFalse(artifactCardOpensContextMenuForKey(KeyEventType.KeyDown, Key.Menu, shiftPressed = false, menuEnabled = false))
    }

    @Test
    fun artifactCardMenuAnchorsClampInsideCardAndCopyLinkFollowsPinnedTarget() {
        assertEquals(IntOffset(12, 34), artifactCardPointerMenuAnchorPx(Offset(12.2f, 33.8f), IntSize(200, 100)))
        assertEquals(IntOffset(199, 0), artifactCardPointerMenuAnchorPx(Offset(250f, -10f), IntSize(200, 100)))
        assertEquals(IntOffset(24, 24), artifactCardKeyboardMenuAnchorPx(IntSize(200, 100), insetPx = 24))
        assertEquals(IntOffset(10, 8), artifactCardKeyboardMenuAnchorPx(IntSize(20, 16), insetPx = 24))

        assertEquals(
            "https://staging.raft.build/artifacts/$a",
            artifactWebUrl("https://staging.raft.build", summary(version = 4, pinned = false).openTarget()),
        )
        assertEquals(
            "https://staging.raft.build/artifacts/$a/v/2",
            artifactWebUrl("https://staging.raft.build", summary(version = 2, pinned = true).openTarget()),
        )
    }

    @Test
    fun unseenMarksAndCommentOpeningsFollowWebRules() {
        val unpinnedWithUnseen =
            summary(pinned = false).copy(
                commentCount = 2,
                unseen = ArtifactCardUnseen(newerVersion = true, newComments = 5, firstNewComment = "c_first-1"),
            )
        assertEquals(
            ArtifactCardUnseenMarks(newerVersion = true, newComments = 2),
            artifactMessageCardUnseenMarks(unpinnedWithUnseen, preview = false),
            "newComments clamps to commentCount",
        )
        assertEquals(
            ArtifactCardUnseenMarks(newerVersion = false, newComments = 0),
            artifactMessageCardUnseenMarks(unpinnedWithUnseen, preview = true),
            "preview cards show no news",
        )
        assertEquals(
            RaftArtifactViewerOpening(panel = "comments", commentId = "c_first-1"),
            unpinnedWithUnseen.cardOpenOpening(),
        )
        assertEquals(
            RaftArtifactViewerOpening(panel = "comments", commentId = "c_first-1"),
            unpinnedWithUnseen.commentsOpening(),
        )

        val pinnedWithUnseen = unpinnedWithUnseen.copy(pinned = true)
        assertEquals(
            ArtifactCardUnseenMarks(newerVersion = false, newComments = 2),
            artifactMessageCardUnseenMarks(pinnedWithUnseen, preview = false),
            "pinned cards suppress newerVersion",
        )

        val seenCard = summary().copy(commentCount = 3, unseen = null)
        assertTrue(artifactMessageCardUnseenMarks(seenCard, preview = false).isEmpty)
        assertNull(seenCard.cardOpenOpening())
        assertEquals(RaftArtifactViewerOpening(panel = "comments", commentId = null), seenCard.commentsOpening())

        // Malformed firstNewComment does not open comments on plain card-body tap and is stripped on comment-count tap.
        val malformedCommentCard =
            summary().copy(
                commentCount = 2,
                unseen = ArtifactCardUnseen(newerVersion = false, newComments = 1, firstNewComment = "javascript:alert(1)"),
            )
        assertNull(malformedCommentCard.cardOpenOpening())
        assertEquals(RaftArtifactViewerOpening(panel = "comments", commentId = null), malformedCommentCard.commentsOpening())
    }
}
