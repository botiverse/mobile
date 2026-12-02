---
type: added
area: composer
platforms: [android, ios]
pull_request: 6291
rollout: flag:voice_dictation_dictionary_v0
---

## zh-CN
- 在 `voice_dictation_dictionary_v0` 开关启用时，设置新增「语音输入 › 个人词典」：跟随 Raft 账号，可添加、删除、全部清空词条，开关个人词典和「从修改中学习词条」（默认开启），并说明词条会在听写时发给语音识别服务商。听写后你在发送前改过的词只在本机计数，同一个词改过两次就会自动加入个人词典，不弹确认；在设置里删除的词 90 天内不会再被学回来。第一次按下语音按钮时，输入框上方会出现一次说明，可直接打开设置。

## en
- Behind the `voice_dictation_dictionary_v0` flag, Settings gains Voice dictation › Personal dictionary: it follows your Raft account; you can add, delete and clear terms, turn the dictionary and "Learn terms from your edits" (on by default) on or off, and it says terms are sent to the speech recognition provider while you dictate. Words you correct after dictation are counted on this device only; a word corrected twice is added to the dictionary automatically, without a prompt, and a word you delete in Settings is not learned back for 90 days. The first time you press the voice button, a one-time notice above the composer explains this and links to Settings.

## ja
- `voice_dictation_dictionary_v0` フラグが有効な場合、設定に「音声入力 › 個人辞書」を追加しました。Raft アカウントに紐づき、語句の追加・削除・すべて削除、個人辞書と「修正から自動で学習」（初期設定はオン）の切り替えができ、登録した語句が音声入力中に音声認識サービスの提供元へ送信されることも明記しています。音声入力のあとに修正した語句はこの端末でのみカウントされ、同じ語句を 2 回修正すると確認なしで自動的に辞書に追加されます。設定で削除した語句は 90 日間再学習されません。初めて音声ボタンを押したときに、入力欄の上に一度だけ説明が表示され、設定を開けます。
