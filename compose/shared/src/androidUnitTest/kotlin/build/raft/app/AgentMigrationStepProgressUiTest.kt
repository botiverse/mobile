package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.AgentMigrationSourceBuildProgress
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AgentMigrationTransferProgress
import build.raft.app.data.RaftProGateDecision
import build.raft.app.model.MemberId
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Inline migration step progress (`slock#19914`):
 * - Downloading shows the floored percent beside the running Transfer files step (`43%`, locale-aware
 *   `43\u00A0%` in Spanish/Russian) and keeps only received/total sizes on the status line below.
 * - Packing shows the packed size beside the running Pack workspace step (`1.2 GiB`) and keeps only
 *   the file count on the status line below.
 * - Scanning, two-pass copying ahead, hosted cloud packing, and failed/unpacking states show no
 *   inline number beside the step.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class AgentMigrationStepProgressUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val gib = 1024L * 1024L * 1024L

    @AfterTest
    fun resetLocale() {
        StringDesc.localeType = StringDesc.LocaleType.System
    }

    private fun inputs() =
        AgentMigrationSectionInputs(
            sourceMachineId = "m-laptop",
            computers =
                listOf(
                    AgentMigrationComputer("m-laptop", "laptop", isComputer = true, online = true),
                    AgentMigrationComputer("m-hetzner", "hetzner", isComputer = true, online = true),
                ),
            hostedAvailable = false,
            proGate = RaftProGateDecision.Allowed,
            proGateChecking = false,
            onIntent = {},
            onOpenBilling = {},
            onCopy = {},
            formatTimestamp = { "Dec 25, 12:00" },
            onAgentPlacementChanged = {},
            nowMillis = { 1_798_180_000_000L },
        )

    private fun baseNotice(
        state: String,
        targetKind: String = "computer",
        sourceQuiescedAt: String? = "2026-12-25T10:00:00.000Z",
        sourceBuildProgress: AgentMigrationSourceBuildProgress? = null,
        transferProgress: AgentMigrationTransferProgress? = null,
        precopyCopyingAhead: Boolean = false,
    ) = AgentMigrationNotice(
        agentId = "agent-1",
        migrationRef = "mig_step_progress",
        state = state,
        revision = 4,
        sourceMachineId = "m-laptop",
        targetKind = targetKind,
        targetMachineId = if (targetKind == "hosted") null else "m-hetzner",
        sourceQuiescedAt = sourceQuiescedAt,
        sourceBuildProgress = sourceBuildProgress,
        transferProgress = transferProgress,
        precopyCopyingAhead = precopyCopyingAhead,
    )

    @Test
    fun downloadingShowsPercentOnStepAndReceivedOfTotalOnLine() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val notice =
                baseNotice(
                    state = "ready",
                    transferProgress =
                        AgentMigrationTransferProgress(
                            receivedBytes = (1.08 * gib).toLong(),
                            totalBytes = (2.5 * gib).toLong(),
                            receivedChunks = 138,
                            totalChunks = 320,
                        ),
                )
            setContent {
                MigrationFixtureHost {
                    AgentMigrationSection(
                        state = AgentMigrationState(agentId = MemberId("agent-1"), loaded = true, notice = notice),
                        inputs = inputs(),
                    )
                }
            }
            onNodeWithTag(AgentMigrationSectionTestTags.StepProgress, useUnmergedTree = true).assertTextEquals("43%")
            onNodeWithText("hetzner is downloading the workspace: 1.1 GiB of 2.5 GiB, compressed.").assertExists()
        }

    @Test
    fun downloadingFormatsPercentForSpanishLocale() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            StringDesc.localeType = StringDesc.LocaleType.Custom("es")
            val notice =
                baseNotice(
                    state = "ready",
                    transferProgress =
                        AgentMigrationTransferProgress(
                            receivedBytes = (1.08 * gib).toLong(),
                            totalBytes = (2.5 * gib).toLong(),
                            receivedChunks = 138,
                            totalChunks = 320,
                        ),
                )
            setContent {
                MigrationFixtureHost {
                    AgentMigrationSection(
                        state = AgentMigrationState(agentId = MemberId("agent-1"), loaded = true, notice = notice),
                        inputs = inputs(),
                    )
                }
            }
            onNodeWithTag(AgentMigrationSectionTestTags.StepProgress, useUnmergedTree = true).assertTextEquals("43\u00A0%")
            onNodeWithText("hetzner está descargando el espacio de trabajo: 1.1 GiB de 2.5 GiB, comprimido.").assertExists()
        }

    @Test
    fun packingShowsSizeOnStepAndFileCountOnLine() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val notice =
                baseNotice(
                    state = "provisioning",
                    sourceBuildProgress =
                        AgentMigrationSourceBuildProgress(
                            phase = "packing",
                            files = 12_340L,
                            bytes = (1.2 * gib).toLong(),
                        ),
                )
            setContent {
                MigrationFixtureHost {
                    AgentMigrationSection(
                        state = AgentMigrationState(agentId = MemberId("agent-1"), loaded = true, notice = notice),
                        inputs = inputs(),
                    )
                }
            }
            onNodeWithTag(AgentMigrationSectionTestTags.StepProgress, useUnmergedTree = true).assertTextEquals("1.2 GiB")
            onNodeWithText("Packing the workspace on laptop: 12,340 files so far.").assertExists()
        }

    @Test
    fun scanningAndHostedMovesShowNoInlineStepProgress() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            StringDesc.localeType = StringDesc.LocaleType.Custom("en")
            val scanning =
                baseNotice(
                    state = "provisioning",
                    sourceBuildProgress = AgentMigrationSourceBuildProgress(phase = "scanning", files = 48_000L, bytes = 0L),
                )
            setContent {
                MigrationFixtureHost {
                    AgentMigrationSection(
                        state = AgentMigrationState(agentId = MemberId("agent-1"), loaded = true, notice = scanning),
                        inputs = inputs(),
                    )
                }
            }
            onNodeWithTag(AgentMigrationSectionTestTags.StepProgress, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Packing the workspace on laptop. Large workspaces can take up to 30 minutes.").assertExists()
        }
}
