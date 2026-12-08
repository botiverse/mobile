---
type: internal
area: telemetry
platforms: [android]
rollout: full
---

## zh-CN
- 在 `mobile.frames.nav_transition` 页面切换帧率埋点中补充 `from_surface`、`to_surface`（仅白名单会话类型：`channel`、`dm`、`reply_thread`、`task_conversation`）与 `ime_open_at_navigate` 字段，便于按会话类型与导航时键盘状态拆分分析过渡卡顿。

## en
- Added `from_surface`, `to_surface` (allowlisted conversation surfaces: `channel`, `dm`, `reply_thread`, `task_conversation`), and `ime_open_at_navigate` attributes to `mobile.frames.nav_transition` spans so transition frame metrics can be sliced by conversation surface and keyboard state at navigation.

## ja
- `mobile.frames.nav_transition` の画面遷移フレーム計測に `from_surface`、`to_surface`（許可リスト済みの会話種別：`channel`、`dm`、`reply_thread`、`task_conversation`）および `ime_open_at_navigate` 属性を追加し、会話種別と遷移時のキーボード開閉状態ごとにフレーム遅延を分析できるようにしました。
