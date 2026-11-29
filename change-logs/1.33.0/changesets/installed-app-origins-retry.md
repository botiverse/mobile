---
type: fixed
area: browser
platforms: [android, ios, desktop]
pull_request: 6149
rollout: full
---

## zh-CN
修复已安装应用的来源列表预热失败或读取不完整后不会自动重试的问题，现会在短退避间隔内自动重试，减少链接在应用内浏览器中的识别失败。

## en
Fixed an issue where a failed or incomplete read of installed App origins would not automatically retry; the app now retries with short backoff so links open reliably in the in-app browser.

## ja
インストール済みアプリのオリジン一覧の取得に失敗または不完全だった場合に自動リトライされなかった不具合を修正しました。短いバックオフで自動再試行するようになり、アプリ内ブラウザでのリンク認識が安定します。
