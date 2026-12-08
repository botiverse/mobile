---
type: improved
area: messaging
platforms: [android, ios, desktop]
rollout: full
pull_request: 6629
---

## en
- Reduced unnecessary background sync requests on quiet open conversations by tracking per-conversation realtime heartbeat positions, with a 5-minute periodic self-heal fallback.

## zh-CN
- 实时心跳按当前可见会话跟踪最新序号，减少安静会话因其他频道新消息触发的无效补拉请求，并保留 5 分钟周期性兜底同步。

## zh-TW
- 即時心跳依目前可見對話追蹤最新序號，減少靜止對話因其他頻道新訊息觸發的無效補拉請求，並保留 5 分鐘週期性備援同步。

## ja
- 表示中の会話ごとにリアルタイムハートビートの最新位置を追跡することで、他のチャンネルに新着があっても静かな会話で不要な再同期リクエストが発生しないように改善し、5 分ごとの定期フォールバック同期を維持しました。

## ko
- 현재 표시 중인 대화별로 실시간 하트비트 최신 위치를 추적해 다른 채널의 새 메시지로 인한 불필요한 동기화 요청을 줄였으며, 5분 주기 자가 복구 폴백을 유지했습니다.

## es
- Se redujeron las solicitudes innecesarias de sincronización en conversaciones abiertas sin actividad mediante el seguimiento por conversación en los latidos en tiempo real, manteniendo una comprobación periódica de respaldo cada 5 minutos.

## pt-BR
- Reduzimos solicitações desnecessárias de sincronização em conversas abertas sem atividade ao acompanhar a posição de cada conversa visível nos heartbeats em tempo real, mantendo a verificação periódica de recuperação a cada 5 minutos.

## ru
- Сокращено количество лишних запросов синхронизации в открытых неактивных чатах за счёт отслеживания актуальной позиции для каждой видимой беседы в сигналах heartbeat с периодической резервной проверкой раз в 5 минут.
