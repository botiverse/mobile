---
type: improved
area: computers
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- 对齐 Pi 切换至外部 `pi` CLI 后的运行时区分与配置展示：在运行时目录、个人资料、运行时选择器、迁移目标筛选器与 Computer 卡片中将外部 CLI 展示为 `Pi`、将已弃用的内置 SDK 展示为 `Pi (Legacy SDK)` 并恢复弃用标识与提示横幅，同时在编辑既有 `Pi (Legacy SDK)` 智能体时允许直接切换至外部 `Pi` CLI；新建智能体继续隐藏 `pi-sdk`。
- 对齐外部 `pi` CLI 表单与只读资料页：隐藏内联 `pi-builtin` Provider 选项与默认 Provider 行（外部 `pi` CLI 使用计算机自身的 Pi `auth.json`），为既有 `pi-sdk` 智能体保留 Provider 展示与编辑，并补充外部 `pi` CLI 安装命令（`npm install -g @earendil-works/pi-coding-agent`）。

## en
- Aligned Pi external CLI runtime parity across the runtime catalog, agent profiles, runtime pickers, Move Agent filters, and Computer cards: `pi` now represents the external `pi` CLI ("Pi") while deprecated `pi-sdk` displays as "Pi (Legacy SDK)" with its deprecation label and warning banner. New-agent pickers continue to hide `pi-sdk`, and existing `Pi (Legacy SDK)` agents can now switch directly to external `Pi`.
- Aligned external `pi` CLI forms and read-only profiles by hiding inline `pi-builtin` provider fields and default Provider rows for external `pi` CLI (which uses the computer's own Pi `auth.json`) while preserving `pi-builtin` Provider display and editing for `pi-sdk`, and added the external `pi` CLI install command (`npm install -g @earendil-works/pi-coding-agent`).

## ja
- 外部 `pi` CLI への移行に合わせて、ランタイムカタログ、エージェントプロフィール、ランタイムピッカー、エージェント移動フィルター、およびコンピューターカードの表示を揃えました。外部 CLI は `Pi`、非推奨の `pi-sdk` は `Pi (Legacy SDK)` として非推奨ラベルおよび警告バナー付きで表示され、新規作成ピッカーでは `pi-sdk` を引き続き非表示にしつつ、既存の `Pi (Legacy SDK)` エージェントから外部 `Pi` へ切り替えられるようになりました。
- 外部 `pi` CLI フォームおよび読み取り専用プロフィールで、インラインの `pi-builtin` プロバイダー項目と既定のプロバイダー行を非表示にし（外部 `pi` CLI はコンピューター側の Pi `auth.json` を使用）、既存の `pi-sdk` エージェントにはプロバイダー表示・編集を維持しました。あわせて外部 `pi` CLI のインストールコマンド（`npm install -g @earendil-works/pi-coding-agent`）を追加しました。
