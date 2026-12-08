package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.resources.Res
import build.raft.app.resources.stringResource
import build.raft.app.resources.thread_message_loading_full
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActivityPreviewSeedLoadingRevealDelayMs
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies `#6487` / `#proj-mobile:#269`: revealing the delayed refresh spinner at 250ms on an
 * untruncated Activity preview seed (`activityPreviewSeed = true`) and clearing it when canonical
 * hydration finishes never shifts the message row's height (0px delta on full, continuation, and
 * right-aligned own rows).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadMessageSeedRefreshRowHeightUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun delayedSeedRefreshSpinnerDoesNotChangeFullRowHeight() =
        runRobolectricComposeUiTest {
            assertZeroHeightShiftAcrossRevealAndHydration(
                continuation = false,
                alignOwnMessageRight = false,
            )
        }

    @Test
    fun delayedSeedRefreshSpinnerDoesNotChangeContinuationRowHeight() =
        runRobolectricComposeUiTest {
            assertZeroHeightShiftAcrossRevealAndHydration(
                continuation = true,
                alignOwnMessageRight = false,
            )
        }

    @Test
    fun delayedSeedRefreshSpinnerDoesNotChangeRightAlignedOwnRowHeight() =
        runRobolectricComposeUiTest {
            assertZeroHeightShiftAcrossRevealAndHydration(
                continuation = false,
                alignOwnMessageRight = true,
            )
        }

    private fun ComposeUiTest.assertZeroHeightShiftAcrossRevealAndHydration(
        continuation: Boolean,
        alignOwnMessageRight: Boolean,
    ) {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        var activityPreviewSeed by mutableStateOf(true)
        var activityPreviewRefreshing by mutableStateOf(true)
        var loadingLabel = ""

        mainClock.autoAdvance = false
        setContent {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftSpinnerStillStep provides 0,
            ) {
                RaftTheme(appearance = RaftAppearance.Light) {
                    loadingLabel = stringResource(Res.string.thread_message_loading_full)
                    Box(Modifier.fillMaxWidth().testTag(ROW)) {
                        ThreadMessageCard(
                            message =
                                RaftThreadMessageItem(
                                    id = "seed-height-1",
                                    authorId = "agent-lagoon",
                                    authorName = "Lagoon",
                                    authorKind = "agent",
                                    isOwn = alignOwnMessageRight,
                                    avatarLabel = "L",
                                    timestampLabel = "2026-12-05T15:15:00Z",
                                    body = "Prepared a feedback draft for you",
                                    activityPreviewSeed = activityPreviewSeed,
                                    activityPreviewTruncated = false,
                                ),
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            alignOwnMessageRight = alignOwnMessageRight,
                            compactConsecutiveMessages = continuation,
                            suppressRepeatedAuthor = continuation,
                            timestampLabel = "3:15 PM",
                            compactTimestampLabel = "15:15",
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = {},
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            activityPreviewRefreshing = activityPreviewRefreshing,
                            activityPreviewRefreshRevealDelayMs = ThreadActivityPreviewSeedLoadingRevealDelayMs,
                        )
                    }
                }
            }
        }
        mainClock.advanceTimeByFrame()

        assertTrue(loadingLabel.isNotEmpty(), "loading contentDescription must resolve")
        val initialHeight = onNodeWithTag(ROW).fetchSemanticsNode().size.height
        assertTrue(initialHeight > 0, "row must measure a positive height")
        assertEquals(
            0,
            onAllNodesWithContentDescription(loadingLabel, useUnmergedTree = true).fetchSemanticsNodes().size,
            "spinner stays hidden before the 250ms reveal delay",
        )

        // Advance past the 250ms reveal delay: spinner appears with 0px row height shift.
        mainClock.advanceTimeBy(ThreadActivityPreviewSeedLoadingRevealDelayMs + 50L)
        mainClock.advanceTimeByFrame()
        assertEquals(
            1,
            onAllNodesWithContentDescription(loadingLabel, useUnmergedTree = true).fetchSemanticsNodes().size,
            "spinner reveals after 250ms while canonical refresh is still in flight",
        )
        assertEquals(
            initialHeight,
            onNodeWithTag(ROW).fetchSemanticsNode().size.height,
            "revealing the delayed seed spinner must not change row height",
        )

        // Canonical hydration completes: spinner disappears with 0px row height shift.
        runOnUiThread {
            activityPreviewSeed = false
            activityPreviewRefreshing = false
            Snapshot.sendApplyNotifications()
        }
        mainClock.advanceTimeByFrame()
        assertEquals(
            0,
            onAllNodesWithContentDescription(loadingLabel, useUnmergedTree = true).fetchSemanticsNodes().size,
            "spinner disappears once canonical hydration finishes",
        )
        assertEquals(
            initialHeight,
            onNodeWithTag(ROW).fetchSemanticsNode().size.height,
            "clearing the seed spinner on hydration must not change row height",
        )
    }

    private companion object {
        const val ROW = "seed-refresh-height-row"
    }
}
