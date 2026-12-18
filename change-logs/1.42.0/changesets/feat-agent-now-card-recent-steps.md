---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 7022
rollout: immediate
---

## zh-CN

智能体主页的当前状态卡片在智能体工作时，现在会在固定 3 行区域优先展示当前轮次最新的工具步骤（按最新在前、精确到秒、路径保留文件名尾部、命令单行省略），剩余行由最近完成的轮次补齐，并与轮次时间共用同一对齐时间列；新旧版智能体主页均已同步支持。

## en

While an agent is working, the Agent Profile Now card (in both the classic and v2 profile layouts) now fills its fixed 3-row list with the running turn's newest tool steps first—timestamped to the second on a shared aligned time column, with file paths start-ellipsized to keep the filename visible and commands end-ellipsized on a single line—followed by the newest finished turns for any remaining slots.

## ja

エージェントが作業中の場合、エージェントプロフィールの「現在」カード（従来版・v2 両対応）の固定 3 行リストに、実行中ターンの最新ツールステップを新しい順で優先表示するようになりました。秒単位の時刻を完了ターンと共通の時刻列で揃え、ファイルパスは末尾のファイル名を残して先頭省略、コマンドは 1 行で末尾省略し、残りの枠に最新の完了ターンを表示します。
