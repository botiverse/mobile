---
type: added
area: agents
platforms: [android, ios, desktop]
rollout: flag:failed_turn_notice
---

## zh-CN
- 在 `failed_turn_notice` 开关启用时，会话输入框上方新增 Agent 回复失败提示行（含单 Agent 提示、多 Agent 汇总列表与详情弹窗），支持查看管理者诊断详情、复制错误详情、手动重试（含离线与频控提示）及按失败原因提供的修复入口，并在 8 种语言下对齐文案。

## en
- Behind the `failed_turn_notice` flag, added the Agent failed-turn notice row above the conversation composer (single-agent notice, multi-agent sheet, and detail sheet with Copy details, manual Retry with offline/rate-limit feedback, manager-only diagnostic details, and failure-specific fix actions) across all 8 locales.

## ja
- `failed_turn_notice` フラグ有効時、コンポーザー上部にエージェント返信失敗通知行（単一通知・複数一覧シート・詳細シート）を追加しました。管理者向け診断詳細の取得、詳細コピー、オフライン／レート制限トースト付きの手動再試行、失敗種別に応じた修復アクションに対応し、8言語すべての文言を整備しました。
