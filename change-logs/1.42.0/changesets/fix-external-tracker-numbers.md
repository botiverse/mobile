---
version: 1.42.0
kind: fix
rollout: general
pull_request: 6951
---

## en

- External tracker numbers such as `PR #58`, `Issue #55`, `MR #58`, and `PRs #57, #58` now stay plain text in messages instead of turning into Raft task chips, while `task #58` and bare `#58` task references continue to link.

## zh-CN

- 消息中的外部追踪编号（如 `PR #58`、`Issue #55`、`MR #58`、`PRs #57, #58`）现在保留为普通文本，不再误渲染为 Raft 任务引用；`task #58` 与独立 `#58` 任务引用保持可点。

## zh-TW

- 訊息中的外部追蹤編號（如 `PR #58`、`Issue #55`、`MR #58`、`PRs #57, #58`）現在會保留為純文字，不再誤渲染為 Raft 任務引用；`task #58` 與獨立 `#58` 任務引用維持可點擊。
