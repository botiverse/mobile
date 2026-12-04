---
type: improved
area: apps
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- Agent 详情 › 应用接入 `mcp_account_model` 共享/个人账号模型：展示每个 MCP App 当前使用的账号状态（共享账号、个人账号、登录已过期、已关闭、管理员排除、App 已关闭等），支持有权限的管理员或创建者直接开关单 Agent 排除状态，点击即可跳转至对应的 App 详情 › 账号行（`?mcp_app=` 与 `&mcp_account=`）；服务端未开启时自动回退至旧版界面。
- 账号请求卡片支持服务端 `not_given` 响应原因：点击「使用我的账号」或确认后若未能授予，卡片保持打开并在操作区以中性提示说明原因（已在使用他人个人账号、未开启该 App、被管理员排除或其他原因），同时在 `mcp_account_model` 开启时统一引导至 App 详情 › 账号。

## en
- Added `mcp_account_model` shared/personal account model support to Agent profile › Apps: displays each MCP App's active account or status (shared account, personal account, sign-in expired, turned off, excluded by admin, App turned off, or no sign-in needed), supports per-agent exclusion switches where permitted with automatic re-read, and deep-links straight to the App's Accounts row (`?mcp_app=` and `&mcp_account=`), falling back cleanly to the legacy rows when the server flag is off.
- Updated MCP account-request chat cards to display a neutral inline note explaining why "Use my account" gave nothing (`uses_another_personal_account`, `app_off_for_agent`, `excluded_by_admin`, or fallback wording) from both direct taps and the confirmation sheet, and aligned addressed connect cards with the retired Accounts seam when `mcp_account_model` is enabled.

## ja
- Agent プロフィール › アプリに `mcp_account_model`（共有／個人アカウントモデル）対応を追加しました。各 MCP App の利用アカウントや状態（共有アカウント、個人アカウント、ログイン期限切れ、オフ、管理者による除外、App オフなど）を表示し、権限のある管理者・作成者には個別除外スイッチを提供、タップで該当 App のアカウント画面（`?mcp_app=` / `&mcp_account=`）へ直接遷移します（フラグ無効時は従来の表示にフォールバック）。
- アカウント依頼カードで `not_given` 応答に対応し、「自分のアカウントを使う」または確認後に付与されなかった理由をアクション欄に中立の注記として表示するようにしました。また `mcp_account_model` 有効時は宛先指定カードも「アカウントを開く」案内へ統一しました。
