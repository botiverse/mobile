---
type: fixed
area: notifications
platforms: [android]
rollout: full
---

## zh-CN
- 修复在华为等系统折叠展示的分组汇总通知上点击后未跳转目标会话、反而重启应用并退回首页的问题：单会话汇总通知直接跳入对应对话，多会话汇总通知保活切换至对应服务器的动态页。

## en
- Fixed tapping a collapsed Android server notification summary (common on Huawei/EMUI) tearing down the live app shell and resetting to Home instead of opening the target: single-conversation summaries now open that conversation directly, and multi-conversation summaries preserve the live shell and open that server's Activity tab.

## ja
- Huawei 端末などで折りたたまれたサーバー別グループ通知をタップした際にアプリ画面が再作成されてホームへ戻ってしまう不具合を修正しました。1 件の会話のみのまとめ通知は該当会話へ直接遷移し、複数会話のまとめ通知は画面を維持したまま該当サーバーのアクティビティタブを開きます。
