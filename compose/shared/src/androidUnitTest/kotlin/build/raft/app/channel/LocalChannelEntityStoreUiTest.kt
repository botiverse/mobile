package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.StateObject
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelEntityPatch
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
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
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
