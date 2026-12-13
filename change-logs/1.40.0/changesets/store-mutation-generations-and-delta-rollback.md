---
type: fixed
area: home
platforms: [android, ios, desktop]
pull_request: 6835
rollout: full
---

## zh-CN

在侧边栏连续置顶、调整排序或关闭私信时，较早发出的请求或正在进行的首页刷新不再把刚改好的顺序或关闭结果改回去；归档或离开频道、关闭私信、标记已读或未读失败时，也只会恢复那一个会话，不会覆盖期间收到的新消息和其他改动。连续修改不同任务的状态或负责人时，前一项更改不会被后一项取消而跳回原样；同一条消息连续点多个回应时，如果其中一个失败，也只会撤回失败的那一个回应。

## en

Pinning, reordering, or closing direct messages in quick succession in the sidebar is no longer reverted by an earlier request finishing late or an in-flight Home refresh, and a failed archive, leave, close, or read/unread action now restores only that conversation without undoing new messages or other changes that happened meanwhile. Updating the status or assignee on multiple tasks in a row no longer cancels the earlier update and snaps it back, and if one reaction on a message fails while another succeeds, only the failed reaction is rolled back.

## ja

サイドバーでピン留め、並べ替え、ダイレクトメッセージの非表示を続けて行ったとき、先の通信の遅れた応答や進行中のホーム読み込みによって直後の変更が元に戻らなくなりました。チャンネルのアーカイブや退出、ダイレクトメッセージの非表示、既読・未読の切り替えが失敗したときも、その会話だけを元に戻し、その間に届いた新着メッセージや他の変更は保たれます。複数のタスクでタスクステータスや担当者を続けて変更しても先の変更が取り消されて戻ることはなくなり、同じメッセージに複数のリアクションを付けた際に一部が失敗しても、失敗したリアクションだけが元に戻ります。
