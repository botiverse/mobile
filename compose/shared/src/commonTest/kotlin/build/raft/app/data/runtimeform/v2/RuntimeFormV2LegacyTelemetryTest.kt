package build.raft.app.data.runtimeform.v2

import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.model.ServerId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RuntimeFormV2LegacyTelemetryTest {
    @BeforeTest
    @AfterTest
    fun resetDedup() {
        @Suppress("DEPRECATION")
        resetLegacyRuntimeFormV2HitTelemetryForTest()
    }

    private class SingleFormApi(private val body: String) : RaftComputersApi {
        override suspend fun runtimeFormV2(serverId: ServerId, machineId: String, runtimeId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)

        override suspend fun runtimeFormV2OptionSource(
            serverId: ServerId,
            machineId: String,
            runtimeId: String,
            sourceId: String,
            refresh: Boolean,
            formRevision: String?,
        ): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"sourceId":"$sourceId","kind":"select","pointer":"/$sourceId","options":[]}""")

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse =
            error("unused")
    }

    @Test
    fun legacyV2FormEmitsOncePerServerRuntimeModeAndReportsLegacyFeatures() {
        val form = assertNotNull(parseRuntimeFormV2(CODEX_V2_FORM_JSON))
        val emitted = mutableListOf<Pair<String, JsonObject>>()

        @Suppress("DEPRECATION")
        val first = recordLegacyRuntimeFormV2HitIfNeeded(ServerId("srv-old"), form, mode = "create") { srv, attrs ->
            emitted += srv to attrs
        }
        @Suppress("DEPRECATION")
        val duplicate = recordLegacyRuntimeFormV2HitIfNeeded(ServerId("srv-old"), form, mode = "create") { srv, attrs ->
            emitted += srv to attrs
        }
        @Suppress("DEPRECATION")
        val editMode = recordLegacyRuntimeFormV2HitIfNeeded(ServerId("srv-old"), form, mode = "edit") { srv, attrs ->
            emitted += srv to attrs
        }

        assertTrue(first)
        assertFalse(duplicate, "dedupes repeat hits for same server/runtime/mode in one session")
        assertTrue(editMode, "different mode records independently")
        assertEquals(2, emitted.size)
        val (server, attrs) = emitted.first()
        assertEquals("srv-old", server)
        assertEquals(2, attrs["protocol_version"]?.jsonPrimitive?.intOrNull)
        assertEquals(form.runtimeId, attrs["runtime_id"]?.jsonPrimitive?.content)
        assertEquals("create", attrs["mode"]?.jsonPrimitive?.content)
        assertNotNull(attrs["has_legacy_visibility"]?.jsonPrimitive?.booleanOrNull)
        assertNotNull(attrs["has_legacy_options_from"]?.jsonPrimitive?.booleanOrNull)
        assertNotNull(attrs["has_legacy_connection_owned"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun v3FormNeverEmitsLegacyV2Hit() = runBlocking {
        val hits = mutableListOf<Triple<String, Int, String>>()
        val loader =
            RuntimeFormV2Loader(
                computers = SingleFormApi(CODEX_V3_FORM_JSON),
                onLegacyV2Hit = { serverId, form, mode ->
                    hits += Triple(serverId.value, form.protocolVersion, mode)
                },
            )
        val result = loader.loadCreate(ServerId("srv-cloud"), machineId = "m1", runtimeId = "codex")
        assertIs<DataResult.Content<RuntimeFormV2Loaded>>(result)
        assertTrue(hits.isEmpty(), "protocolVersion=3 must never fire legacy v2 telemetry")
    }

    @Test
    fun loaderInvokesLegacyV2HookOnV2Form() = runBlocking {
        val hits = mutableListOf<Triple<String, Int, String>>()
        val loader =
            RuntimeFormV2Loader(
                computers = SingleFormApi(CODEX_V2_FORM_JSON),
                onLegacyV2Hit = { serverId, form, mode ->
                    hits += Triple(serverId.value, form.protocolVersion, mode)
                },
            )
        val result = loader.loadCreate(ServerId("srv-old"), machineId = "m1", runtimeId = "codex")
        assertIs<DataResult.Content<RuntimeFormV2Loaded>>(result)
        assertEquals(listOf(Triple("srv-old", 2, "create")), hits)
    }
}
