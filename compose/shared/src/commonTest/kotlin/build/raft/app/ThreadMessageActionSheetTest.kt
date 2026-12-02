package build.raft.app

import build.raft.app.thread.ThreadMessageSheetActionsDetents
import build.raft.app.thread.ThreadMessageSheetDetent
import build.raft.app.thread.ThreadMessageSheetSubPageDetents
import build.raft.app.thread.threadMessageUsesBottomSheet
import build.raft.designsystem.components.RaftDrawerDetent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThreadMessageActionSheetTest {

    @Test
    fun detentsAreTheWebSheetSnapPoints() {
        // web messageActionSheetModel.ts: MESSAGE_ACTION_SHEET_SNAP_POINTS = [0.48, 0.72, 1] in an 82dvh drawer.
        assertEquals(RaftDrawerDetent.Fraction(0.48f), ThreadMessageSheetDetent.Compact.detent)
        assertEquals(RaftDrawerDetent.Fraction(0.72f), ThreadMessageSheetDetent.Expanded.detent)
        assertEquals(RaftDrawerDetent.Default, ThreadMessageSheetDetent.Full.detent)
        assertEquals(
            listOf(RaftDrawerDetent.Fraction(0.48f), RaftDrawerDetent.Fraction(0.72f), RaftDrawerDetent.Fraction(0.82f)),
            ThreadMessageSheetActionsDetents,
        )
        // MESSAGE_ACTION_SHEET_SUBVIEW_SNAP_POINTS: a sub-page stays at the full height.
        assertEquals(listOf(RaftDrawerDetent.Default), ThreadMessageSheetSubPageDetents)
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
