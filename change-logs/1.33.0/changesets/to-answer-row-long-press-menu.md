---
type: added
area: activity
platforms: [android, ios, desktop]
pull_request: 6236
rollout: flag:to_answer_list
---

## zh-CN

为动态页「待回答」列表行新增与网页端一致的长按/右键菜单（打开、复制链接、关闭卡片），不添加滑动手势：「关闭卡片」仅对可由回答者关闭的提问/确认卡片显示，点击后原地显示「已关闭」与描边「撤销」按钮，在撤销窗口内不立即发送也不让该行消失；撤销窗口结束后提交关闭并沿用现有的淡出退场动效。

## en

Added a long-press and right-click context menu to Activity's "To answer" rows (Open, Copy link, and Close card, without swipe gestures) matching the web client: Close card is shown only on question and confirm cards, keeps the row visible in place with an inline "Closed" + outline "Undo" control during the undo window, and commits and fades out cleanly once the window expires.
