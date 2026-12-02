---
type: added
area: ui
platforms: [android, ios]
rollout: full
pull_request: 6313
---

## zh-CN
- 几个「生效的那一下」现在会轻震一次：点表情回应（加上或取消）、把任务勾成完成、在 Action Card 上确认或回答并经服务器确认提交成功时。按住说话时，麦克风真正开始收音会震一下，松手停止时再轻震一下；不到 0.5 秒的误触不震。
- 手指离开后才返回的失败会震一下提示，例如消息因权限、额度、频道只读或归档被拒绝发送，表情回应或任务状态没改成功，Action Card 被拒绝，听写因麦克风权限或额度无法开始。网络波动会自动重试，不震；点完当场在按钮旁显示的错误也不震。
- 普通点按、切换页面、滚动、发送消息和前台收到新消息仍然不震。系统里关闭了触感反馈时，以上都不会震。

## en
- A light buzz now marks the moment some actions take effect: adding or removing an emoji reaction, checking a task as done, and confirming or answering an Action Card once the server has accepted it. Push-to-talk dictation buzzes when the microphone actually starts listening under your finger and again when releasing stops it; an accidental press under half a second doesn't.
- A failure that comes back after you've lifted your finger buzzes too: a message refused for permissions, a quota, or a read-only or archived channel, a reaction or task change that didn't go through, a refused Action Card, or dictation that can't start because of microphone permission or quota. Network hiccups are retried without a buzz, and errors shown right by the button straight away stay silent.
- Ordinary taps, navigation, scrolling, sending messages and new messages arriving while you read stay silent. Turning off touch feedback in system settings turns all of this off.

## ja
- いくつかの操作が反映された瞬間に軽い振動が入るようになりました：絵文字リアクションの追加・取り消し、タスクを完了にしたとき、Action Card の確認や回答がサーバーに受け付けられたとき。長押しの音声入力では、マイクが実際に聞き取りを始めたときと、指を離して止めたときに振動します。0.5 秒未満の誤タップでは振動しません。
- 指を離した後に返ってきた失敗も振動で知らせます：権限、上限、読み取り専用またはアーカイブ済みのチャンネルによる送信の拒否、反映されなかったリアクションやタスクの変更、拒否された Action Card、マイク権限や上限で始められない音声入力など。ネットワークの一時的な不調は自動で再試行され振動しません。ボタンのすぐ横にその場で表示されるエラーも振動しません。
- 通常のタップ、画面の移動、スクロール、メッセージの送信、閲覧中の新着メッセージでは引き続き振動しません。システム設定で触覚フィードバックをオフにしている場合は、これらはすべて振動しません。
