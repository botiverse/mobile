---
type: changed
area: chat
platforms: [android, ios]
rollout: full
---

## zh-CN
- 移除已全量生效的 `mobile_phone_header_action_v0` 开关读取，将手机端会话顶栏「⋯」旁默认主按钮固化为任务（无任务入口时回退为详情），同时精简服务端功能开关批量评估请求。

## en
- Retire the fully rolled-out `mobile_phone_header_action_v0` flag read and make Tasks (falling back to Details when unavailable) the built-in primary button beside `⋯` on phone conversation headers, keeping feature-flag prefetch batches lean.

## ja
- 全面有効化済みの `mobile_phone_header_action_v0` フラグ読み取りを廃止し、モバイル会話ヘッダーの「⋯」横のメインボタンをデフォルトでタスク（非対応時は詳細）に固定しました。機能フラグの一括取得も簡素化されます。
