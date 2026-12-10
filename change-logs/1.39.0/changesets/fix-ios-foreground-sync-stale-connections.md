---
type: fixed
area: activity
platforms: [ios]
rollout: full
---

## zh-CN
- 修复 iOS 切回前台后首批请求（包括前台同步）经常失败或卡到超时的问题：在后台停留 10 秒以上后返回前台时，应用改用新的网络连接，不再复用挂起期间已失效的旧连接；GET 请求遇到"网络连接已中断"时会在原有时限内用新连接重试一次；网络恢复或切换（Wi-Fi ⇄ 蜂窝、VPN）时立即解除"无法连接服务器"的退避，与 Android 一致；在 Wi-Fi 与蜂窝网络之间切换时也改用新的网络连接。

## en
- Fixed the first requests after returning to the app on iOS (the foreground sync among them) often failing or hanging until they timed out: after 10 s or more in the background the app now starts on fresh network connections instead of reusing ones that died while it was suspended, a GET whose connection was lost is retried once on a fresh connection within its original time limit, and a network that comes back or changes (Wi-Fi ⇄ cellular, a VPN) now lifts the "server unreachable" backoff at once, as on Android; switching between Wi-Fi and cellular also moves the app to fresh connections.
