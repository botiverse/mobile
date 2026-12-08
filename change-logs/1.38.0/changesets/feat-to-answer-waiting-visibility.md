---
type: improved
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 动态页标题不再显示「x 条进行中」计数，统一只展示未读数（所有 8 种语言）。
- 在开启「待回答」列表特性开关（`to_answer_list`）的服务器上，全应用实时同步待你回答的卡片数量，并在动态页标题（`x 条未读 · x 条待回答`，点按可切换筛选）、动态会话行、频道内联线程摘要与回复角标、任务卡片与列表行展示「待你回答」标签，同时在侧边栏／首页频道行显示对应的信息色状态方点。

## en
- Activity's header no longer shows the "x in progress" conversation count and now shows only the unread count across all 8 locales.
- On servers with `to_answer_list` enabled, waiting action cards are now kept live app-wide and surfaced outside the To answer filter: Activity's header shows clickable "{n} unread · {n} to answer" counts (hiding the second part at 0), Activity rows, inline thread summaries, and task cards/rows show a "Needs your answer" tag, and sidebar/Home channel rows show a square information status light.

## ja
- アクティビティのヘッダーから「進行中 x 件」の表示を削除し、全 8 言語で未読件数のみを表示するようにしました。
- `to_answer_list` が有効なサーバーでは、回答待ちカードをアプリ全体でライブ同期し、「回答待ち」フィルター外にも表示します。アクティビティヘッダーにはタップで絞り込める「未読 x 件 · 回答待ち x 件」（0 件時は非表示）を表示し、アクティビティ行・インラインスレッド要約・タスクカード／行に「あなたの回答待ち」タグ、サイドバー／ホームのチャンネル行に情報色の四角いステータスライトを表示します。
