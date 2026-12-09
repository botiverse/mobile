---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 6672
---

## zh-CN
- 打开会话时不再重复请求失败回合提示和 Worker 状态：同一会话同一时间只发一次读取，短时间内关闭再打开、或页面加载中输入栏状态变化都不会重新读取；重连、额度重置和重置会话的刷新在已有读取完成后只补发一次。读取失败（如离线）时保留已显示的提示和状态，不再清空。提示和状态仍会实时更新。

## en
- Opening a conversation no longer requests its failed-turn notices and Worker status several times: one read runs per conversation at a time, closing and quickly reopening it or the composer settling while the page loads no longer reads again, and a refresh after a reconnect, quota reset or session reset waits for a read already under way and then runs once. A read that fails (for example offline) keeps the notices and status already shown instead of clearing them. Notices and status still update live.

## ja
- 会話を開いたときに、失敗したターンの通知と Worker の状態を何度も取得しなくなりました。1 つの会話につき同時に行う読み込みは 1 回だけで、すぐに閉じて開き直した場合やページ読み込み中に入力欄の状態が変わった場合も再取得しません。再接続、利用枠のリセット、セッションのリセット後の更新は、進行中の読み込みが終わってから 1 回だけ行います。読み込みに失敗した場合（オフラインなど）も、表示中の通知と状態は消えずに残ります。通知と状態は引き続きリアルタイムで更新されます。
