---
type: changed
area: settings
platforms: [android, ios]
rollout: full
---

## zh-CN
- 应用内商店评分新增「收到 Agent 回复」触发时机：在当前前台会话中收到新的 Agent 实时回复、且用户未在输入或打开弹窗时，才会评估触发一次性系统评分弹窗；同时在 `app_rating_prompt_requested` 埋点中附带安装来源（`app_store` / `google_play`）。

## en
- Added an "agent reply received" trigger to the one-time in-app store rating prompt: eligibility is now also evaluated when a live agent reply arrives in the active foreground conversation while you are not typing or viewing a modal, and the `app_rating_prompt_requested` event now reports the store distribution (`app_store` / `google_play`).

## ja
- アプリ内ストア評価プロンプトに「エージェントからの返信を受信したとき」のトリガーを追加しました。フォアグラウンドで開いている会話に新しいエージェントのリアルタイム返信が届き、入力中やモーダル表示中でない場合にのみ、一度きりの評価表示を判定します。あわせて `app_rating_prompt_requested` イベントに配信元（`app_store` / `google_play`）を含めます。
