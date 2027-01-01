---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
pull_request: 7309
---

## zh-CN

修复了在 Agent 运行时设置中打开模型选择器时，较长的已保存或自定义模型 ID 在超过两行后被截断的问题；现在已保存的自定义模型、当前已选但暂不可用的模型以及输入中的「使用“…”」选项都会在展开的列表中完整换行显示，收起后的输入框仍保持单行省略。

## en

Fixed long saved or custom model IDs getting truncated after two lines when opening the Model picker in Agent runtime settings; saved custom values, currently selected unavailable values, and the typed "Use “…”" option now wrap in full inside the open list while the closed field stays single-line.

## ja

Agent のランタイム設定でモデル選択リストを開いた際、長い保存済みまたはカスタムのモデル ID が 2 行で省略されていた問題を修正しました。保存済みのカスタムモデル、現在選択中の利用不可モデル、入力中の「“…”を使用」行がリスト内で折り返して全文表示され、閉じた状態の入力欄はこれまで通り 1 行表示のままになります。
