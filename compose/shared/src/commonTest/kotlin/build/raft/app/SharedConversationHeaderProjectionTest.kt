package build.raft.app

import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderProjectionAcceptance
import build.raft.app.thread.ThreadHeaderProjectionStateOwner
import build.raft.app.thread.ThreadReplyPageTitle
import build.raft.app.thread.displayModelWithKnownCandidate
import build.raft.app.thread.threadHeaderFallbackTitle
import build.raft.app.thread.threadHeaderProjectionInput
import build.raft.app.thread.threadHeaderProjectionRoutePayload
import build.raft.app.thread.resolveThreadRouteIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedConversationHeaderProjectionTest {
    @Test
    fun activityReplyThreadStillPrefersAcceptedDirectoryProjection() {
        val payload = activityReplyThreadPayload(subtitle = "#stale")
        val input = payload.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val projection =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "channel-1",
                aliases = setOf("channel-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                title = "general",
                subtitle = null
            )

        val display = input.displayModel(projection = projection, contentPayload = payload)

        assertEquals(ThreadReplyPageTitle, display.title)
        assertEquals("#general", display.subtitle)
    }

    @Test
    fun replyThreadRejectsSyntheticChildProjectionAndFallbackSubtitle() {
        val payload =
            activityReplyThreadPayload(subtitle = "#thread-ab561942").copy(
                sourceThreadId = "child-thread-1",
                streamChannelId = "child-thread-1",
                parentMessageId = "ab561942-a460-49e1-88bc-2e6f0547367e"
            )
        val input = payload.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val childProjection =
            channelProjection(
                canonicalChannelId = "child-thread-1",
                aliases = setOf("child-thread-1", "channel-1"),
                channelKind = "thread",
                title = "thread-ab561942"
            )
        val owner = ThreadHeaderProjectionStateOwner(input, emptyMap())

        val outcome = owner.accept(mapOf("child-thread-1" to childProjection))
        val display = input.displayModel(owner.selectedProjection(), payload)

        assertFalse(input.acceptsForDisplay(childProjection))
        assertEquals(ThreadHeaderProjectionAcceptance.PreservedNoDisplayValidProjection, outcome)
        assertNull(owner.selectedProjection())
        assertNull(display.subtitle)
    }

    @Test
    fun channelHeaderPaintsKnownHomeRowOnFirstFrame() {
        val loading = channelLaunchPayload()
        val input = loading.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val known = channelProjection("channel-1", setOf("channel-1"), "channel", "general").copy(subtitle = "Ship it")

        val display = input.displayModelWithKnownCandidate(projection = null, contentPayload = loading, knownCandidate = known)

        assertEquals("general", display.title)
        assertEquals("Ship it", display.subtitle)
    }

    @Test
    fun canonicalChannelStateReplacesKnownCandidate() {
        val known = channelProjection("channel-1", setOf("channel-1"), "channel", "general (stale)")
        val loaded = channelLaunchPayload().copy(status = "content", title = "general", subtitle = "Fresh topic")
        val input = loaded.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val canonicalProjection = known.copy(title = "general (canonical)")

        val fromLoadedPayload = input.displayModelWithKnownCandidate(null, loaded, known)
        val fromCanonicalProjection = input.displayModelWithKnownCandidate(canonicalProjection, loaded, known)

        assertEquals("general", fromLoadedPayload.title)
        assertEquals("Fresh topic", fromLoadedPayload.subtitle)
        assertEquals("general (canonical)", fromCanonicalProjection.title)
    }

    @Test
    fun loadingHeaderPreservesIdentityMatchedPayloadTitleSubtitleAndDmPeerOnFrameZero() {
        val loadingChannel =
            channelLaunchPayload().copy(
                title = "mobile-release",
                subtitle = "1.41.0 release coordination",
            )
        val channelInput = loadingChannel.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val channelDisplay =
            channelInput.displayModelWithKnownCandidate(
                projection = null,
                contentPayload = loadingChannel,
                knownCandidate = null,
            )

        assertEquals("mobile-release", channelDisplay.title)
        assertEquals("1.41.0 release coordination", channelDisplay.subtitle)

        val peerIdentity =
            MemberDetailIdentity(
                memberId = MemberId("agent-lagoon"),
                kind = MemberKind.Agent,
                sourceServerId = ServerId("server-1"),
            )
        val loadingDm =
            RaftThreadScreenPayload(
                instanceId = "dm-lagoon",
                title = "Lagoon",
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = "dm",
                sourceThreadId = "dm-lagoon",
                streamChannelId = "dm-lagoon",
                dmPeerName = "Lagoon",
                dmPeerAvatarUrl = "https://cdn.example.test/lagoon.png",
                dmPeerAvatarLabel = "LA",
                dmPeerIdentity = peerIdentity,
            )
        val dmInput = loadingDm.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val dmDisplay =
            dmInput.displayModelWithKnownCandidate(
                projection = null,
                contentPayload = loadingDm,
                knownCandidate = null,
            )

        assertEquals("Lagoon", dmDisplay.title)
        assertEquals("https://cdn.example.test/lagoon.png", dmDisplay.dmPeerAvatarWireValue)
        assertEquals("LA", dmDisplay.dmPeerAvatarLabel)
        assertEquals(peerIdentity, dmDisplay.dmPeerIdentity)
    }

    @Test
    fun loadingHeaderBlocksMismatchedCrossServerAndIdentityLikePayloadBleed() {
        val targetChannel = channelLaunchPayload()
        val channelInput = targetChannel.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()

        // Previous channel's loading/stale payload must never bleed onto a new channel route.
        val mismatchedChannelPayload =
            channelLaunchPayload().copy(
                instanceId = "channel-previous",
                sourceThreadId = "channel-previous",
                streamChannelId = "channel-previous",
                title = "secret-ops",
                subtitle = "Previous channel description",
            )
        val mismatchedChannelDisplay =
            channelInput.displayModelWithKnownCandidate(
                projection = null,
                contentPayload = mismatchedChannelPayload,
                knownCandidate = null,
            )
        assertEquals(threadHeaderFallbackTitle(RaftThreadSurfaceKind.Channel), mismatchedChannelDisplay.title)
        assertNull(mismatchedChannelDisplay.subtitle)

        // Mismatched channelKind (joint vs private) must not bleed across loading frames.
        val targetPrivate = targetChannel.copy(channelKind = "private")
        val privateInput = targetPrivate.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val jointPayload =
            targetChannel.copy(
                channelKind = "joint",
                title = "joint-partner-room",
                subtitle = "External joint room",
            )
        val crossKindDisplay =
            privateInput.displayModelWithKnownCandidate(
                projection = null,
                contentPayload = jointPayload,
                knownCandidate = null,
            )
        assertEquals(threadHeaderFallbackTitle(RaftThreadSurfaceKind.Channel), crossKindDisplay.title)
        assertNull(crossKindDisplay.subtitle)

        // UUID, short-hex, joint-storage-*, and raw route IDs must still be scrubbed to fallback.
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        for (unsafeTitle in listOf(uuid, "joint-storage-$uuid", "ab561942", "channel-1")) {
            val unsafePayload = targetChannel.copy(title = unsafeTitle)
            val display = channelInput.displayModelWithKnownCandidate(null, unsafePayload, null)
            assertEquals(threadHeaderFallbackTitle(RaftThreadSurfaceKind.Channel), display.title, "unsafeTitle=$unsafeTitle")
        }

        // Cross-server or different-peer DM payload must never leak peer name or avatar during switch.
        val targetPeer =
            MemberDetailIdentity(
                memberId = MemberId("user-alice"),
                kind = MemberKind.Human,
                sourceServerId = ServerId("server-1"),
            )
        val targetDm =
            RaftThreadScreenPayload(
                instanceId = "dm-alice",
                title = "",
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                channelKind = "dm",
                sourceThreadId = "dm-alice",
                streamChannelId = "dm-alice",
                dmPeerIdentity = targetPeer,
            )
        val dmInput = targetDm.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val crossServerDmPayload =
            targetDm.copy(
                title = "Bob (Server 2)",
                dmPeerName = "Bob (Server 2)",
                dmPeerAvatarUrl = "https://cdn.example.test/bob.png",
                dmPeerIdentity = targetPeer.copy(sourceServerId = ServerId("server-2")),
            )
        val crossServerDmDisplay = dmInput.displayModelWithKnownCandidate(null, crossServerDmPayload, null)
        assertEquals(threadHeaderFallbackTitle(RaftThreadSurfaceKind.DirectMessage), crossServerDmDisplay.title)
        assertNull(crossServerDmDisplay.dmPeerAvatarWireValue)

        // ReplyThread loading payload without verified parent projection must keep subtitle suppressed.
        val loadingReply = activityReplyThreadPayload(subtitle = "#unverified-parent").copy(status = "loading")
        val replyInput = loadingReply.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val replyDisplay = replyInput.displayModelWithKnownCandidate(null, loadingReply, null)
        assertEquals(ThreadReplyPageTitle, replyDisplay.title)
        assertNull(replyDisplay.subtitle)
    }

    @Test
    fun privateChannelHeaderAcceptsPublicDirectoryProjectionAndUpdatesGlyphReactively() {
        val privateRoute = channelLaunchPayload().copy(channelKind = "private")
        val input = privateRoute.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val initialPrivate = channelProjection("channel-1", setOf("channel-1"), "private", "secret-room")
        val owner = ThreadHeaderProjectionStateOwner(input, mapOf("channel-1" to initialPrivate))

        val initialDisplay = input.displayModel(owner.selectedProjection(), privateRoute)
        assertEquals("private", initialDisplay.channelKind)
        assertEquals(RaftChannelKindGlyph.Lock, initialDisplay.channelKindGlyph)

        // Switching private -> public must be accepted by the header opened while private.
        val madePublic = initialPrivate.copy(channelKind = "channel")
        assertEquals(
            ThreadHeaderProjectionAcceptance.AcceptedDisplayValidProjection,
            owner.accept(mapOf("channel-1" to madePublic)),
        )
        val publicDisplay = input.displayModel(owner.selectedProjection(), privateRoute)
        assertEquals("channel", publicDisplay.channelKind)
        assertEquals(RaftChannelKindGlyph.Hash, publicDisplay.channelKindGlyph)

        // Visitor-visible public channel on a live public page draws PublicPage globe.
        val publicPageProjection = madePublic.copy(guestVisible = true)
        assertEquals(
            ThreadHeaderProjectionAcceptance.AcceptedDisplayValidProjection,
            owner.accept(mapOf("channel-1" to publicPageProjection)),
        )
        val globeDisplay = input.displayModel(owner.selectedProjection(), privateRoute).copy(serverPublicPageLive = true)
        assertEquals(RaftChannelKindGlyph.PublicPage, globeDisplay.channelKindGlyph)

        // Switching public -> private flips back to Lock.
        val madePrivateAgain = madePublic.copy(channelKind = "private", guestVisible = false)
        assertEquals(
            ThreadHeaderProjectionAcceptance.AcceptedDisplayValidProjection,
            owner.accept(mapOf("channel-1" to madePrivateAgain)),
        )
        val privateAgainDisplay = input.displayModel(owner.selectedProjection(), privateRoute)
        assertEquals("private", privateAgainDisplay.channelKind)
        assertEquals(RaftChannelKindGlyph.Lock, privateAgainDisplay.channelKindGlyph)

        // Joint projection on a regular private route must still be rejected.
        val jointProjection = initialPrivate.copy(channelKind = "joint", conversationKind = ConversationKind.Joint)
        assertFalse(input.acceptsForDisplay(jointProjection))
        assertEquals(
            ThreadHeaderProjectionAcceptance.PreservedNoDisplayValidProjection,
            owner.accept(mapOf("channel-1" to jointProjection)),
        )
        assertEquals("private", owner.selectedProjection()?.channelKind)
    }

    @Test
    fun replyThreadHeaderPrefersLiveDirectoryChannelKindWhenParentSwitchesPrivateToPublic() {
        val replyInPrivate = activityReplyThreadPayload(subtitle = "#secret").copy(parentChannelKind = "private")
        val input = replyInPrivate.threadHeaderProjectionRoutePayload().threadHeaderProjectionInput()
        val publicParent = channelProjection("channel-1", setOf("channel-1"), "channel", "secret")

        assertTrue(input.acceptsForDisplay(publicParent))
        val display = input.displayModel(projection = publicParent, contentPayload = replyInPrivate)
        assertEquals("channel", display.channelKind)
        assertEquals(RaftChannelKindGlyph.Hash, display.channelKindGlyph)
    }

    @Test
    fun regularChannelRouteIdentityRetainsPageAndPendingSendsAcrossPrivatePublicToggle() {
        val privateIdentity = channelLaunchPayload().copy(channelKind = "private").resolveThreadRouteIdentity()
        val publicIdentity = channelLaunchPayload().copy(channelKind = "channel").resolveThreadRouteIdentity()
        val jointIdentity = channelLaunchPayload().copy(channelKind = "joint").resolveThreadRouteIdentity()
        val otherChannelIdentity =
            channelLaunchPayload()
                .copy(instanceId = "channel-2", sourceThreadId = "channel-2", streamChannelId = "channel-2")
                .resolveThreadRouteIdentity()

        assertTrue(privateIdentity.canRetainThreadPageFor(publicIdentity))
        assertTrue(publicIdentity.canRetainThreadPageFor(privateIdentity))
        assertTrue(privateIdentity.isPendingSendEquivalentTo(publicIdentity))
        assertTrue(publicIdentity.isPendingSendEquivalentTo(privateIdentity))

        assertFalse(privateIdentity.canRetainThreadPageFor(jointIdentity))
        assertFalse(privateIdentity.isPendingSendEquivalentTo(jointIdentity))
        assertFalse(privateIdentity.canRetainThreadPageFor(otherChannelIdentity))
        assertFalse(privateIdentity.isPendingSendEquivalentTo(otherChannelIdentity))
    }

    private fun channelLaunchPayload(): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "channel-1",
            title = "",
            status = "loading",
            surfaceKind = RaftThreadSurfaceKind.Channel,
            channelKind = "channel",
            sourceThreadId = "channel-1",
            streamChannelId = "channel-1"
        )

    private fun activityReplyThreadPayload(subtitle: String): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "activity-thread-1",
            title = ThreadReplyPageTitle,
            subtitle = subtitle,
            status = "content",
            surfaceKind = RaftThreadSurfaceKind.ReplyThread,
            channelKind = "channel",
            sourceThreadId = "thread-1",
            streamChannelId = "thread-1",
            parentChannelId = "channel-1",
            parentMessageId = "message-1",
            parentSurfaceKind = RaftThreadSurfaceKind.Channel,
            parentChannelKind = "channel"
        )

    private fun channelProjection(
        canonicalChannelId: String,
        aliases: Set<String>,
        channelKind: String,
        title: String
    ): SharedConversationDirectoryProjection =
        SharedConversationDirectoryProjection(
            serverId = "server-1",
            canonicalChannelId = canonicalChannelId,
            aliases = aliases,
            conversationKind = ConversationKind.Channel,
            surfaceKind = RaftThreadSurfaceKind.Channel,
            channelKind = channelKind,
            title = title
        )
}
