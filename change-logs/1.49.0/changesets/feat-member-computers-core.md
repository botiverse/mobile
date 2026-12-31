---
type: improved
area: computers
platforms: [android, ios, desktop]
rollout: flag:computer_allowed_users_v0
pull_request: 7302
---

## zh-CN

对齐普通成员添加自有 Computer 的服务端能力与受限 Computer 展示：读取机器列表的添加权限与 `placementEditor`/`canCreateAgents`，在成员列表、资料页与资料预览卡中将不可见 Computer 上的 Agent 显示为「他人的 Computer」（且支持跨服迁移展示），并为成员自有 Computer 的放置名单与 Worker 运行时补充只读视图及不自动接收提示。

## en

Aligned mobile with server-authoritative Computer access and hidden-Computer display (`computer_allowed_users_v0`): reads `canAddComputer`, `placementEditor`, and `canCreateAgents` from the Computers list, shows "Someone else's computer" instead of "No computer assigned" for agents on hidden Computers across Members, profiles, and preview cards (preserving cross-server move eligibility), and supports read-only placement, `not_automatic` notices, and allowed-users Worker runtime copy for member-owned Computers.

## ja

メンバー所有コンピューター向けのサーバー権限および非表示コンピューター表示を同期しました（`computer_allowed_users_v0`）。コンピューター一覧の `canAddComputer`・`placementEditor`・`canCreateAgents` を読み取り、閲覧不可コンピューター上のエージェントを「他のメンバーのコンピューター」と表示（サーバー間移行の判定も維持）、さらにメンバー所有コンピューターの読み取り専用配置リスト・自動受け入れ不可の案内・Worker ランタイム変更権限の文言に対応しました。
