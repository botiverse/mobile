---
type: fixed
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

优化迁移失败提示：目标电脑因本地磁盘原因（如跨盘移动或目录权限不足）无法落盘工作区时，不再误提示为传输中断，而是展示具体错误码并给出对应的磁盘或同盘目录排查建议（不泄露本机路径）。

## en

Improved Agent migration failure messaging: when the target computer fails to place the workspace on its local disk (such as a cross-drive rename or write permission error), the app now shows the specific error code and disk or same-drive troubleshooting guidance instead of reporting an interrupted transfer, without exposing local file paths.

## ja

エージェント移行の失敗メッセージを改善しました。移行先コンピューターのローカルディスク上の問題（別ドライブ間での移動や書き込み権限不足など）でワークスペースを配置できなかった場合、転送中断ではなく具体的なエラーコードとディスクまたは同一ドライブ確認の案内を表示するようになり、ローカルパスも露出しません。
