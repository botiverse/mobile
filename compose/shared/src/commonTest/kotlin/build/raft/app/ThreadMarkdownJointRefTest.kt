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
import build.raft.app.thread.buildMarkdownThreadRefLaunchPayload
import build.raft.app.thread.knownMarkdownChannelNames
import build.raft.app.thread.resolveMarkdownChannelConversation
import build.raft.app.thread.threadMarkdownRenderSignature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Joint-channel markdown ref resolution (botiverse/slock #18644, #19387; #proj-mobile:#709):
 * - `HomeParser` preserves `jointServers[].channelName` alongside `activeJointServerIds`.
 * - Active peer channel names are scoped to the joint surface's peer servers (never non-joint
 *   conversations, pending joint servers, or unrelated joint surfaces).
 * - A host author's `#HostChannel:shortId` resolves to the reader's own joint-channel copy.
 * - On a joint channel (or its reply thread), a ref naming that same joint channel by its local
 *   name or any active `jointServers[].channelName` resolves to the current joint channel even
 *   when the author's server is not yet known (cold open / unmatched message), while same-named
 *   local channels still win for known same-server authors and unrelated/inactive channels still
 *   fail closed.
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

        // Unknown author on a joint surface resolves a ref naming the current joint channel itself
        // (#proj-mobile:#709 / #triage:#901) without falling back to same-named local channels or
        // unrelated channels.
        val unknownHome = homeWith(sameNameLocal, jointCopy, otherJointCopy)
        val unknownMsg =
            RaftThreadMessageItem(
                id = "m-unknown",
                authorId = "u-unhydrated",
                authorName = "Unhydrated",
                body = "see #Anton-X-Raft:d8ffd69f and #Other-Host:d8ffd69f",
            )
        val unknownPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                messages = listOf(unknownMsg),
            )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = unknownHome,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = unknownPayload,
                threadShortId = "d8ffd69f",
                actionId = "${unknownMsg.threadMarkdownRenderSignature().inlineContentScope}:ref:4",
            )?.channelId?.value,
        )
        // Unrelated joint or local channels still fail closed when author origin is unknown.
        assertNull(
            resolveMarkdownChannelConversation(
                home = unknownHome,
                channelLabel = "#Other-Host:d8ffd69f",
                currentPayload = unknownPayload,
                threadShortId = "d8ffd69f",
                actionId = "${unknownMsg.threadMarkdownRenderSignature().inlineContentScope}:ref:32",
            )
        )
        val unrelatedLocal =
            HomeChannelRow(
                threadId = ThreadId("local-unrelated"),
                channelId = ChannelId("local-unrelated"),
                kind = ConversationKind.Channel,
                name = "unrelated-local",
            )
        assertNull(
            resolveMarkdownChannelConversation(
                home = homeWith(unrelatedLocal, jointCopy),
                channelLabel = "#unrelated-local:d8ffd69f",
                currentPayload = unknownPayload,
                threadShortId = "d8ffd69f",
            )
        )
    }

    @Test
    fun coldOpenUnknownAuthorOnJointChannelAndReplyThreadResolvesCurrentJointChannel() {
        val home = homeWith(jointCopy, otherJointCopy)
        val unknownAuthorMsg =
            RaftThreadMessageItem(
                id = "m-cold",
                authorId = "u-unhydrated-host",
                authorName = "Unhydrated Host",
                body = "see #Anton-X-Raft:d8ffd69f and #anton-x-raft-local:d8ffd69f",
            )
        val topLevelColdPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                messages = listOf(unknownAuthorMsg),
            )
        // Top-level joint channel on cold open: host peer name (case-insensitive) and local name both resolve.
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#anton-x-raft:d8ffd69f",
                currentPayload = topLevelColdPayload,
                threadShortId = "d8ffd69f",
                actionId = "${unknownAuthorMsg.threadMarkdownRenderSignature().inlineContentScope}:4",
            )?.channelId?.value,
        )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#anton-x-raft-local:d8ffd69f",
                currentPayload = topLevelColdPayload,
                threadShortId = "d8ffd69f",
                actionId = "${unknownAuthorMsg.threadMarkdownRenderSignature().inlineContentScope}:32",
            )?.channelId?.value,
        )
        // Unmatched message (empty messages / stale actionId) on the joint channel still resolves self.
        val emptyColdPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                messages = emptyList(),
            )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = emptyColdPayload,
                threadShortId = "d8ffd69f",
                actionId = "slock-missing:0",
            )?.channelId?.value,
        )
        val launchPayload =
            buildMarkdownThreadRefLaunchPayload(
                currentPayload = emptyColdPayload,
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                threadShortId = "d8ffd69f",
                parentMessageId = "d8ffd69f-0000-0000-0000-000000000001",
            )
        assertEquals("joint-nut-a", launchPayload?.parentChannelId)
        assertEquals("joint", launchPayload?.parentChannelKind)
        assertEquals("d8ffd69f-0000-0000-0000-000000000001", launchPayload?.parentMessageId)

        // Reply thread inside the joint channel on cold open (with and without hydrated parentChannelKind).
        val replyThreadColdPayload =
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = "thread",
                parentChannelId = "joint-nut-a",
                parentChannelKind = "joint",
                streamChannelId = "reply-stream-1",
                messages = listOf(unknownAuthorMsg),
            )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = replyThreadColdPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#anton-x-raft-local:d8ffd69f",
                currentPayload = replyThreadColdPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )
        val unhydratedParentKindReplyPayload =
            replyThreadColdPayload.copy(parentChannelKind = null)
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = unhydratedParentKindReplyPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )
        assertTrue("Anton-X-Raft" in home.knownMarkdownChannelNames(unhydratedParentKindReplyPayload))

        // Inactive/pending jointServers entry does NOT match.
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Pending-Only:d8ffd69f",
                currentPayload = topLevelColdPayload,
                threadShortId = "d8ffd69f",
            )
        )
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Pending-Only:d8ffd69f",
                currentPayload = replyThreadColdPayload,
                threadShortId = "d8ffd69f",
            )
        )

        // Unrelated channel on another server still returns null (OtherServer).
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Unrelated-Remote-Channel:d8ffd69f",
                currentPayload = topLevelColdPayload,
                threadShortId = "d8ffd69f",
            )
        )
        assertNull(
            resolveMarkdownChannelConversation(
                home = home,
                channelLabel = "#Other-Host:d8ffd69f",
                currentPayload = replyThreadColdPayload,
                threadShortId = "d8ffd69f",
            )
        )
    }

    @Test
    fun surfaceJointChannelWebParitySameServerCrossServerAndRegularChannel() {
        // slock #19387: same-server author on a joint channel writing the host's name opens the
        // reader's copy when no local channel has that name.
        val localMsg =
            RaftThreadMessageItem(
                id = "m-self",
                authorId = "u-reader",
                authorName = "Reader",
                isOwn = true,
                body = "see #Anton-X-Raft:d8ffd69f",
            )
        val jointPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-nut-a",
                messages = listOf(localMsg),
            )
        assertEquals(
            "joint-nut-a",
            resolveMarkdownChannelConversation(
                home = homeWith(jointCopy),
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = jointPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )
        // ...but when the reader's server really has a same-named local channel, that local channel still wins.
        assertEquals(
            "local-anton",
            resolveMarkdownChannelConversation(
                home = homeWith(sameNameLocal, jointCopy),
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = jointPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )

        // slock #19387: cross-server author (guest) writing the host's name while host reads on
        // the host's copy of the joint channel opens the host's copy.
        val raftServer = ServerSummary(id = ServerId("server-raft"), name = "Raft", slug = "raft")
        val raftJointCopy =
            HomeChannelRow(
                threadId = ThreadId("joint-raft"),
                channelId = ChannelId("joint-raft"),
                kind = ConversationKind.Joint,
                name = "raft-side",
                jointServers =
                    listOf(
                        MemberServerRef(id = "server-raft", name = "Raft", slug = "raft", channelName = "raft-side"),
                        MemberServerRef(id = "server-nut-a", name = "NUT.A", slug = "nut-a", channelName = "anton-x-raft-local"),
                    ),
                activeJointServerIds = setOf("server-raft", "server-nut-a"),
            )
        val raftHome =
            HomeSnapshot(
                server = raftServer,
                currentMember = viewer,
                channels = listOf(raftJointCopy),
                directMessages = emptyList(),
                unreadTotal = 0,
            )
        val guestMsg =
            RaftThreadMessageItem(
                id = "m-guest",
                authorId = "u-guest",
                authorName = "Guest",
                body = "see #raft-side:d8ffd69f",
            )
        val raftJointPayload =
            RaftThreadScreenPayload(
                channelKind = "joint",
                streamChannelId = "joint-raft",
                members =
                    listOf(
                        RaftThreadMemberItem(
                            id = "u-guest",
                            displayName = "Guest",
                            handle = "guest",
                            sourceServerId = "server-nut-a",
                            originServers = listOf(MemberServerRef(id = "server-nut-a", name = "NUT.A", slug = "nut-a")),
                        )
                    ),
                messages = listOf(guestMsg),
            )
        assertEquals(
            "joint-raft",
            resolveMarkdownChannelConversation(
                home = raftHome,
                channelLabel = "#raft-side:d8ffd69f",
                currentPayload = raftJointPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )

        // Regular (non-joint) channel keeps existing semantics (self-ref works, never resolves peer joint names).
        val generalRow =
            HomeChannelRow(
                threadId = ThreadId("local-general"),
                channelId = ChannelId("local-general"),
                kind = ConversationKind.Channel,
                name = "general",
            )
        val regularHome = homeWith(generalRow, jointCopy)
        val regularReplyPayload =
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = "thread",
                parentChannelId = "local-general",
                parentChannelKind = "channel",
                streamChannelId = "reply-general-1",
            )
        assertEquals(
            "local-general",
            resolveMarkdownChannelConversation(
                home = regularHome,
                channelLabel = "#general:d8ffd69f",
                currentPayload = regularReplyPayload,
                threadShortId = "d8ffd69f",
            )?.channelId?.value,
        )
        assertNull(
            resolveMarkdownChannelConversation(
                home = regularHome,
                channelLabel = "#Anton-X-Raft:d8ffd69f",
                currentPayload = regularReplyPayload,
                threadShortId = "d8ffd69f",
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
