---
type: fixed
area: notifications
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复在频道或回复串页面内点击系统通知或应用内前台通知横幅无法跳转，以及跨服务器点击通知后停留在旧服务器页面导致发送按钮无响应的问题：
  - 让 `RaftShellNavigationIntake` 直接读取并订阅 `authGateViewModel`、`selectedServerStore`、`homeStore`、`homeActivityStore` 和会话目录的实时 `StateFlow`，不再依赖被覆盖后暂停重组的 `AppShell` 组合快照；跨服务器激活后立即同步启动新服务器 Home、刷新实时连接并在流更新时自动唤醒导航。
  - 将 Activity 与 App 类型通知跳转移入 `RaftShellNavigationIntake` 的实时执行链路，并在跨服务器跳转或打开 Activity 页签时通过 `slockClearToShellRoot` 在 iOS `RaftPageRouter`、Android `RaftCmpActivity` 及共享 `RaftPageStack` 上原子清理旧服务器残留页面（保留活的 `AppShell` 根实例）。
  - 修复 `ThreadPage` 中应用内通知横幅点击忽略 `crossServerSource` 的问题，改为通过窗口级 `SharedWindowNavigationCoordinator` 触发跨服务器切换与跳转；同服务器且命中当前顶层会话的新消息横幅改为原地定位消息而非重复入栈。
