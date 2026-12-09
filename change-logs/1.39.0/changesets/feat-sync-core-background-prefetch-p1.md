---
type: added
area: performance
platforms: [android, ios, desktop]
rollout: flag:mobile_sync_core_prefetch_v0
---

## zh-CN
- 打开频道时，后台会悄悄预取当前可见消息的子话题和关联任务会话，点进去即可直接看到最新内容。预取不会标记已读，也不会改变未读数或在线状态；会遵守限速，并在省电模式、流量节省模式或离线时暂停。

## en
- While a channel is open, the app quietly prefetches the reply threads and linked task conversations of the visible messages, so opening one shows fresh content right away. Prefetch never marks anything read and never changes unread counts or presence. It is rate-limited and pauses in low power mode, with data saver on, or when offline.

## ja
- チャンネルを開いている間、表示中のメッセージのスレッドと関連タスクの会話をバックグラウンドで先読みし、開いたときにすぐ最新の内容を表示します。先読みで既読になったり、未読数やオンライン状態が変わったりすることはありません。頻度は制限され、低電力モード・データセーバー有効時・オフライン時は停止します。
