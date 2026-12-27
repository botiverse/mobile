package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

/**
 * Static path words allowed verbatim in `mobile.http.client` `http.route` templates
 * (`#proj-mobile:#399`, `botiverse/slock#16971`). Mirrors `packages/web/src/observability/apiRouteWords.ts`
 * plus static mobile API path nouns so IDs, slugs, invite tokens, and names always collapse to `:id`.
 */
@RaftCoreInternalApi val MOBILE_API_ROUTE_WORDS: Set<String> = setOf(
    "accept", "accept-as-guest", "accept-invite", "access", "account", "account-agents", "account-deletion", "account-requests", "accounts", "ack",
    "action-card", "actions", "active", "activity", "activity-log", "activity-summaries", "actors", "agent", "agent-access", "agent-context-view-grants", "agent-dm-policy", "agent-dms",
    "agent-migration-batches", "agent-migrations", "agent-runtime-providers", "agent-state-history", "agent-usage", "agents", "agreement", "all", "announcement",
    "announcements", "appearance-settings", "app-link-previews", "app-login", "app-logins",
    "app-notifications", "app-origins", "app-templates", "approve", "apps", "appsumo", "archive", "archived", "artifacts", "assertion",
    "assign-machine", "assignee", "assignment", "assignments", "assistant", "attachment-preview", "attachment-saves", "attachments",
    "attempts", "auth", "authors", "authorize", "avatar", "avatar-recipe", "backup-codes", "badge", "batch", "billing", "bind", "binding",
    "bootstrap-tokens", "bot", "built-in", "calls", "cancel", "cancel-request", "changes", "channel", "channel-pairs", "channels", "check", "checkout",
    "claim", "client-config", "client-metadata", "clients", "close", "code", "codex-realtime", "comment-drafts", "comments", "complete", "complete-profile",
    "computer", "computer-pairings", "config", "confirm", "confirm-hosted", "connect", "connect-provider", "connection", "connection-authorization", "connections",
    "connect-my-servers", "connect-new-server", "connect-servers", "consume", "context", "context-view",
    "context-views", "conversation", "conversation-read-all", "conversations", "conversion-jobs",
    "convert-message", "convert-to-joint", "counts", "create-external-agent", "credentials", "dashboard", "data-export-settings", "decline", "default", "delegated", "delivery-status", "deny",
    "describe", "desktop-download", "detail", "device", "dictation", "dictionary", "disable", "disconnect", "disconnect-preview", "discover", "dismiss", "dm", "dm-policy", "domains", "done",
    "draft", "edit", "enable", "enabled",
    "evaluate", "event", "events", "exclusions", "execute", "external-agent-login", "external-availability", "external-connect-servers", "external-diagnostics",
    "external-invite-addresses", "external-invites", "external-setup-method", "external-status", "failed-turns", "fcm-probe",
    "feature-flags", "feedback", "files", "findings", "follow", "followed", "followers", "forgot-password", "forward", "frontier", "grant",
    "grantable-apps", "grants", "handoffs", "handover", "hang-up", "health", "hidden", "hide", "history", "hosted-cindy", "hosted-runtime",
    "hosted-runtime-usage", "html-preview-url", "human", "human-outline", "ice-servers", "identities", "im-bridge", "impact", "inbox", "install",
    "installed-detail", "installs", "integration-invites", "integrations", "interrupt", "interrupt-turn", "invite-info", "invites", "join",
    "join-community", "join-links", "joint-connections", "joint-invite", "joint-invites", "joint-servers", "labs", "leave",
    "limit-reset", "limit-resets", "link", "link-cards", "link-preview-consent", "link-preview-consents", "link-preview-decline", "log", "login", "logo",
    "logout", "lookup", "lounge", "machine-operations", "machines", "marketplace", "mark-executed", "mcp", "me", "members",
    "members-can-connect", "mention-actions", "message-display-settings", "messages", "migrate", "migration", "migration-targets",
    "mobile", "mobile-config", "model", "model-label-catalog", "models", "monochrome-icon", "native", "notification-levels", "notifications", "notification-settings", "notify-agent-owners", "number",
    "oauth", "objects", "offer", "onboarding-identity-adoption", "onboarding-settings", "operations", "operator-events",
    "options", "order", "orphaned", "overview", "owner", "part-urls", "parts", "passkey", "passkeys", "password", "pause", "payment-method", "pending-link",
    "period-metrics", "permissions", "permission-updates", "permits", "pins", "platforms", "poll", "portal", "preflight", "prepaid", "prepare", "preview",
    "pricing", "private-network-access", "private-network-grants", "probe", "probes", "proc-jobs", "product-analytics-settings", "product-events", "product-feedback", "profile",
    "prompt-events", "providers", "provisioning", "public", "public-search", "public-visibility", "push", "push-tokens", "put", "qa", "quote",
    "raftbench", "reactions", "read", "read-all", "read-mutations", "readers", "reads", "ready", "reauth", "recent", "reconfirm", "recovery", "redemption", "refresh", "regenerate", "regenerate-secret", "registration",
    "registrations", "register", "reject", "release-notes", "reminders", "removal-impact", "remove", "reply-counts", "reports", "request-approval", "request-publish", "requests",
    "request-unpublish", "renew", "rescan", "resend", "resend-verification", "reset", "reset-password", "resolve", "resolved-quotes",
    "restart", "restore", "resume", "resume-all-agents", "retry", "reuse", "review-drafts", "revoke", "revoke-computer-key", "revoke-others", "role", "rotate-key", "rotate-secret",
    "rpc", "rules", "runs", "runtime-account-usage", "runtime-auth", "runtime-form", "runtime-forms", "runtime-models", "runtime-options", "runtimes", "save-attachment", "saved", "scope-attestation", "scopes", "screen", "search", "seat-blocked",
    "seat-join-blocks", "seat-pack-quantity", "seat-request", "seat-requests", "seats", "seats-added", "second-factor",
    "seen", "send", "send-create-agent-card", "server", "server-connect-requests", "server-icon", "server-move", "server-only", "server-vouch", "servers", "session-bootstrap", "settle",
    "setting-changes", "sessions", "settings", "setup", "setup-handoff", "setup-projection", "setup-reset",
    "setup-transition", "setup-upgrade-prompt", "share-links", "sidebar-order", "sign-in", "skills", "slack-bridge", "snapshot-metrics", "sso", "start",
    "status", "step-up", "stop", "stop-all-agents", "subagents", "subscribe", "subscription", "summaries", "sync", "system",
    "system-notifications-v2", "targets", "tasks", "test", "threads", "tickets", "timeline", "timezone-observation", "to-answer", "token", "totp",
    "transcript", "translation-settings", "unarchive", "unclaim", "undone", "unfollow", "unfollowed", "unread", "unread-summary", "upgrade",
    "upgrade-requests", "upload", "upload-capabilities", "upload-sessions", "url", "urls", "usage", "use", "user",
    "username-available", "v2", "vapid-key", "verify", "verify-email", "version", "video-info", "voice", "voice-questions", "voice-settings",
    "web-traces", "webhook", "wechat", "withdraw", "withdraw-publish", "worker-runtimes", "worker-state", "workers", "workspace", "workspace-files", "workspaces",
)

private val AbsoluteUrlSchemePattern = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

/**
 * Normalizes a request URL to a bounded, low-cardinality route template matching web
 * `apiRouteTemplate` (`packages/web/src/observability/apiRouteTemplate.ts`):
 * - Drops query and fragment.
 * - For absolute URLs, keeps only the path after `/api/`; non-API absolute URLs map to `:other`.
 * - Replaces every path segment not in [MOBILE_API_ROUTE_WORDS] with `:id`.
 * Never throws.
 */
@RaftCoreInternalApi fun raftMobileApiRouteTemplate(url: String?): String =
    runCatching {
        val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return ":other"
        var path = raw.substringBefore('?').substringBefore('#')
        if (AbsoluteUrlSchemePattern.containsMatchIn(path)) {
            val apiIndex = path.indexOf("/api/")
            if (apiIndex < 0) return ":other"
            path = path.substring(apiIndex + "/api".length)
        } else if (path.startsWith("/api/")) {
            path = path.substring("/api".length)
        }
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ":other"
        val normalized = segments.map { seg -> if (seg in MOBILE_API_ROUTE_WORDS) seg else ":id" }
        "/api/${normalized.joinToString("/")}"
    }.getOrDefault(":other")

/**
 * Self-reporting telemetry endpoints excluded from `mobile.http.client` so failed trace uploads
 * never trigger recursive trace emission.
 */
@RaftCoreInternalApi fun raftIsTelemetrySelfApiRoute(route: String): Boolean =
    route == "/api/web-traces" ||
        route.startsWith("/api/web-traces/") ||
        route == "/api/scope-attestation" ||
        route.startsWith("/api/scope-attestation/") ||
        route.endsWith("/scope-attestation") ||
        "/scope-attestation/" in route
