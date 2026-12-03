---
type: improved
area: auth
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化启动与恢复会话时的鉴权流程：在调用 `/api/auth/me` 与 `/api/servers` 前复用单飞主动刷新逻辑提前续期已过期或即将过期的访问令牌，避免冷启动与前台恢复时产生无意义的 401 往返；同时将可经刷新恢复的中间态 401 排除出 `mobile.http.client` 失败统计，仅上报真正的终态鉴权失败。

## en
- Improved session restore and server list loading by proactively refreshing expired or expiring access tokens via the shared single-flight refresh flow before calling `/api/auth/me` and `/api/servers`, eliminating unnecessary startup/resume HTTP 401 round-trips; intermediate 401 responses recovered by token refresh are no longer counted as `mobile.http.client` failures while genuine terminal 401 failures remain reported.

## ja
- セッション復元およびサーバー一覧取得の認証フローを改善し、`/api/auth/me` と `/api/servers` を呼び出す前に共有シングルフライトの事前更新ロジックで期限切れまたは期限間近のアクセストークンを更新することで、起動・復帰時の不要な HTTP 401 往復を解消しました。あわせて、トークン更新で回復した中間 401 を `mobile.http.client` の失敗計測から除外し、真の終端 401 失敗のみを報告するようにしました。
