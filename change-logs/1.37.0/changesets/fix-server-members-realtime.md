---
type: fixed
area: members
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

- 修复成员列表实时同步：AppShell 成员页现实时订阅 `SharedServerMembersStore`，成员增删、资料更新、新建 Agent（`agent:created`）与重连刷新均即时生效，不再因 Agent 在线状态心跳误拦静默同步，并在静默刷新时同步刷新电脑列表。

## en

- Fixed realtime synchronization on Server Members: AppShell's Members screen now observes `SharedServerMembersStore` live so member joins/removals, profile updates, newly created agents (`agent:created`), reconnect refetches, and silent pulls update immediately; presence heartbeats no longer suppress silent pull, and silent pull also refreshes the computer picker list.

## ja

- メンバー一覧のリアルタイム同期を修正しました：AppShell のメンバー画面が `SharedServerMembersStore` をライブ購読するようになり、メンバーの追加・削除、プロフィール更新、新規 Agent 作成（`agent:created`）、再接続リフレッシュ、サイレントプルが即座に反映され、プレゼンス更新によるサイレントプルの誤抑止も解消しました。
