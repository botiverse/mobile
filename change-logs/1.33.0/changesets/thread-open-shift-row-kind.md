---
type: improved
area: thread
platforms: [android, ios]
pull_request: 6215
rollout: full
---

## zh-CN

在会话打开抖动追踪事件 `mobile.thread_open.shift` 中补充低基数字段 `row_kind`，在发生行高变化（`rows_resized > 0`）时标识变化幅度最大行的内容类别，便于按内容类型定位打开阶段排版跳动。

## en

Added a bounded `row_kind` attribute to `mobile.thread_open.shift` telemetry events whenever `rows_resized > 0`, identifying the content type of the row with the largest height delta so open-path layout shifts can be attributed by row kind.

## ja

スレッド表示時のレイアウトシフト計測イベント `mobile.thread_open.shift` に低カーディナリティ属性 `row_kind` を追加し、`rows_resized > 0` の際に最も高さ変化が大きい行のコンテンツ種別を記録できるようにしました。
