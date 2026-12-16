---
type: fixed
area: thread
platforms: [android, ios, desktop]
pull_request: 6963
rollout: full
---

## zh-CN

在频道内向上或向下浏览本地缓存的历史消息时，内联回复预览现在与冷启动、频道内跳转共用同一套补齐逻辑；如果某条历史消息本地尚未缓存回复预览或预览落后，联网时会自动在后台补拉显示。

## en

Scrolling up or down through cached channel history now uses the same inline reply preview hydration as cold open and mid-channel jumps, automatically backfilling missing or outdated previews in the background when online.

## ja

チャンネル内でローカルに保存された過去のメッセージを上下にスクロールした際にも、起動時やメッセージジャンプ時と同じ仕組みでインラインの返信プレビューを復元し、不足または古いプレビューはオンライン時にバックグラウンドで補完します。
