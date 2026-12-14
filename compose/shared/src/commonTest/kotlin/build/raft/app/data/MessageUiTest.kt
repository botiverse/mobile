@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.canonical.message.CanonicalMessageRow
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ServerId
import build.raft.app.network.sync.MessageShadowOutcome
import build.raft.app.network.sync.ProductionFace
import build.raft.app.network.sync.compareCanonicalShadow
import build.raft.app.network.sync.toAppMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Unit tests for inline generative UI (`#wg-mobile-sync:#524`, `docs/contracts/message-gen-ui.md`,
 * botiverse/slock #18954 / #18957 / #18981):
 * - 1:1 parity with web `packages/web/tests/messageUiRead.test.ts` and `messageUiFixture.ts`
 * - Wire JSON (`WireActionCardMetadata`), REST row, realtime socket, and Sync Core SQLite canonical row round-trips
 * - `message_gen_ui_v0` server feature flag registration and default-off evaluation
 * - All 4 mandatory L5 untrusted-input security defenses on `snapshot`
 * - `<Chart>` contract validation (`readChartProps`, `chartTicks`, `CHART_SIGNATURE`, 500-row cap)
 */
class MessageUiTest {

    private val wireJson = Json { ignoreUnknownKeys = true }

    private fun parseElement(raw: String): JsonElement = Json.parseToJsonElement(raw)

    private fun metadataOf(actionMetadataJson: String): Map<String, String> =
        wireJson.decodeFromString(WireActionCardMetadata.serializer(), actionMetadataJson).toMessageItemMetadata()

    @Test
    fun storedMessageUiFixtureReadsAsViewAndCachesResolvedInstance() {
        val element = parseElement(MESSAGE_UI_FIXTURE_JSON)
        assertTrue(isMessageUiKind(element))
        val view = assertIs<ReadMessageUi.View>(readMessageUi(element))
        assertEquals(1, view.metadata.version)
        assertEquals(MESSAGE_UI_FIXTURE_SOURCE, view.metadata.source)
        assertEquals(MESSAGE_UI_FIXTURE_SOURCE_HASH, view.metadata.sourceHash)
        assertEquals("raft-message-ui@1", view.metadata.registryVersion)
        assertEquals(2, view.metadata.snapshot.protocolVersion)
        assertEquals(0, view.metadata.snapshot.stateSeq)
        assertEquals("self_check", view.metadata.snapshot.messageId)
        assertEquals("7bb8aba0cd7a7896", view.metadata.snapshot.sourceHash)

        val projected = metadataOf(MESSAGE_UI_FIXTURE_JSON)
        assertTrue(hasMessageUiMetadata(projected))
        val firstRead = assertIs<ReadMessageUi.View>(readMessageUiFromMetadata(projected))
        val secondRead = assertIs<ReadMessageUi.View>(readMessageUiFromMetadata(projected))
        assertSame(firstRead, secondRead)

        val firstResolved = assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(projected))
        val secondResolved = assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(projected))
        assertSame(firstResolved, secondResolved)
        assertTrue(firstResolved.tree.hasInteractiveEvents, "fixture button click event marks view interactive")
    }

    @Test
    fun nonMessageUiMetadataReturnsNull() {
        val nonViews =
            listOf<JsonElement?>(
                null,
                JsonNull,
                JsonPrimitive("message-ui"),
                JsonPrimitive(1),
                parseElement("{}"),
                parseElement("""{"kind":"message-card","card":{}}"""),
                parseElement("""{"kind":"action-card"}"""),
                parseElement("""{"kind":"system-notice","notice":"joined"}"""),
            )
        for (other in nonViews) {
            assertFalse(isMessageUiKind(other), "expected non-message-ui for $other")
            assertNull(readMessageUi(other), "expected null readMessageUi for $other")
        }
        assertNull(readMessageUiFromMetadata(emptyMap()))
        assertNull(resolveMessageUiFromMetadata(emptyMap()))
    }

    @Test
    fun unsupportedVersionRegistrySourceHashOrOuterSnapshotReturnsUnsupported() {
        val fixtureObj = parseElement(MESSAGE_UI_FIXTURE_JSON).jsonObject
        fun withPatch(vararg pairs: Pair<String, JsonElement>): JsonObject =
            JsonObject(fixtureObj.toMutableMap().apply { pairs.forEach { (k, v) -> put(k, v) } })

        val oversizeUtf8CjkSource = "你".repeat(10_923) // 10,923 chars * 3 UTF-8 bytes = 32,769 bytes (> 32 KiB)
        assertNotNull(messageUiSourceProblem(oversizeUtf8CjkSource))
        assertNull(messageUiSourceProblem("a".repeat(MESSAGE_UI_MAX_SOURCE_BYTES)))

        val unsupportedCases =
            mapOf(
                "newer version 2" to withPatch("version" to JsonPrimitive(2)),
                "version 0" to withPatch("version" to JsonPrimitive(0)),
                "string version" to withPatch("version" to JsonPrimitive("1")),
                "unknown registry" to withPatch("registryVersion" to JsonPrimitive("raft-message-ui@2")),
                "bare kind and version" to parseElement("""{"kind":"message-ui","version":1}"""),
                "null snapshot" to withPatch("snapshot" to JsonNull),
                "newer snapshot protocolVersion" to
                    withPatch(
                        "snapshot" to
                            buildJsonObject {
                                put("protocolVersion", 3)
                                put("stateSeq", 0)
                                put("root", buildJsonObject { put("tag", "div") })
                            },
                    ),
                "missing snapshot root" to
                    withPatch(
                        "snapshot" to
                            buildJsonObject {
                                put("protocolVersion", 2)
                                put("stateSeq", 0)
                            },
                    ),
                "blank source" to withPatch("source" to JsonPrimitive("   ")),
                "nul in source" to withPatch("source" to JsonPrimitive("export default () => '\u0000'")),
                "oversize utf8 source" to withPatch("source" to JsonPrimitive(oversizeUtf8CjkSource)),
                "short sourceHash" to withPatch("sourceHash" to JsonPrimitive("a".repeat(63))),
                "uppercase sourceHash" to withPatch("sourceHash" to JsonPrimitive("A".repeat(64))),
                "non-hex sourceHash" to withPatch("sourceHash" to JsonPrimitive("g".repeat(64))),
            )

        for ((label, payload) in unsupportedCases) {
            assertTrue(isMessageUiKind(payload), label)
            assertEquals(ReadMessageUi.Unsupported, readMessageUi(payload), label)
            val projected = metadataOf(payload.toString())
            assertEquals(ReadMessageUi.Unsupported, readMessageUiFromMetadata(projected), "wire projected: $label")
            assertEquals(ResolvedMessageUi.Unsupported, resolveMessageUiFromMetadata(projected), "resolved: $label")
        }
    }

    @Test
    fun wireActionCardMetadataRestRealtimeAndCanonicalRowRoundTripPreserveMessageUiAndMarkdownBody() {
        // 1. WireActionCardMetadata decode -> encode -> decode round-trip (cache / JSON persistence).
        val decodedWire = wireJson.decodeFromString(WireActionCardMetadata.serializer(), MESSAGE_UI_FIXTURE_JSON)
        val reEncoded = wireJson.encodeToString(WireActionCardMetadata.serializer(), decodedWire)
        val roundTrippedWire = wireJson.decodeFromString(WireActionCardMetadata.serializer(), reEncoded)
        val metadata = roundTrippedWire.toMessageItemMetadata()

        assertTrue(hasMessageUiMetadata(metadata))
        assertTrue(metadata.keys.all(::isMessageUiMetadataKey))
        assertNull(actionCardFromMessageMetadata(metadata))
        assertNull(readMessageCardFromMetadata(metadata))

        val resolvedFromWire = assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(metadata))
        assertEquals(MESSAGE_UI_FIXTURE_SOURCE, resolvedFromWire.metadata.source)
        assertEquals(MESSAGE_UI_FIXTURE_SOURCE_HASH, resolvedFromWire.metadata.sourceHash)
        assertEquals("raft-message-ui@1", resolvedFromWire.metadata.registryVersion)

        // 2. REST message row, Realtime `message:new` & `message:updated`, and Sync Core CanonicalMessageRow.
        val markdownText = "Weekly signups summary: **Mon 4**, **Tue 7**."
        val rowPayload =
            buildJsonObject {
                put("id", "m-genui-1")
                put("seq", 42L)
                put("channelId", "c-eng")
                put("senderType", "agent")
                put("senderId", "agent-lagoon")
                put("senderName", "Lagoon")
                put("content", markdownText)
                put("messageType", "chat")
                put("randomId", JsonNull)
                put("threadId", JsonNull)
                put("createdAt", "2026-12-14T05:00:00.000Z")
                put("actionMetadata", parseElement(MESSAGE_UI_FIXTURE_JSON))
            }
        val rowPayloadString = rowPayload.toString()

        val fromRestRow = assertNotNull(parseSharedMessageRow(rowPayload))
        val mapper = RealtimeEventMapper(diagnosticsLogger = {})
        val fromSocketNew = assertIs<MessageNew>(mapper.map(RealtimeSocketEvents.MessageNew, rowPayloadString)).message
        val fromSocketUpdated = assertIs<MessageUpdated>(mapper.map(RealtimeSocketEvents.MessageUpdated, rowPayloadString)).message
        val fromCanonicalRow =
            assertNotNull(
                CanonicalMessageRow(
                    id = "m-genui-1",
                    channelId = "c-eng",
                    seq = 42L,
                    senderType = "agent",
                    senderId = "agent-lagoon",
                    content = markdownText,
                    messageType = "chat",
                    createdAt = "2026-12-14T05:00:00.000Z",
                    senderName = "Lagoon",
                    actionMetadata = parseElement(MESSAGE_UI_FIXTURE_JSON),
                ).toAppMessage(),
            )

        for (message in listOf(fromRestRow, fromSocketNew, fromSocketUpdated, fromCanonicalRow)) {
            assertEquals("m-genui-1", message.id.value)
            assertEquals(markdownText, message.body, "message-ui never suppresses or replaces normal Markdown text")
            val ready = assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(message.metadata))
            assertEquals(MESSAGE_UI_FIXTURE_SOURCE_HASH, ready.metadata.sourceHash)
        }

        assertEquals(
            MessageShadowOutcome.Parity,
            compareCanonicalShadow(rowPayload, ProductionFace.MessageNew, fromSocketNew),
        )
    }

    @Test
    fun messageGenUiFeatureFlagDefaultsOffPerServerAndHonorsDynamicDisable() = runTest {
        assertEquals("message_gen_ui_v0", MESSAGE_GEN_UI_FEATURE_FLAG_KEY)
        assertTrue(MESSAGE_GEN_UI_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MESSAGE_GEN_UI_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MESSAGE_GEN_UI_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)

        val server1 = ServerId("s1")
        val server2 = ServerId("s2")
        var currentResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"evaluations":[{"key":"message_gen_ui_v0","enabled":true,"reason":"server_rule"}]}""",
            )
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = currentResponse
            }
        val flags = SharedServerFeatureFlags(api)

        // Null or unresolved server defaults OFF.
        assertFalse(flags.isMessageGenUiEnabled(null))
        assertFalse(flags.isMessageGenUiEnabled(server1))

        // Prefetch enables s1 while keeping s2 OFF.
        flags.prefetch(server1)
        assertTrue(flags.isMessageGenUiEnabled(server1))
        assertFalse(flags.isMessageGenUiEnabled(server2))

        // Dynamic kill switch / server disable flips s1 back to OFF immediately.
        currentResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"evaluations":[{"key":"message_gen_ui_v0","enabled":false,"reason":"kill_switch"}]}""",
            )
        flags.prefetch(server1, forceRefresh = true)
        assertFalse(flags.isMessageGenUiEnabled(server1))

        // Missing evaluation and HTTP 500 failure both stay OFF.
        val missing = SharedServerFeatureFlags(
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>) =
                    HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
            },
        )
        missing.prefetch(server1)
        assertFalse(missing.isMessageGenUiEnabled(server1))

        val failed = SharedServerFeatureFlags(
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>) =
                    HomeNetworkResponse(code = 500, bodyText = null)
            },
        )
        failed.prefetch(server1)
        assertFalse(failed.isMessageGenUiEnabled(server1))
    }

    @Test
    fun l5RuleAStrictNodeTagAllowlistSkipsDisallowedAndUnknownTagsWhileKeepingValidSiblings() {
        val snapshot =
            MessageUiSnapshot(
                protocolVersion = 2,
                stateSeq = 0,
                root =
                    parseElement(
                        """{
                          "tag": "div",
                          "children": [
                            {"tag": "h3", "children": ["Safe title"]},
                            {"tag": "script", "children": ["window.pwned = true"]},
                            {"tag": "style", "children": ["body { display: none }"]},
                            {"tag": "iframe", "props": {"src": "https://evil.example/frame"}},
                            {"tag": "object", "props": {"data": "https://evil.example/obj"}},
                            {"tag": "embed", "props": {"src": "https://evil.example/embed"}},
                            {"tag": "svg", "children": [{"tag": "script", "children": ["alert(1)"]}]},
                            {"tag": "img", "props": {"src": "https://evil.example/pixel.png", "onerror": "alert(1)"}},
                            {"tag": "form", "props": {"action": "https://evil.example/steal"}, "children": [{"tag": "p", "children": ["form child"]}]},
                            {"tag": "CustomFoo", "events": {"click": "e1"}, "children": ["custom child"]},
                            {"tag": "p", "children": ["Valid sibling ", {"tag": "strong", "children": ["renders"]}]},
                            {"tag": "Chart", "props": {"type": "line", "x": "d", "y": "v", "data": [{"d": "Mon", "v": 4}]}}
                          ]
                        }""",
                    ),
            )

        val ok = assertIs<ValidatedMessageUiSnapshot.Ok>(validateMessageUiSnapshot(snapshot))
        assertFalse(ok.tree.hasInteractiveEvents, "events on skipped disallowed tags must not count")
        val root = assertIs<ValidatedMessageUiNode.Element>(ok.tree.root)
        assertEquals(MessageUiHtmlTag.Div, root.tag)
        assertEquals(3, root.children.size, "only h3, p, and Chart remain after filtering disallowed tags")

        val heading = assertIs<ValidatedMessageUiNode.Element>(root.children[0])
        assertEquals(MessageUiHtmlTag.H3, heading.tag)
        assertEquals(listOf(ValidatedMessageUiNode.Text("Safe title")), heading.children)

        val paragraph = assertIs<ValidatedMessageUiNode.Element>(root.children[1])
        assertEquals(MessageUiHtmlTag.P, paragraph.tag)
        assertEquals(ValidatedMessageUiNode.Text("Valid sibling "), paragraph.children[0])
        val strong = assertIs<ValidatedMessageUiNode.Element>(paragraph.children[1])
        assertEquals(MessageUiHtmlTag.Strong, strong.tag)
        assertEquals(listOf(ValidatedMessageUiNode.Text("renders")), strong.children)

        val chartNode = assertIs<ValidatedMessageUiNode.Chart>(root.children[2])
        assertIs<MessageUiChartRead.Valid>(chartNode.chart)
    }

    @Test
    fun l5RuleBZeroRawHtmlIgnoresDangerousHtmlPropsAndTreatsHtmlMarkupTextAsPlainLiteral() {
        val rawMarkupLiteral = "<b>raw</b><script>alert(1)</script><img src=x onerror=alert(2)>"
        val snapshot =
            MessageUiSnapshot(
                protocolVersion = 2,
                stateSeq = 0,
                root =
                    buildJsonObject {
                        put("tag", "div")
                        put(
                            "props",
                            buildJsonObject {
                                put(
                                    "dangerouslySetInnerHTML",
                                    buildJsonObject { put("__html", "<script>alert('xss')</script><h1>Injected</h1>") },
                                )
                                put("innerHTML", "<b>inner</b>")
                                put("outerHTML", "<b>outer</b>")
                            },
                        )
                        put(
                            "children",
                            buildJsonArray {
                                add(JsonPrimitive(rawMarkupLiteral))
                                add(JsonPrimitive(42))
                                add(JsonPrimitive(false))
                                add(JsonNull)
                            },
                        )
                    },
            )

        val ok = assertIs<ValidatedMessageUiSnapshot.Ok>(validateMessageUiSnapshot(snapshot))
        val root = assertIs<ValidatedMessageUiNode.Element>(ok.tree.root)
        assertEquals(
            listOf(
                ValidatedMessageUiNode.Text(rawMarkupLiteral),
                ValidatedMessageUiNode.Text("42"),
            ),
            root.children,
            "HTML props are ignored, booleans/nulls render nothing, and markup text stays an exact literal string",
        )
    }

    @Test
    fun l5RuleCHttpsOnlyLinkValidationRejectsUnsafeSchemesAndCredentials() {
        assertEquals("https://raft.build/docs", messageUiLinkHref("https://raft.build/docs"))
        assertEquals("https://raft.build/docs", messageUiLinkHref("HTTPS://raft.build/docs"))
        assertEquals("https://example.com/a?b=1#c", messageUiLinkHref("  https://example.com/a?b=1#c  "))
        assertEquals("https://example.com:8443/report", messageUiLinkHref("https://example.com:8443/report"))

        val rejectedUrls =
            listOf(
                null,
                "",
                "   ",
                "http://example.com/",
                "javascript:alert(1)",
                "JAVASCRIPT:alert(1)",
                "data:text/html,<script>alert(1)</script>",
                "vbscript:msgbox(1)",
                "file:///etc/passwd",
                "intent://scan/#Intent;scheme=raft;end",
                "raft://channels/general",
                "//example.com/path",
                "/settings",
                "#top",
                "mailto:a@example.com",
                "https://user:pw@example.com/",
                "https://example.com\\@evil.com/",
                "https://example.com/path with space",
                "https://example.com/\u0007bell",
                "https://:443/no-host",
                "https://example.com:99999/bad-port",
            )
        for (unsafe in rejectedUrls) {
            assertNull(messageUiLinkHref(unsafe), "must reject unsafe href: $unsafe")
        }

        // Parity with web `snapshotLinks` (never descending under host component `Chart`).
        val fixtureRoot = parseElement(MESSAGE_UI_FIXTURE_JSON).jsonObject["snapshot"]!!.jsonObject["root"]
        assertEquals(listOf("https://example.com/report?q=1"), snapshotLinks(fixtureRoot))
        val mixedRoot =
            parseElement(
                """{
                  "tag": "div",
                  "children": [
                    "text",
                    {"tag": "a", "props": {"href": "http://example.com/"}, "children": ["plain http"]},
                    {"tag": "p", "children": [{"tag": "a", "props": {"href": "https://example.com/two"}, "children": ["two"]}]},
                    {"tag": "Chart", "children": [{"tag": "a", "props": {"href": "https://example.com/hidden"}, "children": ["hidden"]}]},
                    {"tag": "a", "props": {"href": "javascript:alert(1)"}, "children": ["js"]},
                    {"tag": "a", "children": ["no href"]}
                  ]
                }""",
            )
        assertEquals(listOf("", "https://example.com/two", "", ""), snapshotLinks(mixedRoot))

        val validated =
            assertIs<ValidatedMessageUiSnapshot.Ok>(
                validateMessageUiSnapshot(MessageUiSnapshot(protocolVersion = 2, stateSeq = 0, root = mixedRoot)),
            )
        val div = assertIs<ValidatedMessageUiNode.Element>(validated.tree.root)
        val httpAnchor = assertIs<ValidatedMessageUiNode.Element>(div.children[1])
        assertNull(httpAnchor.safeHttpsHref, "http:// anchor has no clickable href")
        assertEquals(listOf(ValidatedMessageUiNode.Text("plain http")), httpAnchor.children)

        val paragraph = assertIs<ValidatedMessageUiNode.Element>(div.children[2])
        val httpsAnchor = assertIs<ValidatedMessageUiNode.Element>(paragraph.children[0])
        assertEquals("https://example.com/two", httpsAnchor.safeHttpsHref)

        val jsAnchor = assertIs<ValidatedMessageUiNode.Element>(div.children[4])
        assertNull(jsAnchor.safeHttpsHref, "javascript: anchor has no clickable href")
        assertEquals(listOf(ValidatedMessageUiNode.Text("js")), jsAnchor.children)
    }

    @Test
    fun l5RuleDHardBoundsOnDepthNodeCountAndTextLengthDegradeToFailed() {
        fun nestedRoot(depth: Int): JsonObject {
            var current = buildJsonObject {
                put("tag", "span")
                put("children", buildJsonArray { add(JsonPrimitive("leaf")) })
            }
            repeat(depth) {
                val child = current
                current = buildJsonObject {
                    put("tag", "div")
                    put("children", buildJsonArray { add(child) })
                }
            }
            return current
        }

        // Depth 32 (root=0 .. leaf=32) passes; depth 33 (> MAX_SNAPSHOT_DEPTH) degrades to Failed.
        assertIs<ValidatedMessageUiSnapshot.Ok>(
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, nestedRoot(MAX_SNAPSHOT_DEPTH))),
        )
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, nestedRoot(MAX_SNAPSHOT_DEPTH + 1))),
        )

        // 2,000 total nodes (root + 1,999 children) passes; 2,001 (> MAX_SNAPSHOT_NODES) degrades to Failed.
        fun flatRoot(childCount: Int, childTag: String = "span"): JsonObject =
            buildJsonObject {
                put("tag", "div")
                put(
                    "children",
                    JsonArray(
                        List(childCount) {
                            buildJsonObject { put("tag", childTag) }
                        },
                    ),
                )
            }

        assertIs<ValidatedMessageUiSnapshot.Ok>(
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, flatRoot(MAX_SNAPSHOT_NODES - 1))),
        )
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, flatRoot(MAX_SNAPSHOT_NODES))),
        )
        // Disallowed/skipped tags still count against MAX_SNAPSHOT_NODES so attackers cannot evade limits.
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, flatRoot(MAX_SNAPSHOT_NODES, childTag = "script"))),
        )

        // 32,768 text chars passes; 32,769 (> MAX_SNAPSHOT_TEXT_CHARS) degrades to Failed.
        fun textRoot(totalChars: Int): JsonObject =
            buildJsonObject {
                put("tag", "div")
                put(
                    "children",
                    buildJsonArray {
                        add(JsonPrimitive("x".repeat(totalChars - 10)))
                        add(JsonPrimitive("y".repeat(10)))
                    },
                )
            }

        assertIs<ValidatedMessageUiSnapshot.Ok>(
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, textRoot(MAX_SNAPSHOT_TEXT_CHARS))),
        )
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, textRoot(MAX_SNAPSHOT_TEXT_CHARS + 1))),
        )

        // End-to-end projection with an over-depth snapshot resolves to ResolvedMessageUi.Failed.
        val overDepthWire =
            buildJsonObject {
                put("kind", "message-ui")
                put("version", 1)
                put("source", "export default () => <div/>")
                put("sourceHash", MESSAGE_UI_FIXTURE_SOURCE_HASH)
                put("registryVersion", "raft-message-ui@1")
                put(
                    "snapshot",
                    buildJsonObject {
                        put("protocolVersion", 2)
                        put("stateSeq", 0)
                        put("root", nestedRoot(MAX_SNAPSHOT_DEPTH + 1))
                    },
                )
            }.toString()
        assertEquals(ResolvedMessageUi.Failed, resolveMessageUiFromMetadata(metadataOf(overDepthWire)))

        // Malformed node fields also degrade cleanly to Failed without throwing.
        val malformedRoots =
            listOf(
                JsonPrimitive("not-an-object"),
                parseElement("""{"children":["missing tag"]}"""),
                parseElement("""{"tag":"div","props":"not-an-object"}"""),
                parseElement("""{"tag":"div","children":"not-an-array"}"""),
                parseElement("""{"tag":"div","events":"not-an-object"}"""),
            )
        for (badRoot in malformedRoots) {
            assertEquals(
                ValidatedMessageUiSnapshot.Failed,
                validateMessageUiSnapshot(MessageUiSnapshot(2, 0, badRoot)),
                "malformed root must fail safely: $badRoot",
            )
        }
    }

    @Test
    fun chartContractMatchesWebReadChartPropsTicksRowCapAndSignature() {
        val sampleData = """[{"day":"Mon","web":3,"app":1},{"day":"Tue","web":5,"app":"2"},{"day":"Wed","web":null}]"""

        val multi =
            assertIs<MessageUiChartRead.Valid>(
                readChartProps(
                    parseElement(
                        """{"type":"line","data":$sampleData,"x":"day","y":["web","app"],"title":" Signups ","height":9999,"format":"compact"}""",
                    ),
                ),
            ).spec
        assertEquals(MessageUiChartType.Line, multi.type)
        assertEquals(listOf("Mon", "Tue", "Wed"), multi.labels)
        assertEquals(
            listOf(
                MessageUiChartSeries("web", listOf(3.0, 5.0, null)),
                MessageUiChartSeries("app", listOf(1.0, 2.0, null)),
            ),
            multi.series,
        )
        assertEquals("Signups", multi.title)
        assertEquals(CHART_MAX_HEIGHT, multi.height)
        assertEquals(MessageUiChartFormat.Compact, multi.format)

        val single =
            assertIs<MessageUiChartRead.Valid>(
                readChartProps(
                    parseElement(
                        """{"type":"bar","data":$sampleData,"x":"day","y":"web","height":1,"stacked":true,"format":"nope"}""",
                    ),
                ),
            ).spec
        assertEquals(MessageUiChartType.Bar, single.type)
        assertEquals(CHART_MIN_HEIGHT, single.height)
        assertFalse(single.stacked, "single series has nothing to stack")
        assertEquals(MessageUiChartFormat.Number, single.format)

        val areaStacked =
            assertIs<MessageUiChartRead.Valid>(
                readChartProps(
                    parseElement(
                        """{"type":"area","data":[{"day":"Mon","a":2,"b":4},{"day":"Tue","a":3,"b":5}],"x":"day","y":["a","b"],"stacked":true,"format":"percent"}""",
                    ),
                ),
            ).spec
        assertEquals(MessageUiChartType.Area, areaStacked.type)
        assertTrue(areaStacked.stacked)
        assertEquals(MessageUiChartFormat.Percent, areaStacked.format)

        // All 12 invalid chart prop shapes from web `messageUiRead.test.ts`.
        val invalidInputs =
            listOf<JsonElement?>(
                null,
                parseElement("""{"type":"pie","data":$sampleData,"x":"day","y":"web"}"""),
                parseElement("""{"type":"bar","data":[],"x":"day","y":"web"}"""),
                parseElement("""{"type":"bar","data":"rows","x":"day","y":"web"}"""),
                parseElement("""{"type":"bar","data":[1,2],"x":"day","y":"web"}"""),
                parseElement("""{"type":"bar","data":$sampleData,"y":"web"}"""),
                parseElement("""{"type":"bar","data":$sampleData,"x":"day","y":[]}"""),
                parseElement("""{"type":"bar","data":$sampleData,"x":"day","y":["web","web"]}"""),
                parseElement("""{"type":"bar","data":$sampleData,"x":"day","y":["a","b","c","d","e","f","g"]}"""),
                parseElement("""{"type":"bar","data":$sampleData,"x":"day","y":"missing"}"""),
                parseElement("""{"type":"bar","data":$sampleData,"x":"day","y":"__proto__"}"""),
                parseElement("""{"type":"area","data":[{"day":"Mon","a":1,"b":-1}],"x":"day","y":["a","b"],"stacked":true}"""),
            )
        for (bad in invalidInputs) {
            val invalid = assertIs<MessageUiChartRead.Invalid>(readChartProps(bad), "expected Invalid for $bad")
            assertTrue(invalid.reason.isNotBlank(), "reason must explain failure for $bad")
        }

        // > 500 rows truncates drawn labels/series to 500 and records totalRows = 540.
        val manyRows =
            JsonArray(
                List(CHART_MAX_ROWS + 40) { index ->
                    buildJsonObject {
                        put("n", index)
                        put("v", index)
                    }
                },
            )
        val truncated =
            assertIs<MessageUiChartRead.Valid>(
                readChartProps(
                    buildJsonObject {
                        put("type", "line")
                        put("data", manyRows)
                        put("x", "n")
                        put("y", "v")
                    },
                ),
            ).spec
        assertEquals(CHART_MAX_ROWS, truncated.labels.size)
        assertEquals(CHART_MAX_ROWS + 40, truncated.totalRows)

        // Round axis ticks covering data (`messageUiRead.test.ts`).
        assertEquals(listOf(0.0, 2.0, 4.0, 6.0), chartTicks(0.0, 5.0))
        assertEquals(listOf(0.0, 0.25, 0.5, 0.75, 1.0), chartTicks(0.0, 1.0))
        assertEquals(listOf(-50.0, -25.0, 0.0, 25.0, 50.0, 75.0), chartTicks(-30.0, 70.0))
        assertEquals(listOf(3.0), chartTicks(3.0, 3.0))

        // CHART_SIGNATURE names every documented prop.
        for (prop in listOf("type", "data", "x", "y", "title", "height", "stacked", "yLabel", "format")) {
            assertTrue(Regex("""(^|, )$prop\??:""").containsMatchIn(CHART_SIGNATURE), "missing $prop in CHART_SIGNATURE")
        }
    }

    @Test
    fun chartExtremeFloatValuesNeverCrashAndRejectOutOfRangeOrOverflow() {
        // 1. Subnormal Double.MIN_VALUE (5e-324) and [5e-324, 1e-323] never underflow step to empty ticks.
        val subnormalSingle =
            assertIs<MessageUiChartRead.Valid>(
                readChartProps(
                    parseElement("""{"type":"bar","data":[{"d":"Mon","v":5e-324}],"x":"d","y":"v"}"""),
                ),
            ).spec
        val subnormalDomain = messageUiChartDomain(subnormalSingle)
        assertTrue(subnormalDomain.ticks.isNotEmpty() && subnormalDomain.ticks.all(Double::isFinite))
        assertTrue(subnormalDomain.low.isFinite() && subnormalDomain.high.isFinite())

        val subnormalPairTicks = chartTicks(Double.MIN_VALUE, 1e-323)
        assertTrue(subnormalPairTicks.isNotEmpty() && subnormalPairTicks.all(Double::isFinite))

        // 2. Line chart with [-1e308, 1e308] (max - min = Infinity) is rejected by readChartProps,
        //    and direct chartTicks / messageUiChartDomain calls also never throw or return empty ticks.
        assertIs<MessageUiChartRead.Invalid>(
            readChartProps(
                parseElement("""{"type":"line","data":[{"d":"Mon","v":-1e308},{"d":"Tue","v":1e308}],"x":"d","y":"v"}"""),
            ),
        )
        val overflowTicks = chartTicks(-1e308, 1e308)
        assertTrue(overflowTicks.isNotEmpty() && overflowTicks.all(Double::isFinite))
        val overflowSpec =
            MessageUiChartSpec(
                type = MessageUiChartType.Line,
                labels = listOf("Mon", "Tue"),
                series = listOf(MessageUiChartSeries("v", listOf(-1e308, 1e308))),
                title = null,
                yLabel = null,
                height = 220,
                stacked = false,
                format = MessageUiChartFormat.Number,
                totalRows = 2,
            )
        val overflowDomain = messageUiChartDomain(overflowSpec)
        assertTrue(overflowDomain.ticks.isNotEmpty() && overflowDomain.low.isFinite() && overflowDomain.high.isFinite())

        // 3. Stacked chart with [1e308, 1e308] (sum = Infinity) and [8e14, 8e14] (sum = 1.6e15 > CHART_MAX_ABS_VALUE) are rejected.
        assertIs<MessageUiChartRead.Invalid>(
            readChartProps(
                parseElement("""{"type":"bar","stacked":true,"data":[{"d":"Mon","a":1e308,"b":1e308}],"x":"d","y":["a","b"]}"""),
            ),
        )
        assertIs<MessageUiChartRead.Invalid>(
            readChartProps(
                parseElement("""{"type":"area","stacked":true,"data":[{"d":"Mon","a":8e14,"b":8e14}],"x":"d","y":["a","b"]}"""),
            ),
        )
        val rawStackedOverflowDomain =
            messageUiChartDomain(
                MessageUiChartSpec(
                    type = MessageUiChartType.Bar,
                    labels = listOf("Mon"),
                    series = listOf(MessageUiChartSeries("a", listOf(1e308)), MessageUiChartSeries("b", listOf(1e308))),
                    title = null,
                    yLabel = null,
                    height = 220,
                    stacked = true,
                    format = MessageUiChartFormat.Number,
                    totalRows = 1,
                ),
            )
        assertTrue(rawStackedOverflowDomain.ticks.isNotEmpty())

        // 4. Values exceeding ±CHART_MAX_ABS_VALUE (±1e15), such as 1.1e15, are rejected even alongside normal rows.
        assertIs<MessageUiChartRead.Invalid>(
            readChartProps(
                parseElement("""{"type":"line","data":[{"d":"Mon","v":10},{"d":"Tue","v":1.1e15}],"x":"d","y":"v"}"""),
            ),
        )
        assertIs<MessageUiChartRead.Invalid>(
            readChartProps(
                parseElement("""{"type":"line","data":[{"d":"Mon","v":"-1.1e15"}],"x":"d","y":"v"}"""),
            ),
        )
        assertIs<MessageUiChartRead.Valid>(
            readChartProps(
                parseElement("""{"type":"line","data":[{"d":"Mon","v":1e15}],"x":"d","y":"v"}"""),
            ),
        )

        // 5. Non-finite chartTicks inputs never return an empty list.
        assertEquals(listOf(0.0, 1.0), chartTicks(Double.NaN, 5.0))
        assertEquals(listOf(0.0, 1.0), chartTicks(0.0, Double.POSITIVE_INFINITY))
        assertEquals(listOf(5.0), chartTicks(5.0, 2.0))
    }

    @Test
    fun snapshotExceeding256KiBUtf8BytesReturnsUnsupported() {
        // Multi-byte UTF-8 CJK props payload: ~90,000 chars (< 262,144 chars, > 262,144 UTF-8 bytes).
        val cjkChunk = "你".repeat(9_000) // 27,000 UTF-8 bytes per key
        val oversizeSnapshot =
            buildJsonObject {
                put("protocolVersion", 2)
                put("stateSeq", 0)
                put(
                    "root",
                    buildJsonObject {
                        put("tag", "div")
                        put(
                            "props",
                            buildJsonObject {
                                repeat(11) { idx -> put("p$idx", cjkChunk) } // 11 * 27,000 = 297,000 UTF-8 bytes > 256 KiB
                            },
                        )
                        put("children", buildJsonArray { add(JsonPrimitive("ok")) })
                    },
                )
            }
        assertTrue(oversizeSnapshot.toString().encodeToByteArray().size > MESSAGE_UI_MAX_SNAPSHOT_BYTES)
        assertFalse(isJsonDepthAndUtf8WithinBounds(oversizeSnapshot))

        val oversizeActionMetadata =
            buildJsonObject {
                put("kind", "message-ui")
                put("version", 1)
                put("source", "export default () => <div>ok</div>")
                put("sourceHash", MESSAGE_UI_FIXTURE_SOURCE_HASH)
                put("registryVersion", "raft-message-ui@1")
                put("snapshot", oversizeSnapshot)
            }

        assertEquals(ReadMessageUi.Unsupported, readMessageUi(oversizeActionMetadata))
        val projected = metadataOf(oversizeActionMetadata.toString())
        assertEquals(ReadMessageUi.Unsupported, readMessageUiFromMetadata(projected))
        assertEquals(ResolvedMessageUi.Unsupported, resolveMessageUiFromMetadata(projected))
    }

    @Test
    fun deeplyNested120LevelPropsJsonDegradesSafelyWithoutStackOverflow() {
        var deepProps: JsonObject = buildJsonObject { put("leaf", 1) }
        repeat(120) {
            val child = deepProps
            deepProps = buildJsonObject { put("nested", child) }
        }
        val deepRoot =
            buildJsonObject {
                put("tag", "div")
                put("props", deepProps)
            }
        val deepSnapshot =
            buildJsonObject {
                put("protocolVersion", 2)
                put("stateSeq", 0)
                put("root", deepRoot)
            }

        assertFalse(isJsonDepthAndUtf8WithinBounds(deepSnapshot))
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(protocolVersion = 2, stateSeq = 0, root = deepRoot)),
        )

        val wire =
            WireActionCardMetadata(
                kind = MESSAGE_UI_KIND,
                version = MESSAGE_UI_VERSION,
                source = JsonPrimitive("export default () => <div/>"),
                sourceHash = JsonPrimitive(MESSAGE_UI_FIXTURE_SOURCE_HASH),
                registryVersion = JsonPrimitive(MESSAGE_UI_REGISTRY_VERSION),
                snapshot = deepSnapshot,
            )
        val projected = wire.toMessageItemMetadata()
        assertTrue(hasMessageUiMetadata(projected))
        assertEquals(ReadMessageUi.Unsupported, readMessageUiFromMetadata(projected))
        assertEquals(ResolvedMessageUi.Unsupported, resolveMessageUiFromMetadata(projected))

        // Deeply nested JsonArrays in props also fail iteratively without recursion.
        var deepArray: JsonElement = JsonArray(listOf(JsonPrimitive(1)))
        repeat(120) {
            val child = deepArray
            deepArray = JsonArray(listOf(child))
        }
        val deepArrayRoot =
            buildJsonObject {
                put("tag", "div")
                put("props", buildJsonObject { put("arr", deepArray) })
            }
        assertFalse(isJsonDepthAndUtf8WithinBounds(deepArrayRoot))
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(protocolVersion = 2, stateSeq = 0, root = deepArrayRoot)),
        )
    }

    @Test
    fun chartCountCapAndChartTextBudgetDegradeToFailed() {
        val oneChart =
            parseElement(
                """{"tag":"Chart","props":{"type":"line","x":"d","y":"v","data":[{"d":"Mon","v":1}]}}""",
            )
        fun rootWithCharts(count: Int): JsonObject =
            buildJsonObject {
                put("tag", "div")
                put("children", JsonArray(List(count) { oneChart }))
            }

        assertIs<ValidatedMessageUiSnapshot.Ok>(
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, rootWithCharts(MAX_SNAPSHOT_CHARTS))),
        )
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, rootWithCharts(MAX_SNAPSHOT_CHARTS + 1))),
        )

        // Chart labels count toward MAX_SNAPSHOT_TEXT_CHARS (32,768): 350 rows * 100-char label = 35,000 > 32,768.
        val longLabel = "L".repeat(100)
        val heavyChartRows =
            JsonArray(
                List(350) { idx ->
                    buildJsonObject {
                        put("d", "$longLabel$idx")
                        put("v", idx)
                    }
                },
            )
        val heavyChartRoot =
            buildJsonObject {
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
                                        put("type", "bar")
                                        put("x", "d")
                                        put("y", "v")
                                        put("data", heavyChartRows)
                                    },
                                )
                            },
                        )
                    },
                )
            }
        assertEquals(
            ValidatedMessageUiSnapshot.Failed,
            validateMessageUiSnapshot(MessageUiSnapshot(2, 0, heavyChartRoot)),
        )
    }

    @Test
    fun linkValidationRejectsUnicodeFormatBidiCharsAndNonAsciiHostsWhileAllowingPunycode() {
        // Unicode Format (`Cf`: RLO U+202E, ZWSP U+200B, LRM U+200E, BOM U+FEFF) rejected anywhere in URL.
        assertNull(messageUiLinkHref("https://evil.com\u202Egpj.exe/a"))
        assertNull(messageUiLinkHref("https://example.com/\u200Bhidden"))
        assertNull(messageUiLinkHref("https://example.com/\u200Epath"))
        assertNull(messageUiLinkHref("https://example.com/\uFEFFpath"))

        // Fullwidth dots and raw Unicode homograph hosts rejected.
        assertNull(messageUiLinkHref("https://evil\uFF0Ecom/"))
        assertNull(messageUiLinkHref("https://evil\u3002com/"))
        assertNull(messageUiLinkHref("https://evil\uFF61com/"))
        assertNull(messageUiLinkHref("https://\u0430pple.com/")) // Cyrillic 'а'

        // Valid ASCII punycode and case-insensitive HTTPS:// scheme normalization succeed.
        assertEquals("https://xn--bcher-kva.example/ok", messageUiLinkHref("https://xn--bcher-kva.example/ok"))
        assertEquals("https://raft.build/docs", messageUiLinkHref("HTTPS://raft.build/docs"))
    }

    @Test
    fun peekResolvedMessageUiFromMetadataReturnsNullWhenColdAndHitWhenWarm() {
        val uniqueHash = "a".repeat(63) + "f"
        val coldWireJson =
            buildJsonObject {
                put("kind", "message-ui")
                put("version", 1)
                put("source", "export default () => <p>cold cache check</p>")
                put("sourceHash", uniqueHash)
                put("registryVersion", "raft-message-ui@1")
                put(
                    "snapshot",
                    parseElement("""{"protocolVersion":2,"stateSeq":0,"root":{"tag":"p","children":["cold"]}}"""),
                )
            }.toString()
        val metadata = metadataOf(coldWireJson)
        assertNull(peekResolvedMessageUiFromMetadata(metadata), "cold payload is not in memory cache yet")
        val resolved = assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(metadata))
        assertSame(resolved, peekResolvedMessageUiFromMetadata(metadata), "warm payload hits cache on frame 0")
    }

    companion object {
        const val MESSAGE_UI_FIXTURE_SOURCE_HASH =
            "2d7a6a2a2cb6d8fc3e73313321e55ac252d9551602ba3461daa3fb69cc4fa729"

        val MESSAGE_UI_FIXTURE_SOURCE =
            "export default function Signups() {\n" +
                "  const [n, setN] = useState(1);\n" +
                "  return (\n" +
                "    <div style={{ display: \"grid\", gap: 8 }}>\n" +
                "      <h3>Weekly signups</h3>\n" +
                "      <Chart type=\"bar\" x=\"day\" y={[\"web\", \"app\"]} title=\"Signups\" data={[{ day: \"Mon\", web: 3, app: 1 }, { day: \"Tue\", web: 5, app: 2 }]} />\n" +
                "      <button onClick={() => setN(n + 1)}>Count {n}</button>\n" +
                "      <a href=\"https://example.com/report?q=1\">Full report</a>\n" +
                "    </div>\n" +
                "  );\n" +
                "}\n"

        val MESSAGE_UI_FIXTURE_JSON: String =
            buildJsonObject {
                put("kind", "message-ui")
                put("version", 1)
                put("source", MESSAGE_UI_FIXTURE_SOURCE)
                put("sourceHash", MESSAGE_UI_FIXTURE_SOURCE_HASH)
                put("registryVersion", "raft-message-ui@1")
                put(
                    "snapshot",
                    Json.parseToJsonElement(
                        """{
                          "protocolVersion": 2,
                          "stateSeq": 0,
                          "messageId": "self_check",
                          "sourceHash": "7bb8aba0cd7a7896",
                          "root": {
                            "id": "n0:r",
                            "tag": "div",
                            "props": { "style": { "display": "grid", "gap": 8 } },
                            "children": [
                              { "id": "n0:r:n0", "tag": "h3", "children": ["Weekly signups"] },
                              {
                                "id": "n0:r:n1",
                                "tag": "Chart",
                                "props": {
                                  "type": "bar",
                                  "x": "day",
                                  "y": ["web", "app"],
                                  "title": "Signups",
                                  "data": [
                                    { "day": "Mon", "web": 3, "app": 1 },
                                    { "day": "Tue", "web": 5, "app": 2 }
                                  ]
                                }
                              },
                              {
                                "id": "n0:r:n2",
                                "tag": "button",
                                "events": { "click": "n0:r:n2:click" },
                                "children": ["Count ", "1"]
                              },
                              {
                                "id": "n0:r:n3",
                                "tag": "a",
                                "props": { "href": "https://example.com/report?q=1" },
                                "children": ["Full report"]
                              }
                            ]
                          }
                        }""",
                    ),
                )
            }.toString()
    }
}
