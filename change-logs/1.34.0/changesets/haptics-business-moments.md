---
type: added
area: ui
platforms: [android, ios]
rollout: full
pull_request: 6313
---

## zh-CN
- 几个「生效的那一下」现在会轻震一次：点表情回应加上时（取消不震）、在任务状态菜单里选「已完成」完成任务时、在 Action Card 上确认或回答并经服务器确认提交成功时。语音听写在按下麦克风、麦克风真正开始录音的那一刻震一下（按住说话和点一下连续听写都是），录音结束并被保留时（松开按住、再点一下停止，或达到时长上限自动停止）再震一下；不到 0.5 秒、没有识别出文字而被丢弃的误触，结束时不震。
- 手指离开后才返回的失败会震一下提示，例如消息因权限、额度、频道只读或归档被拒绝发送，表情回应或任务状态没改成功，Action Card 被拒绝，听写因麦克风权限、麦克风不可用或额度无法开始（这时不会先震「开始录音」）。网络波动会自动重试，不震；点完当场在按钮旁显示的错误也不震。
- 普通点按、切换页面、滚动、发送消息和前台收到新消息仍然不震。系统里关闭了触感反馈时，以上都不会震。

## en
- A light buzz now marks the moment some actions take effect: adding an emoji reaction (removing one stays silent), completing a task by choosing Done in its status menu, and confirming or answering an Action Card once the server has accepted it. Voice dictation buzzes when you press the mic and the microphone is actually recording (hold to talk or tap for continuous dictation), and again when the recording stops and is kept (releasing the hold, the tap that stops it, or reaching the time limit); an accidental press under half a second with no text, which is discarded, gets no stop buzz.
- A failure that comes back after you've lifted your finger buzzes too: a message refused for permissions, a quota, or a read-only or archived channel, a reaction or task change that didn't go through, a refused Action Card, or dictation that can't start because of microphone permission, an unavailable microphone, or quota (with no start buzz first). Network hiccups are retried without a buzz, and errors shown right by the button straight away stay silent.
- Ordinary taps, navigation, scrolling, sending messages and new messages arriving while you read stay silent. Turning off touch feedback in system settings turns all of this off.

## ja
- いくつかの操作が反映された瞬間に軽い振動が入るようになりました：絵文字リアクションを追加したとき（取り消しでは振動しません）、タスクのステータスメニューで「完了」を選んでタスクを完了したとき、Action Card の確認や回答がサーバーに受け付けられたとき。音声入力では、マイクを押して実際に録音が始まったとき（長押しでもタップでの連続入力でも）と、録音が終わって保持されたとき（長押しを離す、もう一度タップして停止、または時間上限で停止）に振動します。文字が認識されずに破棄される 0.5 秒未満の誤タップでは、終了時に振動しません。
- 指を離した後に返ってきた失敗も振動で知らせます：権限、上限、読み取り専用またはアーカイブ済みのチャンネルによる送信の拒否、反映されなかったリアクションやタスクの変更、拒否された Action Card、マイク権限、マイクが使えない、または上限で始められない音声入力（このとき開始の振動はありません）など。ネットワークの一時的な不調は自動で再試行され振動しません。ボタンのすぐ横にその場で表示されるエラーも振動しません。
- 通常のタップ、画面の移動、スクロール、メッセージの送信、閲覧中の新着メッセージでは引き続き振動しません。システム設定で触覚フィードバックをオフにしている場合は、これらはすべて振動しません。
