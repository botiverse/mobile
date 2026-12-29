---
type: added
area: tasks
platforms: [android, ios, desktop]
rollout: flag
flag: channel_working_now_v0
pull_request: 7279
---

## zh-CN

在频道任务面板的「全部 / 我的」旁新增「工作中」页签（由服务端特性开关控制），按耗时从长到短列出当前正在本频道任务或消息列中工作的 Agent 及已工作时长，点击可直接打开对应任务或消息列；切换至「工作中」时自动隐藏筛选按钮与筛选条件标签行。

## en

Added a Working tab beside All and For me in the channel Tasks panel (gated by a server feature flag) that lists agents actively working on a task or thread in that channel—longest first, with live elapsed time—and opens that task or thread on tap, while hiding the Filter button and filter chips when Working is selected.

## ja

チャンネルのタスクパネルにある「すべて / 自分宛て」の横に「作業中」タブ（サーバー機能フラグで制御）を追加しました。そのチャンネルのタスクやスレッドで現在作業中のエージェントを経過時間の長い順に一覧表示し、タップで該当のタスクまたはスレッドを開けます。「作業中」選択時はフィルターボタンとチップ行を非表示にします。
