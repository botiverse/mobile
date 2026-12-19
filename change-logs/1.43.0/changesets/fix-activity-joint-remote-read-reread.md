---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 7044
rollout: full
---

## zh-CN

在另一台设备上读过一个跨服务器共享（Joint）频道后，Activity 里这一行会马上单独从服务器重新读取未读数，不再要等十几秒后的整表刷新才变对。

## en

After you read a shared (Joint) channel on another device, its Activity row now reads its unread count again from the server right away, instead of staying stale until a full list refresh up to tens of seconds later.

## ja

別の端末で共有（Joint）チャンネルを読んだあと、Activity のその行はすぐにサーバーから未読数を読み直すようになりました。数十秒後の一覧全体の更新まで古い表示のまま残ることはありません。
