---
type: changed
area: agents
platforms: [android, ios, desktop]
pull_request: 6797
rollout: flag:suggested_runtime_versions_live_v0
---

## zh-CN

创建或编辑 Agent 选择模型时，当服务端通过电脑列表返回最新的运行时建议版本，移动端会按该版本（与内置下限取较高者）提示旧版 CLI 升级，无需等待发新版 App；同时将内置建议版本下限更新到 Codex 0.177.3、Claude Code 2.1.321。

## en

When choosing a model while creating or editing an Agent, the app now uses the server's live suggested runtime versions from the Computers list (taking the higher of the served entry and the bundled floor per runtime) to show the CLI upgrade hint without waiting for an app release, and updates the bundled floor to Codex 0.177.3 and Claude Code 2.1.321.

## ja

Agent の作成・編集画面でモデルを選ぶ際、サーバーの Computer 一覧から返される最新の推奨ランタイムバージョン（各ランタイムでサーバー値と内蔵下限の高い方を採用）を使って CLI アップグレード案内を表示するようになりました。アプリの更新を待たずに新モデル向けの案内が反映され、内蔵下限も Codex 0.177.3・Claude Code 2.1.321 に更新されます。
