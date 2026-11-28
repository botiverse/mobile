package build.raft.app

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.EmptyReason
import build.raft.app.data.JointChannelRole
import build.raft.app.data.PROFILE_AVATAR_TOO_LARGE_CODE
import build.raft.app.data.SERVER_ACTION_AVATAR_UPLOAD
import build.raft.app.data.ScreenError
import build.raft.app.data.ServerJointConnection
import build.raft.app.data.ServerJointConnectionPeer
import build.raft.app.data.SettingsServerProfileSnapshot
import build.raft.app.data.SettingsServerSnapshot
import build.raft.app.data.SharedOrphanedJointChannelsIntent
import build.raft.app.data.SharedOrphanedJointChannelsState
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.settings.RaftSharedSettingsPayload
import build.raft.app.settings.SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG
import build.raft.app.settings.SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmButtonTag
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmDialogTag
import build.raft.app.settings.SettingsOrphanedJointChannelsErrorTag
import build.raft.app.settings.SettingsOrphanedJointChannelsSection
import build.raft.app.settings.SettingsOrphanedJointChannelsSectionTag
import build.raft.app.settings.SettingsOrphanedJointChannelsUi
import build.raft.app.settings.SharedSettingsServerContent
import build.raft.app.settings.settingsOrphanedJointChannelDisconnectTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1100dp")
class SettingsServerParityUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private fun serverSnapshot(canSave: Boolean) =
        SettingsServerSnapshot(
            profile =
                SettingsServerProfileSnapshot(
                    name = "Acme",
                    slug = "acme",
                    hideHumansFromMembers = false,
                    canSave = canSave,
                    serverId = "srv-1",
                    avatarUrl = null,
                ),
            sections = emptyList(),
        )

    private fun emptyPayload() =
        RaftSharedSettingsPayload(
            heroLabel = "Acme",
            sections = emptyList(),
        )

    @Test
    fun serverAvatarIsClickableForAdminAndShowsTooLargeErrorButNotOnCancel() = runRobolectricComposeUiTest {
        val actions = mutableListOf<String>()
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = true),
                    serverRole = "admin",
                    actionState =
                        SharedSettingsActionState(
                            action = SERVER_ACTION_AVATAR_UPLOAD,
                            inProgress = false,
                            errorCode = PROFILE_AVATAR_TOO_LARGE_CODE,
                            screenError =
                                ScreenError(
                                    code = PROFILE_AVATAR_TOO_LARGE_CODE,
                                    retryable = false,
                                    serverCode = PROFILE_AVATAR_TOO_LARGE_CODE,
                                ),
                        ),
                    onAction = { action, _ -> actions += action },
                )
            }
        }
        onNodeWithTag(SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG).assertIsDisplayed()
        onNodeWithText("Avatar image must be 5 MB or smaller").assertIsDisplayed()
        runOnIdle { assertEquals(listOf(SERVER_ACTION_AVATAR_UPLOAD), actions) }
    }

    @Test
    fun serverAvatarIsReadOnlyForMemberAndCancelShowsNoError() = runRobolectricComposeUiTest {
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = false),
                    serverRole = "member",
                    actionState =
                        SharedSettingsActionState(
                            action = SERVER_ACTION_AVATAR_UPLOAD,
                            inProgress = false,
                            errorCode = EmptyReason.NoSettingsAvailable.name,
                            emptyReason = EmptyReason.NoSettingsAvailable,
                        ),
                    onAction = { _, _ -> },
                )
            }
        }
        onAllNodesWithTag(SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG).assertCountEquals(0)
    }

    @Test
    fun orphanedJointChannelsRendersCountMetadataAndConfirmDialog() = runRobolectricComposeUiTest {
        val intents = mutableListOf<SharedOrphanedJointChannelsIntent>()
        val state =
            SharedOrphanedJointChannelsState(
                serverId = "srv-1",
                orphaned =
                    listOf(
                        ServerJointConnection(
                            channelId = "ch-1",
                            name = "partner-sync",
                            role = JointChannelRole.Participant,
                            memberCount = 0,
                            isMember = false,
                            archived = false,
                            servers =
                                listOf(
                                    ServerJointConnectionPeer("srv-host", "Beta", JointChannelRole.Host),
                                    ServerJointConnectionPeer("srv-2", "Gamma", JointChannelRole.Participant),
                                    ServerJointConnectionPeer("srv-1", "Acme", JointChannelRole.Participant),
                                ),
                        ),
                        ServerJointConnection(
                            channelId = "ch-2",
                            name = "solo-link",
                            role = JointChannelRole.Participant,
                            memberCount = 0,
                            isMember = false,
                            archived = false,
                            servers = listOf(ServerJointConnectionPeer("srv-1", "Acme", JointChannelRole.Participant)),
                        ),
                    ),
                confirmingChannelId = "ch-1",
                disconnectFailedGeneric = true,
            )
        setContent {
            MigrationFixtureHost {
                SettingsOrphanedJointChannelsSection(
                    SettingsOrphanedJointChannelsUi(
                        state = state,
                        serverName = "Acme",
                        canFederate = true,
                        dispatch = { intents += it },
                    )
                )
            }
        }
        onNodeWithTag(SettingsOrphanedJointChannelsSectionTag).assertIsDisplayed()
        onNodeWithText("Orphaned joint channels").assertIsDisplayed()
        onNodeWithText("2").assertIsDisplayed()
        onNodeWithText("#partner-sync").assertIsDisplayed()
        onNodeWithText("Connected with Beta and Gamma · Nobody from this server is in it").assertIsDisplayed()
        onNodeWithText("#solo-link").assertIsDisplayed()
        onNodeWithText("Nobody from this server is in it").assertIsDisplayed()
        onNodeWithTag(SettingsOrphanedJointChannelsErrorTag).assertIsDisplayed()
        onNodeWithTag(SettingsOrphanedJointChannelsConfirmDialogTag).assertIsDisplayed()
        onNodeWithTag(SettingsOrphanedJointChannelsConfirmButtonTag).performClick()
        runOnIdle {
            assertEquals(
                listOf<SharedOrphanedJointChannelsIntent>(SharedOrphanedJointChannelsIntent.ConfirmDisconnect),
                intents,
            )
        }
    }

    @Test
    fun orphanedJointChannelsHiddenForNonAdmin() = runRobolectricComposeUiTest {
        val connection =
            ServerJointConnection(
                channelId = "ch-1",
                name = "partner-sync",
                role = JointChannelRole.Participant,
                memberCount = 0,
                isMember = false,
                archived = false,
                servers = listOf(ServerJointConnectionPeer("srv-host", "Beta", JointChannelRole.Host)),
            )
        setContent {
            MigrationFixtureHost {
                SettingsOrphanedJointChannelsSection(
                    SettingsOrphanedJointChannelsUi(
                        state = SharedOrphanedJointChannelsState(serverId = "srv-1", orphaned = listOf(connection)),
                        serverName = "Acme",
                        canFederate = false,
                        dispatch = {},
                    )
                )
            }
        }
        onAllNodesWithTag(SettingsOrphanedJointChannelsSectionTag).assertCountEquals(0)
        onAllNodesWithTag(settingsOrphanedJointChannelDisconnectTag("ch-1")).assertCountEquals(0)
    }

    @Test
    fun orphanedJointChannelsDisconnectButtonOpensConfirm() = runRobolectricComposeUiTest {
        val intents = mutableListOf<SharedOrphanedJointChannelsIntent>()
        val connection =
            ServerJointConnection(
                channelId = "ch-1",
                name = "partner-sync",
                role = JointChannelRole.Participant,
                memberCount = 0,
                isMember = false,
                archived = false,
                servers = listOf(ServerJointConnectionPeer("srv-host", "Beta", JointChannelRole.Host)),
            )
        setContent {
            MigrationFixtureHost {
                SettingsOrphanedJointChannelsSection(
                    SettingsOrphanedJointChannelsUi(
                        state = SharedOrphanedJointChannelsState(serverId = "srv-1", orphaned = listOf(connection)),
                        serverName = "Acme",
                        canFederate = true,
                        dispatch = { intents += it },
                    )
                )
            }
        }
        onNodeWithTag(settingsOrphanedJointChannelDisconnectTag("ch-1")).assertIsDisplayed().performClick()
        runOnIdle {
            assertEquals(
                listOf<SharedOrphanedJointChannelsIntent>(SharedOrphanedJointChannelsIntent.OpenConfirm("ch-1")),
                intents,
            )
        }
    }
}
