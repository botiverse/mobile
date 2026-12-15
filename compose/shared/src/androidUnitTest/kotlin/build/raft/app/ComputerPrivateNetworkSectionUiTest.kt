package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerPrivateNetworkGrant
import build.raft.app.data.ComputerPrivateNetworkGrantAuthor
import build.raft.app.data.ComputerPrivateNetworkGrants
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI parity tests for Computer Detail > Private network access
 * (botiverse/slock #19057, #19081, `#proj-apps:#169`, `#proj-apps:#173`, web
 * `MachinePrivateNetworkSection.tsx`):
 * - renders the section title, `appliesToComputer`-branched audience sentence (applied vs
 *   not-applied), and each grant row (app name, origin, locale-joined address ranges, Allowed by /
 *   Allowed on date) for a managed Computer;
 * - hides completely when grants are empty or for a raw daemon (`isComputer = false`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ComputerPrivateNetworkSectionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 12, 14),
            nowEpochMillis = 1_797_206_400_000L,
        )

    private val sampleGrants =
        listOf(
            ComputerPrivateNetworkGrant(
                appId = "app-1",
                appName = "Taskboard",
                origin = "https://taskboard.example.ts.net",
                addressRanges = listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48"),
                updatedAt = "2026-12-10T10:00:00.000Z",
                updatedBy = ComputerPrivateNetworkGrantAuthor(id = "u-1", name = "Ada"),
            ),
            ComputerPrivateNetworkGrant(
                appId = "app-2",
                appName = "Internal Wiki",
                origin = "https://wiki.internal",
                addressRanges = listOf("10.0.0.0/8"),
                updatedAt = "2026-12-11T12:30:00.000Z",
                updatedBy = null,
            ),
        )

    private fun detailSnapshot(isComputer: Boolean) =
        SettingsComputerDetailSnapshot(
            computer =
                SettingsComputerSnapshot(
                    id = "m-1",
                    name = "office-mac",
                    daemonVersion = if (isComputer) "" else "0.9.0",
                    computerVersion = if (isComputer) "1.0.60" else "",
                    isComputer = isComputer,
                    online = true,
                    canManage = true,
                ),
            workspaces = emptyList(),
            agents = emptyList(),
            sections = emptyList(),
            canManageMachines = true,
            canEditMachine = true,
            currentUserId = "u-1",
        )

    private fun ComposeUiTest.showDetail(
        isComputer: Boolean,
        grants: ComputerPrivateNetworkGrants,
    ) {
        val model =
            raftComputerDetailModel(
                ScreenLoadState.Content(detailSnapshot(isComputer)),
                machineId = "m-1",
                targetServerId = null,
                currentServerId = "server-1",
            )
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                RaftDesignSystemTheme {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = model,
                            actionState = null,
                            onRetry = {},
                            onIntent = {},
                            onOpenAgent = {},
                            privateNetworkGrants = grants,
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.countTag(tag: String): Int =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun managedComputerShowsAppliedGrantsInEnglish() = runRobolectricComposeUiTest {
        showDetail(isComputer = true, grants = ComputerPrivateNetworkGrants(sampleGrants, appliesToComputer = true))

        onNodeWithTag(RAFT_COMPUTER_PRIVATE_NETWORK_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Private network access", useUnmergedTree = true).assertExists()
        onNodeWithText(
            "Agents on this Computer can reach these Apps at private addresses, because its Owner is an owner or admin of this server.",
            useUnmergedTree = true,
        ).assertExists()

        onNodeWithTag(raftComputerPrivateNetworkGrantTag("app-1"), useUnmergedTree = true).assertExists()
        onNodeWithText("Taskboard", useUnmergedTree = true).assertExists()
        onNodeWithText("https://taskboard.example.ts.net", useUnmergedTree = true).assertExists()
        onNodeWithText("Address ranges: 100.64.0.0/10, fd7a:115c:a1e0::/48", useUnmergedTree = true).assertExists()
        onNodeWithText("Allowed by Ada on Dec 10, 2026.", useUnmergedTree = true).assertExists()

        onNodeWithTag(raftComputerPrivateNetworkGrantTag("app-2"), useUnmergedTree = true).assertExists()
        onNodeWithText("Internal Wiki", useUnmergedTree = true).assertExists()
        onNodeWithText("https://wiki.internal", useUnmergedTree = true).assertExists()
        onNodeWithText("Address ranges: 10.0.0.0/8", useUnmergedTree = true).assertExists()
        onNodeWithText("Allowed on Dec 11, 2026.", useUnmergedTree = true).assertExists()
    }

    @Test
    fun managedComputerShowsNotAppliedCopyInEnglish() = runRobolectricComposeUiTest {
        showDetail(isComputer = true, grants = ComputerPrivateNetworkGrants(sampleGrants, appliesToComputer = false))

        onNodeWithTag(RAFT_COMPUTER_PRIVATE_NETWORK_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText(
            "Agents on this Computer can't reach these Apps at private addresses. That needs an Owner, set on this page, who is an owner or admin of this server.",
            useUnmergedTree = true,
        ).assertExists()
        onNodeWithTag(raftComputerPrivateNetworkGrantTag("app-1"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun managedComputerShowsLocalizedAppliedGrantsInChinese() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        showDetail(isComputer = true, grants = ComputerPrivateNetworkGrants(sampleGrants, appliesToComputer = true))

        onNodeWithText("私有网络访问", useUnmergedTree = true).assertExists()
        onNodeWithText(
            "这台 Computer 的所有者是本服务器的所有者或管理员，因此其上的 Agent 可以通过私有地址访问这些应用。",
            useUnmergedTree = true,
        ).assertExists()
        onNodeWithText("地址范围：100.64.0.0/10、fd7a:115c:a1e0::/48", useUnmergedTree = true).assertExists()
        onNodeWithText("由 Ada 于 2026年12月10日允许。", useUnmergedTree = true).assertExists()
        onNodeWithText("2026年12月11日允许。", useUnmergedTree = true).assertExists()
    }

    @Test
    fun managedComputerShowsLocalizedNotAppliedCopyInChinese() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        showDetail(isComputer = true, grants = ComputerPrivateNetworkGrants(sampleGrants, appliesToComputer = false))

        onNodeWithText(
            "这台 Computer 上的 Agent 不能通过私有地址访问这些应用。需要它的所有者（在本页设置）是本服务器的所有者或管理员。",
            useUnmergedTree = true,
        ).assertExists()
    }

    @Test
    fun hiddenWhenNoGrantsOrForRawDaemon() = runRobolectricComposeUiTest {
        showDetail(isComputer = true, grants = ComputerPrivateNetworkGrants.Empty)
        assertEquals(0, countTag(RAFT_COMPUTER_PRIVATE_NETWORK_TAG), "empty grants hides section")
    }

    @Test
    fun hiddenForRawDaemonEvenIfGrantsProvided() = runRobolectricComposeUiTest {
        showDetail(isComputer = false, grants = ComputerPrivateNetworkGrants(sampleGrants, appliesToComputer = true))
        assertEquals(0, countTag(RAFT_COMPUTER_PRIVATE_NETWORK_TAG), "raw daemon hides section")
    }
}
