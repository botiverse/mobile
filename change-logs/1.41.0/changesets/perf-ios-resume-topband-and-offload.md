---
type: improved
area: ui
platforms: [android, ios, desktop]
pull_request: 6943
rollout: full
---

## zh-CN

优化切回前台时的页面流畅度：清理 iOS 端不再需要的状态栏诊断扫描，把切回前台的偏好检查、外部分享检测、通知整理与实时消息解析移至后台执行，并把首页与动态顶部连接和更新状态的变化限制在标题栏内，避免后台服务器重连或静默刷新引起整页卡顿。

## en

Improved smoothness when returning to the app: removed an obsolete iOS status-bar diagnostic scan, moved foreground preference checks, pending-share checks, notification cleanup, and realtime event parsing off the UI thread, and scoped Home and Activity connection and update status indicators to the header so background server reconnects or silent refreshes no longer redraw the entire list.

## ja

アプリ復帰時の動作の滑らかさを改善しました。iOS で不要になったステータスバー診断スキャンを削除し、復帰時の設定確認・保留中共有の確認・通知の整理・リアルタイムイベント解析をバックグラウンドへ移行しました。また、ホームとアクティビティの接続・更新表示の更新範囲をヘッダー内に限定し、他サーバーの再接続や静かな更新で一覧全体が再描画されないようにしました。
