package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo as Importance
import android.app.ApplicationExitInfo
import build.raft.app.shared.RaftBuildStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidSystemKillReportTest {
    private val cached = Importance.IMPORTANCE_CACHED
    private val foreground = Importance.IMPORTANCE_FOREGROUND
    private val stamp = RaftBuildStamp.StampedBuild("1.22.0", 12200001L)

    @Test
    fun huaweiOtherKillWithCachedImportanceIsForegroundOnlyWhenTelemetrySaysForeground() {
        // fb-52cc0499: reason=other reasonCode=13 importance=400, user scrolling one second earlier.
        assertEquals(SystemKillDecision.Report, classify(ApplicationExitInfo.REASON_OTHER, cached, true))
        assertEquals(SystemKillDecision.ReportBackground, classify(ApplicationExitInfo.REASON_OTHER, cached, false))
        assertEquals(SystemKillDecision.ReportBackground, classify(ApplicationExitInfo.REASON_OTHER, cached, null))
        // botiverse/hands#955: a foreground sample 1 s before the exit counts even if the snapshot
        // already says background (the app switched away in that second).
        val switchedAway =
            snapshot(pid = 1, start = 1_000L, foreground = false).copy(foregroundChangedAtMillis = 99_500L, sampledAtMillis = 99_000L)
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(ApplicationExitInfo.REASON_OTHER, cached, switchedAway, exitTimestampMillis = 100_000L),
        )
    }

    @Test
    fun aBackgroundLowMemoryKillIsCountedAndLoggedButNotTicketed() {
        // Owner decision 12-02: memory-pressure kills in the background get no Hands ticket.
        val at = 400_000L
        val lowMemory = exit(pid = 21, at = at, reason = ApplicationExitInfo.REASON_LOW_MEMORY, importance = cached)
        val lmkSignal =
            exit(
                pid = 22,
                at = at + 1L,
                reason = ApplicationExitInfo.REASON_SIGNALED,
                importance = Importance.IMPORTANCE_SERVICE,
                status = 9,
                description = "Kill one process due to LowMemoryKiller",
            )
        val planned = plan(listOf(lowMemory, lmkSignal), snapshots = listOf(backgrounded(21, at), backgrounded(22, at + 1L)))

        for (item in planned) {
            assertEquals(SystemKillDecision.CountBackgroundLowMemory, item.decision)
            assertEquals(SystemKillAction.Skip, item.action)
        }
        val attrs = backgroundKillTelemetryAttrs(planned[1], deviceModel = "SM-S918B", androidSdk = 35)!!
        assertEquals("background_low_memory", attrs["decision"])
        assertEquals(false, attrs["ticketed"])
        assertEquals(ApplicationExitInfo.REASON_SIGNALED, attrs["exit_reason_code"])
        assertEquals(Importance.IMPORTANCE_SERVICE, attrs["importance"])
        assertEquals("Kill one process due to LowMemoryKiller", attrs["exit_description"])
        assertEquals("SM-S918B", attrs["device_model"])
        assertEquals(35, attrs["android_sdk"])
        assertEquals(12200001L, attrs["version_code"])
        assertEquals(300_000L, attrs["background_ms"])

        // The same low-memory kill while the user saw the app is still a ticket.
        assertEquals(SystemKillDecision.Report, classify(ApplicationExitInfo.REASON_LOW_MEMORY, foreground, false))
        assertNull(backgroundKillTelemetryAttrs(plan(listOf(lowMemory.copy(importance = foreground))).single(), "x", 35))
    }

    @Test
    fun backgroundKillsNotExplainedByLowMemoryKeepTheirTicket() {
        val at = 400_000L
        val kills =
            listOf(
                // Hands 5ad20355: CPU over its limit at importance 400.
                exit(pid = 31, at = at, reason = ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, importance = cached, description = "excessive cpu"),
                // Hands 2f4c30d3: importance 125, no OEM description.
                exit(pid = 32, at = at + 1L, reason = ApplicationExitInfo.REASON_OTHER, importance = Importance.IMPORTANCE_FOREGROUND_SERVICE),
                // A SIGKILL that does not say why.
                exit(pid = 33, at = at + 2L, reason = ApplicationExitInfo.REASON_SIGNALED, importance = cached, status = 9),
            )
        val planned = plan(kills, snapshots = kills.map { backgrounded(it.pid, it.timestampMillis) })

        for (item in planned) {
            assertEquals("pid ${item.exit.pid}", SystemKillDecision.ReportBackground, item.decision)
            assertEquals("pid ${item.exit.pid}", SystemKillAction.Submit, item.action)
            assertEquals("pid ${item.exit.pid}", true, backgroundKillTelemetryAttrs(item, "x", 35)!!["ticketed"])
        }
    }

    /** The app moved to the background 300 s before [at], last sampled and touched before that. */
    private fun backgrounded(pid: Int, at: Long) =
        snapshot(pid = pid, start = 1_000L, foreground = false).copy(
            foregroundChangedAtMillis = at - 300_000L,
            sampledAtMillis = at - 301_000L,
            lastInteractionAtMillis = at - 302_000L,
        )

    @Test
    fun userInitiatedPackageAndCrashExitsAreNeverReportedEvenInForeground() {
        for (reason in listOf(
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE
        )) {
            assertEquals(SystemKillDecision.SkipUserInitiated, classify(reason, foreground, true))
        }
        for (reason in listOf(ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE)) {
            assertEquals(SystemKillDecision.SkipPackageChange, classify(reason, foreground, true))
        }
        for (reason in listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_ANR)) {
            assertEquals(SystemKillDecision.SkipReportedElsewhere, classify(reason, foreground, true))
        }
    }

    @Test
    fun aNativeCrashIsReportedUnlessConfirmedElsewhereWhateverItsImportance() {
        // No longer assumed filed by HandsCrash: the send phase decides (decideNativeExit).
        for (importance in listOf(foreground, cached)) {
            for (telemetry in listOf(true, false, null)) {
                assertEquals(SystemKillDecision.ReportNativeCrash, classify(ApplicationExitInfo.REASON_CRASH_NATIVE, importance, telemetry))
            }
        }
    }

    @Test
    fun planSkipsExitsAtOrBeforeCutoffAndWatermarkAndDedupes() {
        val exits =
            listOf(
                exit(pid = 1, at = 900L), // before the reporter first ran
                exit(pid = 2, at = 1_100L), // == watermark: already handled
                exit(pid = 3, at = 1_300L),
                exit(pid = 3, at = 1_300L), // the same exit listed twice
                exit(pid = 4, at = 1_200L)
            )

        val plan = plan(exits, cutoff = 1_000L, watermark = 1_100L)

        assertEquals(listOf(1_200L, 1_300L), plan.map { it.exit.timestampMillis })
        assertTrue(plan.all { it.action == SystemKillAction.Submit })
    }

    @Test
    fun onlyNonRetryable4xxIsAPermanentRejection() {
        assertTrue(isPermanentHandsRejection(build.hands.update.HandsFeedbackException(400, "bad")))
        assertFalse(isPermanentHandsRejection(build.hands.update.HandsFeedbackException(429, "slow down")))
        assertFalse(isPermanentHandsRejection(build.hands.update.HandsFeedbackException(503, "down")))
        assertFalse(isPermanentHandsRejection(java.io.IOException("offline")))
        // Configuration and auth answers are retried: a wrong client key (401), forbidden (403),
        // an unknown app slug (404). Only malformed requests are given up.
        for (code in listOf(401, 403, 404, 408)) {
            assertFalse("$code", isPermanentHandsRejection(build.hands.update.HandsFeedbackException(code, "config")))
        }
        for (code in listOf(400, 413, 422)) {
            assertTrue("$code", isPermanentHandsRejection(build.hands.update.HandsFeedbackException(code, "malformed")))
        }
    }

    @Test
    fun samsungSpegExitWithoutUserInteractionIsSkippedAndNeverConsumesBudget() {
        // Hands e8a3a789: Samsung SM-A235F post-install SPEG profile generation (`importance=100`,
        // `reason=other`, `status=0`, no telemetry, no startup marker).
        val exitAt = 400_000L
        assertEquals(
            SystemKillDecision.SkipOemPrestart,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "stop build.raft.app due to SPEG",
                startup = null,
            ),
        )
        // Even if hidden SpegDisplay briefly starts an Activity and takes a foreground sample,
        // no user interaction was ever recorded (`lastInteractionAtMillis == -1`).
        val spegHiddenDisplayTelemetry =
            snapshot(pid = 1, start = 398_000L, foreground = true).copy(
                sampledAtMillis = 399_000L,
                lastInteractionAtMillis = -1L,
            )
        val spegStartup =
            StartupPhaseRecord(
                pid = 1,
                processStartMillis = 398_000L,
                processName = mainProcess,
                phase = RaftStartupPhaseMarker.Phase.ActivityCreated,
                phaseAtMillis = 398_500L,
                firstActivityAtMillis = 398_500L,
                firstActivityAfterStartMs = 500L,
            )
        assertEquals(
            SystemKillDecision.SkipOemPrestart,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = spegHiddenDisplayTelemetry,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "stop build.raft.app due to SPEG",
                startup = spegStartup,
            ),
        )
        // Fail-open: any recorded user interaction, non-zero status, or non-OTHER reason stays reportable.
        val interactiveTelemetry = spegHiddenDisplayTelemetry.copy(lastInteractionAtMillis = 399_500L)
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = interactiveTelemetry,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "stop build.raft.app due to SPEG",
                startup = spegStartup,
            ),
        )
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "stop build.raft.app due to SPEG",
            ),
        )
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                importance = foreground,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "stop build.raft.app due to SPEG",
            ),
        )
        assertEquals(
            SystemKillDecision.ReportNativeCrash,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_CRASH_NATIVE,
                importance = foreground,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 11,
                description = "stop build.raft.app due to SPEG",
            ),
        )
        // In planning, SPEG is skipped cleanly without spending the visible per-launch cap.
        val spegExit = exit(pid = 11, at = 1_200L, description = "stop build.raft.app due to SPEG")
        val realExit = exit(pid = 12, at = 1_300L, description = null)
        val planned = plan(listOf(spegExit, realExit), perLaunchCap = 1, dailyCap = 1)
        assertEquals(listOf(SystemKillDecision.SkipOemPrestart, SystemKillDecision.Report), planned.map { it.decision })
        assertEquals(listOf(SystemKillAction.Skip, SystemKillAction.Submit), planned.map { it.action })
        val (watermark, above) = advanceSystemKillWatermark(0L, planned, setOf(planned[0].key))
        assertEquals(1_200L, watermark)
        assertTrue(above.isEmpty())
    }

    @Test
    fun xiaomiPreStartCachedKillIsSkippedOnlyBeforeActivityAndForegroundEvidence() {
        // Hands 2fae4a30: Xiaomi `PreStartCachedKill` (`importance=100`, `reason=other`, `status=0`,
        // startup reached `application_created`, initial `Application.onCreate` telemetry snapshot
        // with `foreground=false`, `sampledAtMillis=-1`, `lastInteractionAtMillis=-1`).
        val exitAt = 400_000L
        val prestartTelemetry =
            snapshot(pid = 9686, start = exitAt - 48L, foreground = false).copy(
                foregroundChangedAtMillis = exitAt - 13L,
                sampledAtMillis = -1L,
                lastInteractionAtMillis = -1L,
            )
        val appCreatedStartup =
            StartupPhaseRecord(
                pid = 9686,
                processStartMillis = exitAt - 48L,
                processName = mainProcess,
                phase = RaftStartupPhaseMarker.Phase.ApplicationCreated,
                phaseAtMillis = exitAt - 21L,
            )
        val prestartExit = exit(pid = 9686, at = exitAt, description = "PreStartCachedKill")
        val skippedPlan =
            plan(
                exits = listOf(prestartExit),
                snapshots = listOf(prestartTelemetry),
                startupRecords = listOf(appCreatedStartup),
            )
        assertEquals(1, skippedPlan.size)
        assertEquals(SystemKillDecision.SkipOemPrestart, skippedPlan[0].decision)
        assertEquals(SystemKillAction.Skip, skippedPlan[0].action)

        // Fail-open when Activity was reached in startup record, even without telemetry.
        val activityStartup =
            appCreatedStartup.copy(
                phase = RaftStartupPhaseMarker.Phase.ActivityCreated,
                firstActivityAtMillis = exitAt - 10L,
                firstActivityAfterStartMs = 38L,
            )
        val activityPlan =
            plan(
                exits = listOf(prestartExit),
                snapshots = listOf(prestartTelemetry),
                startupRecords = listOf(activityStartup),
            )
        assertEquals(SystemKillDecision.Report, activityPlan[0].decision)
        assertEquals(SystemKillAction.Submit, activityPlan[0].action)

        // Fail-open when telemetry ever entered foreground, took a sample, or saw user interaction.
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = prestartTelemetry.copy(foreground = true),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "PreStartCachedKill",
                startup = appCreatedStartup,
            ),
        )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = prestartTelemetry.copy(sampledAtMillis = exitAt - 300_000L),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "PreStartCachedKill",
                startup = appCreatedStartup,
            ),
        )
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = prestartTelemetry.copy(lastInteractionAtMillis = exitAt - 10_000L),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "PreStartCachedKill",
                startup = appCreatedStartup,
            ),
        )
    }

    @Test
    fun genericOrPartialOtherDescriptionsAreNeverFilteredAsOemPrestart() {
        val exitAt = 400_000L
        for (description in listOf(null, "", "   ", "other", "killed by lmkd", "stop build.raft.app due to SPEGgy", "MyPreStartCachedKill")) {
            assertEquals(
                "description=$description",
                SystemKillDecision.Report,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = foreground,
                    telemetry = null,
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = description,
                ),
            )
        }
    }

    @Test
    fun oemRecentsCleanupAndInstallPermissionRestartAreSkippedWithoutFilingTickets() {
        val exitAt = 400_000L
        val justBackgrounded =
            snapshot(pid = 1, start = 1_000L, foreground = false).copy(
                foregroundChangedAtMillis = exitAt - 938L,
                sampledAtMillis = exitAt - 16_000L,
                lastInteractionAtMillis = exitAt - 3_859L,
            )
        for (desc in listOf("SwipeUpClean", "OneKeyClean")) {
            assertEquals(
                desc,
                SystemKillDecision.SkipUserInitiated,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = cached,
                    telemetry = justBackgrounded,
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = desc,
                ),
            )
            // Fail-open when telemetry still says foreground or importance is foreground.
            assertEquals(
                "$desc foreground telemetry",
                SystemKillDecision.Report,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = cached,
                    telemetry = justBackgrounded.copy(foreground = true),
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = desc,
                ),
            )
            assertEquals(
                "$desc foreground importance",
                SystemKillDecision.Report,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = foreground,
                    telemetry = justBackgrounded,
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = desc,
                ),
            )
        }
        assertEquals(
            SystemKillDecision.SkipPackageChange,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[KILL UID] REQUEST_INSTALL_PACKAGES changed.",
            ),
        )
    }

    @Test
    fun colorOsAndHuaweiBackgroundReclaimsAreCountedInsteadOfTicketed() {
        val exitAt = 400_000L
        val shortBg =
            snapshot(pid = 41, start = 1_000L, foreground = false).copy(
                foregroundChangedAtMillis = exitAt - 235L,
                sampledAtMillis = exitAt - 18_000L,
                lastInteractionAtMillis = exitAt - 3_665L,
            )
        val longBg = backgrounded(pid = 42, at = exitAt)

        // ColorOS cached reclaims (even shortly after moving to background when telemetry confirms background).
        for (desc in listOf(
            "[UNKNOWN] stop build.raft.app due to o-stop(40)",
            "[UNKNOWN] stop build.raft.app due to o-stop(2)",
            "[UNKNOWN] o-kill(40)",
            "[UNKNOWN] o-kill(4008)",
            "[UNKNOWN] o-kill(4012)",
            "[UNKNOWN] o-kill(2)",
            "[UNKNOWN] grp(lowmem-qb)[(oplus-recent)]",
            "[UNKNOWN] grp(nirvana)[(oplus-recent)]",
        )) {
            val item =
                plan(
                    listOf(exit(pid = 41, at = exitAt, reason = ApplicationExitInfo.REASON_OTHER, importance = cached, description = desc)),
                    snapshots = listOf(shortBg),
                ).single()
            assertEquals(desc, SystemKillDecision.CountBackgroundOemReclaim, item.decision)
            assertEquals(desc, SystemKillAction.Skip, item.action)
            val attrs = backgroundKillTelemetryAttrs(item, deviceModel = "OPPO PME110", androidSdk = 37)!!
            assertEquals("background_oem_reclaim", attrs["decision"])
            assertEquals(false, attrs["ticketed"])
        }

        // ColorOS foreground o-stop(40) or stale foreground telemetry stays reportable (fail-open).
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = foreground,
                telemetry = shortBg.copy(foreground = true),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] stop build.raft.app due to o-stop(40)",
            ),
        )
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = shortBg.copy(foreground = true),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] stop build.raft.app due to o-stop(40)",
            ),
        )

        // ColorOS o-kill(4014) requires >= 30s confirmed background duration.
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = shortBg,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] o-kill(4014)",
            ),
        )
        assertEquals(
            SystemKillDecision.CountBackgroundOemReclaim,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = shortBg.copy(foregroundChangedAtMillis = exitAt - 46_000L),
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] o-kill(4014)",
            ),
        )

        // ColorOS fg-service (importance=125) o-kill reclaims require no recent foreground evidence.
        for (desc in listOf("[UNKNOWN] o-kill(4010)", "[UNKNOWN] o-kill(4012)", "[UNKNOWN] o-kill(2006)")) {
            assertEquals(
                desc,
                SystemKillDecision.CountBackgroundOemReclaim,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                    telemetry = longBg,
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = desc,
                ),
            )
            assertEquals(
                "$desc recent fg stays reportable",
                SystemKillDecision.Report,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_OTHER,
                    importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                    telemetry = shortBg,
                    exitTimestampMillis = exitAt,
                    status = 0,
                    description = desc,
                ),
            )
        }

        // Huawei iAwareF swap/zswapd/camera fg-service background reclaims (including EMUI 12 unknown 0/0 AK-Camera).
        for (desc in listOf(
            "iAwareF[AK-SwapFull](fg-service) 4754686ms",
            "iAwareF[ZSWAPD_PRESSURE](fg-service) -1ms",
            "iAwareF[AK-Camera](fg-service) 573083ms",
        )) {
            assertEquals(
                desc,
                SystemKillDecision.CountBackgroundOemReclaim,
                classifySystemKill(
                    reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                    importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                    telemetry = longBg,
                    exitTimestampMillis = exitAt,
                    status = 9,
                    description = desc,
                ),
            )
        }
        assertEquals(
            SystemKillDecision.CountBackgroundOemReclaim,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_UNKNOWN,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = longBg,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "iAwareF[AK-Camera](fg-service) 1327901ms",
            ),
        )
        // AK-Camera while briefly in the background (e.g. user launched the camera from inside the app) stays reportable.
        val shortCameraBg =
            longBg.copy(
                foregroundChangedAtMillis = exitAt - 15_000L,
            )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = shortCameraBg,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "iAwareF[AK-Camera](fg-service) 15000ms",
            ),
        )
        // Cached low_memory kill after >= 30s in background is counted as background low-memory even within 60s of last interaction.
        val bg46s =
            snapshot(pid = 43, start = 1_000L, foreground = false).copy(
                foregroundChangedAtMillis = exitAt - 46_270L,
                sampledAtMillis = exitAt - 48_000L,
                lastInteractionAtMillis = exitAt - 49_000L,
            )
        assertEquals(
            SystemKillDecision.CountBackgroundLowMemory,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_LOW_MEMORY,
                importance = cached,
                telemetry = bg46s,
                exitTimestampMillis = exitAt,
                status = 0,
            ),
        )
        // Clock skew and missing telemetry must fail open.
        val futureBgChange = shortBg.copy(foregroundChangedAtMillis = exitAt + 5_000L)
        assertEquals(
            SystemKillDecision.Report,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = futureBgChange,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] stop build.raft.app due to o-stop(40)",
            ),
        )
        val futureInteraction = longBg.copy(lastInteractionAtMillis = exitAt + 1_000L)
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = futureInteraction,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] o-kill(4010)",
            ),
        )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = futureInteraction,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "iAwareF[AK-SwapFull](fg-service) 4754686ms",
            ),
        )
        // Missing telemetry and malformed Huawei iAwareF cases stay reportable.
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_OTHER,
                importance = cached,
                telemetry = null,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "[UNKNOWN] stop build.raft.app due to o-stop(40)",
            ),
        )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = longBg,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "iAwareF[AK-SwapFull](fg-service) 0ms",
            ),
        )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_UNKNOWN,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = longBg,
                exitTimestampMillis = exitAt,
                status = 0,
                description = "iAwareF[AK-SwapFull](fg-service) 4754686ms",
            ),
        )
        assertEquals(
            SystemKillDecision.ReportBackground,
            classifySystemKill(
                reasonCode = ApplicationExitInfo.REASON_UNKNOWN,
                importance = Importance.IMPORTANCE_FOREGROUND_SERVICE,
                telemetry = longBg,
                exitTimestampMillis = exitAt,
                status = 9,
                description = "iAwareF[AK-Camera](fg-service) 573083ms",
            ),
        )
    }

    private fun exit(
        pid: Int,
        at: Long,
        reason: Int = ApplicationExitInfo.REASON_OTHER,
        importance: Int = foreground,
        processName: String = mainProcess,
        status: Int = 0,
        description: String? = null,
    ) = SystemKillExit(
        pid,
        at,
        reason,
        status = status,
        importance = importance,
        pssKb = 0L,
        rssKb = 0L,
        build = stamp,
        processName = processName,
        description = description,
    )

    private val mainProcess = "build.raft.app"

    private fun snapshot(pid: Int, start: Long, foreground: Boolean) =
        MemoryTelemetrySnapshot(pid, start, start + 10L, foreground, start + 5L)

    /**
     * [classifySystemKill] with no telemetry; a foreground snapshot sampled one second before the
     * exit; or a background one, moved there 300 s before the exit after its last foreground sample
     * (nothing is sampled in the background, so a real backgrounded process has no fresh sample).
     */
    private fun classify(reason: Int, importance: Int, telemetryForeground: Boolean?, status: Int = 0): SystemKillDecision {
        val at = 400_000L
        val telemetry =
            when (telemetryForeground) {
                null -> null
                true -> snapshot(pid = 1, start = 1_000L, foreground = true).copy(sampledAtMillis = at - 1_000L)
                false ->
                    snapshot(pid = 1, start = 1_000L, foreground = false).copy(
                        foregroundChangedAtMillis = at - 300_000L,
                        sampledAtMillis = at - 301_000L,
                    )
            }
        return classifySystemKill(reason, importance, telemetry, at, status)
    }

    private fun plan(
        exits: List<SystemKillExit>,
        snapshots: List<MemoryTelemetrySnapshot> = emptyList(),
        cutoff: Long = 0L,
        watermark: Long = 0L,
        recent: List<Long> = emptyList(),
        now: Long = 1_000_000L,
        perLaunchCap: Int = 3,
        dailyCap: Int = 5,
        startupRecords: List<StartupPhaseRecord> = emptyList(),
    ) = planSystemKillReports(
        exits = exits,
        snapshots = snapshots,
        cutoffMillis = cutoff,
        watermarkMillis = watermark,
        recentReportMillis = recent,
        nowMillis = now,
        perLaunchCap = perLaunchCap,
        dailyCap = dailyCap,
        mainProcessName = mainProcess,
        startupRecords = startupRecords,
    )

    /** One version-source case: what the exit, its process record and this install say. */
    private data class VersionCase(
        val name: String,
        val stamped: Boolean = false,
        /** The exited process's memory record: [recordedTelemetry], [unversionedTelemetry] or none. */
        val telemetry: MemoryTelemetrySnapshot? = null,
        val packageUpdatedMillis: Long? = 50_000L,
        val exitAt: Long = 100_000L,
        val isolated: Boolean? = null,
        /** [ApplicationExitInfo.getPackageUid] / [ApplicationExitInfo.getDefiningUid]; null when unavailable. */
        val packageUid: Int? = ownUid,
        val definingUid: Int? = ownUid,
        /** Expected crash_defining_uid_foreign; null when it is omitted. */
        val expectedDefiningUidForeign: Boolean? = false,
        val expectedSource: String,
        /** Expected fallback_version_code; null when none is sent. */
        val expectedFallbackCode: Long? = null,
    )

    private companion object {
        const val ownUid = 10_123
        const val providerUid = 10_456
    }

    private val reporter = SystemKillReporterBuild("1.26.0", 12600002L, packageUpdatedMillis = null, nowMillis = 200_000L)
    /** A record from an older install (1.23.0) than this one; its own record is what counts. */
    private val recordedTelemetry =
        snapshot(pid = 7, start = 1_000L, foreground = true).copy(versionCode = 12300004L, versionName = "1.23.0")
    private val unversionedTelemetry = snapshot(pid = 7, start = 1_000L, foreground = true)

    private val versionCases =
        listOf(
            VersionCase("stamp wins over record and install", stamped = true, telemetry = recordedTelemetry, expectedSource = "process_state_summary"),
            VersionCase("record wins over install", telemetry = recordedTelemetry, expectedSource = "last_process_state", expectedFallbackCode = 12300004L),
            VersionCase("updated before exit", expectedSource = "installed_before_exit", expectedFallbackCode = 12600002L),
            VersionCase("unversioned record, updated before exit", telemetry = unversionedTelemetry, expectedSource = "installed_before_exit", expectedFallbackCode = 12600002L),
            VersionCase("unversioned record, no update time", telemetry = unversionedTelemetry, packageUpdatedMillis = null, expectedSource = "unknown"),
            VersionCase("updated at the exit millisecond", packageUpdatedMillis = 100_000L, expectedSource = "unknown"),
            VersionCase("updated after exit", packageUpdatedMillis = 150_000L, expectedSource = "unknown"),
            VersionCase("no update time", packageUpdatedMillis = null, expectedSource = "unknown"),
            VersionCase("zero update time", packageUpdatedMillis = 0L, expectedSource = "unknown"),
            VersionCase("negative update time", packageUpdatedMillis = -1L, expectedSource = "unknown"),
            VersionCase("update and exit in the future", packageUpdatedMillis = 250_000L, exitAt = 300_000L, expectedSource = "unknown"),
            VersionCase("exit in the future", exitAt = 250_000L, expectedSource = "unknown"),
            // An external service's process runs the provider package's code, not our build.
            VersionCase("foreign defining uid, updated before exit", isolated = true, definingUid = providerUid, expectedDefiningUidForeign = true, expectedSource = "unknown"),
            // Our own isolated process runs our APK.
            VersionCase("own isolated process, updated before exit", isolated = true, expectedSource = "installed_before_exit", expectedFallbackCode = 12600002L),
            // A missing or invalid uid can't rule out a foreign defining uid.
            VersionCase("no defining uid", definingUid = null, expectedDefiningUidForeign = null, expectedSource = "unknown"),
            VersionCase("no package uid", packageUid = null, expectedDefiningUidForeign = null, expectedSource = "unknown"),
            VersionCase("zero defining uid", definingUid = 0, expectedDefiningUidForeign = null, expectedSource = "unknown"),
            VersionCase("negative package uid", packageUid = -1, expectedDefiningUidForeign = null, expectedSource = "unknown"),
            VersionCase("zero defining and package uid", definingUid = 0, packageUid = 0, expectedDefiningUidForeign = null, expectedSource = "unknown"),
        )

    private fun extrasFor(case: VersionCase): Map<String, Any?> =
        systemKillExtras(
            exit(pid = 7, at = case.exitAt).copy(
                build = if (case.stamped) stamp else null,
                isolatedProcess = case.isolated,
                packageUid = case.packageUid,
                definingUid = case.definingUid,
            ),
            case.telemetry,
            reporter = reporter.copy(packageUpdatedMillis = case.packageUpdatedMillis),
        )

    @Test
    fun versionSourceIsStampThenProcessRecordThenInstalledBeforeExitThenUnknown() {
        for (case in versionCases) {
            val extras = extrasFor(case)

            assertEquals(case.name, case.expectedSource, extras["crash_version_source"])
            assertEquals(case.name, case.expectedSource == "installed_before_exit", extras["crash_version_inferred"])
            assertEquals(case.name, case.expectedFallbackCode, extras["fallback_version_code"])
            assertEquals(
                case.name,
                mapOf(12300004L to "1.23.0", 12600002L to "1.26.0")[case.expectedFallbackCode],
                extras["fallback_version_name"],
            )
            // version_* is only ever the exit's own stamp.
            assertEquals(case.name, if (case.stamped) 12200001L else null, extras["version_code"])
            assertEquals(case.name, if (case.stamped) "1.22.0" else null, extras["version_name"])
        }
    }
}
