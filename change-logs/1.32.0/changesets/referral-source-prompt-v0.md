---
type: added
area: ui
platforms: [android, ios, desktop]
rollout: flag
pull_request: 6101
---

## zh-CN
- 新增 `referral_source_prompt_v0` 开关门控的「你是怎么了解到 Raft 的？」非模态浮动问询卡片（仅在开关开启且新账号 30 天内未回答/未跳过时懒加载 `/api/auth/me` 并展示，不遮挡聊天操作；支持选择来源/其他说明提交、跳过与本次暂不提醒）。

## en
- Added the `referral_source_prompt_v0` flag-gated non-modal "How did you hear about Raft?" floating prompt for new accounts within 30 days of profile setup (lazily reads `/api/auth/me` only when enabled, supports Submit with optional Other details, Skip, and session-only Not now).

## ja
- `referral_source_prompt_v0` フラグで制御される非モーダルの「Raft を知ったきっかけは？」フローティングカードを追加しました（フラグ有効時のみ `/api/auth/me` を遅延取得し、登録後 30 日以内の未回答アカウントに表示。送信・スキップ・今回はしないに対応）。
