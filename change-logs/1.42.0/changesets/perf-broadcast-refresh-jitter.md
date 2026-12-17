---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
pull_request: 7018
---

## zh-CN

为实时广播触发的 Agent 与电脑列表重拉增加 0–5 秒随机抖动与合并（交互式升级推送保持快速响应，并在切回前台与列表刷新时确保跳过过期在途请求），避免多台设备收到广播时同时回源造成服务端瞬时峰值。

## en

Added a 0–5s random spread and burst coalescing to realtime broadcast-driven agent and computer list refreshes (keeping interactive upgrade updates prompt and ensuring foreground and realtime refreshes never join stale in-flight agent reads) to smooth out fleet-wide refresh spikes.

## ja

リアルタイム通知をきっかけとしたエージェント一覧・コンピューター一覧の再取得に 0〜5 秒のランダムな分散待機と統合を追加し（アップグレード進捗などの操作通知は迅速な反映を維持し、復帰時・更新時は古い進行中リクエストを再利用しないよう改善）、複数端末の同時アクセス集中を抑えました。
