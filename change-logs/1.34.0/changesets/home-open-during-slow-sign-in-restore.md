---
type: fixed
area: home
platforms: [android, ios, desktop]
pull_request: 6275
rollout: full
---

## zh-CN

修复刚恢复网络后启动 App 时，点首页的频道或私信没有任何反应、只能重启的问题：当后台的登录确认请求卡住时，首页已经刷新出最新内容，点击却会被静默丢弃。现在这种情况下点击会提示“正在打开…”，并在可以打开时自动打开；后台登录确认最多等 8 秒就不再阻塞首页，失败后还会自动重试。

## en

Fixed taps on a channel or DM in Home doing nothing right after starting the app on a recovering network, until the app was restarted: while the background sign-in check hung, Home had already refreshed but every tap was silently dropped. Such a tap now shows "Opening…" and opens as soon as it can; the sign-in check stops holding Home after 8 seconds and retries in the background if it failed.

## ja

ネットワーク復旧直後にアプリを起動すると、ホームのチャンネルや DM をタップしても何も起きず、再起動するしかなかった問題を修正しました。バックグラウンドのサインイン確認が止まっている間、ホームは更新済みなのにタップが黙って捨てられていました。現在は「開いています...」と表示され、開けるようになった時点で自動的に開きます。サインイン確認は 8 秒を超えてホームを止めることはなく、失敗した場合はバックグラウンドで再試行します。
