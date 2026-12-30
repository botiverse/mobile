---
type: fixed
area: voice
platforms: [android, ios, desktop]
rollout: full
pull_request: 7295
---

## zh-CN

修复语音听写点击直发时偶发 WebSocket 未及时关闭的问题：将 WebSocket 关闭刷新整体纳入有界超时保护，并在清理任务中同步进入不可取消区，避免输入框同帧销毁时遗漏关闭连接。

## en

Fixed an edge case where instant-submit voice dictation could leave the dictation WebSocket open: bounded `session.close(...)` with the close-flush timeout before forcing session cancellation, and hardened `DictationEngine` teardown against immediate composer scope disposal.

## ja

音声入力の即時送信時に WebSocket が閉じられず残ることがある不具合を修正しました。`session.close(...)` をタイムアウト付きで保護して確実にセッションを終了させ、コンポーザー破棄が同フレームで起きた場合でも確実にクリーンアップされるようにしました。
