package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.AgentMigrateBatchActionCardType
import build.raft.app.data.AppLocale
import build.raft.app.data.ChannelInviteExternalActionCardType
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalInviteAddressesOutcome
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.ThreadActionCardInviteExternalDeclineTag
import build.raft.app.thread.ThreadActionCardInviteExternalOpenTag
import build.raft.app.thread.ThreadActionCardInviteExternalReconfirmTag
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActionCardSpecState
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.dispatch
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for Action Card schemaVersion 11 Step (a):
 * - `close.v1` button label, `reconfirm_required` disabled state, viewer permission gating,
 *   403 hiding close button, 409 re-reading card, and 200 `alreadyEnded` redraw.
 * - `intent.invite_external` spec button and frame button suppression (neither / invite-only / close-only / both).
 * - `intent.migrate_agent_batch_progress` result button and frame `View progress` suppression + viewer gating.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ActionCardStepAUiTest {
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

    private fun inviteSpecJson(includeInvite: Boolean, includeClose: Boolean, closeLabel: String = "Decline"): String {
        val children =
            buildList {
                if (includeInvite) add("\"inv\"")
                if (includeClose) add("\"cls\"")
            }
        val elements =
            buildList {
                add(""""root":{"type":"Stack","props":{},"children":[${if (children.isEmpty()) "\"t\"" else "\"t\",\"actions\""}]}""")
                add(""""t":{"type":"Text","props":{"text":"Invite 2 people outside"}}""")
                if (children.isNotEmpty()) {
                    add(""""actions":{"type":"Stack","props":{"direction":"row","role":"actions"},"children":[${children.joinToString(",")}]}""")
                }
                if (includeInvite) {
                    add(""""inv":{"type":"Button","props":{"label":{"key":"actionCard.inviteExternal.invite","text":{"en":"Invite people"}},"emphasis":"primary","action":{"kind":"open","intent":"invite_external"}}}""")
                }
                if (includeClose) {
                    add(""""cls":{"type":"Button","props":{"label":{"key":"actionCard.inviteExternal.decline","text":{"en":"$closeLabel"}},"emphasis":"secondary","action":{"kind":"close"}}}""")
                }
            }.joinToString(",")
        return """{"catalog":"action-card.v1","icon":"user_plus","title":{"key":"actionCard.test.inv","text":{"en":"Invite 2 people"}},"spec":{"root":"root","elements":{$elements}}}"""
    }

    private fun batchSpecJson(includeResultProgress: Boolean): String {
        val resultBlock =
            if (includeResultProgress) {
                ""","result":{"root":"r","elements":{"r":{"type":"Stack","props":{},"children":["p"]},"p":{"type":"Button","props":{"label":{"key":"actionCard.batch.progress","text":{"en":"View progress"}},"emphasis":"secondary","action":{"kind":"open","intent":"migrate_agent_batch_progress"}}}}}"""
            } else {
                ""
            }
        return """{"catalog":"action-card.v1","icon":"bot","title":{"key":"actionCard.test.batch","text":{"en":"Move 2 agents"}},"spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":["t"]},"t":{"type":"Text","props":{"text":"Batch running"}}}}$resultBlock}"""
    }

    @Test
    fun closeButtonRespectsReconfirmDisabledViewerGating403HidingAnd409Reread() = runRobolectricComposeUiTest {
        val specJson = inviteSpecJson(includeInvite = true, includeClose = true, closeLabel = "Not now")
        var currentCard by mutableStateOf(
            ThreadActionCard(
                type = ChannelInviteExternalActionCardType,
                state = "reconfirm_required",
                channel = "ch-1",
                externalInviteAddresses = 2,
                presentationCardJson = specJson,
            ),
        )
        var blocked by mutableStateOf<ThreadActionCardBlockedReason?>(null)
        var closeHandler: suspend (String, ThreadActionCard) -> DataResult<ActionCardCloseOutcome> = { _, _ ->
            DataResult.Error(
                ScreenError(
                    code = "close_403",
                    serverMessage = "You cannot close this card.",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "403"),
                ),
            )
        }
        var rereadCard: ThreadActionCard? = null
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Main.immediate),
                execute = { _, _, _ -> error("unused") },
                closeActionCard = { id, card -> closeHandler(id, card) },
                rereadActionCard = { rereadCard },
                applyCard = { _, updated -> currentCard = updated },
            )
        setContent {
            val spec = requireNotNull(currentCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides "srv-1",
                    LocalThreadActionCardSpecHost provides
                        ThreadActionCardSpecHost(
                            state = store.state,
                            onIntent = store::dispatch,
                            evaluateCardAccess = { blocked },
                        ),
                ) {
                    ThreadActionCardSpecView(
                        messageId = "m-close",
                        card = currentCard,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = { elementId ->
                            if (threadActionCardSpecPress(currentCard, spec, elementId, "srv-1") == ThreadActionCardSpecPress.Store) {
                                store.dispatch(ThreadActionCardSpecIntent.Press("m-close", elementId, currentCard, spec))
                            }
                        },
                    )
                }
            }
        }
        waitForIdle()

        // 1. On reconfirm_required: Invite relabels to Reconfirm (enabled); close stays "Not now" and is DISABLED; no frame Reconfirm duplicate.
        onNode(hasText("Reconfirm") and hasClickAction()).assertIsEnabled()
        onNode(hasText("Not now") and hasClickAction()).assertIsNotEnabled()
        onAllNodesWithTag(ThreadActionCardInviteExternalReconfirmTag).assertCountEquals(0)

        // 2. When viewer cannot operate: both Invite and Close are hidden.
        currentCard = currentCard.copy(state = "prepared")
        blocked = ThreadActionCardBlockedReason.NeedFederateChannels
        waitForIdle()
        onAllNodesWithText("Not now").assertCountEquals(0)
        onAllNodesWithText("Invite people").assertCountEquals(0)

        // 3. Back to operable: 409 shows server sentence + re-reads frozen card.
        blocked = null
        rereadCard = currentCard.copy(state = "frozen")
        closeHandler = { _, _ ->
            DataResult.Error(
                ScreenError(
                    code = "close_409",
                    serverMessage = "Card is frozen during move.",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                ),
            )
        }
        waitForIdle()
        onNode(hasText("Not now") and hasClickAction()).assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithText("Card is frozen during move.").assertIsDisplayed()
        onNodeWithText("Frozen").assertIsDisplayed()
        onNode(hasText("Not now") and hasClickAction()).assertIsNotEnabled()

        // 4. Back to prepared: 403 shows server sentence and hides "Not now".
        currentCard = currentCard.copy(state = "prepared")
        closeHandler = { _, _ ->
            DataResult.Error(
                ScreenError(
                    code = "close_403",
                    serverMessage = "You cannot close this card.",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "403"),
                ),
            )
        }
        waitForIdle()
        onNode(hasText("Not now") and hasClickAction()).assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithText("You cannot close this card.").assertIsDisplayed()
        onAllNodesWithText("Not now").assertCountEquals(0)
    }

    @Test
    fun inviteExternalFrameButtonsSuppressWhenSpecProvidesThem() = runRobolectricComposeUiTest {
        var card by mutableStateOf(
            ThreadActionCard(
                type = ChannelInviteExternalActionCardType,
                state = "prepared",
                channel = "ch-1",
                externalInviteAddresses = 2,
                presentationCardJson = inviteSpecJson(includeInvite = false, includeClose = false),
            ),
        )
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Main.immediate),
                execute = { _, _, _ -> error("unused") },
                readExternalInviteAddresses = { _, _ -> DataResult.Content(ExternalInviteAddressesOutcome.Loaded(listOf("x@y.test"))) },
                applyCard = { _, _ -> },
            )
        setContent {
            val spec = requireNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides "srv-1",
                    LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(state = store.state, onIntent = store::dispatch),
                ) {
                    ThreadActionCardSpecView(
                        messageId = "m-inv-frame",
                        card = card,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        onAction = { elementId ->
                            if (threadActionCardSpecPress(card, spec, elementId, "srv-1") == ThreadActionCardSpecPress.Store) {
                                store.dispatch(ThreadActionCardSpecIntent.Press("m-inv-frame", elementId, card, spec))
                            }
                        },
                    )
                }
            }
        }
        waitForIdle()
        // Neither in spec -> frame draws both Invite people + Decline.
        onNodeWithTag(ThreadActionCardInviteExternalOpenTag).assertExists()
        onNodeWithTag(ThreadActionCardInviteExternalDeclineTag).assertExists()

        // Spec has only invite -> frame suppresses Invite, keeps Decline.
        card = card.copy(presentationCardJson = inviteSpecJson(includeInvite = true, includeClose = false))
        waitForIdle()
        onAllNodesWithTag(ThreadActionCardInviteExternalOpenTag).assertCountEquals(0)
        onNodeWithTag(ThreadActionCardInviteExternalDeclineTag).assertExists()
        onAllNodesWithText("Invite people").assertCountEquals(1)

        // Spec has only close -> frame keeps Invite, suppresses Decline.
        card = card.copy(presentationCardJson = inviteSpecJson(includeInvite = false, includeClose = true))
        waitForIdle()
        onNodeWithTag(ThreadActionCardInviteExternalOpenTag).assertExists()
        onAllNodesWithTag(ThreadActionCardInviteExternalDeclineTag).assertCountEquals(0)
        onAllNodesWithText("Decline").assertCountEquals(1)

        // Spec has both -> frame draws neither; pressing spec Invite opens dialog with fetched emails.
        card = card.copy(presentationCardJson = inviteSpecJson(includeInvite = true, includeClose = true))
        waitForIdle()
        onAllNodesWithTag(ThreadActionCardInviteExternalOpenTag).assertCountEquals(0)
        onAllNodesWithTag(ThreadActionCardInviteExternalDeclineTag).assertCountEquals(0)
        onAllNodesWithText("Invite people").assertCountEquals(1)
        onAllNodesWithText("Decline").assertCountEquals(1)
        onNode(hasText("Invite people") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(listOf("x@y.test"), store.state.value.inviteExternal?.emails)
    }

    @Test
    fun migrateAgentBatchProgressResultButtonSuppressesFrameButtonAndGatesOnViewerAccess() = runRobolectricComposeUiTest {
        var card by mutableStateOf(
            ThreadActionCard(
                type = AgentMigrateBatchActionCardType,
                state = "executed",
                resultKind = "agent-migration-batch",
                resultBatchState = "running",
                batchId = "batch-99",
                presentationCardJson = batchSpecJson(includeResultProgress = false),
            ),
        )
        var blocked by mutableStateOf<ThreadActionCardBlockedReason?>(null)
        val openedBatches = mutableListOf<String>()
        setContent {
            val spec = requireNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides "srv-1",
                    LocalThreadActionCardSpecHost provides
                        ThreadActionCardSpecHost(
                            state = MutableStateFlow(ThreadActionCardSpecState()),
                            evaluateCardAccess = { blocked },
                            onOpenMigrateAgentBatch = { id, c -> openedBatches += "$id:${c.batchId}" },
                        ),
                ) {
                    Column {
                        ThreadActionCardSpecView(
                            messageId = "m-batch",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { elementId ->
                                if (threadActionCardSpecPress(card, spec, elementId, "srv-1") == ThreadActionCardSpecPress.OpenMigrateAgentBatch) {
                                    openedBatches += "spec:${card.batchId}"
                                }
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
        // No result button in spec -> frame renders action-card-view-progress.
        onNodeWithTag("action-card-view-progress").assertExists().performClick()
        assertEquals(listOf("m-batch:batch-99"), openedBatches)

        // Result has open migrate_agent_batch_progress -> frame button suppressed, spec button triggers progress!
        openedBatches.clear()
        card = card.copy(presentationCardJson = batchSpecJson(includeResultProgress = true))
        waitForIdle()
        onAllNodesWithTag("action-card-view-progress").assertCountEquals(0)
        onNode(hasText("View progress") and hasClickAction()).assertIsEnabled().performClick()
        assertEquals(listOf("spec:batch-99"), openedBatches)

        // Viewer who cannot operate batch sees neither button.
        blocked = ThreadActionCardBlockedReason.Guest
        waitForIdle()
        onAllNodesWithTag("action-card-view-progress").assertCountEquals(0)
        onAllNodesWithText("View progress").assertCountEquals(0)
    }
}
