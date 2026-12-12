---
type: fixed
area: thread
platforms: [android, ios, desktop]
pull_request: 6751
rollout: full
---

## zh-CN

点了 App 卡片上带撤销倒计时的按钮（例如 Stamp 的 Approve）之后，如果在倒计时结束前离开对话、把卡片滚出屏幕或切到后台，这次操作现在会立即发出，不会再悄悄丢失；离开之后就不能再撤销了。点按后正在进行的重新读取和发送也不会因为离开而中断；如果卡片已经变化、读取失败或 30 秒内没有读到，仍会弹出提示，按钮也不会一直停在“处理中…”。

## en

After you press an App card button that has an Undo countdown (such as Stamp's Approve), leaving the conversation, scrolling the card off screen, or switching away from the app before the countdown ends now sends the action right away instead of silently dropping it; Undo is no longer available once you leave. A re-read or send already under way after the press also keeps going when you leave; if the card changed, could not be read, or was not read within 30 seconds, you still see a message, and the button no longer stays on "Working…".

## ja

App カードの取り消しカウントダウン付きボタン（Stamp の Approve など）を押したあと、カウントダウンが終わる前に会話を離れたり、カードを画面外にスクロールしたり、アプリをバックグラウンドにしたりすると、その操作はすぐに送信されるようになりました。黙って失われることはありません。離れたあとは取り消せません。押したあとに進行中の再読み込みや送信も、離れても中断されません。カードが変わっていたり、読み込めなかったり、30 秒以内に読み込めなかったりした場合はメッセージが表示され、ボタンが「処理中…」のままになることもありません。
