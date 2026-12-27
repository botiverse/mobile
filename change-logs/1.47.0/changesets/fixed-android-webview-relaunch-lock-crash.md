---
type: fixed
area: general
platforms: [android]
pull_request: 7246
rollout: full
---

## zh-CN

修复在关闭应用后立刻重新打开时，可能因前一次退出尚未结束而闪退的问题，并增强内置网页打开失败时的自动重试与可恢复提示。

## en

Fixed a crash that could happen when reopening the app immediately after closing it, and added automatic retry with a recoverable error state when opening built-in web pages fails.

## ja

アプリを閉じた直後にすぐ開き直した際にクラッシュすることがある問題を修正し、アプリ内 Web ページを開く際の自動再試行と再読み込み可能なエラー表示を追加しました。
