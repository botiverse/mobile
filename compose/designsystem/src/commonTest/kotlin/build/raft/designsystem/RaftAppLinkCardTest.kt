package build.raft.designsystem

import build.raft.designsystem.components.RaftAppLinkCardDefaults
import build.raft.designsystem.components.RaftPreviewCardButton
import build.raft.designsystem.components.RaftPreviewCardButtonKind
import build.raft.designsystem.components.raftAppLinkCardButtonLayout
import build.raft.designsystem.components.raftAppLinkCardHostText
import build.raft.designsystem.components.raftPreviewCardButtonLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [build.raft.designsystem.components.RaftAppLinkCard]'s rules that need no drawing (raft-design #1010). */
class RaftAppLinkCardTest {
    private fun button(
        label: String,
        kind: RaftPreviewCardButtonKind,
        frameless: Boolean = false,
        opensItem: Boolean = false,
    ) = RaftPreviewCardButton(label, kind, onClick = {}, frameless = frameless, opensItem = opensItem)

    @Test
    fun theRowTakesTheAppsFirstTwoButtonsWhateverTheyDoButNeverAFramelessLinkToTheItem() {
        // The web's block card (botiverse/slock appLinkPreviewV3.behavior.test.tsx "a block card's buttons").
        val buttons =
            listOf(
                button("Open in Stamp", RaftPreviewCardButtonKind.Link, frameless = true, opensItem = true),
                button("Approve", RaftPreviewCardButtonKind.Execute),
                button("View changes", RaftPreviewCardButtonKind.Link, frameless = true),
                button("Refresh", RaftPreviewCardButtonKind.Read, frameless = true),
            )
        val layout = raftAppLinkCardButtonLayout(buttons)
        assertEquals(listOf("View changes", "Approve"), layout.row.map { it.label })
        assertEquals(listOf("Open in Stamp", "Refresh"), layout.more.map { it.label })
    }

    @Test
    fun blockCardShowsFirstBorderedOpenButtonInRowWhenFreeAndUnbordered() {
        // Vault's single bordered open button goes directly in the row (slock#20013 / #proj-apps:#178).
        val singleVault =
            raftAppLinkCardButtonLayout(
                listOf(button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true)),
            )
        assertEquals(listOf("Add the key in Vault"), singleVault.row.map { it.label })
        assertEquals(emptyList(), singleVault.more.map { it.label })

        // Ghost Refresh + bordered open -> [Refresh, Add the key in Vault] in the row, nothing in menu.
        val withRefresh =
            raftAppLinkCardButtonLayout(
                listOf(
                    button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                    button("Refresh", RaftPreviewCardButtonKind.Read, frameless = true),
                ),
            )
        assertEquals(listOf("Refresh", "Add the key in Vault"), withRefresh.row.map { it.label })
        assertEquals(emptyList(), withRefresh.more.map { it.label })

        // Only the first bordered open button enters the row when two exist.
        val twoBorderedOpens =
            raftAppLinkCardButtonLayout(
                listOf(
                    button("Primary open", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                    button("Secondary open", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                ),
            )
        assertEquals(listOf("Primary open"), twoBorderedOpens.row.map { it.label })
        assertEquals(listOf("Secondary open"), twoBorderedOpens.more.map { it.label })
    }

    @Test
    fun blockCardKeepsOpenButtonInMenuWhenRowAlreadyBorderedOrFullOrGhost() {
        // Ghost open stays in ⋯ even when the row has room.
        val ghostOnly =
            raftAppLinkCardButtonLayout(
                listOf(
                    button("Refresh", RaftPreviewCardButtonKind.Read, frameless = true),
                    button("Open in Stamp", RaftPreviewCardButtonKind.Link, frameless = true, opensItem = true),
                ),
            )
        assertEquals(listOf("Refresh"), ghostOnly.row.map { it.label })
        assertEquals(listOf("Open in Stamp"), ghostOnly.more.map { it.label })

        // Another bordered button in the row keeps bordered open in ⋯.
        val alreadyBordered =
            raftAppLinkCardButtonLayout(
                listOf(
                    button("Approve", RaftPreviewCardButtonKind.Execute, frameless = false),
                    button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                ),
            )
        assertEquals(listOf("Approve"), alreadyBordered.row.map { it.label })
        assertEquals(listOf("Add the key in Vault"), alreadyBordered.more.map { it.label })

        // Two buttons already fill the row -> bordered open stays in ⋯.
        val rowFull =
            raftAppLinkCardButtonLayout(
                listOf(
                    button("Refresh", RaftPreviewCardButtonKind.Read, frameless = true),
                    button("Details", RaftPreviewCardButtonKind.Link, frameless = true),
                    button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                ),
            )
        assertEquals(listOf("Refresh", "Details"), rowFull.row.map { it.label })
        assertEquals(listOf("Add the key in Vault"), rowFull.more.map { it.label })
    }

    @Test
    fun mobilePopupCardShowsBorderedOpenButtonWhenNoOtherBorderedActionAndSlotFree() {
        // Mobile popover passes linkTakesEmptyRow = false (ThreadAppLinkCardPopover).
        val singleVault =
            raftPreviewCardButtonLayout(
                listOf(button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true)),
                linkTakesEmptyRow = false,
            )
        assertEquals(listOf("Add the key in Vault"), singleVault.row.map { it.label })
        assertEquals(emptyList(), singleVault.more.map { it.label })

        // Ghost execute + bordered open -> both in row, bordered last.
        val ghostExecPlusOpen =
            raftPreviewCardButtonLayout(
                listOf(
                    button("Dismiss", RaftPreviewCardButtonKind.Execute, frameless = true),
                    button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                ),
                linkTakesEmptyRow = false,
            )
        assertEquals(listOf("Dismiss", "Add the key in Vault"), ghostExecPlusOpen.row.map { it.label })
        assertEquals(emptyList(), ghostExecPlusOpen.more.map { it.label })

        // Ghost open stays in ⋯ on mobile popup too.
        val ghostOpen =
            raftPreviewCardButtonLayout(
                listOf(button("Open in Stamp", RaftPreviewCardButtonKind.Link, frameless = true, opensItem = true)),
                linkTakesEmptyRow = false,
            )
        assertEquals(emptyList(), ghostOpen.row.map { it.label })
        assertEquals(listOf("Open in Stamp"), ghostOpen.more.map { it.label })

        // Bordered execute blocks bordered open from entering the row.
        val borderedExec =
            raftPreviewCardButtonLayout(
                listOf(
                    button("Approve", RaftPreviewCardButtonKind.Execute, frameless = false),
                    button("Add the key in Vault", RaftPreviewCardButtonKind.Link, frameless = false, opensItem = true),
                ),
                linkTakesEmptyRow = false,
            )
        assertEquals(listOf("Approve"), borderedExec.row.map { it.label })
        assertEquals(listOf("Add the key in Vault"), borderedExec.more.map { it.label })
    }

    @Test
    fun aHostTooLongForTheHeaderLosesItsStartNeverItsEnd() {
        assertEquals("stamp.build", raftAppLinkCardHostText("stamp.build"))
        val long = "login.review.preview.attacker-controlled-subdomain.example"
        val shown = raftAppLinkCardHostText(long)
        assertEquals(RaftAppLinkCardDefaults.HostMaxChars, shown.length)
        assertTrue(shown.startsWith("…"))
        assertTrue(long.endsWith(shown.drop(1)))
    }
}
