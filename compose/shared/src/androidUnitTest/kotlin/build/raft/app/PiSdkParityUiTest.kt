package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.ComputersRackView
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftRuntimeCatalogNames
import build.raft.app.data.RuntimeCatalogSource
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.observeRuntimeCatalogIsDeprecated
import build.raft.app.members.MEMBERS_PROFILE_RUNTIME_DEPRECATED_INFO_TAG
import build.raft.app.members.MEMBERS_RUNTIME_CONFIG_DEPRECATED_INFO_TAG
import build.raft.app.members.MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG
import build.raft.app.members.MembersAgentProfileHeader
import build.raft.app.members.MembersAgentRuntimeConfigResolution
import build.raft.app.members.MembersAgentRuntimeConfigRows
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RuntimeConfig
import build.raft.app.model.RuntimeModeConfig
import build.raft.app.model.RuntimeModelConfig
import build.raft.app.model.RuntimeProviderConfig
import build.raft.app.model.ServerId
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI parity tests for `botiverse/slock#17309`, `#17967`, & `#18833`:
 * - `pi-sdk` renders as deprecated `"Pi (Legacy SDK) (deprecated)"` with the explanation tucked
 *   behind an info button beside the runtime chip (profile header + Runtime config row), while
 *   preserving its `pi-builtin` Provider row.
 * - External `pi` CLI renders as active `"Pi"` without "(deprecated)" or an info icon, and
 *   hides the inline Provider row when configured with the default external CLI provider (`#17967`).
 * - Retired runtimes (e.g. `kimi`) omit the deprecated info icon (they show the retired notice instead).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h1400dp")
class PiSdkParityUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @BeforeTest
    fun setUp() {
        RaftRuntimeCatalogNames.clear()
    }

    @AfterTest
    fun tearDown() {
        RaftRuntimeCatalogNames.clear()
    }

    @Test
    fun runtimeLabelWithStatusAndCatalogObserverDistinguishPiAndDeprecatedPiLegacySdk() =
        runRobolectricComposeUiTest {
            setContent {
                val piDeprecated = observeRuntimeCatalogIsDeprecated("pi", "srv-pi")
                val piSdkDeprecated = observeRuntimeCatalogIsDeprecated("pi-sdk", "srv-pi")
                val geminiDeprecated = observeRuntimeCatalogIsDeprecated("gemini", "srv-pi")
                val piLabel = runtimeLabelWithStatus("pi", "srv-pi")
                val piSdkLabel = runtimeLabelWithStatus("pi-sdk", "srv-pi")
                val geminiLabel = runtimeLabelWithStatus("gemini", "srv-pi")
                Column {
                    Text("$piDeprecated|$piSdkDeprecated|$geminiDeprecated", modifier = Modifier.testTag(FLAGS_TAG))
                    Text(piLabel, modifier = Modifier.testTag(PI_LABEL_TAG))
                    Text(piSdkLabel, modifier = Modifier.testTag(PI_SDK_LABEL_TAG))
                    Text(geminiLabel, modifier = Modifier.testTag(GEMINI_LABEL_TAG))
                }
            }
            waitForIdle()
            onNodeWithTag(FLAGS_TAG).assertTextEquals("false|true|true")
            onNodeWithTag(PI_LABEL_TAG).assertTextEquals("Pi")
            onNodeWithTag(PI_SDK_LABEL_TAG).assertTextEquals("Pi (Legacy SDK)\u00A0(deprecated)")
            onNodeWithTag(GEMINI_LABEL_TAG).assertTextEquals("Gemini CLI\u00A0(deprecated)")

            // Publish a server catalog matching Phase 3 (`pi` active "Pi", `pi-sdk` deprecated "Pi (Legacy SDK)").
            runOnIdle {
                RaftRuntimeCatalogNames.publish(
                    "srv-pi",
                    BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server),
                )
            }
            waitForIdle()
            onNodeWithTag(FLAGS_TAG).assertTextEquals("false|true|true")
            onNodeWithTag(PI_LABEL_TAG).assertTextEquals("Pi")
            onNodeWithTag(PI_SDK_LABEL_TAG).assertTextEquals("Pi (Legacy SDK)\u00A0(deprecated)")
            onNodeWithTag(GEMINI_LABEL_TAG).assertTextEquals("Gemini CLI\u00A0(deprecated)")
        }

    @Test
    fun agentProfileRowsShowDeprecatedPiLegacySdkWithProviderAndWarningBanner() =
        runRobolectricComposeUiTest {
            val serverCatalog = BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server)
            RaftRuntimeCatalogNames.publish("srv-pi", serverCatalog)

            setContent {
                ActivityHost {
                    RaftDesignSystemTheme {
                        Column {
                            MembersAgentRuntimeConfigRows(
                                resolution =
                                    MembersAgentRuntimeConfigResolution.Content(
                                        RuntimeConfig(
                                            runtime = "pi-sdk",
                                            provider = RuntimeProviderConfig.PiBuiltin("deepseek", ""),
                                            model = RuntimeModelConfig.Preset("deepseek/deepseek-v4-pro"),
                                            mode = RuntimeModeConfig.Default,
                                            reasoningEffort = "high",
                                            envVars = null,
                                        )
                                    ),
                                runtimeModelsCatalog = null,
                                machineId = null,
                                serverId = "srv-pi",
                                runtimeDeprecated = true,
                            )
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Pi (Legacy SDK)\u00A0(deprecated)").assertIsDisplayed()
            onNodeWithText("High").assertIsDisplayed()
            onNodeWithText("Provider").assertIsDisplayed()
            onNodeWithText("deepseek").assertIsDisplayed()
            // slock#18833: explanation is hidden until the ⓘ beside the deprecated chip is tapped.
            onNodeWithText("This agent uses the old Pi (Legacy SDK).", substring = true).assertDoesNotExist()
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG).assertDoesNotExist()
            // Verify tag, contentDescription, and stateDescription all live on the single clickable button node.
            onNode(hasTestTag(MEMBERS_RUNTIME_CONFIG_DEPRECATED_INFO_TAG) and hasContentDescription("About this deprecated runtime"))
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher("stateDescription contains Pi migration guidance") { node ->
                        val desc = node.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
                        desc != null &&
                            desc.contains("This agent uses the old Pi (Legacy SDK).") &&
                            desc.contains("switch to Built-in Pi")
                    }
                )
                .performClick()
            waitForIdle()
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG).assertIsDisplayed()
            onNodeWithText("This agent uses the old Pi (Legacy SDK).", substring = true).assertIsDisplayed()
            onNodeWithText("switch to Built-in Pi", substring = true).assertIsDisplayed()
        }

    @Test
    fun externalPiCliProfileRowRendersPlainPiWithoutDeprecationOrInlineProvider() =
        runRobolectricComposeUiTest {
            val serverCatalog = BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server)
            RaftRuntimeCatalogNames.publish("srv-pi", serverCatalog)

            setContent {
                ActivityHost {
                    RaftDesignSystemTheme {
                        MembersAgentRuntimeConfigRows(
                            resolution =
                                MembersAgentRuntimeConfigResolution.Content(
                                    RuntimeConfig(
                                        runtime = "pi",
                                        provider = RuntimeProviderConfig.Default,
                                        model = RuntimeModelConfig.Preset("default"),
                                        mode = RuntimeModeConfig.Default,
                                        reasoningEffort = "high",
                                        envVars = null,
                                    )
                                ),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-pi",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Pi").assertIsDisplayed()
            onNodeWithText("High").assertIsDisplayed()
            onNodeWithText("Provider").assertDoesNotExist()
            onNodeWithText("deprecated", substring = true, ignoreCase = true).assertDoesNotExist()
            onNodeWithTag(MEMBERS_RUNTIME_CONFIG_DEPRECATED_INFO_TAG).assertDoesNotExist()
            onNodeWithContentDescription("About this deprecated runtime").assertDoesNotExist()
        }

    @Test
    fun retiredRuntimeHidesDeprecatedInfoIcon() =
        runRobolectricComposeUiTest {
            val serverCatalog = BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server)
            RaftRuntimeCatalogNames.publish("srv-pi", serverCatalog)

            setContent {
                ActivityHost {
                    RaftDesignSystemTheme {
                        MembersAgentRuntimeConfigRows(
                            resolution =
                                MembersAgentRuntimeConfigResolution.Content(
                                    RuntimeConfig(
                                        runtime = "kimi",
                                        model = RuntimeModelConfig.Preset("default"),
                                        mode = RuntimeModeConfig.Default,
                                        reasoningEffort = null,
                                        envVars = null,
                                    )
                                ),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-pi",
                            runtimeDeprecated = true,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Kimi CLI\u00A0(deprecated)").assertIsDisplayed()
            onNodeWithTag(MEMBERS_RUNTIME_CONFIG_DEPRECATED_INFO_TAG).assertDoesNotExist()
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG).assertDoesNotExist()
        }

    @Test
    fun serverDeprecatedNonRetiredRuntimeStillRendersDeprecatedLabelAndWarningBanner() =
        runRobolectricComposeUiTest {
            val serverCatalog =
                BundledRuntimeCatalog.copy(
                    catalogVersion = 2,
                    runtimes =
                        BundledRuntimeCatalog.runtimes.map { entry ->
                            if (entry.id == "antigravity") entry.copy(deprecated = true) else entry
                        },
                    source = RuntimeCatalogSource.Server,
                )
            RaftRuntimeCatalogNames.publish("srv-old", serverCatalog)

            setContent {
                ActivityHost {
                    RaftDesignSystemTheme {
                        MembersAgentRuntimeConfigRows(
                            resolution =
                                MembersAgentRuntimeConfigResolution.Content(
                                    RuntimeConfig(
                                        runtime = "antigravity",
                                        model = RuntimeModelConfig.Preset("default"),
                                        mode = RuntimeModeConfig.Default,
                                        reasoningEffort = null,
                                        envVars = null,
                                    )
                                ),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-old",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Antigravity CLI\u00A0(deprecated)").assertIsDisplayed()
            onNodeWithText("This agent uses a deprecated runtime.", substring = true).assertDoesNotExist()
            onNodeWithTag(MEMBERS_RUNTIME_CONFIG_DEPRECATED_INFO_TAG).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG).assertIsDisplayed()
            onNodeWithText("This agent uses a deprecated runtime.", substring = true).assertIsDisplayed()
        }

    @Test
    fun profileHeaderShowsDeprecatedInfoIconOnlyForNonRetiredDeprecatedRuntimes() =
        runRobolectricComposeUiTest {
            val serverCatalog = BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server)
            RaftRuntimeCatalogNames.publish("srv-pi", serverCatalog)

            setContent {
                ActivityHost {
                    RaftDesignSystemTheme {
                        Column {
                            MembersAgentProfileHeader(
                                member =
                                    MemberProfile(
                                        id = MemberId("agent-legacy"),
                                        displayName = "Legacy Pi",
                                        handle = "legacy-pi",
                                        kind = MemberKind.Agent,
                                        serverId = ServerId("srv-pi"),
                                    ),
                                summary = AgentDetailSummary(id = "agent-legacy", name = "legacy-pi", displayName = "Legacy Pi", runtime = "pi-sdk"),
                                canEdit = false,
                                agentStatusObservedState = null,
                                agentStatusIndicatorState = null,
                                onChangeAvatar = {},
                                showStatus = false,
                            )
                            MembersAgentProfileHeader(
                                member =
                                    MemberProfile(
                                        id = MemberId("agent-active"),
                                        displayName = "Active Pi",
                                        handle = "active-pi",
                                        kind = MemberKind.Agent,
                                        serverId = ServerId("srv-pi"),
                                    ),
                                summary = AgentDetailSummary(id = "agent-active", name = "active-pi", displayName = "Active Pi", runtime = "pi"),
                                canEdit = false,
                                agentStatusObservedState = null,
                                agentStatusIndicatorState = null,
                                onChangeAvatar = {},
                                showStatus = false,
                            )
                            MembersAgentProfileHeader(
                                member =
                                    MemberProfile(
                                        id = MemberId("agent-retired"),
                                        displayName = "Retired Kimi",
                                        handle = "retired-kimi",
                                        kind = MemberKind.Agent,
                                        serverId = ServerId("srv-pi"),
                                    ),
                                summary = AgentDetailSummary(id = "agent-retired", name = "retired-kimi", displayName = "Retired Kimi", runtime = "kimi"),
                                canEdit = false,
                                agentStatusObservedState = null,
                                agentStatusIndicatorState = null,
                                onChangeAvatar = {},
                                showStatus = false,
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Exactly one ⓘ button is rendered across the three headers (only for non-retired deprecated pi-sdk).
            onNodeWithText("Pi (Legacy SDK)\u00A0(deprecated)").assertIsDisplayed()
            onNodeWithText("This agent uses the old Pi (Legacy SDK).", substring = true).assertDoesNotExist()
            onNode(hasTestTag(MEMBERS_PROFILE_RUNTIME_DEPRECATED_INFO_TAG) and hasContentDescription("About this deprecated runtime"))
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher("header stateDescription contains Pi migration guidance") { node ->
                        val desc = node.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
                        desc != null &&
                            desc.contains("This agent uses the old Pi (Legacy SDK).") &&
                            desc.contains("switch to Built-in Pi")
                    }
                )
                .performClick()
            waitForIdle()
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_INFO_DIALOG_TAG).assertIsDisplayed()
            onNodeWithText("This agent uses the old Pi (Legacy SDK).", substring = true).assertIsDisplayed()
        }

    @Test
    fun computerRackOtherRuntimesDistinguishesPiAndDeprecatedPiLegacySdk() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val serverCatalog = BundledRuntimeCatalog.copy(catalogVersion = 2, source = RuntimeCatalogSource.Server)
            val machine =
                SettingsComputerSnapshot(
                    id = "m-pi-sdk",
                    name = "Studio Box",
                    daemonVersion = "",
                    computerVersion = "1.25.19",
                    isComputer = true,
                    online = true,
                    platform = "linux x64",
                    osRelease = "Ubuntu 26.04",
                    latestComputerVersion = "1.25.19",
                    canManage = true,
                    runtimes = listOf("pi", "pi-sdk", "gemini"),
                )

            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    RaftComputersTheme {
                        RaftSettingsComputersContent(
                            model = raftComputersListModel(ScreenLoadState.Content(SettingsComputersSnapshot(computers = listOf(machine)))),
                            onRetry = {},
                            onAddComputer = {},
                            onOpenComputer = {},
                            runtimeCatalog = serverCatalog,
                            rackView = ComputersRackView.Cards,
                            toolbar = RaftComputersRackToolbarState(serverId = "srv-pi"),
                            serverId = "srv-pi",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Pi").assertIsDisplayed()
            onNodeWithText("Pi (Legacy SDK)\u00A0(deprecated)").assertIsDisplayed()
            onNodeWithText("Gemini CLI\u00A0(deprecated)").assertIsDisplayed()
        }

    @Composable
    private fun ActivityHost(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { content() }
    }

    private companion object {
        const val FLAGS_TAG = "pi_sdk_flags"
        const val PI_LABEL_TAG = "pi_label"
        const val PI_SDK_LABEL_TAG = "pi_sdk_label"
        const val GEMINI_LABEL_TAG = "gemini_label"
    }
}
