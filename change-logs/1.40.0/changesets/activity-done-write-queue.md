---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6758
rollout: full
---

## zh-CN

在“动态”中连续标记很多条为“完成”时，同一服务器最多同时发送 3 个请求，其余按顺序排队；排队中的条目不会重新出现。切换账号后，尚未发出的“完成”不会以新账号发送。服务器暂时繁忙时，已读和“完成”会稍后自动重发，不再显示为失败。

## en

Pressing Done on many Activity rows in a row now sends at most 3 requests per server at a time and queues the rest in order; a queued row does not come back while it waits. A Done still waiting when you switch accounts is not sent as the new account. When the server is briefly busy, reads and Done are sent again shortly instead of showing as failed.

## ja

アクティビティで多くの行を続けて「完了」にしたとき、同じサーバーへの送信は同時に最大 3 件となり、残りは順番に待機します。待機中の行が再び表示されることはありません。アカウントを切り替えた時点でまだ送信されていない「完了」は、新しいアカウントとして送信されません。サーバーが一時的に混み合っているときは、既読と「完了」が少し後に自動で再送され、失敗として表示されなくなりました。
