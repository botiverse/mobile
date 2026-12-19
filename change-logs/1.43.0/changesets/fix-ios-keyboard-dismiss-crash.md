---
type: fixed
area: thread
platforms: [ios]
pull_request: 7047
rollout: full
---

## zh-CN

修复了 iOS 上在键盘仍打开时关闭带输入框的页面（例如离开线程页）后，应用切到后台可能闪退的问题。

## en

Fixed a crash on iOS when the app went to the background after a screen was closed while its message box still had the keyboard open (for example, leaving a thread while typing).

## ja

iOS で、キーボードを開いたまま入力欄のある画面を閉じたあと（入力中にスレッドを離れたときなど）、アプリをバックグラウンドに移すとクラッシュすることがある問題を修正しました。
