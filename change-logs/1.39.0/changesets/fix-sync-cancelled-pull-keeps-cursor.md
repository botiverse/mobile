---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复增量同步把「请求在客户端被取消」（例如同步途中又切到后台）、「网络可达性闸门未发出请求」或「请求前的登录令牌刷新未得到响应而未发出」误记为服务器失败的问题：这类结果不再计入同步游标的连续失败次数，连续两次也不会丢弃游标并触发整页重新加载。
- `activity:foreground_sync_updated` 诊断埋点将这几类结果分别记为 `cancelled`、`gate_blocked` 与 `auth_refresh_failed`（此前都记为 `http_0`），并新增 `transport_kind`、`reused_connection`、`backgrounded_during` 与 `not_sent_reason`（请求未发出的原因）字段；iOS 的 `mobile.http.client` 现在把 NSURLError -1005 归为 `reset`、-1009 归为 `offline`。

## en
- Fixed incremental sync treating a request the client cancelled (the app left the foreground mid-sync), one the network reachability gate never sent, or one never sent because the sign-in token refresh ahead of it got no reply, as a server failure: these no longer count against the sync cursor, so two in a row no longer drop it and force a full reload.
- The `activity:foreground_sync_updated` diagnostics event now reports them as `cancelled`, `gate_blocked` and `auth_refresh_failed` (all were `http_0`) and adds `transport_kind`, `reused_connection`, `backgrounded_during` and `not_sent_reason` (why the request never left the device); on iOS, `mobile.http.client` now classifies NSURLError -1005 as `reset` and -1009 as `offline`.
