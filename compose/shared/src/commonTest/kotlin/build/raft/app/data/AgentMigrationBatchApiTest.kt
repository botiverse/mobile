package build.raft.app.data

import build.raft.app.network.raftMobileApiRouteTemplate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentMigrationBatchApiTest {
    @Test
    fun parseViewDecodesBatchItemsPrecheckAndUnknownChecks() {
        val raw =
            """
            {
              "batch": {
                "id": "b1111111-1111-4111-8111-111111111111",
                "state": "pending",
                "manifestSha256": "deadbeef1234",
                "expiresAt": "2026-12-01T12:00:00Z",
                "confirmedAt": null
              },
              "items": [
                {
                  "index": 0,
                  "agentId": "a1111111-1111-4111-8111-111111111111",
                  "sourceMachineId": "m1111111-1111-4111-8111-111111111111",
                  "targetMachineId": "m2222222-2222-4222-8222-222222222222",
                  "state": "pending",
                  "failureCode": null,
                  "failureMessage": null
                }
              ],
              "precheck": {
                "ok": false,
                "checkedAt": "2026-11-30T11:55:00Z",
                "items": [
                  {
                    "index": 0,
                    "agentId": "a1111111-1111-4111-8111-111111111111",
                    "sourceMachineId": "m1111111-1111-4111-8111-111111111111",
                    "targetMachineId": "m2222222-2222-4222-8222-222222222222",
                    "ok": false,
                    "checks": [
                      { "check": "permission", "status": "pass" },
                      { "check": "target_online", "status": "fail", "code": "TARGET_OFFLINE", "message": "Target computer is offline." },
                      { "check": "workers_running", "status": "warn", "message": "1 Worker is running: w1 (#eng:#7)." },
                      { "check": "future_check", "status": "unknown" }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()

        val view = assertNotNull(parseAgentMigrationBatchView(raw))
        assertEquals("pending", view.batch.state)
        assertEquals("deadbeef1234", view.batch.manifestSha256)
        assertEquals(1, view.items.size)
        val precheck = assertNotNull(view.precheck)
        assertEquals(false, precheck.ok)
        assertEquals(4, precheck.items.single().checks.size)
        assertEquals("Target computer is offline.", precheck.items.single().checks[1].message)
        assertEquals("workers_running", precheck.items.single().checks[2].check)
        assertEquals("warn", precheck.items.single().checks[2].status)
        assertEquals("1 Worker is running: w1 (#eng:#7).", precheck.items.single().checks[2].message)
        assertEquals("future_check", precheck.items.single().checks[3].check)
    }

    @Test
    fun parseRefusalCoversAllBatchCodesAndServerSentencePolicy() {
        val precheckFailed =
            parseAgentMigrationBatchRefusal(
                statusCode = 409,
                bodyText =
                    """
                    {
                      "code": "BATCH_PRECHECK_FAILED",
                      "error": "One or more moves failed live checks.",
                      "details": {
                        "precheck": {
                          "ok": false,
                          "checkedAt": "2026-11-30T12:00:00Z",
                          "items": []
                        }
                      }
                    }
                    """.trimIndent(),
                traceId = "tr-1",
            )
        val pf = assertIs<AgentMigrationBatchRefusal.PrecheckFailed>(precheckFailed)
        assertEquals("One or more moves failed live checks.", pf.message)
        assertNotNull(pf.precheck)
        assertEquals("tr-1", pf.traceId)

        val manifestStale =
            parseAgentMigrationBatchRefusal(
                statusCode = 409,
                bodyText = """{"code":"BATCH_MANIFEST_STALE","error":"An agent moved off its computer."}""",
            )
        val ms = assertIs<AgentMigrationBatchRefusal.ManifestStale>(manifestStale)
        assertEquals("An agent moved off its computer.", ms.message)
        assertNull(ms.precheck)

        val notPending =
            parseAgentMigrationBatchRefusal(
                statusCode = 409,
                bodyText = """{"code":"BATCH_NOT_PENDING","error":"Batch was already confirmed."}""",
            )
        assertIs<AgentMigrationBatchRefusal.NotPending>(notPending)

        val expired =
            parseAgentMigrationBatchRefusal(
                statusCode = 410,
                bodyText = """{"code":"BATCH_EXPIRED","error":"Batch expired."}""",
            )
        assertIs<AgentMigrationBatchRefusal.Expired>(expired)

        val denied =
            parseAgentMigrationBatchRefusal(
                statusCode = 403,
                bodyText = """{"code":"BATCH_PERMISSION_DENIED","error":"You cannot move one of the agents.","details":{"items":[0,2]}}""",
            )
        val pd = assertIs<AgentMigrationBatchRefusal.PermissionDenied>(denied)
        assertEquals(listOf(0, 2), pd.items)
        assertEquals("You cannot move one of the agents.", pd.message)

        // 5xx raw server text must never be surfaced directly (#proj-mobile:#319).
        val serverErr =
            parseAgentMigrationBatchRefusal(
                statusCode = 500,
                bodyText = """{"error":"internal postgres error"}""",
            )
        val other = assertIs<AgentMigrationBatchRefusal.Other>(serverErr)
        assertNull(other.message)
        assertEquals(500, other.status)
    }

    @Test
    fun wireActionCardRoundTripsBatchIdAndResultBatchState() {
        val wire =
            WireActionCardMetadata(
                kind = "action-card",
                state = "executed",
                action =
                    JsonObject(
                        mapOf(
                            "type" to JsonPrimitive(AgentMigrateBatchActionCardType),
                            "batchId" to JsonPrimitive("batch-123"),
                        ),
                    ),
                result =
                    WireActionCardResult(
                        kind = "agent-migration-batch",
                        batchId = "batch-123",
                        state = "running",
                    ),
            )
        val card = assertNotNull(wire.toThreadActionCard())
        assertTrue(card.isAgentMigrateBatchAction())
        assertEquals("batch-123", card.batchId)
        assertEquals("running", card.resultBatchState)

        val roundTripped = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals("batch-123", roundTripped.batchId)
        assertEquals("running", roundTripped.resultBatchState)

        // Result state from non-batch kinds must not bleed into resultBatchState.
        val nonBatch =
            WireActionCardMetadata(
                kind = "action-card",
                state = "executed",
                action = JsonObject(mapOf("type" to JsonPrimitive("channel:create"))),
                result = WireActionCardResult(kind = "channel", state = "running"),
            ).toThreadActionCard()
        assertNull(assertNotNull(nonBatch).resultBatchState)
    }

    @Test
    fun batchRoutesNormalizeWithoutLeakingBatchIds() {
        assertEquals(
            "/api/agent-migration-batches/:id",
            raftMobileApiRouteTemplate("/api/agent-migration-batches/b1111111-1111-4111-8111-111111111111"),
        )
        assertEquals(
            "/api/agent-migration-batches/:id/confirm",
            raftMobileApiRouteTemplate("https://api.raft.dev/api/agent-migration-batches/b1111111-1111-4111-8111-111111111111/confirm"),
        )
        assertEquals(
            "/api/agent-migration-batches/:id/stop",
            raftMobileApiRouteTemplate("/api/agent-migration-batches/batch-42/stop"),
        )
        assertEquals(
            "/api/agent-migration-batches/:id/withdraw",
            raftMobileApiRouteTemplate("/api/agent-migration-batches/batch-42/withdraw"),
        )
    }
}
