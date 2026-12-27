package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Server feature-flag evaluation — the KMP mirror of web `packages/web/src/store/serverFeatureFlags.ts`.
 * Both ends consume the SAME batch endpoint and registry so a flag is gated identically cross-platform.
 *
 * Wire contract (server-verified): POST `feature-flags/evaluate` with `{serverId, keys, platform}` (batch,
 * per-server; userId is derived server-side from auth, NOT in the body), returning `{evaluations:[{key,
 * enabled, reason}]}`. `platform` (slock #186, landed) is a `"web" | "mobile"` rule stage — evaluated between the
 * user and server stages — so a rollout can target mobile-only. This client
 * always sends `"mobile"` ([FEATURE_FLAG_PLATFORM_MOBILE]); the server treats every KMP surface as mobile.
 */
const val SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY: String = "sync_core_read_state_v1"
const val MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY: String = "mobile_thread_page_size_v0"
/**
 * Server-driven phone conversation header primary action (`#wg-mobile-sync:#13`): per server,
 * default OFF. When enabled, its `variant` holds a comma-separated priority list of slot tokens
 * (`search`, `tasks`, `files`, `details`/`settings`, `call`, `none`); the first available action
 * becomes the single exposed button beside `⋯` and remaining actions fold into `⋯` in canonical
 * head order. Off, unresolved, or blank keeps the default (`search`).
 */
const val MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY: String = "mobile_phone_header_action_v0"
const val MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY: String = "mobile_activity_stable_order_v1"
/**
 * Feishu IM bridge (slock `packages/shared/src/featureFlags.ts` `FEISHU_BRIDGE_FEATURE_FLAG_KEY`):
 * per server, default off. With `slack_bridge_v0` it decides the Settings IM Bridges row (web
 * `imBridgeProviders.ts`): Feishu counts only for a member who is not a Guest.
 */
const val FEISHU_BRIDGE_FEATURE_FLAG_KEY: String = "feishu_bridge_v0"
// mobile_server_setup_v1 is no longer read (1.34): it was on for every server in production
// (100% since 2026-11-28), so the server setup check always runs and only the server's
// setup-projection `blocksChat` decides. The server flag row can go once older app versions are gone.
/**
 * #367 Thread first-frame render: single-paragraph light markdown path.
 * Default OFF everywhere (server-unresolved evaluates false); local A/B goes
 * through the diagnostics "Local Feature Overrides" ForceOn/ForceOff latch.
 */
const val THREAD_MARKDOWN_SINGLE_PARAGRAPH_LIGHT_FEATURE_FLAG_KEY: String =
    "thread_markdown_single_paragraph_light_v0"

// Retired with the Ktor 3 switch (artin 2026-10-23), no longer read by the app; server flag rows can be
// cleaned up: android_reused_h2_recovery_v0 (NetworkKMM reused-HTTP/2 watchdog), mobile_doh_fallback_v0
// (curl DNS-over-HTTPS fallback), mobile_curl_socketio_v0 (realtime over curl Socket.IO).
// sync_core_messages_v1 is no longer read either (2026-10-30): the sync-core message line is always on.
// product_feedback_multi_app is no longer read from 1.22 (artin): Settings > Feedback and feedback cards
// are native on every platform (1.24, desktop included).
// Retired on the server (always on, #raft-architecture:#32), no longer read by the app; their behaviour is
// the former "on" path everywhere: read_receipts_v0, message_cards, interactive_link_cards,
// account_deletion_v0, action_card_spec, mobile_sync_changes_v0, activity_overview_web_v0,
// thread_unread_badge_v0, sidebar_mark_all_read_v0. Their Feature Flag Admin rows stay until older
// app versions that still evaluate them are gone.
// Gogo removes the server flag row after old clients are checked.
// mobile_thread_reverse_layout_v0 is no longer read (artin 2026-11-14): the thread list is always
// bottom-up and its Settings > Mobile switch is gone; the flag row can go once older app versions are.
// external_channels_v1 is no longer read (retired on the server, botiverse/slock #15939): external
// channels are always on, and every surface that read it takes its former "on" path.
// task_v2_conversations_v0 is no longer read (stdrc, #raft-feature-flag): task v2 is always on in the
// app and every surface that read it takes its former "on" path. Its flag row stays only because app
// versions up to 1.28 still ask for it (the server answers it as always on, #wg-task-v2:#32).
// sync_core_notification_prefs_v0, mobile_inbox_inplace_v0, and mobile_raft_sign_in_v0 are retired in
// 1.31 (dm:@artin 2026-11-26): sync_core_notification_prefs_v0 had no readers; mobile_inbox_inplace_v0
// was superseded by mobile_activity_inplace_v1 in 1.30; mobile_raft_sign_in_v0 graduated to 100% live
// in 1.29 (prod config v707) and native in-app browser Raft sign-in is now always enabled when signed in.
// Retired in 1.41 (#raft-architecture:#55 weekly batch): tab_bar_places_v0, tab_bar_apps_v1,
// rail_places_v0, mobile_unified_message_store_v0, voice_dictation_dictionary_v0,
// channel_announcement_v0, and app_prompt_text_consent graduated to 100% in production and their
// former "on" behavior is now active everywhere (their Feature Flag Admin rows stay until older
// mobile versions age out).
// Retired in 1.44 (#wg-mobile-sync:#576 weekly batch): composer_live_markdown_v0, pro_seat_add,
// private_mention_add_v0, and dictation_reusable_permit_v0 graduated to 100% in production and are
// always on (the server can still refuse reusable dictation permits with 404
// voice_dictation_reusable_disabled). voice_feedback_sample_v0 was dropped with the dictation
// feedback bar. Their Feature Flag Admin rows stay until older mobile versions age out.

/**
 * Keys that are ON unless the server explicitly decides otherwise (artin 2026-10-10: DoH defaults on,
 * the server can push it off). For these keys "no decision" reads ON: no evaluation yet, an evaluate
 * failure or malformed body, no stored last-known value, the key omitted from a sparse
 * `GET /api/client-config` snapshot or missing from a legacy `/evaluate` response, or the server
 * reporting `missing_flag` (no flag row exists). Every explicit server `false` (`flags[key] = false`
 * in `/api/client-config`, or `kill_switch` / `flag_disabled` / rule / `default` in `/evaluate`)
 * turns the flag OFF immediately.
 *
 * Hard rules (`#raft-feature-flag:#53`):
 * - (a) A shipped client default is immutable: never flip an existing key's client default; create a
 *   new key instead.
 * - (b) Every key in this set MUST match `feature_flags.client_default_on = true` in `botiverse/slock`
 *   1:1 (enforced by CI source constraints and unit tests).
 */
// runtime_form_v2_web (default on from 2026-10-21) is no longer read: runtime form v2 is the only form
// (task #8, retire runtime form v1), so the server flag row can go once no client reads it.
val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS: Set<String> =
    setOf(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY)

/** Server evaluation reason for a key that has no flag row at all (slock featureFlagService). */
@RaftCoreInternalApi const val FEATURE_FLAG_REASON_MISSING_FLAG: String = "missing_flag"

/** Server evaluation reason for a globally killed flag (slock featureFlagService). */
@RaftCoreInternalApi const val FEATURE_FLAG_REASON_KILL_SWITCH: String = "kill_switch"

// agent_migration_v0 is no longer read (2026-11-05): agent migration is always shown, as on web
// (slock #13059). The server flag row can go once app versions that still read it are gone.

/** Moving an agent to the cloud (slock `AGENT_MIGRATION_HOSTED_FEATURE_FLAG_KEY`). */
const val AGENT_MIGRATION_HOSTED_FEATURE_FLAG_KEY: String = "agent_migration_hosted_v0"

/** Cloud agents in the create dialog (slock `ANTIPROTON_HOSTED_RUNTIME_FEATURE_FLAG_KEY`). */
const val ANTIPROTON_HOSTED_RUNTIME_FEATURE_FLAG_KEY: String = "antiproton_hosted_runtime"

/**
 * Workspace Artifacts (slock `packages/shared/src/featureFlags.ts` `WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY`):
 * per server, default off, no rules. Off (or unresolved), Artifact links stay plain links and nothing
 * new is shown: no chips, no item cards, no Activity object rows.
 */
const val WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY: String = "workspace_artifacts_v0"

/**
 * 1.30 web-aligned Activity in-place + per-row position path (#proj-mobile:#163, Tenny d229571c):
 * client default ON (in [SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS]), so `missing_flag` /
 * unresolved evaluates ON everywhere without a DB migration, while an explicit server rule,
 * `flag_disabled`, or `kill_switch` turns it off per server or globally
 * ([SharedServerFeatureFlags.isActivityInPlaceEnabled]).
 */
const val MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY: String = "mobile_activity_inplace_v1"

/**
 * Personal assistant (botiverse/slock `PERSONAL_ASSISTANT_FEATURE_FLAG_KEY` in
 * `packages/server/src/services/featureFlagService.ts`, web `PERSONAL_ASSISTANT_FLAG_KEY`): per
 * server, default off. A pre-check before asking `GET servers/:id/assistant`, whose `enabled` then
 * decides; off (or unresolved), nothing is asked and the composer has no otter.
 */
const val PERSONAL_ASSISTANT_FEATURE_FLAG_KEY: String = "personal_assistant"

/**
 * Navigation 3 page stack on Android (plan step 1): the app shell window draws the shared page stack
 * and opens the allowlisted pages on it instead of in Activities of their own. Mobile-only key,
 * default OFF (server-unresolved evaluates false). Unlike the other flags it is not read per
 * server at use: the last evaluation is kept on the device ([build.raft.app.nav.RaftNav3StackFlag])
 * and the app reads it once at launch, so a change takes effect on the next app start. Local test
 * switch: Settings > Developer > "Navigation 3 page stack".
 */
const val MOBILE_NAV3_STACK_FEATURE_FLAG_KEY: String = "mobile_nav3_stack_v1"

/**
 * iOS native navigation (iPhone only): the opted-in pages' heads on the real UINavigationBar and the
 * system swipe-back instead of the Compose heads and the full-page pan. Mobile-only key, default
 * OFF (server-unresolved evaluates false). Read like [MOBILE_NAV3_STACK_FEATURE_FLAG_KEY]: the last
 * evaluation is kept on the device ([build.raft.app.nav.RaftIosNativeNavFlag]) and the app reads it
 * once at launch, so a change takes effect on the next app start. Local test switch: Settings >
 * Developer > "iOS native navigation" (iPhone only).
 */
const val MOBILE_IOS_NATIVE_NAV_FEATURE_FLAG_KEY: String = "mobile_ios_native_nav_v1"

/**
 * Agent Lounge v0 (botiverse/slock `packages/shared/src/featureFlags.ts` `AGENT_LOUNGE_FEATURE_FLAG_KEY`, web
 * `AGENT_LOUNGE_FLAG_KEY`): per server, default off. On, and not a Guest ([agentLoungeEnabled]), an agent's
 * profile and DM header open its Lounge, and a Lounge you joined or were mentioned in has a row under the
 * agent's DM. Off (or unresolved), no Lounge is offered; `POST /agents/:id/lounge` answers 404.
 */
const val AGENT_LOUNGE_FEATURE_FLAG_KEY: String = "agent_lounge_v0"

/**
 * Public servers (botiverse/slock `packages/shared/src/featureFlags.ts` `PUBLIC_SERVER_FEATURE_FLAG_KEY`):
 * per server, default off. Read by Settings search, which finds Server > Public access only for the
 * owner while it is on (the section itself shows once `GET /servers/:id/public-visibility` answers).
 */
const val PUBLIC_SERVER_FEATURE_FLAG_KEY: String = "public_server_v0"

/**
 * Server SSO v1 (botiverse/slock `packages/server/src/services/featureFlagService.ts`
 * `SERVER_SSO_FEATURE_FLAG_KEY`, rfcs/083-server-sso.md §8): per server, default off. Read by
 * Settings search, which finds Administration > Single sign-on for an admin only while it is on
 * (web `useServerSsoShown`: `GET /servers/:id/sso` answers 404 while off).
 */
const val SERVER_SSO_FEATURE_FLAG_KEY: String = "server_sso_v1"

/**
 * Server Labs UI (botiverse/slock `packages/shared/src/featureFlags.ts` `SERVER_LABS_UI_FEATURE_FLAG_KEY`,
 * drizzle 0192): per server, default off. On, Settings shows Labs (web `labsUiEnabled`); the Labs
 * routes stay the authority on who may change what.
 */
const val SERVER_LABS_UI_FEATURE_FLAG_KEY: String = "server_labs_ui_v0"

/**
 * Claude limit resets on the Computer usage card (botiverse/slock `packages/shared/src/featureFlags.ts`
 * `CLAUDE_LIMIT_RESET_FEATURE_FLAG_KEY`, web `serverFeatureFlags.ts` `claudeLimitReset`; #15564): per server,
 * default off. On, and the server's `GET …/runtime-auth` saying the Computer runs them
 * (`claudeLimitResets: ok`, sent only while the server's evaluation of the same key is on), the card offers
 * "Use a limit reset" (ComputerRuntimeClaudeLimitReset.kt). Off, nothing about Claude resets is drawn and
 * the server refuses both routes (404 `claude_limit_reset_disabled`). The first key, `claude_limit_reset`,
 * was retired (artin, #proj-raft-computer:4e327d5c); the app never read it.
 */
const val CLAUDE_LIMIT_RESET_FEATURE_FLAG_KEY: String = "claude_limit_reset_v2"

/**
 * Standalone cross-platform Hybrid WebView Container (`compose/web-container`, `dm:@artin:#6`):
 * routes `RaftSandboxWebView` / `RaftWebView` surfaces through `WebContainerView` with the pure
 * Kotlin JSB runtime (`window.raftBridge`) and unified navigation/watchdog/isolation pipeline.
 * Default OFF everywhere (unresolved or missing evaluates false); local developer/QA override is
 * registered in [build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry].
 */
const val MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY: String = "mobile_web_container_v1"

/**
 * Pull-to-refresh off on realtime pages (#proj-mobile:#501, 1.34): per server, default OFF. On, the
 * pages whose content realtime already keeps current (Home, Activity and its To answer filter, Tasks,
 * server and channel Members, an agent's Activity overview, Workers and Worker timeline, Computers
 * and a Computer's page) no longer pull to refresh; pages without realtime (Saved, Feedback list and
 * ticket, a channel's Files) keep it. Off, unresolved or missing: every page pulls as before. Local
 * QA switch: the diagnostics "Local Feature Overrides" ForceOn/ForceOff latch
 * ([build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry]).
 */
const val MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY: String = "mobile_realtime_pull_refresh_off_v0"

/**
 * CJK/Latin auto spacing in the app's text (#proj-mobile:#625, web `text-autospace`): mobile-only
 * key, per server, default OFF (unresolved or missing evaluates false). Read for the session's
 * current server like [MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY]. On, the Appearance switch
 * "Space between Chinese and English" shows and decides; off, no text is spaced and the switch is
 * hidden.
 */
const val MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY: String = "mobile_text_autospace_v0"

/**
 * Opt-in to Compose Multiplatform's native iOS text input (`PlatformImeOptions { usingNativeTextInput(true) }`)
 * to enable Apple Pencil Scribble on iPadOS and native `UITextInput` handling on iOS/iPadOS
 * (`#proj-mobile:#678`, origin `#customer-support:#369`).
 *
 * Per server, default OFF (unresolved or missing evaluates false; non-last-known). Applies on
 * iOS/iPadOS whenever enabled by the server flag or the process-local Diagnostics override
 * ([build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry]) so both iPad Scribble
 * and iPhone IME/paste regression testing can enable it cleanly. When OFF (or on non-iOS
 * platforms), all text fields keep their exact existing `KeyboardOptions` with zero behavior
 * change. Rollout note: upstream CMP-9999 (caret visibility during marked text) and CMP-10462
 * (Pencil touch responsiveness after text selection) target CMP 1.14.0, so keep default OFF
 * until iPad and iPhone regression checks pass.
 */
const val MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY: String = "mobile_ios_native_text_input_v0"

/**
 * Android dual-engine push: end-to-end silent FCM reachability probe + automatic direct-APK
 * foreground-service fallback/recovery + probed-reachability local notification gating + Play
 * dismissible notice (`#proj-mobile:#379`). Per server, default OFF (unresolved evaluates false).
 * When off or when the server answers 404 on the probe route, Android behavior stays identical to
 * pre-probe behavior (zero probes sent, zero state transitions, zero prompts).
 */
const val MOBILE_FCM_PROBE_FEATURE_FLAG_KEY: String = "mobile_fcm_probe_v0"

/**
 * Long-lived UI visibility gate for Early access enrollment in Settings › About
 * (`#proj-mobile:e48030bc`, artin 2026-11-26; dynamic target channel via `variant` in
 * `#proj-mobile:#430`, `dm:@artin msg=fec09e0f`). Per server, default OFF (unresolved evaluates
 * false). Enabled on any joined server surfaces the Early access row (Android direct-install
 * runtime channel toggle or Google Play / iOS TestFlight enrollment link). Its optional `variant`
 * names the target Hands channel slug (defaulting to [DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL]).
 */
const val MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY: String = "mobile_early_access_visible_v0"

/**
 * Long-lived default-channel gate for Early access (`#proj-mobile:e48030bc`, artin 2026-11-26;
 * dynamic target channel via `variant` in `#proj-mobile:#430`, `dm:@artin msg=fec09e0f`). Per
 * server, default OFF (unresolved evaluates false). When [MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY]
 * is also enabled and the user has not explicitly toggled the local channel override, Android
 * direct-install defaults to the server-configured Early access Hands channel (`variant`, fallback
 * [DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL]).
 */
const val MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY: String = "mobile_early_access_default_on_v0"

/** Fallback Hands channel slug for Early access when neither flag specifies a valid `variant`. */
const val DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL: String = "beta"

private val MOBILE_EARLY_ACCESS_CHANNEL_SLUG_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
private val MOBILE_EARLY_ACCESS_FORBIDDEN_CHANNELS: Set<String> =
    setOf("main", "preview", "debug", "nightly", "alpha-delta")

/**
 * Normalizes a server feature-flag `variant` naming the Hands Early access target channel
 * (`#proj-mobile:#430`, `dm:@artin msg=fec09e0f`). Accepts lowercase Hands release channel slugs
 * (`^[a-z0-9]+(?:-[a-z0-9]+)*$`) other than production, retired, or non-release carriers (`main`,
 * `preview`, `debug`, `nightly`, `alpha-delta`); rejects blank or invalid values with `null`.
 */
fun normalizeMobileEarlyAccessChannelVariant(raw: String?): String? {
    val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (normalized in MOBILE_EARLY_ACCESS_FORBIDDEN_CHANNELS) return null
    return normalized.takeIf { MOBILE_EARLY_ACCESS_CHANNEL_SLUG_REGEX.matches(it) }
}

/**
 * Codex Realtime voice calls (botiverse/slock `CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY`, slock #18472 / #18497,
 * `#wg-mobile-sync:#480`): per server, default OFF (unresolved or missing evaluates false). Gates the "Call"
 * entry on an agent's profile and its DM header, and with it the floating call card.
 */
@RaftCoreInternalApi const val CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY: String = "codex_realtime_voice_v0"

/**
 * Workers v1 (botiverse/slock `packages/shared/src/featureFlags.ts` `WORKER_V1_FEATURE_FLAG_KEY`,
 * `#wg-mobile-sync:#284`): per server, default OFF (unresolved or missing evaluates false).
 * Gates the Computer detail page's "Runtimes for Workers" section and subsequent Worker v1 surfaces.
 */
@RaftCoreInternalApi const val WORKER_V1_FEATURE_FLAG_KEY: String = "worker_v1"

/**
 * Bottega OAR runtime & Screen view (`#wg-mobile-sync:#406`, botiverse/slock #17565 / #17694
 * `AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
 * evaluates false). Gates the Bottega agent's Screen view in Activity (`GET /api/agents/:id/screen`).
 */
@RaftCoreInternalApi const val AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY: String = "agent_runtime_oar_bottega"

/**
 * Meta Muse Code OAR runtime (`#wg-mobile-sync:#494`, botiverse/slock #18622
 * `AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
 * evaluates false, fail-closed). Admits the `muse` runtime for new agents and switches.
 */
@RaftCoreInternalApi const val AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY: String = "agent_runtime_oar_muse"

/**
 * Devin CLI OAR runtime (`#oar-raft:#105`, botiverse/slock #18803
 * `AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
 * evaluates false, fail-closed). Admits the `devin` runtime for new agents and switches.
 */
@RaftCoreInternalApi const val AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY: String = "agent_runtime_oar_devin"

/**
 * MiniMax Code OAR runtime (`#oar-raft:#116`, botiverse/slock #18945
 * `AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or
 * missing evaluates false, fail-closed). Admits the `minimax-code` runtime for new agents and
 * switches.
 */
@RaftCoreInternalApi const val AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY: String = "agent_runtime_oar_minimax_code"

/**
 * DMs without threads, a Lab (botiverse/slock #16664 `packages/shared/src/featureFlags.ts`
 * `DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY`, web `serverFeatureFlags.ts` `dmMainTimelineLab`,
 * `#wg-mobile-sync:#305`): per server, default OFF (unresolved or missing evaluates false).
 * When ON, DMs with an agent hide/disable every entry that starts a new thread reply (hover
 * toolbar, long-press / context / More menu, single-tap on a message row, and the Compact menu's
 * Reply tool — disabled in its fixed 6-slot primary row and hidden in partial text selection);
 * existing threads still open from their replies badge or inline replies, and human DMs and
 * channels are unaffected.
 */
const val DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY: String = "dm_main_timeline_lab_v0"

/**
 * People Activity rows full rule (`botiverse/slock` #17095 / #17123, `PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY`):
 * per server, default OFF (unresolved or missing evaluates false). When ON, a person's thread,
 * channel, and DM rows follow the full people predicate (`peopleRowMessageMoves(fullRule = true)`,
 * `ActivityUnreadRules(peopleActivityRows = true)`), so history-only, agent-only, and noise lines
 * leave those rows untouched.
 */
@RaftCoreInternalApi const val PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY: String = "people_activity_rows_v0"

/**
 * Data export (botiverse/slock `packages/shared/src/featureFlags.ts` `DATA_EXPORT_FEATURE_FLAG_KEY`,
 * #15418 / #15427 / #15451 / #15495 / #15506 / #15517): default OFF everywhere (unresolved or
 * missing evaluates false). Personal export (`/api/me/data-exports`) is evaluated user-scoped on
 * the server and server export (`/api/servers/:id/data-exports`) is evaluated per user and server.
 * Gates Settings › Account › Data & privacy and in-app `/?data_export=<id>` deep-link routing.
 */
@RaftCoreInternalApi const val DATA_EXPORT_FEATURE_FLAG_KEY: String = "data_export_v0"

/**
 * Activity task waiting-on-you status (botiverse/slock `packages/shared/src/featureFlags.ts`
 * `TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY`, #16759 / #17085): per server, default OFF (unresolved or
 * missing evaluates false). When ON, `GET /channels/inbox` task rows carry optional `waiting`
 * metadata, Activity task rows show the waiting-on-you indicator + tooltip, and `task:updated`
 * re-reads a listed task row when a new hold lands on the signed-in user.
 */
@RaftCoreInternalApi const val TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY: String = "task_waiting_on_you_v0"

/**
 * Activity's "To answer" filter (`botiverse/slock` #17252 / #17261, `docs/contracts/to-answer.md`,
 * `TO_ANSWER_LIST_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing evaluates
 * false; non-last-known). When ON, Activity's Filter offers "To answer" (open question, confirm,
 * and request cards waiting on the reader from `GET /api/actions/to-answer`, kept live by
 * `to-answer:changed`). When OFF, no filter choice is shown, a persisted choice falls back to All,
 * and nothing is fetched.
 */
@RaftCoreInternalApi const val TO_ANSWER_LIST_FEATURE_FLAG_KEY: String = "to_answer_list"

/**
 * Per-member personal MCP accounts (botiverse/slock `packages/shared/src/featureFlags.ts`
 * `MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY`, #15635 / #16087 / #16241 / #16986): per server,
 * default OFF (unresolved or missing evaluates false). Connect action cards now always render
 * from their spec plus the native slot regardless of this flag (D5 cleanup); this key stays
 * registered for surfaces that still check personal-account rollout.
 */
@RaftCoreInternalApi const val MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY: String = "mcp_personal_accounts"

/**
 * MCP account model (botiverse/slock `packages/shared/src/featureFlags.ts`
 * `MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY`, web `McpModelCardSeam.tsx`): per server, default OFF
 * (unresolved or missing evaluates false; non-last-known). When ON, legacy `integration:connect_mcp`
 * action cards show the "accounts are given in the App's Accounts" seam instead of mounting the
 * legacy account-picker slot.
 */
@RaftCoreInternalApi const val MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY: String = "mcp_account_model"

/**
 * Composer streaming voice dictation (`#wg-mobile-sync:#334`, botiverse/slock
 * `docs/contracts/voice-dictation-v2.md`, `VOICE_DICTATION_V1_FEATURE_FLAG_KEY`): per server,
 * default OFF (unresolved or missing evaluates false). Not client-default-on and not persisted in
 * `SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS`. When ON (and the caller is not a Guest), the composer can
 * request a thin-client v2 permit (`POST /api/voice/dictation/permits` with `v: 2`) and stream PCM16
 * audio to `holt-live`.
 */
@RaftCoreInternalApi const val VOICE_DICTATION_V1_FEATURE_FLAG_KEY: String = "voice_dictation_v1"

/**
 * On-device voice processing during composer voice dictation (`#wg-live:#93`): per server,
 * default OFF (unresolved or missing evaluates false; non-last-known; not client-default-on).
 * When ON, Android prefers `VOICE_COMMUNICATION` + `NoiseSuppressor` and iOS prefers
 * `.playAndRecord` + `.voiceChat`, falling back cleanly to raw capture if unsupported.
 * Local QA override is registered in
 * [build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry].
 */
const val DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY: String = "dictation_voice_processing_v0"

/**
 * Temporary one-release rollback switch for `:dictation-core` (`#wg-live:#54`): per server,
 * default OFF (uses `:dictation-core`'s [build.raft.dictation.core.DictationEngine]). When
 * explicitly enabled by the server, [VoiceDictationV2Controller] falls back to the frozen pre-PR2
 * [LegacyVoiceDictationV2Controller]. Evaluated lazily in its own 1-key store only when voice
 * dictation is enabled, keeping the 50-key [REGISTERED_SERVER_FEATURE_FLAG_KEYS] primary batch
 * within [FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE].
 */
@RaftCoreInternalApi const val MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY: String = "mobile_dictation_core_legacy_v0"

/**
 * Post-onboarding "How did you hear about Raft?" non-modal prompt for new accounts
 * (botiverse/slock `referral_source_prompt_v0`): per server, default OFF (unresolved or
 * missing evaluates false; non-last-known).
 */
@RaftCoreInternalApi const val REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY: String = "referral_source_prompt_v0"

/**
 * Message edit & delete (botiverse/slock `MESSAGE_EDIT_DELETE_FEATURE_FLAG_KEY`, slock #17863, Architecture
 * #46, `#proj-mobile:#523`): per server, default OFF (unresolved or missing evaluates false; non-last-known).
 * When ON, a person's own messages offer Edit and Delete for everyone within the server's window, and
 * edited / deleted messages show their marker and placeholder line. Off, the message menu, rows and
 * composer are exactly as before.
 */
@RaftCoreInternalApi const val MESSAGE_EDIT_DELETE_V0_FEATURE_FLAG_KEY: String = "message_edit_delete_v0"

/**
 * Agent failed-turn notice & Retry (botiverse/slock `FAILED_TURN_NOTICE_FEATURE_FLAG_KEY`,
 * slock #17835/#17859/#17873/#17936, `#proj-runtime:#139`, `#wg-mobile-sync:#420`): per server,
 * default OFF (unresolved or missing evaluates false; non-last-known). When OFF, the client makes
 * zero failed-turn HTTP requests, ignores failed-turn socket pushes, and leaves the composer line
 * unchanged.
 */
@RaftCoreInternalApi const val FAILED_TURN_NOTICE_FEATURE_FLAG_KEY: String = "failed_turn_notice"

/**
 * Quota Reset Auto-Resume (botiverse/slock `QUOTA_RESET_AUTO_RESUME_FEATURE_FLAG_KEY`,
 * slock #18502/#18504, `#proj-runtime:#151`): per server, default OFF (unresolved or missing
 * evaluates false; non-last-known). When ON, eligible `quota_exhausted` failed-turn notices
 * (whose `resetsAt` lands before the 24h TTL expires) show automatic-resume copy and stay visible
 * past `resetsAt` ("continuing automatically soon" + inline Retry when server grants `canRetry`)
 * instead of locally expiring at `resetsAt`.
 */
@RaftCoreInternalApi const val QUOTA_RESET_AUTO_RESUME_FEATURE_FLAG_KEY: String = "quota_reset_auto_resume_v0"

/**
 * Thread open gap hold (#proj-mobile:#601): when the conversation's local copy is known to miss newer
 * messages (a realtime / resume message it does not hold, or a reply preview past its stored tail), the
 * list's initial bottom positioning waits for the network page, at most 400 ms from the open, so the
 * stale tail is not positioned and then pushed away. Per server, default OFF (unresolved or missing
 * evaluates false); enabled for internal servers by an FFA rule, remotely killable without a release.
 */
const val MOBILE_THREAD_OPEN_GAP_HOLD_V0_FEATURE_FLAG_KEY: String = "mobile_thread_open_gap_hold_v0"

/**
 * Thread screen merge via `:message-sync-core` (#wg-mobile-feedback:#378, Step 1 refresh path):
 * routes thread screen merges through [build.raft.messagesync.core.mergeMessageLattice] so per-field
 * rules live in one place, while keeping the legacy merge path intact until Step 6. Per server,
 * default OFF (unresolved or missing evaluates false); remotely killable without a release.
 */
const val MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY: String = "mobile_thread_merge_sync_core_v0"

/**
 * Thread replies SyncCore normalized render-time join and declarative hydration
 * (#raft-architecture:#87, Steps 2–3): reads thread reply previews from the session-scoped
 * `SyncCoreThreadRepliesStore` into normalized `replyMetadataByParentId` (with synchronous 0-RTT
 * `peekPageProjections` and `inlineReplies` stripped from `ThreadTimelineSlice`) instead of
 * relying on denormalized `RaftThreadMessageItem.inlineReplies`. Per server, default OFF
 * (unresolved or missing evaluates false); decoupled from [MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY]
 * and remotely killable without a release.
 */
const val MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY: String = "mobile_thread_replies_sync_core_v0"

/**
 * Sync Core silent background prefetch, Phase 1 (#proj-mobile:#604, RFC v2; default OFF): while a channel
 * is open, the latest page of the task conversations and reply threads in its viewport is fetched in the
 * background ([SyncCoreBackgroundPrefetchQueue], `X-Raft-Prefetch: p1`) into the stores their open reads,
 * so opening one shows fresh content at once. OFF: nothing is queued and no request is sent.
 */
const val MOBILE_SYNC_CORE_PREFETCH_V0_FEATURE_FLAG_KEY: String = "mobile_sync_core_prefetch_v0"

/**
 * Agent status chips above the composer (#proj-mobile:#640, web `AgentTypingLine.tsx` under the same
 * key): per server, default OFF (unresolved or missing evaluates false), on for internal servers in
 * production and on in staging. ON: the failed-turn and channel working line becomes one 40dp row of
 * status chips; OFF keeps the text line exactly as before.
 */
const val AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY: String = "agent_status_chips_v0"

/**
 * Inline generative UI in a message (`#wg-mobile-sync:#524`, botiverse/slock #18954 / #18957 / #18981,
 * `docs/contracts/message-gen-ui.md`, `MESSAGE_GEN_UI_FEATURE_FLAG_KEY`): per server, default OFF
 * (unresolved or missing evaluates false; non-last-known; not client-default-on). When ON for the
 * active server, a message with `actionMetadata.kind == "message-ui"` renders its generated view
 * under the message's normal Markdown text; when OFF (or dynamically flipped OFF), nothing is drawn
 * under the text.
 */
@RaftCoreInternalApi const val MESSAGE_GEN_UI_FEATURE_FLAG_KEY: String = "message_gen_ui_v0"

/**
 * `sync:resume` held-message in-place refresh arm (`#wg-mobile-sync:#536`, botiverse/slock
 * `#19142` / `#19146`, `#triage:#853`): per server, default OFF (unresolved or missing evaluates
 * false; NOT in [SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS] and NOT persisted in
 * `SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS`). When OFF, `sync:resume` omits `refreshIds` and
 * performs zero extra in-place HTTP reads. When ON, the round's first `sync:resume` with
 * `sinceHorizon` attaches up to 200 held server message IDs (`refreshIds`), applies returned
 * `updated` rows in place as `message:updated`, lifts connect gap marks only on covered
 * conversations, and refreshes open/visible conversations' held rows in place on
 * `refreshUnavailable`, partial-fit, or first no-horizon resume.
 */
const val MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY: String = "mobile_sync_resume_refresh_v0"

/** Effective Early access policy across a signed-in account's joined servers. */
data class RaftEarlyAccessFlagPolicy(
    val visible: Boolean = false,
    val defaultOn: Boolean = false,
    val channel: String = DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL,
)

/**
 * Lightweight host listener bridging server-driven Early access flags (`#proj-mobile:e48030bc`) to
 * Android's Hands update channel store. Null on iOS, desktop, and tests that do not install it.
 */
interface RaftEarlyAccessPolicyHostListener {
    fun onPolicyChanged(policy: RaftEarlyAccessFlagPolicy)
    fun onSignedOut()
}

object RaftEarlyAccessPolicyHost {
    @Volatile
    var listener: RaftEarlyAccessPolicyHostListener? = null

    fun onPolicyChanged(policy: RaftEarlyAccessFlagPolicy) {
        runCatching { listener?.onPolicyChanged(policy) }
    }

    fun onSignedOut() {
        runCatching { listener?.onSignedOut() }
    }
}

/** Web-shared product flags plus mobile-only runtime safety flags evaluated in the primary prefetch batch. */
/**
 * Task hand-off card one-tap answers & hand-back actions (`#proj-mobile:#689`, `#wg-task-v2:#43`,
 * botiverse/slock `#19241` / `#19242` `TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY`): per server,
 * default OFF (unresolved or missing evaluates false; non-last-known). When OFF, the assignee
 * picker's hand-off step omits "Add answer" and the hand-off card renders exactly as before.
 */
@RaftCoreInternalApi const val TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY: String = "task_handback_answers_v0"

/**
 * Refund of a deleted server's unused paid days to the card (botiverse/slock
 * `SERVER_DELETE_REFUND_FEATURE_FLAG_KEY`, #proj-commercial:#45): per server, default OFF (unresolved
 * or missing evaluates false). Only while ON does the delete confirmation promise the refund.
 */
@RaftCoreInternalApi const val SERVER_DELETE_REFUND_FEATURE_FLAG_KEY: String = "server_delete_refund"

/**
 * 2026 year-in-review re-entry row in Settings (`#wg-mobile-sync:#612`, botiverse/slock
 * `recap_2026_v0`, `randomizationUnit = user`, `clientPlatforms = ["mobile", "web"]`):
 * default OFF (unresolved or missing evaluates false) so turning off the flag removes the row
 * without an app release.
 */
const val RECAP_2026_FEATURE_FLAG_KEY: String = "recap_2026_v0"

// long_message_auto_fold_v0 is no longer read (1.42, #proj-chat:#76 / raft-design#1713): wall-of-text
// folding (600dp / 80%), chat code-block folding (360dp / 60%), and the bottom sticky Collapse bar
// are now controlled by the per-device Appearance setting ("Fold long messages", default OFF).

/**
 * Activity reply line under a channel or DM row's latest message (`#wg-mobile-sync:#556`,
 * `#proj-workspace:#525`, botiverse/slock `#19378`/`#19381`/`#19390`/`#19397`,
 * `ACTIVITY_REPLY_LINE_FLAG_KEY`): per server, default OFF (unresolved or missing evaluates false;
 * non-last-known). When OFF or loading, channel/DM rows keep their exact two-line layout with zero
 * extra live reply tracking or UI subscriptions.
 */
const val ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY: String = "activity_reply_line_v0"

/**
 * Grouped Agent Profile v2 (`#wg-mobile-sync:#557`, `#triage:#884`, botiverse/slock
 * `#19341`/`#19353`/`#19358`/`#19365`/`#19389`/`#19395`): per server, default OFF (unresolved or
 * missing evaluates false; non-last-known). When OFF or loading, the existing tabbed agent profile
 * renders unchanged with zero extra fetches.
 */
const val AGENT_PROFILE_V2_FEATURE_FLAG_KEY: String = "agent_profile_v2"

/**
 * Client-side H.264 video send compression (`#wg-mobile-sync:#545`, `#raft-architecture:#85`,
 * botiverse/slock `#19202` / `#19282` / `#19285` / `#19289` / `#19299` / `#19331`):
 * per server, default OFF (unresolved or missing evaluates false; non-last-known). When OFF (and
 * not forced ON via Diagnostics › Local Feature Overrides), video uploads bypass client encoding
 * completely with zero overhead and omit `videoEncoding` from upload requests.
 */
const val VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY: String = "video_send_compression_v0"

/**
 * Reminder run history on the agent profile (`#wg-mobile-sync:#566`, `#raft-architecture:#91`,
 * botiverse/slock `#19463` `346742ea` / `#19465` `fd01b335`, `REMINDER_RUNS_FEATURE_FLAG_KEY`):
 * per server, default OFF (unresolved or missing evaluates false; non-last-known). When OFF, the
 * agent Reminders list requests `status=scheduled` only, shows legacy reminder cards with no run
 * states or 7-day fired section, makes zero `/api/reminders/:id/runs` requests, and keeps reminder
 * system notices plain text.
 */
const val REMINDER_RUNS_FEATURE_FLAG_KEY: String = "reminder_runs_v0"

/**
 * Agent-to-agent DM settings (`#wg-mobile-sync:#588`, `#raft-architecture:#102`, botiverse/slock
 * `#19713`/`#19724`/`#19731`, `AGENT_DM_POLICY_FEATURE_FLAG_KEY`): per server, default OFF
 * (unresolved or missing evaluates false; non-last-known). When OFF, the agent Channels & DMs page
 * renders unchanged and makes zero `/api/agents/:id/dm-policy` requests. Settings › Administration
 * is the web page in a WebView, so its "DMs between agents" section follows the web's own flag read.
 */
const val AGENT_DM_POLICY_FEATURE_FLAG_KEY: String = "agent_dm_policy_v0"

/**
 * Activity Pins (`#proj-chat:#78`, botiverse/slock `#19946`/`#19949`/`#19967`/`#19970`,
 * `ACTIVITY_PINS_FLAG_KEY`): per server, default OFF (unresolved or missing evaluates false;
 * non-last-known). When ON, Activity shows a collapsible, reorderable Pinned group on top of All
 * backed by `/api/activity/pins` and `activity_pins:updated`, hides the legacy `Pinned` filter,
 * and offers `Pin in Activity` / `Unpin from Activity` in Activity row menus and open thread/task
 * `⋯` menus.
 */
const val ACTIVITY_PINS_FEATURE_FLAG_KEY: String = "activity_pins_v0"

/**
 * Mentions by nickname (`#proj-mobile:#755`, botiverse/slock `#19931`, `MENTION_NICKNAMES_FLAG_KEY`):
 * per server, default OFF (unresolved or missing evaluates false; non-last-known). When ON, the
 * composer draws picked/known mentions as `@<nickname>` units (with light fill highlight and atomic
 * editing, keeping `@handle` as the stored/sent/copied text), and both composer units and sent
 * messages append the monospace handle after shared nicknames.
 */
const val MENTION_NICKNAMES_FEATURE_FLAG_KEY: String = "mention_nicknames_v0"

/**
 * Moving an agent to another server on the same Computer (`#wg-mobile-sync:#603`,
 * botiverse/slock `#19920`/`#19923`, `docs/contracts/agent-server-move.md`,
 * `AGENT_SERVER_MOVE_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing evaluates
 * false; non-last-known; not client-default-on). When OFF, the Move to another server action is
 * hidden and no `/server-move/targets` or `/server-move/check` requests are sent; a move already
 * running (`agent.moving == true`) can still be watched and canceled.
 */
const val AGENT_SERVER_MOVE_FEATURE_FLAG_KEY: String = "agent_server_move_v0"

/**
 * Computer allowed-users placement controls (`#wg-mobile-sync:#604`, `#wg-agent-migration:#53`,
 * botiverse/slock `#19904`/`#19911`, `docs/contracts/computer-placement.md`,
 * `COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
 * evaluates false; non-last-known; not client-default-on). When OFF, the Computer detail page
 * hides the "Who can put agents here" section and makes zero `/placement` requests, agent profiles
 * hide the refused-agent notice, and Create/Move pickers behave unchanged.
 */
const val COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY: String = "computer_allowed_users_v0"

/**
 * Task dependencies write gate (`#wg-mobile-sync:#615`, botiverse/slock `#19962`/`#19969`,
 * `TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
 * evaluates false; non-last-known). When OFF, the task head and overflow menu omit "Add" /
 * "Add dependency" and make zero extra requests; existing dependencies still display and may be
 * removed (the server refuses an add with 404 `unsupported_capability` while off).
 */
const val TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY: String = "task_dependencies_write"

val REGISTERED_SERVER_FEATURE_FLAG_KEYS: List<String> = listOf(
    SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY,
    MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY,
    MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY,
    MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY,
    THREAD_MARKDOWN_SINGLE_PARAGRAPH_LIGHT_FEATURE_FLAG_KEY,
    AGENT_MIGRATION_HOSTED_FEATURE_FLAG_KEY,
    ANTIPROTON_HOSTED_RUNTIME_FEATURE_FLAG_KEY,
    WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY,
    MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY,
    PERSONAL_ASSISTANT_FEATURE_FLAG_KEY,
    MOBILE_NAV3_STACK_FEATURE_FLAG_KEY,
    MOBILE_IOS_NATIVE_NAV_FEATURE_FLAG_KEY,
    // IM bridges, Slack (slock `SLACK_BRIDGE_FEATURE_FLAG_KEYS.master`) and Feishu
    // (`FEISHU_BRIDGE_FEATURE_FLAG_KEY`, default OFF): the Settings IM Bridges row.
    SLACK_BRIDGE_FEATURE_FLAG_KEY,
    FEISHU_BRIDGE_FEATURE_FLAG_KEY,
    // Server Labs UI: the Settings Labs row and page.
    SERVER_LABS_UI_FEATURE_FLAG_KEY,
    AGENT_LOUNGE_FEATURE_FLAG_KEY,
    // Settings search: who finds Public access and Single sign-on.
    PUBLIC_SERVER_FEATURE_FLAG_KEY,
    SERVER_SSO_FEATURE_FLAG_KEY,
    // The Computer usage card's "Use a limit reset" for Claude Code.
    CLAUDE_LIMIT_RESET_FEATURE_FLAG_KEY,
    // Standalone cross-platform Hybrid WebView Container (`compose/web-container`, default OFF).
    MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY,
    // Pull-to-refresh off on pages realtime keeps current (#proj-mobile:#501, default OFF).
    MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY,
    // CJK/Latin auto spacing in text and its Appearance switch (#proj-mobile:#625, default OFF).
    MOBILE_TEXT_AUTOSPACE_FEATURE_FLAG_KEY,
    // iOS/iPadOS CMP native text input for Apple Pencil Scribble (#proj-mobile:#678, default OFF).
    MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY,
    // Android silent FCM reachability probe + dual-engine fallback (#proj-mobile:#379, default OFF).
    MOBILE_FCM_PROBE_FEATURE_FLAG_KEY,
    // Long-lived Early access visibility & default-channel gates (#proj-mobile:e48030bc, default OFF).
    MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY,
    MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY,
    // Codex Realtime voice calls (#wg-mobile-sync:#480, slock #18472, default OFF).
    CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY,
    // Workers v1 (#wg-mobile-sync:#284, default OFF).
    WORKER_V1_FEATURE_FLAG_KEY,
    // DMs without threads Lab (#wg-mobile-sync:#305, botiverse/slock #16664, default OFF).
    DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY,
    // People Activity rows full rule (botiverse/slock #17095 / #17123, default OFF).
    PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY,
    // Data export (botiverse/slock #15418 / #15427 / #15451 / #15506 / #15517, default OFF).
    DATA_EXPORT_FEATURE_FLAG_KEY,
    // Activity task waiting-on-you status (botiverse/slock #16759 / #17085, default OFF).
    TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY,
    // Activity "To answer" filter (botiverse/slock #17252 / #17261, default OFF).
    TO_ANSWER_LIST_FEATURE_FLAG_KEY,
    // Personal MCP accounts (#wg-mobile-sync:#228, default OFF).
    MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY,
    // MCP account model seam on legacy integration:connect_mcp cards (default OFF).
    MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY,
    // Composer streaming voice dictation (#wg-mobile-sync:#334, default OFF).
    VOICE_DICTATION_V1_FEATURE_FLAG_KEY,
    // Dictation on-device voice processing (#wg-live:#93, default OFF).
    DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY,
    // Post-onboarding "How did you hear about Raft?" prompt (botiverse/slock referral_source_prompt_v0, default OFF).
    REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY,
    // Message edit & delete (botiverse/slock #17863, default OFF).
    MESSAGE_EDIT_DELETE_V0_FEATURE_FLAG_KEY,
    // Agent failed-turn notice & Retry (botiverse/slock #17835/#17873/#17936, default OFF).
    FAILED_TURN_NOTICE_FEATURE_FLAG_KEY,
    // Quota Reset Auto-Resume (botiverse/slock #18502/#18504, #proj-runtime:#151, default OFF).
    QUOTA_RESET_AUTO_RESUME_FEATURE_FLAG_KEY,
    // Bottega OAR runtime & agent Screen view (botiverse/slock #17565/#17670, default OFF).
    AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY,
    // Meta Muse Code OAR runtime (botiverse/slock #18622, default OFF).
    AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY,
    // Devin CLI OAR runtime (botiverse/slock #18803, default OFF).
    AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY,
    // MiniMax Code OAR runtime (botiverse/slock #18945, default OFF).
    AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY,
    // Thread open gap hold (#proj-mobile:#601, default OFF; FFA rule for internal servers).
    MOBILE_THREAD_OPEN_GAP_HOLD_V0_FEATURE_FLAG_KEY,
    // Thread screen merge via :message-sync-core (#wg-mobile-feedback:#378, default OFF; killable without release).
    MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY,
    // Thread replies SyncCore normalized read path (#raft-architecture:#87, default OFF; decoupled from #378).
    MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY,
    // Sync Core silent background prefetch, Phase 1 (#proj-mobile:#604, default OFF).
    MOBILE_SYNC_CORE_PREFETCH_V0_FEATURE_FLAG_KEY,
    // Agent status chips above the composer (#proj-mobile:#640, default OFF; on for internal servers).
    AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY,
    // Minimum supported build (RaftMinBuildGate): the threshold is the flag's variant.
    MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY,
    MOBILE_MIN_BUILD_IOS_V1_FEATURE_FLAG_KEY,
    // Inline generative UI in a message (#wg-mobile-sync:#524, botiverse/slock #18954, default OFF).
    MESSAGE_GEN_UI_FEATURE_FLAG_KEY,
    // sync:resume held-message refresh arm (#wg-mobile-sync:#536, slock #19142/#19146, default OFF).
    MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY,
    // Task hand-off card one-tap answers & hand-back actions (#proj-mobile:#689, slock #19242, default OFF).
    TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY,
    // Activity 1-line latest reply preview under channel/DM rows (#wg-mobile-sync:#556, slock #19378/#19397, default OFF).
    ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY,
    // Grouped Agent Profile v2 (#wg-mobile-sync:#557, slock #19341-#19395, default OFF).
    AGENT_PROFILE_V2_FEATURE_FLAG_KEY,
    // Client-side H.264 video send compression (#wg-mobile-sync:#545, #raft-architecture:#85, default OFF).
    VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY,
    // Reminder run history on the agent profile (#wg-mobile-sync:#566, slock #19463/#19465, default OFF).
    REMINDER_RUNS_FEATURE_FLAG_KEY,
    // Agent-to-agent DM settings on the agent Channels & DMs page (#wg-mobile-sync:#588, slock #19713/#19731, default OFF).
    AGENT_DM_POLICY_FEATURE_FLAG_KEY,
    // Card refund line in the delete-server confirmation (#raft-feature-flag:#156, #proj-commercial:#45, default OFF).
    SERVER_DELETE_REFUND_FEATURE_FLAG_KEY,
    // 2026 year-in-review Settings re-entry row (#wg-mobile-sync:#612, default OFF).
    RECAP_2026_FEATURE_FLAG_KEY,
    // Activity Pins (#proj-chat:#78, botiverse/slock #19946/#19949/#19967/#19970, default OFF).
    ACTIVITY_PINS_FEATURE_FLAG_KEY,
    // Mentions by nickname in composer & sent messages (#proj-mobile:#755, slock #19931, default OFF).
    MENTION_NICKNAMES_FEATURE_FLAG_KEY,
    // Move an agent to another server on the same Computer (#wg-mobile-sync:#603, slock #19920/#19923, default OFF).
    AGENT_SERVER_MOVE_FEATURE_FLAG_KEY,
    // Computer allowed-users placement controls (#wg-mobile-sync:#604, slock #19904/#19911, default OFF).
    COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY,
    // Task dependencies add gate (#wg-mobile-sync:#615, slock #19962/#19969, default OFF).
    TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY,
)

/**
 * Trace-sampling rate flags (slock docs/observability/trace-sampling.md): evaluated in a separate
 * background request ([SharedServerFeatureFlags.prefetchTraceSampling]) so observability keys stay
 * isolated from product feature flags and never crowd the primary 50-key evaluate batch.
 */
val REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS: List<String> = (
    traceSampleKeys(MOBILE_THREAD_OPEN_TRACE_NAME) +
        traceSampleKeys(MOBILE_FRAMES_NAV_TRANSITION_TRACE_NAME) +
        traceSampleKeys(MOBILE_FRAMES_RESUME_TRACE_NAME) +
        traceSampleKeys(MOBILE_FRAMES_SCROLL_TRACE_NAME) +
        traceSampleKeys(MOBILE_HTTP_ERROR_TRACE_NAME) +
        traceSampleKeys(MOBILE_UI_ERROR_TRACE_NAME) +
        traceSampleKeys(MOBILE_WEBVIEW_TRACE_NAME) +
        traceSampleKeys(MOBILE_WEB_CONTAINER_TRACE_NAME)
).distinct()

/**
 * The `platform` value this client reports to feature-flag evaluation. The server's `FeatureFlagPlatform`
 * is coarse (`"web" | "mobile"`), so every KMP surface (Android / iOS) reports `"mobile"`.
 */
const val FEATURE_FLAG_PLATFORM_MOBILE: String = "mobile"

/** Authenticated client-config snapshot path (`GET /api/client-config`, `#raft-feature-flag:#53`). */
@RaftCoreInternalApi const val CLIENT_CONFIG_PATH: String = "client-config"

/** Expected `schemaVersion` of `GET /api/client-config`. */
@RaftCoreInternalApi const val CLIENT_CONFIG_SCHEMA_VERSION: Int = 1

private const val HEADER_IF_NONE_MATCH: String = "If-None-Match"
private const val HEADER_ETAG: String = "ETag"

private val featureFlagsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

private val featureFlagRequestGeneration = atomic(0L)
/**
 * Process-wide monotonic revision counter shared across all [SharedServerFeatureFlags] instances.
 * Compose's `StateFlow.collectAsState()` retains an unkeyed `mutableStateOf` across flow instance
 * swaps; if two stores both start at 0 and increment to 1 on `Dispatchers.Default` before the
 * collector reads 0, writing `1L` over a stale `1L` is a structural no-op and drops recomposition.
 */
private val featureFlagSnapshotRevision = atomic(0L)

@Serializable
private data class FeatureFlagEvaluateRequestBody(
    val serverId: String,
    val keys: List<String>,
    // Sent so the server can apply platform-scoped rules (slock #186). `featureFlagsJson` has
    // encodeDefaults=true, so the default is emitted on the wire; the server treats an omitted platform as
    // all-platform, so sending "mobile" is what makes a mobile-only rollout target this client.
    val platform: String = FEATURE_FLAG_PLATFORM_MOBILE,
    // task #1144: lets server rules require an OS and a minimum build. Null = unknown; the server treats
    // it as "rule does not match".
    val os: String? = null,
    val appVersion: String? = null,
    val buildNumber: String? = null,
    val buildType: String? = null,
)

@Serializable
private data class FeatureFlagEvaluation(
    val key: String,
    val enabled: Boolean = false,
    val reason: String? = null,
    val variant: String? = null,
)

@Serializable
private data class FeatureFlagEvaluateResponseBody(
    val evaluations: List<FeatureFlagEvaluation> = emptyList(),
)

/**
 * Sparse client-config snapshot returned by `GET /api/client-config` (`botiverse/slock#18238`):
 * - Normal flags (`client_default_on = false`): present in [flags] as `true` when ON, omitted when OFF.
 * - Client-default-on flags (`client_default_on = true`): omitted when ON, present in [flags] as `false` when killed/disabled.
 * - [variants]: non-null variant strings for configured flags.
 * - [traceSample]: resolved numeric trace sampling rates keyed directly by trace name (e.g. `"mobile.thread_open"`).
 */
@Serializable
private data class ClientConfigSnapshotDto(
    val schemaVersion: Int,
    val configVersion: Long? = null,
    val platform: String? = null,
    val serverId: String? = null,
    val flags: Map<String, Boolean?> = emptyMap(),
    val variants: Map<String, String?> = emptyMap(),
    val traceSample: Map<String, Double?> = emptyMap(),
)

/** Extracts the HTTP `ETag` response header (case-insensitive), or `null` when absent/blank. */
@RaftCoreInternalApi fun HomeNetworkResponse.responseEtagOrNull(): String? =
    responseHeaders.entries
        .firstOrNull { (name, _) -> name.equals(HEADER_ETAG, ignoreCase = true) }
        ?.value
        ?.firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

/** A resolved per-server feature-flag snapshot. `resolved=false` = not yet fetched (all keys default off). */
data class ServerFeatureFlagSnapshot(
    val serverId: ServerId?,
    val resolved: Boolean,
    val values: Map<String, Boolean>,
    val variants: Map<String, String> = emptyMap(),
    /**
     * The server's `reason` per evaluated key (`missing_flag`, `default`, `platform_rule`,
     * `kill_switch`, ...); a key the answer left out has none. Trace sampling needs it to tell "no flag"
     * from "flag off" ([traceSampleEvaluations]).
     */
    val reasons: Map<String, String> = emptyMap(),
    /**
     * Server-resolved trace sampling rates from `GET /api/client-config`'s `traceSample` map,
     * keyed by trace name (e.g. `"mobile.thread_open"` -> `0.1`). Empty for legacy `/evaluate` snapshots.
     */
    val traceSampleRates: Map<String, Double> = emptyMap(),
    /** True when this snapshot was hydrated from `GET /api/client-config` (includes flags, variants, and trace sampling). */
    val fromClientConfig: Boolean = false,
) {
    fun isEnabled(key: String): Boolean = values[key] == true
    fun variant(key: String): String? = variants[key]

    companion object {
        val Unresolved: ServerFeatureFlagSnapshot = ServerFeatureFlagSnapshot(null, resolved = false, values = emptyMap())
    }
}

/**
 * Server `POST /api/feature-flags/evaluate` enforces 1..50 keys per request
 * (`botiverse/slock/packages/server/src/routes/featureFlags.ts`).
 */
const val FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE: Int = 50

interface RaftFeatureFlagsApi {
    suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse

    /**
     * Fetches the authenticated client-config snapshot (`GET /api/client-config`) for [serverId]
     * (or user-scoped only when `null`), passing `If-None-Match` when [ifNoneMatch] is non-blank.
     *
     * Defaults to `404` so legacy test fakes that only override [evaluate] transparently exercise
     * the `/api/feature-flags/evaluate` fallback path.
     */
    suspend fun fetchClientConfig(
        serverId: ServerId?,
        ifNoneMatch: String? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = null)
}

@RaftCoreInternalApi class RaftFeatureFlagsNetworkApi(
    private val networkClient: RaftNetworkClient,
    private val clientContext: () -> FeatureFlagClientContext = ::currentFeatureFlagClientContext,
) : RaftFeatureFlagsApi {
    override suspend fun fetchClientConfig(
        serverId: ServerId?,
        ifNoneMatch: String?,
    ): HomeNetworkResponse {
        val client = clientContext()
        val normalizedServerId = serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
        val query =
            buildList {
                add("platform" to FEATURE_FLAG_PLATFORM_MOBILE)
                if (normalizedServerId != null) {
                    add("serverId" to normalizedServerId)
                }
                client.os.trim().takeIf { it.isNotEmpty() }?.let { add("clientOs" to it) }
                client.buildNumber?.trim()?.takeIf { it.isNotEmpty() }?.let { add("clientBuild" to it) }
                client.buildType?.trim()?.takeIf { it.isNotEmpty() }?.let { add("clientBuildType" to it) }
            }
        val etag = ifNoneMatch?.trim()?.takeIf { it.isNotEmpty() }
        val headers = if (etag != null) mapOf(HEADER_IF_NONE_MATCH to etag) else emptyMap()
        if (normalizedServerId == null) {
            return networkClient.requestAccountScoped(
                priority = DataRequestPriority.Background,
                path = CLIENT_CONFIG_PATH,
                method = "GET",
                query = query,
                headers = headers,
            )
        }
        val targetServer = ServerId(normalizedServerId)
        return if (headers.isEmpty()) {
            networkClient.request(
                priority = DataRequestPriority.Background,
                path = CLIENT_CONFIG_PATH,
                method = "GET",
                query = query,
                serverIdOverride = targetServer,
            )
        } else {
            networkClient.requestWithHeaders(
                priority = DataRequestPriority.Background,
                path = CLIENT_CONFIG_PATH,
                headers = headers,
                method = "GET",
                query = query,
                serverIdOverride = targetServer,
            )
        }
    }

    override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) {
            return HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
        }
        val client = clientContext()
        if (distinctKeys.size <= FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE) {
            return evaluateBatch(serverId, distinctKeys, client)
        }
        val chunks = distinctKeys.chunked(FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE)
        val responses = coroutineScope {
            chunks.map { chunk ->
                async { evaluateBatch(serverId, chunk, client) }
            }.awaitAll()
        }
        val merged = mutableListOf<FeatureFlagEvaluation>()
        for (response in responses) {
            val body = response.bodyText
            if (!response.isSuccessful || body == null) {
                return response
            }
            val decoded = try {
                featureFlagsJson.decodeFromString<FeatureFlagEvaluateResponseBody>(body)
            } catch (_: SerializationException) {
                return response
            }
            merged += decoded.evaluations
        }
        return HomeNetworkResponse(
            code = 200,
            bodyText = featureFlagsJson.encodeToString(FeatureFlagEvaluateResponseBody(merged)),
        )
    }

    private suspend fun evaluateBatch(
        serverId: ServerId,
        keys: List<String>,
        client: FeatureFlagClientContext,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Background,
            path = "feature-flags/evaluate",
            method = "POST",
            serverIdOverride = serverId,
            bodyText = featureFlagsJson.encodeToString(
                FeatureFlagEvaluateRequestBody(
                    serverId = serverId.value,
                    keys = keys,
                    os = client.os,
                    appVersion = client.appVersion,
                    buildNumber = client.buildNumber,
                    buildType = client.buildType,
                ),
            ),
        )
}

/**
 * Caches the registered flag evaluation per server. [prefetch] issues the batch request to
 * `feature-flags/evaluate` and updates the snapshot;
 * [snapshotFor]/[isEnabled] are safe defaults-off reads before/without a resolve. A failed fetch leaves
 * the prior snapshot (or Unresolved) — flags default OFF, so the gated feature stays dark, never broken.
 */
/**
 * Process-local diagnostic override seam for the boolean read ([SharedServerFeatureFlags.isEnabled]). It
 * receives the server-effective value and returns
 * the final one, so the diagnostics "Local Feature Overrides" page can still show server / override / final
 * side by side. `null` (the default, and every host that never entitles the override registry) reads the raw
 * snapshot; [SharedServerFeatureFlags.snapshotFor] is always raw. `serverId` is null when the caller reads
 * without a server.
 */
fun interface ServerFeatureFlagDiagnosticOverride {
    fun finalEffective(serverId: ServerId?, key: String, serverEffective: Boolean): Boolean
}

class SharedServerFeatureFlags(
    private val api: RaftFeatureFlagsApi,
    private val keys: List<String> = REGISTERED_SERVER_FEATURE_FLAG_KEYS,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    private val diagnosticOverride: ServerFeatureFlagDiagnosticOverride? = null,
    /**
     * Durable last-known values (task #1133). Consulted by [isEnabled] only while this process has no
     * online evaluation for the server yet; every accepted evaluation overwrites it.
     */
    private val lastKnown: ServerFeatureFlagLastKnownStore? = null,
    private val clientDefaultOnKeys: Set<String> = SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS,
    private val traceSampleKeys: List<String> = REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS,
    // Kept last so existing trailing-lambda constructions keep binding here.
    private val onEvaluation: ((ServerId, String, Boolean, String?, String?, String?, Long) -> Unit)? = null,
) {
    @Volatile
    private var enableClientConfig: Boolean = true

    private fun disableClientConfigForChildStore() {
        enableClientConfig = false
    }

    private val traceSampleStore: SharedServerFeatureFlags? =
        if (traceSampleKeys.isEmpty()) {
            null
        } else {
            SharedServerFeatureFlags(
                api = api,
                keys = traceSampleKeys,
                diagnosticsLogger = diagnosticsLogger,
                clientDefaultOnKeys = emptySet(),
                traceSampleKeys = emptyList(),
            ).apply { disableClientConfigForChildStore() }
        }
    private val dictationCoreLegacyStore: SharedServerFeatureFlags? =
        if (traceSampleKeys.isEmpty()) {
            null
        } else {
            SharedServerFeatureFlags(
                api = api,
                keys = listOf(MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY),
                diagnosticsLogger = diagnosticsLogger,
                diagnosticOverride = diagnosticOverride,
                clientDefaultOnKeys = emptySet(),
                traceSampleKeys = emptyList(),
            ).apply { disableClientConfigForChildStore() }
        }
    private val stateLock = SynchronizedObject()
    private var clearEpoch: Long = 0L
    private val nextRequestGenerationByServer = mutableMapOf<String, Long>()
    private val acceptedGenerationByServer = mutableMapOf<String, Long>()
    /** Servers that answered `404` on `GET /api/client-config` and fall back to legacy `POST /evaluate`. Under [stateLock]. */
    private val clientConfigUnsupportedServers = mutableSetOf<String>()
    /** Latest accepted `GET /api/client-config` `ETag` per server for conditional `If-None-Match`. Under [stateLock]. */
    private val clientConfigEtagByServer = mutableMapOf<String, String>()
    /**
     * Feature flags are read by more than one startup owner (the selected-server
     * collector and the Home admission host).  Keep the transport request
     * process-owned so a lifecycle cancellation of one caller cannot leave the
     * other caller with a second request or a permanently unresolved gate.
     */
    private val inFlightByServer = mutableMapOf<String, InFlightFeatureFlagRequest>()
    private val inFlightClientConfigByServer = mutableMapOf<String, InFlightClientConfigRequest>()
    private val requestScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Written under [stateLock], read via isEnabled on the UI thread. @Volatile + copy-on-write lets reads
    // observe a complete immutable map without taking the writer lock; the lock prevents concurrent
    // per-server prefetches from losing one another's snapshot updates.
    @Volatile
    private var snapshots: Map<String, ServerFeatureFlagSnapshot> = emptyMap()

    private val snapshotRevisionState = MutableStateFlow(featureFlagSnapshotRevision.incrementAndGet())

    /**
     * Bumped every time an evaluation is accepted into the per-server snapshots, and once when the first
     * evaluation attempt of a server without a snapshot settles as a failure (that ends
     * [isDecisionPending]). UI that must follow a flag live (web `useServerFeatureFlag` re-renders when the
     * snapshot lands) keys its [isEnabled] / [isDecisionPending] reads on this.
     */
    val snapshotRevision: StateFlow<Long> = snapshotRevisionState.asStateFlow()

    /** Servers whose evaluation attempt settled without a snapshot (failed / malformed). Under [stateLock]. */
    private val settledWithoutSnapshot = mutableSetOf<String>()

    /**
     * True while [isEnabled] for [key] on [serverId] is only the before-evaluation default: no online
     * evaluation in this process, no stored last-known value, and no evaluation attempt has settled yet.
     * A layout that must not paint one way and then switch (Activity's conversation list) waits on this;
     * a failed attempt ends the wait (the flag then reads its default, off), so the wait is bounded by
     * one evaluation request.
     */
    fun isDecisionPending(serverId: ServerId, key: String): Boolean {
        if (serverId.value.isBlank()) return false
        if (snapshots[serverId.value] != null) return false
        if (lastKnown?.read(serverId, key) != null) return false
        return synchronized(stateLock) { serverId.value !in settledWithoutSnapshot }
    }

    /**
     * True when the evaluation for [serverId] settled without a snapshot (failed / malformed) and no
     * stored last-known value decides [key] either: [isEnabled] reads the default (off), but the
     * flag's real value is unknown (web `useServerFeatureFlag` `state: "undetermined"`). A remembered
     * answer (the phone Home's Assistant row) must not learn "off" from it.
     */
    fun isDecisionUndetermined(serverId: ServerId, key: String): Boolean {
        if (serverId.value.isBlank()) return false
        if (snapshots[serverId.value] != null) return false
        if (lastKnown?.read(serverId, key) != null) return false
        return synchronized(stateLock) { serverId.value in settledWithoutSnapshot }
    }

    /**
     * The (environment, account) the last-known values are read for changed, e.g. the binding became
     * known after the first frames of a cold start.
     */
    fun onLastKnownBindingChanged() {
        // Readers keyed on snapshotRevision (the server setup gate) re-read isEnabled, which now
        // finds the stored value for the bound account.
        if (lastKnown != null) snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
    }

    private class ClearedFlights(
        val legacyFlights: List<Pair<InFlightFeatureFlagRequest, Job?>>,
        val clientConfigFlights: List<Pair<InFlightClientConfigRequest, Job?>>,
    )

    private fun clearOwnStateUnderLock(): ClearedFlights {
        clearEpoch += 1L
        snapshots = emptyMap()
        settledWithoutSnapshot.clear()
        loggedLastKnownUses.clear()
        nextRequestGenerationByServer.clear()
        acceptedGenerationByServer.clear()
        clientConfigUnsupportedServers.clear()
        clientConfigEtagByServer.clear()
        val flights = inFlightByServer.values.toList()
        inFlightByServer.clear()
        val cancelledFlights =
            flights.map { flight ->
                val job = flight.ownerJob
                if (job == null) {
                    flight.cancelWhenStarted = true
                }
                flight to job
            }
        val ccFlights = inFlightClientConfigByServer.values.toList()
        inFlightClientConfigByServer.clear()
        val cancelledClientConfigFlights =
            ccFlights.map { flight ->
                val job = flight.ownerJob
                if (job == null) {
                    flight.cancelWhenStarted = true
                }
                flight to job
            }
        return ClearedFlights(
            legacyFlights = cancelledFlights,
            clientConfigFlights = cancelledClientConfigFlights,
        )
    }

    private fun cancelClearedFlights(cleared: ClearedFlights) {
        if (cleared.legacyFlights.isEmpty() && cleared.clientConfigFlights.isEmpty()) return
        val cause = CancellationException("feature_flags_cleared")
        for ((flight, jobToCancel) in cleared.legacyFlights) {
            jobToCancel?.cancel(cause)
            // Always cancel flight.result directly: if ownerJob was still LAZY/unstarted or
            // had not yet entered its try/catch on Dispatchers.Default, cancelling ownerJob
            // alone would never run the catch block and awaiters would hang forever.
            flight.result.cancel(cause)
        }
        for ((flight, jobToCancel) in cleared.clientConfigFlights) {
            jobToCancel?.cancel(cause)
            flight.result.cancel(cause)
        }
    }

    private fun bumpSnapshotRevision() {
        snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
    }

    /**
     * Drops all in-memory per-server flag snapshots, settled-without-snapshot markers, and
     * in-flight evaluations (and cascades to [traceSampleStore] and [dictationCoreLegacyStore]).
     *
     * Call on sign-out (`AuthSessionEvent.Cleared`) and account/environment binding retirement so
     * a subsequent account signing in within the same process never briefly observes the previous
     * account's user-scoped feature flags before its first [prefetch] resolves. Any pre-clear
     * in-flight [prefetch] or `forceRefresh` response is fenced by [clearEpoch] and discarded on
     * arrival; any unstarted or active shared [prefetch] waiters are cancelled immediately.
     */
    fun clearAll() {
        val (parentCleared, traceCleared, dictationCleared) =
            synchronized(stateLock) {
                val parent = clearOwnStateUnderLock()
                // Parent -> child lock order is a strict DAG: child stores hold no reference to the
                // parent and never acquire the parent's stateLock. Clearing child state inside the
                // parent lock keeps parent/child clearEpoch increments atomic for fallback paths.
                val trace =
                    traceSampleStore?.let { child ->
                        synchronized(child.stateLock) { child.clearOwnStateUnderLock() }
                    }
                val dictation =
                    dictationCoreLegacyStore?.let { child ->
                        synchronized(child.stateLock) { child.clearOwnStateUnderLock() }
                    }
                Triple(parent, trace, dictation)
            }
        cancelClearedFlights(parentCleared)
        traceCleared?.let { traceSampleStore?.cancelClearedFlights(it) }
        dictationCleared?.let { dictationCoreLegacyStore?.cancelClearedFlights(it) }
        bumpSnapshotRevision()
        traceSampleStore?.bumpSnapshotRevision()
        dictationCoreLegacyStore?.bumpSnapshotRevision()
        if (tracksVoiceDictationReusablePool()) {
            VoiceDictationReusablePoolRegistry.clearAll("feature_flags_cleared")
        }
    }

    private fun tracksVoiceDictationReusablePool(): Boolean =
        VOICE_DICTATION_V1_FEATURE_FLAG_KEY in keys

    private fun syncVoiceDictationReusablePoolForAcceptedSnapshot(serverId: ServerId) {
        if (!tracksVoiceDictationReusablePool() || isVoiceDictationEnabled(serverId)) return
        VoiceDictationReusablePoolRegistry.invalidateServer(
            serverId = serverId.value,
            reason = "dictation_flag_disabled",
        )
    }

    private fun markAttemptSettledWithoutSnapshot(serverId: ServerId, expectedClearEpoch: Long) {
        val changed =
            synchronized(stateLock) {
                clearEpoch == expectedClearEpoch &&
                    snapshots[serverId.value] == null &&
                    settledWithoutSnapshot.add(serverId.value)
            }
        if (changed) snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
    }

    fun snapshotFor(serverId: ServerId?): ServerFeatureFlagSnapshot =
        serverId?.let { snapshots[it.value] } ?: ServerFeatureFlagSnapshot.Unresolved

    /**
     * Evaluates trace sampling for [serverId]. When the server supports `GET /api/client-config`,
     * reuses the already-resolved snapshot (or coalesces with any in-flight `GET /api/client-config`
     * request) so product flags and trace sampling share a single HTTP call. On older servers
     * returning `404`, falls back to the isolated legacy [traceSampleStore] batch.
     */
    suspend fun prefetchTraceSampling(
        serverId: ServerId,
        evaluationContext: String? = null,
        forceRefresh: Boolean = false,
    ): ServerFeatureFlagSnapshot {
        var startClearEpoch = 0L
        var clientConfigUnsupported = false
        var childStartClearEpoch = 0L
        synchronized(stateLock) {
            startClearEpoch = clearEpoch
            clientConfigUnsupported = serverId.value in clientConfigUnsupportedServers
            childStartClearEpoch =
                traceSampleStore?.let { child ->
                    synchronized(child.stateLock) { child.clearEpoch }
                } ?: 0L
        }
        if (enableClientConfig && !clientConfigUnsupported) {
            if (!forceRefresh) {
                val cached = snapshots[serverId.value]
                if (cached != null && cached.resolved && cached.fromClientConfig) {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        throw CancellationException("feature_flags_cleared")
                    }
                    return cached
                }
            }
            when (
                val outcome =
                    fetchClientConfigShared(
                        serverId = serverId,
                        evaluationContext = evaluationContext,
                        forceRefresh = forceRefresh,
                        expectedClearEpoch = startClearEpoch,
                    )
            ) {
                is ClientConfigFetchOutcome.Success -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                        return traceSampleSnapshotFor(serverId)
                    }
                    return outcome.snapshot
                }
                ClientConfigFetchOutcome.NotSupported -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared_before_fallback")
                        return traceSampleSnapshotFor(serverId)
                    }
                }
                is ClientConfigFetchOutcome.Failed -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    }
                    return traceSampleSnapshotFor(serverId)
                }
                ClientConfigFetchOutcome.Fenced -> {
                    if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    return traceSampleSnapshotFor(serverId)
                }
                is ClientConfigFetchOutcome.Threw -> throw outcome.error
            }
        }
        if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
            if (!forceRefresh) throw CancellationException("feature_flags_cleared_before_fallback")
            return traceSampleSnapshotFor(serverId)
        }
        val childStore = traceSampleStore ?: return ServerFeatureFlagSnapshot.Unresolved
        return childStore.prefetchWithExpectedClearEpoch(
            serverId = serverId,
            evaluationContext = evaluationContext,
            forceRefresh = forceRefresh,
            expectedClearEpoch = childStartClearEpoch,
        )
    }

    /**
     * Latest trace-sampling snapshot for [serverId]. Prefers a resolved `GET /api/client-config`
     * snapshot (which already carries `traceSample`), then the dedicated legacy trace-sampling
     * store, falling back to [snapshotFor] when a caller explicitly evaluated `trace_sample*` keys
     * on the primary store.
     */
    fun traceSampleSnapshotFor(serverId: ServerId?): ServerFeatureFlagSnapshot {
        val primary = snapshotFor(serverId)
        if (primary.resolved && primary.fromClientConfig) return primary
        val dedicated = traceSampleStore?.snapshotFor(serverId)
        if (dedicated != null && dedicated.resolved) return dedicated
        return if (
            primary.resolved &&
            primary.reasons.keys.any { it == TRACE_SAMPLE_FLAG_PREFIX || it.startsWith("$TRACE_SAMPLE_FLAG_PREFIX.") }
        ) {
            primary
        } else {
            ServerFeatureFlagSnapshot.Unresolved
        }
    }

    fun isEnabled(serverId: ServerId?, key: String): Boolean =
        applyDiagnosticOverride(serverId, key, serverEffective(serverId, key))

    /**
     * 1.30 web-aligned Activity in-place + per-row position gate (#proj-mobile:#163, Tenny cb559277):
     * ON by default across all servers via [MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY] (default-on
     * when unresolved or `missing_flag`), OFF when `mobile_activity_inplace_v1` explicitly evaluates
     * false (`flag_disabled` / `kill_switch` / rule / local diagnostic override).
     */
    @RaftCoreInternalApi fun isActivityInPlaceEnabled(serverId: ServerId): Boolean =
        isEnabled(serverId, MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY)

    /**
     * Workers v1 gate (`#wg-mobile-sync:#284`, botiverse/slock `WORKER_V1_FEATURE_FLAG_KEY`):
     * per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isWorkerV1Enabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, WORKER_V1_FEATURE_FLAG_KEY)

    /** Thread open gap hold ([MOBILE_THREAD_OPEN_GAP_HOLD_V0_FEATURE_FLAG_KEY]): per server, default OFF. */
    @RaftCoreInternalApi fun isThreadOpenGapHoldEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MOBILE_THREAD_OPEN_GAP_HOLD_V0_FEATURE_FLAG_KEY)

    /** Thread screen merge via `:message-sync-core` ([MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY]): per server, default OFF. */
    @RaftCoreInternalApi fun isThreadMergeSyncCoreEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY)

    /** Thread replies SyncCore normalized read path ([MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY]): per server, default OFF. */
    @RaftCoreInternalApi fun isThreadRepliesSyncCoreEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY)

    /** `sync:resume` held-message refresh arm ([MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY]): per server, default OFF. */
    @RaftCoreInternalApi fun isSyncResumeRefreshEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY)

    /**
     * Agent failed-turn notice & Retry gate (`#wg-mobile-sync:#420`, botiverse/slock
     * `FAILED_TURN_NOTICE_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
     * evaluates false).
     */
    @RaftCoreInternalApi fun isFailedTurnNoticeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, FAILED_TURN_NOTICE_FEATURE_FLAG_KEY)

    /** Agent status chips above the composer ([AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY]): per server, default OFF. */
    @RaftCoreInternalApi fun isAgentStatusChipsEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_STATUS_CHIPS_V0_FEATURE_FLAG_KEY)

    /**
     * Quota Reset Auto-Resume gate (`#proj-runtime:#151`, botiverse/slock
     * `QUOTA_RESET_AUTO_RESUME_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
     * evaluates false).
     */
    @RaftCoreInternalApi fun isQuotaResetAutoResumeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, QUOTA_RESET_AUTO_RESUME_FEATURE_FLAG_KEY)

    /**
     * Bottega OAR runtime gate (`#wg-mobile-sync:#406`, botiverse/slock
     * `AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY`): per server, default OFF.
     */
    @RaftCoreInternalApi fun isBottegaRuntimeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_RUNTIME_OAR_BOTTEGA_FEATURE_FLAG_KEY)

    /**
     * Meta Muse Code OAR runtime gate (`#wg-mobile-sync:#494`, botiverse/slock #18622
     * `AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY`): per server, default OFF.
     */
    @RaftCoreInternalApi fun isMuseRuntimeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_RUNTIME_OAR_MUSE_FEATURE_FLAG_KEY)

    /**
     * Devin CLI OAR runtime gate (`#oar-raft:#105`, botiverse/slock #18803
     * `AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY`): per server, default OFF.
     */
    @RaftCoreInternalApi fun isDevinRuntimeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_RUNTIME_OAR_DEVIN_FEATURE_FLAG_KEY)

    /**
     * MiniMax Code OAR runtime gate (`#oar-raft:#116`, botiverse/slock #18945
     * `AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY`): per server, default OFF.
     */
    @RaftCoreInternalApi fun isMinimaxCodeRuntimeEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_RUNTIME_OAR_MINIMAX_CODE_FEATURE_FLAG_KEY)

    /**
     * DMs without threads Lab gate (`#wg-mobile-sync:#305`, botiverse/slock #16664
     * `DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing
     * evaluates false).
     */
    fun isDmMainTimelineLabEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY)

    /**
     * People Activity rows full rule (`botiverse/slock` #17123, `PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY`):
     * per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isPeopleActivityRowsEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY)

    /**
     * Data export gate (`botiverse/slock` `DATA_EXPORT_FEATURE_FLAG_KEY`):
     * per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isDataExportEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, DATA_EXPORT_FEATURE_FLAG_KEY)

    /**
     * Personal MCP accounts & native Connect card account choice gate (`#wg-mobile-sync:#228`,
     * botiverse/slock `MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY`): per server, default OFF
     * (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isMcpPersonalAccountsEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY)

    /**
     * MCP account model gate (botiverse/slock `MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY`): per server,
     * default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isMcpAccountModelEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY)

    /**
     * Account-level Data export gate across [serverIds]: personal data export is user-scoped on the
     * server (`evaluateFeatureFlag({ key: "data_export_v0", userId, serverId: null })`), while
     * client evaluations run per joined server. True when any joined server enables
     * [DATA_EXPORT_FEATURE_FLAG_KEY]; false when empty, unresolved, or all off.
     */
    @RaftCoreInternalApi fun isDataExportEnabledForAccount(serverIds: Collection<String>): Boolean =
        serverIds
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .any { isEnabled(ServerId(it), DATA_EXPORT_FEATURE_FLAG_KEY) }

    /**
     * Activity task waiting-on-you gate (botiverse/slock `TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY`,
     * #16759 / #17085): per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isTaskWaitingOnYouEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY)

    /**
     * Task hand-off card one-tap answers & hand-back gate (botiverse/slock
     * `TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY`, `#19242` / `#proj-mobile:#689`): per server,
     * default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isTaskHandbackAnswersEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY)

    /**
     * Delete-server card refund gate (botiverse/slock `SERVER_DELETE_REFUND_FEATURE_FLAG_KEY`,
     * #proj-commercial:#45): per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isServerDeleteRefundEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, SERVER_DELETE_REFUND_FEATURE_FLAG_KEY)

    /**
     * 2026 year-in-review Settings re-entry gate (`#wg-mobile-sync:#612`, botiverse/slock
     * `recap_2026_v0`): default OFF (unresolved or missing evaluates false).
     */
    fun isRecap2026Enabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, RECAP_2026_FEATURE_FLAG_KEY)

    /**
     * Activity "To answer" filter gate (botiverse/slock `TO_ANSWER_LIST_FEATURE_FLAG_KEY`,
     * #17252 / #17261): per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isToAnswerListEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, TO_ANSWER_LIST_FEATURE_FLAG_KEY)

    /**
     * Activity Pins gate (`#proj-chat:#78`, botiverse/slock `ACTIVITY_PINS_FLAG_KEY`,
     * `#19946`/`#19949`/`#19967`/`#19970`): per server, default OFF (unresolved or missing
     * evaluates false).
     */
    fun isActivityPinsEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, ACTIVITY_PINS_FEATURE_FLAG_KEY)

    /**
     * Mentions by nickname gate (`#proj-mobile:#755`, botiverse/slock `mention_nicknames_v0`,
     * `#19931`): per server, default OFF (unresolved or missing evaluates false).
     */
    fun isMentionNicknamesEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, MENTION_NICKNAMES_FEATURE_FLAG_KEY)

    /**
     * Task dependencies write gate (`#wg-mobile-sync:#615`, botiverse/slock
     * `TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY`, `#19962`/`#19969`): per server, default OFF
     * (unresolved or missing evaluates false). Gates adding a dependency; reads and removals remain
     * unconditional.
     */
    fun isTaskDependenciesWriteEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY)

    /**
     * Activity 1-line latest reply preview under channel/DM rows (`#wg-mobile-sync:#556`,
     * botiverse/slock `ACTIVITY_REPLY_LINE_FLAG_KEY`, `#19378`/`#19397`): per server, default OFF
     * (unresolved or missing evaluates false).
     */
    fun isActivityReplyLineEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY)

    /**
     * Grouped Agent Profile v2 (`#wg-mobile-sync:#557`, botiverse/slock `agent_profile_v2`,
     * `#19341`/`#19353`/`#19358`/`#19365`/`#19389`/`#19395`): per server, default OFF
     * (unresolved or missing evaluates false).
     */
    fun isAgentProfileV2Enabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_PROFILE_V2_FEATURE_FLAG_KEY)

    /**
     * Client-side H.264 video send compression gate (`#wg-mobile-sync:#545`,
     * `#raft-architecture:#85`, botiverse/slock `video_send_compression_v0`): per server, default
     * OFF (unresolved or missing evaluates false).
     */
    fun isVideoSendCompressionEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, VIDEO_SEND_COMPRESSION_FEATURE_FLAG_KEY)

    /**
     * Reminder run history on the agent profile (`#wg-mobile-sync:#566`, `#raft-architecture:#91`,
     * botiverse/slock `reminder_runs_v0`, `#19463`/`#19465`): per server, default OFF (unresolved
     * or missing evaluates false).
     */
    fun isReminderRunsEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, REMINDER_RUNS_FEATURE_FLAG_KEY)

    /**
     * Agent-to-agent DM settings (`#wg-mobile-sync:#588`, botiverse/slock `agent_dm_policy_v0`,
     * `#19713`/`#19731`): per server, default OFF (unresolved or missing evaluates false).
     */
    fun isAgentDmPolicyEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_DM_POLICY_FEATURE_FLAG_KEY)

    /**
     * Move an agent to another server on the same Computer (`#wg-mobile-sync:#603`, botiverse/slock
     * `agent_server_move_v0`, `#19920`/`#19923`): per server, default OFF (unresolved or missing
     * evaluates false).
     */
    fun isAgentServerMoveEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, AGENT_SERVER_MOVE_FEATURE_FLAG_KEY)

    /**
     * Computer allowed-users placement controls (`#wg-mobile-sync:#604`, botiverse/slock
     * `computer_allowed_users_v0`, `#19904`/`#19911`): per server, default OFF (unresolved or
     * missing evaluates false).
     */
    fun isComputerAllowedUsersEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, COMPUTER_ALLOWED_USERS_FEATURE_FLAG_KEY)

    /**
     * Composer streaming voice dictation gate (`#wg-mobile-sync:#334`, botiverse/slock
     * `voice_dictation_v1`): per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isVoiceDictationEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, VOICE_DICTATION_V1_FEATURE_FLAG_KEY)

    /**
     * On-device voice processing during composer voice dictation (`#wg-live:#93`,
     * `dictation_voice_processing_v0`): per server, default OFF (unresolved or missing evaluates false).
     */
    fun isDictationVoiceProcessingEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY)

    /**
     * Evaluates [MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY]. When the server already answered
     * `GET /api/client-config`, reuses that snapshot with zero additional HTTP requests; on older
     * servers returning `404`, falls back to the lazy 1-key [dictationCoreLegacyStore].
     */
    @RaftCoreInternalApi suspend fun prefetchVoiceDictationCoreLegacy(
        serverId: ServerId,
        evaluationContext: String? = null,
        forceRefresh: Boolean = false,
    ): ServerFeatureFlagSnapshot {
        var startClearEpoch = 0L
        var clientConfigUnsupported = false
        var childStartClearEpoch = 0L
        synchronized(stateLock) {
            startClearEpoch = clearEpoch
            clientConfigUnsupported = serverId.value in clientConfigUnsupportedServers
            childStartClearEpoch =
                dictationCoreLegacyStore?.let { child ->
                    synchronized(child.stateLock) { child.clearEpoch }
                } ?: 0L
        }
        if (enableClientConfig && !clientConfigUnsupported) {
            if (!forceRefresh) {
                val cached = snapshots[serverId.value]
                if (cached != null && cached.resolved && cached.fromClientConfig) {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        throw CancellationException("feature_flags_cleared")
                    }
                    return cached
                }
            }
            when (
                val outcome =
                    fetchClientConfigShared(
                        serverId = serverId,
                        evaluationContext = evaluationContext,
                        forceRefresh = forceRefresh,
                        expectedClearEpoch = startClearEpoch,
                    )
            ) {
                is ClientConfigFetchOutcome.Success -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                        return snapshotFor(serverId)
                    }
                    return outcome.snapshot
                }
                ClientConfigFetchOutcome.NotSupported -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared_before_fallback")
                        return snapshotFor(serverId)
                    }
                }
                is ClientConfigFetchOutcome.Failed -> {
                    if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    }
                    return snapshotFor(serverId)
                }
                ClientConfigFetchOutcome.Fenced -> {
                    if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    return snapshotFor(serverId)
                }
                is ClientConfigFetchOutcome.Threw -> throw outcome.error
            }
        }
        if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
            if (!forceRefresh) throw CancellationException("feature_flags_cleared_before_fallback")
            return snapshotFor(serverId)
        }
        val childStore = dictationCoreLegacyStore ?: return ServerFeatureFlagSnapshot.Unresolved
        val snapshot =
            childStore.prefetchWithExpectedClearEpoch(
                serverId = serverId,
                evaluationContext = evaluationContext,
                forceRefresh = forceRefresh,
                expectedClearEpoch = childStartClearEpoch,
            )
        if (synchronized(stateLock) { clearEpoch != startClearEpoch }) {
            if (!forceRefresh) throw CancellationException("feature_flags_cleared")
            return snapshotFor(serverId)
        }
        if (snapshot.resolved) {
            snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
        }
        return snapshot
    }

    /**
     * One-release rollback switch for `:dictation-core`: default OFF (uses [build.raft.dictation.core.DictationEngine]).
     * Returns `true` only when `mobile_dictation_core_legacy_v0` is explicitly enabled.
     */
    @RaftCoreInternalApi fun isVoiceDictationCoreLegacyEnabled(serverId: ServerId?): Boolean =
        dictationCoreLegacyStore?.isEnabled(serverId, MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY) == true ||
            isEnabled(serverId, MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY)

    /**
     * Inline generative UI in a message gate (`#wg-mobile-sync:#524`, botiverse/slock #18954
     * `MESSAGE_GEN_UI_FEATURE_FLAG_KEY`): per server, default OFF (unresolved or missing evaluates false).
     */
    @RaftCoreInternalApi fun isMessageGenUiEnabled(serverId: ServerId?): Boolean =
        serverId != null && isEnabled(serverId, MESSAGE_GEN_UI_FEATURE_FLAG_KEY)

    /**
     * Post-onboarding referral source prompt (botiverse/slock `referral_source_prompt_v0`):
     * per server, default OFF (unresolved or missing evaluates false; non-last-known).
     */
    @RaftCoreInternalApi fun isReferralSourcePromptEnabled(serverId: ServerId?): Boolean =
        isEnabled(serverId, REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY)

    /**
     * Message edit & delete gate (`#proj-mobile:#523`, botiverse/slock `message_edit_delete_v0`):
     * per server, default OFF (unresolved or missing evaluates false; non-last-known).
     */
    @RaftCoreInternalApi fun isMessageEditDeleteEnabled(serverId: ServerId?): Boolean =
        serverId != null && isEnabled(serverId, MESSAGE_EDIT_DELETE_V0_FEATURE_FLAG_KEY)

    /**
     * Resolves the account-wide Early access policy across [serverIds] (`#proj-mobile:e48030bc`,
     * `#proj-mobile:#430`):
     * - `visible`: true iff any joined server enables [MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY];
     * - `defaultOn`: true iff `visible` and any joined server enables [MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY];
     * - `channel`: target Hands channel slug from `variant` on enabled visibility flags first, then
     *   enabled default-on flags, normalized via [normalizeMobileEarlyAccessChannelVariant], falling
     *   back to [DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL] (`"beta"`).
     */
    fun earlyAccessPolicy(serverIds: Collection<String>): RaftEarlyAccessFlagPolicy {
        val ids = serverIds.asSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
        if (ids.isEmpty()) return RaftEarlyAccessFlagPolicy()
        val visibleServerIds = ids.filter { isEnabled(ServerId(it), MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY) }
        val visible = visibleServerIds.isNotEmpty()
        val defaultOnServerIds =
            if (visible) {
                ids.filter { isEnabled(ServerId(it), MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY) }
            } else {
                emptyList()
            }
        val defaultOn = defaultOnServerIds.isNotEmpty()
        val channel =
            if (visible) {
                visibleServerIds
                    .firstNotNullOfOrNull { id ->
                        normalizeMobileEarlyAccessChannelVariant(
                            serverEffectiveVariant(ServerId(id), MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY)
                        )
                    }
                    ?: defaultOnServerIds.firstNotNullOfOrNull { id ->
                        normalizeMobileEarlyAccessChannelVariant(
                            serverEffectiveVariant(ServerId(id), MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY)
                        )
                    }
                    ?: DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
            } else {
                DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL
            }
        return RaftEarlyAccessFlagPolicy(visible = visible, defaultOn = defaultOn, channel = channel)
    }

    /**
     * An online evaluation from this process always decides. Before the first one lands (offline cold
     * start, or the short window before evaluate returns) a stored last-known value decides instead.
     */
    private fun serverEffective(serverId: ServerId?, key: String): Boolean {
        val online = serverId?.let { snapshots[it.value] }
        if (online != null) return online.isEnabled(key)
        if (serverId == null) return key in clientDefaultOnKeys
        val stored = lastKnown?.read(serverId, key) ?: return key in clientDefaultOnKeys
        logLastKnownUse(serverId, key, stored)
        return stored
    }

    private fun serverEffectiveVariant(serverId: ServerId?, key: String): String? {
        val online = serverId?.let { snapshots[it.value] }
        if (online != null) return online.variant(key)
        if (serverId == null) return null
        return lastKnown?.readVariant(serverId, key)
    }

    private val loggedLastKnownUses = mutableSetOf<String>()

    private fun logLastKnownUse(serverId: ServerId, key: String, value: Boolean) {
        val logger = diagnosticsLogger ?: return
        val first = synchronized(stateLock) { loggedLastKnownUses.add("${serverId.value}|$key|$value") }
        if (first) logger("feature_flags last_known_used server=${serverId.value} key=$key enabled=$value")
    }

    private fun applyDiagnosticOverride(serverId: ServerId?, key: String, serverEffective: Boolean): Boolean =
        diagnosticOverride?.finalEffective(serverId, key, serverEffective) ?: serverEffective

    /**
     * Evaluates the registered flags for [serverId] and caches the snapshot. Prefers the single-shot
     * `GET /api/client-config` endpoint (with `If-None-Match` / `304 Not Modified`), seamlessly
     * falling back to batched `POST /api/feature-flags/evaluate` when an older server returns `404`.
     */
    suspend fun prefetch(
        serverId: ServerId,
        evaluationContext: String? = null,
        forceRefresh: Boolean = false,
    ): ServerFeatureFlagSnapshot {
        val (startClearEpoch, clientConfigUnsupported) =
            synchronized(stateLock) {
                clearEpoch to (serverId.value in clientConfigUnsupportedServers)
            }
        return prefetchWithExpectedClearEpoch(
            serverId = serverId,
            evaluationContext = evaluationContext,
            forceRefresh = forceRefresh,
            expectedClearEpoch = startClearEpoch,
            clientConfigUnsupported = clientConfigUnsupported,
        )
    }

    private suspend fun prefetchWithExpectedClearEpoch(
        serverId: ServerId,
        evaluationContext: String?,
        forceRefresh: Boolean,
        expectedClearEpoch: Long,
        clientConfigUnsupported: Boolean = false,
    ): ServerFeatureFlagSnapshot {
        if (enableClientConfig && !clientConfigUnsupported) {
            when (
                val outcome =
                    fetchClientConfigShared(
                        serverId = serverId,
                        evaluationContext = evaluationContext,
                        forceRefresh = forceRefresh,
                        expectedClearEpoch = expectedClearEpoch,
                    )
            ) {
                is ClientConfigFetchOutcome.Success -> {
                    if (synchronized(stateLock) { clearEpoch != expectedClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                        return snapshotFor(serverId)
                    }
                    return outcome.snapshot
                }
                ClientConfigFetchOutcome.NotSupported -> {
                    if (synchronized(stateLock) { clearEpoch != expectedClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared_before_fallback")
                        return snapshotFor(serverId)
                    }
                }
                is ClientConfigFetchOutcome.Failed -> {
                    markAttemptSettledWithoutSnapshot(serverId, outcome.clearEpoch)
                    if (synchronized(stateLock) { clearEpoch != expectedClearEpoch }) {
                        if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    }
                    return snapshotFor(serverId)
                }
                ClientConfigFetchOutcome.Fenced -> {
                    if (!forceRefresh) throw CancellationException("feature_flags_cleared")
                    return snapshotFor(serverId)
                }
                is ClientConfigFetchOutcome.Threw -> {
                    markAttemptSettledWithoutSnapshot(serverId, outcome.clearEpoch)
                    throw outcome.error
                }
            }
        }
        return prefetchLegacyEvaluate(
            serverId = serverId,
            evaluationContext = evaluationContext,
            forceRefresh = forceRefresh,
            expectedClearEpoch = expectedClearEpoch,
        )
    }

    private suspend fun fetchClientConfigShared(
        serverId: ServerId,
        evaluationContext: String?,
        forceRefresh: Boolean,
        expectedClearEpoch: Long,
    ): ClientConfigFetchOutcome {
        if (forceRefresh) {
            return fetchClientConfigUnshared(
                serverId = serverId,
                evaluationContext = evaluationContext,
                expectedClearEpoch = expectedClearEpoch,
            )
        }
        val selection = synchronized(stateLock) {
            if (clearEpoch != expectedClearEpoch) {
                return@synchronized null
            }
            val current = inFlightClientConfigByServer[serverId.value]
            if (current != null && !current.result.isCompleted) {
                if (current.evaluationContext == null && evaluationContext != null) {
                    current.evaluationContext = evaluationContext
                }
                current.waiters += 1
                ClientConfigFlightSelection.Join(current)
            } else {
                val created =
                    InFlightClientConfigRequest(
                        result = CompletableDeferred(),
                        waiters = 1,
                        evaluationContext = evaluationContext,
                    )
                inFlightClientConfigByServer[serverId.value] = created
                ClientConfigFlightSelection.Owner(created)
            }
        } ?: return ClientConfigFetchOutcome.Fenced
        val flight = selection.flight

        if (selection is ClientConfigFlightSelection.Owner) {
            val ownerJob =
                requestScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val context = synchronized(stateLock) { flight.evaluationContext }
                        val outcome =
                            fetchClientConfigUnshared(
                                serverId = serverId,
                                evaluationContext = context,
                                expectedClearEpoch = expectedClearEpoch,
                                shouldPublish = {
                                    synchronized(stateLock) {
                                        flight.waiters > 0 && inFlightClientConfigByServer[serverId.value] === flight
                                    }
                                },
                            )
                        flight.result.complete(outcome)
                    } catch (cancellation: CancellationException) {
                        flight.result.cancel(cancellation)
                    } catch (error: Throwable) {
                        flight.result.completeExceptionally(error)
                    } finally {
                        synchronized(stateLock) {
                            if (inFlightClientConfigByServer[serverId.value] === flight) {
                                inFlightClientConfigByServer.remove(serverId.value)
                            }
                        }
                    }
                }
            ownerJob.invokeOnCompletion { cause ->
                if (!flight.result.isCompleted) {
                    flight.result.cancel(
                        cause as? CancellationException ?: CancellationException("feature_flags_owner_completed"),
                    )
                }
            }
            val cancelImmediately =
                synchronized(stateLock) {
                    flight.ownerJob = ownerJob
                    if (flight.cancelWhenStarted) {
                        true
                    } else {
                        ownerJob.start()
                        false
                    }
                }
            if (cancelImmediately) {
                val cause = CancellationException("feature_flags_cancelled_before_start")
                ownerJob.cancel(cause)
                flight.result.cancel(cause)
            }
        } else {
            diagnosticsLogger?.invoke("feature_flags client_config_join server=${serverId.value}")
        }

        return try {
            flight.result.await()
        } finally {
            synchronized(stateLock) {
                flight.waiters = (flight.waiters - 1).coerceAtLeast(0)
                if (
                    flight.waiters == 0 &&
                    !flight.result.isCompleted &&
                    inFlightClientConfigByServer[serverId.value] === flight
                ) {
                    inFlightClientConfigByServer.remove(serverId.value)
                    flight.ownerJob?.cancel() ?: run { flight.cancelWhenStarted = true }
                }
            }
        }
    }

    private suspend fun fetchClientConfigUnshared(
        serverId: ServerId,
        evaluationContext: String?,
        expectedClearEpoch: Long,
        shouldPublish: () -> Boolean = { true },
    ): ClientConfigFetchOutcome {
        val globalRequestGeneration = featureFlagRequestGeneration.incrementAndGet()
        val lastKnownScope = lastKnown?.scopeFor(serverId)
        val appBuild = runCatching { currentFeatureFlagClientContext().buildNumber.orEmpty() }.getOrDefault("")
        var requestGeneration = 0L
        var inMemoryEtag: String? = null
        var inMemorySnapshot: ServerFeatureFlagSnapshot? = null
        val epochMatches = synchronized(stateLock) {
            if (clearEpoch != expectedClearEpoch) return@synchronized false
            requestGeneration =
                (nextRequestGenerationByServer[serverId.value] ?: 0L).plus(1L).also { next ->
                    nextRequestGenerationByServer[serverId.value] = next
                }
            inMemoryEtag = clientConfigEtagByServer[serverId.value]
            inMemorySnapshot = snapshots[serverId.value]?.takeIf { it.resolved && it.fromClientConfig }
            true
        }
        if (!epochMatches) return ClientConfigFetchOutcome.Fenced
        val requestClearEpoch = expectedClearEpoch
        val persistedCandidate =
            if (inMemorySnapshot == null && lastKnown != null && lastKnownScope != null) {
                lastKnown.readClientConfigCache(lastKnownScope, appBuild)
            } else {
                null
            }
        val candidateEtag = if (inMemorySnapshot != null) inMemoryEtag else persistedCandidate?.etag
        val response =
            try {
                api.fetchClientConfig(serverId = serverId, ifNoneMatch = candidateEtag)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                return ClientConfigFetchOutcome.Threw(requestClearEpoch, error)
            }
        currentCoroutineContext().ensureActive()

        if (response.code == 404) {
            val fenced =
                synchronized(stateLock) {
                    if (clearEpoch == requestClearEpoch) {
                        clientConfigUnsupportedServers.add(serverId.value)
                        false
                    } else {
                        true
                    }
                }
            if (fenced) return ClientConfigFetchOutcome.Fenced
            diagnosticsLogger?.invoke("feature_flags client_config_fallback_404 server=${serverId.value}")
            return ClientConfigFetchOutcome.NotSupported
        }

        if (response.code == 304) {
            val responseEtag = response.responseEtagOrNull() ?: candidateEtag
            val cachedInMemory = inMemorySnapshot
            if (cachedInMemory != null) {
                val resolvedSnapshot =
                    synchronized(stateLock) {
                        if (clearEpoch != requestClearEpoch || !shouldPublish()) return@synchronized null
                        val latestAcceptedGeneration = acceptedGenerationByServer[serverId.value] ?: 0L
                        if (requestGeneration >= latestAcceptedGeneration) {
                            acceptedGenerationByServer[serverId.value] = requestGeneration
                            if (responseEtag != null) {
                                clientConfigEtagByServer[serverId.value] = responseEtag
                            }
                            settledWithoutSnapshot.remove(serverId.value)
                            snapshots[serverId.value] ?: cachedInMemory
                        } else {
                            snapshots[serverId.value] ?: cachedInMemory
                        }
                    } ?: return ClientConfigFetchOutcome.Fenced
                return ClientConfigFetchOutcome.Success(resolvedSnapshot)
            }
            val persisted = persistedCandidate
            if (persisted != null) {
                val hydrated =
                    buildClientConfigSnapshot(
                        serverId = serverId,
                        flags = persisted.flags,
                        variants = persisted.variants,
                        traceSample = persisted.traceSample,
                    )
                val accepted =
                    synchronized(stateLock) {
                        if (clearEpoch != requestClearEpoch || !shouldPublish()) return@synchronized null
                        val latestAcceptedGeneration = acceptedGenerationByServer[serverId.value] ?: 0L
                        if (requestGeneration < latestAcceptedGeneration) {
                            false
                        } else {
                            acceptedGenerationByServer[serverId.value] = requestGeneration
                            snapshots = snapshots + (serverId.value to hydrated)
                            if (responseEtag != null) {
                                clientConfigEtagByServer[serverId.value] = responseEtag
                            }
                            settledWithoutSnapshot.remove(serverId.value)
                            snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
                            true
                        }
                    } ?: return ClientConfigFetchOutcome.Fenced
                if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return ClientConfigFetchOutcome.Fenced
                if (accepted) {
                    syncVoiceDictationReusablePoolForAcceptedSnapshot(serverId)
                }
                if (accepted && lastKnown != null && lastKnownScope != null) {
                    lastKnown.writeIfCurrent(lastKnownScope, hydrated.values, hydrated.variants)
                    if (responseEtag != null && responseEtag != persisted.etag) {
                        lastKnown.writeClientConfigCacheIfCurrent(
                            scope = lastKnownScope,
                            appBuild = appBuild,
                            entry = persisted.copy(etag = responseEtag),
                        )
                    }
                }
                if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return ClientConfigFetchOutcome.Fenced
                notifyClientConfigEvaluations(
                    serverId = serverId,
                    snapshot = hydrated,
                    evaluationContext = evaluationContext,
                    globalRequestGeneration = globalRequestGeneration,
                )
                return ClientConfigFetchOutcome.Success(if (accepted) hydrated else snapshotFor(serverId))
            }
            synchronized(stateLock) {
                if (clearEpoch == requestClearEpoch) {
                    clientConfigEtagByServer.remove(serverId.value)
                }
            }
            diagnosticsLogger?.invoke("feature_flags client_config_304_without_cache server=${serverId.value}")
            return ClientConfigFetchOutcome.Failed(requestClearEpoch)
        }

        val body = response.bodyText
        if (!response.isSuccessful || body == null) {
            diagnosticsLogger?.invoke("feature_flags client_config_failed server=${serverId.value} code=${response.code}")
            return ClientConfigFetchOutcome.Failed(requestClearEpoch)
        }
        val decoded =
            try {
                featureFlagsJson.decodeFromString<ClientConfigSnapshotDto>(body)
            } catch (_: SerializationException) {
                diagnosticsLogger?.invoke("feature_flags client_config_malformed server=${serverId.value}")
                return ClientConfigFetchOutcome.Failed(requestClearEpoch)
            }
        if (
            decoded.schemaVersion != CLIENT_CONFIG_SCHEMA_VERSION ||
            (decoded.serverId != null && decoded.serverId != serverId.value)
        ) {
            diagnosticsLogger?.invoke(
                "feature_flags client_config_contract_mismatch server=${serverId.value} " +
                    "schemaVersion=${decoded.schemaVersion}"
            )
            return ClientConfigFetchOutcome.Failed(requestClearEpoch)
        }
        val sparseFlags =
            decoded.flags.entries
                .mapNotNull { (key, value) -> value?.let { key to it } }
                .toMap()
        val sparseVariants =
            decoded.variants.entries
                .mapNotNull { (key, value) -> value?.trim()?.takeIf { it.isNotEmpty() }?.let { key to it } }
                .toMap()
        val sparseTraceSample =
            decoded.traceSample.entries
                .mapNotNull { (traceName, rate) -> rate?.takeIf { it.isFinite() && it in 0.0..1.0 }?.let { traceName to it } }
                .toMap()
        val snapshot =
            buildClientConfigSnapshot(
                serverId = serverId,
                flags = sparseFlags,
                variants = sparseVariants,
                traceSample = sparseTraceSample,
            )
        val responseEtag = response.responseEtagOrNull()
        val accepted =
            synchronized(stateLock) {
                if (clearEpoch != requestClearEpoch || !shouldPublish()) return@synchronized null
                val latestAcceptedGeneration = acceptedGenerationByServer[serverId.value] ?: 0L
                if (requestGeneration < latestAcceptedGeneration) {
                    false
                } else {
                    acceptedGenerationByServer[serverId.value] = requestGeneration
                    snapshots = snapshots + (serverId.value to snapshot)
                    if (responseEtag != null) {
                        clientConfigEtagByServer[serverId.value] = responseEtag
                    } else {
                        clientConfigEtagByServer.remove(serverId.value)
                    }
                    settledWithoutSnapshot.remove(serverId.value)
                    snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
                    true
                }
            } ?: return ClientConfigFetchOutcome.Fenced
        if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return ClientConfigFetchOutcome.Fenced
        if (accepted) {
            syncVoiceDictationReusablePoolForAcceptedSnapshot(serverId)
        }
        if (accepted && lastKnown != null) {
            val stored =
                lastKnownScope?.let { scope ->
                    lastKnown.writeIfCurrent(scope, snapshot.values, snapshot.variants)
                } == true
            if (responseEtag != null && lastKnownScope != null) {
                lastKnown.writeClientConfigCacheIfCurrent(
                    scope = lastKnownScope,
                    appBuild = appBuild,
                    entry =
                        CachedClientConfigSnapshot(
                            etag = responseEtag,
                            flags = sparseFlags,
                            variants = sparseVariants,
                            traceSample = sparseTraceSample,
                        ),
                )
            }
            val persistedKeys = snapshot.values.keys.filter { it in lastKnown.keys }
            if (persistedKeys.isNotEmpty()) {
                diagnosticsLogger?.invoke(
                    "feature_flags last_known_${if (stored) "stored" else "skipped"} server=${serverId.value} " +
                        persistedKeys.joinToString(" ") { "$it=${snapshot.values[it] == true}" }
                )
            }
        }
        if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return ClientConfigFetchOutcome.Fenced
        notifyClientConfigEvaluations(
            serverId = serverId,
            snapshot = snapshot,
            evaluationContext = evaluationContext,
            globalRequestGeneration = globalRequestGeneration,
        )
        if (!accepted) {
            diagnosticsLogger?.invoke(
                "feature_flags client_config_stale_ignored server=${serverId.value} generation=$requestGeneration"
            )
            return ClientConfigFetchOutcome.Success(snapshotFor(serverId))
        }
        return ClientConfigFetchOutcome.Success(snapshot)
    }

    private fun buildClientConfigSnapshot(
        serverId: ServerId,
        flags: Map<String, Boolean>,
        variants: Map<String, String>,
        traceSample: Map<String, Double>,
    ): ServerFeatureFlagSnapshot {
        val values = linkedMapOf<String, Boolean>()
        for (key in keys) {
            values[key] = key in clientDefaultOnKeys
        }
        for (key in clientDefaultOnKeys) {
            values[key] = true
        }
        for ((key, enabled) in flags) {
            values[key] = enabled
        }
        return ServerFeatureFlagSnapshot(
            serverId = serverId,
            resolved = true,
            values = values.toMap(),
            variants = variants,
            traceSampleRates = traceSample,
            fromClientConfig = true,
        )
    }

    private fun notifyClientConfigEvaluations(
        serverId: ServerId,
        snapshot: ServerFeatureFlagSnapshot,
        evaluationContext: String?,
        globalRequestGeneration: Long,
    ) {
        val observer = onEvaluation ?: return
        for ((key, enabled) in snapshot.values) {
            runCatching {
                observer.invoke(
                    serverId,
                    key,
                    enabled,
                    null,
                    snapshot.variants[key],
                    evaluationContext,
                    globalRequestGeneration,
                )
            }.onFailure { error ->
                diagnosticsLogger?.invoke(
                    "feature_flags evaluation_observer_failed server=${serverId.value} " +
                        "key=$key reason=${error::class.simpleName ?: "unknown"}"
                )
            }
        }
    }

    private suspend fun prefetchLegacyEvaluate(
        serverId: ServerId,
        evaluationContext: String?,
        forceRefresh: Boolean,
        expectedClearEpoch: Long,
    ): ServerFeatureFlagSnapshot {
        if (forceRefresh) {
            return prefetchUnshared(
                serverId = serverId,
                evaluationContext = evaluationContext,
                expectedClearEpoch = expectedClearEpoch,
            )
        }
        val selection = synchronized(stateLock) {
            if (clearEpoch != expectedClearEpoch) {
                return@synchronized null
            }
            val current = inFlightByServer[serverId.value]
            if (current != null && !current.result.isCompleted) {
                // A collector may know the environment while the admission
                // host does not. Preserve the richer context if the owner has
                // not started yet; the request itself is still one per server.
                if (current.evaluationContext == null && evaluationContext != null) {
                    current.evaluationContext = evaluationContext
                }
                current.waiters += 1
                FeatureFlagFlightSelection.Join(current)
            } else {
                val created =
                    InFlightFeatureFlagRequest(
                        result = CompletableDeferred(),
                        waiters = 1,
                        evaluationContext = evaluationContext,
                    )
                inFlightByServer[serverId.value] = created
                FeatureFlagFlightSelection.Owner(created)
            }
        } ?: throw CancellationException("feature_flags_cleared_before_fallback")
        val flight = selection.flight

        if (selection is FeatureFlagFlightSelection.Owner) {
            // The transport owner is independent from any one Compose
            // lifecycle. A cancelled caller only relinquishes its waiter slot;
            // a surviving admission/collector caller can still receive the
            // same result.
            val ownerJob =
                requestScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val context = synchronized(stateLock) { flight.evaluationContext }
                        val snapshot =
                            prefetchUnshared(
                                serverId = serverId,
                                evaluationContext = context,
                                expectedClearEpoch = expectedClearEpoch,
                                shouldPublish = {
                                    synchronized(stateLock) {
                                        flight.waiters > 0 && inFlightByServer[serverId.value] === flight
                                    }
                                },
                            )
                        flight.result.complete(snapshot)
                    } catch (cancellation: CancellationException) {
                        flight.result.cancel(cancellation)
                    } catch (error: Throwable) {
                        flight.result.completeExceptionally(error)
                    } finally {
                        synchronized(stateLock) {
                            if (inFlightByServer[serverId.value] === flight) {
                                inFlightByServer.remove(serverId.value)
                            }
                        }
                    }
                }
            ownerJob.invokeOnCompletion { cause ->
                if (!flight.result.isCompleted) {
                    flight.result.cancel(
                        cause as? CancellationException ?: CancellationException("feature_flags_owner_completed"),
                    )
                }
            }
            val cancelImmediately =
                synchronized(stateLock) {
                    flight.ownerJob = ownerJob
                    if (flight.cancelWhenStarted) {
                        true
                    } else {
                        ownerJob.start()
                        false
                    }
                }
            if (cancelImmediately) {
                val cause = CancellationException("feature_flags_cancelled_before_start")
                ownerJob.cancel(cause)
                flight.result.cancel(cause)
            }
        } else {
            diagnosticsLogger?.invoke("feature_flags evaluate_join server=${serverId.value}")
        }

        val snapshot =
            try {
                flight.result.await()
            } finally {
                synchronized(stateLock) {
                    flight.waiters = (flight.waiters - 1).coerceAtLeast(0)
                    if (
                        flight.waiters == 0 &&
                        !flight.result.isCompleted &&
                        inFlightByServer[serverId.value] === flight
                    ) {
                        inFlightByServer.remove(serverId.value)
                        flight.ownerJob?.cancel() ?: run { flight.cancelWhenStarted = true }
                    }
                }
            }
        if (synchronized(stateLock) { clearEpoch != expectedClearEpoch }) {
            throw CancellationException("feature_flags_cleared")
        }
        return snapshot
    }

    /** Performs one network evaluation. Callers normally enter through [prefetch]. */
    private suspend fun prefetchUnshared(
        serverId: ServerId,
        evaluationContext: String?,
        expectedClearEpoch: Long,
        shouldPublish: () -> Boolean = { true },
    ): ServerFeatureFlagSnapshot {
        val globalRequestGeneration = featureFlagRequestGeneration.incrementAndGet()
        // Captured before the request: the result is stored as last-known only for the binding that asked.
        val lastKnownScope = lastKnown?.scopeFor(serverId)
        val requestGeneration = synchronized(stateLock) {
            if (clearEpoch != expectedClearEpoch) return@synchronized null
            (nextRequestGenerationByServer[serverId.value] ?: 0L).plus(1L).also { next ->
                nextRequestGenerationByServer[serverId.value] = next
            }
        } ?: return snapshotFor(serverId)
        val requestClearEpoch = expectedClearEpoch
        val response =
            try {
                api.evaluate(serverId, keys)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                markAttemptSettledWithoutSnapshot(serverId, requestClearEpoch)
                throw error
            }
        currentCoroutineContext().ensureActive()
        val body = response.bodyText
        if (!response.isSuccessful || body == null) {
            diagnosticsLogger?.invoke("feature_flags evaluate failed server=${serverId.value} code=${response.code}")
            markAttemptSettledWithoutSnapshot(serverId, requestClearEpoch)
            return snapshotFor(serverId)
        }
        val decoded = try {
            featureFlagsJson.decodeFromString<FeatureFlagEvaluateResponseBody>(body)
        } catch (_: SerializationException) {
            diagnosticsLogger?.invoke("feature_flags evaluate malformed body server=${serverId.value}")
            markAttemptSettledWithoutSnapshot(serverId, requestClearEpoch)
            return snapshotFor(serverId)
        }
        val values = keys.associateWith { it in clientDefaultOnKeys }.toMutableMap()
        val variants = linkedMapOf<String, String>()
        val reasons = linkedMapOf<String, String>()
        val observedEvaluations = linkedMapOf<String, FeatureFlagEvaluation>()
        for (evaluation in decoded.evaluations) {
            if (values.containsKey(evaluation.key)) {
                values[evaluation.key] =
                    if (evaluation.key in clientDefaultOnKeys && evaluation.reason == FEATURE_FLAG_REASON_MISSING_FLAG) {
                        true
                    } else {
                        evaluation.enabled
                    }
                evaluation.variant
                    ?.trim()
                    ?.takeIf { evaluation.enabled && it.isNotEmpty() }
                    ?.let { variants[evaluation.key] = it }
                evaluation.reason?.let { reasons[evaluation.key] = it }
                observedEvaluations[evaluation.key] = evaluation
            }
        }
        val snapshot =
            ServerFeatureFlagSnapshot(
                serverId = serverId,
                resolved = true,
                values = values.toMap(),
                variants = variants.toMap(),
                reasons = reasons.toMap(),
            )
        val accepted = synchronized(stateLock) {
            if (clearEpoch != requestClearEpoch || !shouldPublish()) return@synchronized null
            val latestAcceptedGeneration = acceptedGenerationByServer[serverId.value] ?: 0L
            if (requestGeneration < latestAcceptedGeneration) {
                false
            } else {
                acceptedGenerationByServer[serverId.value] = requestGeneration
                snapshots = snapshots + (serverId.value to snapshot)
                snapshotRevisionState.value = featureFlagSnapshotRevision.incrementAndGet()
                true
            }
        }
        // The snapshot uses a per-server latest-success fence. The optional observer may own a broader
        // global fact (Android's environment-wide transport kill), so it receives every decoded success
        // with the global request generation and performs its own ordering/active-selection checks.
        if (accepted == null) return snapshotFor(serverId)
        if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return snapshotFor(serverId)
        if (accepted) {
            syncVoiceDictationReusablePoolForAcceptedSnapshot(serverId)
        }
        if (accepted && lastKnown != null) {
            val stored =
                lastKnownScope?.let { scope ->
                    lastKnown.writeIfCurrent(scope, snapshot.values, snapshot.variants)
                } == true
            val persistedKeys = snapshot.values.keys.filter { it in lastKnown.keys }
            if (persistedKeys.isNotEmpty()) {
                diagnosticsLogger?.invoke(
                    "feature_flags last_known_${if (stored) "stored" else "skipped"} server=${serverId.value} " +
                        persistedKeys.joinToString(" ") { "$it=${snapshot.values[it] == true}" }
                )
            }
        }
        if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return snapshotFor(serverId)
        for (evaluation in observedEvaluations.values) {
            runCatching {
                onEvaluation?.invoke(
                    serverId,
                    evaluation.key,
                    evaluation.enabled,
                    evaluation.reason,
                    evaluation.variant,
                    evaluationContext,
                    globalRequestGeneration
                )
            }.onFailure { error ->
                diagnosticsLogger?.invoke(
                    "feature_flags evaluation_observer_failed server=${serverId.value} " +
                        "key=${evaluation.key} reason=${error::class.simpleName ?: "unknown"}"
                )
            }
        }
        if (!accepted) {
            diagnosticsLogger?.invoke(
                "feature_flags evaluate stale_ignored server=${serverId.value} generation=$requestGeneration"
            )
            return snapshotFor(serverId)
        }
        if (synchronized(stateLock) { clearEpoch != requestClearEpoch }) return snapshotFor(serverId)
        return snapshot
    }

    private sealed interface ClientConfigFetchOutcome {
        data class Success(val snapshot: ServerFeatureFlagSnapshot) : ClientConfigFetchOutcome
        data object NotSupported : ClientConfigFetchOutcome
        data class Failed(val clearEpoch: Long) : ClientConfigFetchOutcome
        data object Fenced : ClientConfigFetchOutcome
        data class Threw(val clearEpoch: Long, val error: Throwable) : ClientConfigFetchOutcome
    }

    private class InFlightClientConfigRequest(
        val result: CompletableDeferred<ClientConfigFetchOutcome>,
        var waiters: Int,
        var evaluationContext: String?,
        var ownerJob: Job? = null,
        var cancelWhenStarted: Boolean = false,
    )

    private sealed interface ClientConfigFlightSelection {
        val flight: InFlightClientConfigRequest

        data class Owner(override val flight: InFlightClientConfigRequest) : ClientConfigFlightSelection

        data class Join(override val flight: InFlightClientConfigRequest) : ClientConfigFlightSelection
    }

    private class InFlightFeatureFlagRequest(
        val result: CompletableDeferred<ServerFeatureFlagSnapshot>,
        var waiters: Int,
        var evaluationContext: String?,
        var ownerJob: Job? = null,
        var cancelWhenStarted: Boolean = false,
    )

    private sealed interface FeatureFlagFlightSelection {
        val flight: InFlightFeatureFlagRequest

        data class Owner(override val flight: InFlightFeatureFlagRequest) : FeatureFlagFlightSelection

        data class Join(override val flight: InFlightFeatureFlagRequest) : FeatureFlagFlightSelection
    }
}
