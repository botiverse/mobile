package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import build.raft.app.data.generated.VoiceDictationDisabledErrorDto
import build.raft.app.data.generated.VoiceDictationInvalidRequestErrorDto
import build.raft.app.data.generated.VoiceDictationPermitRequestDto
import build.raft.app.data.generated.VoiceDictationQuotaExceededDetailsV2Dto
import build.raft.app.data.generated.VoiceDictationQuotaExceededV2ErrorDto
import build.raft.app.data.generated.VoiceDictationRateLimitedErrorDto
import build.raft.app.data.generated.VoiceDictationUnavailableErrorDto
import build.raft.app.data.generated.VoiceDictationV2PermitIssuedDto
import build.raft.app.data.generated.VoiceDictationV2QuotaDto
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * KMP generator qualification for the generated voice dictation DTOs
 * (`data/generated/VoiceDictationDtos.kt`, from `botiverse/slock`
 * `packages/shared/openapi/openapi.json` at `#17593` `292f78a36d`, `#raft-feature-flag:#37`):
 * - verifies `ignoreUnknownKeys = true` keeps permits decodable when future servers add fields at
 *   top level, inside `quota`, or inside `clientPolicy` (Tenny `#raft-feature-flag:#35`);
 * - verifies lenient `VoiceDictationClientPolicyDto` decoding matches every malformed/edge input in
 *   `packages/shared/src/testVectors/voiceDictationClientPolicy.vectors.json`;
 * - verifies request encoding and all v2 refusal error DTOs.
 */
class VoiceDictationDtosQualificationTest {
    @OptIn(ExperimentalSerializationApi::class)
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            explicitNulls = false
        }

    @Test
    fun permitWithExtraUnknownFieldsAtTopLevelQuotaAndClientPolicyDecodesUnderIgnoreUnknownKeys() {
        val body =
            """
            {
              "permit": "v2-permit-token",
              "url": "wss://accel.example.com/v1/stream",
              "fallbackUrl": "wss://direct.example.com/v1/stream",
              "expiresAt": "2026-11-30T08:00:00Z",
              "maxDurationSeconds": 180,
              "sessionId": "sess-123",
              "traceId": "0123456789abcdef0123456789abcdef",
              "streamUrlSource": "hk_edge",
              "futureTopLevelFlag": true,
              "quota": {
                "usedSeconds": 120,
                "limitSeconds": 1800,
                "remainingSeconds": 1680,
                "resetsAt": "2026-12-01T00:00:00Z",
                "futureQuotaField": "extra"
              },
              "clientPolicy": {
                "connectTimeoutMs": 10000,
                "fallbackAfterMs": 4000,
                "preReadyBufferMs": 15000,
                "stopDrainTimeoutMs": 10500,
                "stopPostRollMs": 300,
                "quotaWarning": "low",
                "futurePolicyTimeoutMs": 7777
              }
            }
            """.trimIndent()

        val dto = json.decodeFromString(VoiceDictationV2PermitIssuedDto.serializer(), body)
        assertEquals("v2-permit-token", dto.permit)
        assertEquals("wss://accel.example.com/v1/stream", dto.url)
        assertEquals("wss://direct.example.com/v1/stream", dto.fallbackUrl)
        assertEquals("2026-11-30T08:00:00Z", dto.expiresAt)
        assertEquals(180L, dto.maxDurationSeconds)
        assertEquals("sess-123", dto.sessionId)
        assertEquals("0123456789abcdef0123456789abcdef", dto.traceId)
        assertEquals("hk_edge", dto.streamUrlSource)
        assertEquals(
            VoiceDictationV2QuotaDto(
                limitSeconds = 1800L,
                remainingSeconds = 1680L,
                resetsAt = "2026-12-01T00:00:00Z",
                usedSeconds = 120L,
            ),
            dto.quota,
        )
        assertEquals(
            VoiceDictationClientPolicyDto(
                connectTimeoutMs = 10_000L,
                fallbackAfterMs = 4_000L,
                preReadyBufferMs = 15_000L,
                quotaWarning = "low",
                stopDrainTimeoutMs = 10_500L,
                stopPostRollMs = 300L,
            ),
            dto.clientPolicy,
        )

        // Existing permit parser also survives extra unknown fields and clientPolicy.
        val parsed = assertNotNull(parseVoiceDictationV2Permit(body))
        assertEquals("hk_edge", parsed.streamUrlSource)
        assertEquals("wss://direct.example.com/v1/stream", parsed.fallbackUrl)

        // Negative guard: a strict decoder without ignoreUnknownKeys rejects the unknown clientPolicy key.
        assertFailsWith<SerializationException> {
            Json { ignoreUnknownKeys = false }.decodeFromString(VoiceDictationV2PermitIssuedDto.serializer(), body)
        }
    }

    @Test
    fun clientPolicyDropsNonIntegersAndWrongTypesWithoutFailingPermit() {
        // Mirrors `non-integers-fall-back-to-defaults` in voiceDictationClientPolicy.vectors.json.
        val malformedPolicyBody =
            """
            {
              "permit": "tok",
              "url": "wss://direct.example.com/v1/stream",
              "expiresAt": "2026-11-30T08:00:00Z",
              "maxDurationSeconds": 180,
              "quota": {
                "usedSeconds": 0,
                "limitSeconds": 1800,
                "remainingSeconds": 1800,
                "resetsAt": "2026-12-01T00:00:00Z"
              },
              "clientPolicy": {
                "connectTimeoutMs": "5000",
                "fallbackAfterMs": 3500.5,
                "preReadyBufferMs": {},
                "quotaWarning": "future_level",
                "stopDrainTimeoutMs": true,
                "stopPostRollMs": null
              }
            }
            """.trimIndent()
        val decoded = json.decodeFromString(VoiceDictationV2PermitIssuedDto.serializer(), malformedPolicyBody)
        assertEquals(
            VoiceDictationClientPolicyDto(
                connectTimeoutMs = null,
                fallbackAfterMs = null,
                preReadyBufferMs = null,
                quotaWarning = "future_level",
                stopDrainTimeoutMs = null,
                stopPostRollMs = null,
            ),
            decoded.clientPolicy,
        )

        // Wrong-type quotaWarning drops to null while explicit 0 and negative ints pass through for domain clamping.
        val edgePolicy =
            json.decodeFromString(
                VoiceDictationClientPolicyDto.serializer(),
                """{"connectTimeoutMs":100,"fallbackAfterMs":-50,"stopPostRollMs":0,"quotaWarning":42}""",
            )
        assertEquals(100L, edgePolicy.connectTimeoutMs)
        assertEquals(-50L, edgePolicy.fallbackAfterMs)
        assertEquals(0L, edgePolicy.stopPostRollMs)
        assertNull(edgePolicy.quotaWarning)

        // Non-object clientPolicy (array / primitive) decodes to empty defaults instead of failing the permit.
        val nonObjectPolicyPermit =
            """
            {
              "permit": "tok",
              "url": "wss://direct.example.com/v1/stream",
              "expiresAt": "2026-11-30T08:00:00Z",
              "maxDurationSeconds": 180,
              "quota": {
                "usedSeconds": 0,
                "limitSeconds": 1800,
                "remainingSeconds": 1800,
                "resetsAt": "2026-12-01T00:00:00Z"
              },
              "clientPolicy": ["unexpected"]
            }
            """.trimIndent()
        val withArrayPolicy = json.decodeFromString(VoiceDictationV2PermitIssuedDto.serializer(), nonObjectPolicyPermit)
        assertEquals(VoiceDictationClientPolicyDto(), withArrayPolicy.clientPolicy)

        // Older server omitting clientPolicy and fallbackUrl decodes cleanly with null fields.
        val olderServerBody =
            """
            {
              "permit": "tok",
              "url": "wss://direct.example.com/v1/stream",
              "expiresAt": "2026-11-30T08:00:00Z",
              "maxDurationSeconds": 180,
              "quota": {
                "usedSeconds": 10,
                "limitSeconds": 1800,
                "remainingSeconds": 1790,
                "resetsAt": "2026-12-01T00:00:00Z"
              }
            }
            """.trimIndent()
        val older = json.decodeFromString(VoiceDictationV2PermitIssuedDto.serializer(), olderServerBody)
        assertNull(older.clientPolicy)
        assertNull(older.fallbackUrl)
        assertNull(older.streamUrlSource)
    }

    @Test
    fun requestRoundTripAndErrorMatrixDecodeCleanly() {
        val request =
            VoiceDictationPermitRequestDto(
                channelId = "11111111-2222-4333-8444-555555555555",
                contactHints = listOf("Lagoon", "Reef"),
                draftBefore = "Hello ",
                language = "zh-CN",
                v = 2L,
            )
        val encoded = json.encodeToString(VoiceDictationPermitRequestDto.serializer(), request)
        assertEquals(request, json.decodeFromString(VoiceDictationPermitRequestDto.serializer(), encoded))

        val invalidReq =
            json.decodeFromString(
                VoiceDictationInvalidRequestErrorDto.serializer(),
                """{"error":"Invalid channelId","code":"invalid_request","errorCode":"invalid_request","extra":1}""",
            )
        assertEquals("invalid_request", invalidReq.code)

        val disabled =
            json.decodeFromString(
                VoiceDictationDisabledErrorDto.serializer(),
                """{"error":"Voice dictation is disabled","code":"voice_dictation_disabled"}""",
            )
        assertEquals("voice_dictation_disabled", disabled.code)
        assertNull(disabled.errorCode)

        val rateLimited =
            json.decodeFromString(
                VoiceDictationRateLimitedErrorDto.serializer(),
                """{"error":"Too many requests","code":"dictation_rate_limited","retryAfterSeconds":12}""",
            )
        assertEquals(12L, rateLimited.retryAfterSeconds)

        val quotaExceeded =
            json.decodeFromString(
                VoiceDictationQuotaExceededV2ErrorDto.serializer(),
                """
                {
                  "error": "Daily dictation quota exceeded",
                  "code": "dictation_quota_exceeded",
                  "errorCode": "dictation_quota_exceeded",
                  "retryAfterSeconds": 3600,
                  "details": {
                    "usedSeconds": 1800,
                    "limitSeconds": 1800,
                    "resetsAt": "2026-12-01T00:00:00Z"
                  }
                }
                """.trimIndent(),
            )
        assertEquals(
            VoiceDictationQuotaExceededDetailsV2Dto(
                limitSeconds = 1800L,
                resetsAt = "2026-12-01T00:00:00Z",
                usedSeconds = 1800L,
            ),
            quotaExceeded.details,
        )

        val unavailable =
            json.decodeFromString(
                VoiceDictationUnavailableErrorDto.serializer(),
                """{"error":"Service unavailable","code":"voice_dictation_unavailable"}""",
            )
        assertEquals("voice_dictation_unavailable", unavailable.code)
    }
}
