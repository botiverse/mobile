---
type: internal
area: diagnostics
platforms: [android]
rollout: full
---

## zh-CN
- Android 后台 CPU 诊断：App 转到后台（或无界面启动）后，每分钟按线程名记录一次 CPU 用量最高的线程，写入本地诊断日志；有时间和次数上限，回到前台立即停止，不持唤醒锁。进程若被系统因后台 CPU 超限等原因结束，下次启动时把这段采样摘要附在退出报告里。

## en
- Android background CPU diagnostics: after the app goes to the background (or starts without UI), the threads that used the most CPU are recorded once a minute, by thread name, in the local diagnostics log; sampling is time- and count-capped, stops as soon as the app returns to the foreground, and holds no wakelock. If the system ends the process (for example for excessive background CPU), the next launch attaches the sampling summary to the exit report.

## ja
- Android バックグラウンド CPU 診断：アプリがバックグラウンドに移った後（または UI なしで起動した後）、CPU を最も使ったスレッドをスレッド名ごとに 1 分おきにローカル診断ログへ記録します。時間と回数に上限があり、フォアグラウンドに戻るとすぐ停止し、ウェイクロックは保持しません。システムがプロセスを終了した場合（バックグラウンド CPU 超過など）、次回起動時にこの記録の要約を終了レポートに添付します。
