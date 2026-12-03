---
type: fixed
area: activity
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复宽屏布局下动态「待回答」列表的打开与高亮行为：点击或通过行菜单打开「待回答」项时，会在右侧详情栏直接打开对应频道、私聊、子话题或任务会话并高亮当前选中行（同一会话内存在多张卡片时仅高亮当前打开的卡片，切换详情、打开 Artifact 或关闭详情后自动清除高亮）；缺少父会话信息的子话题或未知类型条目会自动回退查询服务端会话位置并防并发串台；窄屏手机保持原有的独立页面跳转体验。

## en
- Fixed wide-screen Activity "To answer" row opening and selection parity: clicking a row (or choosing Open from its menu) opens the card's channel, DM, thread, or task conversation directly in the right detail pane with active row highlight (distinguishing multiple cards in the same conversation and clearing when another conversation or Artifact opens or the detail pane closes). Threads missing parent context or unknown conversation types fall back to a server channel lookup (`GET /channels/:id`) with stale-request fencing, while narrow phone layouts preserve standalone navigation.

## ja
- ワイド画面のアクティビティ「回答待ち」一覧における行の開閉と選択ハイライトを修正しました。行をタップするかメニューから「開く」を選ぶと、対応するチャンネル・DM・スレッド・タスク会話が右側の詳細ペインで直接開き、開いている行が選択状態になります（同一会話内に複数カードがある場合も開いたカードのみをハイライトし、別の会話・Artifact の表示や詳細ペインを閉じた際に解除されます）。親コンテキストのないスレッドや未判別の会話はサーバー参照（`GET /channels/:id`）にフォールバックし、古い応答の競合を防ぎます。ナロー画面では従来の単独画面遷移を維持します。
