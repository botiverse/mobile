package build.raft.app

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.printToString
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.pager.RaftPagerHost
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.raftConversationReadOnSight
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ConversationSideCard
import build.raft.app.thread.ConversationSideCardsStore
import build.raft.app.thread.LocalConversationSideCards
import build.raft.app.thread.encodeOpenCards
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * #wg-mobile-sync:#582: a conversation the person cannot see is not read. The whole page as the app
 * mounts it ([TaskTapFixturePage]), a message arriving over realtime while the conversation is under
 * the phone's Files card, or in a pane behind a row tab on a wide window: it stays unread on the
 * server and the stream is not read on sight, and coming back reads it.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class ThreadCoveredConversationReadUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    /** The person's open cards as the device keeps them: the page reads them when it knows who it is. */
    private var savedCards: String? = null
    private val cards =
        ConversationSideCardsStore {
            object : SharedPreferenceStore {
                override fun getString(key: String): String? = savedCards

                override fun putString(key: String, value: String?) {
                    savedCards = value
                }
            }
        }
    private var paneShown by mutableStateOf(true)

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        // As TaskConversationHeadRealTapTest: the page opens the shared SQLDelight stores.
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(org.robolectric.RuntimeEnvironment.getApplication())
        build.raft.app.image.raftInstallImageLoader()
        listOf(
            RAFT_AUTH_SESSION_MMKV_NAMESPACE,
            RaftLocalPreferenceStore.KuiklyNamespace,
            RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE,
            RAFT_PENDING_OUTBOX_MMKV_NAMESPACE,
            RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE,
            RAFT_DEVICE_STATE_MMKV_NAMESPACE,
            RAFT_APP_LOGIN_MMKV_NAMESPACE,
            SharedApiEnvironmentStore.Namespace,
        ).forEach { namespace ->
            val store = InMemoryRaftKeyValueStore()
            RaftSharedKeyValueStoreProvider.installAppScopeFactory(namespace) { store }
        }
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
        TaskTapFixture.reset(messages = 3)
    }

    @Test
    fun aMessageUnderThePhonesFilesCardIsReadOnceTheCardCloses() =
        runRobolectricComposeUiTest {
            openPage(sideCards = true)
            assertUnreadWhileOutOfSight(
                hide = { cards.open(ConversationSideCard.Files) },
                show = { cards.closeAll() },
            )
        }

    /** The cards follow the person from channel to channel: the page may open with one already over it. */
    @Test
    fun aConversationOpenedUnderACardIsNotReadUntilTheCardCloses() =
        runRobolectricComposeUiTest {
            cards.open(ConversationSideCard.Files)
            savedCards = cards.state.value.encodeOpenCards()
            openPage(sideCards = true)
            passReadWindow()
            assertNull(TaskTapFixture.readThroughSeq, "nothing of the conversation was seen under the card")
            assertFalse(raftConversationReadOnSight.isReading(TaskTapConversationId))
            runOnIdle { cards.closeAll() }
            awaitReadThrough(3L)
        }

    @Test
    fun aMessageInAPaneBehindARowTabIsReadOnceItsTabIsPicked() =
        runRobolectricComposeUiTest {
            openPage(sideCards = false)
            assertUnreadWhileOutOfSight(hide = { paneShown = false }, show = { paneShown = true })
        }

    private fun ComposeUiTest.assertUnreadWhileOutOfSight(hide: () -> Unit, show: () -> Unit) {
        awaitReadThrough(3L)
        runOnIdle { hide() }
        settle()
        assertFalse(raftConversationReadOnSight.isReading(TaskTapConversationId), "out of sight, nothing is read on arrival")
        runOnIdle { TaskTapFixture.pushRealtimeMessage(id = "task-tap-m4", seq = 4L, body = RealtimeBody) }
        // Live updates go on under the cover: the message is in the list, only unread.
        await("the realtime message in the list") { shows(RealtimeBody) }
        passReadWindow()
        assertEquals(3L, TaskTapFixture.readThroughSeq, "a message that arrived out of sight was read")
        runOnIdle { show() }
        awaitReadThrough(4L)
        assertTrue(raftConversationReadOnSight.isReading(TaskTapConversationId), "in sight again, read on arrival")
    }

    private fun ComposeUiTest.openPage(sideCards: Boolean) {
        TaskTapFixture.reset(messages = 3, captureThreadViewModel = true, sideCards = sideCards)
        val pager = object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
        val transport = HostBridgeTransport { _, _, _ -> }
        val navigator =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) = Unit

                override fun closePage() = Unit
            }
        val host = RaftCmpHost(BridgeWireHostCapabilities(transport), navigator, bridgeTransport = transport)
        setContent {
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHost provides host,
                LocalConversationSideCards provides cards,
                LocalRaftPaneGridColumnShown provides paneShown,
            ) {
                RaftDesignSystemTheme {
                    RaftPagerHost(factory = { TaskTapFixturePage() }, args = remember { taskTapFixturePageArgs() })
                }
            }
        }
        // As TaskConversationHeadRealTapTest: the page loads off the main thread.
        await("the conversation's messages") { shows("Message 3:") }
    }

    private fun ComposeUiTest.awaitReadThrough(seq: Long) =
        await("a read through $seq") { TaskTapFixture.readThroughSeq == seq }

    private fun ComposeUiTest.await(what: String, met: () -> Boolean) {
        repeat(200) {
            if (met()) return
            settle(rounds = 2)
        }
        error("waited for $what; read through ${TaskTapFixture.readThroughSeq}, page:\n" + onAllNodes(isRoot())[0].printToString(Int.MAX_VALUE))
    }

    /** Longer than the page's 2 s read coalesce window, on the main looper's clock. */
    private fun ComposeUiTest.passReadWindow() = settle(rounds = 60)

    private fun ComposeUiTest.settle(rounds: Int = 20) {
        repeat(rounds) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            waitForIdle()
        }
    }

    private fun ComposeUiTest.shows(text: String): Boolean =
        onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val RealtimeBody = "A fourth message arrives over realtime"
    }
}
