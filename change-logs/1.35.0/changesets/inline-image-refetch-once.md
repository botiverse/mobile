---
type: fixed
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复无缩略图的内联图片及合并转发卡片图片在签名链接首次加载失败时直接停留为失败占位图的问题：首次失败会自动失效缓存并合并在 50ms 窗口内批量刷新一次签名链接（按服务端 50 条上限分批），即便刷新返回同一秒内生成的相同链接也会重新加载一次；刷新中保持加载外观，第二次失败或刷新失败时再显示失败占位图，缩略图加载失败则保持直接显示占位图且不发起链接请求。

## en
- Fixed inline message images and forwarded-bundle images rendered from signed URLs showing a permanent failure placeholder on their first load error: on first failure, the cached URL is invalidated and refetched once in a 50 ms coalesced batch (chunked at the 50-id server limit), retrying once even when the server re-mints an identical URL within the same second while keeping the loading appearance until retry completes; a second failure or failed/empty refetch shows the failure placeholder, and thumbnail-backed images keep immediate placeholder behavior without requesting a signed URL.

## ja
- サムネイルのないインライン画像および転送バンドル内の画像で署名付き URL の初回読み込みに失敗した際、すぐに失敗プレースホルダーになる問題を修正しました。初回失敗時はキャッシュを無効化し、50ms ウィンドウでまとめて再取得（サーバー上限 50 件ごとに分割）して 1 回だけ再試行します（同じ秒に同一 URL が再発行された場合も再試行）。再取得中は読み込み表示を維持し、2 回目の失敗または再取得失敗時に失敗プレースホルダーを表示します。サムネイル画像は署名付き URL を要求せず即座にプレースホルダーを表示します。
