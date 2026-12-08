package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.parseSharedChannelSnapshot
import build.raft.app.markdown.RaftLinkHoverLabel
import build.raft.app.markdown.RaftLinkHoverTerms
import build.raft.app.markdown.raftLinkHoverLabel
import build.raft.app.markdown.toRaftMarkdownInlineContentIdPrefix
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.knownMarkdownChannelNames
import build.raft.app.thread.resolveMarkdownChannelConversation
import build.raft.app.thread.threadMarkdownRenderSignature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Joint-channel markdown ref resolution (botiverse/slock #18644):
 * - `HomeParser` preserves `jointServers[].channelName` alongside `activeJointServerIds`.
 * - Active peer channel names are scoped to the joint surface's peer servers (never non-joint
 *   conversations, pending joint servers, or unrelated joint surfaces).
 * - A host author's `#HostChannel:shortId` resolves to the reader's own joint-channel copy.
 * - Cross-server refs naming no joint channel, unknown authors on joint surfaces, and same-server
 *   refs never misroute across servers.
 */
class ThreadMarkdownJointRefTest {
    private val nutAServer = ServerSummary(id = ServerId("server-nut-a"), name = "NUT.A", slug = "nut-a")
    private val viewer = MemberProfile(id = MemberId("u-reader"), displayName = "Reader", handle = "reader", kind = MemberKind.Human)

    private val jointCopy =
        HomeChannelRow(
            threadId = ThreadId("joint-nut-a"),
            channelId = ChannelId("joint-nut-a"),
            kind = ConversationKind.Joint,
            name = "anton-x-raft-local",
            jointServers =
                listOf(
                    MemberServerRef(id = "server-raft", name = "Raft", slug = "raft", channelName = "Anton-X-Raft"),
                    MemberServerRef(id = "server-nut-a", name = "NUT.A", slug = "nut-a", channelName = "anton-x-raft-local"),
                    MemberServerRef(id = "server-pending", name = "Pending", slug = "pending", channelName = "Pending-Only"),
                ),
            activeJointServerIds = setOf("server-raft", "server-nut-a"),
        )

    private val otherJointCopy =
        HomeChannelRow(
            threadId = ThreadId("joint-other"),
            channelId = ChannelId("joint-other"),
            kind = ConversationKind.Joint,
            name = "other-local",
            jointServers =
                listOf(
                    MemberServerRef(id = "server-other", name = "Other", slug = "other", channelName = "Other-Host"),
                    MemberServerRef(id = "server-nut-a", name = "NUT.A", slug = "nut-a", channelName = "other-local"),
                ),
            activeJointServerIds = setOf("server-other", "server-nut-a"),
        )

    private val sameNameLocal =
        HomeChannelRow(
            threadId = ThreadId("local-anton"),
            channelId = ChannelId("local-anton"),
            kind = ConversationKind.Channel,
            name = "Anton-X-Raft",
        )

    private fun homeWith(vararg channels: HomeChannelRow): HomeSnapshot =
        HomeSnapshot(
            server = nutAServer,
            currentMember = viewer,
            channels = channels.toList(),
            directMessages = emptyList(),
            unreadTotal = 0,
        )

    @Test
    fun channelParserPreservesJointServerChannelNameAndActiveIds() {
        val body =
            """[{"id":"joint-nut-a","name":"anton-x-raft-local","type":"joint","joined":true,"jointServers":[""" +
                """{"serverId":"server-raft","serverName":"Raft","serverSlug":"raft","status":"active","channelName":"Anton-X-Raft"},""" +
                """{"serverId":"server-pending","serverName":"Pending","serverSlug":"pending","status":"pending","channelName":"Pending-Only"}]}]"""
        val parsed = parseSharedChannelSnapshot(body, nutAServer)
        val row = parsed?.channels?.single()
        assertEquals(ConversationKind.Joint, row?.kind)
        assertEquals("Anton-X-Raft", row?.jointServers?.firstOrNull { it.id == "server-raft" }?.channelName)
        assertEquals(setOf("server-raft"), row?.activeJointServerIds)
    }

    @Test
    fun knownMarkdownChannelNamesScopesActivePeerNamesToMatchingJointSurfaceOnly() {
        val home = homeWith(jointCopy, otherJointCopy)
        // Non-joint surface never adds peer channel names.
        val nonJointNames = home.knownMarkdownChannelNames(RaftThreadScreenPayload(channelKind = "channel", streamChannelId = "local-1"))
        assertTrue("anton-x-raft-local" in nonJointNames)
        assertFalse("Anton-X-Raft" in nonJointNames)
        assertFalse("Other-Host" in nonJointNames)

        // Joint surface with /raft includes /raft's active peer name, excludes pending and /other's peer name.
        val raftJointNames =
            home.knownMarkdownChannelNames(
                RaftThreadScreenPayload(channelKind = "joint", streamChannelId = "joint-nut-a")
            )
        assertTrue("anton-x-raft-local" in raftJointNames)
        assertTrue("Anton-X-Raft" in raftJointNames)
        assertFalse("Pending-Only" in raftJointNames)
        assertFalse("Other-Host" in raftJointNames)

        // Joint channel with zero active peers (all peers pending) does NOT leak another joint channel's peer names.
        val pendingOnlyJoint =
            HomeChannelRow(
                threadId = ThreadId("joint-pending"),
                channelId = ChannelId("joint-pending"),
                kind = ConversationKind.Joint,
                name = "pending-local",
                jointServers =
                    listOf(
                        MemberServerRef(id = "server-nut-a", name = "NUT.A", slug = "nut-a", channelName = "pending-local"),
                        MemberServerRef(id = "server-pending", name = "Pending", slug = "pending", channelName = "Pending-Only"),
                    ),
                activeJointServerIds = setOf("server-nut-a"),
            )
        val pendingJointNames =
            homeWith(jointCopy, pendingOnlyJoint).knownMarkdownChannelNames(
                RaftThreadScreenPayload(channelKind = "joint", streamChannelId = "joint-pending")
            )
        assertTrue("pending-local" in pendingJointNames)
        assertFalse("Anton-X-Raft" in pendingJointNames)
        assertFalse("Pending-Only" in pendingJointNames)
    }

    @Test
    fun hostAuthorsThreadRefOpensReadersJointCopyAndDisambiguatesByTappedMessage() {
        val home = homeWith(sameNameLocal, jointCopy)
        val resolvedExplicit =
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                threadShortId = "d8ffd69f",
                authorityServerSlug = "raft",
            )
        assertEquals("joint-nut-a", resolvedExplicit?.channelId?.value)

        val remoteMessage =
            RaftThreadMessageItem(
                id = "m-remote",
                authorId = "u-host-author",
                authorName = "Host Author",
                body = "see #Anton-X-Raft:d8ffd69f",
            )
        val localEchoMessage =
            RaftThreadMessageItem(
                id = "m-local",
                authorId = "u-reader",
                authorName = "Reader",
                isOwn = true,
                body = "also #anton-x-raft-local and #Anton-X-Raft:d8ffd69f",
            )
        val jointPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                members =
                    listOf(
                        RaftThreadMemberItem(
                            id = "u-host-author",
                            displayName = "Host Author",
                            handle = "host",
                            sourceServerId = "server-raft",
                            originServers = listOf(MemberServerRef(id = "server-raft", name = "Raft", slug = "raft")),
                        )
                    ),
                messages = listOf(remoteMessage, localEchoMessage),
            )
        // Tapping the remote author's chip (via runtime `toRaftMarkdownInlineContentIdPrefix()` actionId)
        // routes to the joint copy even when a local message in the same timeline echoed the ref.
        val remoteActionId = "${remoteMessage.threadMarkdownRenderSignature().inlineContentScope.toRaftMarkdownInlineContentIdPrefix()}:4"
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = jointPayload,
                threadShortId = "d8ffd69f",
                actionId = remoteActionId,
            )?.channelId?.value,
        )
        // Translated/bilingual renders hash the translated body while preserving renderIdentity prefix.
        val translatedRemoteActionId = "${remoteMessage.id.toRaftMarkdownInlineContentIdPrefix()}:99:deadbeef:4"
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = jointPayload,
                threadShortId = "d8ffd69f",
                actionId = translatedRemoteActionId,
            )?.channelId?.value,
        )
        // Tapping the local author's chip routes to the reader's own local channel.
        val localActionId = "${localEchoMessage.threadMarkdownRenderSignature().inlineContentScope.toRaftMarkdownInlineContentIdPrefix()}:30"
        assertEquals(
            "local-anton",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = jointPayload,
                threadShortId = "d8ffd69f",
                actionId = localActionId,
            )?.channelId?.value,
        )
    }

    @Test
    fun prefixBoundaryDualServerMemberAndUnknownJointAuthorRespectWebParity() {
        val home = homeWith(sameNameLocal, jointCopy)
        // Prefix boundary: a local message mentioning `#anton-x-raft-local` does NOT collide with
        // a remote author's `#Anton-X-Raft` ref.
        val prefixPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                members =
                    listOf(
                        RaftThreadMemberItem(
                            id = "u-host-author",
                            displayName = "Host Author",
                            handle = "host",
                            sourceServerId = "server-raft",
                            originServers = listOf(MemberServerRef(id = "server-raft", name = "Raft", slug = "raft")),
                        )
                    ),
                messages =
                    listOf(
                        RaftThreadMessageItem(id = "m-1", authorId = "u-reader", authorName = "Reader", isOwn = true, body = "in #anton-x-raft-local"),
                        RaftThreadMessageItem(id = "m-2", authorId = "u-host-author", authorName = "Host Author", body = "see #Anton-X-Raft"),
                    ),
            )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft",
                currentPayload = prefixPayload,
            )?.channelId?.value,
        )

        // Dual-server member (`inViewerServer == true` even with peer `sourceServerId`) is local-server authoritative.
        val dualMemberMsg =
            RaftThreadMessageItem(
                id = "m-dual",
                authorId = "u-dual",
                authorName = "Dual Member",
                body = "see #Anton-X-Raft:d8ffd69f",
            )
        val dualPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                members =
                    listOf(
                        RaftThreadMemberItem(
                            id = "u-dual",
                            displayName = "Dual Member",
                            handle = "dual",
                            sourceServerId = "server-raft",
                            inViewerServer = true,
                        )
                    ),
                messages = listOf(dualMemberMsg),
            )
        assertEquals(
            "local-anton",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = dualPayload,
                threadShortId = "d8ffd69f",
                actionId = "${dualMemberMsg.threadMarkdownRenderSignature().inlineContentScope}:ref:4",
            )?.channelId?.value,
        )

        // Unknown author on a joint surface fails closed instead of falling back to local or peer channels.
        val unknownMsg =
            RaftThreadMessageItem(
                id = "m-unknown",
                authorId = "u-unhydrated",
                authorName = "Unhydrated",
                body = "see #Anton-X-Raft:d8ffd69f",
            )
        val unknownPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                messages = listOf(unknownMsg),
            )
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = unknownPayload,
                threadShortId = "d8ffd69f",
                actionId = "${unknownMsg.threadMarkdownRenderSignature().inlineContentScope}:ref:4",
            )
        )
    }

    @Test
    fun hostAuthorsThreadRefNamingNoJointChannelNeverMatchesSameNamedLocalChannel() {
        val home = homeWith(sameNameLocal)
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                threadShortId = "d8ffd69f",
                authorityServerSlug = "raft",
            )
        )
        assertNull(
            resolveMarkdownChannelConversation(
                home = homeWith(sameNameLocal, jointCopy),
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                threadShortId = "d8ffd69f",
                authorityServerSlug = "other",
            )
        )
        assertNull(
            resolveMarkdownChannelConversation(
                home = homeWith(jointCopy),
                channelLabel = "#Pending-Only:d8ffd69f",
                threadShortId = "d8ffd69f",
                authorityServerSlug = "pending",
            )
        )
        // Same-server / non-joint surface never falls back to peer channel names.
        assertNull(
            resolveMarkdownChannelConversation(
                home = homeWith(jointCopy),
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                threadShortId = "d8ffd69f",
                authorityServerSlug = "nut-a",
            )
        )
    }

    @Test
    fun hoverStatusForThreadRefHandoffUrlDoesNotLeakBlankChannelId() {
        var resolvedPermalinkCalls = 0
        val url = "https://app.raft.build/s/raft?threadRefChannel=Anton-X-Raft&threadRef=d8ffd69f&threadRefNonce=n-1"
        val hover =
            raftLinkHoverLabel(
                url = url,
                webUrl = null,
                conversationName = {
                    resolvedPermalinkCalls += 1
                    error("must not look up blank channelId for unresolved handoff")
                },
                terms = RaftLinkHoverTerms(message = "message", thread = "thread"),
            )
        assertEquals(RaftLinkHoverLabel(text = url, external = false), hover)
        assertEquals(0, resolvedPermalinkCalls)
    }
}
