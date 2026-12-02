---
type: improved
area: diagnostics
platforms: [android]
pull_request: 6339
rollout: full
---

## zh-CN
- 应用在后台因系统内存不足被关闭时，不再自动生成崩溃报告，只在本机诊断日志里记一行，并上报一次匿名计数（关闭原因、设备型号、版本和在后台的时长），这类情况仍然能被统计。前台被关闭、原生崩溃，以及在后台因其他原因（如 CPU 占用过高或原因不明）被关闭时，仍和以前一样生成崩溃报告。

## en
- When Android closes the app in the background because the system is low on memory, the app no longer files a crash report automatically. It writes one line to the local diagnostics log and sends one count (reason, device model, version and time spent in the background), so these closures are still tracked. Closures while the app was on screen, native crashes, and background closures for other reasons (such as excessive CPU use, or no stated reason) still file a crash report as before.

## ja
- バックグラウンドで端末のメモリ不足によりアプリが終了された場合、クラッシュレポートを自動で作成しなくなりました。代わりにローカルの診断ログに 1 行記録し、件数を 1 件送信します（終了理由、端末モデル、バージョン、バックグラウンドにあった時間）。これにより、この種の終了は引き続き集計されます。画面表示中の終了、ネイティブクラッシュ、その他の理由（CPU の過剰使用や理由不明など）によるバックグラウンドでの終了は、これまでどおりクラッシュレポートを作成します。
