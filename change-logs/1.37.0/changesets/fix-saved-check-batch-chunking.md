---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复大频道与长线程加载超过 200 条消息时，收藏状态校验（`POST /api/channels/saved/check`）未按服务端 200 条上限分片而返回 400 的问题。

## en
- Fixed `POST /api/channels/saved/check` returning HTTP 400 (`message_ids_too_many`) in large channels and threads with more than 200 loaded messages by chunking requests at the server's 200-ID batch limit and merging saved IDs.

## ja
- 200件を超えるメッセージを読み込んだ大規模チャンネルや長いスレッドで、保存済み状態の確認（`POST /api/channels/saved/check`）が上限超過で 400 エラーになる問題を、200件ごとに分割・統合するよう修正しました。
