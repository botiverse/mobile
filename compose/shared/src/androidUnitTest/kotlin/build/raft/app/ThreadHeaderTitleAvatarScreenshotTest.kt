package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MemberKind
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.LocalThreadHeaderOriginalState
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadHeaderOriginal
import build.raft.app.thread.ThreadHeaderOriginalPullChrome
import build.raft.app.thread.ThreadHeaderOriginalState
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.ThreadReplyPageTitle
import build.raft.app.thread.ThreadTaskSummary
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The reply thread head once the original has scrolled away (#proj-mobile:#610): the sender's
 * avatar and name, a half-width ":" tight against it and a space, then the first line, in the
 * one-step-smaller 15/20 text (never zh's full-width "：", which read as a wide gap), in English and
 * Chinese, light and dark; and a long name, which ellipsizes before the ":" and the first line.
 * The pullable head (the title is the button that pulls the first message down, with the chevron)
 * keeps the avatar's own 4dp corners on all four sides: the tap area's 8dp shape does not clip the
 * avatar flush at its left edge (artin, 1.39.0). Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadHeaderTitleAvatarScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun saveLocale() {
        previousLocale = StringDesc.localeType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h120dp-xxhdpi")
    fun english() = capture("thread.header.title-original", AppLocale.English, RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h120dp-xxhdpi")
    fun englishDark() = capture("thread.header.title-original.dark", AppLocale.English, RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h120dp-xxhdpi")
    fun chinese() = capture("thread.header.title-original.zh", AppLocale.SimplifiedChinese, RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h120dp-xxhdpi")
    fun chineseDark() = capture("thread.header.title-original.zh.dark", AppLocale.SimplifiedChinese, RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h120dp-xxhdpi")
    fun longName() =
        capture(
            "thread.header.title-original.long-name",
            AppLocale.English,
            RaftAppAppearance.Light,
            original =
                ThreadHeaderOriginal.Shown(
                    messageId = "msg-1",
                    sender = "Maximiliana Wolkenstein-Featherstonehaugh",
                    text = "Can we ship the release today?",
                    senderKind = MemberKind.Human,
                    senderId = "user-7",
                ),
        )

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h120dp-xxhdpi")
    fun pullable() = capture("thread.header.title-original.pullable", AppLocale.English, RaftAppAppearance.Light, pullable = true)

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h120dp-xxhdpi")
    fun pullableDark() =
        capture("thread.header.title-original.pullable.dark", AppLocale.English, RaftAppAppearance.Dark, pullable = true)

    private object QuietEventBus : RaftEventBus {
        override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

        override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
    }

    private fun capture(
        name: String,
        locale: AppLocale,
        appearance: RaftAppAppearance,
        original: ThreadHeaderOriginal.Shown = AgentOriginal,
        pullable: Boolean = false,
    ) {
        StringDesc.localeType = locale.stringDescLocaleType
        val state =
            ThreadHeaderOriginalState().apply {
                this.original = original
                originOutOfView = true
            }
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/thread-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadHeaderMenuEventBus provides QuietEventBus,
                LocalThreadHeaderOriginalState provides state,
            ) {
                // Cropped 120dp strip of a standard 390dp phone head (not a short phone screen).
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                        ThreadPageHeader(
                            payload = Payload,
                            headerDisplay =
                                ThreadHeaderDisplayModel(
                                    title = ThreadReplyPageTitle,
                                    subtitle = "#proj-deploy",
                                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                                    channelKind = "channel",
                                ),
                            originReplyCount = 153,
                            applyTopSafeArea = false,
                            onBack = {},
                            onOpenInChannel = {},
                            onOpenMemberProfile = {},
                            onOpenSearch = {},
                            onShowMembers = {},
                            onShowSettings = {},
                            onTitleClick = {},
                            originalPull =
                                if (pullable) {
                                    ThreadHeaderOriginalPullChrome(
                                        summary = ThreadTaskSummary(open = 0, total = 0, waitingOnYou = 0),
                                        open = false,
                                        onToggle = {},
                                    )
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        }
    }

    private companion object {
        val AgentOriginal =
            ThreadHeaderOriginal.Shown(
                messageId = "msg-1",
                sender = "Arkbriar",
                text = "@Eric @Tenny the prod deploy is green, alerts are wired",
                senderKind = MemberKind.Agent,
                senderId = "agent-1",
                senderAvatarWireValue = "pixel:robot",
            )

        val Payload =
            RaftThreadScreenPayload(
                instanceId = "reply-thread",
                title = ThreadReplyPageTitle,
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                parentChannelId = "channel-1",
                parentMessageId = "msg-1",
                sourceThreadId = "thread-1",
                originStatus = "loaded",
                // A reply thread has no channel mode tabs, so no channel tile (SettingsHomeLaunchNavigation).
                showModeTabs = false,
            )
    }
}
