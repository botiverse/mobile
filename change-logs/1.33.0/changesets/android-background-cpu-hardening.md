---
type: fixed
area: browser
platforms: [android, ios, desktop]
pull_request: 6163
rollout: full
---

## zh-CN
降低后台 CPU 占用：Android 内置网页视图在应用退到后台或完成预热并停放缓存时会自动暂停页面活动，回到前台或点击打开时立即恢复；同时在应用进入后台后自动暂停「添加电脑」的连接状态轮询与会话协作进度的计时刷新。

## en
Reduced background CPU usage: embedded web views on Android now pause page activity while the app is in the background or parked after prewarming, and resume immediately when returning to the foreground or opening a page. Background polling while waiting to connect a computer and periodic elapsed-time refreshes in conversation worker status lines also now pause whenever the app is not in the foreground.

## ja
バックグラウンド時の CPU 負荷を軽減しました。Android の内蔵ウェブビューはアプリがバックグラウンドに移行した際やプリウォーム完了後の待機中にページ動作を自動停止し、フォアグラウンド復帰時やページを開く際にすぐ再開します。あわせて、コンピューター追加の接続待機ポーリングやスレッド作業状況の経過時間更新もバックグラウンド中は自動停止するようにしました。
