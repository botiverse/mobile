---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
pull_request: 6411
---

## zh-CN
- 修复任务指派卡片等消息行中长按发送者头像无法快速 @ 提及的问题，并统一消息头像与发送者名称的交互行为：任务指派卡片现支持长按发送者头像、点击发送者名称快速 @ 提及、长按名称复制昵称或账号、显示 Agent 在线状态并跟随滑动显时；同时对齐了右对齐消息在多选模式下的头像点击行为，以及只读预览场景下的无障碍语义。

## en
- Fixed long-pressing the sender avatar failing to insert an @ mention on task handoff rows and unified sender avatar and header interactions across message rows: task handoff rows now support long-press avatar mentions, tap-to-mention and copy-menu on the sender name, live agent status dots, and drag-to-reveal timestamps; right-aligned messages now match left-aligned selection behavior, and non-interactive preview rows no longer expose inactive actions.

## ja
- タスク引き継ぎカードなどのメッセージ行で送信者アバターを長押ししても @ メンションできない問題を修正し、アバターと送信者名の操作を統一しました。タスク引き継ぎ行でもアバター長押しでの @ メンション、送信者名タップでのメンション、長押しでの名前・ハンドルコピー、エージェントのオンライン表示、ドラッグでの時刻表示に対応したほか、右寄せメッセージの選択モード挙動と読み取り専用プレビューのアクセシビリティも揃えました。
