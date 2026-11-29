---
type: added
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
在 Agent 上下文查看（View Context）面板中完整解析并渲染所有附带帧类型（`card`、`card-status`、`task-edit` 及其 `title`/`description`、`note` 与 `reaction`），不再落入「未显示」计数；合并同类连续项（附件、任务、回应）到单行展示；通过独立不可拆分的数值盒渲染经校验的 Raft 字段，并对 `View:` 命令实施封闭类型校验；所有外部自由文本均通过 2dp `line-seam` 引用条展示（对应 `slock` `#17398`、`#17436`）。

## en
Parsed and rendered all remaining attached frame kinds (`card`, `card-status`, `task-edit` with current `title`/`description`, `note`, and `reaction`) in Agent View Context instead of collapsing them into "Not shown" counts, grouped consecutive same-kind frames (attachments, tasks, reactions) under one term, rendered validated Raft values in non-splitting inline boxes with closed-type `View:` command validation, and displayed free-text content behind a 2dp `line-seam` quote bar (`slock` `#17398`, `#17436`).

## ja
Agent コンテキスト表示（View Context）で、すべての付帯フレーム種別（`card`、`card-status`、`task-edit` と現在の `title`/`description`、`note`、`reaction`）をパースして表示するようにし、「非表示」件数へ落ちないようにしました。同種フレーム（添付ファイル・タスク・リアクション）を 1 行にまとめ、検証済みの Raft 値は途中で分割されないインラインボックスで表示し、`View:` コマンドを閉じた型で検証した上で、自由記述テキストは 2dp の `line-seam` 引用バー付きで表示します（`slock` `#17398`・`#17436`）。
