---
type: changed
area: ui
platforms: [android, ios]
pull_request: 6266
rollout: flag:mobile_realtime_pull_refresh_off_v0
---

## zh-CN
- 已经能实时更新的页面不再支持下拉刷新：主页频道/私信列表、动态（各筛选）、动态「待回答」、任务（底部标签和频道里的任务标签页）、服务器成员、频道成员、Agent 动态概览、Worker 列表、Worker 时间线、计算机列表和计算机详情。这些页面会自己保持最新，列表照常滚动，不再出现下拉转圈。没有实时更新的页面（已保存、反馈列表、反馈工单详情、频道文件）仍可下拉刷新。

## en
- Pages that already update in real time no longer pull to refresh: the Home channel and DM list, Activity (every filter), Activity's To answer, Tasks (the tab bar's and a channel's Tasks tab), server Members, channel Members, an agent's Activity overview, its Workers and a Worker's timeline, Computers and a Computer's page. They keep themselves current; lists scroll as before, without the pull spinner. Pages without real-time updates (Saved, Feedback, a feedback ticket and a channel's Files) still pull to refresh.

## ja
- すでにリアルタイムで更新されるページでは、引っ張って更新（プルリフレッシュ）ができなくなりました。対象はホームのチャンネル／DM 一覧、アクティビティ（すべてのフィルター）、アクティビティの「回答待ち」、タスク（タブバーとチャンネルのタスクタブ）、サーバーのメンバー、チャンネルのメンバー、エージェントのアクティビティ概要、ワーカー一覧、ワーカーのタイムライン、コンピューター一覧とコンピューターの詳細です。これらのページは自動で最新の状態に保たれ、リストはこれまでどおりスクロールでき、更新スピナーは表示されません。リアルタイム更新のないページ（保存済み、フィードバック一覧、フィードバックのチケット、チャンネルのファイル）では、引き続き引っ張って更新できます。
