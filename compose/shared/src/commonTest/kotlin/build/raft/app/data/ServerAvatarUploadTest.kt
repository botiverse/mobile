package build.raft.app.data

import build.raft.app.network.MultipartFile
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings › Server profile avatar upload (`POST /api/servers/:id/avatar`, web
 * `ProfileSection.tsx` + `avatarUpload.ts`): 5 MB limit, `errorCode: "PROFILE_AVATAR_TOO_LARGE"`,
 * owner/admin gate, and persisting the returned `avatarUrl` into `sessionStore`.
 */
class ServerAvatarUploadTest {
    private fun session(role: String = "owner", avatarUrl: String? = null): StoredAuthSession =
        StoredAuthSession(
            user =
                StoredAuthUser(
                    id = "user-1",
                    email = "owner@raft.build",
                    name = "Owner",
                    displayName = "Owner",
                    description = null,
                    avatarUrl = null,
                    emailVerified = true,
                ),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = "server-1",
            selectedServerSlug = "acme",
            servers =
                listOf(
                    StoredAuthServer(
                        id = "server-1",
                        name = "Acme",
                        slug = "acme",
                        ownerId = "user-1",
                        onboardingAgentId = null,
                        plan = "team",
                        planDowngradedAt = null,
                        role = role,
                        createdAt = "2026-05-06T00:00:00Z",
                        avatarUrl = avatarUrl,
                    )
                ),
        )

    private fun imageFile(sizeBytes: Long = 128L): PlatformFile =
        PlatformFile(
            id = "srv-avatar-1",
            fileName = "logo.png",
            mimeType = "image/png",
            bytes = ByteArray(16) { 1 },
            previewUri = "file://logo.png",
            sizeBytes = sizeBytes,
        )

    private class FakeServerAvatarNetworkClient(
        private val uploadResponse: HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"id":"server-1","name":"Acme","slug":"acme","avatarUrl":"https://cdn.raft.build/servers/server-1/v2.png"}""",
            ),
    ) : RaftNetworkClient {
        val uploadedServerIds = mutableListOf<String>()
        val uploadedFieldNames = mutableListOf<String>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: build.raft.app.model.ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse =
            when {
                path.endsWith("/members") -> HomeNetworkResponse(code = 200, bodyText = """[]""")
                path.endsWith("/invites") -> HomeNetworkResponse(code = 200, bodyText = """[]""")
                path.endsWith("/join-links") -> HomeNetworkResponse(code = 200, bodyText = """[]""")
                path.endsWith("/usage") -> HomeNetworkResponse(code = 200, bodyText = """{}""")
                path.endsWith("/agreement") -> HomeNetworkResponse(code = 200, bodyText = """{"enabled":false,"title":"","bodyMarkdown":""}""")
                path.endsWith("/onboarding") -> HomeNetworkResponse(code = 200, bodyText = """{}""")
                path.endsWith("/translation-settings") -> HomeNetworkResponse(code = 200, bodyText = """{"enabled":false}""")
                path.endsWith("/sidebar-order") -> HomeNetworkResponse(code = 200, bodyText = """{}""")
                path.endsWith("/system-channel") -> HomeNetworkResponse(code = 200, bodyText = """{}""")
                else -> HomeNetworkResponse(code = 200, bodyText = """{}""")
            }

        override suspend fun uploadServerAvatar(
            priority: DataRequestPriority,
            serverId: String,
            file: MultipartFile,
        ): HomeNetworkResponse {
            uploadedServerIds += serverId
            uploadedFieldNames += file.name
            return uploadResponse
        }
    }

    @Test
    fun parsesProfileUpdateAvatarUrlAndTopLevelErrorCode() {
        val parsed =
            parseSharedSettingsServerProfileResult(
                """{"id":"srv-1","name":"Acme","avatarUrl":"https://cdn.raft.build/a.png"}"""
            )!!
        assertEquals("srv-1", parsed.id)
        assertEquals("Acme", parsed.name)
        assertEquals("https://cdn.raft.build/a.png", parsed.avatarUrl)

        val tooLargeResponse =
            HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = """{"error":"Avatar image must be 5 MB or smaller","errorCode":"PROFILE_AVATAR_TOO_LARGE","maxBytes":5242880}""",
            )
        assertEquals(PROFILE_AVATAR_TOO_LARGE_CODE, tooLargeResponse.settingsServerActionRouteErrorCodeOrNull())
        assertEquals("Avatar image must be 5 MB or smaller", tooLargeResponse.settingsServerActionRouteErrorTextOrNull())
    }

    @Test
    fun rejectsNonAdminAndOversizeFileBeforeNetworkCall() = runBlocking {
        val memberNetwork = FakeServerAvatarNetworkClient()
        val memberRepo = RealSettingsRepository(InMemoryRaftAuthSessionStore(session(role = "member")), memberNetwork)
        val noPerm = memberRepo.uploadServerAvatar(ServerAvatarUploadRequest(imageFile()))
        assertTrue(noPerm is DataResult.NoPermission)
        assertEquals(emptyList(), memberNetwork.uploadedServerIds)

        val adminNetwork = FakeServerAvatarNetworkClient()
        val adminRepo = RealSettingsRepository(InMemoryRaftAuthSessionStore(session(role = "admin")), adminNetwork)
        val tooLarge =
            adminRepo.uploadServerAvatar(
                ServerAvatarUploadRequest(imageFile(sizeBytes = PROFILE_AVATAR_MAX_BYTES + 1L))
            )
        assertTrue(tooLarge is DataResult.Error)
        assertEquals(PROFILE_AVATAR_TOO_LARGE_CODE, tooLarge.error.code)
        assertEquals(PROFILE_AVATAR_TOO_LARGE_CODE, tooLarge.error.serverCode)
        assertEquals(emptyList(), adminNetwork.uploadedServerIds)
    }

    @Test
    fun successfulUploadPersistsAvatarUrlIntoSessionStoreAndMapsServer400ErrorCode() = runBlocking {
        val sessionStore = InMemoryRaftAuthSessionStore(session(role = "owner", avatarUrl = null))
        val network = FakeServerAvatarNetworkClient()
        val repository = RealSettingsRepository(sessionStore, network)

        val result = repository.uploadServerAvatar(ServerAvatarUploadRequest(imageFile()))
        assertTrue(result is DataResult.Content)
        assertEquals(listOf("server-1"), network.uploadedServerIds)
        assertEquals(listOf("avatar"), network.uploadedFieldNames)
        assertEquals(
            "https://cdn.raft.build/servers/server-1/v2.png",
            result.data.profile.avatarUrl,
        )
        assertEquals(
            "https://cdn.raft.build/servers/server-1/v2.png",
            sessionStore.readSession()?.servers?.single()?.avatarUrl,
        )

        val serverTooLargeNetwork =
            FakeServerAvatarNetworkClient(
                uploadResponse =
                    HomeNetworkResponse(
                        code = 400,
                        bodyText = null,
                        errorBodyText = """{"error":"Avatar image must be 5 MB or smaller","errorCode":"PROFILE_AVATAR_TOO_LARGE"}""",
                    )
            )
        val failingRepo = RealSettingsRepository(InMemoryRaftAuthSessionStore(session(role = "owner")), serverTooLargeNetwork)
        val failed = failingRepo.uploadServerAvatar(ServerAvatarUploadRequest(imageFile()))
        assertTrue(failed is DataResult.Error)
        assertEquals(PROFILE_AVATAR_TOO_LARGE_CODE, failed.error.serverCode)
    }

    @Test
    fun pickerCancelReturnsEmptyWithoutUploading() = runBlocking {
        val sessionStore = InMemoryRaftAuthSessionStore(session(role = "owner"))
        val network = FakeServerAvatarNetworkClient()
        val repository = RealSettingsRepository(sessionStore, network)
        val dataSource =
            SharedSettingsDataSource(
                sessionStore = sessionStore,
                settingsRepository = repository,
                platformCapabilities =
                    object : SharedSettingsPlatformCapabilities {
                        override suspend fun pickServerAvatarFile(): DataResult<PlatformFile> =
                            DataResult.Empty(EmptyReason.NoSettingsAvailable)
                    },
            )
        val result = dataSource.uploadServerAvatar()
        assertTrue(result is DataResult.Empty)
        assertEquals(emptyList(), network.uploadedServerIds)
        assertNull(sessionStore.readSession()?.servers?.single()?.avatarUrl)
    }
}
