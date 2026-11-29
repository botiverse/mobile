package build.raft.app

import build.raft.app.thread.SheetCompactMaxFraction
import build.raft.app.thread.SheetExpandedFraction
import build.raft.app.thread.SheetFullFraction
import build.raft.app.thread.ThreadMessageSheetSettle
import build.raft.app.thread.ThreadMessageSheetTapConfirmMillis
import build.raft.app.thread.threadMessageActionSheetNaturalContentHeightDp
import build.raft.app.thread.threadMessageSheetDetentHeights
import build.raft.app.thread.threadMessageSheetSettle
import build.raft.app.thread.threadMessageSheetTapConfirmDelayMillis
import build.raft.app.thread.threadMessageUsesBottomSheet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadMessageActionSheetTest {

    @Test
    fun settleStepsAcrossThreeDetentsAndDismiss() {
        val detents = threadMessageSheetDetentHeights(maxHeightPx = 1000f)
        val compact = detents.compactPx
        val expanded = detents.expandedPx
        val full = detents.fullPx
        val fling = 400f

        assertEquals(660f, compact)
        assertEquals(800f, expanded)
        assertEquals(940f, full)

        // Fling up from Compact -> Expanded, from Expanded -> Full, at Full -> stays Full.
        assertEquals(
            ThreadMessageSheetSettle.Expanded,
            threadMessageSheetSettle(compact, velocityDown = -600f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Full,
            threadMessageSheetSettle(expanded, velocityDown = -600f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Full,
            threadMessageSheetSettle(full, velocityDown = -600f, compact, expanded, full, fling),
        )

        // Fling down steps down one stop at a time: Full -> Expanded -> Compact -> Dismiss.
        assertEquals(
            ThreadMessageSheetSettle.Expanded,
            threadMessageSheetSettle(full, velocityDown = 600f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Compact,
            threadMessageSheetSettle(expanded, velocityDown = 600f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Dismiss,
            threadMessageSheetSettle(compact, velocityDown = 600f, compact, expanded, full, fling),
        )

        // Slow release snaps to nearest stop.
        assertEquals(
            ThreadMessageSheetSettle.Dismiss,
            threadMessageSheetSettle(250f, velocityDown = 0f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Compact,
            threadMessageSheetSettle(550f, velocityDown = 0f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Expanded,
            threadMessageSheetSettle(770f, velocityDown = 0f, compact, expanded, full, fling),
        )
        assertEquals(
            ThreadMessageSheetSettle.Full,
            threadMessageSheetSettle(890f, velocityDown = 0f, compact, expanded, full, fling),
        )
    }

    @Test
    fun compactDetentScalesToNaturalContentHeightUpToSixtySixPercentCeiling() {
        val viewportDp = 840f
        val navInsetDp = 24f

        // Typical 10-action phone menu (4 groups -> 3 group dividers + quick reaction bar):
        // opens comfortably taller than legacy 48% so all common rows fit without bottom slicing.
        val typicalGroups = listOf("thread", "task", "copy", "copy", "copy", "copy", "copy", "copy", "personal", "personal")
        val typicalHeight =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = typicalGroups,
                showReactionActions = true,
            ) + navInsetDp
        val typicalDetents = threadMessageSheetDetentHeights(viewportDp, preferredCompactPx = typicalHeight)
        assertTrue(
            typicalDetents.compactPx > viewportDp * 0.48f,
            "typical 10-action menu should open taller than legacy 48%: compact=${typicalDetents.compactPx}",
        )
        assertTrue(
            typicalDetents.compactPx <= viewportDp * SheetCompactMaxFraction,
            "compact must not exceed 66% ceiling: compact=${typicalDetents.compactPx}",
        )
        assertEquals(typicalHeight, typicalDetents.compactPx)
        assertEquals(viewportDp * SheetExpandedFraction, typicalDetents.expandedPx)
        assertEquals(viewportDp * SheetFullFraction, typicalDetents.fullPx)

        // Very short 2-action local menu wraps snugly instead of leaving blank space below.
        val shortHeight =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "destructive"),
                showReactionActions = false,
            ) + navInsetDp
        val shortDetents = threadMessageSheetDetentHeights(viewportDp, preferredCompactPx = shortHeight)
        assertEquals(shortHeight, shortDetents.compactPx)
        assertTrue(shortDetents.compactPx < viewportDp * 0.35f, "short menu stays compact: ${shortDetents.compactPx}")

        // Huge menu with link section + 14 actions caps cleanly at 66% and preserves 3-detent ordering.
        val hugeGroups =
            listOf("thread", "thread", "thread", "task", "copy", "copy", "copy", "copy", "copy", "copy", "copy", "personal", "personal", "context")
        val hugeHeight =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = hugeGroups,
                showReactionActions = true,
                linkActionCount = 4,
                twoLineActionCount = 1,
            ) + navInsetDp
        assertTrue(hugeHeight > viewportDp * SheetCompactMaxFraction)
        val hugeDetents = threadMessageSheetDetentHeights(viewportDp, preferredCompactPx = hugeHeight)
        assertEquals(viewportDp * SheetCompactMaxFraction, hugeDetents.compactPx)
        assertTrue(hugeDetents.compactPx < hugeDetents.expandedPx)
        assertTrue(hugeDetents.expandedPx < hugeDetents.fullPx)
    }

    @Test
    fun naturalContentHeightAccountsForOptionalSectionsAndTwoLineDescriptions() {
        val base =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "copy"),
                showReactionActions = false,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        val withDivider =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "personal"),
                showReactionActions = false,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        assertEquals(9f, withDivider - base)

        val withReactions =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "copy"),
                showReactionActions = true,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        assertEquals(61f, withReactions - base)

        val withDescription =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "copy"),
                showReactionActions = false,
                twoLineActionCount = 1,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        assertEquals(18f, withDescription - base)

        val withLink =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "copy"),
                showReactionActions = false,
                linkActionCount = 3,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        // URL row (28) + 3 link rows (3 * 36 = 108) + trailing separator (9) = 145dp.
        assertEquals(145f, withLink - base)

        val withInlineDelete =
            threadMessageActionSheetNaturalContentHeightDp(
                actionGroups = listOf("copy", "copy"),
                showReactionActions = false,
                showInlineDeleteConfirm = true,
                rowHeightDp = 36f,
                descriptionExtraHeightDp = 18f,
                grabHandleHeightDp = 16f,
                separatorHeightDp = 9f,
                linkUrlRowHeightDp = 28f,
            )
        assertTrue(withInlineDelete > base + 100f)
    }

    @Test
    fun tapConfirmDelayHoldsBrieflyForDismissingActionsAndSkipsInPlaceOrReducedMotion() {
        assertEquals(
            ThreadMessageSheetTapConfirmMillis,
            threadMessageSheetTapConfirmDelayMillis(
                dismissOnSelect = true,
                staysInSheet = false,
                reducedMotion = false,
            ),
        )
        assertEquals(
            0L,
            threadMessageSheetTapConfirmDelayMillis(
                dismissOnSelect = false,
                staysInSheet = false,
                reducedMotion = false,
            ),
        )
        assertEquals(
            0L,
            threadMessageSheetTapConfirmDelayMillis(
                dismissOnSelect = true,
                staysInSheet = true,
                reducedMotion = false,
            ),
        )
        assertEquals(
            0L,
            threadMessageSheetTapConfirmDelayMillis(
                dismissOnSelect = true,
                staysInSheet = false,
                reducedMotion = true,
            ),
        )
        assertEquals(
            0L,
            threadMessageSheetTapConfirmDelayMillis(
                dismissOnSelect = true,
                staysInSheet = false,
                reducedMotion = false,
                confirmDelayMillis = 0L,
            ),
        )
    }

    @Test
    fun routingUsesBottomSheetOnPhoneTouchAndPopoverOnWideDesktopMouse() {
        assertTrue(threadMessageUsesBottomSheet(wide = false, coarsePointer = true, fromLongPress = true))
        assertTrue(threadMessageUsesBottomSheet(wide = false, coarsePointer = false, fromLongPress = false))
        assertTrue(threadMessageUsesBottomSheet(wide = true, coarsePointer = true, fromLongPress = false))
        assertTrue(threadMessageUsesBottomSheet(wide = true, coarsePointer = false, fromLongPress = true))
        assertFalse(threadMessageUsesBottomSheet(wide = true, coarsePointer = false, fromLongPress = false))
    }

    @Test
    fun nativeTextSelectionStateUpdatesReactivelyAndFallsBackToReader() {
        val selection = RaftNativeTextSelection()
        assertEquals("", selection.selectedTextState)
        assertEquals("", selection.selectedText())

        selection.updateSelectedText("hello world")
        assertEquals("hello world", selection.selectedTextState)
        assertEquals("hello world", selection.selectedText())

        selection.reader = { "live slice" }
        assertEquals("live slice", selection.selectedText())

        selection.updateSelectedText("")
        assertEquals("", selection.selectedTextState)
    }
}
