package build.raft.app

import build.raft.app.data.APP_LINK_CARD_BASE_CAPABILITIES
import build.raft.app.data.APP_LINK_CARD_FORM_CAPABILITY
import build.raft.app.data.APP_LINK_CARD_READ_CAPABILITIES
import build.raft.app.data.APP_LINK_CARD_SECRET_INPUT_CAPABILITY
import build.raft.app.data.AppLinkActionDescription
import build.raft.app.data.AppLinkActionResult
import build.raft.app.data.AppLinkApp
import build.raft.app.data.AppLinkBlockCard
import build.raft.app.data.AppLinkExecuted
import build.raft.app.data.AppLinkPrepared
import build.raft.app.data.AppLinkResult
import build.raft.app.data.CardStack
import build.raft.app.data.MESSAGE_CARD_READ_CAPABILITIES
import build.raft.app.data.RaftAppCardEncryptionKey
import build.raft.app.data.RaftAppLinkCardV2
import build.raft.app.data.RaftLinkCardButtonAction
import build.raft.app.data.RaftLinkCardButtonVariant
import build.raft.app.data.RaftLinkCardSealTo
import build.raft.app.data.RaftLinkCardV2Element
import build.raft.app.data.RaftMessageCardForm
import build.raft.app.data.RaftMessageCardFormField
import build.raft.app.data.parseAppLinkCardReadAnswer
import build.raft.app.data.parseAppLinkPrepareAnswer
import build.raft.app.thread.ThreadAppLinkCardActionHost
import build.raft.app.thread.ThreadAppLinkCardPress
import build.raft.designsystem.components.RaftToastIntent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * RFC 076 §18 tests for forms on link-card execute buttons:
 * - Split capability lists staying within pre-RFC-076-§18 servers' 16-name limit
 * - Strict parsing of `form`, `app.encryption_key`, `app.client_key`, `actions[].handle_exp`, `card_revision`
 * - Hiding unrunnable SecretInput buttons lacking seal material
 * - Confirm flow: single re-read + seal, silent re-prepare on expired dialog with matching description,
 *   stay-open with restored secrets on changed description or transient read/prepare failure,
 *   and fail-closed close + clear on revision/key/form change or 410/refused.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkCardFormSupportTest {
    private val url = "https://vault.example.test/key-requests/req-1"
    private val secretMarker = "sk-link-card-secret-marker-991"
    private val keyA =
        RaftAppCardEncryptionKey(
            kid = "vault-2026-12-a",
            x = "_dsSyV6Maib6vDmb1MLPu-31qcVvNkbxUpWAfDnOGcA",
            y = "kIEVAwl4P1JF6_ondOiBCJDqXAD0wAM-xXM8OvfmmMM",
        )
    private val keyB =
        RaftAppCardEncryptionKey(
            kid = "vault-2026-12-b",
            x = "CqGCUqeePcCjakLbGfDmQ0-amywdywBRz3dQ1nLcQmQ",
            y = "oCifOChZnB6utMFEKdG4N3qziepsYEDSm3i9EzV3HrM",
        )
    private val secretForm =
        RaftMessageCardForm(
            listOf(
                RaftMessageCardFormField.TextInput("note", "Note"),
                RaftMessageCardFormField.SecretInput("value", "Key value", required = true),
            ),
        )

    private fun encKeyJson(key: RaftAppCardEncryptionKey): String =
        """{"kty":"EC","crv":"P-256","use":"enc","alg":"ECDH-ES","kid":"${key.kid}","x":"${key.x}","y":"${key.y}"}"""

    private fun makeLinkCard(
        action: RaftLinkCardButtonAction.Execute,
        handle: String = "h-link-1",
        cardRevision: String = "cr-1",
        businessRevision: String = "br-1",
        sealTo: RaftLinkCardSealTo? = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = cardRevision),
        readAtMillis: Long = 1_000_000L,
    ): Pair<AppLinkResult.Card, RaftLinkCardV2Element.Button> {
        val button = RaftLinkCardV2Element.Button("Add key", RaftLinkCardButtonVariant.Default, action)
        val card =
            AppLinkResult.Card(
                url = url,
                app = AppLinkApp("Vault", null),
                title = "Add key",
                block =
                    AppLinkBlockCard(
                        title = "Add key",
                        card = RaftAppLinkCardV2("root", mapOf("root" to CardStack(children = listOf("save")), "save" to button)),
                        businessRevision = businessRevision,
                    ),
                chip = false,
                handles = mapOf(action.actionId to handle),
                readAtMillis = readAtMillis,
                cardRevision = cardRevision,
                sealsTo = sealTo?.let { mapOf(action.actionId to it) }.orEmpty(),
                forms = action.form?.let { mapOf(action.actionId to it) }.orEmpty(),
            )
        return card to button
    }

    @Test
    fun `capability lists stay split and within the 16-capability server cap`() {
        assertEquals(12, APP_LINK_CARD_BASE_CAPABILITIES.size)
        assertEquals(14, APP_LINK_CARD_READ_CAPABILITIES.size)
        assertTrue(APP_LINK_CARD_READ_CAPABILITIES.size <= 16)
        assertTrue(APP_LINK_CARD_FORM_CAPABILITY in APP_LINK_CARD_READ_CAPABILITIES)
        assertTrue(APP_LINK_CARD_SECRET_INPUT_CAPABILITY in APP_LINK_CARD_READ_CAPABILITIES)
        assertFalse("card.execute.v1" in APP_LINK_CARD_READ_CAPABILITIES)
        assertFalse("card.form.v1" in APP_LINK_CARD_READ_CAPABILITIES)
        assertFalse("card.form.secret.v1" in APP_LINK_CARD_READ_CAPABILITIES)
        assertEquals(15, MESSAGE_CARD_READ_CAPABILITIES.size)
        assertTrue(MESSAGE_CARD_READ_CAPABILITIES.size <= 16)
        assertFalse(APP_LINK_CARD_FORM_CAPABILITY in MESSAGE_CARD_READ_CAPABILITIES)
        assertFalse(APP_LINK_CARD_SECRET_INPUT_CAPABILITY in MESSAGE_CARD_READ_CAPABILITIES)
    }

    @Test
    fun `parses v3 link card with SecretInput form and encryption key and client key and handle_exp and cardRevision`() {
        val body =
            """{
                "items": [{
                    "kind": "v3",
                    "url": "$url",
                    "app": {
                        "id": "app-vault",
                        "name": "Vault",
                        "icon": null,
                        "encryption_key": ${encKeyJson(keyA)},
                        "client_key": "vault"
                    },
                    "ticket": "t-1",
                    "actions": [{"action_id": "save", "handle": "h-save-1", "handle_exp": 1800000000}],
                    "preview": {
                        "version": 3,
                        "items": [{
                            "type": "card",
                            "placement": "block",
                            "title": "Add a key",
                            "card_revision": "rev-card-7",
                            "business_revision": "rev-biz-3",
                            "card": {
                                "root": "root",
                                "elements": {
                                    "root": {"type": "Stack", "props": {}, "children": ["btn"]},
                                    "btn": {
                                        "type": "Button",
                                        "props": {
                                            "label": "Add key",
                                            "variant": "default",
                                            "action": {
                                                "kind": "execute",
                                                "action_id": "save",
                                                "confirm": "prepare",
                                                "form": {
                                                    "fields": [
                                                        {"type": "TextInput", "id": "note", "label": "Note"},
                                                        {"type": "SecretInput", "id": "value", "label": "Key value", "required": true}
                                                    ]
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }]
                    }
                }],
                "prompts": []
            }"""
        val answer = assertNotNull(parseAppLinkCardReadAnswer(body))
        val card = assertNotNull(answer.results[url] as? AppLinkResult.Card)
        assertEquals("rev-card-7", card.cardRevision)
        assertEquals("rev-biz-3", card.claimedRevision)
        assertEquals("h-save-1", card.handles["save"])
        assertEquals(secretForm, card.forms["save"])
        val sealTo = assertNotNull(card.sealsTo["save"])
        assertEquals(keyA, sealTo.key)
        assertEquals("vault", sealTo.clientKey)
        assertEquals(1_800_000_000L, sealTo.handleExp)
        assertEquals("rev-card-7", sealTo.revision)
    }

    @Test
    fun `rejects SecretInput on undoWindowMs link-card button and drops unrunnable SecretInput without seal material`() = runTest {
        val illegalUndoBody =
            """{
                "items": [{
                    "kind": "v3",
                    "url": "$url",
                    "app": {"id": "app-vault", "name": "Vault", "icon": null},
                    "ticket": null,
                    "actions": [{"action_id": "save", "handle": "h-save-1"}],
                    "preview": {
                        "version": 3,
                        "items": [{
                            "type": "card",
                            "placement": "block",
                            "title": "Add a key",
                            "card_revision": "1",
                            "business_revision": "1",
                            "card": {
                                "root": "root",
                                "elements": {
                                    "root": {"type": "Stack", "props": {}, "children": ["btn"]},
                                    "btn": {
                                        "type": "Button",
                                        "props": {
                                            "label": "Add key",
                                            "variant": "default",
                                            "action": {
                                                "kind": "execute",
                                                "action_id": "save",
                                                "undoWindowMs": 3000,
                                                "form": {
                                                    "fields": [{"type": "SecretInput", "id": "value", "label": "Value", "required": true}]
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }]
                    }
                }],
                "prompts": []
            }"""
        val illegal = assertNotNull(parseAppLinkCardReadAnswer(illegalUndoBody))
        assertTrue(illegal.results.isEmpty())

        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val (cardWithoutSeal, button) = makeLinkCard(action, sealTo = null)
        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> error("should not prepare") },
                execute = { _, _, _ -> error("should not execute") },
                reread = { true },
                toast = {},
            )
        val press = ThreadAppLinkCardPress(card = cardWithoutSeal, actions = host, scope = this, failedText = "fail", undoLabel = "Undo", refreshFailedText = "refresh")
        assertNull(press.button(button, action))
    }

    @Test
    fun `parseAppLinkPrepareAnswer ignores prepared_action_id and read_at in descriptionWords and parses refused`() {
        val p1 =
            assertNotNull(
                (parseAppLinkPrepareAnswer(
                    200,
                    """{"prepared_action_id":"id-1","prepared_digest":"d-1","description":{"prepared_action_id":"id-1","read_at":"2026-12-25T04:00:00Z","title":"Save key","body":"For qa-v99","confirm_label":"Save","cancel_label":"Cancel","rows":[{"label":"Key","value":"qa-v99"}]}}""",
                ) as? AppLinkActionResult.Ok)?.value,
            )
        val p2 =
            assertNotNull(
                (parseAppLinkPrepareAnswer(
                    200,
                    """{"prepared_action_id":"id-2","prepared_digest":"d-2","description":{"prepared_action_id":"id-2","read_at":"2026-12-25T04:08:00Z","title":"Save key","body":"For qa-v99","confirm_label":"Save","cancel_label":"Cancel","rows":[{"label":"Key","value":"qa-v99"}]}}""",
                ) as? AppLinkActionResult.Ok)?.value,
            )
        val p3 =
            assertNotNull(
                (parseAppLinkPrepareAnswer(
                    200,
                    """{"prepared_action_id":"id-3","prepared_digest":"d-3","description":{"prepared_action_id":"id-3","read_at":"2026-12-25T04:09:00Z","title":"Save key","body":"For DIFFERENT key","confirm_label":"Save","cancel_label":"Cancel","rows":[{"label":"Key","value":"other"}]}}""",
                ) as? AppLinkActionResult.Ok)?.value,
            )
        assertEquals(p1.descriptionWords, p2.descriptionWords)
        assertNotEquals(p1.descriptionWords, p3.descriptionWords)

        val refused = parseAppLinkPrepareAnswer(200, """{"status":"refused"}""") as AppLinkActionResult.Failed
        assertTrue(refused.refused)
    }

    @Test
    fun `expired link-card form silently re-prepares when description matches and seals once for new handle`() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val initialSeal = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val freshSeal = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_400L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = initialSeal, readAtMillis = now)
        val (freshCard, _) = makeLinkCard(action, handle = "h-2", sealTo = freshSeal, readAtMillis = now + 360_000L)

        val desc = AppLinkActionDescription("Add key", body = "For qa-v99", confirmLabel = "Save", cancelLabel = "Cancel")
        val prep1 = AppLinkPrepared("p-1", "d-1", desc)
        val prep2 = AppLinkPrepared("p-2", "d-2", desc)
        val prepares = mutableListOf<String>()
        var sealedWithHandle: String? = null
        var executedHandle: String? = null
        var executedPreparedId: String? = null
        var rereads = 0

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { handle, _ ->
                    prepares += handle
                    AppLinkActionResult.Ok(if (prepares.size == 1) prep1 else prep2)
                },
                execute = { _, _, _ -> error("must use executeWithForm") },
                executeWithForm = { handle, _, prepared, _, sealed ->
                    executedHandle = handle
                    executedPreparedId = prepared?.preparedActionId
                    assertEquals("jwe-sealed", sealed)
                    AppLinkActionResult.Ok(AppLinkExecuted("op-1", "done", "Done"))
                },
                reread = { rereads += 1; true },
                held = { freshCard },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
                sealer = { _, binding, values ->
                    sealedWithHandle = binding.aud
                    assertEquals(secretMarker, values["value"])
                    "jwe-sealed"
                },
            )
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        assertNotNull(press.confirmation)

        // Advance 6 minutes past prepare (> 5 min PREPARED_FOR_MS) so dialog has expired.
        now += 6 * 60_000L
        val secrets = mutableMapOf("value" to secretMarker)
        var keptOpen = false
        press.confirm(inputs = null, secrets = secrets, onKeepOpen = { keptOpen = true })
        advanceUntilIdle()

        assertFalse(keptOpen)
        assertNull(press.confirmation)
        assertTrue(secrets.isEmpty())
        assertEquals(listOf("h-1", "h-2"), prepares)
        assertEquals("vault", sealedWithHandle)
        assertEquals("h-2", executedHandle)
        assertEquals("p-2", executedPreparedId)
        // One reread for checkLinkCardForm + one post-execute reread (no duplicate seal reread).
        assertEquals(2, rereads)
    }

    @Test
    fun `expired link-card form stays open and restores secrets when description changes then executes on second confirm`() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val initialSeal = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val freshSeal = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_400L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = initialSeal, readAtMillis = now)
        val (freshCard, _) = makeLinkCard(action, handle = "h-2", sealTo = freshSeal, readAtMillis = now + 360_000L)

        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", body = "Old details", confirmLabel = "Save", cancelLabel = "Cancel"))
        val prep2 = AppLinkPrepared("p-2", "d-2", AppLinkActionDescription("Add key", body = "New details", confirmLabel = "Save", cancelLabel = "Cancel"))
        var prepareCount = 0
        var executeCount = 0

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ ->
                    prepareCount += 1
                    AppLinkActionResult.Ok(if (prepareCount == 1) prep1 else prep2)
                },
                execute = { _, _, _ -> error("must use executeWithForm") },
                executeWithForm = { handle, _, prepared, _, _ ->
                    executeCount += 1
                    assertEquals("h-2", handle)
                    assertEquals("p-2", prepared?.preparedActionId)
                    AppLinkActionResult.Ok(AppLinkExecuted("op-1", "done", "Done"))
                },
                reread = { true },
                held = { freshCard },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
                sealer = { _, _, _ -> "jwe-sealed" },
            )
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        val openedRequestId = assertNotNull(press.confirmation).requestId

        // Expire dialog, confirm -> description changed -> stays open with restored secrets & same requestId.
        now += 6 * 60_000L
        val firstSecrets = mutableMapOf("value" to secretMarker)
        var restored: Map<String, String>? = null
        press.confirm(inputs = null, secrets = firstSecrets, onKeepOpen = { restored = HashMap(it) })
        advanceUntilIdle()

        assertEquals(0, executeCount)
        assertTrue(firstSecrets.isEmpty())
        assertEquals(mapOf("value" to secretMarker), restored)
        val updated = assertNotNull(press.confirmation)
        assertEquals(openedRequestId, updated.requestId)
        assertTrue(updated.descriptionChanged)
        assertFalse(updated.executing)
        assertEquals("New details", updated.prepared?.description?.body)

        // Second confirm sends immediately with the new handle and prepared confirmation.
        val secondSecrets = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = secondSecrets)
        advanceUntilIdle()

        assertEquals(1, executeCount)
        assertNull(press.confirmation)
        assertTrue(secondSecrets.isEmpty())
    }

    @Test
    fun `transient reread or re-prepare failure keeps link-card dialog open with restored secrets while key change closes it`() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val sealRotated = RaftLinkCardSealTo(keyB, "vault", handleExp = 2_400L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        val (rotatedCard, _) = makeLinkCard(action, handle = "h-2", sealTo = sealRotated, readAtMillis = now + 60_000L)

        var rereadSucceeds = false
        var heldCard: AppLinkResult.Card = initialCard
        var prepareShould503 = false
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ ->
                    if (prepareShould503) {
                        AppLinkActionResult.Failed("Temporary error", "server_error", outOfDate = false, httpStatus = 503)
                    } else {
                        AppLinkActionResult.Ok(prep1)
                    }
                },
                execute = { _, _, _ -> error("must not execute") },
                executeWithForm = { _, _, _, _, _ -> error("must not execute") },
                reread = { rereadSucceeds },
                held = { heldCard },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
                sealer = { _, _, _ -> error("must not seal") },
            )
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()

        // 1. Transient reread failure keeps dialog open and restores secrets.
        var restored1: Map<String, String>? = null
        val s1 = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = s1, onKeepOpen = { restored1 = HashMap(it) })
        advanceUntilIdle()
        assertNotNull(press.confirmation)
        assertFalse(press.confirmation!!.executing)
        assertEquals(mapOf("value" to secretMarker), restored1)
        assertTrue(s1.isEmpty())

        // 2. Transient 503 on expired re-prepare keeps dialog open and restores secrets.
        rereadSucceeds = true
        prepareShould503 = true
        now += 6 * 60_000L
        var restored2: Map<String, String>? = null
        val s2 = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = s2, onKeepOpen = { restored2 = HashMap(it) })
        advanceUntilIdle()
        assertNotNull(press.confirmation)
        assertFalse(press.confirmation!!.executing)
        assertEquals(mapOf("value" to secretMarker), restored2)
        assertTrue(s2.isEmpty())

        // 3. Key rotation closes dialog and drops secrets without restoring.
        heldCard = rotatedCard
        var restored3 = false
        val s3 = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = s3, onKeepOpen = { restored3 = true })
        advanceUntilIdle()
        assertNull(press.confirmation)
        assertFalse(restored3)
        assertTrue(s3.isEmpty())
    }

    @Test
    fun `cancelling or throwing during link-card form confirm always clears secrets and unlocks dialog`() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))

        // 1. Scope cancelled mid-reread -> finally clears secrets and resets executing.
        val rereadGate = CompletableDeferred<Boolean>()
        val childScope = CoroutineScope(coroutineContext + SupervisorJob())
        val cancelHost =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                execute = { _, _, _ -> error("must not execute") },
                reread = { rereadGate.await() },
                held = { initialCard },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val cancelPress =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = cancelHost,
                scope = childScope,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        assertNotNull(cancelPress.button(button, action)).onClick()
        runCurrent()
        assertNotNull(cancelPress.confirmation)

        val cancelledSecrets = mutableMapOf("value" to secretMarker)
        cancelPress.confirm(inputs = null, secrets = cancelledSecrets)
        runCurrent()
        assertTrue(cancelPress.confirmation!!.executing)
        childScope.cancel()
        runCurrent()
        assertTrue(cancelledSecrets.isEmpty())
        assertFalse(cancelPress.confirmation!!.executing)
        cancelPress.dismissConfirmation()
        assertNull(cancelPress.confirmation)

        // 2. Unexpected throw during expired re-prepare -> clears secrets and resets executing so Cancel works.
        var prepareCalls = 0
        val throwHost =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ ->
                    prepareCalls += 1
                    if (prepareCalls == 1) AppLinkActionResult.Ok(prep1) else throw IllegalStateException("boom")
                },
                execute = { _, _, _ -> error("must not execute") },
                reread = { true },
                held = { initialCard },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val throwPress =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = throwHost,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        assertNotNull(throwPress.button(button, action)).onClick()
        advanceUntilIdle()
        now += 6 * 60_000L
        val thrownSecrets = mutableMapOf("value" to secretMarker)
        throwPress.confirm(inputs = null, secrets = thrownSecrets)
        advanceUntilIdle()
        assertTrue(thrownSecrets.isEmpty())
        assertNotNull(throwPress.confirmation)
        assertFalse(throwPress.confirmation!!.executing)
        throwPress.dismissConfirmation()
        assertNull(throwPress.confirmation)
    }

    @Test
    fun confirmClearsSecretsOnConcurrentOrClosedDialogOrNullHostOrCancelledScope() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        val (card, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))
        val rereadGate = CompletableDeferred<Boolean>()
        var executeCount = 0

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                execute = { _, _, _ -> error("must use executeWithForm") },
                executeWithForm = { _, _, _, _, _ ->
                    executeCount += 1
                    AppLinkActionResult.Ok(AppLinkExecuted("op-1", "done", "Done"))
                },
                reread = { if (executeCount == 0) rereadGate.await() else true },
                held = { card },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = card,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
                sealer = { _, _, _ -> "jwe-sealed" },
            )
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        assertNotNull(press.confirmation)

        // First press is in flight; a second press sends nothing and immediately clears its secrets.
        val first = mutableMapOf("value" to secretMarker)
        val second = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = first)
        press.confirm(inputs = null, secrets = second)
        assertTrue(second.isEmpty(), "second press while executing must drop secrets immediately")

        rereadGate.complete(true)
        advanceUntilIdle()
        assertEquals(1, executeCount)
        assertTrue(first.isEmpty())
        assertNull(press.confirmation)

        // Press once dialog is gone sends nothing and clears secrets.
        val late = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = late)
        assertEquals(1, executeCount)
        assertTrue(late.isEmpty(), "late press after dialog closed must drop secrets immediately")

        // Press with null actions host (dialog cannot open) clears secrets.
        val nullHostPress =
            ThreadAppLinkCardPress(
                card = card,
                actions = null,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        val noHostSecrets = mutableMapOf("value" to secretMarker)
        nullHostPress.confirm(inputs = null, secrets = noHostSecrets)
        assertTrue(noHostSecrets.isEmpty())

        // Pre-dispatch cancellation (scope cancelled before coroutine starts) clears secrets via invokeOnCompletion
        // without ever entering confirmLinkCardForm.
        var preDispatchRereads = 0
        val preDispatchHost =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                execute = { _, _, _ -> error("must not execute") },
                reread = {
                    preDispatchRereads += 1
                    true
                },
                held = { card },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val preDispatchScope = CoroutineScope(coroutineContext + SupervisorJob())
        val preDispatchPress =
            ThreadAppLinkCardPress(
                card = card,
                actions = preDispatchHost,
                scope = preDispatchScope,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        assertNotNull(preDispatchPress.button(button, action)).onClick()
        runCurrent()
        assertNotNull(preDispatchPress.confirmation)
        val preDispatchSecrets = mutableMapOf("value" to secretMarker)
        preDispatchPress.confirm(inputs = null, secrets = preDispatchSecrets)
        preDispatchScope.cancel()
        runCurrent()
        assertEquals(0, preDispatchRereads, "pre-dispatch cancelled coroutine must not enter confirmLinkCardForm")
        assertTrue(preDispatchSecrets.isEmpty(), "pre-dispatch scope cancellation must clear secrets via invokeOnCompletion")

        // Press on an already-cancelled scope clears secrets without wedging executing=true.
        val deadScope = CoroutineScope(coroutineContext + SupervisorJob())
        val deadPress =
            ThreadAppLinkCardPress(
                card = card,
                actions = host,
                scope = deadScope,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        assertNotNull(deadPress.button(button, action)).onClick()
        runCurrent()
        assertNotNull(deadPress.confirmation)
        deadScope.cancel()
        val deadSecrets = mutableMapOf("value" to secretMarker)
        deadPress.confirm(inputs = null, secrets = deadSecrets)
        assertTrue(deadSecrets.isEmpty(), "cancelled scope must drop secrets immediately")
        assertFalse(deadPress.confirmation!!.executing)
    }

    @Test
    fun prepareRefusedRereadsCardOnceWhileBusyAndDoesNotRetryFailedReread() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        val (card, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        var prepareCalls = 0
        var rereadResult = true
        val busyDuringReread = mutableListOf<Boolean>()
        val toasts = mutableListOf<Pair<String, RaftToastIntent?>>()
        lateinit var press: ThreadAppLinkCardPress

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ ->
                    prepareCalls += 1
                    AppLinkActionResult.Failed(null, "refused", outOfDate = false, httpStatus = 200, refused = true)
                },
                execute = { _, _, _ -> error("must not execute") },
                reread = {
                    busyDuringReread += press.busy
                    rereadResult
                },
                held = { card },
                nowMillis = { now },
                toast = { toasts += it to null },
                toastWithIntent = { text, intent -> toasts += text to intent },
            )
        press =
            ThreadAppLinkCardPress(
                card = card,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh_failed",
                stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
            )

        // 1. Refused prepare: shows refused hint as Warning, rereads once while busy, does not re-prepare.
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        assertEquals(1, prepareCalls)
        assertEquals(listOf(true), busyDuringReread)
        assertEquals(listOf<Pair<String, RaftToastIntent?>>("not_carried_out" to RaftToastIntent.Warning), toasts)
        assertFalse(press.busy)
        assertNull(press.confirmation)

        // 2. Post-refusal reread fails: not retried, no extra refresh_failed toast, unlocks cleanly.
        rereadResult = false
        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        assertEquals(2, prepareCalls)
        assertEquals(listOf(true, true), busyDuringReread)
        assertEquals(
            listOf<Pair<String, RaftToastIntent?>>(
                "not_carried_out" to RaftToastIntent.Warning,
                "not_carried_out" to RaftToastIntent.Warning,
            ),
            toasts,
        )
        assertFalse(press.busy)
        assertNull(press.confirmation)
    }

    @Test
    fun prepareWithNoUsableAnswerDoesNotRereadCard() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        val (card, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        val failures =
            ArrayDeque(
                listOf(
                    AppLinkActionResult.Failed("Bad gateway", "bad_gateway", outOfDate = false, httpStatus = 502),
                    AppLinkActionResult.Failed("Rate limited", "rate_limited", outOfDate = false, httpStatus = 429),
                    AppLinkActionResult.Failed(null, null, outOfDate = false, httpStatus = null),
                ),
            )
        var rereads = 0
        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> failures.removeFirst() },
                execute = { _, _, _ -> error("must not execute") },
                reread = {
                    rereads += 1
                    true
                },
                held = { card },
                nowMillis = { now },
                toast = {},
            )
        val press =
            ThreadAppLinkCardPress(
                card = card,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh_failed",
            )
        repeat(3) {
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            assertFalse(press.busy)
            assertNull(press.confirmation)
        }
        assertEquals(0, rereads)
    }

    @Test
    fun expiredLinkCardFormRePrepareRefusedClearsSecretsBeforeRereadingOnceWhileBusy() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val seal1 = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val seal2 = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_400L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = seal1, readAtMillis = now)
        val (freshCard, _) = makeLinkCard(action, handle = "h-2", sealTo = seal2, readAtMillis = now + 360_000L)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))
        var prepareCalls = 0
        var executeCalls = 0
        val toasts = mutableListOf<String>()
        val secrets = mutableMapOf("value" to secretMarker)
        val secretSizesDuringReread = mutableListOf<Int>()
        val busyDuringReread = mutableListOf<Boolean>()
        val confirmOpenDuringReread = mutableListOf<Boolean>()
        lateinit var press: ThreadAppLinkCardPress

        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ ->
                    prepareCalls += 1
                    if (prepareCalls == 1) {
                        AppLinkActionResult.Ok(prep1)
                    } else {
                        AppLinkActionResult.Failed(null, "refused", outOfDate = false, httpStatus = 200, refused = true)
                    }
                },
                execute = { _, _, _ -> error("must not execute") },
                executeWithForm = { _, _, _, _, _ ->
                    executeCalls += 1
                    AppLinkActionResult.Ok(AppLinkExecuted("op-1", "done", "Done"))
                },
                reread = {
                    secretSizesDuringReread += secrets.size
                    busyDuringReread += press.busy
                    confirmOpenDuringReread += (press.confirmation != null)
                    true
                },
                held = { freshCard },
                nowMillis = { now },
                toast = { toasts += it },
                toastWithIntent = { text, _ -> toasts += text },
                viewerKey = "user-1:server-1",
            )
        press =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh_failed",
                stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
                sealer = { _, _, _ -> error("must not seal on refusal") },
            )

        assertNotNull(press.button(button, action)).onClick()
        advanceUntilIdle()
        assertNotNull(press.confirmation)

        now += 6 * 60_000L
        var keptOpen = false
        press.confirm(inputs = null, secrets = secrets, onKeepOpen = { keptOpen = true })
        advanceUntilIdle()

        assertFalse(keptOpen)
        assertEquals(0, executeCalls)
        assertEquals(listOf(1, 0), secretSizesDuringReread, "secrets must be dropped before the post-refusal reread")
        assertEquals(listOf(true, true), busyDuringReread, "card must stay busy across check reread and post-refusal reread")
        assertEquals(listOf(true, false), confirmOpenDuringReread, "dialog closes before post-refusal reread")
        assertEquals(listOf("not_carried_out"), toasts)
        assertTrue(secrets.isEmpty())
        assertFalse(press.busy)
        assertNull(press.confirmation)
    }

    @Test
    fun expiredLinkCardFormRePrepare410ClearsSecretsBeforeRereadingAndExecuteRefusedRereadsOnce() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        var now = 1_000_000L
        val seal1 = RaftLinkCardSealTo(keyA, "vault", handleExp = 1_600L, revision = "cr-1")
        val seal2 = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_400L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = seal1, readAtMillis = now)
        val (freshCard, _) = makeLinkCard(action, handle = "h-2", sealTo = seal2, readAtMillis = now + 360_000L)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))

        // 1. Expired re-prepare returns 410 (outOfDate): secrets cleared BEFORE post-410 reread.
        run {
            var prepareCalls = 0
            val secrets = mutableMapOf("value" to secretMarker)
            val secretSizesDuringReread = mutableListOf<Int>()
            val busyDuringReread = mutableListOf<Boolean>()
            lateinit var press: ThreadAppLinkCardPress

            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ ->
                        prepareCalls += 1
                        if (prepareCalls == 1) {
                            AppLinkActionResult.Ok(prep1)
                        } else {
                            AppLinkActionResult.Failed("Out of date", "stale", outOfDate = true, httpStatus = 410)
                        }
                    },
                    execute = { _, _, _ -> error("must not execute") },
                    reread = {
                        secretSizesDuringReread += secrets.size
                        busyDuringReread += press.busy
                        true
                    },
                    held = { freshCard },
                    nowMillis = { now },
                    toast = {},
                    viewerKey = "user-1:server-1",
                )
            press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh_failed",
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            now += 6 * 60_000L
            press.confirm(inputs = null, secrets = secrets)
            advanceUntilIdle()

            assertEquals(listOf(1, 0), secretSizesDuringReread, "secrets must be cleared before post-410 reread")
            assertEquals(listOf(true, true), busyDuringReread)
            assertFalse(press.busy)
            assertNull(press.confirmation)
        }

        // 2. App refuses execute (`state = "refused"`): card is reread once after execute.
        run {
            val baseNow = 1_000_000L
            var rereads = 0
            var executes = 0
            val toasts = mutableListOf<String>()
            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                    execute = { _, _, _ -> error("must use executeWithForm") },
                    executeWithForm = { _, _, _, _, _ ->
                        executes += 1
                        AppLinkActionResult.Ok(AppLinkExecuted("op-1", "refused", null))
                    },
                    reread = {
                        rereads += 1
                        true
                    },
                    held = { initialCard },
                    nowMillis = { baseNow },
                    toast = { toasts += it },
                    toastWithIntent = { text, _ -> toasts += text },
                    viewerKey = "user-1:server-1",
                )
            val press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh_failed",
                    stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
                    sealer = { _, _, _ -> "jwe-sealed" },
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            val secrets = mutableMapOf("value" to secretMarker)
            press.confirm(inputs = null, secrets = secrets)
            advanceUntilIdle()

            assertEquals(1, executes)
            assertEquals(2, rereads, "one check reread before confirming, then one after execute refusal")
            assertEquals(listOf("not_carried_out"), toasts)
            assertTrue(secrets.isEmpty())
            assertFalse(press.busy)
            assertNull(press.confirmation)
        }

        // 3. Expired re-prepare returns HTTP 409 (outOfDate = false): drops secrets before rereading once while busy.
        run {
            var now = 1_000_000L
            var prepareCalls = 0
            val secrets = mutableMapOf("value" to secretMarker)
            val secretSizesDuringReread = mutableListOf<Int>()
            val busyDuringReread = mutableListOf<Boolean>()
            lateinit var press: ThreadAppLinkCardPress
            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ ->
                        prepareCalls += 1
                        if (prepareCalls == 1) AppLinkActionResult.Ok(prep1)
                        else AppLinkActionResult.Failed("conflict", null, outOfDate = false, httpStatus = 409)
                    },
                    execute = { _, _, _ -> error("must not execute") },
                    reread = {
                        secretSizesDuringReread += secrets.size
                        busyDuringReread += press.busy
                        true
                    },
                    held = { initialCard },
                    nowMillis = { now },
                    toast = {},
                    viewerKey = "user-1:server-1",
                )
            press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh_failed",
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            now += 6 * 60_000L
            press.confirm(inputs = null, secrets = secrets)
            advanceUntilIdle()

            assertEquals(listOf(1, 0), secretSizesDuringReread, "secrets must clear before post-409 reread")
            assertEquals(listOf(true, true), busyDuringReread)
            assertFalse(press.busy)
            assertNull(press.confirmation)
        }

        // 4. Expired re-prepare returns HTTP 404: drops secrets and closes without extra reread.
        run {
            var now = 1_000_000L
            var prepareCalls = 0
            var rereads = 0
            val secrets = mutableMapOf("value" to secretMarker)
            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ ->
                        prepareCalls += 1
                        if (prepareCalls == 1) AppLinkActionResult.Ok(prep1)
                        else AppLinkActionResult.Failed("not found", null, outOfDate = false, httpStatus = 404)
                    },
                    execute = { _, _, _ -> error("must not execute") },
                    reread = {
                        rereads += 1
                        true
                    },
                    held = { initialCard },
                    nowMillis = { now },
                    toast = {},
                    viewerKey = "user-1:server-1",
                )
            val press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh_failed",
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            now += 6 * 60_000L
            press.confirm(inputs = null, secrets = secrets)
            advanceUntilIdle()

            assertEquals(1, rereads, "only the pre-prepare check reread; 404 does not reread again")
            assertTrue(secrets.isEmpty())
            assertFalse(press.busy)
            assertNull(press.confirmation)
        }
    }

    @Test
    fun cardMessageSecretSealMidFlightCancellationClearsSecretsAndUnlocksDialog() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        // Non-link-card (card message) flow: cardRevision == null -> openedLinkForm == null, uses sealLinkCardSecrets path.
        val button = RaftLinkCardV2Element.Button("Add key", RaftLinkCardButtonVariant.Default, action)
        val cardMessage =
            AppLinkResult.Card(
                url = url,
                app = AppLinkApp("Vault", null),
                title = "Card message",
                block =
                    AppLinkBlockCard(
                        title = "Card message",
                        card = RaftAppLinkCardV2("root", mapOf("root" to CardStack(children = listOf("save")), "save" to button)),
                        businessRevision = "br-1",
                    ),
                chip = false,
                handles = mapOf(action.actionId to "h-1"),
                readAtMillis = now,
                cardRevision = null,
                sealsTo = mapOf(action.actionId to sealA),
                forms = mapOf(action.actionId to secretForm),
            )
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))
        val rereadGate = CompletableDeferred<Boolean>()
        val childScope = CoroutineScope(coroutineContext + SupervisorJob())
        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                execute = { _, _, _ -> error("must not execute") },
                reread = { rereadGate.await() },
                held = { cardMessage },
                nowMillis = { now },
                toast = {},
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = cardMessage,
                actions = host,
                scope = childScope,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
            )
        assertNotNull(press.button(button, action)).onClick()
        runCurrent()
        assertNotNull(press.confirmation)
        assertNull(press.confirmation!!.openedLinkForm)

        val secrets = mutableMapOf("value" to secretMarker)
        press.confirm(inputs = null, secrets = secrets)
        runCurrent()
        assertTrue(press.confirmation!!.executing)

        childScope.cancel()
        runCurrent()
        assertTrue(secrets.isEmpty(), "mid-flight cancellation on card-message seal path must clear secrets")
        assertFalse(press.confirmation!!.executing, "mid-flight cancellation must unlock executing state")
        press.dismissConfirmation()
        assertNull(press.confirmation)
    }

    @Test
    fun linkCardFormMissingButtonShowsNotCarriedOutAndClearsSecrets() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", sealTo = sealA, readAtMillis = now)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))

        val cardWithoutButton =
            AppLinkResult.Card(
                url = url,
                app = AppLinkApp("Vault", null),
                title = "Key already exists",
                block =
                    AppLinkBlockCard(
                        title = "Key already exists",
                        card = RaftAppLinkCardV2("root", mapOf("root" to CardStack(children = emptyList()))),
                        businessRevision = "br-2",
                    ),
                chip = false,
                handles = emptyMap(),
                readAtMillis = now + 5_000L,
                cardRevision = "cr-2",
                sealsTo = emptyMap(),
                forms = emptyMap(),
            )
        val disabledButton = RaftLinkCardV2Element.Button("Add key", RaftLinkCardButtonVariant.Default, action, disabledReason = "Already added")
        val cardWithDisabledButton =
            AppLinkResult.Card(
                url = url,
                app = AppLinkApp("Vault", null),
                title = "Add key",
                block =
                    AppLinkBlockCard(
                        title = "Add key",
                        card = RaftAppLinkCardV2("root", mapOf("root" to CardStack(children = listOf("save")), "save" to disabledButton)),
                        businessRevision = "br-1",
                    ),
                chip = false,
                handles = mapOf(action.actionId to "h-1"),
                readAtMillis = now + 5_000L,
                cardRevision = "cr-1",
                sealsTo = mapOf(action.actionId to sealA),
                forms = mapOf(action.actionId to secretForm),
            )
        val cardWithoutHandle = initialCard.copy(handles = emptyMap())
        val cardWithoutSealTo = initialCard.copy(sealsTo = emptyMap())
        val (cardWithSecretNonConfirm, _) =
            makeLinkCard(
                action.copy(confirm = false, undoWindowMs = 5000L),
                handle = "h-2",
                sealTo = sealA,
                readAtMillis = now + 5_000L,
            )

        val missingCases =
            listOf<AppLinkResult.Card?>(
                cardWithoutButton,
                cardWithDisabledButton,
                cardWithoutHandle,
                cardWithoutSealTo,
                cardWithSecretNonConfirm,
                null,
            )
        for (freshCard in missingCases) {
            val toasts = mutableListOf<Pair<String, RaftToastIntent?>>()
            var keptOpen = false
            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                    execute = { _, _, _ -> error("must not execute") },
                    executeWithForm = { _, _, _, _, _ -> error("must not execute") },
                    reread = { true },
                    held = { freshCard },
                    nowMillis = { now },
                    toast = { toasts += it to null },
                    toastWithIntent = { text, intent -> toasts += text to intent },
                    viewerKey = "user-1:server-1",
                )
            val press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh",
                    changedText = "changed",
                    sealStaleText = "seal_stale",
                    stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
                    sealer = { _, _, _ -> error("must not seal when button is gone") },
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            assertNotNull(press.confirmation)

            val secrets = mutableMapOf("value" to secretMarker)
            press.confirm(inputs = null, secrets = secrets, onKeepOpen = { keptOpen = true })
            advanceUntilIdle()

            assertFalse(keptOpen)
            assertNull(press.confirmation)
            assertTrue(secrets.isEmpty())
            assertEquals(listOf<Pair<String, RaftToastIntent?>>("not_carried_out" to RaftToastIntent.Warning), toasts)
        }
    }

    @Test
    fun linkCardFormPresentButtonWithChangedKeyOrRevisionKeepsSealStaleToast() = runTest {
        val action = RaftLinkCardButtonAction.Execute("save", confirm = true, form = secretForm)
        val now = 1_000_000L
        val sealA = RaftLinkCardSealTo(keyA, "vault", handleExp = 2_000L, revision = "cr-1")
        val sealRotated = RaftLinkCardSealTo(keyB, "vault", handleExp = 2_000L, revision = "cr-1")
        val (initialCard, button) = makeLinkCard(action, handle = "h-1", cardRevision = "cr-1", businessRevision = "br-1", sealTo = sealA, readAtMillis = now)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add key", confirmLabel = "Save", cancelLabel = "Cancel"))

        val (cardRevChanged, _) = makeLinkCard(action, handle = "h-2", cardRevision = "cr-2", businessRevision = "br-1", sealTo = sealA.copy(revision = "cr-2"), readAtMillis = now + 5_000L)
        val (bizRevChanged, _) = makeLinkCard(action, handle = "h-2", cardRevision = "cr-1", businessRevision = "br-2", sealTo = sealA, readAtMillis = now + 5_000L)
        val (keyChanged, _) = makeLinkCard(action, handle = "h-2", cardRevision = "cr-1", businessRevision = "br-1", sealTo = sealRotated, readAtMillis = now + 5_000L)
        val alteredForm = RaftMessageCardForm(listOf(RaftMessageCardFormField.SecretInput("value", "Different label", required = true)))
        val (formChanged, _) = makeLinkCard(action.copy(form = alteredForm), handle = "h-2", cardRevision = "cr-1", businessRevision = "br-1", sealTo = sealA, readAtMillis = now + 5_000L)

        for (freshCard in listOf(cardRevChanged, bizRevChanged, keyChanged, formChanged)) {
            val toasts = mutableListOf<Pair<String, RaftToastIntent?>>()
            var keptOpen = false
            val host =
                ThreadAppLinkCardActionHost(
                    prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                    execute = { _, _, _ -> error("must not execute") },
                    executeWithForm = { _, _, _, _, _ -> error("must not execute") },
                    reread = { true },
                    held = { freshCard },
                    nowMillis = { now },
                    toast = { toasts += it to null },
                    toastWithIntent = { text, intent -> toasts += text to intent },
                    viewerKey = "user-1:server-1",
                )
            val press =
                ThreadAppLinkCardPress(
                    card = initialCard,
                    actions = host,
                    scope = this,
                    failedText = "fail",
                    undoLabel = "Undo",
                    refreshFailedText = "refresh",
                    changedText = "changed",
                    sealStaleText = "seal_stale",
                    stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
                    sealer = { _, _, _ -> error("must not seal when card changed") },
                )
            assertNotNull(press.button(button, action)).onClick()
            advanceUntilIdle()
            assertNotNull(press.confirmation)

            val secrets = mutableMapOf("value" to secretMarker)
            press.confirm(inputs = null, secrets = secrets, onKeepOpen = { keptOpen = true })
            advanceUntilIdle()

            assertFalse(keptOpen)
            assertNull(press.confirmation)
            assertTrue(secrets.isEmpty())
            assertEquals(listOf<Pair<String, RaftToastIntent?>>("seal_stale" to RaftToastIntent.Warning), toasts)
        }
    }

    @Test
    fun linkCardFormButtonChangedConfirmationStyleKeepsSealStaleToast() = runTest {
        val textForm = RaftMessageCardForm(listOf(RaftMessageCardFormField.TextInput("note", "Note", required = true)))
        val initialAction = RaftLinkCardButtonAction.Execute("save", confirm = true, form = textForm)
        val switchedAction = RaftLinkCardButtonAction.Execute("save", confirm = false, undoWindowMs = 5000L, form = textForm)
        val now = 1_000_000L
        val (initialCard, button) = makeLinkCard(initialAction, handle = "h-1", cardRevision = "cr-1", businessRevision = "br-1", sealTo = null, readAtMillis = now)
        val (freshCard, _) = makeLinkCard(switchedAction, handle = "h-2", cardRevision = "cr-1", businessRevision = "br-1", sealTo = null, readAtMillis = now + 5_000L)
        val prep1 = AppLinkPrepared("p-1", "d-1", AppLinkActionDescription("Add note", confirmLabel = "Save", cancelLabel = "Cancel"))
        val toasts = mutableListOf<Pair<String, RaftToastIntent?>>()
        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> AppLinkActionResult.Ok(prep1) },
                execute = { _, _, _ -> error("must not execute") },
                executeWithForm = { _, _, _, _, _ -> error("must not execute") },
                reread = { true },
                held = { freshCard },
                nowMillis = { now },
                toast = { toasts += it to null },
                toastWithIntent = { text, intent -> toasts += text to intent },
                viewerKey = "user-1:server-1",
            )
        val press =
            ThreadAppLinkCardPress(
                card = initialCard,
                actions = host,
                scope = this,
                failedText = "fail",
                undoLabel = "Undo",
                refreshFailedText = "refresh",
                changedText = "changed",
                sealStaleText = "seal_stale",
                stateHintText = { state -> if (state == "refused") "not_carried_out" else null },
                sealer = { _, _, _ -> error("must not seal") },
            )
        assertNotNull(press.button(button, initialAction)).onClick()
        advanceUntilIdle()
        assertNotNull(press.confirmation)

        press.confirm(inputs = mapOf("note" to "hello"), secrets = null)
        advanceUntilIdle()

        assertNull(press.confirmation)
        assertEquals(listOf<Pair<String, RaftToastIntent?>>("seal_stale" to RaftToastIntent.Warning), toasts)
    }
}
