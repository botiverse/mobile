package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.network.RaftUserAgentDevice
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Product behavior events (RFC-067) for the native apps.
 *
 * Wire contract, verified against botiverse/slock @ [RAFT_PRODUCT_EVENTS_SLOCK_SHA]:
 *  - `packages/shared/src/productEvents.ts`: event names, property names and enum values
 *    (`PRODUCT_EVENT_REGISTRY`, `NAV_DESTINATIONS`, `NAV_SURFACES`, `PAGE_VIEW_ROUTES`,
 *    `SETTINGS_PAGE_TABS` + `NATIVE_SETTINGS_PAGE_TABS`, `PRODUCT_EVENT_SOURCES`).
 *  - `packages/server/src/routes/productEvents.ts` + `services/productEventIngest.ts`:
 *    `GET /api/product-events/config` -> `{ clientEventsAllowed }`;
 *    `POST /api/product-events/batch` with `{ source, app_version?, device_class?, events: [{ uuid,
 *    event, timestamp, client_session_id?, properties? }] }` (strict, max 100 events) ->
 *    `202 { accepted }`, `400` for a malformed body. Both need sign-in and `X-Server-Id`.
 *    `device_class` comes from botiverse/slock #10790 @ [RAFT_PRODUCT_EVENTS_DEVICE_CLASS_SLOCK_SHA].
 *    The batch never sends `platform`: the server derives it from `source`.
 *
 * Properties are registry enums/booleans only: no ids, paths or user-entered text.
 */
const val RAFT_PRODUCT_EVENTS_SLOCK_SHA: String = "9fdf630244561c770e7223ed190b9920c35da29a"

/**
 * The entry-level events (`channel_tab_selected`, `message_action_selected`, `activity_item_open`,
 * `activity_mark`, `agent_create_opened`) and their values: botiverse/slock #11064 head, which
 * builds on #11045 (merged on staging as [RAFT_PRODUCT_ENTRY_EVENTS_BASE_SLOCK_SHA]) and adds the
 * native sources, the long-press message actions and the `members_page` / `composer_mention`
 * entries. The server validates names and values strictly; a native app build that sends these
 * must not ship before server v1.21.31 is in production.
 */
const val RAFT_PRODUCT_ENTRY_EVENTS_SLOCK_SHA: String = "36b076b0ca196bbeccd695c05d4df5a587e6602e"

/**
 * botiverse/slock #11070 (staging @ 86f1a6a3477068ca53946c0578cd65889a8ffedf, live in server v1.21.32):
 * `CHANNEL_TAB_SURFACES` gained `header_swipe`.
 */
const val RAFT_PRODUCT_EVENTS_HEADER_SWIPE_SLOCK_SHA: String = "86f1a6a3477068ca53946c0578cd65889a8ffedf"

/**
 * botiverse/slock #11467 head (Kirby, the touch Select Text sheet): `MESSAGE_ACTIONS` gained
 * `select_text`. The server validates values strictly, so a build that sends it must not ship
 * before a server with #11467 is in production.
 */
const val RAFT_PRODUCT_EVENTS_SELECT_TEXT_SLOCK_SHA: String = "27f555f166a5f51e8758d8e10549751db15f4429"

/**
 * botiverse/slock #16252 (merged on staging as this commit): `MESSAGE_ACTIONS` gained `quote`, Quote
 * putting the whole message into the composer as a quote (the registry still says "not released
 * yet"). The server judges each event of a batch on its own: one before a server with #16252 is in
 * production is refused alone, the rest of its batch kept.
 */
const val RAFT_PRODUCT_EVENTS_QUOTE_SLOCK_SHA: String = "35efb3b86baa4400d58cbab4444b76149bcf80e4"

/**
 * botiverse/slock #16056 (staging @ d7d12845b49053d895cc4beacc1c72aee1612383) + #16067 (staging @
 * this commit; live in server v1.35.0): `conversation_header_action_selected` (threads,
 * announcement strip, followers popover, and native `copy_name` / `open_members`),
 * `sidebar_action_selected` (including native `open_reorder`), and `activity_action_selected`
 * (including native `unfollow_artifact`).
 */
const val RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA: String = "cff8ab38bc0bd2229a378ab89af22355a266d4a2"

/** botiverse/slock #11045 merge commit on staging: `channel_tab_selected`, `message_action_selected`. */
const val RAFT_PRODUCT_ENTRY_EVENTS_BASE_SLOCK_SHA: String = "3e959613eeeaa80607e826792c1f72bd17459191"

/**
 * botiverse/slock #13636 head (gated features with no server record; live in server v1.21.61):
 * `drafts_page_viewed` (`DRAFT_COUNT_BUCKETS`) and `drafts_item_opened` (`DRAFT_PLACES`), both
 * registered for `APP_CLIENTS` (`agent_read_progress_shown` went with the feature). Web emitters:
 * `packages/web/src/analytics/gatedFeatures.ts`, re-read on staging @ 987c47fa6ca2eb03fcace5777f807cd17070cea9.
 */
const val RAFT_PRODUCT_EVENTS_GATED_FEATURES_SLOCK_SHA: String = "a5a145f9fe3ce4da49cba8e7d2ec39293c1f1270"

/**
 * botiverse/slock #17695 (merged on staging as this commit, live in server v1.50.0 `ebd9713c`):
 * `app_rating_prompt_requested` with required `trigger`
 * (`task_result_viewed` | `action_card_approved` | `agent_reply_received`) and optional
 * `distribution` (`app_store` | `google_play`), sources `ios` and `android`.
 * The server validates names and values strictly; builds sending `agent_reply_received` or
 * `distribution` require server v1.50.0+ in production.
 */
const val RAFT_PRODUCT_EVENTS_APP_RATING_SLOCK_SHA: String = "fce0dd4ae7ff5fe6ac8a0fb3a25c09c8c0180a5a"

/**
 * botiverse/slock #14904 merged on staging as this commit (native app settings, approved by Nova 2026-11-14):
 * `app_settings_snapshot` and `app_setting_changed` (`APP_SETTINGS`, `APP_SETTING_VALUES`,
 * `APP_SETTING_SURFACES`), sources `NATIVE_CLIENTS`. The server validates names and values strictly;
 * a build that sends them must not ship before a server with #14904 is in production.
 */
const val RAFT_PRODUCT_EVENTS_APP_SETTINGS_SLOCK_SHA: String = "409605bdd39c2ee8d9bc4ce2fe36b91c61d62703"

/**
 * botiverse/slock #10790 head, where `clientEventBatchSchema` gained the optional batch-level
 * `device_class: "phone" | "tablet"` (`packages/server/src/services/productEventIngest.ts`).
 */
const val RAFT_PRODUCT_EVENTS_DEVICE_CLASS_SLOCK_SHA: String = "9a30dba7deb45b2f7d3154a8a57ace55fb45b35c"

/** `NAV_DESTINATIONS` ([RaftNavDestination]) at botiverse/slock staging, with `assistant`, `apps`, `artifacts`. */
const val RAFT_PRODUCT_EVENTS_NAV_DESTINATIONS_SLOCK_SHA: String = "e136d7c9543fb84bf91330370d89e17c8d8fa044"

/** `PAGE_VIEW_ROUTES` ([RaftPageRoute]) at botiverse/slock staging, with `assistant`, `apps`, `artifacts`. */
const val RAFT_PRODUCT_EVENTS_PAGE_VIEW_ROUTES_SLOCK_SHA: String = "34511fe7e4a36d0d5c054f836be70821fa8b4608"

/**
 * The batch `device_class`: whether this app runs on a phone or a tablet, as the app decides it.
 * The server prefers it over the User-Agent for `$device_type` (phone -> `mobile`, tablet -> `tablet`).
 */
@Serializable
enum class RaftProductEventDeviceClass(val wire: String) {
    @SerialName("phone") Phone("phone"),
    @SerialName("tablet") Tablet("tablet"),
}

/** `PRODUCT_EVENT_SOURCES` values a native app may send (the batch `source`). */
@Serializable
enum class RaftProductEventSource(val wire: String) {
    @SerialName("android") Android("android"),
    @SerialName("ios") Ios("ios"),
    @SerialName("harmonyos") HarmonyOs("harmonyos"),
}

/**
 * `NAV_DESTINATIONS`, as of botiverse/slock @ [RAFT_PRODUCT_EVENTS_NAV_DESTINATIONS_SLOCK_SHA]
 * (`assistant`, `apps`, `artifacts` added after [RAFT_PRODUCT_EVENTS_SLOCK_SHA]).
 */
@Serializable
enum class RaftNavDestination(val wire: String) {
    @SerialName("home") Home("home"),
    @SerialName("activity") Activity("activity"),
    @SerialName("search") Search("search"),
    @SerialName("saved") Saved("saved"),
    @SerialName("tasks") Tasks("tasks"),
    @SerialName("members") Members("members"),
    @SerialName("computers") Computers("computers"),
    @SerialName("settings") Settings("settings"),
    @SerialName("more") More("more"),

    /** The personal assistant (the phone Home's Assistant row, slock #14598). */
    @SerialName("assistant") Assistant("assistant"),

    /** The Apps page. */
    @SerialName("apps") Apps("apps"),

    /** The Artifacts page. */
    @SerialName("artifacts") Artifacts("artifacts"),
}

/** `NAV_SURFACES`. */
@Serializable
enum class RaftNavSurface(val wire: String) {
    @SerialName("mobile_tab_bar") MobileTabBar("mobile_tab_bar"),
    @SerialName("rail") Rail("rail"),
    @SerialName("top_bar") TopBar("top_bar"),
    @SerialName("mobile_home_shortcuts") MobileHomeShortcuts("mobile_home_shortcuts"),
    @SerialName("sidebar") Sidebar("sidebar"),
    @SerialName("keyboard_shortcut") KeyboardShortcut("keyboard_shortcut"),
    @SerialName("mobile_more") MobileMore("mobile_more"),
}

/**
 * `PAGE_VIEW_ROUTES`, as of botiverse/slock @ [RAFT_PRODUCT_EVENTS_PAGE_VIEW_ROUTES_SLOCK_SHA]
 * (`assistant`, `apps`, `artifacts` added after [RAFT_PRODUCT_EVENTS_SLOCK_SHA]).
 */
@Serializable
enum class RaftPageRoute(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("dm") Dm("dm"),
    @SerialName("activity") Activity("activity"),
    @SerialName("tasks") Tasks("tasks"),
    @SerialName("saved") Saved("saved"),
    @SerialName("search") Search("search"),
    @SerialName("members") Members("members"),
    @SerialName("members_graph") MembersGraph("members_graph"),
    @SerialName("agent") Agent("agent"),
    @SerialName("human") Human("human"),
    @SerialName("computer") Computer("computer"),
    @SerialName("computers") Computers("computers"),
    @SerialName("settings") Settings("settings"),
    @SerialName("release_notes") ReleaseNotes("release_notes"),
    @SerialName("home") Home("home"),
    @SerialName("more") More("more"),
    @SerialName("thread") Thread("thread"),
    @SerialName("task") Task("task"),
    @SerialName("conversation_search") ConversationSearch("conversation_search"),

    /** The personal assistant's page (web `/assistant`, registry 2026-10-23). */
    @SerialName("assistant") Assistant("assistant"),

    /** The Apps page (web `/apps`). */
    @SerialName("apps") Apps("apps"),

    /** The Artifacts page (web `/artifacts`). */
    @SerialName("artifacts") Artifacts("artifacts"),
}

/** `page_viewed.settings_tab`: `SETTINGS_PAGE_TABS` + `NATIVE_SETTINGS_PAGE_TABS`. */
@Serializable
enum class RaftSettingsTab(val wire: String) {
    @SerialName("account") Account("account"),
    @SerialName("language-region") LanguageRegion("language-region"),
    @SerialName("appearance") Appearance("appearance"),
    @SerialName("theme") Theme("theme"),
    @SerialName("notifications") Notifications("notifications"),
    @SerialName("voice-dictation") VoiceDictation("voice-dictation"),
    @SerialName("server") Server("server"),
    @SerialName("server-notifications") ServerNotifications("server-notifications"),
    @SerialName("billing") Billing("billing"),
    @SerialName("administration") Administration("administration"),
    @SerialName("im-bridges") ImBridges("im-bridges"),
    @SerialName("integrations") Integrations("integrations"),
    @SerialName("authorized-accounts") AuthorizedAccounts("authorized-accounts"),
    @SerialName("labs") Labs("labs"),
    @SerialName("mcp") Mcp("mcp"),
    @SerialName("providers") Providers("providers"),
    @SerialName("about") About("about"),
    @SerialName("feedback") Feedback("feedback"),
    @SerialName("mobile") Mobile("mobile"),
    @SerialName("storage") Storage("storage"),
}

/** `app_opened.start`. */
@Serializable
enum class RaftAppOpenStart(val wire: String) {
    @SerialName("cold") Cold("cold"),
    @SerialName("foreground") Foreground("foreground"),
}

/** `app_opened.via`. */
@Serializable
enum class RaftAppOpenVia(val wire: String) {
    @SerialName("launcher") Launcher("launcher"),
    @SerialName("notification") Notification("notification"),
    @SerialName("link") Link("link"),
    @SerialName("other") Other("other"),
}

/** `CHANNEL_TABS`. */
@Serializable
enum class RaftChannelTab(val wire: String) {
    @SerialName("chat") Chat("chat"),
    @SerialName("tasks") Tasks("tasks"),
    @SerialName("files") Files("files"),
}

/** `CHANNEL_TAB_SURFACES` the app has: the header's Chat / Tasks / Files strip, tapped or swiped. */
@Serializable
enum class RaftChannelTabSurface(val wire: String) {
    @SerialName("header_tabs") HeaderTabs("header_tabs"),
    @SerialName("header_swipe") HeaderSwipe("header_swipe"),
}

/**
 * `CONVERSATION_HEADER_ACTIONS` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]
 * (botiverse/slock #16056 + #16067): conversation / thread header, announcement strip, and
 * followers popover entries.
 */
@Serializable
enum class RaftConversationHeaderAction(val wire: String) {
    @SerialName("search") Search("search"),
    @SerialName("open_menu") OpenMenu("open_menu"),
    @SerialName("open_details") OpenDetails("open_details"),
    @SerialName("open_lounge") OpenLounge("open_lounge"),
    @SerialName("start_call") StartCall("start_call"),
    @SerialName("close_details") CloseDetails("close_details"),
    @SerialName("open_profile") OpenProfile("open_profile"),
    @SerialName("open_dm") OpenDm("open_dm"),
    @SerialName("expand") Expand("expand"),
    @SerialName("restore") Restore("restore"),
    @SerialName("scroll_to_start") ScrollToStart("scroll_to_start"),
    @SerialName("view_in_channel") ViewInChannel("view_in_channel"),
    @SerialName("open_followers") OpenFollowers("open_followers"),
    @SerialName("open_timeline") OpenTimeline("open_timeline"),
    @SerialName("mark_unread") MarkUnread("mark_unread"),
    @SerialName("follow") Follow("follow"),
    @SerialName("unfollow") Unfollow("unfollow"),
    @SerialName("move_left") MoveLeft("move_left"),
    @SerialName("move_right") MoveRight("move_right"),
    @SerialName("close") Close("close"),
    @SerialName("remove_follower") RemoveFollower("remove_follower"),
    @SerialName("open_announcement") OpenAnnouncement("open_announcement"),
    @SerialName("copy_link") CopyLink("copy_link"),
    @SerialName("open_announcement_settings") OpenAnnouncementSettings("open_announcement_settings"),
    @SerialName("copy_name") CopyName("copy_name"),
    @SerialName("open_members") OpenMembers("open_members"),
}

/** `CONVERSATION_HEADER_SURFACES` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftConversationHeaderSurface(val wire: String) {
    @SerialName("header") Header("header"),
    @SerialName("more_menu") MoreMenu("more_menu"),
    @SerialName("title") Title("title"),
    @SerialName("announcement") Announcement("announcement"),
    @SerialName("followers_popover") FollowersPopover("followers_popover"),
}

/** `CONVERSATION_HEADER_CONVERSATIONS` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftConversationHeaderKind(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("dm") Dm("dm"),
    @SerialName("thread") Thread("thread"),
}

/** `SIDEBAR_ACTIONS` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftSidebarAction(val wire: String) {
    @SerialName("open_menu") OpenMenu("open_menu"),
    @SerialName("mark_read") MarkRead("mark_read"),
    @SerialName("mark_unread") MarkUnread("mark_unread"),
    @SerialName("pin") Pin("pin"),
    @SerialName("unpin") Unpin("unpin"),
    @SerialName("mute") Mute("mute"),
    @SerialName("unmute") Unmute("unmute"),
    @SerialName("notify_all") NotifyAll("notify_all"),
    @SerialName("notify_mentions") NotifyMentions("notify_mentions"),
    @SerialName("notify_none") NotifyNone("notify_none"),
    @SerialName("move_to_home") MoveToHome("move_to_home"),
    @SerialName("move_to_pinned") MoveToPinned("move_to_pinned"),
    @SerialName("move_to_section") MoveToSection("move_to_section"),
    @SerialName("new_section") NewSection("new_section"),
    @SerialName("archive") Archive("archive"),
    @SerialName("leave") Leave("leave"),
    @SerialName("close") Close("close"),
    @SerialName("collapse_section") CollapseSection("collapse_section"),
    @SerialName("expand_section") ExpandSection("expand_section"),
    @SerialName("open_sort") OpenSort("open_sort"),
    @SerialName("sort_manual") SortManual("sort_manual"),
    @SerialName("sort_recent") SortRecent("sort_recent"),
    @SerialName("sort_alpha") SortAlpha("sort_alpha"),
    @SerialName("create_channel") CreateChannel("create_channel"),
    @SerialName("create_external_channel") CreateExternalChannel("create_external_channel"),
    @SerialName("joined_only_on") JoinedOnlyOn("joined_only_on"),
    @SerialName("joined_only_off") JoinedOnlyOff("joined_only_off"),
    @SerialName("hide_empty_on") HideEmptyOn("hide_empty_on"),
    @SerialName("hide_empty_off") HideEmptyOff("hide_empty_off"),
    @SerialName("rename_section") RenameSection("rename_section"),
    @SerialName("delete_section") DeleteSection("delete_section"),
    @SerialName("open_reorder") OpenReorder("open_reorder"),
}

/** `SIDEBAR_ACTION_SURFACES` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftSidebarActionSurface(val wire: String) {
    @SerialName("row_menu") RowMenu("row_menu"),
    @SerialName("section_header") SectionHeader("section_header"),
    @SerialName("section_menu") SectionMenu("section_menu"),
    @SerialName("surface_menu") SurfaceMenu("surface_menu"),
}

/** `SIDEBAR_ROW_KINDS` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftSidebarRowKind(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("dm") Dm("dm"),
    @SerialName("agent_dm") AgentDm("agent_dm"),
    @SerialName("lounge") Lounge("lounge"),
}

/** `ACTIVITY_ACTIONS` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftActivityAction(val wire: String) {
    @SerialName("open_menu") OpenMenu("open_menu"),
    @SerialName("mark_read") MarkRead("mark_read"),
    @SerialName("mark_unread") MarkUnread("mark_unread"),
    @SerialName("done") Done("done"),
    @SerialName("follow") Follow("follow"),
    @SerialName("unfollow") Unfollow("unfollow"),
    @SerialName("mute") Mute("mute"),
    @SerialName("unmute") Unmute("unmute"),
    @SerialName("unfollow_artifact") UnfollowArtifact("unfollow_artifact"),
}

/** `ACTIVITY_ACTION_SURFACES` @ [RAFT_PRODUCT_EVENTS_HEAD_SIDEBAR_ACTIVITY_SLOCK_SHA]. */
@Serializable
enum class RaftActivityActionSurface(val wire: String) {
    @SerialName("row_menu") RowMenu("row_menu"),
    @SerialName("row_button") RowButton("row_button"),
}

/** `MESSAGE_ACTION_SURFACES` the app has: the long-press message menu and pointer hover toolbar. */
@Serializable
enum class RaftMessageActionSurface(val wire: String) {
    @SerialName("long_press") LongPress("long_press"),
    @SerialName("hover_toolbar") HoverToolbar("hover_toolbar"),
}

/**
 * `MESSAGE_ACTIONS` the app's long-press menu can send. The registry also has `copy_text`, `pin`,
 * `unpin`, `mark_unread`, `edit`, `delete`, `report` for the native menu; the app's message menu
 * has none of those items today, so they have no entry here. A reply thread's "Mark Thread as
 * Unread" (botiverse/slock #11687) marks the thread, not the message, and web sends no
 * `message_action_selected` for it either, so it is not `mark_unread`. Under task v2 the task item
 * is Create Task from Message, `create_task` as web MessageItem sends it; the app has no Convert
 * to Task, so it never sends `convert_to_task`.
 */
@Serializable
enum class RaftMessageAction(val wire: String) {
    @SerialName("open_menu") OpenMenu("open_menu"),
    @SerialName("open_reaction_picker") OpenReactionPicker("open_reaction_picker"),
    @SerialName("react_quick") ReactQuick("react_quick"),
    @SerialName("reply_in_thread") ReplyInThread("reply_in_thread"),
    @SerialName("follow_thread") FollowThread("follow_thread"),
    @SerialName("unfollow_thread") UnfollowThread("unfollow_thread"),
    @SerialName("task_done") TaskDone("task_done"),
    @SerialName("task_reopen") TaskReopen("task_reopen"),
    @SerialName("create_task") CreateTask("create_task"),
    /** botiverse/slock #16252 @ [RAFT_PRODUCT_EVENTS_QUOTE_SLOCK_SHA]: the message menu's Quote. */
    @SerialName("quote") Quote("quote"),
    @SerialName("copy_link") CopyLink("copy_link"),
    @SerialName("copy_markdown") CopyMarkdown("copy_markdown"),
    /** botiverse/slock #11467 @ [RAFT_PRODUCT_EVENTS_SELECT_TEXT_SLOCK_SHA]: opens the Select Text sheet. */
    @SerialName("select_text") SelectText("select_text"),
    @SerialName("forward") Forward("forward"),
    @SerialName("select") Select("select"),
    @SerialName("save") Save("save"),
    @SerialName("unsave") Unsave("unsave"),
    @SerialName("translate") Translate("translate"),
}

/**
 * `share_action_selected.object`: what was shared out (share loop, #proj-mobile:#212).
 *
 * NOT IN THE REGISTRY YET: botiverse/slock staging @ 7c3e67b85c0da943b31c87c646ac888babfc5a52
 * (`packages/shared/src/productEvents.ts`) has no `share_action_selected`, so the server drops the
 * event (a per-event rejection, never the batch) until the web side registers it with these names
 * and values. Agree them there before this ships; the app sends them only behind `share_loop_v0`.
 */
@Serializable
enum class RaftShareActionObject(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("lounge") Lounge("lounge"),
    @SerialName("thread") Thread("thread"),
    @SerialName("message") Message("message"),
    @SerialName("message_selection") MessageSelection("message_selection"),
    @SerialName("task") Task("task"),
}

/** `share_action_selected.method`: what was sent (or copied). Not in the registry yet ([RaftShareActionObject]). */
@Serializable
enum class RaftShareActionMethod(val wire: String) {
    @SerialName("link") Link("link"),
    @SerialName("copy_link") CopyLink("copy_link"),
    @SerialName("text") Text("text"),
    @SerialName("image") Image("image"),
}

/** `share_action_selected.surface`: where the action was. Not in the registry yet ([RaftShareActionObject]). */
@Serializable
enum class RaftShareActionSurface(val wire: String) {
    @SerialName("conversation_menu") ConversationMenu("conversation_menu"),
    @SerialName("message_menu") MessageMenu("message_menu"),
    @SerialName("selection_toolbar") SelectionToolbar("selection_toolbar"),
    @SerialName("share_preview") SharePreview("share_preview"),
    @SerialName("task_menu") TaskMenu("task_menu"),
}

/**
 * `share_action_selected.result`. `opened`: Android, a target app was picked (the system does not
 * say whether anything was sent). `shared` / `cancelled`: iOS, the sheet's completion. `copied`: the
 * link went to the clipboard. `failed`: the sheet could not open. Not in the registry yet
 * ([RaftShareActionObject]).
 */
@Serializable
enum class RaftShareActionResult(val wire: String) {
    @SerialName("opened") Opened("opened"),
    @SerialName("shared") Shared("shared"),
    @SerialName("cancelled") Cancelled("cancelled"),
    @SerialName("copied") Copied("copied"),
    @SerialName("failed") Failed("failed"),
}

/** `activity_item_open.item_kind`. */
@Serializable
enum class RaftActivityItemKind(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("dm") Dm("dm"),
    @SerialName("thread") Thread("thread"),
    @SerialName("mention_action") MentionAction("mention_action"),
    @SerialName("artifact") Artifact("artifact"),
}

/** `activity_mark.action`. */
@Serializable
enum class RaftActivityMarkAction(val wire: String) {
    @SerialName("read") Read("read"),
    @SerialName("unread") Unread("unread"),
    @SerialName("read_all") ReadAll("read_all"),
    @SerialName("done") Done("done"),
}

/** `AGENT_CREATE_ENTRIES` the app has. */
@Serializable
enum class RaftAgentCreateEntry(val wire: String) {
    @SerialName("channel_members") ChannelMembers("channel_members"),
    @SerialName("computer_detail") ComputerDetail("computer_detail"),
    @SerialName("members_page") MembersPage("members_page"),
}

/** `DRAFT_COUNT_BUCKETS`: how many drafts the Drafts page listed when it opened. */
@Serializable
enum class RaftDraftCountBucket(val wire: String) {
    @SerialName("0") None("0"),
    @SerialName("1") One("1"),
    @SerialName("2-5") TwoToFive("2-5"),
    @SerialName("6+") SixOrMore("6+"),
}

/** Web `draftCountBucket`: the bucket for [count] listed drafts. */
fun raftDraftCountBucket(count: Int): RaftDraftCountBucket =
    when {
        count <= 0 -> RaftDraftCountBucket.None
        count == 1 -> RaftDraftCountBucket.One
        count <= 5 -> RaftDraftCountBucket.TwoToFive
        else -> RaftDraftCountBucket.SixOrMore
    }

/** `DRAFT_PLACES`: the kind of conversation a draft was started in. */
@Serializable
enum class RaftDraftPlaceKind(val wire: String) {
    @SerialName("channel") Channel("channel"),
    @SerialName("dm") Dm("dm"),
    @SerialName("thread") Thread("thread"),
    @SerialName("task") Task("task"),
}

/** `app_rating_prompt_requested.trigger`: the moment after which the app asked for a store rating. */
@Serializable
enum class RaftAppRatingPromptTrigger(val wire: String) {
    /** The person went back to the list from a finished task they had given to an agent. */
    @SerialName("task_result_viewed") TaskResultViewed("task_result_viewed"),
    /** The person approved / confirmed an agent's action card and it ran. */
    @SerialName("action_card_approved") ActionCardApproved("action_card_approved"),
    /** A live agent reply arrived in the active conversation while the person was not typing (#proj-seo:#1). */
    @SerialName("agent_reply_received") AgentReplyReceived("agent_reply_received"),
}

/** `app_rating_prompt_requested.distribution`: the store distribution channel that served this install. */
@Serializable
enum class RaftAppRatingPromptDistribution(val wire: String) {
    @SerialName("app_store") AppStore("app_store"),
    @SerialName("google_play") GooglePlay("google_play");

    companion object {
        fun fromWireOrNull(wire: String?): RaftAppRatingPromptDistribution? =
            when (wire?.trim()?.lowercase()) {
                AppStore.wire -> AppStore
                GooglePlay.wire -> GooglePlay
                else -> null
            }
    }
}

/** `APP_SETTINGS`: the Settings > Mobile cards, by the key both settings events use. */
@Serializable
enum class RaftAppSettingKey(val wire: String) {
    @SerialName("message_alignment") MessageAlignment("message_alignment"),
    @SerialName("link_open_mode") LinkOpenMode("link_open_mode"),
    @SerialName("compact_messages") CompactMessages("compact_messages"),
    @SerialName("long_message_collapse") LongMessageCollapse("long_message_collapse"),
    @SerialName("new_message_menu") NewMessageMenu("new_message_menu"),
    @SerialName("conversation_forward_gesture") ConversationForwardGesture("conversation_forward_gesture"),
    @SerialName("ios_native_nav") IosNativeNav("ios_native_nav"),
    @SerialName("activity_task_status_badges") ActivityTaskStatusBadges("activity_task_status_badges"),
    @SerialName("composer_enter_sends") ComposerEnterSends("composer_enter_sends"),
    @SerialName("multi_shell_host") MultiShellHost("multi_shell_host"),
    @SerialName("desktop_mode_large_screen") DesktopModeLargeScreen("desktop_mode_large_screen"),
    @SerialName("server_drawer") ServerDrawer("server_drawer"),
    @SerialName("home_server_avatar") HomeServerAvatar("home_server_avatar"),
}

/** `APP_SETTING_MESSAGE_ALIGNMENTS`. */
@Serializable
enum class RaftAppSettingMessageAlignment(val wire: String) {
    @SerialName("left") Left("left"),
    @SerialName("right") Right("right"),
}

/** `APP_SETTING_LINK_OPEN_MODES`. */
@Serializable
enum class RaftAppSettingLinkOpenMode(val wire: String) {
    @SerialName("system_browser") SystemBrowser("system_browser"),
    @SerialName("in_app_browser") InAppBrowser("in_app_browser"),
}

/**
 * `APP_SETTING_VALUES`: one list for every setting. The registry does not check that a value
 * belongs to its setting, so only [raftAppSettingValueOf] / [raftAppSettingToggleValue] make them.
 */
@Serializable
enum class RaftAppSettingValue(val wire: String) {
    @SerialName("on") On("on"),
    @SerialName("off") Off("off"),
    @SerialName("left") Left("left"),
    @SerialName("right") Right("right"),
    @SerialName("system_browser") SystemBrowser("system_browser"),
    @SerialName("in_app_browser") InAppBrowser("in_app_browser"),
}

fun raftAppSettingToggleValue(enabled: Boolean): RaftAppSettingValue =
    if (enabled) RaftAppSettingValue.On else RaftAppSettingValue.Off

fun raftAppSettingValueOf(alignment: RaftAppSettingMessageAlignment): RaftAppSettingValue =
    when (alignment) {
        RaftAppSettingMessageAlignment.Left -> RaftAppSettingValue.Left
        RaftAppSettingMessageAlignment.Right -> RaftAppSettingValue.Right
    }

fun raftAppSettingValueOf(mode: RaftAppSettingLinkOpenMode): RaftAppSettingValue =
    when (mode) {
        RaftAppSettingLinkOpenMode.SystemBrowser -> RaftAppSettingValue.SystemBrowser
        RaftAppSettingLinkOpenMode.InAppBrowser -> RaftAppSettingValue.InAppBrowser
    }

/** `APP_SETTING_SURFACES`: Settings > Mobile, or the same cards under Settings > Appearance (fine pointer). */
@Serializable
enum class RaftAppSettingSurface(val wire: String) {
    @SerialName("settings_mobile") SettingsMobile("settings_mobile"),
    @SerialName("settings_appearance") SettingsAppearance("settings_appearance"),
}

/**
 * `app_settings_snapshot`: a setting the platform does not show is null, so it is left out of the
 * event (absent, never false). [iosNativeNavChosen]: the person set that switch (false: it follows
 * the server flag).
 */
@Serializable
data class RaftAppSettingsSnapshotProperties(
    @SerialName("message_alignment") val messageAlignment: RaftAppSettingMessageAlignment,
    @SerialName("link_open_mode") val linkOpenMode: RaftAppSettingLinkOpenMode? = null,
    @SerialName("compact_messages") val compactMessages: Boolean,
    @SerialName("long_message_collapse") val longMessageCollapse: Boolean,
    @SerialName("new_message_menu") val newMessageMenu: Boolean,
    @SerialName("conversation_forward_gesture") val conversationForwardGesture: Boolean? = null,
    @SerialName("ios_native_nav") val iosNativeNav: Boolean? = null,
    @SerialName("ios_native_nav_chosen") val iosNativeNavChosen: Boolean? = null,
    @SerialName("activity_task_status_badges") val activityTaskStatusBadges: Boolean,
    @SerialName("composer_enter_sends") val composerEnterSends: Boolean,
    @SerialName("multi_shell_host") val multiShellHost: Boolean? = null,
    @SerialName("desktop_mode_large_screen") val desktopModeLargeScreen: Boolean,
    @SerialName("server_drawer") val serverDrawer: Boolean,
    @SerialName("home_server_avatar") val homeServerAvatar: Boolean,
)

@Serializable
data class RaftAppSettingChangedProperties(
    val setting: RaftAppSettingKey,
    val value: RaftAppSettingValue,
    @SerialName("previous_value") val previousValue: RaftAppSettingValue,
    val surface: RaftAppSettingSurface,
)

@Serializable
data class RaftAppRatingPromptRequestedProperties(
    val trigger: RaftAppRatingPromptTrigger,
    val distribution: RaftAppRatingPromptDistribution? = null,
)

@Serializable
data class RaftDraftsPageViewedProperties(
    val drafts: RaftDraftCountBucket,
)

@Serializable
data class RaftDraftsItemOpenedProperties(
    val place: RaftDraftPlaceKind,
)

@Serializable
data class RaftChannelTabSelectedProperties(
    val tab: RaftChannelTab,
    val surface: RaftChannelTabSurface,
    @SerialName("was_active") val wasActive: Boolean,
)

@Serializable
data class RaftConversationHeaderActionSelectedProperties(
    val action: RaftConversationHeaderAction,
    val surface: RaftConversationHeaderSurface,
    val conversation: RaftConversationHeaderKind,
    val compact: Boolean,
)

@Serializable
data class RaftSidebarActionSelectedProperties(
    val action: RaftSidebarAction,
    val surface: RaftSidebarActionSurface,
    /** Only for [RaftSidebarActionSurface.RowMenu]; omitted for section headers and menus. */
    val row: RaftSidebarRowKind? = null,
)

@Serializable
data class RaftActivityActionSelectedProperties(
    val action: RaftActivityAction,
    val surface: RaftActivityActionSurface,
)

@Serializable
data class RaftMessageActionSelectedProperties(
    val action: RaftMessageAction,
    val surface: RaftMessageActionSurface,
    /** True for a reply inside a thread, false for any other message (including a thread's parent). */
    @SerialName("in_thread") val inThread: Boolean? = null,
)

/** `share_action_selected` (not in the registry yet, see [RaftShareActionObject]): enums only, no link, text or app name. */
@Serializable
data class RaftShareActionSelectedProperties(
    @SerialName("object") val obj: RaftShareActionObject,
    val method: RaftShareActionMethod,
    val surface: RaftShareActionSurface,
    val result: RaftShareActionResult,
)

@Serializable
data class RaftActivityItemOpenProperties(
    @SerialName("item_kind") val itemKind: RaftActivityItemKind,
)

@Serializable
data class RaftActivityMarkProperties(
    val action: RaftActivityMarkAction,
)

@Serializable
data class RaftAgentCreateOpenedProperties(
    val entry: RaftAgentCreateEntry,
)

@Serializable
data class RaftNavEntrySelectedProperties(
    val destination: RaftNavDestination,
    val surface: RaftNavSurface,
    @SerialName("was_active") val wasActive: Boolean,
)

@Serializable
data class RaftAppOpenedProperties(
    val start: RaftAppOpenStart,
    val via: RaftAppOpenVia? = null,
)

@Serializable
data class RaftPageViewedProperties(
    val route: RaftPageRoute,
    @SerialName("settings_tab") val settingsTab: RaftSettingsTab? = null,
)

/** One typed registry event. [name] is the registry key; properties are encoded from the typed DTO. */
sealed class RaftProductEvent<P>(val name: String, private val serializer: KSerializer<P>) {
    abstract val properties: P

    fun encodeProperties(): JsonObject =
        RaftProductEventJson.encodeToJsonElement(serializer, properties).jsonObject

    data class NavEntrySelected(override val properties: RaftNavEntrySelectedProperties) :
        RaftProductEvent<RaftNavEntrySelectedProperties>("nav_entry_selected", RaftNavEntrySelectedProperties.serializer())

    data class ChannelTabSelected(override val properties: RaftChannelTabSelectedProperties) :
        RaftProductEvent<RaftChannelTabSelectedProperties>("channel_tab_selected", RaftChannelTabSelectedProperties.serializer())

    data class ConversationHeaderActionSelected(override val properties: RaftConversationHeaderActionSelectedProperties) :
        RaftProductEvent<RaftConversationHeaderActionSelectedProperties>(
            "conversation_header_action_selected",
            RaftConversationHeaderActionSelectedProperties.serializer(),
        )

    data class SidebarActionSelected(override val properties: RaftSidebarActionSelectedProperties) :
        RaftProductEvent<RaftSidebarActionSelectedProperties>(
            "sidebar_action_selected",
            RaftSidebarActionSelectedProperties.serializer(),
        )

    data class ActivityActionSelected(override val properties: RaftActivityActionSelectedProperties) :
        RaftProductEvent<RaftActivityActionSelectedProperties>(
            "activity_action_selected",
            RaftActivityActionSelectedProperties.serializer(),
        )

    data class MessageActionSelected(override val properties: RaftMessageActionSelectedProperties) :
        RaftProductEvent<RaftMessageActionSelectedProperties>("message_action_selected", RaftMessageActionSelectedProperties.serializer())

    data class ShareActionSelected(override val properties: RaftShareActionSelectedProperties) :
        RaftProductEvent<RaftShareActionSelectedProperties>("share_action_selected", RaftShareActionSelectedProperties.serializer())

    data class ActivityItemOpen(override val properties: RaftActivityItemOpenProperties) :
        RaftProductEvent<RaftActivityItemOpenProperties>("activity_item_open", RaftActivityItemOpenProperties.serializer())

    data class ActivityMark(override val properties: RaftActivityMarkProperties) :
        RaftProductEvent<RaftActivityMarkProperties>("activity_mark", RaftActivityMarkProperties.serializer())

    data class AgentCreateOpened(override val properties: RaftAgentCreateOpenedProperties) :
        RaftProductEvent<RaftAgentCreateOpenedProperties>("agent_create_opened", RaftAgentCreateOpenedProperties.serializer())

    data class DraftsPageViewed(override val properties: RaftDraftsPageViewedProperties) :
        RaftProductEvent<RaftDraftsPageViewedProperties>("drafts_page_viewed", RaftDraftsPageViewedProperties.serializer())

    data class DraftsItemOpened(override val properties: RaftDraftsItemOpenedProperties) :
        RaftProductEvent<RaftDraftsItemOpenedProperties>("drafts_item_opened", RaftDraftsItemOpenedProperties.serializer())

    data class AppRatingPromptRequested(override val properties: RaftAppRatingPromptRequestedProperties) :
        RaftProductEvent<RaftAppRatingPromptRequestedProperties>(
            "app_rating_prompt_requested",
            RaftAppRatingPromptRequestedProperties.serializer(),
        )

    /** The Settings > Mobile values, at most once per install per UTC day ([RaftAppSettingsSnapshotReport]). */
    data class AppSettingsSnapshot(override val properties: RaftAppSettingsSnapshotProperties) :
        RaftProductEvent<RaftAppSettingsSnapshotProperties>(
            "app_settings_snapshot",
            RaftAppSettingsSnapshotProperties.serializer(),
        )

    data class AppSettingChanged(override val properties: RaftAppSettingChangedProperties) :
        RaftProductEvent<RaftAppSettingChangedProperties>(
            "app_setting_changed",
            RaftAppSettingChangedProperties.serializer(),
        )

    /** Android: where this install came from (store + validated utm_*), once per install after first sign-in. */
    data class AppInstallSourceRead(override val properties: RaftAppInstallSourceReadProperties) :
        RaftProductEvent<RaftAppInstallSourceReadProperties>(
            "app_install_source_read",
            RaftAppInstallSourceReadProperties.serializer(),
        )

    data class AppOpened(override val properties: RaftAppOpenedProperties) :
        RaftProductEvent<RaftAppOpenedProperties>("app_opened", RaftAppOpenedProperties.serializer())

    data class PageViewed(override val properties: RaftPageViewedProperties) :
        RaftProductEvent<RaftPageViewedProperties>("page_viewed", RaftPageViewedProperties.serializer())
}

/** One page identity as `page_viewed` reports it. */
data class RaftProductPageView(
    val route: RaftPageRoute,
    val settingsTab: RaftSettingsTab? = null,
) {
    fun toEvent(): RaftProductEvent.PageViewed =
        RaftProductEvent.PageViewed(RaftPageViewedProperties(route = route, settingsTab = settingsTab))
}

/** One event in a batch (`clientEventBatchSchema.events[]`, strict). */
@Serializable
data class RaftProductEventWire(
    val uuid: String,
    val event: String,
    val timestamp: String,
    @SerialName("client_session_id") val clientSessionId: String? = null,
    val properties: JsonObject,
)

/** `POST /api/product-events/batch` body (`clientEventBatchSchema`, strict). */
@Serializable
data class RaftProductEventBatchRequest(
    val source: RaftProductEventSource,
    @SerialName("app_version") val appVersion: String? = null,
    val events: List<RaftProductEventWire>,
    /** Optional; left out when the platform has not said. */
    @SerialName("device_class") val deviceClass: RaftProductEventDeviceClass? = null,
)

/** `GET /api/product-events/config` response. */
@Serializable
data class RaftProductEventConfigResponse(
    val clientEventsAllowed: Boolean = false,
)

/** `POST /api/product-events/batch` 202 response. */
@Serializable
data class RaftProductEventBatchResponse(
    val accepted: Int = 0,
    /** Events this server replica had already queued (same uuid); absent when 0. */
    val duplicates: Int = 0,
)

@RaftCoreInternalApi val RaftProductEventJson: Json =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

/** Server ingest caps (`MAX_CLIENT_EVENTS_PER_BATCH`, `app_version` regex/length). */
@RaftCoreInternalApi const val RaftProductEventMaxBatchEvents: Int = 100
private val RaftProductEventAppVersionPattern = Regex("^[0-9A-Za-z._+-]{1,64}$")

/** The `app_version` the batch may carry, or null when the host value would fail ingest. */
@RaftCoreInternalApi fun raftProductEventAppVersion(raw: String?): String? =
    raw?.trim()?.takeIf { RaftProductEventAppVersionPattern.matches(it) }

@RaftCoreInternalApi fun raftProductEventSourceForOs(os: String): RaftProductEventSource? =
    when (os.trim().lowercase()) {
        "android" -> RaftProductEventSource.Android
        "ios" -> RaftProductEventSource.Ios
        "harmonyos", "ohos" -> RaftProductEventSource.HarmonyOs
        else -> null
    }

/**
 * The `device_class` for the phone/tablet line the platform already draws for the User-Agent
 * (Android: smallest width >= 600dp; iOS: `userInterfaceIdiom == .pad`). Null when not installed yet.
 */
@RaftCoreInternalApi fun raftProductEventDeviceClass(device: RaftUserAgentDevice?): RaftProductEventDeviceClass? =
    when (device) {
        RaftUserAgentDevice.AndroidPhone, RaftUserAgentDevice.IPhone -> RaftProductEventDeviceClass.Phone
        RaftUserAgentDevice.AndroidTablet, RaftUserAgentDevice.IPad -> RaftProductEventDeviceClass.Tablet
        null -> null
    }

@RaftCoreInternalApi fun encodeRaftProductEventBatch(batch: RaftProductEventBatchRequest): String =
    RaftProductEventJson.encodeToString(RaftProductEventBatchRequest.serializer(), batch)

/** Consent answer for one server. */
sealed interface RaftProductEventsConfigResult {
    data class Answered(val clientEventsAllowed: Boolean) : RaftProductEventsConfigResult

    /** No answer (offline, 5xx, 429): keep events and ask again later. */
    data object Unavailable : RaftProductEventsConfigResult
}

sealed interface RaftProductEventsSendResult {
    data class Accepted(val accepted: Int, val duplicates: Int = 0) : RaftProductEventsSendResult

    /** The server refused this batch for good (400 malformed, 401/403/404/413): drop it. */
    data class Rejected(val code: Int) : RaftProductEventsSendResult

    /** Offline, timeout, 408/429 or 5xx: retry with backoff. */
    data class Retryable(val code: Int) : RaftProductEventsSendResult
}

@RaftCoreInternalApi fun parseRaftProductEventsConfig(response: HomeNetworkResponse): RaftProductEventsConfigResult =
    when {
        response.isSuccessful ->
            RaftProductEventsConfigResult.Answered(
                runCatching {
                    RaftProductEventJson
                        .decodeFromString(RaftProductEventConfigResponse.serializer(), response.bodyText.orEmpty())
                        .clientEventsAllowed
                }.getOrDefault(false)
            )
        response.isRaftProductEventRetryable() -> RaftProductEventsConfigResult.Unavailable
        // Web treats any non-OK config answer as "not allowed" (track.ts askAllowed).
        else -> RaftProductEventsConfigResult.Answered(false)
    }

@RaftCoreInternalApi fun parseRaftProductEventsSend(response: HomeNetworkResponse): RaftProductEventsSendResult =
    when {
        response.isSuccessful ->
            runCatching {
                RaftProductEventJson
                    .decodeFromString(RaftProductEventBatchResponse.serializer(), response.bodyText.orEmpty())
            }.getOrNull().let { body ->
                RaftProductEventsSendResult.Accepted(accepted = body?.accepted ?: 0, duplicates = body?.duplicates ?: 0)
            }
        response.isRaftProductEventRetryable() -> RaftProductEventsSendResult.Retryable(response.code)
        else -> RaftProductEventsSendResult.Rejected(response.code)
    }

private fun HomeNetworkResponse.isRaftProductEventRetryable(): Boolean =
    code <= 0 || code == 408 || code == 429 || code >= 500
