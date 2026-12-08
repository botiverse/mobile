---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 对齐安装应用操作卡片确认弹窗的撤回与关闭处理（#wg-mobile-sync:#486）：当弹窗打开期间卡片被 Agent 撤回或被他人关闭时，实时禁用安装按钮并展示已撤回/关闭者提示；若确认安装时服务端返回 409 `CARD_WITHDRAWN` / `CARD_CLOSED`，锁定安装按钮并展示服务端原因，避免重复点击。

## en
- Aligned the Install App action dialog with Web withdrawn/closed card handling (#wg-mobile-sync:#486): realtime `withdrawn` and `closed` card updates now disable Install and display the ended notice in the dialog, and `409 CARD_WITHDRAWN` / `CARD_CLOSED` refusals on confirm block further install attempts while showing the server's message.

## ja
- アプリインストール確認ダイアログの取り下げ・クローズ処理を Web 版に揃えました（#wg-mobile-sync:#486）。ダイアログ表示中にカードが取り下げまたはクローズされた場合はリアルタイムにインストールボタンを無効化して終了メッセージを表示し、確定時に 409 `CARD_WITHDRAWN` / `CARD_CLOSED` が返った場合もボタンを無効化してサーバーの理由を表示します。
