---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 升级操作卡片协议至 schemaVersion 11：支持规范内 `close.v1` 关闭按钮（含幂等 `alreadyEnded` 重绘、403 隐藏与 409 重读状态）、外部邀请 `intent.invite_external` 按钮及批量迁移结果中的 `intent.migrate_agent_batch_progress` 进度按钮，在规范提供对应按钮时不再重复绘制框架自带按钮。
- 统一操作卡片降级与 MCP 连接卡片行为：`integration:connect_mcp` 卡片不再依赖 `mcp_personal_accounts` 开关，始终基于规范和原生选择器渲染，并在开启 `mcp_account_model` 时引导前往 App 详情 › 账号；无法读取规范的操作卡片统一降级为纯展示视图，并移除已废弃的 `plan:trial` 代码路径。

## en
- Upgraded action cards to schemaVersion 11 with support for spec-driven `close.v1` buttons (including idempotent `alreadyEnded` redraws, 403 hiding, and 409 state re-reads), `intent.invite_external` invite buttons, and result-tree `intent.migrate_agent_batch_progress` progress buttons, suppressing duplicate frame-drawn buttons whenever the spec provides them.
- Unified MCP connect and fallback action cards: `integration:connect_mcp` cards now always render from their spec with the native slot regardless of `mcp_personal_accounts` (showing the App's Accounts seam when `mcp_account_model` is enabled), unreadable specs fall back to a strictly view-only card, and dead `plan:trial` code paths have been removed.

## ja
- アクションカードを schemaVersion 11 に対応させ、仕様ベースの `close.v1` ボタン（冪等な `alreadyEnded` 再描画、403 時の非表示、409 時の再読み込みを含む）、`intent.invite_external` 招待ボタン、結果ツリーの `intent.migrate_agent_batch_progress` 進捗ボタンをサポートし、仕様側にボタンがある場合はフレーム側の重複ボタンを描画しないようにしました。
- MCP 接続カードとフォールバック表示を整理しました。`integration:connect_mcp` カードは `mcp_personal_accounts` に依存せず常に仕様とネイティブスロットから描画され（`mcp_account_model` 有効時はアプリの「アカウント」への案内を表示）、仕様を読み取れないカードは閲覧専用フォールバックに統一し、廃止済みの `plan:trial` コードを削除しました。
