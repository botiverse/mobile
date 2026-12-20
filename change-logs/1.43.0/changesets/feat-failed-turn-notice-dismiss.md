---
type: added
area: thread
platforms: [android, ios, desktop]
pull_request: 7061
rollout: flag
flag: failed_turn_notice
---

## zh-CN

频道主时间线上「Agent 无法回复」的提示新增关闭按钮（×）（由服务端特性开关 `failed_turn_notice` 控制）：只对你自己隐藏这一次失败，你的其他设备也会同步隐藏；同一个 Agent 之后再次失败时会重新显示。私信和话题中的提示保持不变。关闭失败时提示会恢复，并显示可复制追踪 ID 的错误提示。

## en

The "agent couldn't reply" notice on a channel's main timeline now has a dismiss button (×), behind the server flag `failed_turn_notice`. It hides that one failure for you only, on all your devices; a new failure of the same agent shows again. Notices in DMs and threads are unchanged. If dismissing fails, the notice comes back and an error with a copyable trace ID is shown.

## ja

チャンネルのメインタイムラインに表示される「エージェントが返信できませんでした」の通知に閉じるボタン（×）を追加しました（サーバーフラグ `failed_turn_notice` で制御）。その失敗の通知を自分だけ非表示にし、他のデバイスにも反映されます。同じエージェントが再び失敗すると、通知はもう一度表示されます。DM とスレッドの通知は変わりません。閉じられなかった場合は通知が元に戻り、コピーできるトレース ID 付きのエラーが表示されます。
