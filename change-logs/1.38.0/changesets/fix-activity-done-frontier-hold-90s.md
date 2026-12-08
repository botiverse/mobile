---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复连续快速标记动态为「已完成」时，已完成的无已读水位会话（例如无回复话题）在服务端同步延迟超过 10 秒后短暂回弹的问题，将精确水位保留上限对齐为 90 秒（有新消息或实时消息仍立即恢复显示）。

## en
- Fixed no-marker Activity items (such as threads with no replies) briefly reappearing when bulk-marked Done under read-model lag past 10 seconds by aligning the exact-frontier hold cap to 90 seconds (new messages and live updates still surface immediately).
