---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 7289
---

## zh-CN

修复语音听写录音过程中手动编辑或清空输入框后后续语音停止写入的问题：录音期间在听写片段前、后或片段内编辑时保留手动修改与光标位置，并继续追加新的听写内容。

## en

Fixed voice dictation stopping text insertion after manual edits during active recording: edits before, after, or inside the dictated text now preserve your edits and cursor position while continuing to append new speech cleanly.

## ja

音声入力の録音中にテキストを手動で編集または消去すると以降の音声が入力されなくなる問題を修正しました。録音中の手動編集とカーソル位置を保持したまま、続けて話した内容が自然に追記されます。
