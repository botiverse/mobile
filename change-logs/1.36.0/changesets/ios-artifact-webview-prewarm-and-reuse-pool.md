---
type: improved
area: performance
platforms: [ios]
rollout: full
---

## zh-CN
- 优化 iOS Artifact 查看器打开速度：为 iOS 默认 WebView 与 WebContainer 路径补齐页面级预热与复用池（预热空白查看器壳页、关闭后保活并在再次打开或切换 Artifact 时直接复用），同时在登出、切换账号/服务器、主题切换、内存告警与 WebContent 进程回收时自动清理。

## en
- Improved iOS Artifact viewer open latency by adding page-level WKWebView prewarming and a default keep-alive reuse pool across both the default WebView path and WebContainer, with automatic eviction on logout, account or server switches, theme changes, memory warnings, and WebContent process termination.

## ja
- iOS の Artifact ビューアの起動速度を改善しました。標準 WebView と WebContainer の両経路にページ単位の WKWebView プリウォームと再利用プールを追加し、ログアウト、アカウント・サーバー切替、テーマ変更、メモリ警告、WebContent プロセス終了時に自動破棄するようにしました。
