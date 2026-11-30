package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecElement
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.RaftActionCardView
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Folded `ended` action cards (declined / expired / withdrawn / closed) surface `card.result` in
 * the folded header (RFC 085, #proj-apps:#67, #triage:#700), and move it into the body without
 * duplication when expanded.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RaftActionCardEndedResultUiTest {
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

    private fun declinedCard(withResult: Boolean = true): ActionCardSpecCard =
        ActionCardSpecCard(
            title = ActionCardSpecMsg(key = "actionCard.preparedRequest.agentStart.title", text = mapOf("en" to "Start Vault")),
            spec =
                ActionCardSpecTree(
                    root = "root",
                    elements =
                        mapOf<String, ActionCardSpecElement>(
                            "root" to CardStack(direction = CardStackDirection.Column, children = listOf("reason")),
                            "reason" to ActionCardSpecDisplayElement.Text(ActionCardSpecContent.Plain("Drill case 4: to be declined.")),
                        ),
                ),
            result =
                if (withResult) {
                    ActionCardSpecTree(
                        root = "root",
                        elements =
                            mapOf<String, ActionCardSpecElement>(
                                "root" to CardStack(direction = CardStackDirection.Column, children = listOf("summary")),
                                "summary" to
                                    ActionCardSpecDisplayElement.Text(
                                        ActionCardSpecContent.Message(
                                            ActionCardSpecMsg(
                                                key = "actionCard.result.assistantOwnerAction.declined",
                                                text = mapOf("en" to "Declined. Nothing changed."),
                                            )
                                        )
                                    ),
                            ),
                    )
                } else {
                    null
                },
        )

    @Test
    fun foldedExpiredDeclinedCardShowsResultHeadlineAndDoesNotDuplicateWhenExpanded() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftActionCardView(
                    card = declinedCard(withResult = true),
                    state = RaftActionCardFrameState(status = RaftActionCardStatus.Expired),
                    entityName = { _, _ -> null },
                    onAction = {},
                    displayLocale = "en",
                )
            }
        }

        // Folded by default: body is hidden, header carries the result sentence directly.
        onNodeWithText("Expired").assertExists()
        onNodeWithText("Declined. Nothing changed.").assertExists()
        onNodeWithText("Drill case 4: to be declined.").assertDoesNotExist()

        // Expanding reveals the body (including card.result once) and drops the folded header copy.
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithText("Drill case 4: to be declined.").assertExists()
        onAllNodesWithText("Declined. Nothing changed.").assertCountEquals(1)
    }

    @Test
    fun foldedEndedCardWithEndedLineAndResultAppendsResultAfterArrow() = runRobolectricComposeUiTest {
        val endedLine = "Expired on 11-30 09:30."
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftActionCardView(
                    card = declinedCard(withResult = true),
                    state = RaftActionCardFrameState(status = RaftActionCardStatus.Expired, endedLine = endedLine),
                    entityName = { _, _ -> null },
                    onAction = {},
                    displayLocale = "en",
                )
            }
        }

        onNodeWithText("$endedLine \u2192\u00a0Declined. Nothing changed.").assertExists()

        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithText(endedLine).assertExists()
        onAllNodesWithText("Declined. Nothing changed.").assertCountEquals(1)
    }

    @Test
    fun foldedWithdrawnCardWithoutResultShowsStatusOnly() = runRobolectricComposeUiTest {
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftActionCardView(
                    card = declinedCard(withResult = false),
                    state = RaftActionCardFrameState(status = RaftActionCardStatus.Withdrawn),
                    entityName = { _, _ -> null },
                    onAction = {},
                    displayLocale = "en",
                )
            }
        }

        onNodeWithText("Withdrawn").assertExists()
        onNodeWithText("Declined. Nothing changed.").assertDoesNotExist()
        onNodeWithText("Drill case 4: to be declined.").assertDoesNotExist()
    }
}
