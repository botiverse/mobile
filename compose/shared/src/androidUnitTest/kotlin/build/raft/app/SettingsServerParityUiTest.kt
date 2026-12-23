package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import build.raft.app.data.AppLocale
import build.raft.app.data.EmptyReason
import build.raft.app.data.JointChannelRole
import build.raft.app.data.PROFILE_AVATAR_TOO_LARGE_CODE
import build.raft.app.data.SERVER_ACTION_AVATAR_UPLOAD
import build.raft.app.data.ScreenError
import build.raft.app.data.ServerJointConnection
import build.raft.app.data.ServerJointConnectionPeer
import build.raft.app.data.SettingsBillingPrepaidSnapshot
import build.raft.app.data.SettingsBillingSubscriptionSnapshot
import build.raft.app.data.SettingsServerProfileSnapshot
import build.raft.app.data.SettingsServerSnapshot
import build.raft.app.data.SharedOrphanedJointChannelsIntent
import build.raft.app.data.SharedOrphanedJointChannelsState
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.settings.RaftSharedSettingsPayload
import build.raft.app.settings.SETTINGS_SERVER_DELETE_OPEN_TAG
import build.raft.app.settings.SETTINGS_SERVER_DELETE_PAID_HINT_TAG
import build.raft.app.settings.SETTINGS_SERVER_PROFILE_AVATAR_ERROR_TAG
import build.raft.app.settings.SETTINGS_SERVER_PROFILE_AVATAR_UPLOAD_TAG
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmButtonTag
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmDialogTag
import build.raft.app.settings.SettingsOrphanedJointChannelsErrorTag
import build.raft.app.settings.SettingsOrphanedJointChannelsSection
import build.raft.app.settings.SettingsOrphanedJointChannelsSectionTag
import build.raft.app.settings.SettingsOrphanedJointChannelsUi
import build.raft.app.settings.SettingsServerDeleteBillingBinding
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

    @Test
    fun deleteServerDialogLoadsBillingOncePerOpenAndShowsActiveSubscriptionHint() = runRobolectricComposeUiTest {
        val loadedServers = mutableListOf<String>()
        var currentServerId by mutableStateOf("srv-1")
        var currentRole by mutableStateOf("owner")
        var currentSummary by mutableStateOf<SettingsBillingSubscriptionSnapshot?>(
            SettingsBillingSubscriptionSnapshot(
                status = "active",
                source = "subscription",
                effectivePlan = "pro",
            )
        )
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = true),
                    serverRole = currentRole,
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    actionState = null,
                    deleteBilling =
                        SettingsServerDeleteBillingBinding(
                            serverId = currentServerId,
                            loadSummary = { serverId ->
                                loadedServers += serverId
                                currentSummary
                            },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }
        runOnIdle { assertEquals(emptyList(), loadedServers, "billing is fetched only when Delete Server opens") }
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        runOnIdle { assertEquals(listOf("srv-1"), loadedServers) }
        onNodeWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("The server's Pro subscription is canceled at once.", useUnmergedTree = true).assertIsDisplayed()

        // Typing into the slug confirmation field must not re-fetch billing.
        onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("acme")
        waitForIdle()
        runOnIdle { assertEquals(listOf("srv-1"), loadedServers) }

        // Switching servers closes the modal, clears the paid hint, and does not fetch for a non-owner on the new server.
        currentSummary = SettingsBillingSubscriptionSnapshot(status = null, source = "server", effectivePlan = "free")
        currentRole = "member"
        currentServerId = "srv-2"
        waitForIdle()
        onAllNodesWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertCountEquals(0)
        runOnIdle { assertEquals(listOf("srv-1"), loadedServers, "switching to a non-owner server must not fetch billing") }
    }

    @Test
    fun deleteServerDialogShowsPrepaidNotRefundedHint() = runRobolectricComposeUiTest {
        val loadedServers = mutableListOf<String>()
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = true),
                    serverRole = "owner",
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    actionState = null,
                    deleteBilling =
                        SettingsServerDeleteBillingBinding(
                            serverId = "srv-prepaid",
                            loadSummary = { serverId ->
                                loadedServers += serverId
                                SettingsBillingSubscriptionSnapshot(
                                    status = null,
                                    source = "prepaid",
                                    effectivePlan = "pro",
                                    prepaid =
                                        SettingsBillingPrepaidSnapshot(
                                            endsAt = "2027-01-31T00:00:00.000Z",
                                            graceEndsAt = "2027-02-07T00:00:00.000Z",
                                            inGrace = false,
                                            seatQuantity = 2,
                                        ),
                                )
                            },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        runOnIdle { assertEquals(listOf("srv-prepaid"), loadedServers) }
        onNodeWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(
            "The server's prepaid Pro time ends at once. Paid time you haven't used is not refunded.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test
    fun deleteServerDialogOmitsPaidHintForFreeAndPrepaidGrace() = runRobolectricComposeUiTest {
        val loadedServers = mutableListOf<String>()
        var currentServerId by mutableStateOf("srv-free")
        var currentSummary by mutableStateOf(
            SettingsBillingSubscriptionSnapshot(
                status = null,
                source = "server",
                effectivePlan = "free",
            )
        )
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = true),
                    serverRole = "owner",
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    actionState = null,
                    deleteBilling =
                        SettingsServerDeleteBillingBinding(
                            serverId = currentServerId,
                            loadSummary = { serverId ->
                                loadedServers += serverId
                                currentSummary
                            },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }
        // Free server: dialog opens, billing loads, no paid hint rendered.
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        runOnIdle { assertEquals(listOf("srv-free"), loadedServers) }
        onNodeWithText("This will permanently delete", substring = true, useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertCountEquals(0)

        // Prepaid in grace: switch server, re-open dialog, billing loads, still no paid hint rendered.
        currentSummary =
            SettingsBillingSubscriptionSnapshot(
                status = null,
                source = "prepaid",
                effectivePlan = "pro",
                prepaid =
                    SettingsBillingPrepaidSnapshot(
                        endsAt = "2027-01-31T00:00:00.000Z",
                        graceEndsAt = "2027-02-07T00:00:00.000Z",
                        inGrace = true,
                        seatQuantity = 2,
                    ),
            )
        currentServerId = "srv-grace"
        waitForIdle()
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        runOnIdle { assertEquals(listOf("srv-free", "srv-grace"), loadedServers) }
        onNodeWithText("This will permanently delete", substring = true, useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun deleteServerDialogSaysTheCardRefundOnlyWhileTheFlagIsOn() = runRobolectricComposeUiTest {
        val loadedServers = mutableListOf<String>()
        var refundEnabled by mutableStateOf(false)
        setDeleteDialogContent(
            serverId = { "srv-paid" },
            refundEnabled = { refundEnabled },
            summary = { SettingsBillingSubscriptionSnapshot(status = "active", source = "subscription", effectivePlan = "pro") },
            loadedServers = loadedServers,
        )
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithText(CARD_CANCELED_HINT, useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText(CARD_REFUND_HINT, useUnmergedTree = true).assertCountEquals(0)

        // The flag resolving while the dialog is open replaces the line, without reading billing again.
        refundEnabled = true
        waitForIdle()
        onNodeWithText(CARD_REFUND_HINT, useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithText(CARD_CANCELED_HINT, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertCountEquals(1)
        runOnIdle { assertEquals(listOf("srv-paid"), loadedServers) }
    }

    @Test
    fun deleteServerDialogRefundFlagLeavesFreeAndPrepaidServersUnchanged() = runRobolectricComposeUiTest {
        var serverId by mutableStateOf("srv-free")
        var summary = SettingsBillingSubscriptionSnapshot(status = null, source = "server", effectivePlan = "free")
        setDeleteDialogContent(serverId = { serverId }, refundEnabled = { true }, summary = { summary })
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithText("This will permanently delete", substring = true, useUnmergedTree = true).assertIsDisplayed()
        onAllNodesWithTag(SETTINGS_SERVER_DELETE_PAID_HINT_TAG, useUnmergedTree = true).assertCountEquals(0)

        summary =
            SettingsBillingSubscriptionSnapshot(
                status = null,
                source = "prepaid",
                effectivePlan = "pro",
                prepaid =
                    SettingsBillingPrepaidSnapshot(
                        endsAt = "2027-01-31T00:00:00.000Z",
                        graceEndsAt = "2027-02-07T00:00:00.000Z",
                        inGrace = false,
                        seatQuantity = 2,
                    ),
            )
        serverId = "srv-prepaid"
        waitForIdle()
        onNodeWithTag(SETTINGS_SERVER_DELETE_OPEN_TAG, useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithText(
            "The server's prepaid Pro time ends at once. Paid time you haven't used is not refunded.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        onAllNodesWithText(CARD_REFUND_HINT, useUnmergedTree = true).assertCountEquals(0)
    }

    private fun ComposeUiTest.setDeleteDialogContent(
        serverId: () -> String,
        refundEnabled: () -> Boolean,
        summary: () -> SettingsBillingSubscriptionSnapshot,
        loadedServers: MutableList<String> = mutableListOf(),
    ) {
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = serverSnapshot(canSave = true),
                    serverRole = "owner",
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    actionState = null,
                    deleteBilling =
                        SettingsServerDeleteBillingBinding(
                            serverId = serverId(),
                            refundEnabled = refundEnabled(),
                            loadSummary = { id ->
                                loadedServers += id
                                summary()
                            },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }
    }

    private companion object {
        const val CARD_CANCELED_HINT = "The server's Pro subscription is canceled at once."
        const val CARD_REFUND_HINT =
            "The Pro subscription is canceled right away. We refund every full unused day from now to the card you paid with, in its currency."
    }
}
