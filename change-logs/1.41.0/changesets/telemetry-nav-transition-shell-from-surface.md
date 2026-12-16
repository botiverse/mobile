---
type: internal
area: telemetry
platforms: [android, ios]
rollout: full
---

## zh-CN
- 在 `mobile.frames.nav_transition` 页面切换帧率埋点中扩展 `from_surface` / `to_surface` 白名单以涵盖应用外壳来源页签（`home`、`activity`、`tasks`、`search`、`saved`、`drafts`、`artifacts`、`members`、`computers`、`apps`、`app_tab`、`assistant`、`more`、`settings`），并在 Android Navigation 3 栈与 iOS 导航转场埋点同步透传当前外壳页签与会话类型，便于按具体入口拆解从主界面进入会话的慢帧。

## en
- Expanded the `mobile.frames.nav_transition` `from_surface` / `to_surface` allowlist to cover app-shell tabs and destinations (`home`, `activity`, `tasks`, `search`, `saved`, `drafts`, `artifacts`, `members`, `computers`, `apps`, `app_tab`, `assistant`, `more`, `settings`) and wired live shell-tab and conversation surfaces across Android Navigation 3 and iOS `UIViewController` transitions so `app_shell -> conversation` slow frames can be broken down by entry tab.

## ja
- `mobile.frames.nav_transition` の画面遷移フレーム計測で `from_surface` / `to_surface` の許可リストを拡張し、アプリシェルのタブおよび遷移先（`home`、`activity`、`tasks`、`search`、`saved`、`drafts`、`artifacts`、`members`、`computers`、`apps`、`app_tab`、`assistant`、`more`、`settings`）に対応しました。Android Navigation 3 スタックと iOS のナビゲーション遷移の双方から現在のシェルタブと会話種別を伝播し、メイン画面から会話を開く際の遅延フレームを入口タブごとに分析できるようにしました。
