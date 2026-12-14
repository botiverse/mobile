@file:OptIn(
    androidx.compose.ui.test.ExperimentalTestApi::class,
    build.raft.app.RaftCoreInternalApi::class,
)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.CHART_MAX_ROWS
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MAX_SNAPSHOT_DEPTH
import build.raft.app.data.MAX_SNAPSHOT_NODES
import build.raft.app.data.MAX_SNAPSHOT_TEXT_CHARS
import build.raft.app.data.MessageUiTest.Companion.MESSAGE_UI_FIXTURE_JSON
import build.raft.app.data.MessageUiTest.Companion.MESSAGE_UI_FIXTURE_SOURCE_HASH
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadMessageGenUiEnabled
import build.raft.app.thread.MessageUiChartInvalidTestTag
import build.raft.app.thread.MessageUiChartLegendTestTag
import build.raft.app.thread.MessageUiChartTruncatedTestTag
import build.raft.app.thread.MessageUiFailedNoticeTestTag
import build.raft.app.thread.MessageUiFrameTestTag
import build.raft.app.thread.MessageUiInteractiveHintTestTag
import build.raft.app.thread.MessageUiSourceCodeTestTag
import build.raft.app.thread.MessageUiSourceDialogTestTag
import build.raft.app.thread.MessageUiUnsupportedNoticeTestTag
import build.raft.app.thread.MessageUiViewSourceButtonTestTag
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.rememberThreadMessageGenUiEnabled
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose UI tests for inline generative UI (`#wg-mobile-sync:#524`,
 * `docs/contracts/message-gen-ui.md`, botiverse/slock #18954 / #18957 / #18981):
 * - Server feature flag `message_gen_ui_v0` off vs on and dynamic kill-switch teardown
 * - Markdown message text always drawn above the generated view slot
 * - All 4 mandatory L5 untrusted-input security defenses on `snapshot`
 * - `View source` modal dialog opening `metadata.source` and closing
 * - Interactive `events` hint across locales (`en`, `zh-CN`, `ja`) and omission when static
 * - Native Compose `<Chart>` (`line`, `bar`, `area`, invalid reason, `> 500` rows truncation) in light & dark themes
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ThreadMessageUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val wireJson = Json { ignoreUnknownKeys = true }
    private var previousLocale = StringDesc.localeType

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-message-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        PagerManager.unregister(livePager)
    }

    private fun projectedMetadata(actionMetadataJson: String): Map<String, String> =
        wireJson.decodeFromString(WireActionCardMetadata.serializer(), actionMetadataJson).toMessageItemMetadata()

    private fun messageUiWireJson(
        root: JsonElement,
        source: String = "export default function View() { return <div />; }\n",
        version: Int = 1,
        registryVersion: String = "raft-message-ui@1",
    ): String =
        buildJsonObject {
            put("kind", "message-ui")
            put("version", version)
            put("source", source)
            put("sourceHash", MESSAGE_UI_FIXTURE_SOURCE_HASH)
            put("registryVersion", registryVersion)
            put(
                "snapshot",
                buildJsonObject {
                    put("protocolVersion", 2)
                    put("stateSeq", 0)
                    put("root", root)
                },
            )
        }.toString()

    private fun messageItem(
        metadata: Map<String, String>,
        body: String = "Weekly signups summary: **Mon 4**, **Tue 7**.",
        authorName: String = "Lagoon",
    ) =
        RaftThreadMessageItem(
            id = "88a1b2c3-1111-4111-8111-111111111111",
            authorId = "agent-lagoon",
            authorName = authorName,
            authorKind = "agent",
            avatarLabel = "L",
            timestampLabel = "2026-12-14T05:00:00Z",
            body = body,
            metadata = metadata,
        )

    private fun ComposeUiTest.showMessageRow(
        message: RaftThreadMessageItem,
        genUiEnabled: Boolean = true,
        forceDark: Boolean = false,
        onOpenUrl: (String) -> Unit = {},
        onOpenThread: () -> Unit = {},
    ) {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(livePager),
                LocalThreadMessageGenUiEnabled provides genUiEnabled,
            ) {
                RaftDesignSystemTheme(forceDark = forceDark) {
                    Column(Modifier.width(390.dp)) {
                        ThreadMessageCard(
                            message = message,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "5:00 AM",
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = { onOpenThread() },
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = onOpenUrl,
                            onJumpToQuotedMessage = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.shownTexts(): List<String> =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    @Test
    fun featureFlagOffRendersMarkdownTextOnlyAndDynamicToggleMountsAndTearsDownGeneratedView() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val serverId = ServerId("s1")
            var flagEnabledOnServer = false
            val flags =
                SharedServerFeatureFlags(
                    object : RaftFeatureFlagsApi {
                        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                            HomeNetworkResponse(
                                code = 200,
                                bodyText =
                                    """{"evaluations":[{"key":"message_gen_ui_v0","enabled":$flagEnabledOnServer,"reason":"server_rule"}]}""",
                            )
                    },
                )
            val item = messageItem(metadata = projectedMetadata(MESSAGE_UI_FIXTURE_JSON))

            setContent {
                val enabled = rememberThreadMessageGenUiEnabled(flags = flags, serverId = serverId)
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadMessageGenUiEnabled provides enabled,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.width(390.dp)) {
                            ThreadMessageCard(
                                message = item,
                                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                                timestampLabel = "5:00 AM",
                                onShowActions = {},
                                onOpenMember = {},
                                onOpenThread = {},
                                onOpenTask = {},
                                onOpenTaskStatusMenu = {},
                                onToggleReaction = {},
                                onOpenAttachment = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                                onJumpToQuotedMessage = {},
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // 1. Flag unresolved / false: normal Markdown text renders, nothing rendered under it.
            assertTrue(shownTexts().any { "Weekly signups summary: Mon 4, Tue 7." in it })
            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(MessageUiUnsupportedNoticeTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(MessageUiFailedNoticeTestTag, useUnmergedTree = true).assertDoesNotExist()
            assertFalse(shownTexts().any { it == "Generated view" })

            // 2. Server enables `message_gen_ui_v0`: Markdown text stays above and generated view mounts under it.
            flagEnabledOnServer = true
            runBlocking { flags.prefetch(serverId, forceRefresh = true) }
            waitForIdle()

            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertExists()
            val enabledTexts = shownTexts()
            assertTrue(enabledTexts.any { "Weekly signups summary: Mon 4, Tue 7." in it }, "Markdown stays above: $enabledTexts")
            assertTrue(enabledTexts.any { it == "Generated view" }, "host frame label: $enabledTexts")
            assertTrue(enabledTexts.any { it == "by Lagoon" }, "host frame author: $enabledTexts")
            assertTrue(enabledTexts.any { it == "Weekly signups" }, "snapshot heading: $enabledTexts")
            assertTrue(enabledTexts.any { it == "Count 1" }, "snapshot button text: $enabledTexts")
            assertTrue(enabledTexts.any { it == "Full report" }, "snapshot link text: $enabledTexts")
            assertTrue(
                enabledTexts.any { it == "Interactive in the web or desktop app." },
                "interactive hint shown for fixture button click event: $enabledTexts",
            )

            val markdownTop =
                onNodeWithText("Weekly signups summary:", substring = true, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot
                    .top
            val frameTop =
                onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot
                    .top
            assertTrue(markdownTop < frameTop, "Markdown text ($markdownTop) must render above MessageUiFrame ($frameTop)")

            // 3. Turning `message_gen_ui_v0` off dynamically hides the mounted generated view immediately.
            flagEnabledOnServer = false
            runBlocking { flags.prefetch(serverId, forceRefresh = true) }
            waitForIdle()

            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertDoesNotExist()
            assertTrue(shownTexts().any { "Weekly signups summary: Mon 4, Tue 7." in it })
        }

    @Test
    fun unsupportedMessageUiRendersOneLineUnsupportedNoticeUnderMarkdownText() =
        runRobolectricComposeUiTest {
            val unsupportedJson =
                messageUiWireJson(
                    root = Json.parseToJsonElement("""{"tag":"div","children":["Future view"]}"""),
                    version = 2,
                )
            showMessageRow(
                message = messageItem(metadata = projectedMetadata(unsupportedJson), body = "Plain fallback above."),
                genUiEnabled = true,
            )

            val texts = shownTexts()
            assertTrue(texts.any { "Plain fallback above." in it }, "keeps message text above: $texts")
            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(MessageUiUnsupportedNoticeTestTag, useUnmergedTree = true).assertExists()
            assertTrue(
                texts.any { it == "This view needs a newer version of Raft. Reload to see it." },
                "renders unsupported 1-line notice: $texts",
            )
            assertFalse(texts.any { "Future view" in it })
        }

    @Test
    fun l5DefenseUnknownAndDisallowedNodeTagsAreSkippedWhileValidSiblingsRender() =
        runRobolectricComposeUiTest {
            val root =
                Json.parseToJsonElement(
                    """{
                      "tag": "div",
                      "children": [
                        {"tag": "h3", "children": ["Trusted heading"]},
                        {"tag": "script", "children": ["window.evilPayload = 1"]},
                        {"tag": "style", "children": [".spoof { position: fixed }"]},
                        {"tag": "iframe", "props": {"src": "https://evil.example/embed"}, "children": ["iframe fallback"]},
                        {"tag": "CustomFoo", "children": ["customWidgetSecret"]},
                        {"tag": "p", "children": ["Safe sibling paragraph"]}
                      ]
                    }""",
                )
            showMessageRow(messageItem(projectedMetadata(messageUiWireJson(root))))

            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertExists()
            val texts = shownTexts()
            assertTrue(texts.any { it == "Trusted heading" }, "valid h3 renders: $texts")
            assertTrue(texts.any { it == "Safe sibling paragraph" }, "valid p sibling renders: $texts")
            assertFalse(texts.any { "evilPayload" in it }, "script tag skipped: $texts")
            assertFalse(texts.any { "spoof" in it }, "style tag skipped: $texts")
            assertFalse(texts.any { "iframe fallback" in it }, "iframe tag skipped: $texts")
            assertFalse(texts.any { "customWidgetSecret" in it }, "unknown CustomFoo tag skipped: $texts")
        }

    @Test
    fun l5DefenseRawHtmlPropAndHtmlMarkupTextRenderAsPlainLiterals() =
        runRobolectricComposeUiTest {
            val literalHtmlText = "<b>raw</b><script>alert(1)</script>"
            val root =
                buildJsonObject {
                    put("tag", "div")
                    put(
                        "props",
                        buildJsonObject {
                            put(
                                "dangerouslySetInnerHTML",
                                buildJsonObject {
                                    put("__html", "<h1>InjectedDomNode</h1><script>alert(9)</script>")
                                },
                            )
                            put("innerHTML", "<em>InjectedInner</em>")
                        },
                    )
                    put(
                        "children",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("tag", "p")
                                    put("children", buildJsonArray { add(JsonPrimitive(literalHtmlText)) })
                                },
                            )
                        },
                    )
                }
            showMessageRow(messageItem(projectedMetadata(messageUiWireJson(root))))

            val texts = shownTexts()
            assertTrue(
                texts.any { it == literalHtmlText },
                "HTML markup inside text child must render verbatim as an escaped/literal string: $texts",
            )
            assertFalse(texts.any { "InjectedDomNode" in it }, "dangerouslySetInnerHTML must be ignored: $texts")
            assertFalse(texts.any { "InjectedInner" in it }, "innerHTML must be ignored: $texts")
        }

    @Test
    fun l5DefenseHttpsOnlyLinksInvokeUnifiedCallbackWhileUnsafeLinksDoNotOpen() =
        runRobolectricComposeUiTest {
            val openedUrls = mutableListOf<String>()
            var threadOpenedCount = 0
            val root =
                Json.parseToJsonElement(
                    """{
                      "tag": "div",
                      "children": [
                        {"tag": "div", "children": [{"tag": "a", "props": {"href": "javascript:alert(1)"}, "children": ["Js link"]}]},
                        {"tag": "div", "children": [{"tag": "a", "props": {"href": "data:text/html,<script>alert(1)</script>"}, "children": ["Data link"]}]},
                        {"tag": "div", "children": [{"tag": "a", "props": {"href": "http://example.com"}, "children": ["Http link"]}]},
                        {"tag": "div", "children": [{"tag": "a", "props": {"href": "https://raft.build/docs"}, "children": ["Raft docs"]}]}
                      ]
                    }""",
                )
            showMessageRow(
                message = messageItem(projectedMetadata(messageUiWireJson(root))),
                onOpenUrl = { openedUrls += it },
                onOpenThread = { threadOpenedCount += 1 },
            )

            // Unsafe schemes render their text plainly with NO click handler.
            for (unsafeLabel in listOf("Js link", "Data link", "Http link")) {
                onNodeWithText(unsafeLabel, useUnmergedTree = true).assertExists()
                onNode(hasText(unsafeLabel) and hasClickAction(), useUnmergedTree = true).assertDoesNotExist()
                onNodeWithText(unsafeLabel, useUnmergedTree = true).performClick()
                waitForIdle()
            }
            assertEquals(emptyList(), openedUrls, "unsafe links must never invoke onOpenUrl")

            // Valid https:// link has a click action and invokes the unified URL callback without opening the reply thread.
            onNode(hasText("Raft docs") and hasClickAction(), useUnmergedTree = true).assertExists()
            onNodeWithText("Raft docs", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("https://raft.build/docs"), openedUrls)
            assertEquals(0, threadOpenedCount, "tapping inside MessageUiFrame must not trigger row-level thread open")
        }

    @Test
    fun l5DefenseExceedingMaxDepthMaxNodesOrMaxTextLengthDegradesToFailedNotice() =
        runRobolectricComposeUiTest {
            fun nestedRoot(depth: Int): JsonObject {
                var node = buildJsonObject {
                    put("tag", "span")
                    put("children", buildJsonArray { add(JsonPrimitive("deep")) })
                }
                repeat(depth) {
                    val child = node
                    node = buildJsonObject {
                        put("tag", "div")
                        put("children", buildJsonArray { add(child) })
                    }
                }
                return node
            }

            val overDepthItem =
                messageItem(
                    metadata = projectedMetadata(messageUiWireJson(nestedRoot(MAX_SNAPSHOT_DEPTH + 1))),
                    body = "Over depth message.",
                )
            val overNodesItem =
                messageItem(
                    metadata =
                        projectedMetadata(
                            messageUiWireJson(
                                buildJsonObject {
                                    put("tag", "div")
                                    put(
                                        "children",
                                        JsonArray(List(MAX_SNAPSHOT_NODES) { buildJsonObject { put("tag", "span") } }),
                                    )
                                },
                            ),
                        ),
                    body = "Over nodes message.",
                )
            val overTextItem =
                messageItem(
                    metadata =
                        projectedMetadata(
                            messageUiWireJson(
                                buildJsonObject {
                                    put("tag", "p")
                                    put(
                                        "children",
                                        buildJsonArray { add(JsonPrimitive("a".repeat(MAX_SNAPSHOT_TEXT_CHARS + 1))) },
                                    )
                                },
                            ),
                        ),
                    body = "Over text length message.",
                )

            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var currentItem by mutableStateOf(overDepthItem)
            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadMessageGenUiEnabled provides true,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.width(390.dp)) {
                            ThreadMessageCard(
                                message = currentItem,
                                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                                timestampLabel = "5:00 AM",
                                onShowActions = {},
                                onOpenMember = {},
                                onOpenThread = {},
                                onOpenTask = {},
                                onOpenTaskStatusMenu = {},
                                onToggleReaction = {},
                                onOpenAttachment = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                                onJumpToQuotedMessage = {},
                            )
                        }
                    }
                }
            }

            for ((label, item) in listOf("depth > 32" to overDepthItem, "nodes > 2000" to overNodesItem, "text > 32768" to overTextItem)) {
                currentItem = item
                waitForIdle()
                onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertDoesNotExist()
                onNodeWithTag(MessageUiFailedNoticeTestTag, useUnmergedTree = true).assertExists()
                val texts = shownTexts()
                assertTrue(texts.any { item.body in it }, "$label keeps message body above: $texts")
                assertTrue(texts.any { it == "This view could not be shown." }, "$label shows failed notice: $texts")
            }
        }

    @Test
    fun viewSourceModalOpensDisplaysAgentSourceCodeAndCloses() =
        runRobolectricComposeUiTest {
            showMessageRow(messageItem(projectedMetadata(MESSAGE_UI_FIXTURE_JSON)))

            onNodeWithTag(MessageUiSourceDialogTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(MessageUiViewSourceButtonTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            onNodeWithTag(MessageUiSourceDialogTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(MessageUiSourceCodeTestTag, useUnmergedTree = true).assertExists()
            val dialogTexts = shownTexts()
            assertTrue(dialogTexts.any { it == "Source of the view by Lagoon" }, "dialog title: $dialogTexts")
            assertTrue(
                dialogTexts.any { "export default function Signups()" in it },
                "dialog renders agent TSX source: $dialogTexts",
            )

            onNodeWithContentDescription("Close").performClick()
            waitForIdle()
            onNodeWithTag(MessageUiSourceDialogTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun interactiveEventsHintLocalizesAcrossLocalesAndOmitsWhenStatic() =
        runRobolectricComposeUiTest {
            val interactiveItem = messageItem(projectedMetadata(MESSAGE_UI_FIXTURE_JSON))
            val staticRoot = Json.parseToJsonElement("""{"tag":"div","children":[{"tag":"p","children":["Static summary"]}]}""")
            val staticItem = messageItem(projectedMetadata(messageUiWireJson(staticRoot)))

            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var currentItem by mutableStateOf(interactiveItem)
            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadMessageGenUiEnabled provides true,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.width(390.dp)) {
                            ThreadMessageCard(
                                message = currentItem,
                                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                                timestampLabel = "5:00 AM",
                                onShowActions = {},
                                onOpenMember = {},
                                onOpenThread = {},
                                onOpenTask = {},
                                onOpenTaskStatusMenu = {},
                                onToggleReaction = {},
                                onOpenAttachment = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                                onJumpToQuotedMessage = {},
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // English
            onNodeWithTag(MessageUiInteractiveHintTestTag, useUnmergedTree = true).assertExists()
            assertTrue(shownTexts().any { it == "Interactive in the web or desktop app." })

            // Simplified Chinese
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            waitForIdle()
            val zhTexts = shownTexts()
            assertTrue(zhTexts.any { it == "可在网页或桌面端交互。" }, "zh-CN interactive hint: $zhTexts")
            assertTrue(zhTexts.any { it == "生成的视图" }, "zh-CN frame label: $zhTexts")
            assertTrue(zhTexts.any { it == "由 Lagoon 生成" }, "zh-CN frame author: $zhTexts")
            assertTrue(zhTexts.any { it == "查看源代码" }, "zh-CN view source button: $zhTexts")

            // Japanese
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            waitForIdle()
            assertTrue(shownTexts().any { it == "Web版またはデスクトップ版で操作できます。" })

            // Restore English and switch to a static snapshot without `events`: hint disappears.
            StringDesc.localeType = AppLocale.English.stringDescLocaleType
            currentItem = staticItem
            waitForIdle()
            onNodeWithTag(MessageUiFrameTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(MessageUiInteractiveHintTestTag, useUnmergedTree = true).assertDoesNotExist()
            assertTrue(shownTexts().any { it == "Static summary" })
        }

    @Test
    fun chartsTablesAndControlsRenderInLightTheme() =
        verifyChartsTablesAndControlsRender(forceDark = false)

    @Test
    fun chartsTablesAndControlsRenderInDarkTheme() =
        verifyChartsTablesAndControlsRender(forceDark = true)

    private fun verifyChartsTablesAndControlsRender(forceDark: Boolean) =
        runRobolectricComposeUiTest {
            val truncatedRows =
                JsonArray(
                    List(CHART_MAX_ROWS + 40) { idx ->
                        buildJsonObject {
                            put("n", "R$idx")
                            put("v", idx)
                        }
                    },
                )
            val root =
                buildJsonObject {
                    put("tag", "div")
                    put(
                        "children",
                        buildJsonArray {
                            add(
                                Json.parseToJsonElement(
                                    """{"tag":"Chart","props":{"type":"bar","height":120,"x":"day","y":["web","app"],"title":"Signups","data":[{"day":"Mon","web":3,"app":1},{"day":"Tue","web":5,"app":2}]}}""",
                                ),
                            )
                            add(
                                Json.parseToJsonElement(
                                    """{"tag":"Chart","props":{"type":"line","height":120,"x":"day","y":"latency","title":"Latency","yLabel":"ms","data":[{"day":"Mon","latency":120},{"day":"Tue","latency":95}]}}""",
                                ),
                            )
                            add(
                                Json.parseToJsonElement(
                                    """{"tag":"Chart","props":{"type":"area","height":120,"x":"day","y":["ok","warn"],"stacked":true,"format":"percent","data":[{"day":"Mon","ok":80,"warn":20},{"day":"Tue","ok":90,"warn":10}]}}""",
                                ),
                            )
                            add(
                                Json.parseToJsonElement(
                                    """{"tag":"Chart","props":{"type":"pie","x":"day","y":"web","data":[{"day":"Mon","web":3}]}}""",
                                ),
                            )
                            add(
                                buildJsonObject {
                                    put("tag", "Chart")
                                    put(
                                        "props",
                                        buildJsonObject {
                                            put("type", "line")
                                            put("height", 120)
                                            put("x", "n")
                                            put("y", "v")
                                            put("data", truncatedRows)
                                        },
                                    )
                                },
                            )
                            add(
                                Json.parseToJsonElement(
                                    """{
                                      "tag": "table",
                                      "children": [
                                        {"tag": "thead", "children": [{"tag": "tr", "children": [{"tag": "th", "children": ["Service"]}, {"tag": "th", "children": ["Status"]}]}]},
                                        {"tag": "tbody", "children": [{"tag": "tr", "children": [{"tag": "td", "children": ["API"]}, {"tag": "td", "children": ["Healthy"]}]}]}
                                      ]
                                    }""",
                                ),
                            )
                            add(
                                Json.parseToJsonElement(
                                    """{"tag":"input","props":{"type":"text","value":"filter-query"}}""",
                                ),
                            )
                        },
                    )
                }

            showMessageRow(
                message = messageItem(projectedMetadata(messageUiWireJson(root))),
                forceDark = forceDark,
            )

            onNodeWithTag("thread_message_ui_chart_bar", useUnmergedTree = true)
                .assertExists()
                .assertContentDescriptionEquals("Signups. Bar chart of web and app, 2 rows")
            onNodeWithTag(MessageUiChartLegendTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag("thread_message_ui_chart_line", useUnmergedTree = true)
                .assertContentDescriptionEquals("Latency. Line chart of latency, 2 rows")
            onNodeWithTag("thread_message_ui_chart_area", useUnmergedTree = true)
                .assertContentDescriptionEquals("Area chart of ok and warn, 2 rows")
            onNodeWithTag(MessageUiChartInvalidTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(MessageUiChartTruncatedTestTag, useUnmergedTree = true).assertExists()

            val texts = shownTexts()
            assertTrue(texts.any { """Chart can’t be drawn: type must be "line", "bar" or "area"""" == it }, "invalid chart copy: $texts")
            assertTrue(texts.any { it == "Showing the first 500 of 540 rows." }, "truncation notice: $texts")
            assertTrue(texts.any { it == "Service" } && texts.any { it == "Healthy" }, "table cells render: $texts")
            assertTrue(texts.any { it == "filter-query" }, "static input value renders: $texts")
        }
}
