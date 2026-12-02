---
type: fixed
area: ui
platforms: [android, ios, desktop]
pull_request: null
rollout: full
---

## zh-CN
- 用韩文两套式、拼音、日文假名等需要组字的输入法打字时，更多输入框不会再把正在组的字拆开或吞掉：新建服务器的网址（slug）、有长度上限的输入框（如任务原因、反馈备注），在当前的字打完后才整理格式或截断；Agent 运行时设置里的密钥和环境变量、服务器资料的名称，在输入时不会再被刚保存或同步回来的值覆盖；高级设置在你修正其中的错误时不会突然收起。

## en
- More text fields keep the syllable you are composing with Korean 2-set, Pinyin, Kana and other composing keyboards: a new server's URL (slug) and fields with a length limit (such as task reasons and feedback notes) apply their format or cut only once the current character is finished; an agent runtime's secret and environment variables and the server profile name are no longer overwritten mid-typing by a value just saved or synced; and the Advanced group no longer closes under you while you fix an error in it.

## ja
- 韓国語 2 ボル式、ピンイン、かな入力など文字を組み立てるキーボードで、組み立て中の文字が分かれたり消えたりする入力欄を減らしました。新しいサーバーの URL（スラッグ）や文字数上限のある欄（タスクの理由、フィードバックのメモなど）は、入力中の文字が確定してから形式を整えたり切り詰めたりします。エージェントのランタイム設定のシークレットと環境変数、サーバープロフィールの名前は、保存や同期で戻ってきた値に入力中に上書きされなくなりました。詳細設定は、その中のエラーを直している途中で閉じなくなりました。
