---
type: fixed
area: thread
platforms: [android, ios, desktop]
rollout: full
pull_request: 7303
---

## zh-CN

修复了在打开链接卡片表单期间若对应按钮消失、被禁用或不再可用时，确认提交错误提示「信息已过期」的问题，现在会明确提示「未执行」并清理已填写内容。

## en

Fixed link card forms showing a stale-card error when the button was removed, disabled, or became unavailable while the dialog was open; confirming now reports that the action was not carried out and clears form inputs.

## ja

リンクカードのフォームを開いている間にボタンが削除・無効化・利用不可になった場合、確認時に「情報が古い」と表示されていた問題を修正し、操作が実行されなかった旨を案内して入力内容をクリアするようにしました。
