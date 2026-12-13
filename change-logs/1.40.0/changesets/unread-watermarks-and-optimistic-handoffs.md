---
type: fixed
area: ui
platforms: [android, ios, desktop]
pull_request: 6836
rollout: full
---

## zh-CN

修复了多处未读计数与提交状态衔接的跳变和闪烁问题：动态未读数不会在未读任何消息时自行减少；已读的任务讨论在返回列表后不会短暂重新亮起未读点；打开草稿页首帧即可完整显示任务讨论中的草稿；在动态里标为完成后再阅读其他频道时，应用图标未读角标不会短暂回弹；已停止的智能体子任务不会在随后的旧列表刷新中短暂重现；回答问题卡片时选项与提交状态平滑衔接，不再在切换瞬间闪回空白表单。

## en

Fixed several unread badge and submission handoff flickers: the Activity unread badge no longer drifts downward when nothing was read; read task conversations no longer briefly relight their unread dot after returning to the list; task conversation drafts appear immediately on the first frame of the Drafts page; marking an Activity item Done and then reading another channel no longer lets the app icon badge bounce back up; stopped agent workers no longer briefly reappear on older list refreshes; and submitting a question card keeps your chosen answer locked smoothly into the answered state without flashing a blank form.

## ja

未読バッジや送信完了までの状態遷移における複数のちらつきを修正しました。何も既読にしていないのにアクティビティの未読数が減る問題、既読にしたタスクの会話から一覧に戻った直後に未読ドットが一瞬再点灯する問題、下書きページの最初のフレームでタスクの会話の下書きが抜ける問題、アクティビティで完了にした直後に別のチャンネルを読むとアプリアイコンのバッジ数が一時的に戻る問題、停止したエージェントのワーカーが古い一覧の更新で一瞬再表示される問題、および質問カードの回答送信時に一瞬空のフォームに戻る問題を解消しました。
