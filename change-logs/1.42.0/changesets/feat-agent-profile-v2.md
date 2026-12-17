---
type: added
area: agents
platforms: [android, ios, desktop]
rollout: flag
---

## zh-CN

新增分组式 Agent 资料页 v2（由服务端特性开关 `agent_profile_v2` 控制，默认关闭，支持在诊断设置中按服务端覆盖开关）：开启后，资料页按「运行位置 / 所在 / 关于 / 操作」分组呈现，支持顶部吸顶身份栏、头像与名称下方内联折叠/编辑描述、状态与近期动态卡片（点击进入动态子页）、原地展开的「电脑」与「运行时和模型」面板（双列参数、打开电脑链接、内嵌迁移入口与账号用量窗口）、行内角色选择器、7 天 Token 用量摘要以及复用现有子页面的推入导航。

## en

Added the grouped Agent Profile v2 behind the default-OFF server flag `agent_profile_v2` (with per-server Diagnostics ForceOn/ForceOff override): renders a sticky header that reveals agent identity once the head block scrolls out of view, inline 4-line foldable description with edit support, Now card with Activity push navigation, in-place expanding Computer and Runtime & model panels (two-column facts, Open Computer link, inset Move action, and Account usage windows), Works in rows with live counts and 7-day token usage summary, in-row Role selector, Actions group, and pinned Message/Call footer.

## ja

デフォルトオフのサーバーフラグ `agent_profile_v2`（診断設定でサーバーごとの強制オン／オフに対応）の背後に、グループ化されたエージェントプロフィール v2 を追加しました。ヘッドブロックがスクロールアウトするとエージェント名を表示するスティッキーヘッダー、インライン説明文（4 行折りたたみ・編集対応）、アクティビティへ遷移する Now カード、その場で展開するコンピューター／ランタイム＆モデルパネル（2 列ファクト、コンピューターを開くリンク、インセット移行ボタン、アカウント使用量ウィンドウ）、各種件数と 7 日間トークン使用量サマリー、行内ロール選択、操作グループおよび下部固定のメッセージ／通話フッターを備えています。
