package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.ComputersRackView
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftRuntimeCatalogNames
import build.raft.app.data.RuntimeCatalogSource
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.observeRuntimeCatalogIsDeprecated
import build.raft.app.members.MEMBERS_RUNTIME_DEPRECATED_BANNER_TAG
import build.raft.app.members.MembersAgentRuntimeConfigResolution
import build.raft.app.members.MembersAgentRuntimeConfigRows
import build.raft.app.model.RuntimeConfig
import build.raft.app.model.RuntimeModeConfig
import build.raft.app.model.RuntimeModelConfig
import build.raft.app.model.RuntimeProviderConfig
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
 * Robolectric Compose UI parity tests for `botiverse/slock#17309` & `#17967` (`#wg-mobile-sync:#430`):
 * - `pi-sdk` renders as deprecated `"Pi (Legacy SDK) (deprecated)"` with the deprecation warning
 *   banner across reactive catalog observers, `runtimeLabelWithStatus`, agent profile rows, and
 *   Computer rack cards, while preserving its `pi-builtin` Provider row.
 * - External `pi` CLI renders as active `"Pi"` without "(deprecated)" or a warning banner, and
 *   hides the inline Provider row when configured with the default external CLI provider (`#17967`).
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
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_BANNER_TAG).assertIsDisplayed()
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
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_BANNER_TAG).assertDoesNotExist()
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
            onNodeWithTag(MEMBERS_RUNTIME_DEPRECATED_BANNER_TAG).assertIsDisplayed()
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
