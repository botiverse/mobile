---
type: added
area: agents
platforms: [android, ios, desktop]
pull_request: 7251
rollout: flag:agent_server_move_v0
---

## zh-CN

支持在同一台 Computer 上将 Agent 从其资料页迁移至其他服务器：可在资料页“操作”中选择目标服务器、确认或修改 Agent 名称并按需勾选要一并迁移的环境变量；迁移期间在 Computer 面板展示进度并支持取消、同时阻止归档，迁移完成后在原服务器归档详情中显示目标服务器入口。

## en

Added support for moving an agent to another server on the same Computer directly from its profile: pick an eligible destination server, review or rename the agent, optionally select environment variables to carry over, monitor or cancel progress in the Computer panel (with archive guarded while moving), and follow the "Moved to" link on the archived profile once completed.

## ja

同じコンピューター上の別のサーバーへ、エージェントのプロフィールから移動できるようになりました。移動先サーバーの選択、新しい名前と引き継ぐ環境変数の指定、コンピューターパネルでの進行確認・キャンセル（移動中のアーカイブ抑止を含む）、完了後のアーカイブ画面からの移動先リンクに対応しています。
