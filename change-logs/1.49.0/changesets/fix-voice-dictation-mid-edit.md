---
type: fixed
area: chat
platforms: [android, ios, desktop]
pull_request: 7289
---

## zh-CN

修复语音听写录音过程中手动编辑或清空输入框后后续语音停止写入的问题：录音期间在听写片段前/后或片段内编辑时保留用户的手动修改，并继续在编辑后的位置追加新的听写内容（含回退转写去重）。

## en

Fixed v2 voice dictation stopping text insertion after manual edits during active recording: edits before, after, or inside the dictated span now preserve user edits and continue appending subsequent speech cleanly (including HTTP fallback prefix deduplication).

## ja

音声入力の録音中にテキストを手動で編集または消去すると以降の音声が入力されなくなる問題を修正しました。録音中の手動編集を保持したまま、続けて話した内容が編集後の位置に追記されます（フォールバック文字起こしの重複除去にも対応）。
