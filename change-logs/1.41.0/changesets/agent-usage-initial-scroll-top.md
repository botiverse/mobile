---
type: fixed
area: members
platforms: [android, ios, desktop]
rollout: full
pull_request: 6899
---

## zh-CN

修复了打开成员页「用量」视图时，在 Agent 数量超过一屏的情况下列表可能直接跳到底部的问题，现在加载完成后会稳定停留在顶部总览处。

## en

Fixed an issue where opening the Members Usage view on servers with many agents could jump straight to the bottom once data loaded. The list now stays at the top summary when loaded.

## ja

メンバー画面の「使用量」ビューを開いた際、エージェント数が 1 画面を超えると読み込み直後に末尾へスクロールしてしまうことがある問題を修正しました。読み込み後は先頭のサマリー位置に留まるようになりました。
