---
type: fixed
area: ui
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 修复在应用内打开 Artifact 后切到后台再切回时可能出现登录页的问题：页面进程在后台被系统回收后，会先刷新登录凭证再重新加载；若页面在原地址上进入了未登录状态，回到前台或令牌刷新后会自动恢复为已登录状态。同时将令牌同步严格限制在应用主域名下的 Artifact 查看页。

## en
- Fixed an issue where switching away from an in-app Artifact viewer and returning could display a sign-in page: if the web renderer was reclaimed in the background, the app now refreshes the access token before reloading, and if the viewer signed out in place on the Artifact page, returning to the foreground or refreshing the token recovers it automatically. Token sync is also strictly scoped to app-origin Artifact viewer routes.

## ja
- アプリ内で Artifact を開いた状態でバックグラウンドへ切り替え、戻った際にサインイン画面が表示されることがある問題を修正しました。バックグラウンド中に Web レンダラーが解放された場合は、再読み込み前にアクセストークンを更新し、ページ上でサインアウト状態になった場合もフォアグラウンド復帰時やトークン更新時に自動で復旧します。また、トークン同期はアプリ本体ドメインの Artifact 表示ルートのみに厳格に限定しました。
