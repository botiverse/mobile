---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复返回前台后的首次同步若因网络无响应（超时）失败，要等 30–60 秒才重试、期间一直显示旧数据的问题：返回前台 15 秒内开始的同步若没有收到任何响应，会在 2–5 秒后用新的连接重试一次；服务器错误以及与返回前台无关的失败仍按原来的 30–60 秒重试。

## en
- Fixed the first sync after returning to the app waiting 30–60 s to retry, showing stale data meanwhile, when it got no answer (a timeout): a sync that starts within 15 s of returning to the app and gets no answer now retries once after 2–5 s on a fresh connection. Server errors, and failures unrelated to a return, still retry after 30–60 s.
