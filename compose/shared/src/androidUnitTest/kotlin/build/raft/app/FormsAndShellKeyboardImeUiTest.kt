package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.KeyboardParams
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.compat.ui.raftKeyboardHeightExcludesNavigationBars
import build.raft.app.compat.ui.rememberRaftImeAwareContentPadding
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.SharedHomeSearchInput
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.components.rememberRaftTextareaEditorModifier
import build.raft.app.data.AppLocale
import build.raft.app.data.TasksBatchViewer
import build.raft.app.data.ThreadFindIntent
import build.raft.app.data.ThreadFindState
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
import build.raft.app.thread.ThreadFindBar
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextarea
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
    fun settingsDetailShellReservesFullKeyboardViewportAboveIme() =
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
            val actualLiftDp = closedBottomDp - openBottomDp
            assertTrue(
                actualLiftDp in (keyboardDp - 12f)..(keyboardDp + 12f),
                "SettingsDetailShell viewport must reserve the full live keyboard height (~${keyboardDp}dp) so bottom content clears the IME edge (closed=$closedBottomDp, open=$openBottomDp, lift=$actualLiftDp)",
            )
            assertTrue(
                openBottomDp <= 900f - keyboardDp,
                "SettingsDetailShell bottom button ($openBottomDp) must stay above keyboard top (${900f - keyboardDp})",
            )
        }

    @Test
    fun settingsDetailShellBringsBottomLazyColumnEditorIntoViewAboveKeyboard() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var densityValue = 1f
            setContent {
                densityValue = LocalDensity.current.density
                val pager = remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
                var term by remember { mutableStateOf("") }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHostImeInsets provides hostIme,
                ) {
                    RaftDesignSystemTheme {
                        SettingsDetailShell(
                            title = "Voice dictation",
                            subtitle = "",
                            onBack = {},
                        ) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = rememberRaftImeAwareContentPadding(bottom = 16.dp),
                            ) {
                                item(key = "header-spacer") {
                                    Spacer(Modifier.fillMaxWidth().height(640.dp))
                                }
                                item(key = "bottom-input") {
                                    val editor =
                                        rememberRaftDesignSystemEditor(
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                            keyboardActions = KeyboardActions.Default,
                                            keyboardHeightChange = {},
                                            focusRequester = remember { FocusRequester() },
                                            autoFocus = false,
                                            onFocus = {},
                                            onBlur = {},
                                        )
                                    RaftTextField(
                                        value = term,
                                        onValueChange = { term = it },
                                        placeholder = "Add a term",
                                        keyboardOptions = editor.keyboardOptions,
                                        keyboardActions = editor.keyboardActions,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                                .testTag("settings-bottom-editor")
                                                .then(editor.modifier),
                                    )
                                }
                                item(key = "footer-spacer") {
                                    Spacer(Modifier.fillMaxWidth().height(48.dp))
                                }
                            }
                        }
                    }
                }
            }

            val input = onNodeWithTag("settings-bottom-editor")
            input.performClick()
            input.assertIsFocused()

            val keyboardDp = 336f
            runOnIdle { hostIme.imeBottomPx = (keyboardDp * densityValue).roundToInt() }
            waitForIdle()
            mainClock.advanceTimeByFrame()
            waitForIdle()

            input.assertIsFocused()
            val openBounds = input.getUnclippedBoundsInRoot()
            assertTrue(
                openBounds.bottom.value <= 900f - keyboardDp,
                "Focused bottom editor (${openBounds.bottom.value}dp) must scroll completely above keyboard top (${900f - keyboardDp}dp)",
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

    @Test
    fun raftInputFocusDismissHostDismissesOnScrollWithoutPerListModifierEvenAfterSlowDrag() =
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
                                    placeholder = "Filter tasks",
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                )
                                // Deliberately no .raftDismissKeyboardOnScroll() on this LazyColumn:
                                // RaftInputFocusDismissHost must intercept vertical scroll automatically.
                                LazyColumn(
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .testTag("host-scroll-dismiss-list"),
                                ) {
                                    items(30, key = { it }) { index ->
                                        RaftText(
                                            text = "Task $index",
                                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val field = onNode(hasSetTextAction())
            val list = onNodeWithTag("host-scroll-dismiss-list")

            // 1. Slow drag without fling must dismiss keyboard & clear focus.
            field.performClick()
            field.assertIsFocused()
            list.performTouchInput {
                down(center)
                moveBy(Offset(0f, -120f), delayMillis = 400L)
                advanceEventTime(200L)
                up()
            }
            waitForIdle()
            field.assertIsNotFocused()
            assertTrue(hideCount >= 1, "first slow drag must dismiss keyboard via host")

            // 2. Re-focus and slow drag again: must NOT wedge when previous drag had no fling.
            val hidesAfterFirst = hideCount
            field.performClick()
            field.assertIsFocused()
            list.performTouchInput {
                down(center)
                moveBy(Offset(0f, -120f), delayMillis = 400L)
                advanceEventTime(200L)
                up()
            }
            waitForIdle()
            field.assertIsNotFocused()
            assertTrue(hideCount > hidesAfterFirst, "second slow drag after re-focus must also dismiss keyboard")
        }

    @Test
    fun nestedDismissOnScrollFalseHostPreservesFocusWhenScrollingInsideOuterHost() =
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
                        RaftInputFocusDismissHost(dismissOnScroll = true) { outerModifier ->
                            Box(outerModifier.fillMaxSize()) {
                                RaftInputFocusDismissHost(dismissOnScroll = false) { innerModifier ->
                                    Column(innerModifier.fillMaxSize()) {
                                        LazyColumn(
                                            modifier =
                                                Modifier
                                                    .weight(1f)
                                                    .fillMaxWidth()
                                                    .testTag("chat-timeline-list"),
                                        ) {
                                            items(30, key = { it }) { index ->
                                                RaftText(
                                                    text = "Message $index",
                                                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                                                )
                                            }
                                        }
                                        RaftTextField(
                                            value = draft,
                                            onValueChange = { draft = it },
                                            placeholder = "Reply",
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val composer = onNode(hasSetTextAction())
            composer.performClick()
            composer.assertIsFocused()

            onNodeWithTag("chat-timeline-list").performTouchInput { swipeUp() }
            waitForIdle()

            composer.assertIsFocused()
            assertEquals(0, hideCount, "scrolling a dismissOnScroll=false inner host must keep composer focused")
        }

    @Test
    fun sharedHomeSearchInputDismissesKeyboardOnSearchImeAction() =
        runRobolectricComposeUiTest {
            var hideCount = 0
            var submitCount = 0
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
                        RaftInputFocusDismissHost { hostModifier ->
                            Box(hostModifier.fillMaxSize().padding(16.dp)) {
                                SharedHomeSearchInput(
                                    query = query,
                                    loading = false,
                                    interactive = true,
                                    onQueryChange = { query = it },
                                    onSubmit = { submitCount += 1 },
                                    onClear = { query = "" },
                                    placeholder = "Search messages",
                                    raftField = true,
                                )
                            }
                        }
                    }
                }
            }

            val searchField = onNode(hasSetTextAction())
            searchField.performClick()
            searchField.performTextInput("keyboard")
            searchField.assertIsFocused()
            assertEquals(0, hideCount)

            searchField.performImeAction()
            waitForIdle()

            assertEquals(1, submitCount, "Search IME action must invoke onSubmit for non-blank query")
            searchField.assertIsNotFocused()
            assertTrue(hideCount >= 1, "Search IME action must dismiss the software keyboard")
        }

    @Test
    fun scrollingInsideFocusedMultilineTextareaPreservesFocusUnderDismissHost() =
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
                var text by remember {
                    mutableStateOf((1..20).joinToString("\n") { "Line $it of multiline textarea content" })
                }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboardController) {
                    RaftDesignSystemTheme {
                        RaftInputFocusDismissHost(dismissOnScroll = true) { hostModifier ->
                            Box(hostModifier.fillMaxSize().padding(16.dp)) {
                                RaftTextarea(
                                    value = text,
                                    onValueChange = { text = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    minHeight = 96.dp,
                                    maxHeight = 96.dp,
                                    inputModifier = rememberRaftTextareaEditorModifier().testTag("multiline-textarea"),
                                )
                            }
                        }
                    }
                }
            }

            val textarea = onNodeWithTag("multiline-textarea")
            textarea.performClick()
            textarea.assertIsFocused()

            textarea.performTouchInput { swipeUp() }
            waitForIdle()

            textarea.assertIsFocused()
            assertEquals(0, hideCount, "scrolling inside a focused multiline RaftTextarea must preserve focus and keyboard")
        }

    @Test
    fun scrollingInsideRetainedInteractionListPreservesSearchFocusUnderDismissHost() =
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
                        RaftInputFocusDismissHost(dismissOnScroll = true) { hostModifier ->
                            Column(hostModifier.fillMaxSize().padding(16.dp)) {
                                val editor =
                                    rememberRaftDesignSystemEditor(
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions.Default,
                                        keyboardHeightChange = {},
                                        focusRequester = remember { FocusRequester() },
                                        autoFocus = false,
                                        onFocus = {},
                                        onBlur = {},
                                    )
                                RaftTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    placeholder = "Search members",
                                    keyboardOptions = editor.keyboardOptions,
                                    keyboardActions = editor.keyboardActions,
                                    modifier = Modifier.fillMaxWidth().then(editor.modifier),
                                )
                                LazyColumn(
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .retainInputFocusForInteractions()
                                            .testTag("retained-member-list"),
                                ) {
                                    items(30, key = { it }) { index ->
                                        RaftText(
                                            text = "Member $index",
                                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val field = onNode(hasSetTextAction())
            field.performClick()
            field.assertIsFocused()

            onNodeWithTag("retained-member-list").performTouchInput { swipeUp() }
            waitForIdle()

            field.assertIsFocused()
            assertEquals(0, hideCount, "scrolling a retainInputFocusForInteractions() list must preserve search focus")
        }

    @Test
    fun threadFindBarKeepsFocusAndKeyboardOnSearchImeAction() =
        runRobolectricComposeUiTest {
            var hideCount = 0
            var nextCount = 0
            val keyboardController =
                object : SoftwareKeyboardController {
                    override fun show() {}
                    override fun hide() {
                        hideCount += 1
                    }
                }
            setContent {
                var query by remember { mutableStateOf("hello") }
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboardController) {
                    RaftDesignSystemTheme {
                        RaftInputFocusDismissHost { hostModifier ->
                            Box(hostModifier.fillMaxSize()) {
                                ThreadFindBar(
                                    state = ThreadFindState(open = true, query = query),
                                    taskSurface = false,
                                    autoFocus = false,
                                    onIntent = { intent ->
                                        when (intent) {
                                            is ThreadFindIntent.Query -> query = intent.query
                                            ThreadFindIntent.Next -> nextCount += 1
                                            else -> Unit
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            val findField = onNode(hasSetTextAction())
            findField.performClick()
            findField.assertIsFocused()

            findField.performImeAction()
            waitForIdle()

            assertEquals(1, nextCount, "ThreadFindBar Search action must step to Next match")
            findField.assertIsFocused()
            assertEquals(0, hideCount, "ThreadFindBar must keep keyboard open while stepping through matches")
        }

    @Test
    fun phoneSheetStaysAnchoredToBottomAndSteadyTopWhenKeyboardToggles() =
        runRobolectricComposeUiTest {
            var dispatchKeyboard: ((KeyboardParams) -> Unit)? = null
            setContent {
                RaftDesignSystemTheme {
                    Box(Modifier.size(width = 390.dp, height = 852.dp).testTag("phone-sheet-window")) {
                        RaftUnifiedDialogSurface(
                            title = "Add people",
                            overline = null,
                            onDismiss = {},
                            modifier = Modifier.testTag("phone-sheet-surface"),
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
                            topInset = 59.dp,
                            hostBottomInset = 0.dp,
                            bottomSafeArea = 34.dp,
                            handleBack = false,
                            presentation = RaftDialogPresentation.Sheet,
                            commit = RaftUnifiedDialogCommit("Create", {}, true, false, RaftButtonVariant.Primary, null),
                            closeRelay = remember { RaftUnifiedDialogCloseRelay() },
                        ) {
                            dispatchKeyboard = LocalRaftDialogKeyboardHeightChange.current
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("phone-sheet-body"),
                            ) {
                                items(30, key = { it }) { index ->
                                    Spacer(Modifier.fillMaxWidth().height(48.dp))
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val windowBounds = onNodeWithTag("phone-sheet-window").getUnclippedBoundsInRoot()
            val closedSheetBounds = onNodeWithTag("phone-sheet-surface").getUnclippedBoundsInRoot()
            val closedBodyBounds = onNodeWithTag("phone-sheet-body").getUnclippedBoundsInRoot()

            assertTrue(
                kotlin.math.abs((closedSheetBounds.bottom - windowBounds.bottom).value) <= 1f,
                "sheet surface must touch window bottom when keyboard is closed (sheet=$closedSheetBounds, window=$windowBounds)",
            )

            runOnIdle { dispatchKeyboard?.invoke(KeyboardParams(height = 300f, duration = 0f)) }
            waitForIdle()

            val openSheetBounds = onNodeWithTag("phone-sheet-surface").getUnclippedBoundsInRoot()
            val openBodyBounds = onNodeWithTag("phone-sheet-body").getUnclippedBoundsInRoot()
            val expectedKeyboardOffset =
                raftUnifiedDialogSheetKeyboardOffset(
                    keyboardHeightDp = 300f,
                    bottomSafeArea = 34.dp,
                    keyboardExcludesNavigationBars = raftKeyboardHeightExcludesNavigationBars,
                )

            assertTrue(
                kotlin.math.abs((openSheetBounds.bottom - windowBounds.bottom).value) <= 1f,
                "sheet surface must stay anchored to window bottom when keyboard opens so no gap exposes background (sheet=$openSheetBounds, window=$windowBounds)",
            )
            assertTrue(
                kotlin.math.abs((openSheetBounds.top - closedSheetBounds.top).value) <= 1f,
                "tall phone sheet top edge must not jump when keyboard opens (closed=${closedSheetBounds.top}, open=${openSheetBounds.top})",
            )
            assertTrue(
                openBodyBounds.bottom <= windowBounds.bottom - expectedKeyboardOffset - 15.dp,
                "scrollable sheet body must clear keyboard by body margin (bodyBottom=${openBodyBounds.bottom}, closedBodyBottom=${closedBodyBounds.bottom}, windowBottom=${windowBounds.bottom}, kb=$expectedKeyboardOffset)",
            )

            runOnIdle { dispatchKeyboard?.invoke(KeyboardParams(height = 0f, duration = 0f)) }
            waitForIdle()

            val reopenedClosedSheetBounds = onNodeWithTag("phone-sheet-surface").getUnclippedBoundsInRoot()
            assertTrue(
                kotlin.math.abs((reopenedClosedSheetBounds.bottom - windowBounds.bottom).value) <= 1f,
                "sheet surface must remain anchored to bottom after keyboard closes",
            )
            assertTrue(
                kotlin.math.abs((reopenedClosedSheetBounds.top - closedSheetBounds.top).value) <= 1f,
                "sheet top edge must remain steady after keyboard closes",
            )
        }
}
