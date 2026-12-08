---
type: added
area: channel-settings
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 频道设置现在使用统一的「IM 桥接」行和连接对话框，支持在 Slack 与飞书之间查看、连接、更换、暂停／恢复和断开频道桥接；仅启用单一 IM 桥接的服务器不显示提供方选择器并沿用对应 IM 文案。
- 连接、更换、暂停／恢复和断开均接入统一频道桥接接口，支持原子更换、过期响应防护、权限变更后直达「设置 › IM 桥接」对应页面确认，以及完整 8 种语言本地化。

## en
- Channel Settings now uses the unified "IM bridge" row and dialog to view, connect, change, pause/resume, and disconnect Slack or Feishu channel bridges, hiding the provider chooser and using single-provider copy when only one IM bridge is enabled on the server.
- All channel bridge actions now run through the unified channel IM bridge endpoints with atomic link replacement, stale-response guards, deep links into Settings › IM bridges (including Feishu permission confirmation), and full 8-locale localization.

## ja
- チャンネル設定で統一された「IM ブリッジ」行とダイアログに対応し、Slack・Feishu のチャンネル連携の確認・接続・変更・一時停止／再開・接続解除を行えるようになりました。サーバーで 1 つの IM のみ有効な場合はプロバイダー選択を省略し、単一プロバイダー向けの文言を表示します。
- すべての操作を統一チャンネル IM ブリッジ API に切り替え、アトミックなリンク置換、古い応答の上書き防止、「設定 › IM ブリッジ」へのディープリンク、および 8 言語ローカライズに対応しました。
