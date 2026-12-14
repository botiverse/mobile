---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

任务会话里的认领、转接认领、取消认领与取消指派系统行，以及早期的三行双语迁移通知，现在与网页端保持一致：任务标题缺失、旧记录未记录前任负责人或缺少成员名称时整行回退显示英文原文，所有 8 种语言的文案与网页端对齐；仅当旧迁移通知无结构化元数据且严格符合三行格式时按当前界面语言只显示对应一段。

## en

Single-line task claim, take-over, release, and unassign notices and legacy three-line bilingual migration notices now match the web client: assignment lines fall back as a whole to the stored English text when the task title is not loaded, `previousAssignee` was not recorded, or a required actor name is missing, with all 8 locales aligned; legacy migration notices split by UI language only when carrying no metadata and matching the exact three-line shape.

## ja

タスク会話の担当・引き継ぎ・担当解除・割り当て解除のシステム行と、従来の 3 行バイリンガル移行通知の表示ルールを Web 版と統一しました。タスクタイトルが未読み込みの場合、`previousAssignee` が記録されていない古い行、または必要なメンバー名が取得できない場合は行全体を英語原文のまま表示し、8 言語の文言を揃えました。従来の移行通知はメタデータを持たず厳密に 3 行形式を満たす場合のみ表示言語に合わせて切り替えます。
