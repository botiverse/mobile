---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复切到后台时正在进行的登录令牌刷新被中断后，返回前台的首批请求（包括前台同步）直接失败而不发出的问题：后台中被中断的刷新会被放弃且不再被缓存，返回前台时被中断的刷新会立即重新发起一次；切到后台之前的刷新失败也不再用于返回前台后的请求。

## en
- Fixed the first requests after returning to the app (the foreground sync among them) failing without being sent when a sign-in token refresh was cut off by the app going to the background: a refresh interrupted in the background is dropped and not remembered, one interrupted by the return is re-issued at once, and a refresh failure from before the app left is no longer used to answer requests after it comes back.
