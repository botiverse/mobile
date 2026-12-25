---
type: fixed
area: chat
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

修复了大文件分块上传过程中恰逢登录凭证自动刷新时，上传意外报 `auth_authority_changed` 中断的问题。

## en

Fixed large chunked attachment uploads aborting mid-transfer when the session refreshes its access token automatically.

## ja

大容量ファイルの分割アップロード中にアクセストークンが自動更新されると、アップロードが途中で中断される不具合を修正しました。
