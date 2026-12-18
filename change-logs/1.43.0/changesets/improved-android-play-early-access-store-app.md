---
type: improved
area: settings
platforms: [android]
pull_request: 7036
rollout: full
---

## zh-CN

在 Google Play 版本的 Android 端点击「设置 › 关于 › 抢先体验」时，现在会优先直接拉起 Google Play 商店中的应用详情页（直接沿用商店已登录账号，避免跳转到浏览器重新登录）；未安装 Google Play 商店或拉起失败时，再自动回落到网页端测试加入页。

## en

On Google Play builds of Android, tapping Settings › About › Early access now opens Raft's listing directly in the Google Play Store app (reusing your signed-in store account instead of opening a browser); if Google Play Store is unavailable or cannot be launched, it falls back to the web testing opt-in page.

## ja

Google Play 版 Android で「設定 › このアプリについて › 早期アクセス」をタップすると、Google Play ストアアプリ内の Raft のページを直接開くようになりました（ストアにログイン済みのアカウントをそのまま利用でき、ブラウザでの再ログインを避けられます）。Google Play ストアが利用できないか起動に失敗した場合は、これまで通り Web のテスト参加ページにフォールバックします。
