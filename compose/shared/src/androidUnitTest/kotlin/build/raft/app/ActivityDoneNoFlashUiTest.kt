package build.raft.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivityPresentationStore
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #224 (artin's video, frames 120 / 179 / 236): after a Done, the row Done'd before it drew again for one
 * frame. Drives the real [SharedActivityList] frame by frame with a Store that, like the real one, applies
 * a Done one frame after it is sent, and checks every frame's laid-out rows: a Done row never comes back,
 * and Undo still brings the waiting one back.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class ActivityDoneNoFlashUiTest {
    @get:Rule val activities = RobolectricComposeActivityRule()

    private val timeContext =
        RaftTimeContext(localOffsetMinutes = 0, timeFormat = "24h")
            .refreshedAt(parseRaftTimestampEpochMillisOrNull("2026-11-05T12:00:00Z")!!)

    private fun row(key: String, at: String) =
        InboxItem(
            key = key,
            kind = InboxItemKind.Channel,
            channelId = ChannelId(key),
            channelName = key,
            lastMessageId = MessageId("$key-m1"),
            lastMessagePreview = "Preview of $key",
            lastMessageAt = at,
            latestActivityAt = at,
        )

    private fun threadRow(key: String, at: String) =
        row(key, at).copy(
            kind = InboxItemKind.Thread,
            threadChannelId = ChannelId("thread-$key"),
            parentChannelId = ChannelId("parent-$key"),
            parentMessageId = MessageId("parent-msg-$key"),
            isFollowing = true,
            unreadCount = 1,
        )

    private val rows = (0 until 6).map { index -> row("row$index", "2026-11-05T%02d:00:00Z".format(11 - index)) }
    private val threadRows = (0 until 4).map { index -> threadRow("row$index", "2026-11-05T%02d:00:00Z".format(11 - index)) }

    /** The Store: its list, and the Dones / Unfollows sent but not applied yet (applied on the next frame). */
    private class FakeStore(val items: MutableState<List<InboxItem>>) {
        val sentDone = mutableListOf<String>()
        val unapplied = mutableListOf<String>()
        val sentUnfollow = mutableListOf<String>()
        val unappliedUnfollow = mutableListOf<SharedActivityIntent.UnfollowThread>()

        fun onIntent(intent: SharedActivityIntent) {
            if (intent is SharedActivityIntent.MarkDone) {
                sentDone += intent.item.key
                unapplied += intent.item.key
            } else if (intent is SharedActivityIntent.UnfollowThread) {
                sentUnfollow += intent.item.key
                unappliedUnfollow += intent
            }
        }

        fun applyPending() {
            if (unapplied.isNotEmpty()) {
                items.value = items.value.filterNot { it.key in unapplied }
                unapplied.clear()
            }
            if (unappliedUnfollow.isNotEmpty()) {
                val unfollowingKeys = unappliedUnfollow.mapTo(HashSet()) { it.item.key }
                items.value =
                    items.value.map { existing ->
                        if (existing.key in unfollowingKeys) {
                            existing.copy(isFollowing = false, unreadCount = 0)
                        } else {
                            existing
                        }
                    }
                unappliedUnfollow.clear()
            }
        }

        fun failUnfollow(key: String, callback: ((Boolean) -> Unit)? = null) {
            items.value =
                items.value.map { existing ->
                    if (existing.key == key) existing.copy(isFollowing = true, unreadCount = 1) else existing
                }
            callback?.invoke(false)
        }
    }

    private class Harness(val store: FakeStore, val listState: LazyListState)

    private fun ComposeUiTest.mount(initialRows: List<InboxItem> = rows): Harness {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val harness = Harness(FakeStore(mutableStateOf(initialRows)), LazyListState())
        val presentation = SharedActivityPresentationStore()
        mainClock.autoAdvance = false
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(appearance = RaftAppearance.Light) {
                    SharedActivityList(
                        active = true,
                        snapshot = InboxSnapshot(server = ServerSummary(ServerId("server-1"), "server-1"), items = harness.store.items.value),
                        selectedFilter = InboxFilter.All,
                        senderProfiles = emptyMap(),
                        refreshing = false,
                        pullRefreshing = false,
                        loadingMore = false,
                        loadMoreErrorCode = null,
                        onOpenItem = {},
                        onIntent = harness.store::onIntent,
                        bottomContentPadding = 0.dp,
                        timeContext = timeContext,
                        listState = harness.listState,
                        presentationAccountId = "account-1",
                        stableOrderEnabled = false,
                        stableOrderDecisionRevision = 0L,
                        presentationStore = presentation,
                        foregroundEpoch = 0L,
                    )
                }
            }
        }
        frames(harness, 10)
        return harness
    }

    private fun Harness.laidOutRowKeys(): List<String> =
        listState.layoutInfo.visibleItemsInfo
            .mapNotNull { it.key as? String }
            .filter { it.startsWith("row") }

    /**
     * Runs [count] frames. After each, the rows laid out must hold none of [neverShown]; a Done sent in
     * that frame is applied by the Store before the next one.
     */
    private fun ComposeUiTest.frames(harness: Harness, count: Int, neverShown: Set<String> = emptySet()) {
        repeat(count) { frame ->
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            val laidOut = runOnIdle { harness.laidOutRowKeys() }
            neverShown.forEach { key -> assertFalse(key in laidOut, "frame $frame drew hidden row $key: $laidOut") }
            runOnIdle { harness.store.applyPending() }
        }
    }

    /** The screen reader's Mark as Done on the first row that offers it (the list's first row). */
    private fun ComposeUiTest.markFirstRowDone() {
        runFirstRowCustomAction("Mark as Done")
    }

    private fun ComposeUiTest.unfollowFirstRow() {
        runFirstRowCustomAction("Unfollow thread")
    }

    private fun ComposeUiTest.runFirstRowCustomAction(label: String) {
        val action =
            onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
                .fetchSemanticsNodes()
                .first()
                .config[SemanticsActions.CustomActions]
                .first { it.label == label }
        runOnUiThread { action.action() }
    }

    @Test
    fun theNextDoneNeverDrawsTheRowDoneBeforeItAndUndoStillBringsTheWaitingRowBack() =
        runRobolectricComposeUiTest {
            val harness = mount()
            assertEquals(rows.map { it.key }, runOnIdle { harness.laidOutRowKeys() })

            // Done row0: it collapses out and waits under its toast; nothing is sent yet.
            markFirstRowDone()
            frames(harness, 60)
            assertEquals(emptyList(), harness.store.sentDone)
            frames(harness, 2, neverShown = setOf("row0"))

            // Done row1 commits row0 (artin's second Done): row0 must not draw in any frame.
            markFirstRowDone()
            frames(harness, 90, neverShown = setOf("row0"))
            assertEquals(listOf("row0"), harness.store.sentDone)
            assertEquals(listOf("row2", "row3", "row4", "row5"), runOnIdle { harness.laidOutRowKeys() })

            // A third Done commits row1 the same way.
            markFirstRowDone()
            frames(harness, 90, neverShown = setOf("row0", "row1"))
            assertEquals(listOf("row0", "row1"), harness.store.sentDone)

            // Undo brings the waiting row2 back; the Done rows stay out.
            onNodeWithText("Undo").performClick()
            frames(harness, 30, neverShown = setOf("row0", "row1"))
            assertTrue("row2" in runOnIdle { harness.laidOutRowKeys() }, "Undo shows row2 again")
            assertEquals(listOf("row0", "row1"), harness.store.sentDone)
        }

    @Test
    fun unfollowCommitInAllNeverFlashesAcrossStoreAndPresentedFramesAndRollsBackOnFailure() =
        runRobolectricComposeUiTest {
            val harness = mount(initialRows = threadRows)
            assertEquals(threadRows.map { it.key }, runOnIdle { harness.laidOutRowKeys() })

            // Unfollow row0: collapses out behind its 8s Undo toast; nothing sent yet.
            unfollowFirstRow()
            frames(harness, 60)
            assertEquals(emptyList(), harness.store.sentUnfollow)
            frames(harness, 2, neverShown = setOf("row0"))

            // Unfollowing row1 commits row0's Unfollow while FakeStore applies isFollowing = false one
            // frame later and keep-in-All leaves row0 in snapshot.items (so presentedItems lags a 2nd frame).
            // row0 must NEVER appear on any frame.
            unfollowFirstRow()
            frames(harness, 90, neverShown = setOf("row0"))
            assertEquals(listOf("row0"), harness.store.sentUnfollow)
            assertEquals(listOf("row2", "row3"), runOnIdle { harness.laidOutRowKeys() })

            // If row0's HTTP unfollow later fails and Store rolls isFollowing back to true, row0 returns.
            runOnIdle { harness.store.failUnfollow("row0") }
            frames(harness, 5)
            assertEquals(listOf("row0", "row2", "row3"), runOnIdle { harness.laidOutRowKeys() })
        }
}
