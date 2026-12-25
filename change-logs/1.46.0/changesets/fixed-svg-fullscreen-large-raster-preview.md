---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 7203
rollout: full
---

## zh-CN

在消息中全屏打开 SVG 图片时，现会优先展示服务端高分辨率光栅预览图并在链接过期时自动刷新，翻页后也不会串显其他图片的延迟刷新结果。

## en

Opening an SVG image full-screen from a message now upgrades to the server's high-resolution raster preview, refreshes expired URLs automatically, and ignores late refreshes after paging away.

## ja

メッセージからSVG画像を全画面で開いた際にサーバーの高解像度ラスタープレビューを優先表示し、期限切れURLを自動更新するとともに、ページ移動後の遅延更新を無視するよう修正しました。
