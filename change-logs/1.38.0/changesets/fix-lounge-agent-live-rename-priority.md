---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: flag:agent_lounge_v0
---

## zh-CN
- 修复智能体改名后，动态、成员资料页和 Artifacts 列表中的会客厅标题仍显示旧名称的问题：本地已加载该智能体时优先显示最新名称，未加载时回退服务端快照名称，智能体已移除时保持显示「会客厅」。

## en
- Fixed Agent Lounge titles in Activity, Member profiles, and Artifacts staying stale after an agent is renamed by preferring the live loaded agent name over payload snapshots while preserving the bare "Lounge" label when the agent is gone.

## ja
- エージェント名を変更した後も、アクティビティ・メンバープロフィール・Artifacts 一覧のラウンジ名が古いまま残る不具合を修正しました。ローカルに読み込み済みのエージェントがある場合は最新の名前を優先し、未読み込み時はスナップショット名へフォールバック、削除済みエージェントの場合は「ラウンジ」表示を維持します。
