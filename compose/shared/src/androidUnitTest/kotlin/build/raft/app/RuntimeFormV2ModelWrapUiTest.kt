package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.runtimeform.v2.ParsedRuntimeFormV2
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Choice
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Field
import build.raft.app.data.runtimeform.v2.RuntimeFormV2FieldKind
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loaded
import build.raft.app.data.runtimeform.v2.RuntimeFormV2OptionSourceKey
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Source
import build.raft.app.data.runtimeform.v2.RuntimeFormV2SourceKind
import build.raft.app.data.runtimeform.v2.RuntimeFormV2UnavailableChoice
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Robolectric Compose UI tests for `#wg-mobile-sync:#650` (`botiverse/slock#20433`):
 * on a narrow phone screen, opening the Model combobox wraps long saved custom/unlisted/unavailable
 * model IDs (both slash/hyphen IDs and unbroken tokens) and the "Use “…”" custom-input row in full
 * without truncation, while normal listed options keep the two-line ellipsis clamp.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h800dp")
class RuntimeFormV2ModelWrapUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private fun optionRow(label: String) =
        hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(layouts)
        }
        return layouts.first()
    }

    private fun assertWrappedInFull(layout: TextLayoutResult, expectedText: String, context: String) {
        assertFalse(layout.didOverflowHeight, "$context must not overflow vertically")
        assertFalse((0 until layout.lineCount).any { layout.isLineEllipsized(it) }, "$context must not ellipsize any line")
        assertEquals(expectedText.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true), "$context must render every character")
        assertTrue(layout.lineCount > 2, "$context expected >2 lines on 320dp phone, got ${layout.lineCount}")
    }

    private fun assertClampedAtTwoLines(layout: TextLayoutResult, context: String) {
        assertEquals(2, layout.lineCount, "$context must clamp to 2 lines")
        assertTrue(layout.isLineEllipsized(1), "$context second line must be ellipsized")
    }

    private fun modelForm(
        allowCustom: Boolean,
        extraOptions: List<RuntimeFormV2Choice> = emptyList(),
        unavailableOptions: List<RuntimeFormV2UnavailableChoice> = emptyList(),
    ): RuntimeFormV2Loaded =
        RuntimeFormV2Loaded(
            form =
                ParsedRuntimeFormV2(
                    runtimeId = "pi",
                    schemaVersion = "2",
                    fields =
                        listOf(
                            RuntimeFormV2Field(
                                key = "model",
                                kind = RuntimeFormV2FieldKind.Select,
                                required = false,
                                advanced = false,
                                label = "Model",
                                optionSourceId = "model",
                            )
                        ),
                    optionSources =
                        mapOf(
                            "model" to
                                RuntimeFormV2OptionSourceKey(
                                    sourceId = "model",
                                    kind = RuntimeFormV2SourceKind.Select,
                                    key = "model",
                                )
                        ),
                    blockingFieldKeys = emptyList(),
                ),
            sources =
                mapOf(
                    "model" to
                        RuntimeFormV2Source(
                            sourceId = "model",
                            kind = RuntimeFormV2SourceKind.Select,
                            pointer = "/properties/model",
                            options =
                                listOf(
                                    RuntimeFormV2Choice("claude-sonnet-4-5", "Claude Sonnet 4.5"),
                                ) + extraOptions,
                            unavailableOptions = unavailableOptions,
                            customValueAllowed = allowCustom,
                        )
                ),
        )

    @Test
    fun customModelSavedRowAndUseCustomRowWrapInFullWhileListedOptionClamps() =
        runRobolectricComposeUiTest {
            val savedLongId = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long-custom-id-2027"
            val listedLongLabel = "Very long listed model name that should still clamp at two lines in the open model picker list on narrow phones"
            val typedUnbrokenId = "customunbrokenfireworksmodelid0123456789abcdefghijklmnopqrstuvwxyz0123456789abcdef"
            val loaded =
                modelForm(
                    allowCustom = true,
                    extraOptions = listOf(RuntimeFormV2Choice("listed-long", listedLongLabel)),
                )
            var currentModel by mutableStateOf(savedLongId)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        RuntimeFormV2Fields(
                            loaded = loaded,
                            values = mapOf("model" to JsonPrimitive(currentModel)),
                            onChange = { _, next ->
                                (next as? JsonPrimitive)?.contentOrNull?.let { currentModel = it }
                            },
                            errors = emptyMap(),
                            serverErrorKeys = emptySet(),
                            serverMessage = null,
                            editing = true,
                            advancedOpen = false,
                            onAdvancedOpenChange = {},
                            enabled = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Model, $savedLongId").performClick()
            waitForIdle()

            // Saved custom row wraps in full while normal listed row stays clamped at 2 lines.
            assertWrappedInFull(
                onNode(optionRow(savedLongId)).assertIsDisplayed().textLayout(),
                savedLongId,
                "saved custom model id",
            )
            assertClampedAtTwoLines(
                onNode(optionRow(listedLongLabel)).assertIsDisplayed().textLayout(),
                "normal listed model option",
            )

            // Typing an unbroken long custom model ID shows the "Use “…”" row wrapped in full and selectable.
            onNode(hasSetTextAction()).performTextInput(typedUnbrokenId)
            waitForIdle()
            val expectedCreateText = "Use “$typedUnbrokenId”"
            val createNode = onNode(optionRow(expectedCreateText)).assertIsDisplayed()
            assertWrappedInFull(createNode.textLayout(), expectedCreateText, "Use custom row")

            createNode.performClick()
            waitForIdle()
            assertEquals(typedUnbrokenId, currentModel)
        }

    @Test
    fun customModelUnavailableSelectedRowWrapsInFullAndMatchesModelIdSearch() =
        runRobolectricComposeUiTest {
            val savedModelId = "fireworks/deepseek-v4p1-flash-1214"
            val unavailableLongLabel =
                "Fireworks DeepSeek V4.1 Flash 1214 US Spot Dedicated Long Display Label Unavailable On This Computer"
            val loaded =
                modelForm(
                    allowCustom = true,
                    unavailableOptions =
                        listOf(
                            RuntimeFormV2UnavailableChoice(
                                value = savedModelId,
                                label = unavailableLongLabel,
                                reason = "Requires newer runtime",
                            )
                        ),
                )

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        RuntimeFormV2Fields(
                            loaded = loaded,
                            values = mapOf("model" to JsonPrimitive(savedModelId)),
                            onChange = { _, _ -> },
                            errors = emptyMap(),
                            serverErrorKeys = emptySet(),
                            serverMessage = null,
                            editing = true,
                            advancedOpen = false,
                            onAdvancedOpenChange = {},
                            enabled = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Model, $unavailableLongLabel").performClick()
            waitForIdle()
            assertWrappedInFull(
                onNode(optionRow(unavailableLongLabel)).assertIsDisplayed().textLayout(),
                unavailableLongLabel,
                "custom allow unavailableSelected row",
            )

            // Searching by the raw model ID still keeps the unavailableSelected row visible (label != value).
            onNode(hasSetTextAction()).performTextInput("deepseek-v4p1")
            waitForIdle()
            assertWrappedInFull(
                onNode(optionRow(unavailableLongLabel)).assertIsDisplayed().textLayout(),
                unavailableLongLabel,
                "filtered unavailableSelected row",
            )
        }

    @Test
    fun nonCustomUnlistedSavedRowWrapsInFullAtTopOfSearchableSheet() =
        runRobolectricComposeUiTest {
            val unlistedLongId = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long-unlisted-id-2027"
            // > 10 options forces Sheet presentation; saved unlisted ID must appear at the top and wrap in full.
            val manyListed = (1..12).map { RuntimeFormV2Choice("model-$it", "Listed Model $it") }
            val loaded = modelForm(allowCustom = false, extraOptions = manyListed)

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        RuntimeFormV2Fields(
                            loaded = loaded,
                            values = mapOf("model" to JsonPrimitive(unlistedLongId)),
                            onChange = { _, _ -> },
                            errors = emptyMap(),
                            serverErrorKeys = emptySet(),
                            serverMessage = null,
                            editing = true,
                            advancedOpen = false,
                            onAdvancedOpenChange = {},
                            enabled = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Model, $unlistedLongId").performClick()
            waitForIdle()
            assertWrappedInFull(
                onNode(optionRow(unlistedLongId)).assertIsDisplayed().textLayout(),
                unlistedLongId,
                "non-custom unlisted row in searchable sheet",
            )
        }

    @Test
    fun nonCustomUnavailableSelectedSavedRowWrapsInFullInAnchoredList() =
        runRobolectricComposeUiTest {
            val unavailableLongLabel = "accounts/fireworks/routers/deepseek-v4p1-flash-1214-us-spot-long-unavailable-id-2027"
            val loaded =
                modelForm(
                    allowCustom = false,
                    unavailableOptions =
                        listOf(
                            RuntimeFormV2UnavailableChoice(
                                value = unavailableLongLabel,
                                label = unavailableLongLabel,
                                reason = "Requires newer runtime",
                            )
                        ),
                )

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        RuntimeFormV2Fields(
                            loaded = loaded,
                            values = mapOf("model" to JsonPrimitive(unavailableLongLabel)),
                            onChange = { _, _ -> },
                            errors = emptyMap(),
                            serverErrorKeys = emptySet(),
                            serverMessage = null,
                            editing = true,
                            advancedOpen = false,
                            onAdvancedOpenChange = {},
                            enabled = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Model, $unavailableLongLabel").performClick()
            waitForIdle()
            assertWrappedInFull(
                onNode(optionRow(unavailableLongLabel)).assertIsDisplayed().textLayout(),
                unavailableLongLabel,
                "non-custom unavailableSelected row in anchored list",
            )
        }
}
