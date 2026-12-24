package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.LocalRaftProfileAvatarSaver
import build.raft.app.members.MembersAgentProfileHeader
import build.raft.app.members.MembersHumanDetailSections
import build.raft.app.members.ProfileAvatarLightboxChangeButtonTag
import build.raft.app.members.ProfileAvatarViewTriggerTag
import build.raft.app.members.RaftProfileAvatarSaver
import build.raft.app.members.profileAvatarDownloadFileName
import build.raft.app.members.profileAvatarImageLightboxRequest
import build.raft.app.members.profileAvatarLightboxAttachmentId
import build.raft.app.members.profileAvatarMimeType
import build.raft.app.members.resolveProfileAvatarImageCandidates
import build.raft.app.model.AvatarReference
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.RaftSettingsAccountPayload
import build.raft.app.settings.RaftSettingsAccountProfile
import build.raft.app.settings.SettingsAccountContent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ProfileAvatarLightboxUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        build.raft.app.image.raftInstallImageLoader()
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val humanAvatarUrl = "https://cdn.raft.build/avatars/users/0123456789abcdef0123456789abcdef.webp"
    private val agentAvatarUrl = "https://cdn.raft.build/avatars/agents/fedcba9876543210fedcba9876543210.webp"

    private fun sampleHuman(
        id: String = "user-2",
        displayName: String = "Alice Chen",
        handle: String = "alice",
        avatar: AvatarReference? = AvatarReference.Url(humanAvatarUrl),
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = displayName,
            handle = handle,
            kind = MemberKind.Human,
            avatar = avatar,
            membershipStatus = "active",
            serverRole = "member",
            serverId = ServerId("server-1"),
        )

    private fun sampleAgent(
        id: String = "agent-1",
        displayName: String = "Lagoon",
        handle: String = "lagoon",
        avatar: AvatarReference? = AvatarReference.Url(agentAvatarUrl),
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = displayName,
            handle = handle,
            kind = MemberKind.Agent,
            avatar = avatar,
            serverRole = "member",
            serverId = ServerId("server-1"),
        )

    @Composable
    private fun ProfileTestHost(
        saver: RaftProfileAvatarSaver? = null,
        content: @Composable () -> Unit,
    ) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalRaftProfileAvatarSaver provides saver,
        ) {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize()) {
                    content()
                }
            }
        }
    }

    @Test
    fun resolveCandidatesPolicyAllowsCustomImageUrlsAndRejectsFallbacks() {
        assertEquals(
            listOf(
                humanAvatarUrl,
                "https://api.raft.build/api/avatars/users/0123456789abcdef0123456789abcdef.webp",
            ),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Human,
                avatarWireValue = humanAvatarUrl,
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            listOf("https://api.raft.build/api/avatars/users/0123456789abcdef.webp"),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Human,
                avatarWireValue = "/api/avatars/users/0123456789abcdef.webp",
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            emptyList(),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Human,
                avatarWireValue = null,
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        for (
            retiredWire in listOf(
                "pixel-human:v1:yellow.2.short.ink.wink.cap.none",
                "pixel-human:v1:sky.3.bun.brown.calm.none.none/auto",
                "pixel-human:v2:future.recipe",
            )
        ) {
            for (kind in RaftAvatarKind.entries) {
                assertEquals(
                    emptyList(),
                    resolveProfileAvatarImageCandidates(
                        kind = kind,
                        avatarWireValue = retiredWire,
                        apiBaseUrl = "https://api.raft.build/api",
                    ),
                    "kind=$kind wire=$retiredWire",
                )
            }
        }
        assertEquals(
            emptyList(),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Human,
                avatarWireValue = "gravatar:abc123",
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            listOf(
                agentAvatarUrl,
                "https://api.raft.build/api/avatars/agents/fedcba9876543210fedcba9876543210.webp",
            ),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = agentAvatarUrl,
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            emptyList(),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = "pixel:robot",
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            emptyList(),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = "pixel:ottie",
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )
        assertEquals(
            emptyList(),
            resolveProfileAvatarImageCandidates(
                kind = RaftAvatarKind.Agent,
                avatarWireValue = null,
                apiBaseUrl = "https://api.raft.build/api",
            ),
        )

        val idA = profileAvatarLightboxAttachmentId("user-1", humanAvatarUrl)
        val idB =
            profileAvatarLightboxAttachmentId(
                "user-1",
                "https://cdn.raft.build/avatars/users/ffffffffffffffffffffffffffffffff.webp",
            )
        assertNotEquals(idA, idB, "changing avatar URL must produce a distinct Coil cache key")
        assertEquals("image/png", profileAvatarMimeType("https://cdn.raft.build/apps/logo.png?v=2"))
        assertEquals("image/webp", profileAvatarMimeType(humanAvatarUrl))
        assertEquals("alice-chen-avatar.webp", profileAvatarDownloadFileName("Alice Chen", humanAvatarUrl))
        assertEquals("avatar.png", profileAvatarDownloadFileName("   ", "https://cdn.raft.build/apps/logo.png"))

        val request = profileAvatarImageLightboxRequest("user-2", "Alice Chen", humanAvatarUrl)
        assertEquals(1, request.items.size)
        assertEquals("Alice Chen", request.items.single().senderName)
        assertEquals(humanAvatarUrl, request.items.single().inlinePlaceholderUrl)
    }

    @Test
    fun humanProfileCustomAvatarOpensLightboxWithoutChangeButtonForOtherViewers() =
        runRobolectricComposeUiTest {
            val savedUrls = mutableListOf<String>()
            val member = sampleHuman()

            setContent {
                ProfileTestHost(saver = RaftProfileAvatarSaver { url, _, _, _ -> savedUrls += url }) {
                    MembersHumanDetailSections(
                        member = member,
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        currentUserId = "user-viewer",
                        currentServerId = "server-1",
                    )
                }
            }
            waitForIdle()

            onNodeWithTag(ProfileAvatarViewTriggerTag).assertIsDisplayed()
            onNodeWithContentDescription("View avatar").assertIsDisplayed().performClick()
            waitForIdle()

            val expectedPageId = profileAvatarLightboxAttachmentId(member.id.value, humanAvatarUrl)
            onNodeWithTag(RaftImageLightboxTag).assertIsDisplayed()
            onNodeWithTag(raftImageLightboxPageTag(expectedPageId)).assertExists()
            onNodeWithTag(RaftImageLightboxSenderTag).assertTextEquals("Alice Chen")
            assertEquals(0, onAllNodesWithTag(ProfileAvatarLightboxChangeButtonTag).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Change").fetchSemanticsNodes().size)

            onNodeWithContentDescription("Save to Photos").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(listOf(humanAvatarUrl), savedUrls)

            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
        }

    @Test
    fun humanProfileWithoutCustomAvatarHasNoViewTrigger() =
        runRobolectricComposeUiTest {
            setContent {
                ProfileTestHost {
                    MembersHumanDetailSections(
                        member = sampleHuman(avatar = null),
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        currentUserId = "user-viewer",
                        currentServerId = "server-1",
                    )
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithContentDescription("View avatar").fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
        }

    @Test
    fun nonManagerAgentProfileCustomAvatarOpensLightboxWithoutChangeButton() =
        runRobolectricComposeUiTest {
            val agentWithPhoto = sampleAgent()
            setContent {
                ProfileTestHost {
                    MembersAgentProfileHeader(
                        member = agentWithPhoto,
                        summary = null,
                        canEdit = false,
                        agentStatusObservedState = null,
                        agentStatusIndicatorState = null,
                        onChangeAvatar = {},
                    )
                }
            }
            waitForIdle()

            onNodeWithTag(ProfileAvatarViewTriggerTag).assertIsDisplayed()
            onNodeWithContentDescription("View avatar").performClick()
            waitForIdle()

            val expectedPageId = profileAvatarLightboxAttachmentId(agentWithPhoto.id.value, agentAvatarUrl)
            onNodeWithTag(RaftImageLightboxTag).assertIsDisplayed()
            onNodeWithTag(raftImageLightboxPageTag(expectedPageId)).assertExists()
            onNodeWithTag(RaftImageLightboxSenderTag).assertTextEquals("Lagoon")
            assertEquals(0, onAllNodesWithTag(ProfileAvatarLightboxChangeButtonTag).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText("Change").fetchSemanticsNodes().size)

            onNodeWithContentDescription("Close").performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
        }

    @Test
    fun nonManagerAgentProfileWithDefaultPixelPresetHasNoViewTrigger() =
        runRobolectricComposeUiTest {
            setContent {
                ProfileTestHost {
                    MembersAgentProfileHeader(
                        member = sampleAgent(avatar = AvatarReference.Pixel("robot")),
                        summary = null,
                        canEdit = false,
                        agentStatusObservedState = null,
                        agentStatusIndicatorState = null,
                        onChangeAvatar = {},
                    )
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithContentDescription("View avatar").fetchSemanticsNodes().size)
        }

    @Test
    fun managerAgentProfileWithCustomAvatarOpensViewerFirstWithChangeButton() =
        runRobolectricComposeUiTest {
            var changeAvatarClicks = 0
            val agent = sampleAgent()

            setContent {
                ProfileTestHost {
                    MembersAgentProfileHeader(
                        member = agent,
                        summary = null,
                        canEdit = true,
                        agentStatusObservedState = null,
                        agentStatusIndicatorState = null,
                        onChangeAvatar = { changeAvatarClicks += 1 },
                    )
                }
            }
            waitForIdle()

            // Manager tapping a custom avatar opens the full-screen viewer first (`view_then_edit`).
            onNodeWithTag(ProfileAvatarViewTriggerTag).assertIsDisplayed().performClick()
            waitForIdle()

            onNodeWithTag(RaftImageLightboxTag).assertIsDisplayed()
            onNodeWithTag(RaftImageLightboxSenderTag).assertTextEquals("Lagoon")
            assertEquals(0, changeAvatarClicks)

            // "Change" button inside the viewer closes the viewer and triggers the avatar picker.
            onNodeWithTag(ProfileAvatarLightboxChangeButtonTag).assertIsDisplayed().assertTextEquals("Change").performClick()
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
            assertEquals(1, changeAvatarClicks)
        }

    @Test
    fun managerAgentProfileWithoutCustomAvatarOpensEditorDirectly() =
        runRobolectricComposeUiTest {
            var changeAvatarClicks = 0

            setContent {
                ProfileTestHost {
                    MembersAgentProfileHeader(
                        member = sampleAgent(avatar = AvatarReference.Pixel("robot")),
                        summary = null,
                        canEdit = true,
                        agentStatusObservedState = null,
                        agentStatusIndicatorState = null,
                        onChangeAvatar = { changeAvatarClicks += 1 },
                    )
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
            onNodeWithContentDescription("Change avatar").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(1, changeAvatarClicks)
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
        }

    @Test
    fun selfHumanProfileWithCustomAvatarOpensViewerFirstWithChangeButton() =
        runRobolectricComposeUiTest {
            var uploadCalls = 0
            val selfMember = sampleHuman(id = "user-self", displayName = "Self User", handle = "self")

            setContent {
                ProfileTestHost {
                    MembersHumanDetailSections(
                        member = selfMember,
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        currentUserId = "user-self",
                        currentServerId = "server-1",
                        onUploadOwnAvatar = {
                            uploadCalls += 1
                            DataResult.Empty(EmptyReason.NoSettingsAvailable)
                        },
                    )
                }
            }
            waitForIdle()

            // Tapping own custom avatar opens the viewer first with "Change" in the top bar.
            onNodeWithTag(ProfileAvatarViewTriggerTag).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(RaftImageLightboxTag).assertIsDisplayed()
            onNodeWithTag(RaftImageLightboxSenderTag).assertTextEquals("Self User")
            assertEquals(0, uploadCalls)

            // Tapping "Change" closes the viewer and launches the upload flow.
            onNodeWithTag(ProfileAvatarLightboxChangeButtonTag).assertIsDisplayed().assertTextEquals("Change").performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
            assertEquals(1, uploadCalls)
        }

    @Test
    fun settingsAccountAvatarWithCustomPhotoOpensViewerFirstAndChangeTriggersUpload() =
        runRobolectricComposeUiTest {
            var uploadTriggered = false
            val payload =
                RaftSettingsAccountPayload(
                    instanceId = "test-account-avatar",
                    profile =
                        RaftSettingsAccountProfile(
                            displayName = "Alice Chen",
                            handle = "alice",
                            email = "alice@example.com",
                            avatarLabel = "AC",
                            avatarUrl = humanAvatarUrl,
                            verified = true,
                        ),
                )

            setContent {
                ProfileTestHost {
                    SettingsAccountContent(
                        payload = payload,
                        applyTopSafeArea = false,
                        onEvent = { action, _ ->
                            if (action == "uploadAvatar") uploadTriggered = true
                        },
                    )
                }
            }
            waitForIdle()

            onNodeWithTag(ProfileAvatarViewTriggerTag).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(RaftImageLightboxTag).assertIsDisplayed()
            onNodeWithTag(RaftImageLightboxSenderTag).assertTextEquals("Alice Chen")

            onNodeWithTag(ProfileAvatarLightboxChangeButtonTag).assertIsDisplayed().assertTextEquals("Change").performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
            assertTrue(uploadTriggered)
        }

    @Test
    fun settingsAccountAvatarWithoutCustomPhotoTriggersUploadDirectly() =
        runRobolectricComposeUiTest {
            var uploadTriggered = false
            val payload =
                RaftSettingsAccountPayload(
                    instanceId = "test-account-no-avatar",
                    profile =
                        RaftSettingsAccountProfile(
                            displayName = "Bob",
                            handle = "bob",
                            email = "bob@example.com",
                            avatarLabel = "BO",
                            avatarUrl = null,
                            verified = true,
                        ),
                )

            setContent {
                ProfileTestHost {
                    SettingsAccountContent(
                        payload = payload,
                        applyTopSafeArea = false,
                        onEvent = { action, _ ->
                            if (action == "uploadAvatar") uploadTriggered = true
                        },
                    )
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
            onNodeWithContentDescription("Change avatar").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
            assertTrue(uploadTriggered)
        }

    @Test
    fun selfHumanProfileWithoutCustomAvatarTriggersUploadDirectly() =
        runRobolectricComposeUiTest {
            var uploadCalls = 0
            val selfMember = sampleHuman(id = "user-self", displayName = "Self User", handle = "self", avatar = null)

            setContent {
                ProfileTestHost {
                    MembersHumanDetailSections(
                        member = selfMember,
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        currentUserId = "user-self",
                        currentServerId = "server-1",
                        onUploadOwnAvatar = {
                            uploadCalls += 1
                            DataResult.Empty(EmptyReason.NoSettingsAvailable)
                        },
                    )
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
            onNodeWithContentDescription("Change avatar").assertIsDisplayed().performClick()
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(RaftImageLightboxTag).fetchSemanticsNodes().size)
            assertEquals(1, uploadCalls)
        }

    @Test
    fun inactiveOrRemoteSelfHumanProfileCannotUploadAvatar() =
        runRobolectricComposeUiTest {
            var uploadCalls = 0
            val inactiveSelf =
                sampleHuman(id = "user-self", displayName = "Self Inactive", handle = "self", avatar = null)
                    .copy(membershipStatus = null)
            val remoteSelf =
                sampleHuman(id = "user-self", displayName = "Self Remote", handle = "self", avatar = null)

            setContent {
                ProfileTestHost {
                    Column {
                        MembersHumanDetailSections(
                            member = inactiveSelf,
                            timeContext = RaftTimeContext(localOffsetMinutes = 0),
                            currentUserId = "user-self",
                            currentServerId = "server-1",
                            onUploadOwnAvatar = {
                                uploadCalls += 1
                                DataResult.Empty(EmptyReason.NoSettingsAvailable)
                            },
                        )
                        MembersHumanDetailSections(
                            member = remoteSelf,
                            timeContext = RaftTimeContext(localOffsetMinutes = 0),
                            accessMode = MemberDetailAccessMode.RemoteProfileOnly,
                            currentUserId = "user-self",
                            currentServerId = "server-1",
                            onUploadOwnAvatar = {
                                uploadCalls += 1
                                DataResult.Empty(EmptyReason.NoSettingsAvailable)
                            },
                        )
                    }
                }
            }
            waitForIdle()

            assertEquals(0, onAllNodesWithContentDescription("Change avatar").fetchSemanticsNodes().size)
            assertEquals(0, uploadCalls)
        }

    @Test
    fun retiredPixelHumanAvatarUrlFallsBackCleanlyWithoutCrashing() =
        runRobolectricComposeUiTest {
            val retiredWire = "pixel-human:v1:yellow.2.short.ink.wink.cap.none"
            val retiredAutoWire = "pixel-human:v1:sky.3.bun.brown.calm.none.none/auto"
            val retiredFutureWire = "pixel-human:v2:future.recipe"
            val member = sampleHuman(avatar = AvatarReference.fromWireValue(retiredWire))

            setContent {
                ProfileTestHost {
                    Column {
                        Box(Modifier.size(48.dp).testTag("labeled-retired")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Labeled,
                                avatarWireValue = retiredWire,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("labeled-null")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Labeled,
                                avatarWireValue = null,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("human-retired")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Human,
                                avatarWireValue = retiredWire,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("human-retired-auto")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Human,
                                avatarWireValue = retiredAutoWire,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("human-retired-future")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Human,
                                avatarWireValue = retiredFutureWire,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("human-null")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Human,
                                avatarWireValue = null,
                                label = "Alice Chen",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("agent-retired-human")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Agent,
                                avatarWireValue = retiredWire,
                                label = "Lagoon",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("agent-robot")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Agent,
                                avatarWireValue = "pixel:robot",
                                label = "Lagoon",
                                avatarSize = 48.dp,
                            )
                        }
                        Box(Modifier.size(48.dp).testTag("agent-cat")) {
                            RaftAppAvatar(
                                kind = RaftAvatarKind.Agent,
                                avatarWireValue = "pixel:cat",
                                label = "Lagoon",
                                avatarSize = 48.dp,
                            )
                        }
                        MembersHumanDetailSections(
                            member = member,
                            timeContext = RaftTimeContext(localOffsetMinutes = 0),
                            currentUserId = "user-viewer",
                            currentServerId = "server-1",
                        )
                    }
                }
            }
            waitForIdle()

            // Labeled fallback renders the exact same initials bitmap as avatarWireValue = null.
            val labeledRetired = onNodeWithTag("labeled-retired").captureToImage().asAndroidBitmap()
            val labeledNull = onNodeWithTag("labeled-null").captureToImage().asAndroidBitmap()
            assertTrue(labeledRetired.sameAs(labeledNull), "Labeled pixel-human: must draw the exact initials fallback")

            // Human fallback renders the exact same placeholder bitmap as avatarWireValue = null.
            val humanNull = onNodeWithTag("human-null").captureToImage().asAndroidBitmap()
            for (tag in listOf("human-retired", "human-retired-auto", "human-retired-future")) {
                val rendered = onNodeWithTag(tag).captureToImage().asAndroidBitmap()
                assertTrue(rendered.sameAs(humanNull), "$tag must draw the exact Human placeholder fallback")
            }

            // Agent fallback draws the default pixel robot for retired pixel-human:, while pixel:cat stays intact.
            val agentRetired = onNodeWithTag("agent-retired-human").captureToImage().asAndroidBitmap()
            val agentRobot = onNodeWithTag("agent-robot").captureToImage().asAndroidBitmap()
            val agentCat = onNodeWithTag("agent-cat").captureToImage().asAndroidBitmap()
            assertTrue(agentRetired.sameAs(agentRobot), "Agent pixel-human: must fall back to the default pixel robot")
            assertFalse(agentCat.sameAs(agentRobot), "Agent pixel:cat must still render its distinct pixel art")

            onNodeWithText("Alice Chen").assertIsDisplayed()
            assertEquals(0, onAllNodesWithTag(ProfileAvatarViewTriggerTag).fetchSemanticsNodes().size)
        }
}
