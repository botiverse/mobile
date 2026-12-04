---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化切换频道与打开消息串时的流畅度：将离线缓存与本地消息数据库的同步读写移出主线程，避免在切换会话和页面刷新时出现掉帧或卡顿。

## en
- Improved smoothness when switching channels and opening threads by moving local cache and message database reads and writes off the main UI thread, eliminating frame drops and stutters during navigation and refreshes.

## ja
- チャンネル切替やスレッド表示時の滑らかさを改善しました。オフラインキャッシュとローカルメッセージデータベースの読み書きをメインスレッドから切り離し、画面遷移や更新時のフレーム落ちや引っかかりを解消しています。
