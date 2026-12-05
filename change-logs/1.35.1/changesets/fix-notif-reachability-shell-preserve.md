---
type: fixed
area: thread
platforms: [android, ios]
rollout: full
---

## zh-CN
- 修复从后台点击通知返回应用时偶现全屏「无法加载」报错与界面重建卡顿的问题：为接口可达性熔断器增加网络代际（network epoch）隔离与前台单飞探测，防止网络恢复前在途失败在恢复后误触发熔断；在本地已有持久化缓存消息时，瞬时 DNS/网络错误继续展示已缓存消息并在网络或连接恢复后自动刷新，不再用全屏错误遮挡内容；Android 上应用主壳已存活时点击通知直接路由到目标会话而不再重建 Activity。

## en
- Fixed intermittent full-screen "Unable to load" errors and shell recreation stalls when opening a notification from the background: added network-epoch isolation and a controlled single-flight foreground probe to the host reachability gate so pre-recovery in-flight DNS failures cannot trip the breaker after connectivity returns; preserved cached durable messages with automatic recovery refresh on transient network/DNS failures instead of covering them with a full-screen access error; and preserved the live Android app shell on notification taps rather than recreating the host Activity.

## ja
- バックグラウンドから通知をタップして復帰した際に、全画面の読み込みエラーやシェル再生成による遅延が発生する問題を修正しました。ホスト到達性ゲートにネットワークエポック分離とフォアグラウンド向けの単一プローブを追加し、通信復帰前の進行中 DNS エラーによる誤遮断を防止しました。また、ローカルに永続キャッシュ済みのメッセージがある場合は一時的なネットワーク/DNS エラー時に全画面エラーで覆わずキャッシュを表示したまま自動再取得し、Android でアプリシェルがすでに起動中の通知タップでは Activity を再生成せず直接遷移するようにしました。
