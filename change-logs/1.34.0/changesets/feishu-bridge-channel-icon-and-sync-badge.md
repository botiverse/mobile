---
type: added
area: channels
platforms: [android, ios, desktop]
pull_request: 6353
rollout: flag:feishu_bridge_v0
---

## zh-CN

连接飞书群的频道在侧边栏、频道标题栏、动态、搜索等各处统一显示聊天应用图标（私有频道右下角带锁）。当飞书或 Slack 频道同步暂停、等待或受阻时，标题栏和侧边栏行尾都会显示同步状态标签及说明提示（普通成员看到联系管理员的提示，不会指向无法打开的设置页）；侧边栏空间不足以同时放下完整频道名与标签时，优先保留频道名并将标签收起为警示色点。

## en

Channels connected to a Feishu group now display the chat-app icon across the sidebar, channel header, Activity, search, and pickers (with a corner lock for private channels). When Feishu or Slack sync is paused, waiting, or blocked, both the channel header and the end of the sidebar row show the shared sync status badge with provider-specific guidance (members are told to ask a server owner or admin rather than directed to Settings); when a sidebar row cannot fit both the full channel name and the full badge, the name wins and the badge shrinks to a warning pixel.

## ja

Feishu グループに接続されたチャンネルは、サイドバー・チャンネルヘッダー・アクティビティ・検索などでチャットアプリ用アイコンを表示します（非公開チャンネルには右下に鍵マークが付きます）。Feishu または Slack の同期が一時停止・待機中・停止になった場合は、ヘッダーとサイドバー行末に同期ステータスバッジと理由のツールチップを表示します（一般メンバーには管理者への連絡を案内）。サイドバーの横幅に余裕がない場合はチャンネル名を優先し、バッジは警告ドットに折りたたまれます。
