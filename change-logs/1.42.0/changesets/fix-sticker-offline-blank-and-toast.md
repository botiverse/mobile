---
version: 1.42.0
kind: fix
rollout: full
pull_request: 6952
---

## en

- Sent stickers now seed the local image cache directly from their encoded bytes so they stay visible even if the network drops immediately after sending or retrying, failed inline image/sticker loads automatically retry on reconnect instead of staying blank until the chat is reopened, and failed sticker sends no longer cover the inline Remove button with a redundant Error toast.

## zh-CN

- 发送贴纸时会直接将本地已编码字节写入本地图片缓存，发送或重试成功后即使立刻断网也不会变为空白；断网期间加载失败的消息内联图片与贴纸会在网络恢复后自动重试，无需重进聊天；贴纸发送失败时不再用通用 `Error` 提示遮挡行内 `Remove` 按钮。

## zh-TW

- 傳送貼圖時會直接將本機已編碼位元組寫入本機圖片快取，傳送或重試成功後即使立刻斷網也不會變為空白；斷網期間載入失敗的訊息內嵌圖片與貼圖會在網路恢復後自動重試，無需重進聊天；貼圖傳送失敗時不再以通用 `Error` 提示遮擋行內 `Remove` 按鈕。
