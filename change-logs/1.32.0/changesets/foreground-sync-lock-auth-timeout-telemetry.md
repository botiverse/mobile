---
type: fixed
area: sync
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化切回前台时的增量同步稳定性与速度：避免同步锁在重连等待期间阻塞前台同步，并在访问令牌过期时提前单次刷新以减少切回前台后的集中 401 重试与 5 秒超时。

## en
- Improved foreground sync speed and reliability by releasing the sync lock during reconnect snapshot jitter waits, proactively refreshing expired access tokens once before outbound bursts, and scoping the 5-second sync request timeout to the HTTP attempt rather than token refresh.

## ja
- フォアグラウンド復帰時の差分同期の速度と安定性を改善し、再接続待機中のロック競合、期限切れトークンによる 401 バースト、および 5 秒タイムアウトの発生を抑えました。
