---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6194
rollout: full
---

## zh-CN

修复了冷启动打开「动态」遇到服务端慢读缓存（`X-Raft-Stale: rw_slow`）时列表停在数小时前本地磁盘缓存不更新的问题：现在在首屏尚未拿到本次会话的新鲜读结果（或已超出服务端缓存窗口）时，会直接应用服务端返回的非空缓存页，同时保留本地已读、完成与实时未读叠加状态并继续后台恢复刷新。

## en

Fixed Activity staying stuck on an hours-old local disk cache after cold start when the server serves a remembered page (`X-Raft-Stale: rw_slow`): non-empty remembered pages now replace cold-start disk caches and snapshots older than the server's stale cache window while preserving local read, done, and realtime overlays and continuing background stale recovery.

## ja

コールドスタート後にアクティビティがサーバーの遅延読み取りキャッシュ（`X-Raft-Stale: rw_slow`）を受け取った際、数時間前のローカルディスクキャッシュのまま更新されない問題を修正しました。セッション内で新しい読み取りがまだ無い場合やキャッシュ有効期限を超えた場合は、空でないキャッシュページを適用しつつローカルの既読・完了・リアルタイム状態を保持し、バックグラウンドで回復リフレッシュを継続します。
