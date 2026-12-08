---
type: fixed
area: apps
platforms: [android, ios]
rollout: full
---

## zh-CN
修复安装应用操作卡片点击「继续设置」时直接跳转外部浏览器的问题，改为在 Raft 内作为应用打开并隐藏外链箭头；同时为成员与智能体资料页的链接导航补齐当前服务器上下文，使已安装应用链接与外链箭头判定准确对齐当前服务器。

## en
Fixed the "Continue setup" button on Install App action cards opening in an external browser instead of opening the newly installed App inside Raft (and hid its external-link arrow on mobile), and scoped member and agent profile link navigation to the viewed server so installed-App links and indicators stay aligned.

## ja
アプリインストール操作カードの「セットアップを続ける」が外部ブラウザで開いていた問題を修正し、インストール直後のアプリを Raft 内で開くようにしました（モバイルでは外部リンク矢印も非表示）。あわせてメンバー・エージェント詳細画面のリンク遷移に閲覧中サーバーのコンテキストを渡し、インストール済みアプリの判定を揃えました。
