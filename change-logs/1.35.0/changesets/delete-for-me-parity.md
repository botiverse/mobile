---
type: added
area: thread
platforms: [android, ios, desktop]
pull_request: 6386
rollout: flag:message_edit_delete_v0
---

## zh-CN
- 支持「只对我删除」消息与新版删除确认体验：在 2 分钟可撤回窗口内删除自己发的消息时，可在「对所有人删除」（默认）与「只对我删除」之间选择，窗口到期时自动切换为「只对我删除」；删除他人的消息或已过 2 分钟窗口的自己消息时，可直接选择只从自己这边删除。
- 确认删除后先在本地生效并展示 5 秒「撤销」轻提示（连续删除会合并为同一条提示并支持一并撤销），窗口结束、切后台、离开页面或退出登录时再提交服务端请求；有回复的消息列根消息被只对自己删除后，会显示单行占位提示「你删除了这条消息（只对你）」（不含撤销按钮）并保留回复入口，同时在 Activity 列表预览与任务来源行中同步展示该占位提示。
- 移除编辑和删除消息后冗余的「有 N 个 agent 可能看过」回执提示。

## en
- Added "Delete for me" and the updated delete confirmation flow: deleting your own message within the 2-minute window lets you choose between "Delete for everyone" (default) and "Delete for me" (automatically switching to "Delete for me" if the window expires while the dialog is open); deleting someone else's message or your own message past 2 minutes offers "Delete for me" directly.
- Confirmed deletes apply locally with a 5-second Undo toast before submitting (coalescing consecutive deletes into one Undo batch, respecting the 2-minute hard deadline, and flushing immediately on app background, screen leave, or sign-out). Hidden thread roots with replies render a muted single-line placeholder ("You deleted this message (only for you)") with no Undo button while keeping replies openable, with matching placeholders in Activity previews and task source rows.
- Removed the verbose "N agents may have seen it" post-edit and post-delete receipt toasts.

## ja
- 「自分だけ削除」と新しい削除確認ダイアログを追加しました。送信から 2 分以内の自分のメッセージを削除する場合は「全員に対して削除」（既定）と「自分だけ削除」から選べ、ダイアログ表示中に 2 分を経過すると自動で「自分だけ削除」に切り替わります。他の人のメッセージや 2 分を過ぎた自分のメッセージでは「自分だけ削除」を直接選べます。
- 削除を確定するとローカルに即時反映し、送信前に 5 秒間の「元に戻す」トーストを表示します（連続削除は 1 つのトーストにまとめられ、バックグラウンド移行・画面離脱・サインアウト時には即時送信されます）。返信があるスレッドの親メッセージを自分だけ削除した場合は、元に戻すボタンのない 1 行プレースホルダー「このメッセージを削除しました（自分だけ）」を表示しつつ返信を開ける状態を維持し、アクティビティ一覧のプレビューやタスクの元メッセージ行にも反映します。
- メッセージの編集・削除後に表示されていた冗長なエージェント閲覧数トーストを削除しました。
