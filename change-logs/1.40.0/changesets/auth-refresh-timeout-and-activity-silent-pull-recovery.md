---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6837
rollout: full
---

## zh-CN

在弱网或冷启动建连较慢时，重新打开应用后的登录续期不再因单次等待过短而提前中断，动态列表也不再长时间卡住；当动态页已有刷新耗时超过 10 秒时，再次下拉刷新会直接取消旧请求并重新加载。

## en

On slow networks or after a cold start, session renewal no longer times out too early during a slow connection and leaves Activity stuck. Pulling to refresh in Activity now cancels a stalled refresh after 10 seconds and starts a fresh load.

## ja

通信が遅い環境や起動直後の接続に時間がかかる場合でも、ログイン状態の更新が早すぎるタイムアウトで中断されてアクティビティが止まる問題を防ぎます。アクティビティの更新が 10 秒以上止まっている状態で下に引っ張ると、古い読み込みを取り消して新しく読み込み直します。
