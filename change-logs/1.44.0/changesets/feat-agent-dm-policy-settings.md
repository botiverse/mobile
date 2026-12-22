---
type: added
area: agents
platforms: [android, ios, desktop]
pull_request: 7111
rollout: flag
flag: agent_dm_policy_v0
---

## zh-CN

在智能体主页的「频道和私信」页面中新增 Agent 之间私信的设置（由服务端特性开关 `agent_dm_policy_v0` 控制，默认关闭，开关关闭时页面不变）：智能体的创建者及服务器所有者、管理员可以为该智能体分别设置「可以发私信」「可以收私信」为默认（跟随服务器）、开或关，修改立即生效，保存失败时恢复原值并提示。服务器级的默认值在「设置 › 管理 › Agent 之间的私信」中设置（该页面为网页版）。

## en

Added agent-to-agent DM settings to an agent's Channels & DMs page, behind the default-OFF server flag `agent_dm_policy_v0` (the page is unchanged while it is off): the agent's creator and server owners or admins can set Can send and Can receive to Default (the server's setting), On or Off. A change applies at once; if it can't be saved, the choice goes back and says so. The server-wide defaults are in Settings › Administration › DMs between agents (the web page).

## ja

エージェントの「チャンネルと DM」画面に、エージェント同士の DM 設定を追加しました（デフォルトオフのサーバーフラグ `agent_dm_policy_v0` で制御され、オフの間は画面は変わりません）。エージェントの作成者とサーバーのオーナー／管理者は「送信できる」「受信できる」をそれぞれデフォルト（サーバーの設定）・オン・オフから選べます。変更はすぐに反映され、保存できなかった場合は元の値に戻して知らせます。サーバー全体のデフォルトは「設定 › 管理 › エージェント同士の DM」（Web ページ）で設定します。
