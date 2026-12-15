---
type: fixed
area: home
platforms: [android, ios, desktop]
rollout: full
pull_request: 6895
---

## zh-CN

修复了打开「已保存」列表时偶尔直接跳到列表中间位置的问题，现在进入后会停在最新保存消息的顶部；在顶部刷新出新保存的消息时会保持在顶部、切换服务器时会回到顶部，同时不影响在同一服务器内已向下滚动时的阅读位置。

## en

Fixed an issue where opening the Saved list could jump to the middle instead of starting at the top. The list now opens at the newest saved message, stays at the top when newer items load while you are at the top, returns to the top when switching servers, and preserves your reading position once you scroll down on the same server.

## ja

「保存済み」一覧を開いたときに先頭ではなく途中の位置から表示されることがある問題を修正しました。開いた直後は最新の保存済みメッセージから表示され、先頭表示中に新しい項目が読み込まれた場合は先頭を保ち、サーバーを切り替えた場合は先頭へ戻ります。同じサーバー内でスクロールした後の閲覧位置はそのまま維持されます。
