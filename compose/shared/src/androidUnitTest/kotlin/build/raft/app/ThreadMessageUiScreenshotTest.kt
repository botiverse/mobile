@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.CHART_MAX_ROWS
import build.raft.app.data.MessageUiTest.Companion.MESSAGE_UI_FIXTURE_SOURCE_HASH
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.resolveMessageUiFromMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadMessageGenUiEnabled
import build.raft.app.thread.MessageUiNotice
import build.raft.app.thread.MessageUiNoticeKind
import build.raft.app.thread.ThreadMessageUiSlot
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric native-graphics screenshots of inline generative UI (`#wg-mobile-sync:#524`,
 * `docs/contracts/message-gen-ui.md`):
 *  1. `messageUi_structuredAndTable_en_light`: frame header, heading, mid-sentence `https://` link
 *     + inline `<code>`, bullet list, aligned 3-column multi-row table, and interactive hint (`en`, light).
 *  2. `messageUi_structuredAndTable_zh_dark`: localized CJK structured view & aligned table (`zh-CN`, dark).
 *  3. `messageUi_charts_light` / `messageUi_charts_dark`: `line` chart with 500-row truncation caption,
 *     stacked `bar` chart with legend, and `area` chart with legend (light & dark).
 *  4. `messageUi_staticControls_light`: Design System static controls (`RaftCheckbox`, `RaftRadio`,
 *     `RaftTextField`, `RaftSelectTrigger`, `RaftButton`, and bounded `RaftProgressBar` in a flex row).
 *  5. `messageUi_notices_light`: `unsupported` ("Update the app to see it.") and `failed` notices.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadMessageUiScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val wireJson = Json { ignoreUnknownKeys = true }
    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUpLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private fun warmMetadata(root: JsonElement, hashChar: Char): Map<String, String> {
        val wire =
            buildJsonObject {
                put("kind", "message-ui")
                put("version", 1)
                put("source", "export default function GeneratedView() { return <div />; }\n")
                put("sourceHash", hashChar.toString().repeat(64))
                put("registryVersion", "raft-message-ui@1")
                put(
                    "snapshot",
                    buildJsonObject {
                        put("protocolVersion", 2)
                        put("stateSeq", 0)
                        put("root", root)
                    },
                )
            }.toString()
        val metadata = wireJson.decodeFromString(WireActionCardMetadata.serializer(), wire).toMessageItemMetadata()
        // Pre-warm cache so `peekResolvedMessageUiFromMetadata` hits synchronously on frame 0.
        resolveMessageUiFromMetadata(metadata)
        return metadata
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h760dp-xxhdpi")
    fun messageUi_structuredAndTable_en_light() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        val metadata = warmMetadata(structuredAndTableRootEn(), hashChar = '1')
        captureSlot(
            name = "thread.message-ui.structured-table.light",
            appearance = RaftAppAppearance.Light,
            metadata = metadata,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h760dp-xxhdpi")
    fun messageUi_structuredAndTable_zh_dark() {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        val metadata = warmMetadata(structuredAndTableRootZh(), hashChar = '2')
        captureSlot(
            name = "thread.message-ui.structured-table.zh.dark",
            appearance = RaftAppAppearance.Dark,
            metadata = metadata,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h780dp-xxhdpi")
    fun messageUi_charts_light() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        captureCharts(
            name = "thread.message-ui.charts.light",
            appearance = RaftAppAppearance.Light,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h780dp-xxhdpi")
    fun messageUi_charts_dark() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        captureCharts(
            name = "thread.message-ui.charts.dark",
            appearance = RaftAppAppearance.Dark,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h460dp-xxhdpi")
    fun messageUi_staticControls_light() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        val metadata = warmMetadata(staticControlsRoot(), hashChar = '5')
        captureSlot(
            name = "thread.message-ui.static-controls.light",
            appearance = RaftAppAppearance.Light,
            metadata = metadata,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h220dp-xxhdpi")
    fun messageUi_notices_light() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftRobolectricScreenshot.capture(
            name = "thread.message-ui.notices.light",
            appearance = RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            RaftDesignSystemTheme {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(RaftTheme.colors.layerCanvas)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MessageUiNotice(kind = MessageUiNoticeKind.Unsupported, modifier = Modifier.fillMaxWidth())
                    MessageUiNotice(kind = MessageUiNoticeKind.Failed, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    private fun captureSlot(
        name: String,
        appearance: RaftAppAppearance,
        metadata: Map<String, String>,
    ) {
        RaftRobolectricScreenshot.capture(
            name = name,
            appearance = appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject())
                        registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
                    }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadMessageGenUiEnabled provides true,
            ) {
                RaftDesignSystemTheme {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(RaftTheme.colors.layerCanvas)
                            .padding(16.dp),
                    ) {
                        ThreadMessageUiSlot(
                            messageId = "msg-$MESSAGE_UI_FIXTURE_SOURCE_HASH",
                            metadata = metadata,
                            agentName = "Lagoon",
                            onOpenUrl = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    private fun structuredAndTableRootEn(): JsonElement =
        Json.parseToJsonElement(
            """{
              "tag": "div",
              "events": {"click": "e1"},
              "children": [
                {"tag": "h3", "children": ["Release readiness"]},
                {
                  "tag": "p",
                  "children": [
                    "Read the ",
                    {"tag": "a", "props": {"href": "https://raft.build/docs"}, "children": ["rollout docs"]},
                    " and check ",
                    {"tag": "code", "children": ["message_gen_ui_v0"]},
                    " before enabling on staging."
                  ]
                },
                {
                  "tag": "ul",
                  "children": [
                    {"tag": "li", "children": ["L5 snapshot bounds verified"]},
                    {"tag": "li", "children": ["All 8 locales synced"]}
                  ]
                },
                {
                  "tag": "table",
                  "children": [
                    {
                      "tag": "thead",
                      "children": [
                        {
                          "tag": "tr",
                          "children": [
                            {"tag": "th", "children": ["ID"]},
                            {"tag": "th", "children": ["Service"]},
                            {"tag": "th", "children": ["Health"]}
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
                            {"tag": "td", "children": ["api-eu-central-01"]},
                            {"tag": "td", "children": ["Gateway"]},
                            {"tag": "td", "children": ["99.98%"]}
                          ]
                        },
                        {
                          "tag": "tr",
                          "children": [
                            {"tag": "td", "children": ["s2"]},
                            {"tag": "td", "children": ["Realtime Sync Worker"]},
                            {"tag": "td", "children": ["Healthy"]}
                          ]
                        }
                      ]
                    }
                  ]
                }
              ]
            }""",
        )

    private fun structuredAndTableRootZh(): JsonElement =
        Json.parseToJsonElement(
            """{
              "tag": "div",
              "events": {"click": "e1"},
              "children": [
                {"tag": "h3", "children": ["发布就绪检查"]},
                {
                  "tag": "p",
                  "children": [
                    "开启开关前请参阅 ",
                    {"tag": "a", "props": {"href": "https://raft.build/docs"}, "children": ["灰度发布文档"]},
                    " 并核对 ",
                    {"tag": "code", "children": ["message_gen_ui_v0"]},
                    " 配置。"
                  ]
                },
                {
                  "tag": "ul",
                  "children": [
                    {"tag": "li", "children": ["已完成快照安全校验"]},
                    {"tag": "li", "children": ["已同步全部 8 种界面语言"]}
                  ]
                },
                {
                  "tag": "table",
                  "children": [
                    {
                      "tag": "thead",
                      "children": [
                        {
                          "tag": "tr",
                          "children": [
                            {"tag": "th", "children": ["编号"]},
                            {"tag": "th", "children": ["服务节点"]},
                            {"tag": "th", "children": ["状态"]}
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
                            {"tag": "td", "children": ["api-ap-east-01"]},
                            {"tag": "td", "children": ["网关"]},
                            {"tag": "td", "children": ["正常"]}
                          ]
                        },
                        {
                          "tag": "tr",
                          "children": [
                            {"tag": "td", "children": ["s2"]},
                            {"tag": "td", "children": ["实时消息同步服务"]},
                            {"tag": "td", "children": ["99.99%"]}
                          ]
                        }
                      ]
                    }
                  ]
                }
              ]
            }""",
        )

    private fun captureCharts(
        name: String,
        appearance: RaftAppAppearance,
    ) {
        val lineAndBarMetadata = warmMetadata(lineAndStackedBarChartsRoot(), hashChar = '3')
        val areaMetadata = warmMetadata(areaChartRoot(), hashChar = '4')
        RaftRobolectricScreenshot.capture(
            name = name,
            appearance = appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject())
                        registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
                    }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadMessageGenUiEnabled provides true,
            ) {
                RaftDesignSystemTheme {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(RaftTheme.colors.layerCanvas)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThreadMessageUiSlot(
                            messageId = "msg-charts-1",
                            metadata = lineAndBarMetadata,
                            agentName = "Lagoon",
                            onOpenUrl = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ThreadMessageUiSlot(
                            messageId = "msg-charts-2",
                            metadata = areaMetadata,
                            agentName = "Lagoon",
                            onOpenUrl = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    private fun lineAndStackedBarChartsRoot(): JsonElement {
        val truncatedLineRows =
            JsonArray(
                List(CHART_MAX_ROWS + 40) { idx ->
                    buildJsonObject {
                        put("t", "T${idx + 1}")
                        put("p95", 40 + (idx % 35) * 2)
                    }
                },
            )
        return buildJsonObject {
            put("tag", "div")
            put(
                "children",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("tag", "Chart")
                            put(
                                "props",
                                buildJsonObject {
                                    put("type", "line")
                                    put("title", "API p95 latency")
                                    put("height", 120)
                                    put("x", "t")
                                    put("y", "p95")
                                    put("data", truncatedLineRows)
                                },
                            )
                        },
                    )
                    add(
                        Json.parseToJsonElement(
                            """{
                              "tag": "Chart",
                              "props": {
                                "type": "bar",
                                "title": "Weekly signups",
                                "height": 120,
                                "stacked": true,
                                "x": "day",
                                "y": ["web", "mobile"],
                                "data": [
                                  {"day": "Mon", "web": 24, "mobile": 18},
                                  {"day": "Tue", "web": 31, "mobile": 22},
                                  {"day": "Wed", "web": 28, "mobile": 27},
                                  {"day": "Thu", "web": 36, "mobile": 30}
                                ]
                              }
                            }""",
                        ),
                    )
                },
            )
        }
    }

    private fun areaChartRoot(): JsonElement =
        Json.parseToJsonElement(
            """{
              "tag": "Chart",
              "props": {
                "type": "area",
                "title": "Cache hit share",
                "height": 120,
                "format": "percent",
                "x": "day",
                "y": ["cache", "origin"],
                "data": [
                  {"day": "Mon", "cache": 82, "origin": 18},
                  {"day": "Tue", "cache": 86, "origin": 14},
                  {"day": "Wed", "cache": 91, "origin": 9}
                ]
              }
            }""",
        )

    private fun staticControlsRoot(): JsonElement =
        Json.parseToJsonElement(
            """{
              "tag": "div",
              "events": {"change": "c1"},
              "children": [
                {
                  "tag": "div",
                  "props": {"style": {"display": "flex", "flexDirection": "row", "gap": 10}},
                  "children": [
                    {"tag": "input", "props": {"type": "checkbox", "checked": true}},
                    {"tag": "input", "props": {"type": "checkbox", "checked": false}},
                    {"tag": "input", "props": {"type": "radio", "checked": true}},
                    {"tag": "input", "props": {"type": "radio", "checked": false}},
                    {"tag": "progress", "props": {"value": 0.65, "max": 1.0}}
                  ]
                },
                {
                  "tag": "div",
                  "props": {"style": {"display": "flex", "flexDirection": "row", "gap": 10}},
                  "children": [
                    {"tag": "input", "props": {"type": "text", "value": "prod-eu-1"}},
                    {
                      "tag": "select",
                      "props": {"value": "24h"},
                      "children": [
                        {"tag": "option", "props": {"value": "1h"}, "children": ["Last 1h"]},
                        {"tag": "option", "props": {"value": "24h", "selected": true}, "children": ["Last 24h"]}
                      ]
                    },
                    {"tag": "button", "children": ["Apply"]}
                  ]
                }
              ]
            }""",
        )
}
