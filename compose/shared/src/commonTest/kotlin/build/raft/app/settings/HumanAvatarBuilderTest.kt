package build.raft.app.settings

import build.raft.app.DefaultRaftHumanPixelAvatarRecipe
import build.raft.app.RaftHumanPixelAvatarField
import build.raft.app.RaftHumanPixelAvatarRecipe
import build.raft.app.data.AccountAvatarRecipeSaveRequest
import build.raft.app.data.AccountSettingsSnapshot
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE
import build.raft.app.data.HUMAN_AVATAR_BUILDER_FEATURE_FLAG_KEY
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RealSettingsRepository
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.buildSharedAccountAvatarRecipeBody
import build.raft.app.model.ServerId
import build.raft.app.randomRaftHumanPixelAvatarRecipe
import build.raft.app.serializeRaftHumanPixelAvatarRecipe
import build.raft.app.withOption
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HumanAvatarBuilderTest {
    @Test
    fun featureFlagRegisteredAndDefaultsOff() {
        assertEquals("human_avatar_builder_v0", HUMAN_AVATAR_BUILDER_FEATURE_FLAG_KEY)
        assertTrue(HUMAN_AVATAR_BUILDER_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(HUMAN_AVATAR_BUILDER_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(HUMAN_AVATAR_BUILDER_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)
    }

    @Test
    fun withOptionUpdatesKnownAndIgnoresUnknownOptionIds() {
        val updated =
            DefaultRaftHumanPixelAvatarRecipe
                .withOption(RaftHumanPixelAvatarField.Background, "lilac")
                .withOption(RaftHumanPixelAvatarField.Head, "headphones")
                .withOption(RaftHumanPixelAvatarField.Face, "glasses")
        assertEquals("lilac", updated.background)
        assertEquals("headphones", updated.head)
        assertEquals("glasses", updated.face)

        assertEquals(updated, updated.withOption(RaftHumanPixelAvatarField.Hair, "not-a-hair-style"))
        assertEquals(updated, updated.withOption(RaftHumanPixelAvatarField.Skin, "99"))
    }

    @Test
    fun randomRecipeFollowsProbabilityAndOptionBounds() {
        val withAccessories = randomRaftHumanPixelAvatarRecipe { 0.0 }
        assertEquals("yellow", withAccessories.background)
        assertEquals("1", withAccessories.skin)
        assertEquals("short", withAccessories.hair)
        assertEquals("ink", withAccessories.hairColor)
        assertEquals("wink", withAccessories.expression)
        assertEquals("cap", withAccessories.head)
        assertEquals("glasses", withAccessories.face)

        val bareHeadAndFace = randomRaftHumanPixelAvatarRecipe { 0.99 }
        assertEquals("cream", bareHeadAndFace.background)
        assertEquals("5", bareHeadAndFace.skin)
        assertEquals("buzz", bareHeadAndFace.hair)
        assertEquals("grey", bareHeadAndFace.hairColor)
        assertEquals("blush", bareHeadAndFace.expression)
        assertEquals("none", bareHeadAndFace.head)
        assertEquals("none", bareHeadAndFace.face)
    }

    @Test
    fun hasChangesDisabledForMatchingBuiltLookAndEnabledForPhotoOrPlaceholder() {
        val builtUrl = serializeRaftHumanPixelAvatarRecipe(DefaultRaftHumanPixelAvatarRecipe)
        assertFalse(humanAvatarBuilderHasChanges(builtUrl, DefaultRaftHumanPixelAvatarRecipe))
        assertFalse(humanAvatarBuilderHasChanges("$builtUrl/auto", DefaultRaftHumanPixelAvatarRecipe))
        assertTrue(
            humanAvatarBuilderHasChanges(
                builtUrl,
                DefaultRaftHumanPixelAvatarRecipe.withOption(RaftHumanPixelAvatarField.Background, "sky"),
            )
        )
        assertTrue(humanAvatarBuilderHasChanges(null, DefaultRaftHumanPixelAvatarRecipe))
        assertTrue(
            humanAvatarBuilderHasChanges(
                "/api/avatars/users/0123456789abcdef.webp",
                DefaultRaftHumanPixelAvatarRecipe,
            )
        )
    }

    @Test
    fun buildRequestBodyMatchesServerSchema() {
        val request =
            RaftHumanPixelAvatarRecipe(
                background = "mint",
                skin = "3",
                hair = "curly",
                hairColor = "ginger",
                expression = "grin",
                head = "beanie",
                face = "glasses",
            ).toSaveRequest(serverId = "srv-1")
        val parsed = Json.parseToJsonElement(buildSharedAccountAvatarRecipeBody(request)).jsonObject
        val recipe = parsed.getValue("recipe").jsonObject
        assertEquals("mint", recipe.getValue("background").jsonPrimitive.content)
        assertEquals("3", recipe.getValue("skin").jsonPrimitive.content)
        assertEquals("curly", recipe.getValue("hair").jsonPrimitive.content)
        assertEquals("ginger", recipe.getValue("hairColor").jsonPrimitive.content)
        assertEquals("grin", recipe.getValue("expression").jsonPrimitive.content)
        assertEquals("beanie", recipe.getValue("head").jsonPrimitive.content)
        assertEquals("glasses", recipe.getValue("face").jsonPrimitive.content)
    }

    @Test
    fun saveAccountAvatarRecipeSendsPutWithServerIdAndPersistsSessionAvatar() = runTest {
        val savedAvatarUrl = "pixel-human:v1:sky.4.curly.ginger.grin.headphones.glasses"
        val sessionStore =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user =
                        StoredAuthUser(
                            id = "user-1",
                            name = "alice",
                            displayName = "Alice",
                            email = "alice@example.com",
                            avatarUrl = "/api/avatars/users/0123456789abcdef.webp",
                        ),
                    accessToken = "tok-1",
                    refreshToken = "ref-1",
                    selectedServerId = "srv-current",
                    servers = listOf(StoredAuthServer(id = "srv-current", name = "Main", slug = "main", role = "owner")),
                )
            )
        var capturedMethod: String? = null
        var capturedPath: String? = null
        var capturedBody: String? = null
        var capturedServerId: ServerId? = null
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    when (path) {
                        "auth/me/avatar-recipe" -> {
                            capturedMethod = method
                            capturedPath = path
                            capturedBody = bodyText
                            capturedServerId = serverIdOverride
                            HomeNetworkResponse(
                                code = 200,
                                bodyText =
                                    """{"id":"user-1","name":"alice","displayName":"Alice","email":"alice@example.com","emailVerified":true,"avatarUrl":"$savedAvatarUrl"}""",
                            )
                        }
                        "auth/providers" -> HomeNetworkResponse(code = 200, bodyText = """{"providers":[]}""")
                        "auth/identities" -> HomeNetworkResponse(code = 200, bodyText = """{"identities":[]}""")
                        else -> HomeNetworkResponse(code = 404, bodyText = null)
                    }
            }
        val repo = RealSettingsRepository(sessionStore = sessionStore, networkClient = client)
        val result =
            repo.saveAccountAvatarRecipe(
                AccountAvatarRecipeSaveRequest(
                    background = "sky",
                    skin = "4",
                    hair = "curly",
                    hairColor = "ginger",
                    expression = "grin",
                    head = "headphones",
                    face = "glasses",
                    serverId = "srv-current",
                )
            )
        val content = assertIs<DataResult.Content<AccountSettingsSnapshot>>(result)
        assertEquals("PUT", capturedMethod)
        assertEquals("auth/me/avatar-recipe", capturedPath)
        assertEquals(ServerId("srv-current"), capturedServerId)
        assertTrue(capturedBody.orEmpty().contains(""""hairColor":"ginger""""))
        assertEquals(savedAvatarUrl, sessionStore.readSession()?.user?.avatarUrl)
        assertEquals(savedAvatarUrl, content.data.profile.avatarUrl)
    }

    @Test
    fun saveAccountAvatarRecipeFailureKeepsStoredSessionAvatarUntouched() = runTest {
        val originalPhoto = "/api/avatars/users/0123456789abcdef.webp"
        val sessionStore =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user =
                        StoredAuthUser(
                            id = "user-1",
                            name = "alice",
                            displayName = "Alice",
                            email = "alice@example.com",
                            avatarUrl = originalPhoto,
                        ),
                    accessToken = "tok-1",
                    refreshToken = "ref-1",
                    selectedServerId = "srv-current",
                    servers = listOf(StoredAuthServer(id = "srv-current", name = "Main", slug = "main", role = "member")),
                )
            )
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    HomeNetworkResponse(
                        code = 404,
                        bodyText = """{"code":"HUMAN_AVATAR_BUILDER_DISABLED","error":"Building an avatar isn't available on this server yet: upload a photo instead."}""",
                    )
            }
        val repo = RealSettingsRepository(sessionStore = sessionStore, networkClient = client)
        val result = repo.saveAccountAvatarRecipe(DefaultRaftHumanPixelAvatarRecipe.toSaveRequest("srv-current"))
        val error = assertIs<DataResult.Error>(result)
        assertEquals("HUMAN_AVATAR_BUILDER_DISABLED", error.error.serverCode)
        assertEquals(originalPhoto, sessionStore.readSession()?.user?.avatarUrl)
    }
}
