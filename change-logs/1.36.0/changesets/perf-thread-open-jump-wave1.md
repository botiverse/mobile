---
type: improved
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 减少打开频道和会话后的列表跳动：首帧即复用已缓存的频道成员展示底部正在工作的 Agent 状态栏，不再等后台成员刷新后突然弹出；已就绪的回复摘要与收藏状态立即应用，不再在页面滑入结束后二次补刷。

## en
- Reduced message-list layout jumps after opening a channel or conversation: the bottom working-agent bar now resolves cached channel members on the first frame instead of popping in after background hydration, and ready reply summaries and saved states apply immediately rather than waiting until after the push transition settles.

## ja
- チャンネルや会話を開いた直後のメッセージ一覧のレイアウト跳ねを軽減しました。キャッシュ済みのチャンネルメンバーを初フレームから利用して下部の作業中エージェントバーを即座に表示し、取得済みの返信サマリーや保存状態も画面遷移の完了を待たずに反映するようにしました。
