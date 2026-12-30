---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
pull_request: 7286
---

## zh-CN

修复动态页中联合频道收到新消息置顶后，因短暂的列表刷新延迟被瞬间冲掉又重新出现的闪烁问题，同时确保在持有期内退群、失去访问权限或标记完成时立即移除且不再保留。

## en

Fixed Activity channel rows (including joint channels) briefly disappearing and reappearing after a new message moves them to the top during a lagging list refresh, while still dropping them immediately on leave, revoked access, or Done.

## ja

アクティビティで共同チャンネルに新着メッセージが届いて先頭に移動した直後、遅延した一覧更新で一時的に消えて再表示されるちらつきを修正しました。退室・アクセス喪失・完了時は即座に一覧から取り除かれます。
