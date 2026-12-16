---
type: improved
area: thread
platforms: [android, ios, desktop]
pull_request: 6945
rollout: full
---

## zh-CN

- 离线打开频道与讨论串时，卡片消息、生成视图、语音通话记录和各类系统通知也能从本地缓存直接展示，减少列表加载后的跳动；遇到旧版尚未支持的新卡片类型时会自动回退展示消息正文。

## en

- Card messages, generated views, voice call records, and system notices now render directly from the local cache when opening channels and threads, reducing layout shifts after refresh; unrecognized future card types fall back cleanly to the message text.

## ja

- チャンネルやスレッドを開いた際、カードメッセージ・生成ビュー・通話記録・各種システム通知もローカルキャッシュから直接表示されるようになり、読み込み後の表示ズレを軽減しました。未対応の新しいカード形式はメッセージ本文へ安全にフォールバックします。
