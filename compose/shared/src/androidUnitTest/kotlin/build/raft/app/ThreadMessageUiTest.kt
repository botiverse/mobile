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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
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
import build.raft.app.data.peekResolvedMessageUiFromMetadata
import build.raft.app.data.resolveMessageUiFromMetadata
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
import build.raft.app.thread.messageUiTableCellTestTag
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.rememberThreadMessageGenUiEnabled
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose UI tests for inline generative UI (`#wg-mobile-sync:#524`,
 * `docs/contracts/message-gen-ui.md`, botiverse/slock #18954 / #18957 / #18981):
 * - Server feature flag `message_gen_ui_v0` off vs on, cold `Dispatchers.Default` hydration, and dynamic kill-switch teardown
 * - Markdown message text always drawn above the generated view slot
 * - All 4 mandatory L5 untrusted-input security defenses on `snapshot` (including single-`RaftText` mid-sentence `LinkAnnotation.Clickable`)
 * - Shared column widths across `<table>` header and body rows with unequal cell text lengths
 * - `View source` modal dialog opening `metadata.source` and closing
 * - Interactive `events` hint across locales (`en`, `zh-CN`, `ja`) and omission when static
 * - Native Compose `<Chart>` (`line`, `bar`, `area`, invalid reason, `> 500` rows truncation) & DS static controls in light & dark themes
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

    private fun projectedMetadata(
        actionMetadataJson: String,
        warmCache: Boolean = true,
    ): Map<String, String> =
        wireJson
            .decodeFromString(WireActionCardMetadata.serializer(), actionMetadataJson)
            .toMessageItemMetadata()
            .also { metadata ->
                if (warmCache) resolveMessageUiFromMetadata(metadata)
            }

    private fun messageUiWireJson(
        root: JsonElement,
        source: String = "export default function View() { return <div />; }\n",
        version: Int = 1,
        registryVersion: String = "raft-message-ui@1",
        sourceHash: String = MESSAGE_UI_FIXTURE_SOURCE_HASH,
    ): String =
        buildJsonObject {
            put("kind", "message-ui")
            put("version", version)
            put("source", source)
            put("sourceHash", sourceHash)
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

    private fun ComposeUiTest.shownTexts(): List<String> {
        val textNodes =
            onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        val editableNodes =
            onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.EditableText)?.text }
        return textNodes + editableNodes
    }

    private fun ComposeUiTest.textLayoutFor(exactText: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        onNode(hasText(exactText), useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun featureFlagOffRendersMarkdownTextOnlyAndDynamicToggleMountsColdViewAndTearsDown() =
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
            // Use a fresh uncached sourceHash to exercise cold-cache Dispatchers.Default produceState hydration.
            val coldFixtureJson =
                JsonObject(
                    Json.parseToJsonElement(MESSAGE_UI_FIXTURE_JSON).jsonObject.toMutableMap().apply {
                        put("sourceHash", JsonPrimitive("b".repeat(64)))
                    },
                ).toString()
            val coldMetadata = projectedMetadata(coldFixtureJson, warmCache = false)
            assertNull(peekResolvedMessageUiFromMetadata(coldMetadata))
            val item = messageItem(metadata = coldMetadata)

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

            // 2. Server enables `message_gen_ui_v0`: cold payload resolves off-UI-thread and mounts under Markdown text.
            flagEnabledOnServer = true
            runBlocking { flags.prefetch(serverId, forceRefresh = true) }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(hasTestTag(MessageUiFrameTestTag), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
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
    fun unsupportedMessageUiRendersOneLineMobileUpdateNoticeUnderMarkdownText() =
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
                texts.any { it == "This view uses a newer format. Update the app to see it." },
                "renders mobile unsupported 1-line notice: $texts",
            )
            assertFalse(texts.any { "Future view" in it })

            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            waitForIdle()
            assertTrue(shownTexts().any { it == "此视图使用了较新的格式，升级应用后即可查看。" })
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
    fun l5DefenseHttpsOnlyMidSentenceLinksRenderInSingleTextAndInvokeUnifiedCallbackWhileUnsafeLinksDoNotOpen() =
        runRobolectricComposeUiTest {
            val openedUrls = mutableListOf<String>()
            var threadOpenedCount = 0
            val safeSentence = "Read the docs and raft.yaml for details"
            val unsafeSentence = "Unsafe js, data, and http links"
            val root =
                Json.parseToJsonElement(
                    """{
                      "tag": "div",
                      "children": [
                        {
                          "tag": "p",
                          "children": [
                            "Read the ",
                            {"tag": "a", "props": {"href": "https://raft.build/docs"}, "children": ["docs"]},
                            " and ",
                            {"tag": "code", "children": ["raft.yaml"]},
                            " for details"
                          ]
                        },
                        {
                          "tag": "p",
                          "children": [
                            "Unsafe ",
                            {"tag": "a", "props": {"href": "javascript:alert(1)"}, "children": ["js"]},
                            ", ",
                            {"tag": "a", "props": {"href": "data:text/html,<script>alert(1)</script>"}, "children": ["data"]},
                            ", and ",
                            {"tag": "a", "props": {"href": "http://example.com"}, "children": ["http"]},
                            " links"
                          ]
                        }
                      ]
                    }""",
                )
            showMessageRow(
                message = messageItem(projectedMetadata(messageUiWireJson(root))),
                onOpenUrl = { openedUrls += it },
                onOpenThread = { threadOpenedCount += 1 },
            )

            // Both sentences render as single unfragmented RaftText paragraphs (zero FlowRow split around <a> or <code>).
            onNodeWithText(safeSentence, useUnmergedTree = true).assertExists()
            onNodeWithText(unsafeSentence, useUnmergedTree = true).assertExists()

            // Unsafe links carry zero LinkAnnotations and clicking their glyph centers opens nothing.
            val unsafeLayout = textLayoutFor(unsafeSentence)
            val unsafeAnnotated = unsafeLayout.layoutInput.text
            assertTrue(
                unsafeAnnotated.getLinkAnnotations(0, unsafeAnnotated.length).isEmpty(),
                "javascript:, data:, and http:// anchors must carry zero LinkAnnotations",
            )
            for (word in listOf("js", "data", "http")) {
                val idx = unsafeAnnotated.text.indexOf(word)
                assertTrue(idx >= 0)
                val center = unsafeLayout.getBoundingBox(idx + 1).center
                onNode(hasText(unsafeSentence), useUnmergedTree = true).performTouchInput { click(center) }
                waitForIdle()
            }
            assertEquals(emptyList(), openedUrls, "unsafe links must never invoke onOpenUrl")

            // Safe https:// mid-sentence link carries LinkAnnotation.Clickable("https://raft.build/docs") and opens on tap.
            val safeLayout = textLayoutFor(safeSentence)
            val safeAnnotated = safeLayout.layoutInput.text
            val linkRanges = safeAnnotated.getLinkAnnotations(0, safeAnnotated.length)
            assertEquals(1, linkRanges.size)
            val clickable = linkRanges.single().item as LinkAnnotation.Clickable
            assertEquals("https://raft.build/docs", clickable.tag)
            assertEquals("docs", safeAnnotated.text.substring(linkRanges.single().start, linkRanges.single().end))

            val docsCharIndex = safeAnnotated.text.indexOf("docs") + 1
            val docsCenter = safeLayout.getBoundingBox(docsCharIndex).center
            onNode(hasText(safeSentence), useUnmergedTree = true).performTouchInput { click(docsCenter) }
            waitForIdle()

            assertEquals(listOf("https://raft.build/docs"), openedUrls)
            assertEquals(0, threadOpenedCount, "tapping inside MessageUiFrame must not trigger row-level thread open")
        }

    @Test
    fun tableSharesColumnWidthsAcrossHeaderAndBodyRowsWithUnequalCellLengths() =
        runRobolectricComposeUiTest {
            val root =
                Json.parseToJsonElement(
                    """{
                      "tag": "table",
                      "children": [
                        {
                          "tag": "thead",
                          "children": [
                            {
                              "tag": "tr",
                              "children": [
                                {"tag": "th", "children": ["ID"]},
                                {"tag": "th", "children": ["Deployment Environment Configuration"]}
                              ]
                            }
                          ]
                        },
                        {
                          "tag": "tbody",
                          "children": [
                            {
                              "tag": "tr",
                              "children": [
                                {"tag": "td", "children": ["deployment-production-eu-central-cluster-01"]},
                                {"tag": "td", "children": ["OK"]}
                              ]
                            },
                            {
                              "tag": "tr",
                              "children": [
                                {"tag": "td", "children": ["srv-2"]},
                                {"tag": "td", "children": ["Degraded — retrying health check"]}
                              ]
                            }
                          ]
                        }
                      ]
                    }""",
                )
            showMessageRow(messageItem(projectedMetadata(messageUiWireJson(root))))

            fun bounds(row: Int, col: Int) =
                onNodeWithTag(messageUiTableCellTestTag(row, col), useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .boundsInRoot

            val r0c0 = bounds(0, 0)
            val r1c0 = bounds(1, 0)
            val r2c0 = bounds(2, 0)
            assertTrue(abs(r0c0.left - r1c0.left) <= 0.5f && abs(r1c0.left - r2c0.left) <= 0.5f, "col 0 left aligned: $r0c0 / $r1c0 / $r2c0")
            assertTrue(abs(r0c0.right - r1c0.right) <= 0.5f && abs(r1c0.right - r2c0.right) <= 0.5f, "col 0 right aligned: $r0c0 / $r1c0 / $r2c0")

            val r0c1 = bounds(0, 1)
            val r1c1 = bounds(1, 1)
            val r2c1 = bounds(2, 1)
            assertTrue(abs(r0c1.left - r1c1.left) <= 0.5f && abs(r1c1.left - r2c1.left) <= 0.5f, "col 1 left aligned: $r0c1 / $r1c1 / $r2c1")
            assertTrue(abs(r0c1.right - r1c1.right) <= 0.5f && abs(r1c1.right - r2c1.right) <= 0.5f, "col 1 right aligned: $r0c1 / $r1c1 / $r2c1")
            assertTrue(r0c1.left >= r0c0.right, "col 1 starts after col 0 vertical hairline: $r0c0 vs $r0c1")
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
                val expectedBody = item.body
                assertTrue(texts.any { expectedBody in it }, "$label keeps message body above: $texts")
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
            onAllNodesWithTag(MessageUiChartLegendTestTag, useUnmergedTree = true).assertCountEquals(2)
            val lineCharts = onAllNodesWithTag("thread_message_ui_chart_line", useUnmergedTree = true)
            lineCharts.assertCountEquals(2)
            lineCharts[0].assertContentDescriptionEquals("Latency. Line chart of latency, 2 rows")
            lineCharts[1].assertContentDescriptionEquals("Line chart of v, 500 rows")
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
