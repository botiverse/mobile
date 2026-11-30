---
type: changed
area: chat
platforms: [android, ios, desktop]
pull_request: 6178
rollout: full
---

## zh-CN

优化应用安装卡片与确认弹窗体验：Marketplace 应用安装卡片现按服务端 spec 渲染，点击安装后直接拉取并校验该应用在 Marketplace 上的实时记录（名称、权限与提示词文本修订）再确认安装；同时统一了各类破坏性操作确认弹窗的问号标题格式，并移除了应用授权卡片中多余的 `@` 前缀。

## en

Improved marketplace app install cards and confirmation dialogs: marketplace app install cards now render from their server spec and load the app's live Marketplace record (name, permissions, and prompt-text revision) to verify consent before installing; confirmation dialog titles now consistently use question marks, and stray `@` prefixes were removed from app approval and install card copy.

## ja

マーケットプレイスアプリのインストールカードと確認ダイアログを改善しました。インストールカードはサーバーの仕様に沿って描画され、インストール確認時にマーケットプレイスの最新レコード（名前・権限・プロンプトテキストのリビジョン）を読み込んで検証します。あわせて確認ダイアログのタイトルに疑問符を統一し、アプリ承認・インストールカードの不要な `@` 接頭辞を取り除きました。
