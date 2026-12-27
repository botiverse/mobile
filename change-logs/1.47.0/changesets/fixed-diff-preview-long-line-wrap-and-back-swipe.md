---
type: fixed
area: files
platforms: [android, ios, desktop]
pull_request: 7249
rollout: full
---

## zh-CN

修复预览含超长单行的 diff 或 patch 文件时，行尾内容落到屏幕右侧且横向滑动与右滑返回容易冲突的问题。

## en

Fixed diff and patch file previews so ultra-long lines wrap within the screen width to keep line endings visible, and horizontal scrolling cooperates with swipe-back navigation.

## ja

非常に長い1行を含む diff・patch ファイルのプレビューで、行末が画面外にはみ出さず画面幅に折り返して表示され、横スクロールとスワイプ戻り操作が競合しないように修正しました。
