---
type: improved
area: performance
platforms: [android, ios, desktop]
pull_request: 7045
rollout: full
---

## zh-CN

减少打开频道和私信后首帧之后的主线程工作：回复摘要同步移出主线程，未变化的回复预览不再触发重复更新，任务回复数按列表合并请求。

## en

Opening a channel or DM does less main-thread work after the first frame: reply summary syncing moves off the main thread, unchanged reply previews no longer trigger a repeat update, and task reply counts are requested once per list.

## ja

チャンネルや DM を開いた直後のメインスレッド処理を削減しました。返信サマリーの同期をメインスレッド外へ移し、変化のない返信プレビューで再更新を行わず、タスクの返信数はリストごとにまとめて取得します。
