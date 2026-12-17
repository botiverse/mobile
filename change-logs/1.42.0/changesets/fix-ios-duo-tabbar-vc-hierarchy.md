---
type: fix
area: navigation
platforms: [ios]
rollout: full
---

## zh-CN

修复 iPhone Duo 竖向栏模式下冷启动崩溃的问题：系统标签栏现由外层导航宿主容器作为合法子视图控制器托管，避免直接跨容器挂载视图触发 UIKit 视图控制器层级不一致异常。

## en

Fixed a cold-launch crash on iPhone Duo vertical-bar layouts by hosting the persistent system tab bar as a proper child view controller of a navigation host container instead of reparenting its overlay view directly onto `UINavigationController.view`.
