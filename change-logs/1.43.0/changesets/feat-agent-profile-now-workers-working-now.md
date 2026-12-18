---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 7038
rollout: full
---

## zh-CN

升级了智能体主页与「工作中」列表的实时进度信息，并补齐全部 8 种语言文案：

- 智能体主页的最近动态卡片会在已完成回合单行显示最后一条可读发信的所在位置（频道名、Lounge 或私信）与纯文本开头预览；若发信不含可见文字（如仅图片、分隔线或空代码块）或已撤回/删除，会自动回落为动作统计，并去掉紧凑行中冗余的「未发送消息」提示（失败/中断/问题提示仍保留在行尾）。
- 在智能体主页最近动态卡片下方新增「活跃 Workers」区块，最多按启动时间展示 3 个运行中的 Worker 及「显示全部」入口，点击即可直达该 Worker 的执行时间线或全部 Workers 列表；首次加载期间若已知运行数量，会先显示等高骨架占位避免下方内容跳动。
- 首页与频道里的「工作中」列表现会在有权限查看该智能体活动时补充当前回合的运行耗时与触发来源（如「已持续 4m · @alice · #triage」或「已持续 4m · @Martin 的私信」）。

## en

Improved live progress visibility on Agent Profiles and the Working now list across all 8 languages:

- Finished turns in the Agent Profile Recent activity card now show a single-line plain-text preview of the agent's last readable sent message along with where it was sent (channel name, Lounge, or DM). Messages without visible text (such as image-only posts, horizontal rules, or empty code blocks) or retracted/deleted messages fall back cleanly to the action summary, and compact rows no longer display the redundant "No message sent" badge while keeping error, problem, and interrupted badges inline.
- Added an active Workers section directly beneath the Recent activity card on Agent Profiles showing up to 3 running Workers (oldest first) plus a "Show all" link; tapping a Worker opens its timeline directly in Activity, and when live presence already reports running Workers, matching skeleton rows hold space during the initial load to prevent layout shift.
- Rows in the Working now list now include how long the current turn has been running and what triggered it (for example, `For 4m · @alice · #triage` or `For 4m · DM from @Martin`) for viewers authorized to inspect that agent's Activity.

## ja

エージェントプロフィールおよび「作業中」一覧の進捗表示を改善し、全 8 言語の文言を整備しました。

- エージェントプロフィールの最近のアクティビティカードの完了済みターンに、最後に送信した読み取り可能なメッセージの送信先（チャンネル名・Lounge・DM）とプレーンテキストの冒頭プレビューを 1 行で表示するようになりました。画像のみや空のコードブロックなど表示可能な文字がないメッセージや削除済みメッセージは従来どおりアクション数にフォールバックし、コンパクト行では「メッセージ未送信」バッジを省略します（エラーや中断のバッジは引き続き表示されます）。
- エージェントプロフィールの最近のアクティビティカード直下に稼働中の Workers セクションを追加し、開始時刻の古い順に最大 3 件と「すべて表示」リンクを表示します。行をタップするとアクティビティ内の該当 Worker タイムラインを直接開き、初回読み込み中に稼働件数が判明している場合はレイアウトのズレを防ぐスケルトン行を表示します。
- 「作業中」一覧では、そのエージェントのアクティビティ閲覧権限があるユーザー向けに、現在ターンの経過時間とトリガー元（例：`4m 経過 · @alice · #triage` や `4m 経過 · @Martin からの DM`）を表示するようになりました。
