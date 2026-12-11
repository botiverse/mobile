---
type: fixed
area: apps
platforms: [android, ios]
pull_request: 6724
rollout: full
---

## zh-CN

导航栏里的应用页面在显示内容前会显示加载动画；如果长时间仍是空白（例如页面依赖的资源一直无法加载），会显示错误提示和重试按钮，不再一直停留在空白页。

## en

An app on the navigation bar now shows a loading indicator until its page appears. If the page stays blank for too long (for example when a resource it needs never loads), it shows an error with a Retry button instead of leaving you on a blank screen.

## ja

ナビゲーションバーのアプリは、ページが表示されるまで読み込み中の表示を出すようになりました。ページが長時間空白のまま（必要なリソースが読み込めない場合など）のときは、空白画面のままにせず、エラーと「再試行」ボタンを表示します。
