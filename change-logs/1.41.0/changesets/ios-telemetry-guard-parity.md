---
type: improved
area: telemetry
platforms: [ios, android]
rollout: full
---

## zh-CN

补齐 iOS（及共享层）1.41.0 性能遥测与 Debug 线程守卫对等能力：新增输入框首字符输入延迟（`first_char_latency` / `composer_first_char`）与全局搜索耗时（`global_search_typeahead` 含网络与首帧重排耗时）的零 PII 埋点并同步写入 iOS 诊断日志；动态列表（含「待回答」）滚动帧会话统一归因至 `activity` 列表并在 iOS 上补齐滚动结束与切后台时的设计系统节点计数快照；在 iOS Debug 构建启动阶段启用 `SlockKuiklyVerify` 线程违规守卫（Release 构建完全关闭、零开销）。

## en

Closed the 1.41.0 iOS telemetry and Debug guard parity gaps: added zero-PII instrumentation for composer first-character latency (`first_char_latency` / `composer_first_char`) and global search duration (`global_search_typeahead` with network and UI frame-commit timings) persisted into iOS `SlockPerf` diagnostics; unified Activity and To Answer scroll frame sessions under `list="activity"` (`mobile.frames.scroll`) and flushed iOS Design System node counters at scroll end and backgrounding when perf tracing is enabled; and enabled the `SlockKuiklyVerify` store-threading violation handler in iOS Debug builds only (strictly disabled with zero overhead in Release).

## ja

1.41.0 における iOS テレメトリおよび Debug スレッドガードのパリティ差分を解消しました。入力欄の初回文字入力レイテンシ（`first_char_latency` / `composer_first_char`）とグローバル検索の所要時間（ネットワークおよび UI フレーム反映を含む `global_search_typeahead`）について PII を含まない計測を追加し、iOS の `SlockPerf` 診断ログへ記録するようにしました。また、アクティビティおよび未回答リストのスクロールセッション計測を `list="activity"` に統一し、パフォーマンストレース有効時にはスクロール終了およびバックグラウンド遷移時にもデザインシステムのノードカウンタを出力します。さらに、iOS の Debug ビルド限定で `SlockKuiklyVerify` のストアスレッド違反ハンドラを有効化しました（Release ビルドでは無効でオーバーヘッドなし）。
