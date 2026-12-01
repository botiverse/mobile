---
type: fixed
area: settings
platforms: [android, ios]
pull_request: PENDING
rollout: full
---

## zh-CN
修复应用内商店评分弹窗的一次性资格被白白消耗的问题：iOS 上 TestFlight、调试版和模拟器安装不再请求评分，Android 上仅在通过 Google Play 安装且评分流程成功拉起后才记为已请求；每台设备仍最多请求一次，触发门槛调整为累计活跃 3 天且当前服务器已连接电脑。

## en
Fixed the in-app store rating prompt using up its one-time eligibility on installs that can never show it: iOS now skips TestFlight, debug and Simulator builds, and Android only records the request for a genuine Google Play install after the review flow actually launches. The prompt is still requested at most once per device, now after 3 active days with a computer connected to the current server.

## ja
アプリ内ストア評価プロンプトの一度きりの表示機会が無駄に消費される問題を修正しました。iOS では TestFlight・デバッグ版・シミュレータでは評価をリクエストせず、Android では Google Play からインストールされ、評価フローが実際に起動した場合のみリクエスト済みとして記録します。端末ごとに最大 1 回の制限は維持しつつ、条件を 3 日間のアクティブ利用と現在のサーバーへのコンピュータ接続に変更しました。
