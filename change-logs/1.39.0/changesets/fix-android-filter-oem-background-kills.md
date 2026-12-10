---
type: internal
area: diagnostics
platforms: [android]
rollout: full
---

## zh-CN
- Android 进程退出诊断：不再为已知的厂商后台清理与用户最近任务清理向 Hands 提交崩溃工单（小米/Redmi `SwipeUpClean`/`OneKeyClean`、「安装未知应用」权限变更重启、ColorOS 后台 `o-stop`/`o-kill`/`grp(oplus-recent)`、华为 `iAwareF[AK-SwapFull|ZSWAPD_PRESSURE|AK-Camera](fg-service)` 及后台 ≥30 秒缓存低内存回收）；后台回收事件仍记录本地诊断与 `mobile.app.background_kill` 统计，前台退出与未知原因终止保持原样上报。

## en
- Android process-exit diagnostics: stop filing Hands crash tickets for known OEM background reclaims and recents cleanups (Xiaomi/Redmi `SwipeUpClean`/`OneKeyClean`, install-unknown-apps permission restarts, ColorOS background `o-stop`/`o-kill`/`grp(oplus-recent)`, Huawei `iAwareF[AK-SwapFull|ZSWAPD_PRESSURE|AK-Camera](fg-service)`, and cached low-memory kills after >= 30 s in background); background reclaims remain counted in local diagnostics and `mobile.app.background_kill` telemetry, while foreground and unexplained kills continue to report normally.

## ja
- Android プロセス終了診断：既知のメーカーによるバックグラウンド回収および最近のアプリからの手動クリア（Xiaomi/Redmi の `SwipeUpClean`/`OneKeyClean`、不明なアプリのインストール権限変更による再起動、ColorOS のバックグラウンド `o-stop`/`o-kill`/`grp(oplus-recent)`、Huawei の `iAwareF[AK-SwapFull|ZSWAPD_PRESSURE|AK-Camera](fg-service)`、バックグラウンド 30 秒以降のキャッシュ低メモリ回収）については Hands へのクラッシュ報告を停止しました。バックグラウンド回収は引き続きローカル診断と `mobile.app.background_kill` で集計され、フォアグラウンドや原因不明の終了は従来通り報告されます。
