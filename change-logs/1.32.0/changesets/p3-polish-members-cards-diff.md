---
type: improved
area: ui
platforms: [android, ios, desktop]
rollout: full
pull_request: 6098
---

## zh-CN
- 成员列表操作菜单将分隔线移至「直接发消息」与「编辑 Agent」之间，与网页端菜单分组一致。
- 动作卡片兜底图标表补齐 `agent:approve_call` 与 `assistant:owner_action`。
- `.diff` / `.patch` 附件卡片支持按需展示变更统计（文件数、变更块、`+N -M`），文件预览页支持结构化统一 Diff 高亮视图。

## en
- Moved the Members row menu separator between Direct message and Edit agent to match web grouping.
- Added `agent:approve_call` and `assistant:owner_action` to the Action Card fallback header icon table.
- Added cached diff stats (`files · hunks · +N -M`) on `.diff`/`.patch` attachment cards and a structured unified diff preview panel.

## ja
- メンバー一覧の操作メニューで区切り線を「ダイレクトメッセージ」と「Agent を編集」の間に揃え、Web 版と一致させました。
- アクションカードのフォールバックアイコン表に `agent:approve_call` と `assistant:owner_action` を追加しました。
- `.diff` / `.patch` 添付カードに差分統計（`+N -M`）を表示し、ファイルプレビューに構造化 unified diff 表示を追加しました。
