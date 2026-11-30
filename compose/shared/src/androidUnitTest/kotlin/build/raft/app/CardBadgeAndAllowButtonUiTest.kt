package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.RaftAppLinkCardV2
import build.raft.app.data.RaftLinkCardTextTone
import build.raft.app.data.RaftLinkCardV2Element
import build.raft.app.data.RaftMessageCardApp
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftAppLinkCardV2Body
import build.raft.app.thread.RaftMessageCardActingAllowNameTestTag
import build.raft.app.thread.RaftMessageCardActingAllowTestTag
import build.raft.app.thread.RaftMessageCardActingNote
import build.raft.app.thread.RaftMessageCardActingNoteTestTag
import build.raft.app.thread.RaftMessageCardActingNoteView
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric UI tests for #710 group D (`botiverse/slock` #17646):
 * - A mixed row holding a short state badge and a Button keeps both on one line; a long state
 *   badge wraps the Button cleanly onto the next line.
 * - App link card v2 single-line details row shrinks a long colored state badge without crushing
 *   trailing details (`Ava`, `3m ago`) to zero width.
 * - Card message declined note renders `Allow {App}` as an outline button with a single accessible
 *   label (no double announcement) and only the App name truncating when narrow.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1200dp")
class CardBadgeAndAllowButtonUiTest {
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
    fun rowWithShortBadgeAndButtonStaysOnOneLineWhileLongBadgeWrapsButtonBelow() = runRobolectricComposeUiTest {
        fun rowElements(badgeText: String) =
            mapOf(
                "root" to CardStack(direction = CardStackDirection.Row, wrap = false, children = listOf("state", "open")),
                "state" to ActionCardSpecDisplayElement.Badge(ActionCardSpecContent.Plain(badgeText)),
                "open" to
                    ActionCardSpecButton(
                        label = ActionCardSpecMsg(key = "actionCard.test.open", text = mapOf("en" to "Open")),
                        action = ActionCardSpecAction.NavigateUrl("https://example.com/item/1"),
                    ),
            )

        // Short badge + Open button fit side by side on one line.
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Box(Modifier.width(340.dp)) {
                    RaftCardTree(
                        root = "root",
                        elements = rowElements("Open"),
                        context = RaftCardTreeContext(),
                    )
                }
            }
        }
        waitForIdle()
        val shortBadgeBounds = onNodeWithTag(RAFT_CARD_BADGE_TAG, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val inlineButtonBounds = onNodeWithTag("action-card-button-open").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(
            inlineButtonBounds.left >= shortBadgeBounds.right && inlineButtonBounds.top < shortBadgeBounds.bottom,
            "Short badge ($shortBadgeBounds) and Open button ($inlineButtonBounds) should share one line",
        )
    }

    @Test
    fun rowWithLongStateBadgeWrapsButtonOntoLineBelowAndButtonStillClicks() = runRobolectricComposeUiTest {
        val longBadge = "Waiting on production approval from the release engineering group"
        val elements =
            mapOf(
                "root" to CardStack(direction = CardStackDirection.Row, wrap = false, children = listOf("state", "open")),
                "state" to ActionCardSpecDisplayElement.Badge(ActionCardSpecContent.Plain(longBadge)),
                "open" to
                    ActionCardSpecButton(
                        label = ActionCardSpecMsg(key = "actionCard.test.open", text = mapOf("en" to "Open")),
                        action = ActionCardSpecAction.NavigateUrl("https://example.com/item/1"),
                    ),
            )
        var clickedId: String? = null
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Box(Modifier.width(260.dp)) {
                    RaftCardTree(
                        root = "root",
                        elements = elements,
                        context = RaftCardTreeContext(onAction = { clickedId = it }),
                    )
                }
            }
        }
        waitForIdle()

        val badgeBounds = onNodeWithTag(RAFT_CARD_BADGE_TAG, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val buttonNode = onNodeWithTag("action-card-button-open").assertIsDisplayed()
        val buttonBounds = buttonNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            buttonBounds.top >= badgeBounds.bottom,
            "Button ($buttonBounds) should wrap onto the line below the long badge ($badgeBounds)",
        )
        buttonNode.performClick()
        assertEquals("open", clickedId)
    }

    @Test
    fun appLinkCardV2SingleLineRowShrinksColoredBadgeWithoutCrushingTrailingDetails() = runRobolectricComposeUiTest {
        val longBadge = "Waiting on final security and compliance approval from platform team"
        val card =
            RaftAppLinkCardV2(
                root = "row",
                elements =
                    mapOf(
                        "row" to CardStack(direction = CardStackDirection.Row, wrap = false, children = listOf("state", "author", "age")),
                        "state" to RaftLinkCardV2Element.Badge(text = longBadge, color = "#6f42c1"),
                        "author" to RaftLinkCardV2Element.Text(text = "Ava", tone = RaftLinkCardTextTone.Muted),
                        "age" to RaftLinkCardV2Element.Text(text = "3m ago", tone = RaftLinkCardTextTone.Muted),
                    ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Box(Modifier.width(260.dp)) {
                    RaftAppLinkCardV2Body(card)
                }
            }
        }
        waitForIdle()

        val badgeBounds = onNodeWithTag(RAFT_CARD_BADGE_TAG, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val authorBounds = onNodeWithText("Ava").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val ageBounds = onNodeWithText("3m ago").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(badgeBounds.width > 0f, "Badge remains visible")
        assertTrue(authorBounds.width > 0f && authorBounds.left >= badgeBounds.right, "Author stays visible beside badge")
        assertTrue(ageBounds.width > 0f && ageBounds.left >= authorBounds.right, "Age stays visible beside author")
    }

    @Test
    fun declinedMessageCardAllowButtonTruncatesOnlyAppNameAndKeepsSingleAccessibleLabel() = runRobolectricComposeUiTest {
        val longAppName = "Continuous Deployment & Release Verification Assistant Pro"
        val app = RaftMessageCardApp(id = "app-1", name = longAppName, icon = null, reviewed = true)
        var allowedApp: RaftMessageCardApp? = null

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Box(Modifier.width(220.dp)) {
                    RaftMessageCardActingNoteView(
                        note = RaftMessageCardActingNote.Declined(app),
                        allowing = false,
                        onAllow = { allowedApp = it },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(RaftMessageCardActingNoteTestTag).assertIsDisplayed()
        val allowButton = onNodeWithTag(RaftMessageCardActingAllowTestTag)
        allowButton
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Allow $longAppName")
        val mergedNode = allowButton.fetchSemanticsNode()
        assertNull(
            mergedNode.config.getOrElseNullable(SemanticsProperties.Text) { null },
            "Merged button semantics should expose only contentDescription (no duplicate Text announcement)",
        )
        val buttonBounds = mergedNode.boundsInRoot
        val prefixBounds = onNodeWithText("Allow ", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nameNode = onNodeWithTag(RaftMessageCardActingAllowNameTestTag, useUnmergedTree = true).assertIsDisplayed()
        nameNode.assertTextEquals(longAppName)
        val nameBounds = nameNode.fetchSemanticsNode().boundsInRoot
        assertTrue(prefixBounds.width > 0f, "Prefix 'Allow ' stays intact")
        assertTrue(nameBounds.right <= buttonBounds.right + 1f, "Truncating name stays inside button width")

        allowButton.performClick()
        assertEquals(app, allowedApp)
    }
}
