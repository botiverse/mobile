package build.raft.app

import androidx.compose.ui.text.TextRange
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.ThreadSendMessageMention
import build.raft.app.data.toExternalMemberMentionSuggestions
import build.raft.app.model.ChannelExternalMemberProfile
import build.raft.app.model.MemberKind
import build.raft.app.thread.dispatch
import build.raft.app.thread.toRaftComposerMemberItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task #73: Slack participants in the composer's @ suggestions and the structured `mentions` they
 * add (Tenny's rules: only a visible `@handle` is sent; drafts and retries keep the list as picked).
 */
class ComposerStructuredMentionsTest {
    private val yezi = ThreadSendMessageMention(type = "external", id = "projection-1", name = "yezi")

    @Test
    fun aMentionStillAppearsOnlyAsVisibleMentionProse() {
        // slock `structuredRaftMentionStillAppears` cases.
        listOf(
            "hi @yezi" to true,
            "@yezi, look" to true,
            "@yezi你好" to true,
            "<@yezi>" to true,
            "hi @yezix" to false,
            "hi yezi" to false,
            "`@yezi`" to false,
            "```\n@yezi\n```" to false,
            "[@yezi](https://example.test)" to false,
            "see https://example.test/@yezi" to false,
            "\\<@yezi>" to false,
        ).forEach { (text, expected) ->
            assertEquals(expected, composerStructuredMentionStillAppears(text, "yezi"), "text=$text")
        }
        assertFalse(composerStructuredMentionStillAppears("hi @ye.zi", "ye.zi"), "a handle outside the alphabet never matches")
    }

    @Test
    fun slackParticipantsBecomeMentionSuggestionsWithTheWebToken() {
        val suggestions =
            listOf(
                ChannelExternalMemberProfile(
                    id = "projection-1",
                    provider = "slack",
                    displayName = "Ye Zi",
                    handles = listOf("", "ye.zi"),
                    avatarUrl = "https://example.test/a.png",
                    workspaceName = "Acme",
                ),
                ChannelExternalMemberProfile(id = "projection-2", provider = "slack", displayName = "Mo Chen"),
            ).toExternalMemberMentionSuggestions(localServerId = "server-1")

        assertEquals(listOf("ye-zi", "MoChen"), suggestions.map { it.handle })
        assertEquals(listOf("projection-1", "projection-2"), suggestions.map { it.memberId })
        assertTrue(suggestions.all { it.kind == MemberKind.External && it.inMentionChannel })
        assertEquals(listOf("Slack · Acme", "Slack"), suggestions.map { it.description })
        assertEquals("https://example.test/a.png", suggestions.first().avatarWireValue)
    }

    @Test
    fun feishuMembersCarryTheirOwnProviderAndOnlyMentionableOnesAreOffered() {
        // slock #17777: the description and kind tag name the member's own provider; another IM's
        // non-human member is sent `mentionable: false` and is not offered (web `mentionable !== false`).
        val suggestions =
            listOf(
                ChannelExternalMemberProfile(id = "f-1", provider = "feishu", displayName = "Li Lei", handles = listOf("lilei"), workspaceName = "Acme CN", mentionable = true),
                ChannelExternalMemberProfile(id = "f-bot", provider = "feishu", displayName = "Feishu Bot", actorKind = "app", mentionable = false),
                ChannelExternalMemberProfile(id = "s-1", provider = "slack", displayName = "Mo Chen"),
                ChannelExternalMemberProfile(id = "x-1", provider = null, displayName = "No Provider"),
                ChannelExternalMemberProfile(id = "t-1", provider = "teams", displayName = "Teams Person"),
            ).toExternalMemberMentionSuggestions(localServerId = "server-1")

        assertEquals(listOf("f-1", "s-1", "x-1", "t-1"), suggestions.map { it.memberId })
        assertEquals(listOf("feishu", "slack", "slack", "teams"), suggestions.map { it.externalProvider })
        assertEquals(listOf("Feishu · Acme CN", "Slack", "Slack", "teams"), suggestions.map { it.description })
        val item = suggestions.first().toRaftComposerMemberItem(inThread = false)
        assertEquals("feishu", item.externalProvider)
    }

    @Test
    fun providerLabelsFollowTheWebTable() {
        assertEquals("Slack", externalProviderLabel("slack"))
        assertEquals("Slack", externalProviderLabel(" Slack "))
        assertEquals("Feishu", externalProviderLabel("feishu"))
        // Unknown values are shown as given; blank is null.
        assertEquals("teams", externalProviderLabel("teams"))
        assertEquals("constructor", externalProviderLabel("constructor"))
        assertNull(externalProviderLabel(" "))
        assertNull(externalProviderLabel(null))
        assertNull(externalProviderLabelResource("teams"))
    }

    @Test
    fun aPickedSlackParticipantAddsItsStructuredMention() {
        val slack = RaftComposerMemberItem(displayName = "Ye Zi", handle = "yezi", kind = MemberKind.External, memberId = "projection-1")
        assertEquals(yezi, slack.composerStructuredMentionOrNull())
        // A person's id must be a UUID (slock rejects the whole message otherwise): none is sent.
        assertNull(slack.copy(kind = MemberKind.Human).composerStructuredMentionOrNull())
        assertNull(slack.copy(memberId = null).composerStructuredMentionOrNull())
        assertEquals(yezi, decodeThreadComposerMentionEvent(encodeThreadComposerMentionEvent(yezi)))
    }

    @Test
    fun aSavedDraftKeepsItsMentionListAndASendClearsIt() {
        val storage = InMemoryRaftKeyValueStore()
        val persistence = SharedThreadComposerDraftPersistence(storage)
        val draftKey = "send=channel-slack|parent=_|mention=channel-slack"
        val first = SharedThreadComposerDraftStore(persistSlices = listOf(SharedThreadComposerDraftPersistSlice(persistence)))
        first.dispatch(SharedThreadComposerDraftIntent.Start(RaftThreadComposerPayload(instanceId = "composer-1"), draftKey))
        first.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "hi @yezi "))
        first.dispatch(SharedThreadComposerDraftIntent.SelectMention(yezi))
        first.dispatch(SharedThreadComposerDraftIntent.Flush)
        assertEquals(listOf(yezi), persistence.read(draftKey)?.structuredMentions)

        val reopened = SharedThreadComposerDraftStore(persistSlices = listOf(SharedThreadComposerDraftPersistSlice(persistence)))
        reopened.dispatch(SharedThreadComposerDraftIntent.Start(RaftThreadComposerPayload(instanceId = "composer-2"), draftKey))
        assertEquals("hi @yezi ", reopened.state.value.seedText)
        assertEquals(listOf(yezi), reopened.state.value.structuredMentions)

        reopened.dispatch(SharedThreadComposerDraftIntent.BeginSend)
        assertEquals(emptyList(), reopened.state.value.structuredMentions)
    }

    @Test
    fun activeImeCompositionRightAfterMentionPreservesStructuredMentionUntilCommit() {
        val bystander =
            ThreadSendMessageMention(
                type = "user",
                id = "11111111-1111-4111-8111-111111111111",
                name = "innout-r173",
            )

        assertTrue(composerStructuredMentionStillAppears("@innout-r173n", "innout-r173", TextRange(12, 13)))
        assertTrue(composerStructuredMentionStillAppears("@innout-r173ni hao", "innout-r173", TextRange(12, 18)))
        // Structured mentions have no left boundary in slock (`draft@Mona`, `草案@Mona`).
        assertTrue(composerStructuredMentionStillAppears("draft@innout-r173n", "innout-r173", TextRange(17, 18)))
        assertTrue(composerStructuredMentionStillAppears("草案@innout-r173n", "innout-r173", TextRange(14, 15)))
        assertFalse(composerStructuredMentionStillAppears("@innout-r173n", "innout-r173", composingRange = null))
        assertFalse(composerStructuredMentionStillAppears("> @innout-r173n", "innout-r173", TextRange(14, 15)))
        assertFalse(composerStructuredMentionStillAppears("`@innout-r173n`", "innout-r173", TextRange(13, 14)))
        assertFalse(composerStructuredMentionStillAppears("dm:@innout-r173n", "innout-r173", TextRange(15, 16)))
        assertFalse(composerStructuredMentionStillAppears("lounge:@innout-r173n", "innout-r173", TextRange(19, 20)))

        // Codec round-trip for composer `change` meta.
        assertEquals("12:18", encodeThreadComposerCompositionMeta(TextRange(12, 18)))
        assertEquals(TextRange(12, 18), decodeThreadComposerCompositionMeta("12:18"))
        assertNull(encodeThreadComposerCompositionMeta(TextRange(12, 12)))
        assertNull(decodeThreadComposerCompositionMeta(null))
        assertNull(decodeThreadComposerCompositionMeta("12:12"))
        assertNull(decodeThreadComposerCompositionMeta("bad"))

        // Draft store preserves the picked mention across delete-space -> Pinyin preedit -> CJK commit,
        // and prunes it once raw Latin text is finalized without composition.
        val store = SharedThreadComposerDraftStore()
        store.dispatch(SharedThreadComposerDraftIntent.Start(RaftThreadComposerPayload(instanceId = "c-1"), "draft-1"))
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173 "))
        store.dispatch(SharedThreadComposerDraftIntent.SelectMention(bystander))
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173"))
        assertEquals(listOf(bystander), store.state.value.structuredMentions)

        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173n", composingRange = TextRange(12, 13)))
        assertEquals(listOf(bystander), store.state.value.structuredMentions)

        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173ni hao", composingRange = TextRange(12, 18)))
        assertEquals(listOf(bystander), store.state.value.structuredMentions)

        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173你好", composingRange = null))
        assertEquals(listOf(bystander), store.state.value.structuredMentions)

        // Finalizing raw Latin without CJK prunes the mention cleanly.
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173ni", composingRange = TextRange(12, 14)))
        assertEquals(listOf(bystander), store.state.value.structuredMentions)
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "@innout-r173ni", composingRange = null))
        assertEquals(emptyList(), store.state.value.structuredMentions)
    }
}
