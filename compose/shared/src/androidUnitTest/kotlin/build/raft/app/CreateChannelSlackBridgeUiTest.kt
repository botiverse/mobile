package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ChannelSlackBridgeOption
import build.raft.app.data.ChannelSlackBridgeState
import build.raft.app.data.CreateChannelRequest
import build.raft.app.data.CreateChannelResult
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalInviteAnswer
import build.raft.app.data.ExternalInvitePreview
import build.raft.app.data.InviteConnectableServer
import build.raft.app.data.ScreenError
import build.raft.app.data.SendExternalInvitesResult
import build.raft.app.data.ServerConnectOutcome
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.CREATE_CHANNEL_SLACK_BRIDGE_SECTION_TAG
import build.raft.app.settings.SharedCreateChannelDialog
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class CreateChannelSlackBridgeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUpLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private val slackState =
        ChannelSlackBridgeState(
            options =
                listOf(
                    ChannelSlackBridgeOption(
                        slackChannelId = "C-GENERAL",
                        name = "general",
                        membershipRequired = false,
                        pairedElsewhere = false,
                        privacyClass = "public",
                    ),
                ),
            pairedSlackChannelId = null,
        )

    private val openExternalDataSource =
        object : CreateExternalChannelDataSource {
            override suspend fun freeLimitReached(): Boolean = false
            override suspend fun ownServers(): List<InviteConnectableServer> = emptyList()
            override suspend fun previewForNewChannel(emails: List<String>): DataResult<ExternalInviteAnswer<ExternalInvitePreview>> =
                DataResult.Error(ScreenError("unused", retryable = false))
            override suspend fun create(request: CreateChannelRequest): DataResult<CreateChannelResult> =
                DataResult.Error(ScreenError("unused", retryable = false))
            override suspend fun send(
                channelId: ChannelId,
                emails: List<String>,
                connectMemberEmails: List<String>,
            ): DataResult<ExternalInviteAnswer<SendExternalInvitesResult>> =
                DataResult.Error(ScreenError("unused", retryable = false))
            override suspend fun connect(
                channelId: ChannelId,
                serverIds: List<String>,
            ): DataResult<ExternalInviteAnswer<List<ServerConnectOutcome>>> =
                DataResult.Error(ScreenError("unused", retryable = false))
        }

    @Composable
    private fun DialogHost(content: @Composable () -> Unit) {
        val pager = remember {
            object : Pager() {}.apply {
                pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
            }
        }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                content()
            }
        }
    }

    @Test
    fun stepOneShowsSlackBridgeSectionAndHidesItOnExternalVisibility() = runRobolectricComposeUiTest {
        var selectedSlack by mutableStateOf<String?>("C-GENERAL")
        setContent {
            val scope = rememberCoroutineScope()
            val externalStore = remember(scope) { CreateExternalChannelStore(scope, openExternalDataSource) }
            DialogHost {
                SharedCreateChannelDialog(
                    submitting = false,
                    membersLoading = false,
                    members = emptyList(),
                    errorMessage = null,
                    initialName = "ops-bridge",
                    externalStore = externalStore,
                    serverName = "Acme",
                    slackBridgeState = slackState,
                    selectedSlackChannelId = selectedSlack,
                    onSelectSlackChannel = { selectedSlack = it },
                    onDismiss = {},
                    onSubmit = { _, _, _, _, _ -> },
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithTag(CREATE_CHANNEL_SLACK_BRIDGE_SECTION_TAG).assertIsDisplayed()
        onNodeWithText("Slack").assertIsDisplayed()
        onNodeWithText("Connect to Slack").assertIsDisplayed()
        onNodeWithText("Slack channel").assertIsDisplayed()
        assertEquals("C-GENERAL", selectedSlack)

        onNodeWithText("External").assertIsDisplayed().performClick()
        waitForIdle()

        onNodeWithTag(CREATE_CHANNEL_SLACK_BRIDGE_SECTION_TAG).assertDoesNotExist()
        assertNull(selectedSlack, "switching to External must clear the selected Slack channel")
    }

    @Test
    fun partialBridgeFailureShowsStandaloneMessageOnPhoneSheet() = runRobolectricComposeUiTest {
        var locked by mutableStateOf(false)
        var partialFailure by mutableStateOf(false)
        setContent {
            DialogHost {
                SharedCreateChannelDialog(
                    submitting = false,
                    membersLoading = false,
                    members = emptyList(),
                    errorMessage = null,
                    errorTraceId = if (partialFailure) "tr-slack-82" else null,
                    initialName = "ops-bridge",
                    slackBridgeState = slackState,
                    selectedSlackChannelId = "C-GENERAL",
                    lockedAfterChannelCreate = locked,
                    partialBridgeFailure = partialFailure,
                    onDismiss = {},
                    onSubmit = { _, _, _, _, _ ->
                        locked = true
                        partialFailure = true
                    },
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("Next").performClick()
        waitForIdle()
        onNodeWithText("Create").performClick()
        waitForIdle()

        onNodeWithText("The channel was saved, but its Slack bridge was not enabled. Retry to finish the bridge setup.").assertIsDisplayed()
        onNodeWithText("Failed to create channel", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h844dp")
    fun partialBridgeFailureLocksBackButtonInWideDialogFooter() = runRobolectricComposeUiTest {
        var locked by mutableStateOf(false)
        var partialFailure by mutableStateOf(false)
        setContent {
            DialogHost {
                SharedCreateChannelDialog(
                    submitting = false,
                    membersLoading = false,
                    members = emptyList(),
                    errorMessage = null,
                    errorTraceId = if (partialFailure) "tr-slack-82" else null,
                    initialName = "ops-bridge",
                    slackBridgeState = slackState,
                    selectedSlackChannelId = "C-GENERAL",
                    lockedAfterChannelCreate = locked,
                    partialBridgeFailure = partialFailure,
                    onDismiss = {},
                    onSubmit = { _, _, _, _, _ ->
                        locked = true
                        partialFailure = true
                    },
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("Next").performClick()
        waitForIdle()
        onNodeWithText("Create").performClick()
        waitForIdle()

        onNodeWithText("The channel was saved, but its Slack bridge was not enabled. Retry to finish the bridge setup.").assertIsDisplayed()
        onNodeWithText("Failed to create channel", substring = true).assertDoesNotExist()
        onNodeWithText("Back").assertIsNotEnabled()
    }
}
