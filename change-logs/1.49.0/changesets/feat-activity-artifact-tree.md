---
type: added
area: activity
platforms: [android, ios, desktop]
rollout: flag
flag: activity_artifact_tree_v0
pull_request: 7288
---

## zh-CN

在动态列表中支持将归属于私聊、频道或已关注讨论串与任务的 Artifact 动态挂到对应会话下方展示（由服务端特性开关控制）：保留 3 行总预算与引用连线、支持点击单行直接打开对应 Artifact、按规则折叠已读且未被引用的项，并在原会话已 Done 或不在当前页时展示无消息行的会话标题与 Artifact 子行。

## en

Grouped conversation-homed Artifact updates under their parent DM, channel, or followed thread/task rows in Activity (gated by a server feature flag), preserving the 3-line budget and linked guide lines, opening individual Artifacts directly on tap, collapsing read unlinked rows without moving the parent row, and showing a header-only conversation row when the parent chat is Done or off-page.

## ja

アクティビティ一覧で、DM・チャンネル・フォロー中のスレッドやタスクに属する Artifact の更新を親会話の下にまとめて表示する機能（サーバー機能フラグで制御）を追加しました。3 行の表示枠とリンク時のガイド線を維持し、子行タップで該当 Artifact を直接開き、既読かつ未参照の行を親行の位置を変えずに折りたたみ、親会話が完了済みやページ外の場合はヘッダーのみの行として表示します。
