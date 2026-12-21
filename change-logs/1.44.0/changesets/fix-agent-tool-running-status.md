---
type: fixed
area: agents
platforms: [android, ios, desktop]
pull_request: 7079
rollout: full
---

## zh-CN

智能体长时间运行一个工具、而 Raft 看不到它的输出时，现在显示“正在运行 Bash · 已 12 分钟”，不再误报为卡住。

## en

When an agent has been running a tool for a while and Raft can't see its output, its status now says "Running Bash for 12 min" instead of calling it stuck.

## ja

エージェントが長くツールを実行していて、その出力が Raft から見えないときは、停止中ではなく「Bash を実行中 · 12 分経過」と表示されるようになりました。
