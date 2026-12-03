---
type: improved
area: thread
platforms: [android, ios, desktop]
pull_request: 6371
rollout: full
---

## zh-CN
- 长按消息弹出的操作面板现在按操作的多少决定高度：操作不多时整份显示，正好贴合；操作很多时最高到屏幕约三分之二，最后露出半行，提示可以上拉看更多。面板直接滑到这个高度，不会先闪一下全高。
- 点一个操作时会轻震一下，这一行保持按下的样子片刻再执行并关闭面板，能看清点中了哪一项；回复、引用、创建任务和编辑这类要打字的操作仍然立刻执行。

## en
- The message action sheet now opens at the height of its actions: a short menu shows whole, a long one stops at about two thirds of the screen with a half row showing that there is more to drag up. It slides straight to that height without flashing full height first.
- Tapping an action gives a light tick and keeps the row highlighted for a moment before it runs and the sheet closes, so you can see which one you hit. Reply, Quote, Create task and Edit, which open the keyboard, still run at once.

## ja
- メッセージの操作シートは操作の数に合わせた高さで開くようになりました。少ないときは全体がちょうど収まり、多いときは画面の約 3 分の 2 で止まり、半分見える行で続きがあることを示します。最初に全画面の高さが一瞬表示されることもありません。
- 操作をタップすると軽く振動し、その行が少しの間押された状態のまま表示されてから実行されシートが閉じるので、どれを押したか分かります。キーボードを開く返信・引用・タスク作成・編集はこれまでどおりすぐに実行されます。
