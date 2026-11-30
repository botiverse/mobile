---
type: fixed
area: diagnostics
platforms: [ios]
pull_request: 6238
rollout: full
---

## zh-CN

修复 iOS 未捕获 Kotlin 异常日志（`kuikly_unhandled_exception`）在进程 `abort()` 终止前异步落盘来不及写入或在队列拥塞时被丢弃的问题，将 `RaftDiagnosticsRecordCriticalSynchronouslyWithLimit` 改为真正同步写入并调用 `synchronizeFile` 落盘（带 `USER_INTERACTIVE` QoS 提升、重入防死锁和 2 秒超时保护）。

## en

Fixed an iOS crash-diagnostics race where `kuikly_unhandled_exception` records could be lost before `abort()` terminated the process or dropped under queue backlog: `RaftDiagnosticsRecordCriticalSynchronouslyWithLimit` now flushes and calls `synchronizeFile` synchronously (with `USER_INTERACTIVE` QoS elevation, re-entrancy safety, and a bounded 2-second wait).
