package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AccountLoginSecurity
import build.raft.app.data.AccountPasskeySummary
import build.raft.app.data.AppLocale
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.LoginSecurityAssertionPurpose
import build.raft.app.data.LoginSecurityDialog
import build.raft.app.data.LoginSecurityPasskeyAssertionCeremony
import build.raft.app.data.LoginSecurityPasskeyNotice
import build.raft.app.data.LoginSecurityPasskeyRegistrationCeremony
import build.raft.app.data.LoginSecurityTotpScanMode
import build.raft.app.data.NetworkAccountLoginSecurityDataSource
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftNativePasskeyAssertion
import build.raft.app.data.RaftNativePasskeyAssertionResult
import build.raft.app.data.RaftNativePasskeyCreationRequest
import build.raft.app.data.RaftNativePasskeyRegistration
import build.raft.app.data.RaftNativePasskeyRegistrationResult
import build.raft.app.data.RaftNativePasskeyRequest
import build.raft.app.data.SecondFactorPasskeyCreationOptionsDto
import build.raft.app.data.SecondFactorPasskeyCreationRpDto
import build.raft.app.data.SecondFactorPasskeyCreationUserDto
import build.raft.app.data.SecondFactorPasskeyRequestOptionsDto
import build.raft.app.data.SharedAccountLoginSecurityIntent
import build.raft.app.data.SharedAccountLoginSecurityState
import build.raft.app.data.SharedAccountLoginSecurityStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SettingsAccountLoginSecurityGroup
import build.raft.app.settings.SettingsAccountLoginSecurityOverlays
import build.raft.app.settings.SettingsAccountLoginSecuritySection
import build.raft.app.settings.SettingsAccountLoginSecurityUi
import build.raft.app.settings.SettingsAccountPasskeysAddButtonTag
import build.raft.app.settings.SettingsAccountPasskeysLastFactorTag
import build.raft.app.settings.SettingsAccountTwoStepRegenerateButtonTag
import build.raft.app.settings.SettingsAccountTwoStepToggleButtonTag
import build.raft.app.settings.SettingsAccountTwoStepTotpActionTag
import build.raft.app.settings.SettingsLoginSecurityDeleteSignOutAllTag
import build.raft.app.settings.SettingsLoginSecuritySubmitTag
import build.raft.app.settings.SettingsLoginSecurityBackupCodesTag
import build.raft.app.settings.SettingsLoginSecurityCopyCodesTag
import build.raft.app.settings.SettingsLoginSecurityOpenAuthenticatorTag
import build.raft.app.settings.SettingsLoginSecurityTotpSecretTag
import build.raft.app.settings.settingsAccountPasskeyDeleteItemTag
import build.raft.app.settings.settingsAccountPasskeyMenuButtonTag
import build.raft.app.settings.settingsAccountPasskeyRenameItemTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real Compose UI tests for native Settings › Account › Passkeys and Two-step verification
 * sections and overlays (ceremonies, TOTP QR/secret/otpauth, backup codes copy, last-factor
 * delete guard, and browser fallback).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class SettingsAccountLoginSecurityUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val fixedClock =
        RaftTimeContext(
            localOffsetMinutes = 0,
            nowEpochMillis = Instant.parse("2026-11-29T12:00:00Z").toEpochMilliseconds(),
        )

    private val syncedPasskey =
        AccountPasskeySummary(
            id = "pk-1",
            name = "iCloud Keychain",
            createdAt = "2026-10-01T12:00:00.000Z",
            lastUsedAt = "2026-11-28T08:00:00.000Z",
            synced = true,
        )

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun rendersPasskeysListLowBackupCodesAndDispatchesIntents() = runRobolectricComposeUiTest {
        val intents = mutableListOf<SharedAccountLoginSecurityIntent>()
        val openedWeb = mutableListOf<SettingsAccountLoginSecuritySection>()
        val state =
            SharedAccountLoginSecurityState(
                security =
                    AccountLoginSecurity(
                        twoStepEnabled = true,
                        passkeyCount = 1,
                        totpConfigured = false,
                        backupCodesRemaining = 2,
                    ),
                passkeys = listOf(syncedPasskey),
                passkeysLoaded = true,
                passkeyNotice = LoginSecurityPasskeyNotice.Failed(serverMessage = "Origin rejected", offerBrowserFallback = true),
            )

        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAccountLoginSecurityGroup(
                        SettingsAccountLoginSecurityUi(
                            state = state,
                            dispatch = { intents += it },
                            onOpen = { openedWeb += it },
                            timeContext = fixedClock,
                        )
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("iCloud Keychain").assertIsDisplayed()
        onNodeWithText("Synced").assertDoesNotExist()
        onNodeWithTag(SettingsAccountPasskeysLastFactorTag).assertExists()
        onNodeWithText("Only 2 backup codes left. Regenerate them so you don't get locked out.").assertExists()
        onNodeWithText("Add in browser").performClick()
        assertEquals(listOf(SettingsAccountLoginSecuritySection.Passkeys), openedWeb)

        onNodeWithTag(SettingsAccountPasskeysAddButtonTag).performClick()
        onNodeWithTag(SettingsAccountTwoStepToggleButtonTag).performClick()
        onNodeWithTag(SettingsAccountTwoStepTotpActionTag).performClick()
        onNodeWithTag(SettingsAccountTwoStepRegenerateButtonTag).performClick()
        assertEquals(
            listOf<SharedAccountLoginSecurityIntent>(
                SharedAccountLoginSecurityIntent.AddPasskey,
                SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep,
                SharedAccountLoginSecurityIntent.StartSetupTotpWhileEnabled,
                SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes,
            ),
            intents,
        )

        // Opening the passkey overflow menu shows Rename enabled and Delete disabled on last factor.
        onNodeWithTag(settingsAccountPasskeyMenuButtonTag("pk-1")).performClick()
        waitForIdle()
        onNodeWithTag(settingsAccountPasskeyRenameItemTag("pk-1")).assertIsEnabled()
        onNodeWithTag(settingsAccountPasskeyDeleteItemTag("pk-1")).assertIsNotEnabled()
    }

    @Test
    fun overlaysRunNativeRegistrationAndAssertionCeremoniesOncePerId() = runRobolectricComposeUiTest {
        val intents = mutableListOf<SharedAccountLoginSecurityIntent>()
        val regRequests = mutableListOf<RaftNativePasskeyCreationRequest>()
        val assertRequests = mutableListOf<RaftNativePasskeyRequest>()

        val creationReq =
            RaftNativePasskeyCreationRequest(
                requestJson = """{"rp":{"id":"app.raft.build","name":"Raft"},"user":{"id":"dXNlcg","name":"a@b.c","displayName":"A"},"challenge":"Y2hhbA"}""",
                options =
                    SecondFactorPasskeyCreationOptionsDto(
                        challenge = "Y2hhbA",
                        rp = SecondFactorPasskeyCreationRpDto("app.raft.build", "Raft"),
                        user = SecondFactorPasskeyCreationUserDto("dXNlcg", "a@b.c", "A"),
                    ),
            )
        val assertionReq =
            RaftNativePasskeyRequest(
                requestJson = """{"challenge":"Y2hhbA","rpId":"app.raft.build"}""",
                options = SecondFactorPasskeyRequestOptionsDto(challenge = "Y2hhbA", rpId = "app.raft.build"),
            )

        val state =
            mutableStateOf(
                SharedAccountLoginSecurityState(
                    passkeyRegistrationCeremony = LoginSecurityPasskeyRegistrationCeremony(id = 4, request = creationReq, challenge = "Y2hhbA"),
                    passkeyAssertionCeremony =
                        LoginSecurityPasskeyAssertionCeremony(
                            id = 9,
                            request = assertionReq,
                            purpose = LoginSecurityAssertionPurpose.TurnOffTwoStep,
                        ),
                )
            )

        setContent {
            RaftDesignSystemTheme {
                SettingsAccountLoginSecurityOverlays(
                    ui = SettingsAccountLoginSecurityUi(state = state.value, dispatch = { intents += it }),
                    passkeyRegistration =
                        RaftNativePasskeyRegistration { req ->
                            regRequests += req
                            RaftNativePasskeyRegistrationResult.AlreadyExists
                        },
                    passkeyAssertion =
                        RaftNativePasskeyAssertion { req ->
                            assertRequests += req
                            RaftNativePasskeyAssertionResult.Cancelled
                        },
                )
            }
        }
        waitForIdle()

        assertEquals(listOf(creationReq), regRequests)
        assertEquals(listOf(assertionReq), assertRequests)
        assertEquals(
            setOf<SharedAccountLoginSecurityIntent>(
                SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished(4, RaftNativePasskeyRegistrationResult.AlreadyExists),
                SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(9, RaftNativePasskeyAssertionResult.Cancelled),
            ),
            intents.toSet(),
        )
    }

    @Test
    fun totpScanAndBackupCodesDialogsDisplaySecretOtpauthLinkAndCodes() = runRobolectricComposeUiTest {
        val openedOtpAuth = mutableListOf<String>()
        val state =
            mutableStateOf(
                SharedAccountLoginSecurityState(
                    dialog =
                        LoginSecurityDialog.TotpScan(
                            mode = LoginSecurityTotpScanMode.TurnOn,
                            secret = "JBSWY3DPEHPK3PXP",
                            otpauthUri = "otpauth://totp/Raft:artin@raft.build?secret=JBSWY3DPEHPK3PXP&issuer=Raft",
                        )
                )
            )
        setContent {
            RaftDesignSystemTheme {
                SettingsAccountLoginSecurityOverlays(
                    ui =
                        SettingsAccountLoginSecurityUi(
                            state = state.value,
                            onOpenOtpAuthUri = { openedOtpAuth += it },
                        ),
                    passkeyRegistration = RaftNativePasskeyRegistration { RaftNativePasskeyRegistrationResult.Unsupported },
                    passkeyAssertion = RaftNativePasskeyAssertion { RaftNativePasskeyAssertionResult.Unsupported },
                )
            }
        }
        waitForIdle()

        onNodeWithTag(SettingsLoginSecurityTotpSecretTag).assertExists()
        onNodeWithTag("two-step-totp-qr").assertExists()
        onNodeWithTag(SettingsLoginSecurityOpenAuthenticatorTag).performScrollTo().performClick()
        assertEquals(listOf("otpauth://totp/Raft:artin@raft.build?secret=JBSWY3DPEHPK3PXP&issuer=Raft"), openedOtpAuth)

        runOnIdle {
            state.value =
                SharedAccountLoginSecurityState(
                    dialog =
                        LoginSecurityDialog.BackupCodes(
                            codes = listOf("aaaaa-11111", "bbbbb-22222", "ccccc-33333", "ddddd-44444"),
                            justEnabled = true,
                        )
                )
        }
        waitForIdle()
        onNodeWithTag(SettingsLoginSecurityBackupCodesTag).assertExists()
        onNodeWithText("aaaaa-11111").assertExists()
        onNodeWithText("ddddd-44444").assertExists()
        onNodeWithTag(SettingsLoginSecurityCopyCodesTag).performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Copied").assertExists()
    }

    @Test
    fun deletePasskeyDialogTickBoxSendsSignOutAllInTheDeleteBody() = runRobolectricComposeUiTest {
        data class RecordedCall(val method: String, val path: String, val body: String?)
        val calls = mutableListOf<RecordedCall>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    if (method == "DELETE") {
                        calls += RecordedCall(method, path, bodyText)
                        return HomeNetworkResponse(code = 200, bodyText = """{"removed":true}""")
                    }
                    return HomeNetworkResponse(code = 404, bodyText = "{}")
                }
            }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val store =
                SharedAccountLoginSecurityStore(
                    NetworkAccountLoginSecurityDataSource(network),
                    scope,
                    nativePasskeyAssertionAvailable = false,
                    nativePasskeyRegistrationAvailable = false,
                    passkeyRpGroup = null,
                )
            store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(syncedPasskey))
            setContent {
                RaftDesignSystemTheme {
                    val state by store.state.collectAsState()
                    SettingsAccountLoginSecurityOverlays(
                        ui = SettingsAccountLoginSecurityUi(state = state, dispatch = store::dispatch),
                        passkeyRegistration = RaftNativePasskeyRegistration { RaftNativePasskeyRegistrationResult.Unsupported },
                        passkeyAssertion = RaftNativePasskeyAssertion { RaftNativePasskeyAssertionResult.Unsupported },
                    )
                }
            }
            waitForIdle()

            onNodeWithText(
                "You can't sign in or verify with this passkey after this. It stays in your password manager until you remove it there too. " +
                    "Other sign-ins that used this passkey are signed out. If you lost a device, tick the box to sign out all your other " +
                    "browsers and devices. Computers and the raft CLI stay connected."
            ).assertExists()
            onNodeWithText("Also sign out all other devices").assertExists()
            onNodeWithTag(SettingsLoginSecurityDeleteSignOutAllTag).assertIsOff().performClick()
            waitForIdle()
            onNodeWithTag(SettingsLoginSecurityDeleteSignOutAllTag).assertIsOn()
            onNodeWithTag(SettingsLoginSecuritySubmitTag).performClick()
            waitForIdle()

            assertEquals(listOf(RecordedCall("DELETE", "auth/second-factor/passkeys/pk-1", """{"signOutAll":true}""")), calls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun deletePasskeyDialogLeftUntickedSendsSignOutAllFalse() = runRobolectricComposeUiTest {
        val bodies = mutableListOf<String?>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    if (method == "DELETE") {
                        bodies += bodyText
                        return HomeNetworkResponse(code = 200, bodyText = """{"removed":true}""")
                    }
                    return HomeNetworkResponse(code = 404, bodyText = "{}")
                }
            }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val store =
                SharedAccountLoginSecurityStore(
                    NetworkAccountLoginSecurityDataSource(network),
                    scope,
                    nativePasskeyAssertionAvailable = false,
                    nativePasskeyRegistrationAvailable = false,
                    passkeyRpGroup = null,
                )
            store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(syncedPasskey))
            setContent {
                RaftDesignSystemTheme {
                    val state by store.state.collectAsState()
                    SettingsAccountLoginSecurityOverlays(
                        ui = SettingsAccountLoginSecurityUi(state = state, dispatch = store::dispatch),
                        passkeyRegistration = RaftNativePasskeyRegistration { RaftNativePasskeyRegistrationResult.Unsupported },
                        passkeyAssertion = RaftNativePasskeyAssertion { RaftNativePasskeyAssertionResult.Unsupported },
                    )
                }
            }
            waitForIdle()

            onNodeWithTag(SettingsLoginSecurityDeleteSignOutAllTag).assertIsOff()
            onNodeWithTag(SettingsLoginSecuritySubmitTag).performClick()
            waitForIdle()

            assertEquals(listOf<String?>("""{"signOutAll":false}"""), bodies)
        } finally {
            scope.cancel()
        }
    }
}
