package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.StateObject
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.ArtifactHome
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelEntityPatch
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxTaskConversation
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.RaftAvatarCacheRuntime
import build.raft.app.data.RaftAvatarNativeCache
import build.raft.app.data.RaftDataStoreProvider
import build.raft.app.data.RaftDataStoreRegistry
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.ServiceNoticeStore
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedChannelAuthorityStore
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.SharedHomeSearchEntityRow
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarHead
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeNavBarTitleExtras
import build.raft.app.shell.RaftNativeNavBarTitleLeading
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.thread.ChannelProfileUpdateStatus
import build.raft.app.thread.RaftForwardPickerTargetRow
import build.raft.app.thread.RaftForwardTargetPickerItem
import build.raft.app.thread.RaftForwardTargetVisualKind
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.threadHeaderProjectionInput
import build.raft.app.thread.threadHeaderProjectionRoutePayload
import build.raft.app.thread.withCanonicalChannelEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies `#proj-mobile:#264` snapshot isolation, `#proj-mobile:#553` narrow recomposition, and
 * `ProvideProcessChannelEntityStore` cold-start/deduplication invariants for
 * [LocalChannelEntityStore], [ProvideChannelEntityStore], [rememberChannelEntity],
 * [rememberChannelDisplay], and [rememberChannelKindGlyph] (`#proj-mobile:#778` Phase 1).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalChannelEntityStoreUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun localChannelEntityStoreDefaultIsNotASnapshotStateObject() =
        runRobolectricComposeUiTest {
            var defaultSource: ChannelEntityComposeSource? = null
            setContent {
                defaultSource = LocalChannelEntityStore.current
            }
            waitForIdle()
            val resolved = assertNotNull(defaultSource)
            assertFalse(
                resolved is StateObject,
                "LocalChannelEntityStore default source must not be a Compose snapshot StateObject: $resolved",
            )
            val snapshotReads = mutableListOf<Any>()
            val snapshot = Snapshot.takeSnapshot(readObserver = { snapshotReads += it })
            try {
                snapshot.enter {
                    assertNull(resolved.readEntity("server-1", "ch-1"))
                    assertNull(resolved.readPendingPatch("server-1", "ch-1"))
                }
            } finally {
                snapshot.dispose()
            }
            assertTrue(
                snapshotReads.isEmpty(),
                "Reading LocalChannelEntityStore default source must not record snapshot reads: $snapshotReads",
            )
        }

    @Test
    fun mutatingOneChannelRecomposesOnlyItsLeafWithoutRecomposingRootOrSibling() =
        runRobolectricComposeUiTest {
            val store = SharedChannelEntityStore()
            val token = store.beginRequest("server-1")
            store.ingestServerChannels(
                token,
                listOf(
                    CanonicalChannelEntity(
                        serverId = ServerId("server-1"),
                        channelId = ChannelId("ch-1"),
                        name = "secret",
                        channelType = "private",
                    ),
                    CanonicalChannelEntity(
                        serverId = ServerId("server-1"),
                        channelId = ChannelId("ch-2"),
                        name = "general",
                        channelType = "channel",
                    ),
                ),
            )

            var rootRecompositions = 0
            var ch1Recompositions = 0
            var ch2Recompositions = 0
            var ch1Display: ChannelDisplayModel? = null
            var ch1Glyph: RaftChannelKindGlyph? = null
            var ch1Entity: CanonicalChannelEntity? = null
            var ch2Display: ChannelDisplayModel? = null

            setContent {
                ProvideChannelEntityStore(store) {
                    ChannelEntityRootProbe(
                        onRootRecompose = { rootRecompositions += 1 },
                        onCh1Update = { entity, display, glyph ->
                            ch1Recompositions += 1
                            ch1Entity = entity
                            ch1Display = display
                            ch1Glyph = glyph
                        },
                        onCh2Update = { display ->
                            ch2Recompositions += 1
                            ch2Display = display
                        },
                    )
                }
            }
            waitForIdle()

            assertEquals(1, rootRecompositions)
            assertEquals(1, ch1Recompositions)
            assertEquals(1, ch2Recompositions)
            assertEquals("secret", ch1Entity?.name)
            assertEquals("secret", ch1Display?.name)
            assertEquals(RaftChannelKindGlyph.Lock, ch1Glyph)
            assertEquals("general", ch2Display?.name)

            // Mutate ONLY ch-1 (private -> public + rename).
            store.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(name = "announced", channelType = "channel"),
            )
            waitForIdle()

            assertEquals(1, rootRecompositions, "Root provider must NOT recompose on channel mutation")
            assertEquals(1, ch2Recompositions, "Unrelated sibling ch-2 must NOT recompose when ch-1 mutates")
            assertEquals(2, ch1Recompositions, "Mutated leaf ch-1 must recompose exactly once")
            assertEquals("announced", ch1Entity?.name)
            assertEquals("announced", ch1Display?.name)
            assertEquals("channel", ch1Display?.channelType)
            assertEquals(RaftChannelKindGlyph.Hash, ch1Glyph)
        }

    @Test
    fun pendingPatchOverlaysUnloadedFallbackAndUpgradesOnFullIngest() =
        runRobolectricComposeUiTest {
            val store = SharedChannelEntityStore()
            var latestDisplay: ChannelDisplayModel? = null
            var latestGlyph: RaftChannelKindGlyph? = null

            setContent {
                ProvideChannelEntityStore(store) {
                    val display =
                        rememberChannelDisplay(
                            serverId = "server-1",
                            channelId = "ch-cold",
                            fallbackName = "old-cold",
                            fallbackType = "private",
                        )
                    val glyph =
                        rememberChannelKindGlyph(
                            serverId = "server-1",
                            channelId = "ch-cold",
                            fallbackType = "private",
                            serverPublicPageLive = true,
                        )
                    SideEffect {
                        latestDisplay = display
                        latestGlyph = glyph
                    }
                }
            }
            waitForIdle()

            assertEquals("old-cold", latestDisplay?.name)
            assertEquals(false, latestDisplay?.isCanonicalLoaded)
            assertEquals(RaftChannelKindGlyph.Lock, latestGlyph)

            // Patch arrives before full fetch: fallback updates immediately.
            store.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-cold"),
                patch = ChannelEntityPatch(name = "open-cold", channelType = "channel", visitorVisible = true),
            )
            waitForIdle()
            assertEquals("open-cold", latestDisplay?.name)
            assertEquals("channel", latestDisplay?.channelType)
            assertEquals(false, latestDisplay?.isCanonicalLoaded)
            assertEquals(RaftChannelKindGlyph.PublicPage, latestGlyph)

            // Full fetch upgrades isCanonicalLoaded to true and retains guarded fields.
            val token = store.beginRequest("server-1")
            store.ingestChannelDetail(
                token,
                CanonicalChannelEntity(
                    serverId = ServerId("server-1"),
                    channelId = ChannelId("ch-cold"),
                    name = "old-cold",
                    channelType = "private",
                    hasExternalRelation = true,
                ),
            )
            waitForIdle()
            assertEquals(true, latestDisplay?.isCanonicalLoaded)
            assertEquals("open-cold", latestDisplay?.name)
            assertEquals(true, latestDisplay?.hasExternalRelation)
            assertEquals(RaftChannelKindGlyph.PublicPage, latestGlyph)
        }

    @Test
    fun processRootTracksProviderCreationDeduplicatesAmbientSourceAndResetsOnClear() =
        runRobolectricComposeUiTest {
            // Touch RaftSharedStoreRegistry first so its init block runs cleanly without NPE.
            val existingProvider = RaftSharedStoreRegistry.currentOrNull()
            var activeProvider: RaftDataStoreProvider? = null
            RaftDataStoreRegistry.bindCurrentProvider(provider = { activeProvider }, initial = null)
            try {
                val store = SharedChannelEntityStore()
                val fakeProvider = fakeDataStoreProvider(store)
                var rootRecompositions = 0
                var ambientSource: ChannelEntityComposeSource? = null
                var latestEntity: CanonicalChannelEntity? = null

                setContent {
                    ProvideProcessChannelEntityStore {
                        val currentSource = LocalChannelEntityStore.current
                        SideEffect {
                            rootRecompositions += 1
                            ambientSource = currentSource
                        }
                        ProcessChannelEntityLeaf(onEntity = { latestEntity = it })
                    }
                }
                waitForIdle()
                assertEquals(1, rootRecompositions)
                assertNull(latestEntity)
                assertFalse(assertNotNull(ambientSource).isDirectlyBackedBy(store))

                // Simulate lazy RaftSharedStoreProvider creation after cold-start RaftCmpRoot mounted.
                activeProvider = fakeProvider
                RaftDataStoreRegistry.notifyProviderChanged(fakeProvider)
                val token = store.beginRequest("server-1")
                store.ingestChannelDetail(
                    token,
                    CanonicalChannelEntity(
                        serverId = ServerId("server-1"),
                        channelId = ChannelId("ch-1"),
                        name = "public-now",
                        channelType = "channel",
                    ),
                )
                waitForIdle()

                assertEquals(1, rootRecompositions, "Process root must NOT recompose when provider initializes or mutates")
                assertEquals("public-now", latestEntity?.name)
                assertTrue(
                    assertNotNull(ambientSource).isDirectlyBackedBy(store),
                    "Ambient process source must match live store so screen roots reuse it without duplicate collectAsState",
                )

                // Simulate clearForTests(): ambient source stops matching the discarded store and clears leaf state.
                activeProvider = null
                RaftDataStoreRegistry.notifyProviderChanged(null)
                waitForIdle()
                assertFalse(assertNotNull(ambientSource).isDirectlyBackedBy(store))
                assertNull(latestEntity)
            } finally {
                RaftDataStoreRegistry.bindCurrentProvider(
                    provider = RaftSharedStoreRegistry::currentOrNull,
                    initial = existingProvider ?: RaftSharedStoreRegistry.currentOrNull(),
                )
            }
        }

    @Test
    fun rememberChannelEntityComposeSourceOrAmbientReusesMatchingAmbientSource() =
        runRobolectricComposeUiTest {
            val store = SharedChannelEntityStore()
            var outerSource: ChannelEntityComposeSource? = null
            var reusedSource: ChannelEntityComposeSource? = null

            setContent {
                ProvideChannelEntityStore(store) {
                    outerSource = LocalChannelEntityStore.current
                    reusedSource = rememberChannelEntityComposeSourceOrAmbient(store)
                }
            }
            waitForIdle()
            assertSame(assertNotNull(outerSource), assertNotNull(reusedSource))
        }

    @Test
    fun rememberRaftChannelKindsStateOverlaysCanonicalEntityStoreWithoutRootRecomposition() =
        runRobolectricComposeUiTest {
            val entityStore = SharedChannelEntityStore()
            val homeSnapshot =
                HomeSnapshot(
                    server = ServerSummary(id = ServerId("server-1"), name = "Raft", slug = "raft", publicPageLive = true),
                    currentMember = MemberProfile(id = MemberId("u1"), displayName = "User", handle = "user", kind = MemberKind.Human),
                    channels =
                        listOf(
                            HomeChannelRow(
                                threadId = ThreadId("ch-1"),
                                channelId = ChannelId("ch-1"),
                                channelType = "private",
                                name = "secret",
                            ),
                        ),
                    directMessages = emptyList(),
                    unreadTotal = 0,
                )
            val homeSession =
                StoredAuthSession(
                    user = StoredAuthUser(id = "u1", email = "u1@raft.build", displayName = "User"),
                    accessToken = "tok",
                    refreshToken = "ref",
                    selectedServerId = "server-1",
                )
            val homeState =
                SharedHomeState(
                    content = SharedHomeContentState.Content(snapshot = homeSnapshot, session = homeSession),
                )
            val homeStateFlow = MutableStateFlow(homeState)

            var rootRecompositions = 0
            var directKinds: RaftChannelKinds? = null
            var flowKinds: RaftChannelKinds? = null

            setContent {
                ProvideChannelEntityStore(entityStore) {
                    val directKindsState = rememberRaftChannelKindsState(homeState)
                    val flowKindsState = rememberRaftChannelKindsState(homeStateFlow)
                    SideEffect { rootRecompositions += 1 }
                    CompositionLocalProvider(LocalRaftChannelKinds provides directKindsState) {
                        ChannelKindsLeaf(onKinds = { directKinds = it })
                    }
                    ChannelKindsStateLeaf(state = flowKindsState, onKinds = { flowKinds = it })
                }
            }
            waitForIdle()

            assertEquals(1, rootRecompositions)
            assertEquals(RaftChannelKindGlyph.Lock, directKinds?.glyph("ch-1", "channel"))
            assertEquals(RaftChannelKindGlyph.Lock, flowKinds?.glyph("ch-1", "channel"))

            // Toggling visibility + public-page in SharedChannelEntityStore updates both overloads
            // without recomposing the provider root.
            entityStore.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(channelType = "channel", visitorVisible = true),
            )
            val token = entityStore.beginRequest("server-1")
            entityStore.ingestChannelDetail(
                token,
                CanonicalChannelEntity(
                    serverId = ServerId("server-1"),
                    channelId = ChannelId("ch-extra"),
                    name = "slack-sync",
                    channelType = "channel",
                    bridgeProvider = "slack",
                ),
            )
            waitForIdle()

            assertEquals(1, rootRecompositions, "Provider root must NOT recompose on SharedChannelEntityStore updates")
            assertEquals(RaftChannelKindGlyph.PublicPage, directKinds?.glyph("ch-1", "private"))
            assertEquals(RaftChannelKindGlyph.PublicPage, flowKinds?.glyph("ch-1", "private"))
            assertEquals(RaftChannelKindGlyph.Slack, directKinds?.glyph("ch-extra", "channel"))
            assertEquals(RaftChannelKindGlyph.Slack, flowKinds?.glyph("ch-extra", "channel"))
        }

    @Test
    fun channelInfoFormPreservesDirtyEditsWhileUntouchedFieldsFollowCanonicalUpdates() =
        runRobolectricComposeUiTest {
            val channelFlow =
                MutableStateFlow(
                    HomeChannelRow(
                        threadId = ThreadId("ch-1"),
                        channelId = ChannelId("ch-1"),
                        channelType = "private",
                        name = "secret-room",
                        subtitle = "Initial description",
                    ),
                )
            var dirtyFlag = false

            setContent {
                RaftDesignSystemTheme {
                    val channel by channelFlow.collectAsState()
                    ChannelInfoForm(
                        channel = channel,
                        nameEditable = true,
                        enabled = true,
                        status = ChannelProfileUpdateStatus.Idle,
                        errorCode = null,
                        slackBridge = null,
                        onSave = { _, _, _ -> },
                        onClearStatus = {},
                        onDirtyChange = { dirtyFlag = it },
                    )
                }
            }
            waitForIdle()
            assertFalse(dirtyFlag)

            // User edits ONLY the name field (leaves description untouched).
            onNodeWithText("secret-room").performTextReplacement("unsaved-local-name")
            waitForIdle()
            assertTrue(dirtyFlag)

            // Remote canonical update arrives changing both name and description.
            channelFlow.value =
                channelFlow.value.copy(
                    name = "remote-renamed",
                    subtitle = "Remote updated description",
                    channelType = "channel",
                )
            waitForIdle()

            // Dirty name buffer is preserved; untouched description follows the remote canonical update.
            onNodeWithText("unsaved-local-name").assertExists()
            onNodeWithText("Remote updated description").assertExists()
        }

    @Test
    fun threadHeaderCanonicalEntityReactivityUpdatesNativeNavBarBridgeTitleAndGlyph() =
        runRobolectricComposeUiTest {
            val entityStore = SharedChannelEntityStore()
            val bridge = RaftNativeNavBarBridge()
            val titles = mutableListOf<String>()
            val extras = mutableListOf<String>()
            bridge.attachListener(
                object : RaftNativeNavBarListener {
                    override fun onNativeNavBarChanged(
                        title: String,
                        subtitle: String?,
                        actionsJson: String,
                        extrasJson: String,
                        titleMenuJson: String,
                        hasBack: Boolean,
                        nested: Boolean,
                        titleImage: RaftNativeTabBarAvatar?,
                    ) {
                        titles += title
                        extras += extrasJson
                    }

                    override fun onNativeNavBarCleared() = Unit

                    override fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean) = Unit
                },
            )
            val entry = RaftNativeNavBarBridge.Entry()
            bridge.activate(entry)

            val routePayload =
                RaftThreadScreenPayload(
                    instanceId = "ch-1",
                    title = "secret-room",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "private",
                    sourceThreadId = "ch-1",
                    streamChannelId = "ch-1",
                    showModeTabs = true,
                )
            val staleDirectory =
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "ch-1",
                    aliases = setOf("ch-1"),
                    conversationKind = ConversationKind.Channel,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "private",
                    title = "secret-room",
                )

            setContent {
                ProvideChannelEntityStore(entityStore) {
                    val source = LocalChannelEntityStore.current
                    val headerDisplay =
                        remember(source) {
                            derivedStateOf {
                                val entity = source.readEntity("server-1", "ch-1")
                                val pending = if (entity == null) source.readPendingPatch("server-1", "ch-1") else null
                                routePayload
                                    .threadHeaderProjectionRoutePayload()
                                    .threadHeaderProjectionInput()
                                    .displayModel(staleDirectory, routePayload)
                                    .withCanonicalChannelEntity(routePayload, entity, pending)
                                    .copy(serverPublicPageLive = true)
                            }
                        }.value
                    SideEffect {
                        bridge.publish(
                            entry,
                            RaftNativeNavBarHead(
                                title = headerDisplay.title,
                                subtitle = headerDisplay.subtitle,
                                actions = emptyList(),
                                extras =
                                    RaftNativeNavBarTitleExtras(
                                        leading = RaftNativeNavBarTitleLeading.Channel(headerDisplay.channelKindGlyph),
                                    ),
                            ),
                        )
                    }
                }
            }
            waitForIdle()

            assertEquals("secret-room", titles.last())
            assertTrue(extras.last().contains("lucide-private"), "Expected Lock icon initially, got ${extras.last()}")

            // Mutate SharedChannelEntityStore directly (without patching staleDirectory):
            // iOS native nav bar head immediately updates both title and leading glyph.
            entityStore.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(name = "public-launch", channelType = "channel", visitorVisible = true),
            )
            waitForIdle()

            assertEquals("public-launch", titles.last())
            assertTrue(
                extras.last().contains("lucide-public-page-channel"),
                "Expected PublicPage globe icon after canonical update, got ${extras.last()}",
            )
        }

    @Test
    fun activityRowChannelOverlayRecomposesNarrowlyOnCanonicalMutation() =
        runRobolectricComposeUiTest {
            val entityStore = SharedChannelEntityStore()
            val token = entityStore.beginRequest("server-1")
            entityStore.ingestServerChannels(
                token,
                listOf(
                    CanonicalChannelEntity(
                        serverId = ServerId("server-1"),
                        channelId = ChannelId("ch-1"),
                        name = "secret-room",
                        channelType = "private",
                    ),
                    CanonicalChannelEntity(
                        serverId = ServerId("server-1"),
                        channelId = ChannelId("ch-2"),
                        name = "design",
                        channelType = "channel",
                    ),
                ),
            )
            val channelItem =
                InboxItem(
                    key = "channel:ch-1",
                    kind = InboxItemKind.Channel,
                    channelId = ChannelId("ch-1"),
                    channelName = "secret-room",
                    channelKind = ConversationKind.Channel,
                    channelType = "private",
                )
            val taskItem =
                InboxItem(
                    key = "thread:task-conv-1",
                    kind = InboxItemKind.Thread,
                    channelId = ChannelId("task-conv-1"),
                    channelName = "Ship it",
                    channelKind = ConversationKind.Task,
                    channelType = "task",
                    threadChannelId = ChannelId("task-conv-1"),
                    parentChannelId = ChannelId("ch-1"),
                    parentChannelName = "secret-room",
                    parentChannelKind = ConversationKind.Channel,
                    parentChannelType = "private",
                    taskNumber = 42,
                    taskStatus = TaskStatus.InProgress,
                    taskConversation = InboxTaskConversation(taskId = TaskId("t-42"), taskTitle = "Ship it"),
                )
            val objectItem =
                InboxItem(
                    key = "object:artifact:art-1",
                    kind = InboxItemKind.Object,
                    channelId = ChannelId("ch-1"),
                    channelName = "Spec",
                    channelKind = ConversationKind.Channel,
                    activityObject =
                        ActivityObjectRow(
                            objectKind = "artifact",
                            objectId = "art-1",
                            title = "Spec",
                            homeKind = "channel",
                            homeLabel = "secret-room",
                            homeChannelId = "ch-1",
                        ),
                )
            val siblingItem =
                InboxItem(
                    key = "channel:ch-2",
                    kind = InboxItemKind.Channel,
                    channelId = ChannelId("ch-2"),
                    channelName = "design",
                    channelKind = ConversationKind.Channel,
                    channelType = "channel",
                )
            val context =
                ActivityConversationListContext(
                    serverId = "server-1",
                    serverPublicPageLive = true,
                )
            val baseChannelModel = channelItem.activityConversationRowModel(context, InboxFilter.All)
            val baseTaskModel = taskItem.activityConversationRowModel(context, InboxFilter.All)
            val baseObjectModel = objectItem.activityConversationRowModel(context, InboxFilter.All)
            val baseSiblingModel = siblingItem.activityConversationRowModel(context, InboxFilter.All)

            var latestChannelModel: ActivityConversationRowModel? = null
            var latestTaskModel: ActivityConversationRowModel? = null
            var latestObjectModel: ActivityConversationRowModel? = null
            var siblingRecompositions = 0

            setContent {
                ProvideChannelEntityStore(entityStore) {
                    ActivityOverlayLeaf(channelItem, baseChannelModel, "server-1", true) { latestChannelModel = it }
                    ActivityOverlayLeaf(taskItem, baseTaskModel, "server-1", true) { latestTaskModel = it }
                    ActivityOverlayLeaf(objectItem, baseObjectModel, "server-1", true) { latestObjectModel = it }
                    ActivityOverlayLeaf(siblingItem, baseSiblingModel, "server-1", true) { siblingRecompositions++ }
                }
            }
            waitForIdle()

            assertEquals("secret-room", latestChannelModel?.title?.text)
            assertEquals(RaftChannelKindGlyph.Lock.symbol, latestChannelModel?.channelSymbol)
            assertEquals("#secret-room:#42", latestTaskModel?.threadChannelLabel)
            assertEquals("Ship it", latestTaskModel?.title?.text)
            assertEquals("#secret-room", latestObjectModel?.objectLine?.home)
            val siblingCountBefore = siblingRecompositions

            entityStore.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(name = "public-launch", channelType = "channel", visitorVisible = true),
            )
            waitForIdle()

            assertEquals("public-launch", latestChannelModel?.title?.text)
            assertEquals(RaftChannelKindGlyph.PublicPage.symbol, latestChannelModel?.channelSymbol)
            assertEquals("#public-launch:#42", latestTaskModel?.threadChannelLabel)
            assertEquals("Ship it", latestTaskModel?.title?.text)
            assertEquals("#public-launch", latestObjectModel?.objectLine?.home)
            assertEquals(siblingCountBefore, siblingRecompositions, "Mutating ch-1 must not recompose sibling ch-2 row")
        }

    @Test
    fun tasksCompactRowUpdatesChannelRefLiveWithoutTouchingTaskTitle() =
        runRobolectricComposeUiTest {
            val entityStore = SharedChannelEntityStore()
            val task =
                TaskSummary(
                    id = TaskId("t-1"),
                    title = "Ship visibility SSOT",
                    status = TaskStatus.InProgress,
                    taskNumber = 42,
                    channelId = ChannelId("ch-1"),
                    channelName = "secret-room",
                    channelType = "private",
                    updatedAtLabel = "",
                )
            setContent {
                RaftDesignSystemTheme {
                    ProvideChannelEntityStore(entityStore) {
                        SharedTasksCompactRow(
                            task = task,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = false,
                            firstInGroup = true,
                            lastInGroup = true,
                            onClick = {},
                            serverId = "server-1",
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("#secret-room:#42").assertExists()
            onNodeWithText("Ship visibility SSOT").assertExists()

            entityStore.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(name = "public-launch", channelType = "channel"),
            )
            waitForIdle()
            onNodeWithText("#public-launch:#42").assertExists()
            onNodeWithText("Ship visibility SSOT").assertExists()
        }

    @Test
    fun searchEntityForwardPickerAndArtifactHomeInlineReactToCanonicalEntityStore() =
        runRobolectricComposeUiTest {
            val entityStore = SharedChannelEntityStore()
            val searchResult =
                SearchEntityResult(
                    key = "channel:ch-1",
                    type = SearchEntityType.Channel,
                    title = "secret-room",
                    subtitle = "Channel",
                    threadId = "ch-1",
                    memberIdentity = null,
                    conversationIdentity =
                        ThreadLaunchConversationIdentity(
                            threadId = ThreadId("ch-1"),
                            channelId = ChannelId("ch-1"),
                            channelType = "private",
                            kind = ConversationKind.Channel,
                        ),
                )
            val forwardTarget =
                RaftForwardTargetPickerItem(
                    stableKey = "ch-1",
                    title = "secret-room",
                    subtitle = "",
                    visualKind = RaftForwardTargetVisualKind.PrivateChannel,
                    payload = "ch-1",
                    cacheServerId = "server-1",
                    channelId = "ch-1",
                )
            val artifactHome =
                ArtifactHome.Conversation(
                    name = "secret-room",
                    dm = false,
                    private = true,
                    channelId = "ch-1",
                )
            setContent {
                RaftDesignSystemTheme {
                    ProvideChannelEntityStore(entityStore) {
                        CompositionLocalProvider(LocalArtifactsHomeServerId provides "server-1") {
                            Column {
                                SharedHomeSearchEntityRow(
                                    result = searchResult,
                                    query = "",
                                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                                    cacheServerId = "server-1",
                                    onOpen = {},
                                )
                                RaftForwardPickerTargetRow(
                                    target = forwardTarget,
                                    selected = false,
                                    showCheckbox = false,
                                    interactive = true,
                                    onClick = {},
                                )
                                ArtifactHomeInline(
                                    home = artifactHome,
                                    fromAnotherServer = false,
                                    serverName = "Raft",
                                    serverId = "server-1",
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()
            onAllNodesWithText("secret-room").assertCountEquals(3)

            entityStore.applyPatch(
                serverId = ServerId("server-1"),
                channelId = ChannelId("ch-1"),
                patch = ChannelEntityPatch(name = "public-launch", channelType = "channel"),
            )
            waitForIdle()
            onAllNodesWithText("public-launch").assertCountEquals(3)
            onAllNodesWithText("secret-room").assertCountEquals(0)
        }
}

@Composable
private fun ActivityOverlayLeaf(
    item: InboxItem,
    baseModel: ActivityConversationRowModel,
    serverId: String,
    serverPublicPageLive: Boolean,
    onModel: (ActivityConversationRowModel) -> Unit,
) {
    val overlaid = rememberActivityRowChannelOverlay(item, baseModel, serverId, serverPublicPageLive)
    SideEffect { onModel(overlaid) }
}

private fun fakeDataStoreProvider(store: SharedChannelEntityStore): RaftDataStoreProvider =
    object : RaftDataStoreProvider {
        override val authStore: KeyValueAuthSessionStore get() = error("unused in test")
        override val networkClient: RaftNetworkClient get() = error("unused in test")
        override val serviceNoticeStore: ServiceNoticeStore get() = error("unused in test")
        override val serverFeatureFlags: SharedServerFeatureFlags get() = error("unused in test")
        override val avatarCacheRuntime: RaftAvatarCacheRuntime get() = error("unused in test")
        override val apiEnvironmentStore: SharedApiEnvironmentStore get() = error("unused in test")
        override val channelAuthorityStore: SharedChannelAuthorityStore get() = error("unused in test")
        override val channelEntityStore: SharedChannelEntityStore = store

        override fun ensureServerModelLabelCatalog(serverId: String) = Unit

        override fun refreshServerModelLabelCatalogAfterLiveDetect(serverId: String) = Unit

        override fun createAuthDataSourceForCurrentEnvironment(
            avatarCacheNativeCache: RaftAvatarNativeCache,
        ): SharedAuthDataSource = error("unused in test")
    }

@Composable
private fun ProcessChannelEntityLeaf(
    onEntity: (CanonicalChannelEntity?) -> Unit,
) {
    val entity = rememberChannelEntity(serverId = "server-1", channelId = "ch-1")
    SideEffect { onEntity(entity) }
}

@Composable
private fun ChannelEntityRootProbe(
    onRootRecompose: () -> Unit,
    onCh1Update: (CanonicalChannelEntity?, ChannelDisplayModel, RaftChannelKindGlyph) -> Unit,
    onCh2Update: (ChannelDisplayModel) -> Unit,
) {
    SideEffect { onRootRecompose() }
    ChannelEntityLeafCh1(onCh1Update)
    ChannelEntityLeafCh2(onCh2Update)
}

@Composable
private fun ChannelEntityLeafCh1(
    onUpdate: (CanonicalChannelEntity?, ChannelDisplayModel, RaftChannelKindGlyph) -> Unit,
) {
    val entity = rememberChannelEntity(serverId = "server-1", channelId = "ch-1")
    val display = rememberChannelDisplay(serverId = "server-1", channelId = "ch-1")
    val glyph = rememberChannelKindGlyph(serverId = "server-1", channelId = "ch-1")
    SideEffect { onUpdate(entity, display, glyph) }
}

@Composable
private fun ChannelEntityLeafCh2(
    onUpdate: (ChannelDisplayModel) -> Unit,
) {
    val display = rememberChannelDisplay(serverId = "server-1", channelId = "ch-2")
    SideEffect { onUpdate(display) }
}

@Composable
private fun ChannelKindsLeaf(
    onKinds: (RaftChannelKinds) -> Unit,
) {
    val kinds = currentRaftChannelKinds()
    SideEffect { onKinds(kinds) }
}

@Composable
private fun ChannelKindsStateLeaf(
    state: androidx.compose.runtime.State<RaftChannelKinds>,
    onKinds: (RaftChannelKinds) -> Unit,
) {
    val kinds = state.value
    SideEffect { onKinds(kinds) }
}
