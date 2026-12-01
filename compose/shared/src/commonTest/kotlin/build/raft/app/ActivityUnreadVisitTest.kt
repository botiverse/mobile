package build.raft.app

import build.raft.app.data.SharedActivityIntent
import build.raft.app.settings.appShellActiveChildPagerTab
import build.raft.app.settings.appShellChildTabContentActive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * mobile #499 (artin): in Activity › Unread an opened row stays listed, read, when the user comes back,
 * as on the web (`activityVisit`: the opened conversation is part of the visit). On a phone the
 * conversation is a page pushed over the Activity tab, which hides the list: that is a cover
 * ([SharedActivityIntent.SurfaceCovered], the rows stay), not the end of the visit
 * ([SharedActivityIntent.SurfaceHidden], they go). The visit ends when another tab is selected.
 */
class ActivityUnreadVisitTest {
    private data class Step(val selectedTab: String, val parentVisible: Boolean)

    /** What the panel tells the store along [steps], as the shell computes `active` / `visitActive`. */
    private fun intentsAlong(steps: List<Step>): List<SharedActivityIntent> {
        fun active(step: Step) =
            appShellChildTabContentActive(
                parentVisible = step.parentVisible,
                placedActive = appShellActiveChildPagerTab(step.selectedTab) == "activity",
            )
        fun visitActive(step: Step) = step.selectedTab == "activity"
        val activeEdge = ActivityTabEntryRefreshEdge(initiallyActive = active(steps.first()))
        val visitEdge = ActivityVisitEndEdge()
        val intents = mutableListOf<SharedActivityIntent>()
        steps.drop(1).forEach { step ->
            when (activeEdge.onActiveChanged(active(step))) {
                ActivityTabActiveEdge.Entered -> {
                    visitEdge.onEntered()
                    intents += SharedActivityIntent.Refresh
                }
                ActivityTabActiveEdge.Left -> intents += visitEdge.onLeft(visitActive(step))
                ActivityTabActiveEdge.None -> Unit
            }
            if (visitEdge.onVisitActiveChanged(visitActive(step))) intents += SharedActivityIntent.SurfaceHidden
        }
        return intents
    }

    @Test
    fun aConversationPushedOverTheTabCoversTheListWithoutEndingTheVisit() {
        val onList = Step("activity", parentVisible = true)
        val conversationOpen = Step("activity", parentVisible = false)
        assertEquals(
            listOf(SharedActivityIntent.SurfaceCovered, SharedActivityIntent.Refresh),
            intentsAlong(listOf(onList, conversationOpen, onList)),
            "open a row, then Back",
        )
    }

    @Test
    fun leavingTheTabEndsTheVisit() {
        val onList = Step("activity", parentVisible = true)
        assertEquals(
            listOf(SharedActivityIntent.SurfaceHidden, SharedActivityIntent.Refresh),
            intentsAlong(listOf(onList, Step("home", parentVisible = true), onList)),
            "switch to Home and back",
        )
        // Covered first, then another tab: the visit still ends.
        assertEquals(
            listOf(SharedActivityIntent.SurfaceCovered, SharedActivityIntent.SurfaceHidden),
            intentsAlong(listOf(onList, Step("activity", parentVisible = false), Step("home", parentVisible = true))),
            "covered, then Home",
        )
    }

    @Test
    fun theLeftIntentFollowsTheVisit() {
        assertEquals(SharedActivityIntent.SurfaceCovered, activitySurfaceLeftIntent(visitActive = true))
        assertEquals(SharedActivityIntent.SurfaceHidden, activitySurfaceLeftIntent(visitActive = false))
    }
}
