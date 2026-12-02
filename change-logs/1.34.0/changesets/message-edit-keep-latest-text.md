---
type: fixed
area: messages
platforms: [android, ios, desktop]
pull_request: PENDING
rollout: flag:message_edit_delete_v0
---

## zh-CN
- 编辑消息时，如果保存还没返回你又接着改了文字，而这次保存被拒绝（例如你已不能在这里发言、已过编辑时限，或消息在别的设备上被删除），放回输入框和「复制改好的文字」用的都是你最后改好的文字，不再是先前提交的那一版。

## en
- When you keep typing while an edit is saving and that save is then refused (you can no longer post here, the edit window has passed, or the message was deleted on another device), the text put back in the message box and the one "Copy edited text" copies are now your latest text, not the version you submitted earlier.

## ja
- 編集の保存中に文章を書き足し、その保存が拒否された場合（ここで投稿できなくなった、編集期限を過ぎた、別のデバイスでメッセージが削除されたなど）、入力欄に戻る文章と「編集した文章をコピー」でコピーされる文章が、先に送信した版ではなく最新の文章になりました。
