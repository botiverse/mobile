package build.raft.app

import build.raft.app.thread.ThreadMessageSheetActionsDetents
import build.raft.app.thread.ThreadMessageSheetDetent
import build.raft.app.thread.ThreadMessageSheetSubPageDetents
import build.raft.app.thread.threadMessageSheetCompactPx
import build.raft.app.thread.threadMessageUsesBottomSheet
import build.raft.designsystem.components.RaftDrawerDetent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThreadMessageActionSheetTest {

    @Test
    fun detentsAreTheWebSheetSnapPoints() {
        // web messageActionSheetModel.ts (slock #17990): Compact (fitted; the 66% cap until measured)
        // and Full (1, the drawer's 82dvh). The App's old 0.72 stop is gone.
        assertEquals(RaftDrawerDetent.Fraction(0.66f), ThreadMessageSheetDetent.Compact.detent)
        assertEquals(RaftDrawerDetent.Default, ThreadMessageSheetDetent.Full.detent)
        assertEquals(listOf(RaftDrawerDetent.Fraction(0.66f), RaftDrawerDetent.Fraction(0.82f)), ThreadMessageSheetActionsDetents)
        // MESSAGE_ACTION_SHEET_SUBVIEW_SNAP_POINTS: a sub-page stays at the full height.
        assertEquals(listOf(RaftDrawerDetent.Default), ThreadMessageSheetSubPageDetents)
    }

    @Test
    fun compactFitsTheActions() {
        // web messageActionSheetCompactSnapPoint: unmeasured, the cap.
        assertNull(threadMessageSheetCompactPx(contentPx = 0f, rowMidsPx = emptyList(), windowPx = 800f))
        assertNull(threadMessageSheetCompactPx(contentPx = 300f, rowMidsPx = emptyList(), windowPx = 0f))
        // A short menu hugs its rows (rounded up to a whole px).
        assertEquals(301f, threadMessageSheetCompactPx(contentPx = 300.4f, rowMidsPx = listOf(40f, 84f), windowPx = 800f))
        // Exactly at the cap (floor(800 x 0.66) = 528) still shows whole.
        assertEquals(528f, threadMessageSheetCompactPx(contentPx = 528f, rowMidsPx = listOf(40f), windowPx = 800f))
        // A long one stops at the middle of the last row whose middle fits under the cap.
        val mids = (0 until 14).map { 60f + it * 44f } // 60, 104, ... 632
        assertEquals(500f, threadMessageSheetCompactPx(contentPx = 700f, rowMidsPx = mids, windowPx = 800f))
        // No row middle under the cap: the cap.
        assertEquals(528f, threadMessageSheetCompactPx(contentPx = 900f, rowMidsPx = listOf(600f), windowPx = 800f))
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
