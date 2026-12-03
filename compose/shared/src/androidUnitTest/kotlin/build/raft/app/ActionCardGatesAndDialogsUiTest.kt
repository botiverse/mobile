package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecElement
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.PlanUpgradeActionCardType
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MemberKind
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadAddMemberCandidate
import build.raft.app.thread.ThreadAddMembersActionDialog
import build.raft.app.thread.actionCardSpecToRender
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1024dp-h800dp-xhdpi")
class ActionCardGatesAndDialogsUiTest {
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

    @Test
    fun addMembersDialogRemovesCandidateAndSubmitsEffectiveSubset() = runRobolectricComposeUiTest {
        var submittedHumans: List<String>? = null
        var submittedAgents: List<String>? = null
        setContent {
            Host {
                ThreadAddMembersActionDialog(
                    messageId = "msg-add-1",
                    targetChannelName = "engineering",
                    draftHint = "Adding reviewers for release",
                    candidates =
                        listOf(
                            ThreadAddMemberCandidate(MemberKind.Agent, "a-1", "Reef", "Reef", null),
                            ThreadAddMemberCandidate(MemberKind.Human, "u-1", "Alice", "alice", null),
                        ),
                    loadingMembers = false,
                    submitting = false,
                    errorMessage = null,
                    serverId = "srv-1",
                    onDismiss = {},
                    onConfirm = { humans, agents ->
                        submittedHumans = humans
                        submittedAgents = agents
                    },
                )
            }
        }
        waitForIdle()

        onNodeWithText("engineering", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Adding reviewers for release", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Reef", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Alice", useUnmergedTree = true).assertIsDisplayed()

        onNodeWithContentDescription("Remove Alice from add list").performClick()
        waitForIdle()
        onNodeWithTag("action-card-add-members-submit").performClick()
        waitForIdle()

        assertEquals(emptyList<String>(), submittedHumans)
        assertEquals(listOf("a-1"), submittedAgents)
    }

    @Test
    fun addMembersDialogShowsNothingToAddWhenCandidatesEmpty() = runRobolectricComposeUiTest {
        setContent {
            Host {
                ThreadAddMembersActionDialog(
                    messageId = "msg-add-2",
                    targetChannelName = "engineering",
                    draftHint = null,
                    candidates = emptyList(),
                    loadingMembers = false,
                    submitting = false,
                    errorMessage = null,
                    serverId = "srv-1",
                    onDismiss = {},
                    onConfirm = { _, _ -> },
                )
            }
        }
        waitForIdle()

        onNodeWithText(
            "Everyone the agent suggested is already a member of this channel. Nothing to add.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onNodeWithTag("action-card-add-members-submit").assertIsNotEnabled()
    }

    @Test
    fun seatsAddCardForNonOwnerShowsViewOnlyAndStripsAddSeatsButton() = runRobolectricComposeUiTest {
        val card = ThreadActionCard(type = "seats:add", state = "prepared")
        val spec =
            ActionCardSpecCard(
                title = ActionCardSpecMsg(key = "actionCard.seatsAdd.title", text = mapOf("en" to "Add seats")),
                spec =
                    ActionCardSpecTree(
                        root = "root",
                        elements =
                            mapOf<String, ActionCardSpecElement>(
                                "root" to CardStack(children = listOf("add-btn")),
                                "add-btn" to
                                    ActionCardSpecButton(
                                        label = ActionCardSpecMsg(key = "actionCard.seatsAdd.btn", text = mapOf("en" to "Add 2 seats")),
                                        action = ActionCardSpecAction.Open(intent = ActionCardSpecIntent.AddSeats),
                                    ),
                            ),
                    ),
            )
        val host =
            ThreadActionCardSpecHost(
                viewerUserId = "u-admin",
                evaluateCardAccess = { ThreadActionCardBlockedReason.OwnerOnly },
            )
        setContent {
            Host {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides host) {
                    ThreadActionCardSpecView(
                        messageId = "msg-seats-1",
                        card = card,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Only an owner can add seats.", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Add 2 seats", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun planUpgradeCardStripsUpgradeButtonWhenBlockedAndKeepsItWhenOperable() = runRobolectricComposeUiTest {
        val specJson =
            """
            {"catalog":"action-card.v1","icon":"credit_card",
             "title":{"key":"actionCard.upgrade.title","text":{"en":"Upgrade to Pro"}},
             "spec":{"root":"root","elements":{
               "root":{"type":"Stack","props":{},"children":["up"]},
               "up":{"type":"Button","props":{"label":{"key":"actionCard.upgrade.cta","text":{"en":"Upgrade now"}},"emphasis":"primary","action":{"kind":"open","intent":"upgrade_dialog","gate":"history_30d"}}}
             }}}
            """.trimIndent()
        val card = ThreadActionCard(type = PlanUpgradeActionCardType, state = "prepared", presentationCardJson = specJson)
        val rendered = requireNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = true))

        val blockedHost =
            ThreadActionCardSpecHost(
                viewerUserId = "u-non-owner",
                evaluateCardAccess = { ThreadActionCardBlockedReason.OwnerOnly },
            )
        setContent {
            Host {
                CompositionLocalProvider(LocalThreadActionCardSpecHost provides blockedHost) {
                    ThreadActionCardSpecView(
                        messageId = "msg-upgrade-blocked",
                        card = card,
                        spec = rendered,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Upgrade now", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun peerViewEligibleNonQuestionCardShowsSwitchToTargetServerCopy() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "channel:create",
                state = "prepared",
                sourceServerId = "srv-peer",
                targetServerName = "Peer Co",
            )
        val spec =
            ActionCardSpecCard(
                title = ActionCardSpecMsg(key = "actionCard.channelCreate.title", text = mapOf("en" to "Create channel")),
                spec =
                    ActionCardSpecTree(
                        root = "root",
                        elements =
                            mapOf<String, ActionCardSpecElement>(
                                "root" to CardStack(children = listOf("create-btn")),
                                "create-btn" to
                                    ActionCardSpecButton(
                                        label = ActionCardSpecMsg(key = "actionCard.channelCreate.btn", text = mapOf("en" to "Create #launch")),
                                        action = ActionCardSpecAction.Execute(),
                                    ),
                            ),
                    ),
            )
        val host =
            ThreadActionCardSpecHost(
                viewerUserId = "u-viewer",
                evaluateCardAccess = { ThreadActionCardBlockedReason.SwitchToTargetServer("Peer Co") },
            )
        setContent {
            Host {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides "srv-host",
                    LocalThreadActionCardSpecHost provides host,
                ) {
                    ThreadActionCardSpecView(
                        messageId = "msg-peer-channel-1",
                        card = card,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Switch to Peer Co to use this card.", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun peerViewEligibleQuestionCardStaysInteractiveDespiteCrossServerIds() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                sourceServerId = "srv-peer",
                targetServerName = "Peer Co",
            )
        val spec =
            ActionCardSpecCard(
                title = ActionCardSpecMsg(key = "actionCard.question.title", text = mapOf("en" to "Ship today?")),
                spec =
                    ActionCardSpecTree(
                        root = "root",
                        elements =
                            mapOf<String, ActionCardSpecElement>(
                                "root" to CardStack(children = listOf("answer-btn")),
                                "answer-btn" to
                                    ActionCardSpecButton(
                                        label = ActionCardSpecMsg(key = "actionCard.question.answer", text = mapOf("en" to "Answer")),
                                        action = ActionCardSpecAction.Execute(),
                                    ),
                            ),
                    ),
            )
        val host =
            ThreadActionCardSpecHost(
                viewerUserId = "u-viewer",
                evaluateCardAccess = { null },
            )
        setContent {
            Host {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides "srv-host",
                    LocalThreadActionCardSpecHost provides host,
                ) {
                    ThreadActionCardSpecView(
                        messageId = "msg-peer-question-1",
                        card = card,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Only members of Peer Co can use this card.", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Answer", useUnmergedTree = true).assertIsDisplayed()
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftDesignSystemTheme { content() }
            }
        }
    }
}
