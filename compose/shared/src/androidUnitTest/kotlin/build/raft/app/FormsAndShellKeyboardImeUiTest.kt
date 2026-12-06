package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
import build.raft.app.data.TasksBatchViewer
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.app.settings.LocalRaftPhoneTabRootBottomInset
import build.raft.app.settings.SettingsDetailShell
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.text.RaftText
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
class FormsAndShellKeyboardImeUiTest {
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
    fun settingsDetailShellLiftsContentAboveKeyboardWithoutDoubleSafeArea() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var densityValue = 1f
            val bottomSafeAreaDp = 34f
            setContent {
                densityValue = LocalDensity.current.density
                val pager = remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHostImeInsets provides hostIme,
                    LocalRaftPhoneTabRootBottomInset provides bottomSafeAreaDp.dp,
                ) {
                    RaftDesignSystemTheme {
                        SettingsDetailShell(
                            title = "Voice",
                            subtitle = "",
                            onBack = {},
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                RaftButton(
                                    text = "Save term",
                                    onClick = {},
                                    modifier =
                                        Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = bottomSafeAreaDp.dp),
                                )
                            }
                        }
                    }
                }
            }

            val button = onNodeWithText("Save term")
            val closedBottomDp = button.getUnclippedBoundsInRoot().bottom.value

            val keyboardDp = 336f
            runOnIdle { hostIme.imeBottomPx = (keyboardDp * densityValue).roundToInt() }
            waitForIdle()

            val openBottomDp = button.getUnclippedBoundsInRoot().bottom.value
            val expectedLiftDp = keyboardDp - bottomSafeAreaDp
            val actualLiftDp = closedBottomDp - openBottomDp
            assertTrue(
                actualLiftDp in (expectedLiftDp - 12f)..(expectedLiftDp + 12f),
                "SettingsDetailShell content must lift by ~${expectedLiftDp}dp without double-counting bottomSafeArea (closed=$closedBottomDp, open=$openBottomDp, lift=$actualLiftDp)",
            )
            assertTrue(
                openBottomDp <= 900f - keyboardDp,
                "SettingsDetailShell bottom button ($openBottomDp) must stay above keyboard top (${900f - keyboardDp})",
            )
        }

    @Test
    fun sharedTasksSelectionBarLiftsAboveOpenKeyboardWithoutDoubleSafeArea() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var densityValue = 1f
            val bottomSafeAreaDp = 34f
            val task =
                TaskSummary(
                    id = TaskId("task-1"),
                    title = "Audit keyboard avoidance",
                    status = TaskStatus.Todo,
                    taskNumber = 1,
                    channelId = ChannelId("ch-1"),
                    channelName = "general",
                    channelType = "channel",
                    assignee = null,
                    creator = MemberProfile(MemberId("user-me"), "Me", "me", MemberKind.Human),
                    conversationChannelId = ChannelId("conv-1"),
                    isLegacy = false,
                    readOnlyReason = null,
                    revision = 1L,
                    updatedAtLabel = "now",
                )
            setContent {
                densityValue = LocalDensity.current.density
                CompositionLocalProvider(LocalRaftHostImeInsets provides hostIme) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedTasksSelectionBar(
                                selectedTasks = listOf(task),
                                shownSelectableIds = setOf("task-1"),
                                hasMoreUnloaded = false,
                                viewer = TasksBatchViewer(userId = "user-me", canAssign = false, canDeleteAny = false),
                                identityOptions = emptyList(),
                                busy = false,
                                onRunBatch = { _, _, _ -> null },
                                onToggleSelectAll = {},
                                onClear = {},
                                bottomSafeArea = bottomSafeAreaDp.dp,
                                hostActive = false,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }

            val bar = onNodeWithTag(SharedTasksBulkTags.Bar)
            val closedBottomDp = bar.getUnclippedBoundsInRoot().bottom.value

            val keyboardDp = 336f
            runOnIdle { hostIme.imeBottomPx = (keyboardDp * densityValue).roundToInt() }
            waitForIdle()

            val openBottomDp = bar.getUnclippedBoundsInRoot().bottom.value
            val expectedLiftDp = keyboardDp - bottomSafeAreaDp
            val actualLiftDp = closedBottomDp - openBottomDp
            assertTrue(
                actualLiftDp in (expectedLiftDp - 12f)..(expectedLiftDp + 12f),
                "SharedTasksSelectionBar must lift by ~${expectedLiftDp}dp without double-counting bottomSafeArea (closed=$closedBottomDp, open=$openBottomDp, lift=$actualLiftDp)",
            )
            assertTrue(
                openBottomDp <= 900f - keyboardDp,
                "SharedTasksSelectionBar bottom ($openBottomDp) must stay above keyboard top (${900f - keyboardDp})",
            )
        }

    @Test
    fun raftDismissKeyboardOnScrollClearsBareRaftTextFieldFocusOnUserDrag() =
        runRobolectricComposeUiTest {
            var hideCount = 0
            val keyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {}
                    override fun hide() {
                        hideCount += 1
                    }
                }
            setContent {
                var query by remember { mutableStateOf("") }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboardController) {
                    RaftDesignSystemTheme {
                        RaftInputFocusDismissHost { focusDismissModifier ->
                            Column(focusDismissModifier.fillMaxSize()) {
                                RaftTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    placeholder = "Search",
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                )
                                LazyColumn(
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .raftDismissKeyboardOnScroll()
                                            .testTag("scroll-dismiss-list"),
                                ) {
                                    items(25, key = { it }) { index ->
                                        RaftText(
                                            text = "Row $index",
                                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val searchField = onNode(hasSetTextAction())
            searchField.performClick()
            searchField.performTextInput("row")
            searchField.assertIsFocused()
            assertEquals(0, hideCount)

            onNodeWithTag("scroll-dismiss-list").performTouchInput { swipeUp() }

            searchField.assertIsNotFocused()
            assertTrue(hideCount >= 1, "dragging the list must dismiss keyboard even for a bare RaftTextField")
        }

    @Test
    fun raftDialogCardPointerBarrierDismissesKeyboardOnBlankCardTap() =
        runRobolectricComposeUiTest {
            var hideCount = 0
            val keyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {}
                    override fun hide() {
                        hideCount += 1
                    }
                }
            setContent {
                var draft by remember { mutableStateOf("") }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboardController) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            RaftUnifiedDialogSurface(
                                title = "Edit",
                                overline = null,
                                onDismiss = {},
                                modifier = Modifier,
                                overlayAlpha = 0.45f,
                                dismissEnabled = true,
                                dismissOnOutsideTap = false,
                                minWidth = 280.dp,
                                maxWidth = 360.dp,
                                outerPadding = 16.dp,
                                contentPadding = 20.dp,
                                headerPadding = 20.dp,
                                titleMaxLines = 1,
                                contentSpacing = 12.dp,
                                keyboardAvoidanceEnabled = true,
                                titleCopyText = null,
                                overlineCopyText = null,
                                topInset = 0.dp,
                                hostBottomInset = 0.dp,
                                bottomSafeArea = 0.dp,
                                handleBack = false,
                                presentation = RaftDialogPresentation.Centered,
                                commit = RaftUnifiedDialogCommit(null, null, true, false, RaftButtonVariant.Primary, null),
                                closeRelay = remember { RaftUnifiedDialogCloseRelay() },
                            ) {
                                RaftTextField(
                                    value = draft,
                                    onValueChange = { draft = it },
                                    placeholder = "Name",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .height(64.dp)
                                            .testTag("dialog-blank-card-space"),
                                )
                            }
                        }
                    }
                }
            }

            val input = onNode(hasSetTextAction())
            input.performClick()
            input.performTextInput("hello")
            input.assertIsFocused()
            assertEquals(0, hideCount)

            onNodeWithTag("dialog-blank-card-space").performClick()

            input.assertIsNotFocused()
            assertTrue(hideCount >= 1, "tapping blank space inside a RaftUnifiedDialog card must clear focus and hide keyboard")
        }
}
