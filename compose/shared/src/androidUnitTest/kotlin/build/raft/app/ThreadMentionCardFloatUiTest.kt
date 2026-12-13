package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ThreadComposerDock
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#643 (artin, #proj-mobile:7ebe2479): the "@X isn't in #channel · Add / Dismiss" card
 * floats over the end of the message list, pinned above the composer. It coming or going moves
 * neither the list nor the composer, it stays tappable and readable there, and it stacks above
 * whatever else floats on the composer's edge ([ThreadComposerFloatStack]).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ThreadMentionCardFloatUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun listAndComposerDoNotMoveWhenTheCardAppearsAndGoes() =
        runRobolectricComposeUiTest {
            var showCard by mutableStateOf(false)
            setContent { Page(showCard = showCard) }

            val listBefore = onNodeWithTag(ListTag).getBoundsInRoot()
            val composerBefore = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()

            showCard = true
            waitForIdle()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertIsDisplayed()
            assertSameBounds(listBefore, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved when the card appeared")
            assertSameBounds(composerBefore, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved when the card appeared")
            val card = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            // Over the list's end, its bottom 6dp above the composer's top edge.
            assertTrue(card.top < listBefore.bottom, "card $card is not over the list $listBefore")
            assertNear(composerBefore.top - ThreadComposerFloatingCardGap, card.bottom, "card $card is not pinned above the composer $composerBefore")

            showCard = false
            waitForIdle()
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()
            assertSameBounds(listBefore, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved when the card went")
            assertSameBounds(composerBefore, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved when the card went")
        }

    @Test
    fun theFloatingCardTakesTaps() =
        runRobolectricComposeUiTest {
            val events = mutableListOf<Pair<String, String?>>()
            setContent { Page(showCard = true, onEvent = { action, value -> events += action to value }) }

            onNode(hasText("Dismiss") and hasClickAction()).assertIsDisplayed().performClick()
            onNode(hasText("Add") and hasClickAction()).performClick()
            waitForIdle()
            assertEquals<List<Pair<String, String?>>>(listOf("dismissMention" to "res-volta", "inviteMention" to "res-volta"), events)
        }

    @Test
    fun theCardStacksAboveWhatElseFloatsOnTheComposerEdge() =
        runRobolectricComposeUiTest {
            val floatStack = ThreadComposerFloatStack()
            setContent { Page(showCard = true, floatStack = floatStack) }
            val composer = onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot()
            val list = onNodeWithTag(ListTag).getBoundsInRoot()
            val alone = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()

            // A 32dp status row and its 6dp gap float on the edge too.
            floatStack.occupiedAboveComposer = 38.dp
            waitForIdle()
            val stacked = onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).getBoundsInRoot()
            assertNear(alone.bottom - 38.dp, stacked.bottom, "the card did not lie above the row")
            assertNear(alone.height, stacked.height, "the card changed height")
            assertSameBounds(list, onNodeWithTag(ListTag).getBoundsInRoot(), "the list moved")
            assertSameBounds(composer, onNodeWithTag(ThreadComposerCardTestTag).getBoundsInRoot(), "the composer moved")
        }

    @Test
    fun theStandaloneComposerKeepsTheCardInside() =
        runRobolectricComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalThreadComposerMentionCardFloats provides false) {
                    Page(showCard = true)
                }
            }
            onNodeWithTag(ThreadComposerFloatingMentionCardTestTag).assertDoesNotExist()
            onNodeWithTag(PendingMentionActionRowTargetTestTag, useUnmergedTree = true).assertIsDisplayed()
        }

    @androidx.compose.runtime.Composable
    private fun Page(
        showCard: Boolean,
        floatStack: ThreadComposerFloatStack? = null,
        onEvent: (String, String?) -> Unit = { _, _ -> },
    ) {
        RaftTheme(appearance = RaftAppearance.Light) {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            CompositionLocalProvider(
                LocalThreadComposerSuggestionPortal provides portal,
                LocalThreadComposerFloatStack provides floatStack,
            ) {
                // As ThreadRouteScaffold: the list's box over the composer dock.
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth().testTag(ListTag))
                    ThreadComposerDock {
                        ThreadComposerContent(
                            payload =
                                RaftThreadComposerPayload(
                                    instanceId = "float",
                                    placeholder = "Message #general",
                                    pendingMentionActions = if (showCard) listOf(voltaNotInChannel) else emptyList(),
                                ),
                            onEvent = { action, value, _, _ -> onEvent(action, value) },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }
            ThreadComposerSuggestionPortalHost(portal)
        }
    }

    private companion object {
        const val ListTag = "float-test-list"

        val voltaNotInChannel =
            RaftPendingMentionActionItem(
                resolutionId = "res-volta",
                channelName = "proj-security",
                targetType = "agent",
                targetHandle = "Volta",
                availableActions = listOf("add", "notify_only"),
            )
    }
}

private fun assertNear(expected: Dp, actual: Dp, message: String) {
    assertTrue(abs(expected.value - actual.value) < 0.5f, "$message (expected $expected, was $actual)")
}

private fun assertSameBounds(expected: DpRect, actual: DpRect, message: String) {
    assertNear(expected.left, actual.left, message)
    assertNear(expected.top, actual.top, message)
    assertNear(expected.right, actual.right, message)
    assertNear(expected.bottom, actual.bottom, message)
}
