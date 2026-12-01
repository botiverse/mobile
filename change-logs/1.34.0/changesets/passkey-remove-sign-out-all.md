---
type: changed
area: settings
platforms: [android, ios, desktop]
pull_request: 6274
rollout: full
---

## zh-CN

在“设置 › 账户 › 登录与安全”里删除通行密钥时，默认只让用过这个通行密钥的其他登录退出，不再退出其他所有浏览器；如果设备丢了，可以勾选“同时退出其他所有设备”，让其他所有浏览器和设备都退出登录。电脑和 raft CLI 保持连接。需要服务器更新到支持此功能的版本后生效。

## en

Deleting a passkey in Settings › Account › Login & security now signs out only the other sign-ins that used that passkey, not every other browser. If you lost a device, tick "Also sign out all other devices" to sign out all your other browsers and devices. Computers and the raft CLI stay connected. Takes effect once the server is updated to a version that supports it.

## ja

「設定 › アカウント › ログインとセキュリティ」でパスキーを削除すると、そのパスキーを使ったほかのログインだけがログアウトされるようになりました（ほかのすべてのブラウザーではなく）。デバイスをなくした場合は「ほかのすべてのデバイスからもログアウトする」にチェックを入れると、ほかのすべてのブラウザーとデバイスからログアウトできます。コンピューターと raft CLI の接続は維持されます。サーバーが対応バージョンに更新されると有効になります。
