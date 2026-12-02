---
type: fixed
area: voice
platforms: [android, ios, desktop]
pull_request: 6348
rollout: full
---

## zh-CN
- 语音输入对服务器下发的连接地址检查更严格：只会连接加密地址，带有异常内容（例如在地址里附带凭证、片段或可疑路径）的地址会被拒绝，避免录音和听写凭证被发往错误的地方。正常使用不受影响。

## en
- Voice dictation now checks the connection addresses the server hands out more strictly. It only connects to encrypted addresses and refuses ones with anything unusual in them (such as credentials, fragments or odd paths), so your recording and its dictation pass can't be sent to the wrong place. Normal use is unchanged.

## ja
- 音声入力で、サーバーから渡される接続先アドレスの確認を厳しくしました。暗号化されたアドレスにのみ接続し、不審な内容（認証情報、フラグメント、不自然なパスなど）を含むアドレスは拒否するため、録音や音声入力用の許可が誤った宛先に送られることはありません。通常の利用には影響ありません。
