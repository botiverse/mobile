package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

@OptIn(RaftCoreInternalApi::class)
class ComputerVersionNoticeTraceTest {
    private data class RecordedEvent(
        val serverId: String,
        val name: String,
        val attrs: JsonObject,
    )

    private val recorded = mutableListOf<RecordedEvent>()

    @BeforeTest
    fun setUp() {
        recorded.clear()
        RaftComputerVersionNoticeTrace.resetShown()
        RaftComputerVersionNoticeTrace.setEmitterForTest { serverId, name, attrs ->
            recorded += RecordedEvent(serverId, name, attrs)
        }
    }

    @AfterTest
    fun tearDown() {
        RaftComputerVersionNoticeTrace.setEmitterForTest(null)
        RaftComputerVersionNoticeTrace.resetShown()
        recorded.clear()
    }

    @Test
    fun shownEmitsOncePerComputerPerSessionWithLowercasedUuidAndRefusedVersion() {
        val upperUuid = "0B7C4A52-6D1E-4F3A-9A51-2F7E8C3D1A90"
        val lowerUuid = upperUuid.lowercase()
        val first =
            ComputerVersionNoticeContext(
                machineId = upperUuid,
                computerVersion = "1.0.40",
                reason = "computer_version_unsupported",
                canManage = true,
            )

        RaftComputerVersionNoticeTrace.reportShown("server-1", first)
        RaftComputerVersionNoticeTrace.reportShown("server-1", first.copy(machineId = lowerUuid, canManage = false))

        assertEquals(1, recorded.size)
        val event = recorded.single()
        assertEquals("server-1", event.serverId)
        assertEquals("slock.computer.version_notice", event.name)
        assertEquals("shown", event.attrs["step"]?.jsonPrimitive?.content)
        assertNull(event.attrs["action"])
        assertEquals(lowerUuid, event.attrs["machine_id"]?.jsonPrimitive?.content)
        assertEquals("1.0.40", event.attrs["computer_version"]?.jsonPrimitive?.content)
        assertEquals("computer_version_unsupported", event.attrs["reason"]?.jsonPrimitive?.content)
        assertEquals(true, event.attrs["can_manage"]?.jsonPrimitive?.boolean)
        assertEquals(setOf("step", "machine_id", "computer_version", "reason", "can_manage"), event.attrs.keys)

        // Another Computer gets its own shown event.
        val otherUuid = "7f9e3c21-0a4b-4c8d-b6e2-91d0f5a3c7b4"
        RaftComputerVersionNoticeTrace.reportShown(
            "server-1",
            ComputerVersionNoticeContext(
                machineId = otherUuid,
                computerVersion = null,
                reason = "computer_version_unknown",
                canManage = false,
            ),
        )
        assertEquals(2, recorded.size)
        assertEquals(otherUuid, recorded[1].attrs["machine_id"]?.jsonPrimitive?.content)
        assertNull(recorded[1].attrs["computer_version"])
        assertEquals("computer_version_unknown", recorded[1].attrs["reason"]?.jsonPrimitive?.content)
        assertEquals(false, recorded[1].attrs["can_manage"]?.jsonPrimitive?.boolean)
    }

    @Test
    fun nonUuidMachineIdAndMalformedVersionAreOmitted() {
        val attrs =
            computerVersionNoticeTraceAttrs(
                step = "shown",
                context =
                    ComputerVersionNoticeContext(
                        machineId = "not-a-uuid",
                        computerVersion = "not-a-version",
                        reason = "computer_version_unsupported",
                        canManage = true,
                    ),
            )
        assertFalse("machine_id" in attrs)
        assertFalse("computer_version" in attrs)
        assertEquals("shown", attrs["step"]?.jsonPrimitive?.content)
        assertEquals("computer_version_unsupported", attrs["reason"]?.jsonPrimitive?.content)
        assertEquals(true, attrs["can_manage"]?.jsonPrimitive?.boolean)

        val paddedUuid =
            computerVersionNoticeTraceAttrs(
                step = "shown",
                context =
                    ComputerVersionNoticeContext(
                        machineId = " 0b7c4a52-6d1e-4f3a-9a51-2f7e8c3d1a90 ",
                        computerVersion = "v1.2.3-rc.1+build.4",
                        reason = "computer_version_unsupported",
                        canManage = true,
                    ),
            )
        assertFalse("machine_id" in paddedUuid)
        assertEquals("v1.2.3-rc.1+build.4", paddedUuid["computer_version"]?.jsonPrimitive?.content)
    }

    @Test
    fun actionEmitsEveryTimeForCopyCommandAndInstallGuide() {
        val uuid = "0b7c4a52-6d1e-4f3a-9a51-2f7e8c3d1a90"
        val context =
            ComputerVersionNoticeContext(
                machineId = uuid,
                computerVersion = "1.0.40",
                reason = "computer_version_unsupported",
                canManage = true,
            )

        RaftComputerVersionNoticeTrace.reportAction("server-1", context, ComputerVersionNoticeAction.CopyCommand)
        RaftComputerVersionNoticeTrace.reportAction("server-1", context, ComputerVersionNoticeAction.CopyCommand)
        RaftComputerVersionNoticeTrace.reportAction("server-1", context, ComputerVersionNoticeAction.InstallGuide)

        assertEquals(3, recorded.size)
        assertEquals(listOf("copy_command", "copy_command", "install_guide"), recorded.map { it.attrs["action"]?.jsonPrimitive?.content })
        assertEquals(listOf("action", "action", "action"), recorded.map { it.attrs["step"]?.jsonPrimitive?.content })
    }

    @Test
    fun blankServerIdSkipsWithoutPoisoningShownDedupAndEmitterFailureIsSwallowed() {
        val uuid = "0b7c4a52-6d1e-4f3a-9a51-2f7e8c3d1a90"
        val context =
            ComputerVersionNoticeContext(
                machineId = uuid,
                computerVersion = "1.0.40",
                reason = "computer_version_unsupported",
                canManage = true,
            )

        RaftComputerVersionNoticeTrace.reportShown(null, context)
        RaftComputerVersionNoticeTrace.reportShown("   ", context)
        RaftComputerVersionNoticeTrace.reportAction("", context, ComputerVersionNoticeAction.CopyCommand)
        assertEquals(0, recorded.size)

        RaftComputerVersionNoticeTrace.reportShown("server-1", context)
        assertEquals(1, recorded.size)

        RaftComputerVersionNoticeTrace.resetShown()
        RaftComputerVersionNoticeTrace.setEmitterForTest { _, _, _ -> error("boom") }
        RaftComputerVersionNoticeTrace.reportShown("server-1", context)
        RaftComputerVersionNoticeTrace.reportAction("server-1", context, ComputerVersionNoticeAction.InstallGuide)
    }
}
