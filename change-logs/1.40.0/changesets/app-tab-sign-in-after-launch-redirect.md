---
type: fixed
area: apps
platforms: [android]
pull_request: 6739
rollout: full
---

## zh-CN

修复了 Android 上部分应用标签页（如 Notes）打开时一直空白的问题：应用首次加载时跳转到自己的「使用 Raft 登录」后，登录请求会被误判为来自其他网站而被拒绝。现在会正常弹出 Raft 登录确认。

## en

Fixed some App tabs (such as Notes) staying blank on Android: when an App's first load redirected to its own "Log in with Raft", the request was mistaken for one from another site and dropped. The Raft sign-in sheet now opens as expected.
