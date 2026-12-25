package build.raft.app

import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ChannelAnnouncementSlice
import build.raft.app.data.ChannelAnnouncementUnavailableReason
import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftChannelAnnouncement
import build.raft.app.data.RaftChannelAnnouncementActor
import build.raft.app.data.RaftChannelAnnouncementActorType
import build.raft.app.data.RaftChannelRowAnnouncement
import build.raft.app.data.SharedChannelAuthorityStore
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthority
import build.raft.app.model.ChannelViewerAuthorityView
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Policy and authority-fetch tests for `#wg-mobile-sync:#618` (`botiverse/slock#20025`):
 * - [resolveArtifactPinTarget]: channel/private/joint (`#name`), DM (peer, requiring viewer DM
 *   membership), excludes `fromAnotherServer` / archived / Agent Lounge / `sharedChannelWithoutCopy`
 *   / server-wide / public / missing channelId.
 * - [canPinArtifactToConversation]: `workspace_artifacts_v0`, DM either-side, channel
 *   `editChannelMetadata` (never while `Loading`), hides on `JointServerOff`.
 * - [isArtifactCurrentlyPinned]: fetched slice vs pre-read channel row fallback.
 * - [SharedChannelAuthorityStore.ensureChannelAuthority]: single-flight deduplication and reset safety.
 */
class ArtifactPinPolicyTest {
    private val serverId = "srv-1"

    private fun artifact(home: ArtifactHome, id: String = "pt_1"): ArtifactSummary =
        ArtifactSummary(
            id = id,
            title = "Release notes",
            description = null,
            kind = ArtifactKind.Markdown,
            version = 2,
            pinned = false,
            latestVersion = 2,
            home = home,
            authorName = "Lagoon",
            updatedAt = null,
        )

    private fun snapshot(
        channels: List<HomeChannelRow> = emptyList(),
        dms: List<HomeDirectMessageRow> = emptyList(),
    ): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(ServerId(serverId), "Raft"),
            currentMember = MemberProfile(id = MemberId("u1"), displayName = "Lagoon", handle = "lagoon", kind = MemberKind.Human),
            channels = channels,
            directMessages = dms,
            unreadTotal = 0,
        )

    @Test
    fun resolvesChannelJointAndDmTargetsAndRejectsIneligibleHomes() {
        val channelSummary = artifact(ArtifactHome.Conversation(name = "ops", dm = false, channelId = "ch-ops"))
        val channelTarget = assertNotNull(resolveArtifactPinTarget(channelSummary, null, serverId))
        assertEquals(ArtifactPinConversationTarget("ch-ops", isDm = false, channelType = "channel", place = "#ops"), channelTarget)

        val privateSummary = artifact(ArtifactHome.Conversation(name = "secret", dm = false, private = true, channelId = "ch-priv"))
        assertEquals("#secret", resolveArtifactPinTarget(privateSummary, null, serverId)?.place)
        assertEquals("private", resolveArtifactPinTarget(privateSummary, null, serverId)?.channelType)

        // Joint channels carry `#` just like regular/private channels (matching web `channelDisplayName` and confirm dialogs).
        val jointSummary = artifact(ArtifactHome.Conversation(name = "partner-sync", dm = false, joint = true, channelId = "ch-joint"))
        val jointTarget = assertNotNull(resolveArtifactPinTarget(jointSummary, null, serverId))
        assertEquals("#partner-sync", jointTarget.place)
        assertEquals("joint", jointTarget.channelType)

        // Cross-server outsider Artifact is never offered for pinning.
        assertNull(resolveArtifactPinTarget(channelSummary.copy(fromAnotherServer = true), null, serverId))

        // DM requires the viewer's loaded DM list to hold the conversation (non-participants must not see "Pin to DM").
        val dmSummary = artifact(ArtifactHome.Conversation(name = "dm:old", dm = true, peerDisplayName = "Tenny", channelId = "dm-1"))
        assertNull(resolveArtifactPinTarget(dmSummary, null, serverId))
        assertNull(resolveArtifactPinTarget(dmSummary, snapshot(dms = emptyList()), serverId))
        val dmSnap =
            snapshot(
                dms =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-1"),
                            channelId = ChannelId("dm-1"),
                            name = "Tenny Live",
                            archived = false,
                        ),
                    ),
            )
        assertEquals("Tenny Live", resolveArtifactPinTarget(dmSummary, dmSnap, serverId)?.place)
        assertNull(resolveArtifactPinTarget(dmSummary.copy(fromAnotherServer = true), dmSnap, serverId))

        // Ineligible homes: Server, Public, missing channelId, archived (home or snapshot), Lounge, sharedChannelWithoutCopy.
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Server), null, serverId))
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Public), null, serverId))
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Conversation(name = "ops", dm = false, channelId = null)), null, serverId))
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Conversation(name = "ops", dm = false, archived = true, channelId = "ch-ops")), null, serverId))
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Conversation(name = "", dm = false, joint = true, channelId = "ch-joint")), null, serverId))
        assertNull(
            resolveArtifactPinTarget(
                artifact(ArtifactHome.Conversation(name = "lounge", dm = false, loungeAgent = ChannelLoungeAgent(id = "a1", name = "Ruby"), channelId = "ch-lounge")),
                null,
                serverId,
            ),
        )
        assertNull(
            resolveArtifactPinTarget(
                artifact(ArtifactHome.Conversation(name = "_lounge-ruby-123", dm = false, channelId = "ch-lounge")),
                null,
                serverId,
            ),
        )

        val archivedSnap =
            snapshot(
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-ops"),
                            channelId = ChannelId("ch-ops"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "ops",
                            archived = true,
                        ),
                        HomeChannelRow(
                            threadId = ThreadId("ch-l"),
                            channelId = ChannelId("ch-l"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "ruby",
                            loungeAgentId = "agent-1",
                        ),
                    ),
                dms =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-1"),
                            channelId = ChannelId("dm-1"),
                            name = "Tenny",
                            archived = true,
                        ),
                    ),
            )
        assertNull(resolveArtifactPinTarget(channelSummary, archivedSnap, serverId))
        assertNull(resolveArtifactPinTarget(dmSummary, archivedSnap, serverId))
        assertNull(resolveArtifactPinTarget(artifact(ArtifactHome.Conversation(name = "ruby", dm = false, channelId = "ch-l")), archivedSnap, serverId))
    }

    @Test
    fun enforcesFlagAuthorityDmRulesAndJointUnavailable() {
        val chTarget = ArtifactPinConversationTarget("ch-ops", isDm = false, channelType = "channel", place = "#ops")
        val dmTarget = ArtifactPinConversationTarget("dm-1", isDm = true, channelType = "dm", place = "Tenny")
        val editorAuthority = ChannelViewerAuthorityView.Known(ChannelViewerAuthority(capabilities = ChannelCapabilities(editChannelMetadata = true)))
        val memberAuthority = ChannelViewerAuthorityView.Known(ChannelViewerAuthority(capabilities = ChannelCapabilities(editChannelMetadata = false)))

        assertTrue(canPinArtifactToConversation(chTarget, workspaceArtifactsEnabled = true, authorityView = editorAuthority, unavailable = null))
        assertFalse(canPinArtifactToConversation(chTarget, workspaceArtifactsEnabled = false, authorityView = editorAuthority, unavailable = null))
        assertFalse(canPinArtifactToConversation(chTarget, workspaceArtifactsEnabled = true, authorityView = ChannelViewerAuthorityView.Loading, unavailable = null))
        assertFalse(canPinArtifactToConversation(chTarget, workspaceArtifactsEnabled = true, authorityView = memberAuthority, unavailable = null))
        assertFalse(canPinArtifactToConversation(chTarget, workspaceArtifactsEnabled = true, authorityView = editorAuthority, unavailable = ChannelAnnouncementUnavailableReason.JointServerOff))

        // DM requires no editChannelMetadata authority.
        assertTrue(canPinArtifactToConversation(dmTarget, workspaceArtifactsEnabled = true, authorityView = null, unavailable = null))
        assertFalse(canPinArtifactToConversation(dmTarget, workspaceArtifactsEnabled = false, authorityView = null, unavailable = null))
    }

    @Test
    fun determinesCurrentlyPinnedFromFetchedSliceOrRowFallback() {
        val ann =
            RaftChannelAnnouncement(
                artifactId = "pt_1",
                title = "Rules",
                version = 1,
                updatedAt = "2026-12-25T00:00:00.000Z",
                updatedBy = RaftChannelAnnouncementActor(RaftChannelAnnouncementActorType.User, "u1", "Lagoon"),
                note = null,
                seen = true,
                excerpt = null,
            )
        assertTrue(isArtifactCurrentlyPinned("pt_1", ChannelAnnouncementSlice.Unread, RaftChannelRowAnnouncement("pt_1")))
        assertFalse(isArtifactCurrentlyPinned("pt_1", ChannelAnnouncementSlice.Unread, RaftChannelRowAnnouncement("pt_other")))
        assertFalse(isArtifactCurrentlyPinned("pt_1", ChannelAnnouncementSlice(read = true, announcement = null), RaftChannelRowAnnouncement("pt_1")))
        assertTrue(isArtifactCurrentlyPinned("pt_1", ChannelAnnouncementSlice(read = true, announcement = ann), RaftChannelRowAnnouncement(null)))
    }

    @Test
    fun ensureChannelAuthorityDeduplicatesConcurrentReadsAndReturnsImmediatelyWhenStored() =
        runTest {
            var fetchCalls = 0
            val gate = CompletableDeferred<ChannelViewerAuthority?>()
            val expected = ChannelViewerAuthority(role = "admin", capabilities = ChannelCapabilities(editChannelMetadata = true), revision = 3L)
            val store =
                SharedChannelAuthorityStore(
                    scope = backgroundScope,
                    fetchChannelAuthority = { _, _ ->
                        fetchCalls += 1
                        gate.await()
                    },
                )

            val first = async { store.ensureChannelAuthority(serverId, "ch-ops") }
            val second = async { store.ensureChannelAuthority(serverId, "ch-ops") }
            runCurrent()
            assertEquals(1, fetchCalls, "concurrent ensureChannelAuthority calls share one in-flight read")

            gate.complete(expected)
            assertEquals(expected, first.await())
            assertEquals(expected, second.await())

            // Stored authority returns immediately with zero extra fetches.
            assertEquals(expected, store.ensureChannelAuthority(serverId, "ch-ops"))
            assertEquals(1, fetchCalls)
        }
}
