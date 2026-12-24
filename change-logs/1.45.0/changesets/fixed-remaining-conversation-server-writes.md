---
type: fixed
area: thread
platforms: [android, ios, desktop]
pull_request: 7161
rollout: full
---

## zh-CN

修复了在动态里标为未读，以及从成员详情、提醒记录或频道设置打开会话后，请求仍可能发往当前所选服务器的问题；现在它们始终发往对应会话自己的服务器。

## en

Marking an Activity row unread and opening conversations from member details, reminder runs, or channel settings now always send requests to that conversation's server.

## ja

アクティビティの未読マークや、メンバー詳細・リマインダー履歴・チャンネル設定から開いた会話での操作が、常にその会話のサーバーに送られるように修正しました。
