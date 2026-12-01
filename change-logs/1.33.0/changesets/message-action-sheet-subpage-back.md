---
type: fixed
area: thread
platforms: [android, desktop]
pull_request: 6206
rollout: full
---

## zh-CN
修复消息长按操作抽屉进入「添加回应」或「选择文本」二级页（或行内删除确认）后，按系统返回键/返回手势会直接关掉整个抽屉的问题：首次返回退回到操作菜单，再次返回再关闭抽屉。

## en
Fix system Back / Escape in the message action sheet sub-pages ("Add reaction", "Select text", and inline delete confirmation) dismissing the entire sheet instead of returning to the action menu first.

## ja
メッセージ操作シートのサブページ（「リアクションを追加」「テキストを選択」やインライン削除確認）でシステム戻る操作を行うとシート全体が閉じてしまう不具合を修正し、1 回目で操作メニューへ戻り、2 回目でシートを閉じるようにしました。
