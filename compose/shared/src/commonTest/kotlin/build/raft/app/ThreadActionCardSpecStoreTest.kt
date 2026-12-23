package build.raft.app

import build.raft.app.data.ACTION_CARD_OPEN_IN_WEB_LABEL
import build.raft.app.data.parseSharedSecondFactorStepUpRequired
import build.raft.app.data.SecondFactorWebStepUp
import build.raft.app.data.SecondFactorPasskeyOptionsResult
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.EXTERNAL_AGENT_CARD_STEP_UP_ACTION
import build.raft.app.data.AppWebStepUpStartResult
import build.raft.app.data.AppWebStepUpStartBody
import build.raft.app.data.AppWebStepUpPkce
import build.raft.app.data.AppWebStepUpPendingStore
import build.raft.app.data.AppWebStepUpCompleteResult
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardFormIssueCode
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecNavigateTarget
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.InstallMarketplaceAppActionCardType
import build.raft.app.data.PlanUpgradeActionCardType
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ScreenError
import build.raft.app.data.SecondFactorStepUpAnswer
import build.raft.app.data.SecondFactorStepUpChallenge
import build.raft.app.data.SecondFactorStepUpCoordinator
import build.raft.app.data.SecondFactorStepUpIntent
import build.raft.app.data.SecondFactorStepUpResult
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.actionCardFormIssue
import build.raft.app.data.expiredAsOf
import build.raft.app.data.isQuestionCardPastDeadline
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.stripActionCardSpec
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.thread.ActionCardExecuteStepUpActions
import build.raft.app.thread.ActionCardFormDraft
import build.raft.app.thread.RaftMessageLink
import build.raft.app.thread.ThreadActionCardSpecEffect
import build.raft.app.thread.ThreadActionCardSpecError
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.RecordingRaftHaptics
import build.raft.app.thread.actionCardFormDraftKey
import build.raft.app.thread.actionCardSpecLinkNavigable
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.actionCardTargetOnViewerServer
import build.raft.app.thread.dispatch
import build.raft.app.thread.forgetActionCardFormDrafts
import build.raft.app.thread.parseRaftMessageLink
import build.raft.app.thread.readActionCardFormDraft
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.app.thread.withUpgradeButtonsLabelled
import build.raft.app.thread.writeActionCardFormDraft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

/** A4: which card renders, where a Button goes, and the store that runs execute / confirm / form. */
class ThreadActionCardSpecStoreTest {
    private fun msg(text: String) = """{"key":"actionCard.test.${text.filter(Char::isLetter).lowercase()}","text":{"en":"$text"}}"""

    /** A card with up to two Buttons (the catalog's limit), a confirm `sure` and a form `details`. */
    private fun cardJson(vararg buttons: Pair<String, String>): String {
        val elements =
            buttons.joinToString(",") { (id, action) ->
                val disabled = if (id.startsWith("off")) ""","disabledReason":${msg("Not now")}""" else ""
                """"$id":{"type":"Button","props":{"label":${msg(id)},"emphasis":"${if (id == "danger") "destructive" else "secondary"}","action":$action$disabled}}"""
            }
        return """
            {"catalog":"action-card.v1","title":${msg("Card")},
             "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[${buttons.joinToString(",") { "\"${it.first}\"" }}]},$elements}},
             "confirms":{"sure":{"title":${msg("Sure")},"confirmLabel":${msg("Yes")},"spec":{"root":"t","elements":{"t":{"type":"Text","props":{"text":"It is public."}}}}}},
             "forms":{"details":{"title":${msg("Details")},"submitLabel":${msg("Send")},
               "fields":[{"type":"TextInput","name":"title","label":${msg("Title")},"required":true,"maxLength":50,"default":"Hello"},
                         {"type":"Toggle","name":"urgent","label":${msg("Urgent")}}]}}}
        """.trimIndent()
    }

    private fun spec(vararg buttons: Pair<String, String>): ActionCardSpecCard =
        stripActionCardSpec(assertNotNull(parseActionCardSpec(Json.parseToJsonElement(cardJson(*buttons)))), RAFT_APP_ACTION_CARD_CAPABILITIES)!!

    private val execute = """{"kind":"execute"}"""
    private val confirmed = """{"kind":"execute","confirm":"sure"}"""
    private val form = """{"kind":"open_form","form":"details"}"""

    private fun card(type: String = "channel:create", state: String = "prepared", version: Int = 3, spec: String? = null) =
        ThreadActionCard(type = type, state = state, confirmationVersion = version, presentationCardJson = spec)

    private class Harness(scope: TestScope, stepUp: SecondFactorStepUpCoordinator? = null) {
        val calls = mutableListOf<Triple<String, Int?, ExecuteActionFormBody?>>()
        val answers = ArrayDeque<CompletableDeferred<DataResult<ActionCardExecuteOutcome>>>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val opened = mutableListOf<String>()
        var approvals = 0
        val haptics = RecordingRaftHaptics()
        val store =
            ThreadActionCardSpecStore(
                scope = scope.backgroundScope,
                execute = { messageId, card, form ->
                    calls += Triple(messageId, card.confirmationVersion, form)
                    answers.removeFirst().await()
                },
                applyCard = { messageId, card -> applied += messageId to card },
                loadWebUrl = { "https://staging.raft.example" },
                openInBrowser = { url -> opened += url },
                stepUp = stepUp,
                onApproved = { approvals++ },
                haptics = haptics,
            )

        fun answer(result: DataResult<ActionCardExecuteOutcome>) = CompletableDeferred<DataResult<ActionCardExecuteOutcome>>().also {
            it.complete(result)
            answers += it
        }
    }

    @Test
    fun theSpecCardRendersForAReadableCardWithoutATypedOnlyType() {
        val withSpec = card(spec = cardJson("go" to execute, "up" to """{"kind":"open","intent":"upgrade_dialog"}"""))
        // The stripped spec; `upgrade_dialog` belongs to `plan:upgrade`, so on `channel:create` that Button opens in web.
        val rendered = assertNotNull(withSpec.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = true))
        val up = rendered.spec.element("up") as ActionCardSpecButton
        assertEquals(ActionCardSpecAction.OpenInWeb to ACTION_CARD_OPEN_IN_WEB_LABEL, up.action to up.label)
        assertEquals(ActionCardSpecAction.Execute(), (rendered.spec.element("go") as ActionCardSpecButton).action)
        // No spec or an unreadable one: view-only fallback (UnknownActionCard).
        assertNull(card().actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertNull(card(spec = cardJson("go" to execute).replace("action-card.v1", "action-card.v9")).actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        // D5: every type with a readable spec renders from its spec, including integration:connect_mcp and install_marketplace_app.
        assertNotNull(
            card(type = ConnectMcpActionCardType, spec = cardJson("go" to execute))
                .actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES),
        )
        assertNotNull(
            card(type = InstallMarketplaceAppActionCardType, spec = cardJson("install" to confirmed))
                .actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES),
        )
    }

    @Test
    fun aPressGoesToTheStoreTheTypedPathOrALink() {
        val navigate = """{"kind":"navigate","target":{"kind":"agent","id":"7b2e8f3a-0c5d-4e4f-9a3b-2c3d4e5f6071"}}"""
        val url = """{"kind":"navigate","url":"https://example.com/docs"}"""
        val createChannel = """{"kind":"open","intent":"create_channel"}"""
        val cases =
            listOf(
                Triple(card(), spec("sure" to confirmed), "sure") to ThreadActionCardSpecPress.Store,
                Triple(card(), spec("go" to execute, "fill" to form), "fill") to ThreadActionCardSpecPress.Store,
                Triple(card(), spec("open" to createChannel), "open") to ThreadActionCardSpecPress.Typed,
                // An intent for another type's dialog: opened in web, as strip would.
                Triple(card(type = "agent:create"), spec("open" to createChannel), "open") to ThreadActionCardSpecPress.OpenInWeb,
                Triple(card(state = "reconfirm_required"), spec("go" to execute), "go") to ThreadActionCardSpecPress.Typed,
                Triple(card(state = "executed"), spec("go" to execute), "go") to ThreadActionCardSpecPress.Ignore,
                Triple(card(state = "frozen"), spec("go" to execute), "go") to ThreadActionCardSpecPress.Ignore,
                Triple(card(), spec("off" to execute), "off") to ThreadActionCardSpecPress.Ignore,
                Triple(card(), spec("go" to execute), "missing") to ThreadActionCardSpecPress.Ignore,
                Triple(card(state = "frozen"), spec("site" to url), "site") to ThreadActionCardSpecPress.OpenUrl("https://example.com/docs"),
                Triple(card(), spec("up" to """{"kind":"open","intent":"upgrade_dialog"}"""), "up") to ThreadActionCardSpecPress.OpenInWeb,
                Triple(card(state = "executed"), spec("nav" to navigate), "nav") to
                    ThreadActionCardSpecPress.Navigate(
                        ActionCardSpecNavigateTarget(ActionCardSpecNavigateTarget.Kind.Agent, "7b2e8f3a-0c5d-4e4f-9a3b-2c3d4e5f6071"),
                    ),
            )
        for ((input, expected) in cases) {
            val (card, spec, id) = input
            assertEquals(expected, threadActionCardSpecPress(card, spec, id, viewerServerId = "s-1"), "${card.state} $id")
        }
        // A feedback card's form (server open_form) opens the App's own feedback form on its draft, which
        // sends the version, device and diagnostics archive (Hands 7597670a had none); the server-filed
        // form sheet only while the viewing server is unknown.
        val feedbackCard = card(type = "feedback:submit")
        assertEquals(ThreadActionCardSpecPress.Typed, threadActionCardSpecPress(feedbackCard, spec("fill" to form), "fill", viewerServerId = "s-1"))
        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(feedbackCard, spec("fill" to form), "fill", viewerServerId = null))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(card(type = "feedback:submit", state = "executed"), spec("fill" to form), "fill", viewerServerId = "s-1"))
        // slock #13189: install_marketplace_app execute (with or without spec confirm) and open_form
        // always route to the native record-based install confirmation (Typed), never Store.
        val installCard = card(type = InstallMarketplaceAppActionCardType)
        assertEquals(ThreadActionCardSpecPress.Typed, threadActionCardSpecPress(installCard, spec("go" to execute), "go", viewerServerId = "s-1"))
        assertEquals(ThreadActionCardSpecPress.Typed, threadActionCardSpecPress(installCard, spec("sure" to confirmed), "sure", viewerServerId = "s-1"))
        assertEquals(ThreadActionCardSpecPress.Typed, threadActionCardSpecPress(installCard, spec("fill" to form), "fill", viewerServerId = "s-1"))
        assertEquals(
            ThreadActionCardSpecPress.Typed,
            threadActionCardSpecPress(card(type = InstallMarketplaceAppActionCardType, state = "reconfirm_required"), spec("go" to execute), "go", viewerServerId = "s-1"),
        )
        assertEquals(
            ThreadActionCardSpecPress.Ignore,
            threadActionCardSpecPress(card(type = InstallMarketplaceAppActionCardType, state = "executed"), spec("go" to execute), "go", viewerServerId = "s-1"),
        )
        assertEquals(
            ThreadActionCardSpecPress.OpenUrl("https://example.com/docs"),
            threadActionCardSpecPress(installCard, spec("site" to url), "site", viewerServerId = "s-1"),
        )
        // web isOnViewerServer: no viewer server, or a target on another server, opens nothing (its Button is disabled).
        val elsewhere = """{"kind":"navigate","target":{"kind":"agent","id":"7b2e8f3a-0c5d-4e4f-9a3b-2c3d4e5f6071","serverId":"c07d3e8f-5bac-4d9e-8f8a-718293a4b5c6"}}"""
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(card(), spec("nav" to navigate), "nav", viewerServerId = null))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(card(), spec("nav" to elsewhere), "nav", viewerServerId = "s-1"))
        val farButton = spec("nav" to elsewhere).spec.element("nav") as ActionCardSpecButton
        assertEquals(false, farButton.actionCardSpecLinkNavigable(cardSourceServerId = null, viewerServerId = "s-1"))
        assertEquals(true, farButton.actionCardSpecLinkNavigable(cardSourceServerId = null, viewerServerId = "c07d3e8f-5bac-4d9e-8f8a-718293a4b5c6"))
        // A card from another server: its targets without a serverId live there too.
        assertEquals(false, actionCardTargetOnViewerServer(ActionCardSpecNavigateTarget(ActionCardSpecNavigateTarget.Kind.Channel, "c"), "other", "s-1"))
    }

    @Test
    fun aCardDoneOrFrozenElsewhereClosesItsOpenSheetAndSaysSo() = runTest {
        val h = Harness(this)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "fill", card(), spec("fill" to form)))
        // A newer version of the same prepared card just follows along.
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", card(version = 4)))
        assertEquals(4, h.store.state.value.form?.card?.confirmationVersion)
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", card(state = "executed").copy(executedByUserName = "Ada")))
        assertNull(h.store.state.value.form)
        assertEquals(ThreadActionCardSpecEffect.AlreadyExecuted("Ada"), h.store.effects.first())

        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "sure", card(), spec("sure" to confirmed)))
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", card(state = "frozen")))
        assertNull(h.store.state.value.confirm)
        assertEquals(ThreadActionCardSpecEffect.AlreadyExecuted(null, frozen = true), h.store.effects.first())

        // While its own submit runs, the answer decides: the sheet stays.
        val pending = CompletableDeferred<DataResult<ActionCardExecuteOutcome>>().also { h.answers += it }
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "fill", card(), spec("fill" to form)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("Hi"))))
        runCurrent()
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", card(state = "executed")))
        assertEquals(true, h.store.state.value.form?.submitting)
        pending.complete(DataResult.Content(ActionCardExecuteOutcome.Executed(card(state = "executed"))))
        runCurrent()
        assertNull(h.store.state.value.form)
    }

    @Test
    fun openInWebOpensTheMessageLinkOnTheEnvironmentsWebUrlInTheBrowser() = runTest {
        val h = Harness(this)
        val link = RaftMessageLink("acme", build.raft.app.model.ConversationKind.Channel, "c0c0c0c0-0000-4000-8000-000000000001", messageId = "a0a0a0a0-0000-4000-8000-000000000001")
        h.store.dispatch(ThreadActionCardSpecIntent.OpenInWeb("m-1", link))
        runCurrent()
        assertEquals(listOf("https://staging.raft.example/s/acme/channel/c0c0c0c0-0000-4000-8000-000000000001?msg=a0a0a0a0-0000-4000-8000-000000000001"), h.opened)
        assertEquals(link, parseRaftMessageLink(h.opened.single(), "https://staging.raft.example"))
        // No link for this message (no server slug): it says so and opens nothing.
        h.store.dispatch(ThreadActionCardSpecIntent.OpenInWeb("m-2", null))
        assertEquals(ThreadActionCardSpecEffect.OpenInWebFailed, h.store.effects.first())
        assertEquals(1, h.opened.size)
    }

    @Test
    fun anExecuteRunsOncePerCardAndAppliesTheAnswer() = runTest {
        val h = Harness(this)
        val spec = spec("go" to execute)
        val executed = card(state = "executed", version = 4)
        val pending = CompletableDeferred<DataResult<ActionCardExecuteOutcome>>().also { h.answers += it }
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec))
        runCurrent()
        assertEquals("go", h.store.state.value.busyElement("m-1", typedPending = false))
        // A second tap while it runs does nothing.
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec))
        runCurrent()
        assertEquals(listOf("m-1" to 3), h.calls.map { it.first to it.second })
        assertNull(h.calls.single().third)
        pending.complete(DataResult.Content(ActionCardExecuteOutcome.Executed(executed)))
        runCurrent()
        assertEquals(listOf("m-1" to executed), h.applied)
        assertNull(h.store.state.value.busyElement("m-1", typedPending = false))
    }

    /**
     * An approver-class card (Approve Login as a spec card) refused for a fresh second step: the
     * refusal body of botiverse/slock staging 0dd599ab68 (routes/secondFactor.ts
     * `refuseUnverifiedApprover`; the card gate itself is pending contract verification).
     */
    @Test
    fun aRefusedExecuteStepsUpAndRunsOnceMoreOrStaysQuietWhenClosed() = runTest {
        val refusal =
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    secondFactorStepUp = SecondFactorStepUpChallenge(methods = listOf("totp", "backup_code")),
                )
            )
        val answers = mutableListOf<SecondFactorStepUpAnswer>()
        val stepUp = SecondFactorStepUpCoordinator(stepUp = { answers += it; SecondFactorStepUpResult.Verified() })
        val h = Harness(this, stepUp)
        val approve = card(type = "integration:approve_agent_login")
        val executed = approve.copy(state = "executed")

        // Plain execute: verify, then exactly one more execute, applied.
        h.answer(refusal)
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Executed(executed)))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", approve, spec("go" to execute)))
        runCurrent()
        assertNotNull(stepUp.state.value, "the refusal opens Verify it's you")
        stepUp.accept(SecondFactorStepUpIntent.InputChanged("123456"))
        stepUp.accept(SecondFactorStepUpIntent.Submit)
        runCurrent()
        assertEquals(2, h.calls.size)
        assertEquals(listOf("m-1" to executed), h.applied)
        assertEquals(listOf<SecondFactorStepUpAnswer>(SecondFactorStepUpAnswer.AuthenticatorCode("123456")), answers)

        // Behind a confirm, closed: nothing more runs, the sheet stays open with no error.
        h.answer(refusal)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-2", "sure", approve, spec("sure" to confirmed)))
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        stepUp.accept(SecondFactorStepUpIntent.Cancel)
        runCurrent()
        assertEquals(3, h.calls.size)
        val confirm = assertNotNull(h.store.state.value.confirm)
        assertEquals(false, confirm.submitting)
        assertNull(confirm.error)
        assertTrue(h.store.state.value.errors.isEmpty())
        assertNull(stepUp.state.value)
    }

    /**
     * iOS, legacy passkeys only: each card kind whose execute the server steps up under a key
     * (ActionCardExecuteStepUpActions, slock actionCardSecondFactor.ts) runs it under that key, so
     * "Verify it's you" offers Continue in browser and its start names the key (400
     * `invalid_action` without one). Another card's execute names none and gets no Continue in
     * browser.
     */
    @Test
    fun aStepUpCardsExecuteNamesItsKeySoTheBrowserIsOffered() = runTest {
        val refusal =
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    secondFactorStepUp =
                        parseSharedSecondFactorStepUpRequired(
                            403,
                            """{"error":"Confirm it's you with your second step before creating an agent key.","code":"second_factor_step_up_required","methods":["passkey"]}""",
                        ),
                )
            )
        val starts = mutableListOf<AppWebStepUpStartBody>()
        fun coordinator() =
            SecondFactorStepUpCoordinator(
                stepUp = { error("no code: the web verifies this sign-in") },
                passkeyOptions = { SecondFactorPasskeyOptionsResult.Refused(SecondFactorStepUpResult.PasskeyRpUnavailable("current", listOf("legacy"))) },
                nativePasskeys = true,
                passkeyRpGroup = "current",
                webStepUp =
                    SecondFactorWebStepUp(
                        start = { body ->
                            starts += body
                            AppWebStepUpStartResult.Started("r-1", "https://app.raft.build/login/app/verify?request=r-1", "2026-12-13T15:05:00Z")
                        },
                        complete = { AppWebStepUpCompleteResult.Verified },
                        returnUri = "raft://login/callback",
                        pending = AppWebStepUpPendingStore({ InMemoryRaftKeyValueStore() }, now = { 1_000L }),
                        pkce = { AppWebStepUpPkce("v".repeat(43), "c".repeat(43)) },
                        generation = { "gen-1" },
                        log = {},
                    ),
            )

        // slock actionCardSecondFactor.ts's `step_up` rows (staging 4a166d59), one by one.
        assertEquals(
            mapOf(
                AgentCreateExternalActionCardType to "agent_credential_mint",
                "integration:register_app" to "integration_app_register",
            ),
            ActionCardExecuteStepUpActions,
        )
        assertEquals("agent_credential_mint", EXTERNAL_AGENT_CARD_STEP_UP_ACTION)
        ActionCardExecuteStepUpActions.entries.forEachIndexed { index, (kind, key) ->
            starts.clear()
            val stepUp = coordinator()
            val h = Harness(this, stepUp)
            h.answer(refusal)
            h.store.dispatch(ThreadActionCardSpecIntent.Press("m-$index", "go", card(type = kind), spec("go" to execute)))
            runCurrent()
            stepUp.accept(SecondFactorStepUpIntent.Submit)
            runCurrent()
            val dialog = assertNotNull(stepUp.state.value, kind)
            assertTrue(dialog.continuesInBrowser, "$kind, legacy passkeys only: Continue in browser")
            stepUp.accept(SecondFactorStepUpIntent.ContinueInBrowser)
            runCurrent()
            assertEquals(listOf(key), starts.map { it.action }, kind)
        }

        // Any other card's execute on an older server (no `action` in 403): no Continue in browser, nothing started.
        starts.clear()
        val other = coordinator()
        val h2 = Harness(this, other)
        h2.answer(refusal)
        h2.store.dispatch(ThreadActionCardSpecIntent.Press("m-other", "go", card(type = "integration:approve_agent_login"), spec("go" to execute)))
        runCurrent()
        other.accept(SecondFactorStepUpIntent.Submit)
        runCurrent()
        val plain = assertNotNull(other.state.value)
        assertFalse(plain.continuesInBrowser)
        assertNull(plain.webStepUp)
        assertTrue(starts.isEmpty())

        // On a newer server (slock#19823), an approver card's 403 names `action: "approval"`: Continue in browser works.
        val approverRefusal =
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    secondFactorStepUp =
                        parseSharedSecondFactorStepUpRequired(
                            403,
                            """{"error":"Confirm it's you with your second step before approving this app's access.","code":"second_factor_step_up_required","action":"approval","methods":["passkey"]}""",
                        ),
                )
            )
        starts.clear()
        val approverStepUp = coordinator()
        val h3 = Harness(this, approverStepUp)
        h3.answer(approverRefusal)
        h3.store.dispatch(ThreadActionCardSpecIntent.Press("m-approver", "go", card(type = "integration:approve_agent_login"), spec("go" to execute)))
        runCurrent()
        approverStepUp.accept(SecondFactorStepUpIntent.Submit)
        runCurrent()
        val approverDialog = assertNotNull(approverStepUp.state.value)
        assertTrue(approverDialog.continuesInBrowser, "approver card with server action offers Continue in browser")
        approverStepUp.accept(SecondFactorStepUpIntent.ContinueInBrowser)
        runCurrent()
        assertEquals(listOf("approval"), starts.map { it.action })
    }

    @Test
    fun aFailedExecuteSaysWhyUnderItsCardUntilTheNextAction() = runTest {
        val h = Harness(this)
        val spec = spec("go" to execute)
        val cases =
            listOf(
                DataResult.Error(ScreenError(code = "x", serverMessage = "Channel name taken")) to ThreadActionCardSpecError.Failed("Channel name taken"),
                DataResult.Error(ScreenError(code = "x")) to ThreadActionCardSpecError.Failed(null),
                DataResult.Content(ActionCardExecuteOutcome.FormRequired("needs form")) to ThreadActionCardSpecError.FormRequired,
            )
        for ((answer, expected) in cases) {
            h.answer(answer)
            h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec))
            runCurrent()
            assertEquals(expected, h.store.state.value.errors["m-1"])
        }
        // The typed path's press clears it and is the one the frame shows busy while it is pending.
        h.store.dispatch(ThreadActionCardSpecIntent.TypedPress("m-1", "open"))
        assertNull(h.store.state.value.errors["m-1"])
        assertEquals("open", h.store.state.value.busyElement("m-1", typedPending = true))
        assertNull(h.store.state.value.busyElement("m-1", typedPending = false))
        assertTrue(h.applied.isEmpty())
    }

    /**
     * #proj-mobile #467 (Kirby, foundations/haptics): a decided card buzzes result(true) when the
     * server confirms it and the card turns submitted, never on the tap; a refusal buzzes
     * result(false); someone else's earlier run and form issues stay silent.
     */
    @Test
    fun aDecidedCardBuzzesOnceWhenTheServerAnswersNeverOnTheTap() = runTest {
        val h = Harness(this)
        val pending = CompletableDeferred<DataResult<ActionCardExecuteOutcome>>().also { h.answers += it }
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec("go" to execute)))
        runCurrent()
        assertTrue(h.haptics.played.isEmpty(), "the tap itself plays nothing")
        pending.complete(DataResult.Content(ActionCardExecuteOutcome.Executed(card(state = "executed"))))
        runCurrent()
        assertEquals(listOf("result(true)"), h.haptics.played)

        // Behind a confirm: opening it plays nothing; its confirm settles it.
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Executed(card(state = "executed"))))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-2", "sure", card(), spec("sure" to confirmed)))
        assertEquals(listOf("result(true)"), h.haptics.played)
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        assertEquals(listOf("result(true)", "result(true)"), h.haptics.played)

        // A refusal after the finger left buzzes failure; someone else's earlier run does not.
        h.answer(DataResult.Error(ScreenError(code = "x")))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-3", "go", card(), spec("go" to execute)))
        runCurrent()
        h.answer(DataResult.Content(ActionCardExecuteOutcome.AlreadyExecuted(card(state = "executed"), "Already")))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-4", "go", card(), spec("go" to execute)))
        runCurrent()
        assertEquals(listOf("result(true)", "result(true)", "result(false)"), h.haptics.played)

        // A form the server sends back with issues: form validation, silent.
        h.answer(DataResult.Content(ActionCardExecuteOutcome.FormInvalid(listOf(actionCardFormIssue("title", ActionCardFormIssueCode.Conflict)), "Invalid")))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-5", "fill", card(), spec("fill" to form)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("Hi"))))
        runCurrent()
        assertEquals(listOf("result(true)", "result(true)", "result(false)"), h.haptics.played)
    }

    /** The rating prompt's `action_card_approved`: only the person's own approval that ran. */
    @Test
    fun anApprovalCountsOnlyWhenTheExecuteOrItsConfirmRan() = runTest {
        val h = Harness(this)
        val executed = DataResult.Content(ActionCardExecuteOutcome.Executed(card(state = "executed")))
        val notRun =
            listOf(
                DataResult.Error(ScreenError(code = "x")),
                DataResult.Content(ActionCardExecuteOutcome.AlreadyExecuted(card(state = "executed"), "Already")),
                DataResult.Content(ActionCardExecuteOutcome.FormRequired(null)),
            )
        for (answer in notRun) {
            h.answer(answer)
            h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec("go" to execute)))
            runCurrent()
        }
        assertEquals(0, h.approvals, "a failure, someone else's run or a refusal is not an approval")
        h.answer(executed)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec("go" to execute)))
        runCurrent()
        assertEquals(1, h.approvals)
        h.answer(executed)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-2", "sure", card(), spec("sure" to confirmed)))
        assertEquals(1, h.approvals, "opening the confirm runs nothing")
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        assertEquals(2, h.approvals)
        // An open_form sheet is data entry, not an approval.
        h.answer(executed)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-3", "fill", card(), spec("fill" to form)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("Hi"))))
        runCurrent()
        assertNull(h.store.state.value.form)
        assertEquals(2, h.approvals)
    }

    @Test
    fun aConfirmExecutesOnlyFromItsSheetWithTheLiveCard() = runTest {
        val h = Harness(this)
        val spec = spec("danger" to confirmed)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "danger", card(), spec))
        runCurrent()
        val open = assertNotNull(h.store.state.value.confirm)
        assertEquals(true to "Sure", open.destructive to open.confirm.title.text["en"])
        assertTrue(h.calls.isEmpty())
        // Closing runs nothing.
        h.store.dispatch(ThreadActionCardSpecIntent.DismissConfirm)
        assertNull(h.store.state.value.confirm)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "danger", card(), spec))
        // The card moved on (realtime): the confirm executes against the new version.
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", card(version = 5)))
        h.answer(DataResult.Error(ScreenError(code = "x", serverMessage = "Try later")))
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        assertEquals(5, h.calls.single().second)
        val failed = assertNotNull(h.store.state.value.confirm)
        assertEquals(false to ThreadActionCardSpecError.Failed("Try later"), failed.submitting to failed.error)
        val executed = card(state = "executed")
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Executed(executed)))
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        assertNull(h.store.state.value.confirm)
        assertEquals(listOf("m-1" to executed), h.applied)
    }

    @Test
    fun aFormSubmitsItsValuesAndShowsWhatTheServerSays() = runTest {
        val h = Harness(this)
        val spec = spec("fill" to form)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "fill", card(), spec))
        val opened = assertNotNull(h.store.state.value.form)
        assertEquals(
            mapOf("title" to ActionCardFormValue.Text("Hello"), "urgent" to ActionCardFormValue.Toggle(false)),
            opened.values,
        )
        val values = mapOf("title" to ActionCardFormValue.Text("Hi"), "urgent" to ActionCardFormValue.Toggle(true))

        // 422 FORM_INVALID: the issues under their fields, the sheet stays open with the values.
        val issue = actionCardFormIssue("title", ActionCardFormIssueCode.Conflict)
        h.answer(DataResult.Content(ActionCardExecuteOutcome.FormInvalid(listOf(issue), "Invalid", "4bf92f3577b34da6a3ce929d0e0e4736")))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        assertEquals(ExecuteActionFormBody(id = "details", values = values), h.calls.single().third)
        val invalid = assertNotNull(h.store.state.value.form)
        assertEquals(Triple(listOf(issue), values, false), Triple(invalid.issues, invalid.values, invalid.submitting))
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", invalid.issuesTraceId, "the 422's trace id, shown once under its issues")

        // 422 FORM_REQUIRED: the refresh hint in the banner.
        h.answer(DataResult.Content(ActionCardExecuteOutcome.FormRequired(null)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        assertEquals(ThreadActionCardSpecError.FormRequired, h.store.state.value.form?.error)
        assertNull(h.store.state.value.form?.issuesTraceId, "another refusal drops the 422's trace id with its issues")

        // 409 ALREADY_EXECUTED: the card as it now is, the sheet closes and says who.
        val done = card(state = "executed").copy(executedByUserName = "Ada")
        h.answer(DataResult.Content(ActionCardExecuteOutcome.AlreadyExecuted(done, "Already")))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        assertNull(h.store.state.value.form)
        assertEquals(listOf("m-1" to done), h.applied)
        assertEquals(ThreadActionCardSpecEffect.AlreadyExecuted("Ada"), h.store.effects.first())
    }

    /** botiverse/slock 7799cc436: the feedback limit's 429 keeps the sheet, its values and a prepared card. */
    @Test
    fun aFeedbackRateLimitKeepsTheSheetAndItsValuesAndLetsTheSubmitRunAgain() = runTest {
        val h = Harness(this)
        val spec = spec("fill" to form)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "fill", card(type = "feedback:submit"), spec))
        val values = mapOf("title" to ActionCardFormValue.Text("The export button does nothing"), "urgent" to ActionCardFormValue.Toggle(true))
        h.answer(
            DataResult.Error(
                ScreenError(
                    code = "action_execute_contract_mismatch",
                    retryable = false,
                    serverMessage = "Too many feedback submissions. Please try again later.",
                    serverCode = "feedback_rate_limited",
                    retryAfterSeconds = 1800,
                ),
            ),
        )
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        val limited = assertNotNull(h.store.state.value.form)
        assertEquals(values, limited.values)
        assertEquals(false, limited.submitting)
        assertEquals(ThreadActionCardSpecError.FeedbackRateLimited(1800), limited.error)
        assertEquals("prepared", limited.card.state)
        assertTrue(h.applied.isEmpty())

        // Any other refusal keeps the sheet and values too, with the server's words.
        h.answer(DataResult.Error(ScreenError(code = "x", serverMessage = "Hands is down")))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        val failed = assertNotNull(h.store.state.value.form)
        assertEquals(Triple(values, false, ThreadActionCardSpecError.Failed("Hands is down")), Triple(failed.values, failed.submitting, failed.error))

        // The same Submit runs again once the wait is over.
        val executed = card(type = "feedback:submit", state = "executed")
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Executed(executed)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        assertEquals(3, h.calls.size)
        assertNull(h.store.state.value.form)
        assertEquals(listOf("m-1" to executed), h.applied)
    }

    @Test
    fun formDraftsClearWhenFormSubmitsOrCardEnds() = runTest {
        forgetActionCardFormDrafts()
        try {
            val h = Harness(this)
            val spec = spec("fill" to form)
            val key1 = assertNotNull(actionCardFormDraftKey("user-1", "m-draft-1", "details"))
            val key2 = assertNotNull(actionCardFormDraftKey("user-1", "m-draft-2", "details"))
            writeActionCardFormDraft(key1, ActionCardFormDraft(page = 0, values = mapOf("title" to ActionCardFormValue.Text("Draft 1"))))
            writeActionCardFormDraft(key2, ActionCardFormDraft(page = 0, values = mapOf("title" to ActionCardFormValue.Text("Draft 2"))))

            // Successful submit clears the submitted card's drafts and keeps other cards' drafts.
            h.store.dispatch(ThreadActionCardSpecIntent.Press("m-draft-1", "fill", card(), spec))
            h.answer(DataResult.Content(ActionCardExecuteOutcome.Executed(card(state = "executed"))))
            h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("Sent"))))
            runCurrent()
            assertNull(readActionCardFormDraft(key1))
            assertNotNull(readActionCardFormDraft(key2))

            // Realtime end (executed/expired/withdrawn) clears that card's drafts too.
            h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-draft-2", card(state = "expired")))
            assertNull(readActionCardFormDraft(key2))
        } finally {
            forgetActionCardFormDrafts()
        }
    }

    @Test
    fun planUpgradeCardOpensNativeUpgradeDialogWhenOffersUpgradeAndViewPlanOnIos() {
        assertTrue(ActionCardSpecIntent.UpgradeDialog.capability in RAFT_APP_ACTION_CARD_CAPABILITIES)

        val historyUpgrade = """{"kind":"open","intent":"upgrade_dialog","gate":"history_30d"}"""
        val noGateUpgrade = """{"kind":"open","intent":"upgrade_dialog"}"""
        val unknownGateUpgrade = """{"kind":"open","intent":"upgrade_dialog","gate":"future_gate_v2"}"""
        val seatGateUpgrade = """{"kind":"open","intent":"upgrade_dialog","gate":"seat_limit_invite"}"""

        // Android / Compose Desktop (offersUpgrade = true): plan:upgrade keeps its Upgrade button and routes to native dialog.
        val upgradeCard = card(type = PlanUpgradeActionCardType, spec = cardJson("up" to historyUpgrade))
        val renderedDesktopOrAndroid = assertNotNull(upgradeCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = true))
        val upBtn = renderedDesktopOrAndroid.spec.element("up") as ActionCardSpecButton
        assertEquals(ActionCardSpecAction.Open(ActionCardSpecIntent.UpgradeDialog, gate = "history_30d"), upBtn.action)
        assertEquals("up", upBtn.label.text["en"])
        assertEquals(
            ThreadActionCardSpecPress.OpenUpgradeDialog(RaftUpgradeGate.History30d),
            threadActionCardSpecPress(upgradeCard, renderedDesktopOrAndroid, "up", viewerServerId = "s-1", offersUpgrade = true),
        )

        // Missing, unknown, or seat-limit gate falls back to RaftUpgradeGate.General.
        for (rawAction in listOf(noGateUpgrade, unknownGateUpgrade, seatGateUpgrade)) {
            val c = card(type = PlanUpgradeActionCardType, spec = cardJson("up" to rawAction))
            val rendered = assertNotNull(c.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = true))
            assertEquals(
                ThreadActionCardSpecPress.OpenUpgradeDialog(RaftUpgradeGate.General),
                threadActionCardSpecPress(c, rendered, "up", viewerServerId = "s-1", offersUpgrade = true),
                rawAction,
            )
        }

        // Done, frozen, or expired plan:upgrade card ignores presses when offersUpgrade = true.
        for (endedState in listOf("executed", "frozen", "expired")) {
            val ended = card(type = PlanUpgradeActionCardType, state = endedState, spec = cardJson("up" to historyUpgrade))
            assertEquals(
                ThreadActionCardSpecPress.Ignore,
                threadActionCardSpecPress(ended, renderedDesktopOrAndroid, "up", viewerServerId = "s-1", offersUpgrade = true),
                endedState,
            )
        }

        // iOS (offersUpgrade = false): keeps "View your plan" relabeling and routes to ViewPlan (unchanged).
        val renderedIos = assertNotNull(upgradeCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = false))
        val viewPlanLabel = ActionCardSpecMsg(key = "planBilling.viewYourPlan", text = mapOf("en" to "View your plan"))
        val relabelledIos = renderedIos.withUpgradeButtonsLabelled(viewPlanLabel)
        assertEquals(viewPlanLabel, (relabelledIos.spec.element("up") as ActionCardSpecButton).label)
        assertEquals(
            ThreadActionCardSpecPress.ViewPlan,
            threadActionCardSpecPress(upgradeCard, relabelledIos, "up", viewerServerId = "s-1", offersUpgrade = false),
        )

        // Non-plan:upgrade cards still strip intent.upgrade_dialog to OpenInWeb.
        for (otherType in listOf("channel:create", "agent:create")) {
            val other = card(type = otherType, spec = cardJson("up" to historyUpgrade))
            val stripped = assertNotNull(other.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, offersUpgrade = true))
            val strippedBtn = stripped.spec.element("up") as ActionCardSpecButton
            assertEquals(ActionCardSpecAction.OpenInWeb to ACTION_CARD_OPEN_IN_WEB_LABEL, strippedBtn.action to strippedBtn.label, otherType)
            // Even with an unstripped Open(UpgradeDialog) spec, pressing on a non-plan:upgrade type falls back to OpenInWeb.
            assertEquals(
                ThreadActionCardSpecPress.OpenInWeb,
                threadActionCardSpecPress(other, renderedDesktopOrAndroid, "up", viewerServerId = "s-1", offersUpgrade = true),
                otherType,
            )
        }
    }

    /** Soft expiry (slock #18039 / #triage:#763): prepared `question:ask` past `expiresAt` stays answerable and keeps its draft. */
    @Test
    fun softExpiredQuestionCardStaysAnswerableWhileStoredExpiredAndNonQuestionCardsStayBlocked() = runTest {
        forgetActionCardFormDrafts()
        try {
            val deadline = "2026-12-05T10:00:00.000Z"
            val after = assertNotNull(parseRaftTimestampEpochMillisOrNull(deadline)) + 60_000L
            val calls = mutableListOf<Triple<String, Int?, ExecuteActionFormBody?>>()
            val answers = ArrayDeque<DataResult<ActionCardExecuteOutcome>>()
            val applied = mutableListOf<Pair<String, ThreadActionCard>>()
            val store =
                ThreadActionCardSpecStore(
                    scope = backgroundScope,
                    execute = { messageId, card, form ->
                        calls += Triple(messageId, card.confirmationVersion, form)
                        answers.removeFirst()
                    },
                    applyCard = { messageId, card -> applied += messageId to card },
                    nowMillis = { after },
                )

            val questionSpec = spec("fill" to form)
            val softExpiredQuestion =
                ThreadActionCard(
                    type = "question:ask",
                    state = "prepared",
                    confirmationVersion = 3,
                    expiresAt = deadline,
                )
            assertTrue(softExpiredQuestion.isQuestionCardPastDeadline(after))
            assertEquals(
                ThreadActionCardSpecPress.Store,
                threadActionCardSpecPress(softExpiredQuestion.expiredAsOf(after), questionSpec, "fill", viewerServerId = "s-1"),
            )

            // 1. Soft-expired question:ask keeps inline draft and submits inline form normally.
            val inlineChoice = mapOf<String, ActionCardFormValue>("db" to ActionCardFormValue.Choice(listOf("postgres")))
            store.dispatch(ThreadActionCardSpecIntent.InlineValuesChanged("m-q-inline", inlineChoice))
            assertEquals(inlineChoice, store.state.value.slice("m-q-inline").inlineValues)
            val answered = softExpiredQuestion.copy(state = "executed")
            answers += DataResult.Content(ActionCardExecuteOutcome.Executed(answered))
            store.dispatch(ThreadActionCardSpecIntent.SubmitInlineForm("m-q-inline", softExpiredQuestion, "answers", "fill", inlineChoice))
            runCurrent()
            assertEquals(1, calls.size)
            assertEquals(ExecuteActionFormBody("answers", inlineChoice), calls.single().third)
            assertEquals(listOf("m-q-inline" to answered), applied)

            // 2. Soft-expired question:ask opens form sheet and submits without dropping its form draft prematurely.
            val draftKey = assertNotNull(actionCardFormDraftKey("user-1", "m-q-sheet", "details"))
            writeActionCardFormDraft(draftKey, ActionCardFormDraft(page = 0, values = mapOf("title" to ActionCardFormValue.Text("Late answer"))))
            store.dispatch(ThreadActionCardSpecIntent.Press("m-q-sheet", "fill", softExpiredQuestion, questionSpec))
            assertNotNull(store.state.value.form)
            assertNotNull(readActionCardFormDraft(draftKey))
            answers += DataResult.Content(ActionCardExecuteOutcome.Executed(answered))
            store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("Late answer"))))
            runCurrent()
            assertEquals(2, calls.size)
            assertNull(store.state.value.form)
            assertNull(readActionCardFormDraft(draftKey))

            // 3. Stored state == "expired" question:ask is still hard-ended: press ignored, inline submit blocked and draft cleared.
            val hardExpiredQuestion = softExpiredQuestion.copy(state = "expired")
            assertFalse(hardExpiredQuestion.isQuestionCardPastDeadline(after))
            assertEquals(
                ThreadActionCardSpecPress.Ignore,
                threadActionCardSpecPress(hardExpiredQuestion.expiredAsOf(after), questionSpec, "fill", viewerServerId = "s-1"),
            )
            store.dispatch(ThreadActionCardSpecIntent.InlineValuesChanged("m-q-hard", inlineChoice))
            store.dispatch(ThreadActionCardSpecIntent.Press("m-q-hard", "fill", hardExpiredQuestion, questionSpec))
            assertNull(store.state.value.form)
            store.dispatch(ThreadActionCardSpecIntent.SubmitInlineForm("m-q-hard", hardExpiredQuestion, "answers", "fill", inlineChoice))
            runCurrent()
            assertEquals(2, calls.size)
            assertNull(store.state.value.slice("m-q-hard").inlineValues)

            // 4. Non-question:ask card past expiresAt is still hard-ended: press ignored and submit blocked.
            val expiredChannel =
                ThreadActionCard(
                    type = "channel:create",
                    state = "prepared",
                    confirmationVersion = 3,
                    expiresAt = deadline,
                )
            assertEquals(
                ThreadActionCardSpecPress.Ignore,
                threadActionCardSpecPress(expiredChannel.expiredAsOf(after), questionSpec, "fill", viewerServerId = "s-1"),
            )
            store.dispatch(ThreadActionCardSpecIntent.Press("m-ch", "fill", expiredChannel, questionSpec))
            assertNull(store.state.value.form)
            assertEquals(2, calls.size)
        } finally {
            forgetActionCardFormDrafts()
        }
    }

    @Test
    fun ended409RedrawsCardAndClosesOpenConfirmOrFormWithoutErrorOrApproval() = runTest {
        val h = Harness(this)

        // Direct execute hits 409 CARD_WITHDRAWN: redraws withdrawn card, no error, no approval.
        val withdrawn = card(state = "withdrawn")
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Ended(withdrawn, "The agent withdrew this card")))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "run", card(), spec("run" to execute)))
        runCurrent()
        assertEquals(listOf("m-1" to withdrawn), h.applied)
        assertNull(h.store.state.value.errors["m-1"])
        assertEquals(0, h.approvals)

        // Form submit hits 409 CARD_CLOSED: applies closed card and closes sheet without error or AlreadyExecuted toast.
        val closed = card(state = "closed").copy(closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-2", "fill", card(), spec("fill" to form)))
        assertNotNull(h.store.state.value.form)
        h.answer(DataResult.Content(ActionCardExecuteOutcome.Ended(closed, "This card was closed")))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(mapOf("title" to ActionCardFormValue.Text("hi"))))
        runCurrent()
        assertNull(h.store.state.value.form)
        assertEquals("m-2" to closed, h.applied.last())
        assertEquals(0, h.approvals)

        // Live cardUpdated to withdrawn closes open confirm sheet cleanly.
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-3", "confirm-run", card(), spec("confirm-run" to confirmed)))
        assertNotNull(h.store.state.value.confirm)
        h.store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-3", withdrawn))
        assertNull(h.store.state.value.confirm)
    }
}
