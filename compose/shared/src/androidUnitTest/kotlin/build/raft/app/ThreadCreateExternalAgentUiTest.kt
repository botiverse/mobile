package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.AppLocale
import build.raft.app.data.CreateExternalAgentOutcome
import build.raft.app.data.ExternalAgentCardChoice
import build.raft.app.data.ExternalAgentConfirmRefusal
import build.raft.app.data.ExternalAgentRunBy
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.stripActionCardSpec
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ExternalAgentChannelRow
import build.raft.app.thread.ExternalAgentSubmitResult
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadCreateExternalAgentDialogContent
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadCreateExternalAgentUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val channelA = "aaaaaaaa-0000-4000-8000-000000000001"
    private val channelB = "bbbbbbbb-0000-4000-8000-000000000002"
    private val channelHidden = "cccccccc-0000-4000-8000-000000000003"

    private fun card() =
        ThreadActionCard(
            type = AgentCreateExternalActionCardType,
            state = "prepared",
            name = "deploy-bot",
            description = "Ships things",
            confirmationVersion = 1,
            requesterAgentId = "agent-proposer",
            externalAgentRunBy = "proposer",
            externalAgentChannels = listOf(channelA, channelB, channelHidden),
        )

    private fun msg(key: String, text: String) = """{"key":"$key","text":{"en":"$text"}}"""

    private fun spec(): ActionCardSpecCard =
        stripActionCardSpec(
            checkNotNull(
                parseActionCardSpec(
                    Json.parseToJsonElement(
                        """
                        {"catalog":"action-card.v1","icon":"bot","title":${msg("actionCard.title.createExternalAgent", "Create external agent deploy-bot")},
                         "spec":{"root":"root","elements":{
                           "root":{"type":"Stack","props":{},"children":["actions"]},
                           "actions":{"type":"Stack","props":{"direction":"row","role":"actions"},"children":["create"]},
                           "create":{"type":"Button","props":{"label":${msg("actionCard.createExternalAgent.create", "Create agent")},"emphasis":"primary","action":{"kind":"open","intent":"create_external_agent"}}}
                         }}}
                        """.trimIndent(),
                    ),
                ),
            ),
            RAFT_APP_ACTION_CARD_CAPABILITIES,
        )!!

    private val channelNames = mapOf(channelA to "general", channelB to "ops")
    private val rows =
        listOf(
            ExternalAgentChannelRow(channelA, "general", addable = true),
            ExternalAgentChannelRow(channelB, "ops", addable = true),
            ExternalAgentChannelRow(channelHidden, null, addable = false),
        )

    @Test
    fun memberWithoutCreateAgentsSeesTheBlockedLineAndNoCreateAgent() = runRobolectricComposeUiTest {
        val host = ThreadActionCardSpecHost(evaluateCardAccess = { ThreadActionCardBlockedReason.NeedCreateAgents })
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides host) {
                    ThreadActionCardSpecView(
                        messageId = "msg-1",
                        card = card(),
                        spec = spec(),
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("You need the Create Agents permission — ask a Server owner or admin to run this.").assertExists()
        onNodeWithText("Create agent").assertDoesNotExist()
    }

    @Test
    fun adminSeesCreateAgent() = runRobolectricComposeUiTest {
        val host = ThreadActionCardSpecHost(evaluateCardAccess = { null })
        var pressed: String? = null
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides host) {
                    ThreadActionCardSpecView(
                        messageId = "msg-1",
                        card = card(),
                        spec = spec(),
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = { pressed = it },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("You need the Create Agents permission — ask a Server owner or admin to run this.").assertDoesNotExist()
        onNodeWithText("Create agent").assertExists().performClick()
        waitForIdle()
        assertEquals("create", pressed)
    }

    @Test
    fun dialogSendsWhatThePersonChoseThenShowsTheSignInSteps() = runRobolectricComposeUiTest {
        val sent = mutableListOf<ExternalAgentCardChoice>()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadCreateExternalAgentDialogContent(
                    card = card(),
                    proposerName = "@scout",
                    proposerKnownExternal = false,
                    channels = rows,
                    channelName = { channelNames[it] },
                    submit = { choice ->
                        sent += choice
                        ExternalAgentSubmitResult.Created(
                            CreateExternalAgentOutcome.Created(
                                card = null,
                                agentId = "agent-new",
                                name = choice.name,
                                runBy = choice.runBy,
                                channelIds = choice.channelIds.toList(),
                                loginClaimExpiresAt = null,
                            ),
                        )
                    },
                    onDismiss = {},
                    serverUrl = "https://raft.test",
                    formatTimestamp = { "12:00" },
                )
            }
        }
        waitForIdle()
        onNodeWithText("Create external agent").assertExists()
        // One line says who runs it, that they get its login, and where the login is saved; no seat line.
        onNodeWithText("@scout will run and control this agent and get its login, saved on the Computer where @scout runs.").assertExists()
        onNodeWithTag("external-agent-card-run-by-human").assertExists()
        onNodeWithTag("external-agent-card-seat").assertDoesNotExist()
        onNodeWithText("Uses 1 seat.").assertDoesNotExist()
        // A channel the viewer can't see is never ticked and can't be.
        onNodeWithTag("external-agent-card-channel-$channelHidden").assertIsOff().assertIsNotEnabled()
        onNodeWithTag("external-agent-card-channel-$channelA").assertIsOn()
        onNodeWithTag("external-agent-card-channel-$channelB").assertIsOn().performClick()
        onNodeWithTag("external-agent-card-run-by-human").performClick()
        waitForIdle()
        onNodeWithText("You sign it in yourself on the machine where it runs.").assertExists()
        onNodeWithText("@scout will run and control this agent and get its login, saved on the Computer where @scout runs.").assertDoesNotExist()
        onNodeWithText("Create agent").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(
            listOf(ExternalAgentCardChoice(name = "deploy-bot", description = "Ships things", runBy = ExternalAgentRunBy.Human, channelIds = setOf(channelA))),
            sent,
        )
        onNodeWithText("Created @deploy-bot").assertExists()
        onNodeWithTag("external-agent-card-sign-in-steps").assertExists()
        onNodeWithText("raft agent login start --server https://raft.test --agent agent-new --profile-slug deploy-bot").assertExists()
    }

    @Test
    fun dialogSaysARefusalInThePersonsWordsAndStaysOpen() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                ThreadCreateExternalAgentDialogContent(
                    card = card(),
                    proposerName = "@scout",
                    proposerKnownExternal = true,
                    channels = rows,
                    channelName = { channelNames[it] },
                    submit = { ExternalAgentSubmitResult.Refused(ExternalAgentConfirmRefusal.NoSeat) },
                    onDismiss = {},
                )
            }
        }
        waitForIdle()
        // Known to be external: the line says who runs it and gets its login, not a Computer it is saved on.
        onNodeWithText("@scout will run and control this agent and will get its login.").assertExists()
        onNodeWithText("Create agent").performClick()
        waitForIdle()
        onNodeWithTag("external-agent-card-error").assertExists()
        onNodeWithText("Create external agent").assertExists()
    }
}
