---
type: fixed
area: notifications
platforms: [android, ios]
rollout: full
---

## zh-CN

服务器的完整角标快照未读取某个服务器的已读位置时（`readSeq = 0`），应用现在会保留已记录的已读位置，不再将其清零，也不再误报已读位置回退；本地已读后的角标保持不会因此提前解除。

## en

When the server's full badge snapshot did not read a server's read position (`readSeq = 0`), the app now keeps the read position it already has instead of resetting it to 0, no longer reports a false read-position regression, and a badge held after a local read is not released early.

## ja

サーバーの完全なバッジスナップショットがサーバーの既読位置を読み取らなかった場合（`readSeq = 0`）、アプリは既存の既読位置を 0 に戻さず保持し、既読位置の後退を誤って記録しなくなりました。ローカルで既読にした後のバッジ保持も早期に解除されません。
