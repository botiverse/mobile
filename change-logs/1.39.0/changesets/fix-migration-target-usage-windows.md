---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复「移到另一台电脑」列表中 Antigravity 等电脑的用量行不完整的问题：服务端返回该电脑上这个 Agent 的用量时，用量行按原顺序显示全部窗口，不再按名字挑选；认得出的窗口显示为「5 小时」/「本周」，其余用电脑给的名称。按用量排序也使用同样的窗口。旧版服务端或无权查看时保持原来的显示。

## en
- Fixed the usage line in "Move to another computer" being incomplete for computers such as Antigravity ones: when the server sends this agent's usage on a computer, the line shows every window in the given order instead of picking them by name; recognised windows read "5h" / "Week", others keep the computer's own name. Sorting by usage uses the same windows. Older servers, or viewers who can't see the usage, keep the previous line.

## ja
- 「別のコンピューターへ移動」の一覧で、Antigravity などのコンピューターの使用量の行が欠けていた問題を修正しました。サーバーがそのコンピューターでのこのエージェントの使用量を返す場合、名前で選ばずにすべての枠を返された順に表示します。認識できる枠は「5 時間」/「今週」と表示し、それ以外はコンピューターが付けた名前のまま表示します。使用量での並べ替えも同じ枠を使います。古いサーバーや使用量を見る権限がない場合は従来の表示のままです。
