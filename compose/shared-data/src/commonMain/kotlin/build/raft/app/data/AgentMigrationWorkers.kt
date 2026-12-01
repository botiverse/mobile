package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Worker v1 and agent migration: the move's preflight warning (never a block) naming the parent's
 * running Workers (`botiverse/slock#17536`, `packages/shared/src/agentMigrationWorkers.ts`,
 * `docs/contracts/worker-migration.md`).
 */

/** Batch migration card check name for running Workers (`status = "warn"`, never blocks `ok`). */
@RaftCoreInternalApi const val AGENT_MIGRATION_WORKERS_RUNNING_CHECK: String = "workers_running"

/** Workers named explicitly in the warning line before `and N more`. */
@RaftCoreInternalApi const val AGENT_MIGRATION_RUNNING_WORKERS_NAMED: Int = 5

/** Maximum snapshot age (3 * `WORKERS_SNAPSHOT_LIVE_INTERVAL_MS` = 45 s) to treat Workers as live. */
@RaftCoreInternalApi const val AGENT_MIGRATION_RUNNING_WORKERS_FRESH_MS: Long = 45_000L

/** A running Worker as the migration warning names it: its name (`w1`) and held conversation ref. */
@RaftCoreInternalApi data class AgentMigrationRunningWorker(
    val id: String,
    val conversation: String?,
)

/**
 * The agent's running (or starting) Workers, in snapshot order, from its Computer's last Workers
 * snapshot. Empty when none, or when the snapshot is unknown or older than
 * [AGENT_MIGRATION_RUNNING_WORKERS_FRESH_MS].
 */
@RaftCoreInternalApi fun agentMigrationRunningWorkers(
    agentId: String,
    rows: List<AgentWorkerRow>?,
    receivedAtMillis: Long?,
    nowMillis: Long,
): List<AgentMigrationRunningWorker> {
    if (rows == null || receivedAtMillis == null) return emptyList()
    if (nowMillis - receivedAtMillis > AGENT_MIGRATION_RUNNING_WORKERS_FRESH_MS) return emptyList()
    return rows
        .filter { row ->
            row.agentId.value == agentId &&
                (row.state == AgentWorkerState.Running || row.state == AgentWorkerState.Starting)
        }
        .map { row ->
            val conversation =
                row.objectRef?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.conversations?.firstOrNull { it.mode == WorkerConversationHoldingMode.Full }
                        ?.objectRef?.trim()?.takeIf { it.isNotEmpty() }
                    ?: row.conversations?.firstOrNull()?.objectRef?.trim()?.takeIf { it.isNotEmpty() }
            AgentMigrationRunningWorker(
                id = row.worker,
                conversation = conversation,
            )
        }
}

/**
 * One-line migration preflight warning (mirrors `formatAgentMigrationRunningWorkersWarning` in
 * `packages/shared/src/agentMigrationWorkers.ts`). Returns null when [workers] is empty.
 */
@RaftCoreInternalApi fun formatAgentMigrationRunningWorkersWarning(
    workers: List<AgentMigrationRunningWorker>,
): String? {
    if (workers.isEmpty()) return null
    val named =
        workers.take(AGENT_MIGRATION_RUNNING_WORKERS_NAMED).map { worker ->
            val conversation = worker.conversation?.trim()?.takeIf { it.isNotEmpty() }
            if (conversation != null) "${worker.id} ($conversation)" else worker.id
        }
    val more = workers.size - named.size
    val list = if (more > 0) "${named.joinToString(", ")} and $more more" else named.joinToString(", ")
    val one = workers.size == 1
    val subject = if (one) "1 Worker is" else "${workers.size} Workers are"
    val pronObj = if (one) "it" else "them"
    val pronPoss = if (one) "its" else "their"
    val dirWord = if (one) "its directory" else "their directories"
    val pronSubj = if (one) "it" else "they"
    return "$subject running: $list. Moving ends $pronObj and cuts off $pronPoss unfinished turn; work left in $dirWord and messages $pronSubj had not finished go with the agent to the new Computer."
}

/**
 * Computes the single-move dialog's running-Workers warning line from a `GET /api/agents/:id/workers`
 * snapshot (mirrors `migrationRunningWorkersLine` in `migrationRunningWorkers.ts`).
 */
@RaftCoreInternalApi fun migrationRunningWorkersLine(
    agentId: String,
    snapshot: AgentWorkersReadSnapshot?,
    nowMillis: Long = 0L,
): String? {
    val known = snapshot as? AgentWorkersReadSnapshot.Known ?: return null
    if (known.stale) return null
    val receivedAtMillis = nowMillis - known.ageMs.coerceAtLeast(0L)
    return formatAgentMigrationRunningWorkersWarning(
        agentMigrationRunningWorkers(
            agentId = agentId,
            rows = known.workers,
            receivedAtMillis = receivedAtMillis,
            nowMillis = nowMillis,
        ),
    )
}
