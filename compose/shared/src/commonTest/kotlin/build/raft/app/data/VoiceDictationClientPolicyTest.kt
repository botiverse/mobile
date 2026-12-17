package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

/**
 * Cross-platform contract parity tests mirroring
 * `packages/shared/src/testVectors/voiceDictationClientPolicy.vectors.json` (`botiverse/slock#17593` / `#17604`).
 */
class VoiceDictationClientPolicyTest {
    private val lenientJson = Json { ignoreUnknownKeys = true }

    private data class PolicyVectorCase(
        val name: String,
        val hasFallbackUrl: Boolean,
        val rawJson: String?,
        val expected: ResolvedVoiceDictationClientPolicy,
    )

    private val policyVectors: List<PolicyVectorCase> =
        listOf(
            PolicyVectorCase(
                name = "omitted-no-fallback",
                hasFallbackUrl = false,
                rawJson = null,
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "omitted-with-fallback-grows-buffer",
                hasFallbackUrl = true,
                rawJson = null,
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 14_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "accel-route-policy-intact",
                hasFallbackUrl = true,
                rawJson =
                    """{"connectTimeoutMs":10000,"fallbackAfterMs":4000,"stopDrainTimeoutMs":10500,"stopPostRollMs":300,"preReadyBufferMs":15000,"quotaWarning":"low"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 15_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.Low,
                    ),
            ),
            PolicyVectorCase(
                name = "non-integers-fall-back-to-defaults",
                hasFallbackUrl = false,
                rawJson =
                    """{"connectTimeoutMs":"5000","fallbackAfterMs":3500.5,"stopDrainTimeoutMs":true,"stopPostRollMs":null,"preReadyBufferMs":{},"quotaWarning":"future_level"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "clamp-below-min-no-fallback",
                hasFallbackUrl = false,
                rawJson =
                    """{"connectTimeoutMs":100,"fallbackAfterMs":-50,"stopDrainTimeoutMs":0,"stopPostRollMs":-10,"preReadyBufferMs":500,"quotaWarning":"critical"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 2_000L,
                        fallbackAfterMs = 1_000L,
                        stopDrainTimeoutMs = 2_000L,
                        stopPostRollMs = 0L,
                        preReadyBufferMs = 2_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.Critical,
                    ),
            ),
            PolicyVectorCase(
                name = "clamp-above-max-with-fallback-enforces-sum",
                hasFallbackUrl = true,
                rawJson =
                    """{"connectTimeoutMs":999999,"fallbackAfterMs":999999,"stopDrainTimeoutMs":999999,"stopPostRollMs":999999,"preReadyBufferMs":999999,"quotaWarning":"none"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 15_000L,
                        fallbackAfterMs = 15_000L,
                        stopDrainTimeoutMs = 30_000L,
                        stopPostRollMs = 1_000L,
                        preReadyBufferMs = 30_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "single-dial-connect-grows-buffer",
                hasFallbackUrl = false,
                rawJson = """{"connectTimeoutMs":18000,"preReadyBufferMs":10000}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 18_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 18_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "explicit-zero-post-roll-preserved",
                hasFallbackUrl = false,
                rawJson = """{"stopPostRollMs":0}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 0L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "fallback-after-capped-by-connect-timeout",
                hasFallbackUrl = true,
                rawJson = """{"connectTimeoutMs":2000,"fallbackAfterMs":4000}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 2_000L,
                        fallbackAfterMs = 2_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                    ),
            ),
            PolicyVectorCase(
                name = "reusable-permit-enabled",
                hasFallbackUrl = false,
                rawJson = """{"reusablePermit":true,"streamResume":false}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        reusablePermit = true,
                        streamResume = false,
                    ),
            ),
            PolicyVectorCase(
                name = "reusable-permit-explicit-false",
                hasFallbackUrl = false,
                rawJson = """{"reusablePermit":false,"streamResume":false}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        reusablePermit = false,
                        streamResume = false,
                    ),
            ),
            PolicyVectorCase(
                name = "reusable-permit-non-boolean-degrades-to-false",
                hasFallbackUrl = false,
                rawJson = """{"reusablePermit":"true"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        reusablePermit = false,
                        streamResume = false,
                    ),
            ),
            PolicyVectorCase(
                name = "stream-resume-enabled",
                hasFallbackUrl = false,
                rawJson = """{"streamResume":true}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        streamResume = true,
                    ),
            ),
            PolicyVectorCase(
                name = "stream-resume-explicit-false",
                hasFallbackUrl = false,
                rawJson = """{"streamResume":false}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        streamResume = false,
                    ),
            ),
            PolicyVectorCase(
                name = "stream-resume-non-boolean-degrades-to-false",
                hasFallbackUrl = false,
                rawJson = """{"streamResume":"true"}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        streamResume = false,
                    ),
            ),
            PolicyVectorCase(
                name = "stream-resume-null-and-number-degrade-to-false",
                hasFallbackUrl = false,
                rawJson = """{"streamResume":1}""",
                expected =
                    ResolvedVoiceDictationClientPolicy(
                        connectTimeoutMs = 10_000L,
                        fallbackAfterMs = 4_000L,
                        stopDrainTimeoutMs = 10_500L,
                        stopPostRollMs = 300L,
                        preReadyBufferMs = 10_000L,
                        quotaWarning = VoiceDictationQuotaWarningLevel.None,
                        streamResume = false,
                    ),
            ),
        )

    @Test
    fun allSharedPolicyVectorsMatchDirectlyAndThroughPermitParser() {
        for (case in policyVectors) {
            val dto =
                case.rawJson?.let { lenientJson.decodeFromString(VoiceDictationClientPolicyDto.serializer(), it) }
            val resolvedDirect = resolveVoiceDictationClientPolicy(dto = dto, hasFallbackUrl = case.hasFallbackUrl)
            assertEquals(case.expected, resolvedDirect, "direct policy mismatch for ${case.name}")

            val fallbackField =
                if (case.hasFallbackUrl) """"fallbackUrl": "wss://direct.example.test/v1/stream",""" else ""
            val policyField =
                if (case.rawJson != null) """"clientPolicy": ${case.rawJson},""" else ""
            val permitJson =
                """
                {
                  "permit": "hv2.k1.payload.sig",
                  "url": "wss://accel.example.test/v1/stream",
                  $fallbackField
                  $policyField
                  "expiresAt": "2026-11-30T20:00:00.000Z",
                  "maxDurationSeconds": 600,
                  "quota": {
                    "usedSeconds": 100,
                    "limitSeconds": 7200,
                    "remainingSeconds": 7100,
                    "resetsAt": "2026-12-01T00:00:00.000Z",
                    "futureQuotaKey": true
                  },
                  "futureTopLevelKey": { "nested": 1 }
                }
                """.trimIndent()
            val parsed = assertNotNull(parseVoiceDictationV2Permit(permitJson), "permit parse failed for ${case.name}")
            assertEquals(case.expected, parsed.clientPolicy, "permit policy mismatch for ${case.name}")
        }
    }

    @Test
    fun nonWssFallbackUrlFailsSoftToNullAndDisablesFallbackBufferExpansion() {
        for (badFallback in listOf("ws://localhost:8787/v1/stream", "https://direct.example.test/v1/stream", "not a url")) {
            val permitJson =
                """
                {
                  "permit": "hv2.k1.payload.sig",
                  "url": "wss://accel.example.test/v1/stream",
                  "fallbackUrl": "$badFallback",
                  "expiresAt": "2026-11-30T20:00:00.000Z",
                  "maxDurationSeconds": 600,
                  "quota": {
                    "usedSeconds": 0,
                    "limitSeconds": 7200,
                    "remainingSeconds": 7200,
                    "resetsAt": "2026-12-01T00:00:00.000Z"
                  }
                }
                """.trimIndent()
            val parsed = assertNotNull(parseVoiceDictationV2Permit(permitJson))
            assertNull(parsed.fallbackUrl, "expected non-wss fallbackUrl '$badFallback' to fail soft to null")
            assertEquals(10_000L, parsed.clientPolicy.preReadyBufferMs)
        }
    }

    @Test
    fun allSharedFallbackSwitchVectorsMatchExactly() {
        data class SwitchCase(
            val name: String,
            val hasFallbackUrl: Boolean,
            val reachedReady: Boolean,
            val alreadySwitched: Boolean,
            val expectedAction: VoiceDictationFallbackSwitchAction,
            val expectedUsedFallback: Boolean,
        )

        val cases =
            listOf(
                SwitchCase("before-ready-timeout-switches-once", true, false, false, VoiceDictationFallbackSwitchAction.SwitchToFallback, true),
                SwitchCase("before-ready-error-switches-immediately", true, false, false, VoiceDictationFallbackSwitchAction.SwitchToFallback, true),
                SwitchCase("before-ready-close-switches-immediately", true, false, false, VoiceDictationFallbackSwitchAction.SwitchToFallback, true),
                SwitchCase("fallback-failure-never-loops", true, false, true, VoiceDictationFallbackSwitchAction.FailConnectionLost, true),
                SwitchCase("after-ready-disconnect-never-switches", true, true, false, VoiceDictationFallbackSwitchAction.FailConnectionLost, false),
                SwitchCase("after-ready-on-fallback-disconnect-keeps-used-fallback", true, true, true, VoiceDictationFallbackSwitchAction.FailConnectionLost, true),
                SwitchCase("no-fallback-url-fails-directly", false, false, false, VoiceDictationFallbackSwitchAction.FailConnectionLost, false),
            )
        for (c in cases) {
            val decision =
                decideVoiceDictationFallbackSwitch(
                    hasFallbackUrl = c.hasFallbackUrl,
                    reachedReady = c.reachedReady,
                    alreadySwitched = c.alreadySwitched,
                )
            assertEquals(
                VoiceDictationFallbackSwitchDecision(c.expectedAction, c.expectedUsedFallback),
                decision,
                "switch decision mismatch for ${c.name}",
            )
        }
    }

    @Test
    fun preReadyBufferMsConvertsToCeilChunkCount() {
        assertEquals(20, voiceDictationPreReadyMaxChunks(2_000L))
        assertEquals(100, voiceDictationPreReadyMaxChunks(10_000L))
        assertEquals(140, voiceDictationPreReadyMaxChunks(14_000L))
        assertEquals(150, voiceDictationPreReadyMaxChunks(15_000L))
        assertEquals(300, voiceDictationPreReadyMaxChunks(30_000L))
        assertEquals(2, voiceDictationPreReadyMaxChunks(150L))
    }
}
