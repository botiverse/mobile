package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ForwardMessageTarget
import build.raft.app.data.ForwardMessageTargetKind
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftForwardPickerLoadState
import build.raft.app.thread.RaftForwardPickerSessionKey
import build.raft.app.thread.RaftForwardTargetPicker
import build.raft.app.thread.RaftForwardTargetPickerIntent
import build.raft.app.thread.RaftForwardTargetPickerUiState
import build.raft.app.thread.toRaftForwardTargetPickerItem
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ForwardAndMembersKeyboardImeUiTest {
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

    private fun testForwardTargets(): List<ForwardMessageTarget> {
        val server = ServerId("server-a")
        return listOf(
            ForwardMessageTarget(
                serverId = server,
                kind = ForwardMessageTargetKind.RecentChannel,
                id = "ch-android",
                title = "#android",
                channelId = ChannelId("ch-android"),
                channelType = "public",
            ),
            ForwardMessageTarget(
                serverId = server,
                kind = ForwardMessageTargetKind.RecentChannel,
                id = "ch-design",
                title = "#design",
                channelId = ChannelId("ch-design"),
                channelType = "private",
            ),
        )
    }

    @Test
    fun forwardTargetPickerDismissesKeyboardOnRowTapAndLiftsContinueAboveIme() =
        runRobolectricComposeUiTest {
            var keyboardHideCount = 0
            val keyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {}
                    override fun hide() {
                        keyboardHideCount += 1
                    }
                }
            val hostIme = RaftHostImeInsets()
            var densityValue = 1f
            val items = testForwardTargets().map { it.toRaftForwardTargetPickerItem() }
            var uiState by mutableStateOf(
                RaftForwardTargetPickerUiState(
                    sessionKey = RaftForwardPickerSessionKey("test", "server-a", 1),
                    items = items,
                    loadState = RaftForwardPickerLoadState.Loaded,
                ),
            )

            setContent {
                densityValue = LocalDensity.current.density
                val pager = remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalSoftwareKeyboardController provides keyboardController,
                    LocalRaftHostImeInsets provides hostIme,
                ) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftForwardTargetPicker(
                                messageCount = 1,
                                skippedCount = 0,
                                nestedForwardCount = 0,
                                sourceLabel = "#general",
                                singleTapContinues = false,
                                state = uiState,
                                onIntent = { intent ->
                                    when (intent) {
                                        is RaftForwardTargetPickerIntent.QueryChanged -> {
                                            uiState = uiState.copy(query = intent.query)
                                        }
                                        is RaftForwardTargetPickerIntent.TargetSelected -> {
                                            uiState =
                                                uiState.copy(
                                                    selectedItems =
                                                        if (uiState.selectedItems.any { it.stableKey == intent.item.stableKey }) {
                                                            uiState.selectedItems
                                                        } else {
                                                            uiState.selectedItems + intent.item
                                                        },
                                                )
                                        }
                                        else -> Unit
                                    }
                                },
                            )
                        }
                    }
                }
            }

            val searchField = onNode(hasSetTextAction())
            searchField.performClick()
            searchField.performTextInput("android")
            searchField.assertIsFocused()
            assertEquals(0, keyboardHideCount)

            onNodeWithText("#android").performClick()

            searchField.assertIsNotFocused()
            assertTrue(keyboardHideCount >= 1, "tapping a forward destination must dismiss the keyboard")

            val continueButton = onNodeWithText("Continue")
            val closedBottomDp = continueButton.getUnclippedBoundsInRoot().bottom.value

            val keyboardDp = 336f
            runOnIdle { hostIme.imeBottomPx = (keyboardDp * densityValue).roundToInt() }
            waitForIdle()

            val openBottomDp = continueButton.getUnclippedBoundsInRoot().bottom.value
            val liftDp = closedBottomDp - openBottomDp
            assertTrue(
                liftDp in (keyboardDp - 12f)..(keyboardDp + 12f),
                "Continue button must lift by ~${keyboardDp}dp when keyboard opens (closed=$closedBottomDp, open=$openBottomDp, lift=$liftDp)",
            )
            assertTrue(
                openBottomDp <= 900f - keyboardDp,
                "Continue button bottom ($openBottomDp) must remain above the keyboard top (${900f - keyboardDp})",
            )
        }

    @Test
    fun channelMembersAddBarLiftsAboveOpenKeyboardWithoutDoubleSafeArea() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var densityValue = 1f
            val bottomSafeAreaDp = 34f
            setContent {
                densityValue = LocalDensity.current.density
                CompositionLocalProvider(LocalRaftHostImeInsets provides hostIme) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            ChannelMembersAddBar(
                                enabled = true,
                                bottomSafeArea = bottomSafeAreaDp.dp,
                                onClick = {},
                            )
                        }
                    }
                }
            }

            val addButton = onNodeWithText("Add member")
            val closedBottomDp = addButton.getUnclippedBoundsInRoot().bottom.value

            val keyboardDp = 336f
            runOnIdle { hostIme.imeBottomPx = (keyboardDp * densityValue).roundToInt() }
            waitForIdle()

            val openBottomDp = addButton.getUnclippedBoundsInRoot().bottom.value
            val expectedLiftDp = keyboardDp - bottomSafeAreaDp
            val actualLiftDp = closedBottomDp - openBottomDp
            assertTrue(
                actualLiftDp in (expectedLiftDp - 12f)..(expectedLiftDp + 12f),
                "Add member button must lift by ~${expectedLiftDp}dp without double-counting bottomSafeArea (closed=$closedBottomDp, open=$openBottomDp, lift=$actualLiftDp)",
            )
            assertTrue(
                openBottomDp <= 900f - keyboardDp,
                "Add member button bottom ($openBottomDp) must remain above the keyboard top (${900f - keyboardDp})",
            )
        }
}
