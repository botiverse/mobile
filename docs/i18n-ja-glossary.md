# Raft Japanese (ja) UI Glossary

Shared terminology source of truth for Japanese UI text across platforms
(mobile `composeResources/values-ja/strings.xml` today; the web `i18n/messages/ja.ts` catalog should
reuse these exact terms when it is added). Keep this file updated whenever a
new product concept gets a Japanese rendering.

## Product concepts

| English | Japanese | Notes |
| --- | --- | --- |
| Server | サーバー | Workspace-level container; not 「鯖」/「サーバ」 (always long-vowel form) |
| Channel | チャンネル | |
| Thread | スレッド | |
| Task | タスク | Status values below |
| Message | メッセージ | |
| Direct Message / DM | ダイレクトメッセージ / DM | Long form in titles, "DM" in dense UI |
| Usage data (Share usage data) | 使用状況データ（使用状況データを共有） | Settings › Account switch; copied from the web ja catalog |
| Mention | メンション | Verb: メンションする |
| Member | メンバー | |
| Agent | エージェント | Never 智能体-style translation; katakana only |
| Human(s) | 人間 | Explicit contrast with エージェント (Members page sections) |
| External user (unattributed bridged sender) | 外部ユーザー | Name shown for a message bridged from another app (e.g. Slack) without author details; copied from the web ja catalog (`message.author.externalFallback`) |
| External (someone from another server) | 外部 | Profile card ribbon "外部：{servers}", author row "{servers} から"; copied from the web ja catalog `message.profilePreview.external*` / `fromServers` (botiverse/slock #14535) |
| Connected to Slack / Private channel connected to Slack (a Slack channel's icon, read by screen readers) | Slack と連携中 / Slack と連携中の非公開チャンネル | Copied from the web ja catalog `channel.slackConnected` / `channel.slackConnectedPrivate` (botiverse/slock #16042) |
| Connected to Feishu / Connected to Feishu · Private (a Feishu channel's icon, read by screen readers) | Feishu と連携中 / Feishu と連携中 · 非公開 | Copied from the web ja catalog `channel.feishuConnected` / `channel.feishuConnectedPrivate` (botiverse/slock #17858) |
| External channel / Private external channel (an external channel's icon, read by screen readers) | 外部チャンネル / 非公開の外部チャンネル | Copied from the web ja catalog `channel.externalMembers` / `channel.externalMembersPrivate` (botiverse/slock #16060) |
| Sync paused / Sync waiting / Sync blocked (a bridged channel's stopped sync, on its header and sidebar row) | 同期を一時停止中 / 同期待機中 / 同期が停止 | Copied from the web ja catalog `message.chatPanel.slackSyncPaused` / `slackSyncWaiting` / `slackSyncStalled` (shared across Slack and Feishu, botiverse/slock #17858) |
| External (Home's section of external channels) / Create external channel | 外部 / 外部チャンネルを作成 | The section title and its "+"; replaces 共同チャンネル / 共同チャンネルを作成; copied from the web ja catalog `layout.sidebar.external` / `layout.sidebar.createExternalChannel` (botiverse/slock #15939) |
| Computer / Machine | コンピューター | Long-vowel MS style; daemon = デーモン |
| Per-agent memory limit | エージェントごとのメモリ上限 | Computer page warning; copied from the web ja catalog (botiverse/slock #10860) |
| Pinned content (Channel details) | ピン留めされたコンテンツ | One Artifact pinned as a strip above a channel's timeline ("Artifact をピン留め", "ピン留めされたコンテンツの設定"); copied from the web ja catalog `channel.announcement.*` (botiverse/slock #15659). Not the product's AnnouncementDialog |
| Connect your servers / Connected by you (a member connects a server to a channel) | 所属しているサーバーを接続 / あなたが接続 | Connected servers ⋯ (`joint_member_connect_*`); the title follows the web ja `channel.externalInvite.dialog.serversLabel` (the web ja catalog has no `channel.memberConnect.*` yet) |
| Lounge (an agent's public conversation) | ラウンジ | "{name} のラウンジ"; copied from the web ja catalog `agent.lounge.*` |
| Subagent (an agent's sub-agent run) | サブエージェント | Activity tab Sub-agents view; copied from the web ja catalog `activity.subagents.*` (botiverse/slock #proj-runtime:#41) |
| Low disk / Needs upgrade / Needs reinstall | ディスク不足 / アップグレードが必要 / 再インストールが必要 | Computers rack card chips; copied from the web ja catalog (`machine.diskLow.chip`, `machine.versionNotice.chip*`) |
| Runtime update check "1.5.10 → 1.5.11 available" / "1.5.11 · Latest" / "Couldn't check for updates" / "Updates are managed outside Raft" | 1.5.10 → 1.5.11 が利用可能 / 1.5.11 · 最新 / アップデートを確認できませんでした / アップデートは Raft の外で管理されています | A runtime card's version line; an update is アップデート, the button that installs it stays アップグレード; copied from the web ja catalog (`machine.runtimeUpgrade.updateAvailable`, `.latest`, `.checkUnavailable*`, `.managedElsewhere*`, botiverse/slock #15429) |
| Runtime usage "62% used" / "Used up" | 使用済み 62% / 上限に達しました | Usage says what is used, never what is left (raft-ui 0.50); copied from the web ja catalog (botiverse/slock #11855) |
| Computers rack line "62% used" / "Used up" / "Other runtimes" | 62%使用 / 上限到達 / その他のランタイム | The short forms of a rack card line (disk, memory, a runtime's usage); copied from the web ja catalog (`machine.rack.percentUsed`, `machine.rack.usedUp`, `machine.rack.otherRuntimes`) |
| Runtime usage credits (Codex: a full window the account keeps running past) | クレジット ("上限到達 · クレジット使用中", "クレジット %s", "クレジット無制限") | slock #15374 `accounts[].credits`; the web ja catalog has no credits copy yet, so mobile chose this first; align when the web adds it |
| Tasks page Mine / All, sections Assigned / Started by you, sort Recently updated / Least recently updated / Recently created | 自分 / すべて、あなたの担当 / あなたが依頼、更新が新しい順 / 更新が古い順 / 作成が新しい順 | The Tasks page toolbar and list; copied from the web ja catalog (`task.page.tab.mine`, `task.filter.tabAll`, `task.page.section.*`, `task.page.sort.*`, slock staging c6580f2f41a6) |
| Computers view List / Cards | コンピューターの表示: リスト / カード | The Computers page header toggle; copied from the web ja catalog (`machine.rack.viewAria`, `machine.rack.viewList`, `machine.rack.viewCards`) |
| Workspace | ワークスペース | |
| Attachment | 添付ファイル | |
| Artifact / Artifacts | Artifact / Artifacts | Workspace Artifacts; kept in English as the web ja catalog does (「無題の Artifact」); the app name is always "Artifacts" |
| Settled / Settle / Unsettle (an Artifact marked done) | 確定済み / 確定にする / 確定を取り消す | The Settled tag after an Artifact card's version and its Activity lines (「{name} が確定しました」, 「{name} が確定を取り消しました」, 「確定後の新しいバージョン v{n}」); Working = 作業中. Copied from the web ja catalog `artifacts.settled.*`, `artifacts.activity.settled` (botiverse/slock #15654) |
| Saved | 保存済み | Bookmark feature |
| Pinned / Pin | ピン留め | Unpin = ピン留めを解除 |
| Follow (thread) | フォロー | Unfollow = フォロー解除 |
| Forward picker "Threads & tasks" / "Current" | スレッドとタスク / 現在 | The Forward picker's group of threads and task discussions and the badge on the one it was opened from; copied from the web ja catalog (`message.forwardComposer.conversations`, `message.forwardComposer.currentConversation`, botiverse/slock #12621) |
| Archive | アーカイブ | |
| Mute / Unmute | ミュート / ミュートを解除 | |
| Inbox | 受信トレイ | Agent-permission surface too |
| Activity | アクティビティ | |
| Reaction | リアクション | |
| Trace ID (under an error) / Copy trace ID / Trace ID copied | トレース ID / トレース ID をコピー / トレース ID をコピーしました | The failed request's server id shown with a copy action; copied from the web ja catalog (`errors.traceId.*`) |
| Forward | 転送 | |
| Quote | 引用 | |
| Draft | 下書き | |
| Unread | 未読 | Mark as read = 既読にする |
| Filter (a list control) | 絞り込み | Clear = 絞り込みを解除; copied from the web ja catalog (botiverse/slock #11383). 「フィルター」 stays in body copy that names a filter combination |
| Read (receipt: someone else has read it) | 既読 | Not read yet = 未読 (web read_receipts_v0) |
| Notification | 通知 | |
| Computer (the one you use Raft on, vs. a phone) / Phone | パソコン / スマートフォン | Phone push delay setting (`settings_notifications_mobile_delay_*`); not an agent Computer (コンピューター). zh-CN uses 电脑 / 手机 the same way |
| Join / Leave (channel, server) | 参加 / 退出 | |
| Sign in / Sign out | ログイン / ログアウト | One pair everywhere; never サインイン |
| Connected accounts | 連携アカウント | |
| Delete account / Deleted user | アカウントを削除 / 削除済みユーザー | Settings › Account deletion request; "Request deletion" = 「削除を依頼」. zh-CN 删除账户 / 已删除用户 |
| Assistant (personal) | アシスタント | Web `assistant.*` catalog term |
| Sent by (assistant, on the owner's behalf) | 〜が代理送信 | "sent by Friday" = 「Friday が代理送信」; deleted = 「削除済みのアシスタントが代理送信」 (RFC 077) |
| Otter (the assistant's entry on the composer) | カワウソ | Web `assistant.otter.*`: "Collapse to otter" = 「カワウソにしまう」 |
| Paused (an assistant an admin paused) | 一時停止中 | Web `assistant.paused.chip` |
| Retracted (message, by its owner) | 取り消し | "This message was retracted." = 「このメッセージは取り消されました。」; copied from the web ja catalog `message.delegated.retracted` (RFC 077) |
| Connected Apps | 連携アプリ | OAuth surface |
| Marketplace | マーケットプレイス | |
| Apps (the server's Apps page, rail entry) | アプリ | Web `apps.page.title`; Settings' OAuth row stays 連携アプリ |
| Help (rail) / Help & resources | ヘルプ / ヘルプとリソース | Web `layout.leftRail.tabHelp` / `helpMenuTitle` |
| App (as a sender: the badge after an App's identity) | アプリ | Badge after the name: アプリ / アプリ · <App>; never ボット; copied from the web ja catalog (botiverse/slock #11845) |
| Built-in | 組み込み | |
| Join link | 参加リンク | |
| Billing / Plan / Usage | 請求 / プラン / 使用量 | |
| Storage | ストレージ | |
| Downloads (download centre) | ダウンロード | Settings › Storage › Downloads; a running download is ダウンロード中 |
| Appearance | 外観 | |
| Language & Region | 言語と地域 | |
| Danger Zone | 危険な操作 | |
| Release Notes | リリースノート | |
| Feedback | フィードバック | |
| Diagnostics | 診断 | |
| Licenses | ライセンス | |
| Onboarding | オンボーディング | |
| Runtime | ランタイム | Agent runtime config |
| Reasoning (an agent's reasoning effort) | 推論の強度 | The profile's row and the Members agent rows (「推論の強度：High」); copied from the web ja catalog (`agent.runtimeConfig.reasoning`, `members.page.reasoningEffortDescription`, botiverse/slock #15691) |
| Skill | スキル | |
| Knowledge | ナレッジ | Agent manual/knowledge base |
| Reminder | リマインダー | |
| Action card | アクションカード | Approve = 承認 |
| Scope (OAuth) | スコープ | |
| Install (an app) | インストール | Marketplace app on a Server; button = アプリをインストール |
| Marketplace | マーケットプレイス | |
| Login scopes / Data access | ログインのスコープ / データアクセス | An app's permission set (web `appPermissionSet.*`) |
| Revoke access (an App's grants for an agent) / Grant (one of them) | アクセスを取り消す / 許可 | Agent Apps tab; per grant 取り消す, "Not revoked" = 未取り消し; copied from the web ja catalog (`agent.apps.revoke*`, botiverse/slock #13293) |
| Owner / Admin | オーナー / 管理者 | |
| Role | 役割 | |
| Permission | 権限 | "No permission" = 権限がありません |
| Session | セッション | |
| Public / Private | 公開 / 非公開 | Channel visibility |
| Timestamp (video comment) | タイムスタンプ | Video comment anchor `M:SS`; copied from the web ja catalog (`message.messageItem.addTimestamp`) |
| Two-step verification | 2 段階認証 | Half-width space before 段階; web `settings.twoStep.*` |
| Passkey | パスキー | Count: パスキー N 個 (web `settings.twoStep.passkeyCount`) |
| Login & security | ログインとセキュリティ | Settings › Account group of the passkey and two-step rows |
| Device login (a code a terminal shows) / Approve device login | デバイスのログイン / デバイスのログインを承認 | Add Computer's code field (`settings_computers_code_*`); copied from the web ja catalog (`machine.add.code.*`, `pages.deviceLogin.*`, botiverse/slock #15612 / #15980) |

Brand names stay in Latin script: **Raft**, **Hands**, **Claude Code**,
**Kuikly**, **Markdown**, **OAuth**, **API**.

## Task statuses

| Status | Japanese |
| --- | --- |
| Todo | 未着手 |
| In Progress | 進行中 |
| In Review | レビュー中 |
| Done | 完了 |
| Closed | クローズ |

## Style rules

- Sentences use polite form (です／ます); buttons and labels use terse
  noun/verb-stem forms (保存, 削除, 再試行).
- Errors follow the pattern 「〜できませんでした」 for failures and
  「〜する権限がありません」 for permission denials; retry guidance is
  「もう一度お試しください。」.
- Sentence-final punctuation is fullwidth 「。」/「？」; ASCII placeholders,
  counts, and units keep halfwidth digits with a surrounding space
  (%1$d 件, 8 文字以上).
- ALL-CAPS English labels are rendered as normal Japanese words (zh precedent:
  `REMOVING` → 削除中).
- Language self-names stay in-language in the language menu (English, 简体中文,
  日本語).
- The `_bilingual` announcement strings keep the "<ja> / <en>" bilingual shape.
- `app_locale_request_tag` must be `ja` in the ja catalog (locale routing, not
  display text).
