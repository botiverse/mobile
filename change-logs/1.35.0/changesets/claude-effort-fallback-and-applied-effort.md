---
type: improved
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- Agent 详情页、个人资料预览卡和成员列表现会实时展示会话实际应用的推理强度（`appliedReasoningEffort`），并同步响应 `agent:activity`、`agent:activity_state` 及 REST 接口中的更新（离线时自动清除）。当会话实际应用的推理强度低于已配置档位时，Agent 详情页的「推理强度」行会在实际档位下方以弱化提示展示原始配置（例如「配置为 高，当前会话已降档」）。

## en
- Agent profiles, profile preview cards, and the Members list now surface the session's live `appliedReasoningEffort` from REST reads and realtime `agent:activity` / `agent:activity_state` updates (clearing on offline). When the live session runs at a strictly lower reasoning effort than configured, the Agent profile Reasoning row displays the applied level with a muted fallback hint underneath ("Configured as High; lowered for this session").

## ja
- エージェントのプロフィール、プロフィールプレビューカード、メンバー一覧で、REST レスポンスおよびリアルタイムの `agent:activity` / `agent:activity_state` 更新からセッションが実際に適用している推論の強度（`appliedReasoningEffort`）を表示するようになりました（オフライン時は自動的にクリアされます）。設定値より低い推論の強度でセッションが実行されている場合、エージェントプロフィールの「推論の強度」行では適用中のレベルの下に元の設定を示す補足ヒントを表示します。
