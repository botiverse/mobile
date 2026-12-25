package build.raft.app

import build.raft.app.data.AuthApiResult
import build.raft.app.data.AuthLoginResponse
import build.raft.app.data.AuthNetworkResponse
import build.raft.app.data.AuthRefreshResponse
import build.raft.app.data.FIRST_PASSWORD_HOME_NOTIFICATION_ID
import build.raft.app.data.FirstPasswordNoticeDismissalStore
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftAuthApi
import build.raft.app.data.RaftAuthApiClient
import build.raft.app.data.RaftAuthTransport
import build.raft.app.data.SecondFactorRecovery
import build.raft.app.data.SecondFactorRecoveryStatus
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.firstPasswordDismissalKey
import build.raft.app.settings.SettingsDestinationAccount
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * First-password security notice in the Home notification center (`botiverse/slock #19756`,
 * web `useFirstPasswordNotification`): `firstPasswordSetAt` from `/auth/me` and password login,
 * preserved across profile updates, security shield on bell, dismissible with persistence by
 * `first-password-set:<setAt>`, and View targeting Settings › Account › Signed-in devices.
 */
class HomeFirstPasswordNoticeTest {
    private val setAt = "2026-12-22T10:22:09.000Z"
    private val copy =
        FirstPasswordNoticeCopy(
            title = "A password was added",
            body = "Your account's first password was set on Dec 22, 2026, 10:22.",
            view = "View",
        )

    private class MapPreferenceStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun firstPasswordNoticeIsADismissibleSecurityAlertThatPutsTheShieldOnTheBell() {
        val item = assertNotNull(firstPasswordNoticeItem(setAt = setAt, dismissed = false, copy = copy))

        assertEquals(FIRST_PASSWORD_HOME_NOTIFICATION_ID, item.id)
        assertEquals("A password was added", item.title)
        assertEquals(copy.body, item.body)
        assertEquals("View", item.actionLabel)
        assertEquals(setAt, item.targetId)
        assertEquals(RaftHomeNotificationKind.Warning, item.kind)
        assertEquals(RaftHomeNotificationIcon.ShieldAlert, item.icon)
        assertTrue(item.security)
        assertTrue(item.dismissible)
        assertTrue(item.unread)
        assertTrue(listOf(item).visibleHomeNotifications().hasHomeSecurityAlert())
        assertEquals(SettingsDestinationAccount, FirstPasswordSignedInDevicesSettingsLink.destinationKey)
        assertEquals(SETTINGS_ACCOUNT_SIGNED_IN_DEVICES_ANCHOR, FirstPasswordSignedInDevicesSettingsLink.inAppAnchor)
        assertEquals(SettingsDestinationAccount, FirstPasswordSignedInDevicesSettingsTarget.destinationKey)

        // Blank, null, or already-dismissed hides the entry.
        assertNull(firstPasswordNoticeItem(setAt = null, dismissed = false, copy = copy))
        assertNull(firstPasswordNoticeItem(setAt = "   ", dismissed = false, copy = copy))
        assertNull(firstPasswordNoticeItem(setAt = setAt, dismissed = true, copy = copy))
    }

    @Test
    fun secondFactorRecoveryStaysNonDismissibleWhileOrdinaryAndFirstPasswordNoticesStayDismissible() {
        val recovery =
            SecondFactorRecovery(
                status = SecondFactorRecoveryStatus.Waiting,
                requestedAt = "2026-11-01T00:10:00.000Z",
                eligibleAt = "2026-11-04T00:10:00.000Z",
                expiresAt = "2026-11-11T00:10:00.000Z",
                setPasswordFirst = false,
            ).toHomeNotificationItem(
                SecondFactorRecoveryNoticeCopy(
                    waitingTitle = "Reset requested",
                    waitingBody = "Waiting until T.",
                    readyTitle = "Reset ready",
                    readyBody = "Ready until T.",
                    setPassword = "Set a password first.",
                    cancel = "Cancel reset",
                ),
                cancelling = false,
            )
        val firstPassword = assertNotNull(firstPasswordNoticeItem(setAt = setAt, dismissed = false, copy = copy))
        val ordinary = RaftHomeNotificationItem(id = "machine-offline:m1", title = "Computer offline")

        assertTrue(recovery.security)
        assertFalse(recovery.dismissible)
        assertTrue(firstPassword.security)
        assertTrue(firstPassword.dismissible)
        assertFalse(ordinary.security)
        assertTrue(ordinary.dismissible)

        // Serialization round-trip keeps both explicit dismissible=true on security and legacy omission defaults.
        val json = Json { ignoreUnknownKeys = true }
        val decodedFirstPassword =
            json.decodeFromString(
                RaftHomeNotificationItem.serializer(),
                json.encodeToString(RaftHomeNotificationItem.serializer(), firstPassword),
            )
        assertTrue(decodedFirstPassword.security)
        assertTrue(decodedFirstPassword.dismissible)
        val decodedLegacySecurity =
            json.decodeFromString(
                RaftHomeNotificationItem.serializer(),
                """{"id":"second-factor-recovery","security":true}""",
            )
        assertTrue(decodedLegacySecurity.security)
        assertFalse(decodedLegacySecurity.dismissible)
    }

    @Test
    fun dismissalPersistsAcrossStoreRestartsIsScopedByAccountAndResurfacesForNewTimestamp() {
        val prefs = MapPreferenceStore()
        val store1 = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
        val otherSetAt = "2026-12-23T01:00:00.000Z"

        assertEquals("first-password-set:$setAt", firstPasswordDismissalKey("  $setAt  "))
        assertNull(firstPasswordDismissalKey("   "))
        assertFalse(store1.isDismissed("user-1", setAt))

        val revisionBefore = store1.revision.value
        store1.dismiss("user-1", setAt)
        assertTrue(store1.revision.value > revisionBefore)
        assertTrue(store1.isDismissed("user-1", setAt))

        // Different account on the same device still sees its own notice.
        assertFalse(store1.isDismissed("user-2", setAt))
        // Different timestamp resurfaces for the same account.
        assertFalse(store1.isDismissed("user-1", otherSetAt))

        // Fresh store reading the same persisted preference store remembers the dismissal across restart.
        val store2 = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
        assertTrue(store2.isDismissed("user-1", setAt))
        assertFalse(store2.isDismissed("user-1", otherSetAt))
        assertFalse(store2.isDismissed("user-2", setAt))

        // Corrupt persisted value degrades safely instead of crashing.
        prefs.putString("home_first_password_notice_dismissed_v1:user-corrupt", "{not-json")
        assertFalse(store2.isDismissed("user-corrupt", setAt))
    }

    @Test
    fun passwordChangeClearsNoticeInMemoryImmediatelyWithoutPersistingAcrossRestarts() {
        val prefs = MapPreferenceStore()
        val store = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
        assertFalse(store.isDismissed("user-1", setAt))

        val revisionBefore = store.revision.value
        store.clearAfterPasswordChange("user-1", setAt)
        assertTrue(store.revision.value > revisionBefore)
        assertTrue(store.isDismissed("user-1", setAt))

        val freshStore = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { prefs })
        assertFalse(freshStore.isDismissed("user-1", setAt))

        // Uninitialized fallback store also clears completely on resetForTest.
        val throwingStore = FirstPasswordNoticeDismissalStore(defaultStoreProvider = { error("not installed") })
        throwingStore.dismiss("user-1", setAt)
        assertTrue(throwingStore.isDismissed("user-1", setAt))
        throwingStore.resetForTest(null)
        assertFalse(throwingStore.isDismissed("user-1", setAt))
    }

    @Test
    fun authMeAndPasswordLoginDecodeFirstPasswordSetAtAndCompleteProfilePreservesIt() = runTest {
        val transport =
            object : RaftAuthTransport {
                override suspend fun login(bodyText: String): AuthNetworkResponse =
                    AuthNetworkResponse(
                        code = 200,
                        bodyText =
                            """{
                                "user": {
                                    "id": "user-1",
                                    "email": "ada@example.com",
                                    "name": "ada",
                                    "displayName": "Ada",
                                    "firstPasswordSetAt": "$setAt"
                                },
                                "accessToken": "tok-1",
                                "refreshToken": "ref-1"
                            }""",
                    )

                override suspend fun completeSocialLogin(provider: String, bodyText: String) = AuthNetworkResponse(501, null)
                override suspend fun socialAuthProviders(platform: String) = AuthNetworkResponse(501, null)
                override suspend fun startMobileOAuthLink(provider: String, bodyText: String, authorization: String) = AuthNetworkResponse(501, null)
                override suspend fun completeMobileOAuthLink(provider: String, bodyText: String, authorization: String) = AuthNetworkResponse(501, null)
                override suspend fun resendVerification(authorization: String) = AuthNetworkResponse(501, null)
                override suspend fun verifyEmail(bodyText: String) = AuthNetworkResponse(501, null)

                override suspend fun currentUser(authorization: String): AuthNetworkResponse =
                    AuthNetworkResponse(
                        code = 200,
                        bodyText =
                            """{
                                "id": "user-1",
                                "email": "ada@example.com",
                                "name": "ada",
                                "displayName": "Ada",
                                "createdAt": "2026-12-24T00:00:00.000Z",
                                "firstPasswordSetAt": "$setAt"
                            }""",
                    )

                override suspend fun completeProfile(authorization: String, bodyText: String): AuthNetworkResponse =
                    // PATCH /api/auth/me omits firstPasswordSetAt (slock #19756).
                    AuthNetworkResponse(
                        code = 200,
                        bodyText =
                            """{
                                "id": "user-1",
                                "email": "ada@example.com",
                                "name": "adalovelace",
                                "displayName": "Ada Lovelace",
                                "profileSetupCompletedAt": "2026-12-22T10:30:00.000Z"
                            }""",
                    )

                override suspend fun refresh(bodyText: String) = AuthNetworkResponse(501, null)
                override suspend fun logout(bodyText: String, authorization: String?) = AuthNetworkResponse(200, """{"ok":true}""")
                override suspend fun servers(authorization: String): AuthNetworkResponse =
                    AuthNetworkResponse(
                        code = 200,
                        bodyText = """[{"id":"srv-1","name":"HQ","slug":"hq","role":"member"}]""",
                    )

                override suspend fun serverOrder(authorization: String): AuthNetworkResponse =
                    AuthNetworkResponse(code = 200, bodyText = """{"serverOrder":["srv-1"]}""")

                override suspend fun createServer(authorization: String, bodyText: String) = AuthNetworkResponse(501, null)
            }
        val typedApi = RaftAuthApiClient(transport)

        val loginResult = assertIs<AuthApiResult.Success<AuthLoginResponse>>(typedApi.login("ada@example.com", "secret123"))
        assertEquals(setAt, loginResult.data.user.firstPasswordSetAt)

        val meResult = assertIs<AuthApiResult.Success<StoredAuthUser>>(typedApi.currentUser("Bearer tok-1"))
        assertEquals("2026-12-24T00:00:00.000Z", meResult.data.createdAt)
        assertEquals(setAt, meResult.data.firstPasswordSetAt)

        // completeProfile (PATCH /api/auth/me) omits createdAt and firstPasswordSetAt; SharedAuthDataSource preserves both.
        val sessionStore = InMemoryRaftAuthSessionStore()
        sessionStore.saveSession(
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "ada@example.com",
                        name = "ada",
                        displayName = "Ada",
                        profileSetupCompletedAt = null,
                        createdAt = "2026-12-24T00:00:00.000Z",
                        firstPasswordSetAt = setAt,
                    ),
                accessToken = "tok-1",
                refreshToken = "ref-1",
                selectedServerId = "srv-1",
                selectedServerSlug = "hq",
                servers = listOf(StoredAuthServer(id = "srv-1", name = "HQ", slug = "hq", role = "member")),
            )
        )
        val authDataSource = SharedAuthDataSource(api = typedApi, sessionStore = sessionStore)
        val updated = assertIs<SharedAuthResult.Success<StoredAuthSession>>(authDataSource.completeProfile("adalovelace", "Ada Lovelace"))
        assertEquals("Ada Lovelace", updated.data.user.displayName)
        assertEquals("2026-12-24T00:00:00.000Z", updated.data.user.createdAt)
        assertEquals("2026-12-24T00:00:00.000Z", sessionStore.readSession()?.user?.createdAt)
        assertEquals(setAt, updated.data.user.firstPasswordSetAt)
        assertEquals(setAt, sessionStore.readSession()?.user?.firstPasswordSetAt)
    }

    @Test
    fun authMeNullClearsPreviouslyStoredFirstPasswordSetAt() = runTest {
        val fakeApi =
            object : RaftAuthApi {
                override suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse> =
                    AuthApiResult.Failure(code = 501)

                override suspend fun completeSocialLogin(provider: String, bodyText: String) =
                    AuthApiResult.Failure(code = 501)

                override suspend fun fetchSocialAuthProviders(platform: String) = AuthApiResult.Failure(code = 501)
                override suspend fun startMobileOAuthLink(
                    provider: String,
                    returnUri: String,
                    codeChallenge: String,
                    authorization: String,
                ) = AuthApiResult.Failure(code = 501)
                override suspend fun completeMobileOAuthLink(provider: String, code: String, codeVerifier: String, authorization: String) =
                    AuthApiResult.Failure(code = 501)
                override suspend fun resendVerification(authorization: String) = AuthApiResult.Failure(code = 501)
                override suspend fun verifyEmail(token: String) = AuthApiResult.Failure(code = 501)

                override suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser> =
                    AuthApiResult.Success(
                        StoredAuthUser(
                            id = "user-1",
                            email = "ada@example.com",
                            name = "ada",
                            displayName = "Ada",
                            firstPasswordSetAt = null,
                        )
                    )

                override suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse> =
                    AuthApiResult.Failure(code = 501)

                override suspend fun logout(refreshToken: String, authorization: String?): AuthApiResult<Unit> =
                    AuthApiResult.Success(Unit)

                override suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>> =
                    AuthApiResult.Success(listOf(StoredAuthServer(id = "srv-1", name = "HQ", slug = "hq", role = "member")))

                override suspend fun serverOrder(authorization: String) = AuthApiResult.Failure(code = 501)
                override suspend fun createServer(authorization: String, name: String) = AuthApiResult.Failure(code = 501)
            }
        val sessionStore = InMemoryRaftAuthSessionStore()
        sessionStore.saveSession(
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "ada@example.com",
                        name = "ada",
                        displayName = "Ada",
                        firstPasswordSetAt = setAt,
                    ),
                accessToken = "tok-1",
                refreshToken = "ref-1",
                selectedServerId = "srv-1",
                selectedServerSlug = "hq",
                servers = listOf(StoredAuthServer(id = "srv-1", name = "HQ", slug = "hq", role = "member")),
            )
        )
        val authDataSource = SharedAuthDataSource(api = fakeApi, sessionStore = sessionStore)
        val restored = assertIs<SharedAuthResult.Success<StoredAuthSession>>(authDataSource.restoreSession())
        assertNull(restored.data.user.firstPasswordSetAt)
        assertNull(sessionStore.readSession()?.user?.firstPasswordSetAt)
    }
}
