---
type: improved
area: settings
platforms: [android, ios, desktop]
rollout: full
pull_request: 7291
---

## zh-CN

优化设备重启完成与远程升级通知的刷新方式：升级进度直接根据实时推送就地更新，其余在线设备按限流节奏合并刷新列表，仅发起操作的当前设备在完成时立即重拉。

## en

Improved Computer restart and remote upgrade live updates: upgrade progress now updates in place from realtime events while other online devices coalesce and throttle background list refreshes, and only the initiating device immediately re-reads the list on completion.

## ja

Computer の再起動完了やリモートアップグレード通知の更新処理を改善しました。アップグレードの進捗はリアルタイム通知からその場で反映され、他のオンライン端末はバックグラウンドの一覧再取得をまとめて制限しつつ、操作を開始した端末のみ完了時に即座に再取得します。
