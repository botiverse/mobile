---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 优化大频道切换与长子话题打开时的渲染卡顿：将成员头像、待加载状态、跨服成员解析、智能体模型标签、作者信息、App Bot 标识与智能体在线状态的响应订阅提升至页面层级，每条消息行通过 Compose `derivedStateOf` 零协程读取，并跳过无链接消息的重复预览与日志协程，消除卸载消息卡片时的批量协程取消开销。
- 将移动端底部导航栏三方应用功能开关升级为 `tab_bar_apps_v1`，并在 Android / iOS 打开嵌入式服务器应用页（`/s/<slug>/apps`）时携带 `hostBar=apps` 能力参数，确保仅支持新版导航栏与弹窗布局的客户端显示「添加到导航栏」入口。

## en
- Eliminated per-row coroutine cancellation stalls during channel switches and long thread opens by hoisting member avatar, avatar pending state, joint-actor, model-label, author-facts, App Bot, and agent status store collection once per screen and reading via Compose `derivedStateOf` on every row, while short-circuiting plain-text rows from per-row link-flag/host collectors and diagnostic coroutines.
- Switched the mobile navigation bar third-party Apps feature flag from `tab_bar_apps_v0` to `tab_bar_apps_v1` and added the mobile-only `hostBar=apps` embed capability parameter when opening `/s/<slug>/apps` on Android and iOS (omitted on Desktop Compose) so older clients never surface an unsupported "Add to navigation bar" action.

## ja
- チャンネル切替や長いスレッドを開く際の描画カクつきを改善しました。メンバーアバター、読み込み状態、クロスサーバーアクター解決、エージェントモデル名、投稿者情報、App Bot 判定、エージェント状態の各購読を画面単位に引き上げ、各メッセージ行は Compose `derivedStateOf` によるゼロコルーチン読み取りへ移行するとともに、URL を含まない行の不要なリンク購読・診断コルーチンを削減しました。
- モバイル下部ナビゲーションバーのサードパーティアプリ機能フラグを `tab_bar_apps_v0` から `tab_bar_apps_v1` に切り替え、Android / iOS で埋め込みサーバーアプリ画面（`/s/<slug>/apps`）を開く際に `hostBar=apps` パラメータを付与するようにしました（Desktop Compose では付与されません）。
