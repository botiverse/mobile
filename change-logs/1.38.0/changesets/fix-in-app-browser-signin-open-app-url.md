---
type: fixed
area: apps
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
修复在应用内浏览器「使用 Raft 登录」被拒绝或无法继续时，点击「在默认浏览器中打开」错误打开拦截到的 Raft OAuth 授权地址（携带应用内浏览器的 `state` 参数导致外部浏览器报登录状态失效）的问题；现在会优先打开应用当前页面，必要时回退到应用入口页或 `redirect_uri` 源地址以在外部浏览器重新发起登录。

## en
Fixed "Open in default browser" / "Open in browser" on declined or non-ready "Login with Raft" prompts in the in-app browser opening the intercepted Raft OAuth authorize URL (whose in-app browser `state` cookie caused state mismatch errors in the system browser); it now opens the App's own current page, falling back to the App entry URL or the `redirect_uri` origin so sign-in starts cleanly in the system browser.

## ja
アプリ内ブラウザで「Raft でログイン」が拒否または続行できない状態で「デフォルトのブラウザで開く」をタップした際、アプリ内ブラウザ用の `state` を含む Raft OAuth 認可 URL を直接開いて外部ブラウザでログイン状態エラーになる問題を修正しました。アプリの現在のページ（必要に応じて入口 URL または `redirect_uri` のオリジン）を開くようになり、外部ブラウザ側で正常にログインを開始できます。
