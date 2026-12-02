---
type: changed
area: ui
platforms: [android, ios]
pull_request: 6266
rollout: flag:mobile_realtime_pull_refresh_off_v0
---

## zh-CN
- 已经能实时更新的页面下拉不再显示转圈、不再停顿留白，也取消下拉阈值震动，但保留列表顶部的橡皮筋回弹手感；拉过阈值松手后会在后台静默做一次增量同步（10 秒内若刚收到实时推送或刚做过前台补拉则跳过）：主页频道/私信列表、动态（各筛选）、动态「待回答」、任务（底部标签和频道里的任务标签页）、服务器成员、频道成员、Agent 动态概览、Worker 列表、Worker 时间线、计算机列表和计算机详情。没有实时更新的页面（已保存、反馈列表、反馈工单详情、频道文件）仍保持原有下拉刷新。

## en
- Pages that already update in real time no longer show a pull-to-refresh spinner, threshold haptic, or hold gap, while keeping the top rubber-band bounce; releasing past the threshold runs a silent incremental sync in the background (debounced within 10 seconds of a realtime push or recent catch-up): the Home channel and DM list, Activity (every filter), Activity's To answer, Tasks (the tab bar's and a channel's Tasks tab), server Members, channel Members, an agent's Activity overview, its Workers and a Worker's timeline, Computers and a Computer's page. Pages without real-time updates (Saved, Feedback, a feedback ticket and a channel's Files) keep standard pull-to-refresh.

## ja
- すでにリアルタイムで更新されるページでは、引っ張って更新のスピナー・しきい値ハプティクス・固定表示をなくし、リスト上端のラバーバンド反発だけを残しました。しきい値を超えて離すとバックグラウンドで静かに差分同期します（直近 10 秒以内にリアルタイム配信や再同期があった場合はスキップ）：ホームのチャンネル／DM 一覧、アクティビティ（すべてのフィルター）、アクティビティの「回答待ち」、タスク（タブバーとチャンネルのタスクタブ）、サーバーのメンバー、チャンネルのメンバー、エージェントのアクティビティ概要、ワーカー一覧、ワーカーのタイムライン、コンピューター一覧とコンピューターの詳細。リアルタイム更新のないページ（保存済み、フィードバック一覧、フィードバックのチケット、チャンネルのファイル）では、引き続き従来の引っ張って更新が使えます。
