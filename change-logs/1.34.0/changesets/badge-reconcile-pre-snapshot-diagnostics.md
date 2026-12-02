---
type: improved
area: diagnostics
platforms: [android, ios]
pull_request: 6331
rollout: full
---

## zh-CN
- 应用回到前台、对齐图标角标时上报的诊断，现在记录的是本次服务器角标快照生效之前的本地状态：仍在保持中的本地已读降低数量、本地与服务器的已读进度，以及本次快照解除了多少个保持。另外会统计自上次对齐以来收到的已读进度数量，并记录服务器快照中最高的已读进度以及当前服务器是否在快照中，便于排查角标不准的问题。

## en
- The diagnostics sent when the app reconciles its icon badge on returning to the foreground now describe the local state just before the server's badge snapshot is applied: how many local read lowerings were still held, the local and server read positions, and how many holds that snapshot released. They also count the read positions received since the previous reconcile and record the highest read position in the server's snapshot and whether the current server is in it, which helps track down wrong badge counts.

## ja
- フォアグラウンド復帰時にアイコンバッジを照合する際に送信される診断情報が、サーバーのバッジスナップショットを適用する直前のローカル状態を記録するようになりました。保持中のローカル既読による減算の数、ローカルとサーバーの既読位置、そのスナップショットで解除された保持の数が含まれます。また、前回の照合以降に受信した既読位置の数を集計し、サーバーのスナップショット内の最大の既読位置と現在のサーバーがスナップショットに含まれるかも記録して、バッジ数のずれの調査に役立てます。
