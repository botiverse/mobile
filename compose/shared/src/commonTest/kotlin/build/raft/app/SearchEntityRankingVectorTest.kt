package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftCoreInternalApi
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.authSessionFixture
import build.raft.app.data.toSearchSenderFilters
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.homeSearchEntityResults
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Contract vectors mirrored from `botiverse/slock`
 * `packages/shared/src/searchEntityRanking.v1.vector.json` (`#18345`, `docs/contracts/web-search.md`).
 *
 * The server decides final order; every client's local ranker must find the exact same rows (order
 * aside) so the server response never drops a row the client already painted locally.
 */
class SearchEntityRankingVectorTest {
    private data class VectorChannel(
        val id: String,
        val name: String,
        val description: String? = null,
        val tier: Int = 0,
    )

    private data class VectorPerson(
        val id: String,
        val name: String,
        val displayName: String? = null,
        val description: String? = null,
        val self: Boolean = false,
    )

    private data class VectorCase(
        val group: String,
        val query: String,
        val expect: List<String>,
        val why: String = "",
    )

    @Test
    fun composerLocalRankerFindsSameRowsAsAll24SearchEntityRankingVectors() {
        val channelEntries =
            vectorChannels.mapIndexed { index, channel ->
                ThreadComposerSuggestionSearchEntry(
                    index = index,
                    suggestion = channel.id,
                    tier = channel.tier,
                    fields =
                        buildList {
                            add(ThreadComposerSuggestionSearchField(channel.name, priority = 0))
                            channel.description?.let { add(ThreadComposerSuggestionSearchField(it, priority = 3)) }
                        },
                )
            }
        val peopleEntries =
            vectorPeople.mapIndexed { index, person ->
                val shownName = person.displayName ?: person.name
                ThreadComposerSuggestionSearchEntry(
                    index = index,
                    suggestion = person.id,
                    tier = 0,
                    fields =
                        buildList {
                            add(ThreadComposerSuggestionSearchField(shownName, priority = 0))
                            if (!person.name.equals(shownName, ignoreCase = true)) {
                                add(ThreadComposerSuggestionSearchField(person.name, priority = 1))
                            }
                            person.description?.let { add(ThreadComposerSuggestionSearchField(it, priority = 3)) }
                            if (person.self) {
                                SearchEntitySelfAliases.forEach { alias ->
                                    add(ThreadComposerSuggestionSearchField(alias, priority = 4))
                                }
                            }
                        },
                )
            }

        assertEquals(24, vectorCases.size)
        vectorCases.forEach { case ->
            val entries = if (case.group == "channels") channelEntries else peopleEntries
            val actual = rankThreadComposerSuggestionEntries(query = case.query, entries = entries, limit = 50)
            assertEquals(
                case.expect.toSet(),
                actual.toSet(),
                "group=${case.group} query=${case.query} (${case.why}) actual=$actual",
            )
        }
    }

    @OptIn(RaftCoreInternalApi::class)
    @Test
    fun localHomeSearchFirstPaintMatchesAll24VectorsIncludingPersonDescriptionAndSelfAliases() {
        val serverId = ServerId("server-1")
        val senderFilters =
            vectorPeople
                .map { person ->
                    MemberProfile(
                        id = MemberId(person.id),
                        displayName = person.displayName ?: person.name,
                        handle = person.name,
                        kind = MemberKind.Human,
                        description = person.description,
                    )
                }
                .toSearchSenderFilters(
                    currentUserId = vectorPeople.first { it.self }.id,
                    sourceServerId = serverId,
                )
        val homeState =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot =
                            HomeSnapshot(
                                server = ServerSummary(serverId, "Raft"),
                                currentMember =
                                    MemberProfile(
                                        id = MemberId("p-bob"),
                                        displayName = "bob",
                                        handle = "bob",
                                        kind = MemberKind.Human,
                                    ),
                                channels =
                                    vectorChannels.map { channel ->
                                        HomeChannelRow(
                                            threadId = ThreadId(channel.id),
                                            channelId = ChannelId(channel.id),
                                            name = channel.name,
                                            subtitle = channel.description,
                                            archived = channel.tier == 2,
                                        )
                                    },
                                directMessages = emptyList(),
                                unreadTotal = 0,
                            ),
                        session = authSessionFixture(),
                    ),
            )

        vectorCases.forEach { case ->
            val hits =
                homeSearchEntityResults(
                    query = case.query,
                    homeState = homeState,
                    senderFilters = senderFilters,
                    channelLabel = "Channel",
                    dmLabel = "DM",
                    agentLabel = "Agent",
                    personLabel = "Person",
                    membersLabel = "Members",
                )
            val ids =
                if (case.group == "channels") {
                    hits.filter { it.type == SearchEntityType.Channel }.mapNotNull { it.threadId }.toSet()
                } else {
                    hits.filter { it.type == SearchEntityType.Human }.mapNotNull { it.memberId }.toSet()
                }
            assertEquals(
                case.expect.toSet(),
                ids,
                "homeSearch group=${case.group} query=${case.query} (${case.why}) actual=$ids",
            )
        }
    }

    @Test
    fun queryStripsAtMostOneLeadingSigil() {
        val singleHash = ThreadComposerSuggestionQueryKey.from("#qdz")
        assertEquals("qdz", singleHash.rawLowercase)

        val doubleSigil = ThreadComposerSuggestionQueryKey.from("@#qdz")
        assertEquals("#qdz", doubleSigil.rawLowercase)
    }

    private companion object {
        val vectorChannels =
            listOf(
                VectorChannel(id = "c-product", name = "产品讨论", description = null, tier = 0),
                VectorChannel(id = "c-frontend", name = "前端组", description = null, tier = 0),
                VectorChannel(id = "c-design-system", name = "design-system", description = "Tokens and components", tier = 1),
                VectorChannel(id = "c-design", name = "design", description = null, tier = 2),
                VectorChannel(id = "c-designers", name = "designers", description = null, tier = 0),
                VectorChannel(id = "c-ui-design", name = "ui-design", description = null, tier = 0),
                VectorChannel(id = "c-redesign", name = "redesign", description = null, tier = 0),
                VectorChannel(id = "c-launch", name = "launch", description = "Design reviews before launch", tier = 0),
            )

        val vectorPeople =
            listOf(
                VectorPerson(id = "p-zhangsan", name = "sam", displayName = "张三"),
                VectorPerson(id = "p-liming", name = "ming", displayName = "李明"),
                VectorPerson(id = "p-scout", name = "scout", displayName = "Scout"),
                VectorPerson(id = "p-scout-bot", name = "scout-bot", displayName = "Scout Bot"),
                VectorPerson(id = "p-alice", name = "alice", displayName = "Alice Wang", description = "Owns the design system"),
                VectorPerson(id = "p-bob", name = "bob", displayName = null, self = true),
            )

        val vectorCases =
            listOf(
                VectorCase("channels", "cp", listOf("c-product"), "pinyin initials"),
                VectorCase("channels", "chanpin", listOf("c-product"), "pinyin"),
                VectorCase("channels", "qdz", listOf("c-frontend"), "pinyin initials"),
                VectorCase("channels", "#qdz", listOf("c-frontend"), "the leading # is dropped"),
                VectorCase("channels", "designsystem", listOf("c-design-system"), "the name without separators"),
                VectorCase("channels", "design system", listOf("c-design-system"), "the name without separators"),
                VectorCase(
                    "channels",
                    "design",
                    listOf("c-design", "c-designers", "c-ui-design", "c-redesign", "c-design-system", "c-launch"),
                    "exact name leads; then name matches; description-only match last",
                ),
                VectorCase(
                    "channels",
                    "dsgn",
                    listOf("c-designers", "c-redesign", "c-ui-design", "c-design-system", "c-design"),
                    "letters in order: fuzzy band",
                ),
                VectorCase("channels", "nothing-matches", emptyList()),
                VectorCase("people", "zhang", listOf("p-zhangsan"), "pinyin prefix"),
                VectorCase("people", "zs", listOf("p-zhangsan"), "pinyin initials"),
                VectorCase("people", "zhangsan", listOf("p-zhangsan"), "whole pinyin"),
                VectorCase("people", "zhang san", listOf("p-zhangsan"), "whole pinyin, spaced"),
                VectorCase("people", "lm", listOf("p-liming"), "pinyin initials"),
                VectorCase("people", "@sam", listOf("p-zhangsan"), "handle, leading @ dropped"),
                VectorCase("people", "sct", listOf("p-scout", "p-scout-bot"), "letters in order"),
                VectorCase("people", "scot", listOf("p-scout", "p-scout-bot"), "letters in order"),
                VectorCase("people", "scoutbot", listOf("p-scout-bot"), "the name without separators"),
                VectorCase("people", "scout", listOf("p-scout", "p-scout-bot"), "exact name, then prefix"),
                VectorCase("people", "design", listOf("p-alice"), "a person's description"),
                VectorCase("people", "bob", listOf("p-bob")),
                VectorCase("people", "me", listOf("p-bob"), "the reader's own row by its alias"),
                VectorCase("people", "self dm", listOf("p-bob"), "the reader's own row by its alias"),
                VectorCase("people", "nothing-matches", emptyList()),
            )
    }
}
