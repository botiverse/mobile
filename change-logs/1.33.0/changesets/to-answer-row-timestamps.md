---
type: fixed
area: activity
platforms: [android, ios, desktop]
pull_request: 6227
rollout: flag:to_answer_list
---

## zh-CN

修复动态页「待回答」列表中每行右侧时间未显示的问题：列表行现会正确读取实时时钟上下文（与普通动态行一致），按天展示当天相对时间与往日钟点。

## en

Fixed missing row timestamps in Activity's "To answer" list by resolving the live time context per row (matching normal Activity rows), showing relative times for today and clock times for earlier days.
