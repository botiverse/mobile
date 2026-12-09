---
type: improved
area: thread
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 当动态预览截断消息的完整正文加载失败时，自动执行最多 2 次短退避静默重试，并在返回前台、网络恢复或实时重连时自动重新拉取；重试仍失败时在「无法加载完整消息」旁提供「重试」按钮支持手动重新加载。

## en
- Added bounded silent automatic retries (plus automatic recovery on foreground return, network restoration, and realtime reconnect) when a truncated Activity preview fails to hydrate its full message body, along with an inline Retry action next to "Couldn't load the full message".
