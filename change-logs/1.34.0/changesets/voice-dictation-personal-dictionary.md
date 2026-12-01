---
type: added
area: composer
platforms: [android, ios]
pull_request: 6291
rollout: flag:voice_dictation_dictionary_v0
---

## zh-CN
- 在 `voice_dictation_dictionary_v0` 开关启用时，设置新增「语音输入 › 个人词典」：跟随 Raft 账号，可添加、删除、全部清空词条，开关个人词典和「从改字中推荐词条」（默认关闭），并说明词条会在听写时发给语音识别服务商。开启推荐后，听写后你在发送前改过的词只在本机计数，同一个词改过两次时会在输入框上方询问「将「X」添加到个人词典？」，确认后才添加。

## en
- Behind the `voice_dictation_dictionary_v0` flag, Settings gains Voice dictation › Personal dictionary: it follows your Raft account; you can add, delete and clear terms, turn the dictionary and "Suggest terms from edits" (off by default) on or off, and it says terms are sent to the speech recognition provider while you dictate. With suggestions on, words you correct after dictation are counted on this device only; when you fix the same word twice, the composer asks "Add “X” to your personal dictionary?" and adds it only if you confirm.

## ja
- `voice_dictation_dictionary_v0` フラグが有効な場合、設定に「音声入力 › 個人辞書」を追加しました。Raft アカウントに紐づき、語句の追加・削除・すべて削除、個人辞書と「修正から語句を提案」（初期設定はオフ）の切り替えができ、登録した語句が音声入力と一緒に音声認識サービスの提供元へ送信されることも明記しています。提案をオンにすると、音声入力のあとに修正した語句はこの端末でのみカウントされ、同じ語句を 2 回修正すると入力欄の上で「「X」を個人辞書に追加しますか？」と確認し、承認した場合のみ追加します。
