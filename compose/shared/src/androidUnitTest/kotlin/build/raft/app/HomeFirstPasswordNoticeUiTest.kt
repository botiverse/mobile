package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.FIRST_PASSWORD_HOME_NOTIFICATION_ID
import build.raft.app.data.FirstPasswordNoticeDismissalStore
import build.raft.app.data.SecondFactorRecovery
import build.raft.app.data.SecondFactorRecoveryStatus
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.resources.StringDesc
import build.raft.app.settings.LocalSettingsSearchLocator
import build.raft.app.settings.ProvideSettingsSearchLocator
import build.raft.app.settings.SettingsSearchAnchorRequest
import build.raft.app.settings.SettingsSearchLocator
import build.raft.app.settings.putSettingsSearchAnchor
import build.raft.app.settings.rememberSettingsSearchListState
import build.raft.app.settings.settingsSearchAnchor
import build.raft.designsystem.text.RaftText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric UI tests for the Home Notification Center first-password security notice
 * (`botiverse/slock #19756`): wears the security shield on the Bell, offers both View and Dismiss
 * (unlike two-step verification reset which keeps Dismiss hidden), and persists dismissal.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h780dp-xxhdpi")
class HomeFirstPasswordNoticeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun englishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun firstPasswordNoticeShowsShieldViewAndDismissAndPersistsDismissal() =
        runRobolectricComposeUiTest {
            val prefs =
                object : SharedPreferenceStore {
                    private val values = mutableMapOf<String, String>()
                    override fun getString(key: String): String? = values[key]
                    override fun putString(key: String, value: String?) {
                        if (value == null) values.remove(key) else values[key] = value
                    }
                }
            val dismissalStore = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
            val setAt = "2026-12-22T10:22:09.000Z"
            val viewed = mutableListOf<String>()

            setContent {
                RaftDesignSystemTheme {
                    val notice =
                        rememberHomeFirstPasswordNotice(
                            accountId = "user-1",
                            firstPasswordSetAt = setAt,
                            dismissalStore = dismissalStore,
                        )
                    val items = listOfNotNull(notice.item)
                    Column {
                        HomeNotificationBellButton(notifications = items, open = true, onToggle = {}, size = 44.dp)
                        HomeNotificationPopover(
                            notifications = items,
                            onView = { viewed += it.id },
                            onDismiss = { item ->
                                if (item.dismissible && item.id == FIRST_PASSWORD_HOME_NOTIFICATION_ID) {
                                    notice.dismiss()
                                }
                            },
                        )
                    }
                }
            }

            onNode(hasTestTag(HOME_NOTIFICATION_SECURITY_MARKER_TAG), useUnmergedTree = true).assertExists()
            onNode(hasTestTag("home_notification_row_$FIRST_PASSWORD_HOME_NOTIFICATION_ID")).assertExists()
            onNode(hasText("A password was added")).assertExists()
            onNode(hasText("View")).assertExists()
            onNode(hasText("Dismiss")).assertExists()

            onNode(hasText("View")).performScrollTo().performClick()
            waitForIdle()
            assertEquals(listOf(FIRST_PASSWORD_HOME_NOTIFICATION_ID), viewed)

            onNode(hasText("Dismiss")).performScrollTo().performClick()
            waitForIdle()
            onNode(hasTestTag("home_notification_row_$FIRST_PASSWORD_HOME_NOTIFICATION_ID")).assertDoesNotExist()
            onNode(hasTestTag(HOME_NOTIFICATION_SECURITY_MARKER_TAG), useUnmergedTree = true).assertDoesNotExist()
            onNode(hasText("No notifications right now")).assertExists()

            // Fresh store reading the same preference store still sees it dismissed.
            assertTrue(FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs }).isDismissed("user-1", setAt))
        }

    @Test
    fun secondFactorRecoverySecurityNoticeStillOmitsDismissButton() =
        runRobolectricComposeUiTest {
            val recoveryItem =
                SecondFactorRecovery(
                    status = SecondFactorRecoveryStatus.Waiting,
                    requestedAt = "2026-11-01T00:10:00.000Z",
                    eligibleAt = "2026-11-04T00:10:00.000Z",
                    expiresAt = "2026-11-11T00:10:00.000Z",
                    setPasswordFirst = false,
                ).toHomeNotificationItem(
                    SecondFactorRecoveryNoticeCopy(
                        waitingTitle = "Reset requested",
                        waitingBody = "Waiting until Nov 4, 2026, 00:10.",
                        readyTitle = "Reset ready",
                        readyBody = "Ready until Nov 11, 2026, 00:10.",
                        setPassword = "Set a password first.",
                        cancel = "Cancel reset",
                    ),
                    cancelling = false,
                )

            setContent {
                RaftDesignSystemTheme {
                    Column {
                        HomeNotificationBellButton(notifications = listOf(recoveryItem), open = true, onToggle = {}, size = 44.dp)
                        HomeNotificationPopover(
                            notifications = listOf(recoveryItem),
                            onView = {},
                            onDismiss = {},
                        )
                    }
                }
            }

            onNode(hasTestTag(HOME_NOTIFICATION_SECURITY_MARKER_TAG), useUnmergedTree = true).assertExists()
            onNode(hasText("Reset requested")).assertExists()
            onNode(hasText("Cancel reset")).assertExists()
            onNode(hasText("Dismiss")).assertDoesNotExist()
        }

    @Test
    fun bothSecurityNoticesRenderInOrderWithSelectiveDismissAndReactToPasswordChange() =
        runRobolectricComposeUiTest {
            val prefs =
                object : SharedPreferenceStore {
                    private val values = mutableMapOf<String, String>()
                    override fun getString(key: String): String? = values[key]
                    override fun putString(key: String, value: String?) {
                        if (value == null) values.remove(key) else values[key] = value
                    }
                }
            val dismissalStore = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
            val setAt = "2026-12-22T10:22:09.000Z"
            val recoveryItem =
                SecondFactorRecovery(
                    status = SecondFactorRecoveryStatus.Waiting,
                    requestedAt = "2026-11-01T00:10:00.000Z",
                    eligibleAt = "2026-11-04T00:10:00.000Z",
                    expiresAt = "2026-11-11T00:10:00.000Z",
                    setPasswordFirst = false,
                ).toHomeNotificationItem(
                    SecondFactorRecoveryNoticeCopy(
                        waitingTitle = "Reset requested",
                        waitingBody = "Waiting until Nov 4, 2026, 00:10.",
                        readyTitle = "Reset ready",
                        readyBody = "Ready until Nov 11, 2026, 00:10.",
                        setPassword = "Set a password first.",
                        cancel = "Cancel reset",
                    ),
                    cancelling = false,
                )

            setContent {
                RaftDesignSystemTheme {
                    val firstPassword =
                        rememberHomeFirstPasswordNotice(
                            accountId = "user-1",
                            firstPasswordSetAt = setAt,
                            dismissalStore = dismissalStore,
                        )
                    val items = listOfNotNull(recoveryItem, firstPassword.item)
                    Column {
                        HomeNotificationBellButton(notifications = items, open = true, onToggle = {}, size = 44.dp)
                        HomeNotificationPopover(
                            notifications = items,
                            onView = {},
                            onDismiss = { item ->
                                if (item.dismissible && item.id == FIRST_PASSWORD_HOME_NOTIFICATION_ID) {
                                    firstPassword.dismiss()
                                }
                            },
                        )
                    }
                }
            }

            // Two-step reset appears first (smaller top bound) above first-password notice.
            val resetBounds = onNode(hasTestTag("home_notification_row_$SECOND_FACTOR_RECOVERY_HOME_NOTIFICATION_ID")).fetchSemanticsNode().boundsInRoot
            val firstPasswordBounds = onNode(hasTestTag("home_notification_row_$FIRST_PASSWORD_HOME_NOTIFICATION_ID")).fetchSemanticsNode().boundsInRoot
            assertTrue(resetBounds.top < firstPasswordBounds.top, "two-step reset must precede first-password notice")
            // Only the first-password row renders a Dismiss button; two-step reset does not.
            onAllNodes(hasText("Dismiss")).assertCountEquals(1)

            // Changing password clears first-password notice immediately while two-step reset stays.
            runOnIdle { dismissalStore.clearAfterPasswordChange("user-1", setAt) }
            waitForIdle()
            onNode(hasTestTag("home_notification_row_$FIRST_PASSWORD_HOME_NOTIFICATION_ID")).assertDoesNotExist()
            onNode(hasTestTag("home_notification_row_$SECOND_FACTOR_RECOVERY_HOME_NOTIFICATION_ID")).assertExists()
            onNode(hasTestTag(HOME_NOTIFICATION_SECURITY_MARKER_TAG), useUnmergedTree = true).assertExists()
            onAllNodes(hasText("Dismiss")).assertCountEquals(0)
        }

    @Test
    fun settingsSearchLocatorFindsAsyncSignedInDevicesInsertedAboveViewportAfterInitialScroll() =
        runRobolectricComposeUiTest {
            // Control frames manually so setContent does not drain past the 6s seek timeout before
            // the async Signed-in devices section arrives.
            mainClock.autoAdvance = false
            var signedInDevicesVisible by mutableStateOf(false)
            lateinit var listState: androidx.compose.foundation.lazy.LazyListState
            var locator: SettingsSearchLocator? = null
            val params = JSONObject().putSettingsSearchAnchor(SettingsSearchAnchorRequest(SETTINGS_ACCOUNT_SIGNED_IN_DEVICES_ANCHOR, 1L))

            setContent {
                RaftDesignSystemTheme {
                    ProvideSettingsSearchLocator(params) {
                        locator = LocalSettingsSearchLocator.current
                        listState = rememberSettingsSearchListState()
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            item(key = "profile") {
                                Box(Modifier.fillMaxWidth().height(500.dp)) { RaftText("Profile") }
                            }
                            if (signedInDevicesVisible) {
                                item(key = "signed-in-devices-section") {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(220.dp)
                                            .testTag("signed-in-devices-section")
                                            .settingsSearchAnchor(SETTINGS_ACCOUNT_SIGNED_IN_DEVICES_ANCHOR),
                                    ) {
                                        RaftText("Signed-in devices")
                                    }
                                }
                            }
                            item(key = "usage") {
                                Box(Modifier.fillMaxWidth().height(420.dp)) { RaftText("Usage") }
                            }
                            item(key = "session") {
                                Box(Modifier.fillMaxWidth().height(420.dp)) { RaftText("Session") }
                            }
                            item(key = "danger") {
                                Box(Modifier.fillMaxWidth().height(420.dp)) { RaftText("Danger") }
                            }
                        }
                    }
                }
            }

            // Step frames so the initial forward seek reaches the bottom while Signed-in devices is not yet loaded.
            repeat(15) {
                if (!listState.canScrollForward && listState.firstVisibleItemIndex > 0) return@repeat
                mainClock.advanceTimeByFrame()
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
            assertTrue(!listState.canScrollForward && listState.firstVisibleItemIndex > 0, "expected initial seek at bottom")
            assertTrue(locator?.settled == false, "seek should still be waiting before timeout")

            // Now Signed-in devices finishes loading and inserts above the current viewport.
            signedInDevicesVisible = true
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()

            // The seek must restart from top, compose Signed-in devices, bring it into view, and settle.
            repeat(30) {
                if (locator?.anchorComposed == true && locator?.settled == true) return@repeat
                mainClock.advanceTimeByFrame()
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
            assertTrue(locator?.anchorComposed == true, "expected async Signed-in devices anchor to be composed")
            assertTrue(locator?.settled == true, "expected locator to settle on Signed-in devices")
            onNode(hasTestTag("signed-in-devices-section")).assertIsDisplayed()
        }
}
