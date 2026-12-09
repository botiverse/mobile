---
type: fixed
area: messages
platforms: [android, ios, desktop]
rollout: full
pull_request: 6669
---

## zh-CN
- 修复消息中视频、音频附件的「下载」按钮点击后没有任何反馈的问题：点击后按钮立即变为下载进度（已知大小时显示进度环，否则显示加载动画），下载期间再次点击不会重复下载；保存完成后按钮变为对勾并提示已保存，失败时按钮变为「重试」。滑出屏幕再滑回来，状态保持不变。

## en
- Fixed the Download button on video and audio attachments in messages giving no feedback when tapped: it now turns into the download's progress at once (a ring when the size is known, a spinner otherwise), and further taps while it runs start nothing. When the file is saved the button shows a check alongside the saved notice; after a failure it becomes Try again. The state stays when the message scrolls off screen and back.

## ja
- メッセージ内の動画・音声添付ファイルの「ダウンロード」ボタンをタップしても反応がなかった問題を修正しました。タップするとすぐにダウンロードの進行状況（サイズがわかる場合は進捗リング、わからない場合はスピナー）に変わり、ダウンロード中の再タップで重複ダウンロードは開始されません。保存が完了するとチェックマークと保存完了の通知が表示され、失敗した場合は「再試行」に変わります。メッセージを画面外へスクロールして戻っても状態は保持されます。
