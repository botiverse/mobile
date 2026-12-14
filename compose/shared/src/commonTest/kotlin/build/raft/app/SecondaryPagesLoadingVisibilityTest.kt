package build.raft.app

import build.raft.app.data.ChannelFileItem
import build.raft.app.data.ChannelFilesSnapshot
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeServerDrawerConversationSection
import build.raft.app.data.HomeServerDrawerLoadStatus
import build.raft.app.data.HomeServerDrawerNormalizedContent
import build.raft.app.data.HomeServerDrawerNormalizedRow
import build.raft.app.data.HomeServerDrawerSectionState
import build.raft.app.data.HomeServerDrawerState
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MemberSnapshot
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.authSessionFixture
import build.raft.app.members.membersHeaderRefreshIndicatorVisible
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.RaftAppIdentity
import build.raft.app.settings.SharedMembersUiState
import build.raft.app.settings.appShellAboutFallbackSnapshot
import build.raft.app.settings.resolveSharedMembersCachedContent
import build.raft.app.settings.savedHeaderRefreshIndicatorVisible
import build.raft.app.settings.toRaftHomeServerDrawerHostedSections
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadFilesIntent
import build.raft.app.thread.SharedThreadFilesStore
import build.raft.app.thread.shouldFetchInitialFiles
import build.raft.app.thread.threadFilesRefreshIndicatorActive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class SecondaryPagesLoadingVisibilityTest {
    @Test
    fun drawerHostedSectionTreatsNormalizedConversationRowsAsCached() {
        val serverId = ServerId("srv-2")
        val server = ServerSummary(serverId, "Engineering", slug = "eng")
        val channelRow =
            HomeChannelRow(
                threadId = ThreadId("c-general"),
                channelId = ChannelId("c-general"),
                name = "general",
                kind = ConversationKind.Channel,
            )
        val drawerState =
            HomeServerDrawerState(
                expanded = true,
                expandedServerIds = setOf(serverId.value),
                sections =
                    mapOf(
                        serverId to
                            HomeServerDrawerSectionState(
                                server = server,
                                content = null,
                                normalizedContent =
                                    HomeServerDrawerNormalizedContent(
                                        rows =
                                            listOf(
                                                HomeServerDrawerNormalizedRow.SectionHeader(
                                                    section = HomeServerDrawerConversationSection.Channel,
                                                    count = 1,
                                                ),
                                                HomeServerDrawerNormalizedRow.Conversation(
                                                    section = HomeServerDrawerConversationSection.Channel,
                                                    conversation = channelRow,
                                                ),
                                            ),
                                        firstConversationIndex = 1,
                                    ),
                                status = HomeServerDrawerLoadStatus.Refreshing,
                            )
                    ),
            )

        val hostedSection = drawerState.toRaftHomeServerDrawerHostedSections().single()
        assertTrue(hostedSection.hasCachedConversations)
        assertFalse(homeServerDrawerHeaderSpinning(hostedSection.header.status, hostedSection.hasCachedConversations))
    }

    @Test
    fun tasksAndSavedHeadersSuppressRefreshSpinnerOverCachedContentAndColdLoading() {
        // Cached content on screen -> silent background refresh in header.
        assertFalse(sharedTasksHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedContent = true))
        assertFalse(savedHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedContent = true))

        // Cold load with centered loading indicator -> no duplicate top-bar spinner.
        assertFalse(sharedTasksHeaderRefreshIndicatorVisible(refreshing = true, coldLoading = true))
        assertFalse(savedHeaderRefreshIndicatorVisible(refreshing = true, coldLoading = true))

        // User pull-to-refresh -> pull indicator alone.
        assertFalse(sharedTasksHeaderRefreshIndicatorVisible(refreshing = true, pullRefreshing = true))
        assertFalse(savedHeaderRefreshIndicatorVisible(refreshing = true, pullRefreshing = true))

        // Uncached error retry without centered loading or pull -> header spinner remains allowed.
        assertTrue(sharedTasksHeaderRefreshIndicatorVisible(refreshing = true))
        assertTrue(savedHeaderRefreshIndicatorVisible(refreshing = true))
    }

    @Test
    fun channelSettingsSuppressesHeaderRefreshOverContentAndSeedsMemberAvatarsFromConversationPayload() {
        assertFalse(channelSettingsHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedContent = true))
        assertTrue(channelSettingsHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedContent = false))

        val inFlightEmpty =
            SharedServerChannelMembersSlice(
                serverId = "srv-1",
                channelId = "ch-1",
                status = SharedServerMembersLoadStatus.InFlight,
            )
        val conversationMembers =
            listOf(
                RaftThreadMemberItem(
                    id = "u-artin",
                    displayName = "Artin",
                    handle = "artin",
                    kind = "human",
                    avatarLabel = "AR",
                ),
                RaftThreadMemberItem(
                    id = "a-lagoon",
                    displayName = "Lagoon",
                    handle = "lagoon",
                    kind = "agent",
                    avatarLabel = "LA",
                ),
            )

        val seeded = effectiveChannelSettingsMemberSlice(inFlightEmpty, conversationMembers)
        assertEquals(listOf("u-artin", "a-lagoon"), seeded.members.map { it.id.value })
        assertFalse(seeded.canAddMembers)

        // Once authoritative members finish loading (even empty) or fail, conversation stand-ins do not override.
        val loadedEmpty = inFlightEmpty.copy(status = SharedServerMembersLoadStatus.Loaded)
        assertTrue(effectiveChannelSettingsMemberSlice(loadedEmpty, conversationMembers).members.isEmpty())
        val erroredEmpty = inFlightEmpty.copy(status = SharedServerMembersLoadStatus.Error)
        assertTrue(effectiveChannelSettingsMemberSlice(erroredEmpty, conversationMembers).members.isEmpty())
    }

    @Test
    fun channelFilesTabSeedsConversationAttachmentsImmediatelyAndRefreshesSilently() = runTest {
        val release = CompletableDeferred<Unit>()
        val repository =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.Error(ScreenError("unused", retryable = false))
            ).apply {
                releaseChannelFiles = release
                channelFilesResults +=
                    DataResult.Content(
                        ChannelFilesSnapshot(
                            channelId = ChannelId("channel-1"),
                            items =
                                listOf(
                                    ChannelFileItem(
                                        attachment =
                                            Attachment(
                                                id = AttachmentId("att-server"),
                                                name = "server-full.pdf",
                                                mimeType = "application/pdf",
                                                sizeLabel = "12 KB",
                                            )
                                    ),
                                    ChannelFileItem(
                                        attachment =
                                            Attachment(
                                                id = AttachmentId("att-local"),
                                                name = "seeded.png",
                                                mimeType = "image/png",
                                                sizeLabel = "4 KB",
                                            )
                                    ),
                                ),
                        )
                    )
            }
        val store =
            SharedThreadFilesStore(
                dataSource =
                    testSharedThreadDataSource(
                        networkApi = ReplyThreadAccessNetworkApi,
                        sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        conversationRepository = repository,
                    ),
                scope = backgroundScope,
            )
        val routeWithAttachment =
            RaftThreadScreenPayload(
                instanceId = "files-route",
                sourceThreadId = "channel-1",
                status = "content",
                messages =
                    listOf(
                        RaftThreadMessageItem(
                            id = "msg-1",
                            authorId = "u1",
                            authorName = "Alice",
                            timestampLabel = "2026-06-25T10:24:00.000Z",
                            attachments =
                                listOf(
                                    RaftThreadAttachmentItem(
                                        id = "att-local",
                                        name = "seeded.png",
                                        mimeType = "image/png",
                                        sizeLabel = "4 KB",
                                        sizeBytes = 4096L,
                                    )
                                ),
                        )
                    ),
            )

        store.dispatch(SharedThreadFilesIntent.Start(routeWithAttachment))
        assertEquals("content", store.state.value.payload.status)
        assertEquals(listOf("att-local"), store.state.value.payload.items.map { it.attachmentId })
        assertTrue(store.state.value.shouldFetchInitialFiles())
        assertFalse(threadFilesRefreshIndicatorActive(store.state.value))

        // Initial background reconciliation keeps seeded rows displayed without flashing loading or spinner.
        store.dispatch(SharedThreadFilesIntent.Refresh("initial_tab"))
        runCurrent()
        assertEquals("content", store.state.value.payload.status)
        assertEquals(listOf("att-local"), store.state.value.payload.items.map { it.attachmentId })
        assertFalse(threadFilesRefreshIndicatorActive(store.state.value))

        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("att-server", "att-local"), store.state.value.payload.items.map { it.attachmentId })
        assertFalse(store.state.value.shouldFetchInitialFiles())
        assertFalse(threadFilesRefreshIndicatorActive(store.state.value))
        store.clear()
    }

    @Test
    fun membersListsResolveStoreCachedMembersImmediatelyAndHideHeaderRefreshSpinners() {
        val server = ServerSummary(ServerId("srv-1"), "Raft")
        val member =
            MemberProfile(
                id = MemberId("u-1"),
                displayName = "Alice",
                handle = "alice",
                kind = MemberKind.Human,
            )

        assertFalse(membersHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedMembers = true))
        assertTrue(membersHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedMembers = false))
        assertFalse(membersHeaderRefreshIndicatorVisible(refreshing = true, pullRefreshing = true, hasDisplayedMembers = false))

        assertFalse(channelMembersHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedMembers = true))
        assertFalse(channelMembersHeaderRefreshIndicatorVisible(refreshing = true, bodyShowsLoadingState = true))
        assertTrue(channelMembersHeaderRefreshIndicatorVisible(refreshing = true))

        // Unloaded empty fallback snapshot must not bypass initial loading.
        assertNull(
            resolveSharedMembersCachedContent(
                currentState = null,
                initialContent = null,
                currentServerId = "srv-1",
                currentUserId = "u-1",
                storeSnapshot = MemberSnapshot(server = server, members = emptyList()),
                storeEntryStatus = SharedServerMembersLoadStatus.Idle,
            )
        )

        // Cached store members resolve directly to Content on frame 0 without waiting for network refresh.
        val resolved =
            assertNotNull(
                resolveSharedMembersCachedContent(
                    currentState = null,
                    initialContent = null,
                    currentServerId = "srv-1",
                    currentUserId = "u-1",
                    storeSnapshot = MemberSnapshot(server = server, members = listOf(member)),
                    storeEntryStatus = SharedServerMembersLoadStatus.InFlight,
                )
            )
        assertEquals(listOf("u-1"), resolved.members.map { it.id.value })
    }

    @Test
    fun settingsAboutFallbackReadsAppIdentityVersionDirectlyInsteadOfLoadingPlaceholder() {
        val stamped =
            appShellAboutFallbackSnapshot(
                session = null,
                identity = RaftAppIdentity(name = "Raft", version = "1.41.0", buildNumber = "14100001", buildType = "release"),
                unknownVersionLabel = "Unknown",
                unknownUserLabel = "Unknown",
                noneServerLabel = "None",
                signedInLabel = "Signed in",
                signedOutLabel = "Signed out",
                checkingLabel = "Checking…",
            )
        assertEquals("1.41.0", stamped.versionLabel)
        assertEquals("14100001", stamped.buildLabel)
        assertEquals("14100001", stamped.versionCodeLabel)

        val unstamped =
            appShellAboutFallbackSnapshot(
                session = null,
                identity = null,
                unknownVersionLabel = "Unknown",
                unknownUserLabel = "Unknown",
                noneServerLabel = "None",
                signedInLabel = "Signed in",
                signedOutLabel = "Signed out",
                checkingLabel = "Checking…",
            )
        assertEquals("Unknown", unstamped.versionLabel)
        assertEquals("", unstamped.buildLabel)
    }
}
