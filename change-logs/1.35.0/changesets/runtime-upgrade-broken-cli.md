---
type: fixed
area: computers
platforms: [android, ios, desktop]
rollout: flag:runtime_upgrade_button
---

## zh-CN
- 对齐运行时升级后的 CLI 损坏检测与重装引导：升级请求现携带 `brokenOutcome: true` 并将中继等待上限同步至 13 分钟。当升级失败或超时导致运行时 CLI 无法继续运行时，Computer 页运行时卡片、已检测运行时列表（即使重新扫描移除了损坏运行时的芯片）与 Agent 表单模型字段均会保留不可重试的重装引导，并在重新安装或恢复运行后自动清除；当重新扫描取消该运行时的升级提供状态时，已结算的升级结果仍保留展示且不再提供可点击的升级或重试入口。配合服务端对 `machine:runtime-upgrade-broken-check` 能力的校验，未具备损坏检测能力的旧版 Computer 不再展示升级入口。

## en
- Added broken-CLI detection opt-in and reinstall guidance for runtime upgrades: upgrade requests now send `brokenOutcome: true` with a 13-minute relay budget. When a failed or timed-out upgrade leaves a runtime CLI unrunnable (`kind: "broken"`), Computer runtime cards, the Computer page's detected runtimes section (persisting even after rescan removes the broken runtime chip), and the Agent form model-field upgrade hint all keep non-retryable reinstall guidance visible until the runtime is reinstalled or recovers. When a post-upgrade rescan removes a runtime from `upgradableRuntimes`, settled upgrade outcomes remain visible without clickable Upgrade or Retry links. Paired with server-side `machine:runtime-upgrade-broken-check` capability gating, older Computers without broken-CLI detection no longer show the Upgrade action.

## ja
- ランタイムアップグレード後の CLI 破損検出と再インストール案内にWeb版と同等で対応しました。アップグレード要求に `brokenOutcome: true` を付与し、リレー待機上限を 13 分に合わせました。アップグレードの失敗やタイムアウトで CLI が実行不能になった場合（`kind: "broken"`）、コンピューターページのランタイムカード、検出済みランタイム欄（再スキャンで破損チップが消えた後も保持）、エージェントフォームのモデル欄アップグレード案内で再試行不可の再インストール案内を表示し続け、再インストールまたは復旧後に自動でクリアされます。また、再スキャンで `upgradableRuntimes` から外れた後も確定済みの結果を表示しつつアップグレード／再試行ボタンを非表示にし、サーバー側の `machine:runtime-upgrade-broken-check` 機能ゲートにより未対応の古いコンピューターではアップグレードを表示しません。
