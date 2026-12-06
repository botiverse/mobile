---
type: fixed
area: home
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

- 修复首页与私信列表的未读数实时更新：私信标签页实时接收新消息与已读变化，跨端已读事件立即更新频道/私信未读数，从会话返回首页时不再被旧请求覆盖实时未读，且不再因在线状态/输入态事件误拦静默同步。

## en

- Fixed realtime unread updates on Home and Direct Messages: the DMs tab now receives live message and read-state updates, cross-device read events immediately clear or clamp channel and DM unread counts, returning to Home supersedes older in-flight loads after hidden realtime updates, and presence/typing traffic no longer suppresses silent catch-up.

## ja

- ホームおよびダイレクトメッセージ一覧の未読数リアルタイム更新を修正しました：DM タブでも新着メッセージと既読状態がリアルタイムに反映され、他端末での既読イベントで未読数が即座に更新されるようになり、会話からホームへ戻った際の古い読み込みによる上書きや、オンライン状態・入力中イベントによるサイレント同期の誤抑止も解消しました。
