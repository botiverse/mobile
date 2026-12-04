---
type: added
area: agents
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN
- Agent 资料页新增「状态历史读取权限」分区，并补充设置 > 管理中的服务器级「Agent 状态历史」授权列表与读取记录管理：服务器所有者与管理员可查看当前授权与读取记录、添加读取方或新建授权并撤销；Agent 创建者仅在其 Agent 资料页存在授权或读取记录时看到该分区并可执行撤销；普通成员与访客不会发出请求也不会看到该分区，403 自动隐藏，异常响应仅在分区内展示重试提示而不影响主页面。

## en
- Added Agent state-history read grants management on the Agent profile ("State history access") and the native Settings > Administration server-wide grants and read log section ("Agent state history"): server owners and admins can view active grants and paginated read logs, add a reader or create a new reader-to-target grant, and revoke access; an agent's human creator can view and revoke on their agent's profile when grants or reads exist; other members and Guests make no requests and see nothing, 403 responses hide the section cleanly, and malformed responses show a section-scoped retry banner without breaking the surrounding screen.

## ja
- Agent プロフィールに「状態履歴の閲覧権限」セクションを追加し、設定 > 管理向けのサーバー全体の「Agent の状態履歴」許可一覧・読み取りログ管理を実装しました。サーバーのオーナーと管理者は有効な許可やページング対応の読み取りログを確認し、読み取り元の追加・新しい許可の作成・取り消しができます。Agent の作成者は許可または読み取りログが存在する場合のみプロフィール上で確認と取り消しを行えます。その他のメンバーやゲストには表示されずリクエストも送信されません。403 応答ではセクションを非表示にし、不正な応答でも画面全体に影響せずセクション内のみ再試行バナーを表示します。
