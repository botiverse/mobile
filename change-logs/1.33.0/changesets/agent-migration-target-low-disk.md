---
type: improved
area: agents
platforms: [android, ios, desktop]
pull_request: 6151
rollout: full
---

## zh-CN
在迁移智能体时，当目标电脑剩余磁盘空间不足（同时低于 10% 且不足 20 GiB），选单会以醒目的低磁盘警告提示当前可用空间；若服务端因空间不足拒绝迁移，错误提示会清晰说明目标电脑名称、当前可用空间与本次迁移所需空间，帮助及时释放空间或改选其他目标电脑。

## en
When moving an agent, target computers running low on disk space (under both 10% and 20 GiB free) now show a bold low-disk warning with their free space in the picker. If a migration is refused due to insufficient disk space, the error message now explains which computer ran short, how much free space it has, and how much the move requires.

## ja
エージェントの移行先選択リストで、ディスク空き容量が少ないコンピューター（空き 10% 未満かつ 20 GiB 未満）に太字の低容量警告と空き容量を表示するようにしました。空き容量不足で移行が拒否された場合は、対象のコンピューター名・現在の空き容量・移行に必要な容量をエラーメッセージで分かりやすく案内します。
