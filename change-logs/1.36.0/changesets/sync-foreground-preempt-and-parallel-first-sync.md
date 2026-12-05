---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化应用从后台返回前台及首次同步速度：切回前台时自动让位取消后台遗留的重连与重试同步请求，并对首次全量快照刷新实施带并发上限控制的并行拉取，缩短回前台等待与首屏补齐耗时。

## en
- Improved foreground resume and initial sync latency by preempting stale background reconnect and retry pulls when returning to the foreground, and parallelizing initial snapshot reloads under a bounded concurrency cap.

## ja
- バックグラウンドから復帰した際の同期と初回同期を高速化しました。復帰時にバックグラウンドに残った再接続・再試行の同期リクエストを自動でキャンセルし、初回スナップショットの読み込みを同時実行上限付きで並列化しました。
