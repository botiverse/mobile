---
type: added
area: navigation
platforms:
  - android
  - ios
rollout: behind-flag
---

## zh-CN
手机端底部服务器面板（`tab_bar_places_v0`）中的「最近使用」现支持记录点击过的外部 `http`/`https` 链接（显示网站 favicon，加载中或失败时自动回退为通用地球图标，且不会与 Artifact、已安装 Raft App 或站内路由重复记录）；最近使用列表上限提升至 10 条，超过 4 条时保持 4 行可视高度并支持纵向滚动。

## en
Extended the phone Server tab popover's "Recently used" section (`tab_bar_places_v0`) to record clicked external `http`/`https` links with website favicons (falling back automatically to a globe icon while loading or on failure, without duplicating Artifacts, installed Raft Apps, or own Raft routes), raised retention from 4 to 10 entries, and capped the visible list height at 4 rows with vertical scrolling when more than 4 items exist.

## ja
モバイルのサーバータブポップオーバー（`tab_bar_places_v0`）の「最近使った項目」で、クリックした外部 `http`/`https` リンクをファビコン付き（読み込み中・失敗時はグローブアイコンへ自動フォールバック、Artifact やインストール済み Raft App・Raft 内部ルートは重複記録しない）で記録するように拡張しました。保持上限を 10 件へ引き上げ、4 件を超える場合は 4 行分の高さに固定して縦スクロールできます。
