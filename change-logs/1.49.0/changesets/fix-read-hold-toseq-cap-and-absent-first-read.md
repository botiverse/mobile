---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
pull_request: 7285
---

## zh-CN

修复两类偶发未读回弹问题：部分已读请求在途期间不再误把更新的未读消息压成已读后再翻回，以及首次打开从未读过的会话后不再因服务端短暂延迟短暂闪回未读。

## en

Fixed two occasional Activity unread-bounce issues: an in-flight partial read no longer hides newer unread messages before bouncing them back, and opening a previously unread conversation for the first time no longer briefly flips back to unread while read state catches up.

## ja

アクティビティの未読がまれに戻る2つの問題を修正しました。途中までの既読送信中にそれより新しい未読が一時的に隠れて戻る問題と、初めて開いた会話が既読状態の反映待ちで一瞬未読に戻る問題を解消しました。
