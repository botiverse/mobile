package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Artifacts home routes (botiverse/slock staging aae2b7a89 + #15654 + #16137
 * `packages/shared/src/webArtifactsContract.ts` `dashboardAll` / `dashboardAuthors` /
 * `dashboardConversations` / `settle`, `ArtifactWebDashboardAll`, `ArtifactDashboardAllRow`,
 * `ArtifactDashboardAllCounts`, `ArtifactWebSettlement`; `workspaceArtifacts.ts` `ArtifactCard`,
 * `ArtifactActor`): the answers as the server writes them.
 */
class ArtifactsDashboardApiTest {
    @Test
    fun readsAFirstPageWithItsNewsOpenedTimeAndCounts() {
        val body =
            """
            {
              "rows": [
                { "card": ${artifactsHomeCardJson("pt_a", "Launch plan", author = assistantAuthor)}, "openedAt": "2026-11-07T09:00:00.000Z",
                  "news": { "mentions": 1, "versions": 0, "comments": 3 } },
                { "card": ${artifactsHomeCardJson("pt_b", "Metrics", home = publicHome, extra = "\"fromAnotherServer\": true,")}, "openedAt": null,
                  "news": { "mentions": 0, "versions": 0, "comments": 0 } }
              ],
              "nextCursor": "c1",
              "counts": { "total": 24, "filtered": 5, "relevant": 2 }
            }
            """.trimIndent()

        val page = parseArtifactsHomePage(body)!!

        assertEquals(listOf("pt_a", "pt_b"), page.rows.map { it.summary.id })
        assertEquals("c1", page.nextCursor)
        assertEquals(ArtifactsHomeCounts(total = 24, filtered = 5, relevant = 2), page.counts)
        val first = page.rows[0]
        assertEquals("2026-11-07T09:00:00.000Z", first.openedAt)
        assertEquals(ArtifactsHomeNews(mentioned = true, newerVersion = false, newComments = 3), first.news)
        assertEquals("agent:agent-1", first.author.filterValue)
        assertEquals(ArtifactsHomeBehalf("user-9", "Remy"), first.author.onBehalfOf)
        val second = page.rows[1]
        assertNull(second.openedAt)
        assertFalse(second.news.any)
        assertTrue(second.fromAnotherServer)
        assertEquals(ArtifactHome.Public, second.summary.home)
    }

    @Test
    fun anOlderServerSendsNoNewsNoOpenedTimeAndNoCounts() {
        val page = parseArtifactsHomePage("""{ "rows": [ { "card": ${artifactsHomeCardJson("pt_a", "Plan")} } ], "nextCursor": null }""")!!
        assertNull(page.counts)
        assertNull(page.nextCursor)
        assertNull(page.rows.single().openedAt)
        assertEquals(ArtifactsHomeNews(), page.rows.single().news)
        assertNull(parseArtifactsHomePage("""{ "rows": [], "nextCursor": null, "counts": null }""")!!.counts)
    }

    @Test
    fun aCardWithAHomeItCantReadIsLeftOutAndABrokenAnswerIsNone() {
        val body = """{ "rows": [ { "card": ${artifactsHomeCardJson("pt_ok", "Kept")} }, { "card": ${artifactsHomeCardJson("pt_x", "Odd", home = """{ "kind": "galaxy" }""")} } ], "nextCursor": null }"""
        assertEquals(listOf("pt_ok"), parseArtifactsHomePage(body)!!.rows.map { it.summary.id })
        assertNull(parseArtifactsHomePage(null))
        assertNull(parseArtifactsHomePage("<html>"))
        assertNull(parseArtifactsHomePage("""{ "code": "ARTIFACTS_NOT_ENABLED", "error": "off" }"""))
    }

    @Test
    fun readsTheFilterChoices() {
        val authors = parseArtifactsHomeAuthors("""{ "authors": [ ${assistantAuthor.dropLast(1)}, "count": 4 }, { "type": "user", "id": "u-2", "name": "pat", "displayName": "Pat", "avatarUrl": null, "count": 1 } ] }""")!!
        assertEquals(listOf("agent:agent-1", "user:u-2"), authors.map { it.filterValue })

        val conversations =
            parseArtifactsHomeConversations(
                """
                { "conversations": [
                  { "id": "c-1", "name": "proj-workspace", "type": "channel", "count": 3, "updatedAt": "2026-11-07T09:00:00.000Z", "archived": true },
                  { "id": "c-2", "name": "remy", "type": "dm", "peerDisplayName": "Remy", "count": 1, "updatedAt": "2026-11-06T09:00:00.000Z",
                    "peer": { "type": "user", "id": "u-3", "name": "remy", "displayName": "Remy", "avatarUrl": null } },
                  { "id": "c-3", "name": "Joint", "type": "joint", "count": 1, "updatedAt": "2026-11-05T09:00:00.000Z" }
                ] }
                """.trimIndent()
            )!!
        assertEquals(listOf("#proj-workspace", "Remy", "Joint"), conversations.map { it.label })
        assertTrue(conversations[0].archived)
        assertEquals(3, conversations[0].count)
        assertEquals("2026-11-07T09:00:00.000Z", conversations[0].updatedAt)
        assertEquals("user:u-3", conversations[1].peer?.filterValue)
        assertNull(parseArtifactsHomeAuthors("nope"))
    }

    @Test
    fun theQueryAsksWhatTheWebAsks() {
        val conversation = ArtifactsHomeConversation("c-1", "proj", "channel")
        // The default sort, recently opened, is asked for; recently updated is the server's own (no `sort`).
        assertEquals(listOf("sort" to "opened"), ArtifactsHomeQuery().params())
        assertEquals(emptyList(), ArtifactsHomeQuery(sort = ArtifactsHomeSort.Updated).params())
        assertEquals(
            listOf("conversation" to "c-1", "author" to "user:u-1", "q" to "plan", "relevant" to "1", "cursor" to "c9"),
            ArtifactsHomeQuery(ArtifactsHomePlace.Conversation(conversation), "user:u-1", " plan ", ArtifactsHomeSort.Opened, relevant = true).params("c9"),
        )
        assertEquals(listOf("home" to "public", "sort" to "opened"), ArtifactsHomeQuery(ArtifactsHomePlace.Home(ArtifactsHomeScope.Public)).params())
        assertFalse(ArtifactsHomeQuery(sort = ArtifactsHomeSort.Updated).narrowed)
        assertTrue(ArtifactsHomeQuery(relevant = true).narrowed)
    }

    @Test
    fun asksTheRoutesInTheReadersServer() = runTest {
        val network = RecordingNetworkClient(HomeNetworkResponse(200, """{ "rows": [], "nextCursor": null }"""))
        val api = NetworkRaftArtifactsDashboardApi(network)

        api.loadArtifactsHomePage("s-1", ArtifactsHomeQuery(q = "x"), cursor = null, priority = DataRequestPriority.Foreground)
        api.loadArtifactsHomeAuthors("s-1", " pa ")
        api.loadArtifactsHomeConversations("s-1", "")

        assertEquals(
            listOf(
                Recorded("GET", DataRequestPriority.Foreground, "artifacts/dashboard/all", listOf("q" to "x", "sort" to "opened"), ServerId("s-1")),
                Recorded("GET", DataRequestPriority.Visible, "artifacts/dashboard/authors", listOf("q" to "pa"), ServerId("s-1")),
                Recorded("GET", DataRequestPriority.Visible, "artifacts/dashboard/conversations", emptyList(), ServerId("s-1")),
            ),
            network.requests,
        )
    }

    @Test
    fun settleRouteUsesPostAndDeleteInTheReadersServer() = runTest {
        val settledJson =
            """{ "settled": { "by": { "type": "user", "id": "u-1", "name": "kirby", "displayName": "Kirby", "avatarUrl": null }, "at": "2026-11-20T09:00:00.000Z", "version": 2 }, "changed": true }"""
        val network = RecordingNetworkClient(HomeNetworkResponse(200, settledJson))
        val api = NetworkRaftArtifactsDashboardApi(network)

        val settledRes = assertIs<ArtifactsHomeLoad.Ok<ArtifactsHomeSettlement>>(api.updateArtifactSettled("s-1", "pt_a", true))
        assertEquals(2, settledRes.value.settled?.version)
        assertTrue(settledRes.value.changed)

        network.response = HomeNetworkResponse(200, """{ "settled": null, "changed": true }""")
        val unsettledRes = assertIs<ArtifactsHomeLoad.Ok<ArtifactsHomeSettlement>>(api.updateArtifactSettled("s-1", "pt_a", false))
        assertNull(unsettledRes.value.settled)

        assertEquals(
            listOf(
                Recorded("POST", DataRequestPriority.Foreground, "artifacts/pt_a/settle", emptyList(), ServerId("s-1")),
                Recorded("DELETE", DataRequestPriority.Foreground, "artifacts/pt_a/settle", emptyList(), ServerId("s-1")),
            ),
            network.requests,
        )

        network.response = HomeNetworkResponse(403, null, errorBodyText = """{ "code": "FORBIDDEN", "error": "no" }""")
        val forbidden = assertIs<ArtifactsHomeLoad.Failed>(api.updateArtifactSettled("s-1", "pt_a", true))
        assertEquals("FORBIDDEN", forbidden.error.serverCode)
    }

    @Test
    fun settleOutcomeSendsOpenCommentsBodyAndParsesOpenCommentsRefusals() = runTest {
        val settledJson =
            """{ "settled": { "by": { "type": "user", "id": "u-1", "name": "kirby", "displayName": "Kirby", "avatarUrl": null }, "at": "2026-11-20T09:00:00.000Z", "version": 2 }, "changed": true, "resolvedCount": 3 }"""
        val network = RecordingNetworkClient(HomeNetworkResponse(200, settledJson))
        val api = NetworkRaftArtifactsDashboardApi(network)

        val okRes =
            assertIs<ArtifactsHomeSettleOutcome.Ok>(
                api.updateArtifactSettledOutcome("s-1", "pt_a", settled = true, openComments = ArtifactSettleOpenComments.ResolveAll),
            )
        assertEquals(3, okRes.value.resolvedCount)
        assertEquals("""{"openComments":"resolve_all"}""", network.requests.last().bodyText)

        network.response =
            HomeNetworkResponse(
                409,
                null,
                errorBodyText = """{ "code": "OPEN_COMMENTS", "error": "open", "details": { "openThreadCount": 2, "canResolveAll": true } }""",
            )
        val openComments =
            assertIs<ArtifactsHomeSettleOutcome.OpenComments>(
                api.updateArtifactSettledOutcome("s-1", "pt_a", settled = true, openComments = ArtifactSettleOpenComments.RequireNone),
            )
        assertEquals(ArtifactsHomeSettleOpenComments(openThreadCount = 2, canResolveAll = true), openComments.details)
        assertEquals("""{"openComments":"require_none"}""", network.requests.last().bodyText)

        network.response =
            HomeNetworkResponse(
                403,
                null,
                errorBodyText = """{ "code": "OPEN_COMMENTS_RESOLVE_FORBIDDEN", "error": "forbidden", "details": { "openThreadCount": 2, "unresolvableCount": 1 } }""",
            )
        val resolveForbidden =
            assertIs<ArtifactsHomeSettleOutcome.ResolveForbidden>(
                api.updateArtifactSettledOutcome("s-1", "pt_a", settled = true, openComments = ArtifactSettleOpenComments.ResolveAll),
            )
        assertEquals(ArtifactsHomeSettleResolveForbidden(openThreadCount = 2, unresolvableCount = 1), resolveForbidden.details)

        // DELETE never sends a body even if openComments is passed.
        network.response = HomeNetworkResponse(200, """{ "settled": null, "changed": true }""")
        assertIs<ArtifactsHomeSettleOutcome.Ok>(
            api.updateArtifactSettledOutcome("s-1", "pt_a", settled = false, openComments = ArtifactSettleOpenComments.Ignore),
        )
        assertNull(network.requests.last().bodyText)

        // Malformed OPEN_COMMENTS details fall back to generic Failed.
        network.response = HomeNetworkResponse(409, null, errorBodyText = """{ "code": "OPEN_COMMENTS", "details": { "openThreadCount": 0 } }""")
        assertIs<ArtifactsHomeSettleOutcome.Failed>(
            api.updateArtifactSettledOutcome("s-1", "pt_a", settled = true, openComments = ArtifactSettleOpenComments.RequireNone),
        )
    }

    @Test
    fun parsesFollowingAndCrossServerPublicFollowEligibility() {
        val body =
            """
            {
              "rows": [
                { "card": ${artifactsHomeCardJson("pt_a", "Local", extra = "\"following\": true,")} },
                { "card": ${artifactsHomeCardJson("pt_b", "Foreign public", home = publicHome, extra = "\"following\": false, \"fromAnotherServer\": true,")} },
                { "card": ${artifactsHomeCardJson("pt_c", "Own public", home = publicHome, extra = "\"following\": false, \"fromAnotherServer\": false,")} },
                { "card": ${artifactsHomeCardJson("pt_d", "Older server")} }
              ],
              "nextCursor": null
            }
            """.trimIndent()
        val rows = parseArtifactsHomePage(body)!!.rows
        assertEquals(true, rows[0].summary.following)
        assertTrue(rows[0].summary.readsInOwnServer())
        assertTrue(rows[0].summary.canToggleFollow())

        assertEquals(false, rows[1].summary.following)
        assertTrue(rows[1].summary.fromAnotherServer)
        assertFalse(rows[1].summary.readsInOwnServer())
        assertFalse(rows[1].summary.canToggleFollow())

        assertEquals(false, rows[2].summary.following)
        assertTrue(rows[2].summary.readsInOwnServer())
        assertTrue(rows[2].summary.canToggleFollow())

        assertNull(rows[3].summary.following)
        assertFalse(rows[3].summary.canToggleFollow())
    }

    @Test
    fun subscriptionRouteUsesPutAndDeleteInTheReadersServer() = runTest {
        val network = RecordingNetworkClient(HomeNetworkResponse(200, """{ "following": true }"""))
        val api = NetworkRaftArtifactsDashboardApi(network)

        val followed = assertIs<ArtifactsHomeLoad.Ok<Boolean>>(api.updateArtifactFollowing("s-1", "pt_a", true))
        assertTrue(followed.value)

        network.response = HomeNetworkResponse(200, """{ "following": false }""")
        val unfollowed = assertIs<ArtifactsHomeLoad.Ok<Boolean>>(api.updateArtifactFollowing("s-1", "pt_a", false))
        assertFalse(unfollowed.value)

        assertEquals(
            listOf(
                Recorded("PUT", DataRequestPriority.Foreground, "artifacts/pt_a/subscription", emptyList(), ServerId("s-1")),
                Recorded("DELETE", DataRequestPriority.Foreground, "artifacts/pt_a/subscription", emptyList(), ServerId("s-1")),
            ),
            network.requests,
        )

        network.response = HomeNetworkResponse(500, null, errorBodyText = """{ "code": "INTERNAL", "error": "boom" }""")
        val failed = assertIs<ArtifactsHomeLoad.Failed>(api.updateArtifactFollowing("s-1", "pt_a", false))
        assertEquals("INTERNAL", failed.error.serverCode)
    }

    @Test
    fun refusalsReadAsOffMissingOrFailed() = runTest {
        suspend fun load(response: HomeNetworkResponse) =
            NetworkRaftArtifactsDashboardApi(RecordingNetworkClient(response)).loadArtifactsHomePage("s", ArtifactsHomeQuery(), null, DataRequestPriority.Visible)

        assertEquals(ArtifactsHomeLoad.Off, load(HomeNetworkResponse(403, null, errorBodyText = """{ "error": "off", "code": "ARTIFACTS_NOT_ENABLED" }""")))
        val forbidden = assertIs<ArtifactsHomeLoad.Failed>(load(HomeNetworkResponse(403, null, errorBodyText = """{ "error": "no", "code": "FORBIDDEN" }""")))
        assertEquals("FORBIDDEN", forbidden.error.serverCode)
        assertIs<ArtifactsHomeLoad.Missing>(load(HomeNetworkResponse(404, null)))
        assertIs<ArtifactsHomeLoad.Failed>(load(HomeNetworkResponse(429, null, errorBodyText = """{ "code": "RATE_LIMITED" }""")))
        assertIs<ArtifactsHomeLoad.Failed>(load(HomeNetworkResponse(200, "<html>")))
    }

    private data class Recorded(
        val method: String,
        val priority: DataRequestPriority,
        val path: String,
        val query: List<Pair<String, String>>,
        val serverId: ServerId?,
        val bodyText: String? = null,
    )

    private class RecordingNetworkClient(var response: HomeNetworkResponse) : RaftNetworkClient {
        val requests = mutableListOf<Recorded>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requests += Recorded(method, priority, path, query, serverIdOverride, bodyText)
            return response
        }
    }

    private companion object {
        val assistantAuthor =
            """{ "type": "agent", "id": "agent-1", "name": "ottie", "displayName": "Ottie", "avatarUrl": null, "onBehalfOf": { "id": "user-9", "name": "remy", "displayName": "Remy" } }"""
        const val publicHome = """{ "kind": "public" }"""
    }
}

/** An `ArtifactCard` as the dashboard sends it (shared by the Artifacts home tests). */
internal fun artifactsHomeCardJson(
    id: String,
    title: String,
    home: String = """{ "kind": "conversation", "conversation": { "id": "ch-1", "name": "proj-workspace", "type": "channel" } }""",
    author: String = """{ "type": "user", "id": "user-1", "name": "kirby", "displayName": "Kirby", "avatarUrl": null }""",
    extra: String = "",
): String =
    """
    {
      "id": "$id",
      "url": "https://app.raft.build/artifacts/$id",
      "title": "$title",
      "description": null,
      "kind": "html",
      "facts": { "sizeBytes": 2048, "fileCount": 1 },
      "preview": { "kind": "none" },
      "version": 2,
      "pinned": false,
      "latestVersion": 2,
      "author": $author,
      "createdAt": "2026-10-20T08:00:00.000Z",
      "updatedAt": "2026-11-07T08:00:00.000Z",
      $extra
      "commentCount": 4,
      "home": $home
    }
    """.trimIndent()
