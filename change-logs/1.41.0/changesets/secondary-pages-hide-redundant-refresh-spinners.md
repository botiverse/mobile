---
type: improved
area: ui
platforms: [android, ios, desktop]
pull_request: 6844
rollout: full
---

## zh-CN

优化任务、收藏、成员列表、频道设置、频道文件及多服务器抽屉的加载体验：当页面已展示本地缓存内容（包括多服务器抽屉中的频道和私信、已缓存的任务与收藏、已知成员头像及文件附件）时，立即渲染现有数据并在后台静默同步，不再显示顶栏刷新转圈或重复的居中加载圈；内置网页与悬浮小窗仅保留顶部细进度条，关于页也直接显示本地版本号。

## en

Improved loading across Tasks, Saved, Members, Channel Settings, Channel Files, and the multi-server drawer: when local or cached data is already available on screen, pages render it immediately and reconcile silently in the background without top-bar refresh spinners or duplicate loading indicators. Built-in web views and floating mini-windows now show only the top 2dp loading bar, and the About page reads the local app version directly.

## ja

タスク、保存済み、メンバー一覧、チャンネル設定、チャンネルのファイルタブ、およびマルチサーバードロワーの読み込み表示を改善しました。キャッシュ済みの内容がすでに画面にある場合は即座に表示してバックグラウンドで静かに更新し、上部バーの更新スピナーや重複する読み込みインジケーターを表示しないようにしました。また、内蔵ウェブ画面とフローティングミニウィンドウは上部 2dp の読み込みバーのみに統一し、「このアプリについて」画面ではローカルのアプリバージョンを直接表示します。
