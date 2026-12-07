---
type: fixed
area: messaging
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复操作卡片表单与确认弹窗无法打开的回归问题（如多题提问卡片点「Answer Question」无反应）：改为从 `timelineSlice` 读取消息与原消息来激活弹窗状态监听，并同步修正 `handledBy` 跳转、子线程引用头像与辅助面板原消息正文读取。

## en
- Fixed a regression where sheet- and dialog-backed Action Cards (including tapping "Answer Question" on multi-question `question:ask` cards, confirmation sheets, app install dialogs, and step-up prompts) did not open: `ThreadRouteActionCards` now inspects the authoritative `timelineSlice` rather than the stripped `renderedThread` payload, alongside matching fixes for `handledBy` navigation, reply-thread origin quote avatars, and assistant parent-message text.

## ja
- フォームや確認シートを開くアクションカード（「Answer Question」ボタン、確認ダイアログ、アプリインストール確認、二段階認証ダイアログ等）をタップしても反応しない不具合を修正しました。`ThreadRouteActionCards` が空の `renderedThread` ではなく `timelineSlice` からメッセージを参照するようにし、`handledBy` 遷移や返信スレッド元メッセージ参照もあわせて修正しました。
