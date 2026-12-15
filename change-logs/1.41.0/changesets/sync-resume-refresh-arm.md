---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: flag:mobile_sync_resume_refresh_v0
---

## zh-CN

在默认关闭的服务端特性开关 `mobile_sync_resume_refresh_v0` 后对齐 `sync:resume` 断线重连原地更新补拉协议（`refreshIds` / `updated` / `refreshUnavailable`，对应 `slock#19142` / `#19146`）：开关关闭时保持既有协议与重连行为 100% 不变（不发送 `refreshIds`、零额外 HTTP 读取）；开启后在每轮带 `sinceHorizon` 的首条 `sync:resume` 中按可见会话优先、最新消息优先附带最多 200 条已持有的服务端消息 UUID（排除本地未发送临时 ID），按 `message:updated` 原地合入返回的 `updated` 行（兼容 `Legacy` 与 `SyncCore` 合并路径），仅对全部 ID 纳入补拉的缓存会话解除断线标记；在 `refreshUnavailable`、超 200 上限未完全覆盖或首次无 `sinceHorizon` 恢复时原地刷新可见会话的已持有行，不覆盖深翻历史列表也不打断正在进行的锚点跳转；在切换服务器、登出与重连时完整重置挂起状态。

## en

Aligned mobile `sync:resume` reconnect in-place update refresh (`refreshIds` / `updated` / `refreshUnavailable`, matching `slock#19142` / `#19146`) behind the default-OFF server feature flag `mobile_sync_resume_refresh_v0`. When OFF, `sync:resume` payloads and reconnect behavior remain 100% unchanged (never sends `refreshIds`, zero extra HTTP reads). When ON, the round's first `sync:resume` with `sinceHorizon` attaches up to 200 distinct held server message UUIDs (visible conversations first, newest first, excluding local-only unsent IDs), applies returned `updated` rows in place as `message:updated` (honoring both `Legacy` and `SyncCore` merge paths), and lifts connect in-place gap marks only on fully covered cached conversations; on `refreshUnavailable`, partial-fit (> 200 IDs), or first no-horizon resume (once per sync start), refreshes open/visible conversations' held rows in place without clobbering deep scrolled-up lists or cancelling in-flight jumps, with full lifecycle resets on server switch, sign-out, and disconnect/reconnect.

## ja

デフォルト無効のサーバー機能フラグ `mobile_sync_resume_refresh_v0` 配下で、モバイルの `sync:resume` 再接続インプレース更新補完（`refreshIds` / `updated` / `refreshUnavailable`、`slock#19142` / `#19146` 相当）を実装しました。フラグ無効時は `sync:resume` ペイロードと再接続挙動を 100% 維持し（`refreshIds` 未送信・追加 HTTP 読み取りゼロ）、有効時は `sinceHorizon` 付き初回 `sync:resume` に表示中会話優先・最新順で最大 200 件の保持済みサーバーメッセージ UUID（ローカル未送信 ID 除外）を付与して返却された `updated` 行を `message:updated` としてインプレース反映し（`Legacy` / `SyncCore` 両経路対応）、全 ID が収まったキャッシュ会話のみ接続ギャップ印を解除します。`refreshUnavailable`・200 件超過による部分カバー・初回 `sinceHorizon` なし再開時は表示中会話の保持行のみ最新ページからインプレース更新し、深いスクロール履歴の上書きや進行中ジャンプの中断を防ぎ、サーバー切替・サインアウト・切断再接続時に保留状態を確実にリセットします。
