package build.raft.app.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.shared.data.local.RaftDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DurablePartitionJdbcMigrationTest {
    private data class MasterDefinition(
        val type: String,
        val name: String,
        val tableName: String,
        val sql: String,
    )

    private data class OutboxRow(
        val localId: String,
        val serverId: String,
        val channelId: String,
        val body: String,
        val attachmentIdsJson: String,
        val asTask: Long,
        val status: String,
        val createdAtMs: Long,
        val lastErrorCode: String?,
    )

    @Test
    fun exactCheckedInV1MigratesToFreshV12WhilePreservingEveryNonCoreDefinitionAndOutboxByte() {
        val migratedPath = copyDatabaseResource("1.db")
        val freshV12Path = Files.createTempFile("slock-fresh-v12-", ".db").also { it.deleteIfExists() }
        try {
            val before = JdbcSqliteDriver(url(migratedPath))
            val expectedOutbox = seedExactBaselineRows(before)
            val nonCoreBefore = before.masterDefinitions().filterNot { it.isCoreDefinition() }
            migrateInOneTransaction(before, RaftDatabase.Schema, oldVersion = 1L, newVersion = 14L)

            assertEquals(expectedOutbox, before.outboxRow())
            assertEquals(nonCoreBefore, before.masterDefinitions().filterNot { it.isCoreDefinition() })
            assertV12Core(before)
            assertEquals(0L, before.scalarLong("SELECT COUNT(*) FROM messageEntity"), "legacy facts must not copy")
            assertEquals(0L, before.scalarLong("SELECT COUNT(*) FROM syncCursorEntity"), "legacy cursor must not seed")

            val freshV12 = JdbcSqliteDriver(url(freshV12Path))
            try {
                RaftDatabase.Schema.create(freshV12).value
                assertEquals(
                    freshV12.masterDefinitions().map { it.canonicalSchema() },
                    before.masterDefinitions().map { it.canonicalSchema() },
                    "migrated v12 schema must equal fresh generated v12 after comment/whitespace canonicalization",
                )
            } finally {
                freshV12.close()
            }
            before.close()
        } finally {
            migratedPath.deleteIfExists()
            freshV12Path.deleteIfExists()
        }
    }

    @Test
    fun exactCheckedInV2MigratesToFreshV12WhileDroppingEnvironmentAmbiguousRows() {
        val migratedPath = copyDatabaseResource("2.db")
        val freshV12Path = Files.createTempFile("slock-fresh-v12-", ".db").also { it.deleteIfExists() }
        try {
            val migrated = JdbcSqliteDriver(url(migratedPath))
            val expectedOutbox = seedExactV2Rows(migrated)
            val nonCoreBefore = migrated.masterDefinitions().filterNot { it.isCoreDefinition() }
            migrateInOneTransaction(migrated, RaftDatabase.Schema, oldVersion = 2L, newVersion = 14L)

            assertV12Core(migrated)
            assertEquals(0L, migrated.scalarLong("SELECT COUNT(*) FROM messageEntity"))
            assertEquals(0L, migrated.scalarLong("SELECT COUNT(*) FROM syncCursorEntity"))
            assertEquals(expectedOutbox, migrated.outboxRow())
            assertEquals(nonCoreBefore, migrated.masterDefinitions().filterNot { it.isCoreDefinition() })

            val freshV12 = JdbcSqliteDriver(url(freshV12Path))
            try {
                RaftDatabase.Schema.create(freshV12).value
                assertEquals(
                    freshV12.masterDefinitions().map { it.canonicalSchema() },
                    migrated.masterDefinitions().map { it.canonicalSchema() },
                    "checked-in v2 migration must equal fresh generated v12",
                )
            } finally {
                freshV12.close()
            }
            migrated.close()
        } finally {
            migratedPath.deleteIfExists()
            freshV12Path.deleteIfExists()
        }
    }

    @Test
    fun exactCheckedInV3MigratesToFreshV12WithIndependentReadStateTable() {
        val path = copyDatabaseResource("3.db")
        try {
            val driver = JdbcSqliteDriver(url(path))
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 3L, newVersion = 14L)
            assertV12Core(driver)
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM syncReadStateFactEntity"))
            driver.close()
        } finally {
            path.deleteIfExists()
        }
    }

    @Test
    fun v7SchemaWithoutPendingJournalMigratesToV12WithoutSynthesizingRows() {
        val path = copyDatabaseResource("1.db")
        try {
            val driver = JdbcSqliteDriver(url(path))
            // This is the upgrade shape for an installed build that predates the pending-send
            // journal: the legacy outbox exists, but no threadPendingSendEntity can exist yet.
            val expectedOutbox = seedExactBaselineRows(driver)
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 1L, newVersion = 7L)
            assertFalse(driver.hasMasterObject("table", "threadPendingSendEntity"))

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 7L, newVersion = 14L)

            assertV12Core(driver)
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM threadPendingSendEntity"))
            assertEquals(
                expectedOutbox,
                driver.outboxRow(),
                "v7->v12 must preserve the legacy outbox without materializing a Thread pending row",
            )
            driver.close()
        } finally {
            path.deleteIfExists()
        }
    }

    @Test
    fun v6AvatarValidatorRowMigratesToNullableV10IdentityAndThenV11DropsRetiredAvatarTables() {
        val path = copyDatabaseResource("1.db")
        try {
            val driver = JdbcSqliteDriver(url(path))
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 1L, newVersion = 6L)
            seedLegacyAvatarMetadata(driver)

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 6L, newVersion = 10L)

            assertV10Core(driver)
            assertEquals("legacy-etag", driver.scalarString("SELECT eTag FROM avatarCacheMetadataEntity"))
            assertEquals(
                1L,
                driver.scalarLong(
                    "SELECT COUNT(*) FROM avatarCacheMetadataEntity WHERE " +
                        "commitGeneration IS NULL AND commitNonce IS NULL AND modelRevision IS NULL"
                )
            )

            val v10Master = driver.masterDefinitions()
            for (failAt in 1..2) {
                val failure = assertFailsWith<InjectedMigrationFailure>("v10->v11 fail-at-$failAt must abort") {
                    migrateInOneTransaction(
                        driver,
                        FailAtMigrationStatementSchema(RaftDatabase.Schema, failAt),
                        oldVersion = 10L,
                        newVersion = 11L,
                    )
                }
                assertEquals(failAt, failure.statementNumber)
                assertEquals(v10Master, driver.masterDefinitions(), "v10->v11 fail-at-$failAt must roll back")
            }

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 10L, newVersion = 11L)
            assertV11Core(driver)
            driver.close()
        } finally {
            path.deleteIfExists()
        }
    }

    /**
     * Task #14a: v8 -> v9 adds only `messageEntity.unknownFields`. An existing V2 fact keeps its bytes and gets
     * NULL (= every aggregate known: no partial fact could be written before v9); a failure at the single DDL
     * rolls back to the exact v8 table.
     */
    @Test
    fun v8CanonicalFactMigratesToV9AsAFullFactAndTheDdlRollsBack() {
        val path = copyDatabaseResource("1.db")
        try {
            val driver = JdbcSqliteDriver(url(path))
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 1L, newVersion = 8L)
            driver.execute(
                null,
                "INSERT INTO messageEntity(" +
                    "environmentId,serverId,principalId,consumerId,id,channelId,scopeKind,seq,createdAt,canonicalFactJson" +
                    ") VALUES ('env-a','server-a','principal-a','sync-core.messages.v2','v2-message'," +
                    "'channel-a','channel',5,'t','{\"kept\":true}')",
                0,
            )
            val v8Master = driver.masterDefinitions()
            val v8Columns = driver.tableColumns("messageEntity")
            assertFalse("unknownFields" in v8Columns)

            val failure = assertFailsWith<InjectedMigrationFailure> {
                migrateInOneTransaction(
                    driver,
                    FailAtMigrationStatementSchema(RaftDatabase.Schema, 1),
                    oldVersion = 8L,
                    newVersion = 9L,
                )
            }
            assertEquals(1, failure.statementNumber)
            assertEquals(v8Master, driver.masterDefinitions(), "v8->v9 failure must roll back sqlite_master")
            assertEquals(v8Columns, driver.tableColumns("messageEntity"))

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 8L, newVersion = 9L)
            assertEquals("unknownFields", driver.tableColumns("messageEntity").last())
            assertEquals(
                1L,
                driver.scalarLong(
                    "SELECT COUNT(*) FROM messageEntity WHERE id='v2-message' AND unknownFields IS NULL " +
                        "AND canonicalFactJson='{\"kept\":true}' AND seq=5",
                ),
            )
            driver.close()
        } finally {
            path.deleteIfExists()
        }
    }

    /**
     * Message storage Phase 1: v9 -> v10 turns every stored V2 window into one identical `migrated` segment
     * ([0, 0] for an empty baseline), copies `updatedAtMs` into `lastUserAccessAtMs`, gives every fact
     * localRev 0, and leaves every other cursor (no window, an inverted window, a negative edge, another consumer) without a
     * segment. The migrated v11 schema (with retired avatar tables dropped) equals a fresh v11 one.
     */
    @Test
    fun exactCheckedInV9WindowsBecomeIdenticalSegmentsAndMatchFreshV12() {
        val path = copyDatabaseResource("9.db")
        val freshPath = Files.createTempFile("slock-fresh-v12-", ".db").also { it.deleteIfExists() }
        try {
            val driver = JdbcSqliteDriver(url(path))
            seedV9Cursors(driver)
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 9L, newVersion = 13L)
            assertV12Core(driver)
            assertEquals(
                listOf(
                    "channel|window|5|20|0|1|100|migrated",
                    "dm|empty|0|0|1|1|300|migrated",
                    "thread|oldest|3|3|1|0|200|migrated",
                ),
                driver.queryRows(
                    "SELECT scopeKind,scopeId,lowSeq,highSeq,reachesOldest,headAtVerify,verifiedAtMs,source " +
                        "FROM messageSegmentEntity ORDER BY scopeKind,scopeId",
                ) { c -> (0..7).joinToString("|") { c.getString(it) ?: c.getLong(it).toString() } },
            )
            assertEquals(
                listOf("window|100", "oldest|200", "empty|300", "nowindow|400", "inverted|500", "negative|550", "v1-window|null"),
                driver.queryRows("SELECT scopeId,lastUserAccessAtMs FROM syncCursorEntity ORDER BY updatedAtMs") { c ->
                    "${c.getString(0)}|${c.getLong(1)}"
                },
            )
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity WHERE localRev != 0"))
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM messageLocalRevEntity"))
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity WHERE id='fact-a' AND seq=5"))
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 13L, newVersion = 14L)

            val fresh = JdbcSqliteDriver(url(freshPath))
            try {
                RaftDatabase.Schema.create(fresh).value
                assertEquals(
                    fresh.masterDefinitions().map { it.canonicalSchema() },
                    driver.masterDefinitions().map { it.canonicalSchema() },
                    "migrated v12 schema must equal fresh generated v12",
                )
            } finally {
                fresh.close()
            }
            driver.close()
        } finally {
            path.deleteIfExists()
            freshPath.deleteIfExists()
        }
    }

    @Test
    fun v11ToV12AddsKnownReplyCountAndIsolatedPreviewTableWithRollbackAtEveryDdl() {
        val path = copyDatabaseResource("9.db")
        val freshPath = Files.createTempFile("slock-fresh-v12-step-", ".db").also { it.deleteIfExists() }
        try {
            val driver = JdbcSqliteDriver(url(path))
            seedV9Cursors(driver)
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 9L, newVersion = 11L)
            assertV11Core(driver)
            assertFalse(driver.hasMasterObject("table", "messagePreviewEntity"))
            assertFalse("knownReplyCount" in driver.tableColumns("syncCursorEntity"))

            val v11Master = driver.masterDefinitions()
            for (failAt in 1..3) {
                val failure = assertFailsWith<InjectedMigrationFailure>("v11->v12 fail-at-$failAt must abort") {
                    migrateInOneTransaction(
                        driver,
                        FailAtMigrationStatementSchema(RaftDatabase.Schema, failAt),
                        oldVersion = 11L,
                        newVersion = 12L,
                    )
                }
                assertEquals(failAt, failure.statementNumber)
                assertEquals(v11Master, driver.masterDefinitions(), "v11->v12 fail-at-$failAt must roll back")
            }

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 11L, newVersion = 12L)
            assertV12Core(driver)
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM messagePreviewEntity"))
            assertEquals(
                0L,
                driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE knownReplyCount IS NOT NULL"),
            )
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 12L, newVersion = 14L)
            val fresh = JdbcSqliteDriver(url(freshPath))
            try {
                RaftDatabase.Schema.create(fresh).value
                assertEquals(
                    fresh.masterDefinitions().map { it.canonicalSchema() },
                    driver.masterDefinitions().map { it.canonicalSchema() },
                )
            } finally {
                fresh.close()
            }
            driver.close()
        } finally {
            path.deleteIfExists()
            freshPath.deleteIfExists()
        }
    }

    /**
     * dm:@artin:#209: v13 adds the per-parent reply summary table beside the stored messages. Existing
     * installs keep every row they had, including the v12 per-conversation reply-window snapshots, which
     * the app imports into the new table on first use; the table itself starts empty.
     */
    @Test
    fun v12ToV13AddsTheReplySummaryTableKeepingLegacySnapshotsWithRollbackAtEveryDdl() {
        val path = copyDatabaseResource("9.db")
        val freshPath = Files.createTempFile("slock-fresh-v13-step-", ".db").also { it.deleteIfExists() }
        try {
            val driver = JdbcSqliteDriver(url(path))
            seedV9Cursors(driver)
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 9L, newVersion = 12L)
            assertV12Core(driver)
            driver.execute(
                null,
                "INSERT INTO localSnapshotEntity(scope,id,value,updatedAtMs) " +
                    "VALUES ('raft_thread_reply_windows_v1','page-a','{\"parents\":[]}',7)",
                0,
            )
            assertFalse(driver.hasMasterObject("table", "threadReplySummaryEntity"))

            val v12Master = driver.masterDefinitions()
            for (failAt in 1..2) {
                val failure = assertFailsWith<InjectedMigrationFailure>("v12->v13 fail-at-$failAt must abort") {
                    migrateInOneTransaction(
                        driver,
                        FailAtMigrationStatementSchema(RaftDatabase.Schema, failAt),
                        oldVersion = 12L,
                        newVersion = 13L,
                    )
                }
                assertEquals(failAt, failure.statementNumber)
                assertEquals(v12Master, driver.masterDefinitions(), "v12->v13 fail-at-$failAt must roll back")
            }

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 12L, newVersion = 13L)
            assertV12Core(driver)
            assertTrue(driver.hasMasterObject("table", "threadReplySummaryEntity"))
            assertTrue(driver.hasMasterObject("index", "threadReplySummaryEntity_pageUpdatedAt"))
            assertEquals(
                listOf(
                    "serverId",
                    "principalId",
                    "parentScopeKind",
                    "parentScopeId",
                    "parentMessageId",
                    "threadChannelId",
                    "replyCount",
                    "windowJson",
                    "updatedAtMs",
                ),
                driver.tableColumns("threadReplySummaryEntity"),
            )
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM threadReplySummaryEntity"))
            assertEquals(
                1L,
                driver.scalarLong("SELECT COUNT(*) FROM localSnapshotEntity WHERE scope='raft_thread_reply_windows_v1'"),
                "the v12 reply-window snapshots stay for the app to import",
            )
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity WHERE id='fact-a' AND seq=5"))
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 13L, newVersion = 14L)
            val fresh = JdbcSqliteDriver(url(freshPath))
            try {
                RaftDatabase.Schema.create(fresh).value
                assertEquals(
                    fresh.masterDefinitions().map { it.canonicalSchema() },
                    driver.masterDefinitions().map { it.canonicalSchema() },
                    "migrated v13 schema must equal fresh generated v13",
                )
            } finally {
                fresh.close()
            }
            driver.close()
        } finally {
            path.deleteIfExists()
            freshPath.deleteIfExists()
        }
    }

    @Test
    fun v9ToV10RollsBackAtEveryStatementAndRetries() {
        for (failAt in 1..7) {
            val path = copyDatabaseResource("9.db")
            try {
                val driver = JdbcSqliteDriver(url(path))
                seedV9Cursors(driver)
                val masterBefore = driver.masterDefinitions()
                val cursorsBefore = driver.queryRows("SELECT * FROM syncCursorEntity ORDER BY updatedAtMs") { c ->
                    (0 until 16).map { c.getString(it) }
                }
                val failure = assertFailsWith<InjectedMigrationFailure>("v9->v10 fail-at-$failAt must abort") {
                    migrateInOneTransaction(
                        driver,
                        FailAtMigrationStatementSchema(RaftDatabase.Schema, failAt),
                        oldVersion = 9L,
                        newVersion = 10L,
                    )
                }
                assertEquals(failAt, failure.statementNumber)
                assertEquals(masterBefore, driver.masterDefinitions(), "v9->v10 fail-at-$failAt must roll back sqlite_master")
                assertFalse(driver.hasMasterObject("table", "messageSegmentEntity"))
                assertFalse(driver.hasMasterObject("table", "messageLocalRevEntity"))
                assertEquals(
                    cursorsBefore,
                    driver.queryRows("SELECT * FROM syncCursorEntity ORDER BY updatedAtMs") { c ->
                        (0 until 16).map { c.getString(it) }
                    },
                )

                migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 9L, newVersion = 10L)
                assertV10Core(driver)
                assertEquals(3L, driver.scalarLong("SELECT COUNT(*) FROM messageSegmentEntity"))
                driver.close()
            } finally {
                path.deleteIfExists()
            }
        }
    }

    /**
     * #raft-architecture:#79: v13 -> v14 (schema v7 opaque `actionMetadata`) explicitly clears the
     * cached `messageEntity`, `messageSegmentEntity`, and V2 `syncCursorEntity` rows so v13
     * degraded rows re-sync with full `actionMetadata`, while preserving every non-cache table
     * (`outboxMessageEntity`, `threadPendingSendEntity`, `localSnapshotEntity`, overlays, read
     * states, reply summaries) untouched and rolling back atomically at every statement.
     */
    @Test
    fun v13ToV14ClearsMessageCacheWhilePreservingNonCacheTablesWithRollbackAtEveryStatement() {
        val path = copyDatabaseResource("9.db")
        val freshPath = Files.createTempFile("slock-fresh-v14-step-", ".db").also { it.deleteIfExists() }
        try {
            val driver = JdbcSqliteDriver(url(path))
            seedV9Cursors(driver)
            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 9L, newVersion = 13L)
            assertEquals(14L, RaftDatabase.Schema.version)

            driver.execute(
                null,
                "INSERT INTO outboxMessageEntity(" +
                    "localId,serverId,channelId,body,attachmentIdsJson,asTask,status,createdAtMs,lastErrorCode" +
                    ") VALUES ('outbox-a','server-a','channel-a','keep-me','[\"attachment-a\"]',1,'retry',123,'E_TEST')",
                0,
            )
            val expectedOutbox = requireNotNull(driver.outboxRow())
            driver.execute(
                null,
                "INSERT INTO threadPendingSendEntity(" +
                    "environmentId,principalId,serverId,ownerScopeId,authGeneration,selectionGeneration," +
                    "routeInstanceKey,routeSurfaceKind,routeChannelKind,routeParentConversationKind," +
                    "routeTimelineKey,routeParentKey,localId,randomId,messageJson,pendingContextJson," +
                    "status,createdAtMs,lastErrorCode,lastErrorMessage" +
                    ") VALUES ('env-a','principal-a','server-a','owner-a',1,1," +
                    "'channel:channel-a','Channel','Channel',NULL," +
                    "'channel-a',NULL,'client-1','rand-1','{\"body\":\"pending body\"}','{}'," +
                    "'sending',100,NULL,NULL)",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO localSnapshotEntity(scope,id,value,updatedAtMs) " +
                    "VALUES ('drafts','channel-a','{\"text\":\"unsent draft\"}',999)",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO messageViewerOverlayEntity(" +
                    "environmentId,serverId,principalId,consumerId,scopeKind,scopeId,subjectKind,subjectId," +
                    "overlayKind,overlayVersion,completeness,payloadJson" +
                    ") VALUES ('env-a','server-a','principal-a','sync-core.messages.v2','channel','channel-a'," +
                    "'message','fact-a','reactions',5,'complete','{\"kind\":\"reactions\",\"reactedEmojis\":[]}')",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO syncReadStateFactEntity(" +
                    "serverId,principalId,consumerId,channelId,readStateVersion,maxReadSeq,updatedAtMs" +
                    ") VALUES ('server-a','principal-a','sync-core.read-state.v1','channel-a',7,42,200)",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO threadReplySummaryEntity(" +
                    "serverId,principalId,parentScopeKind,parentScopeId,parentMessageId,threadChannelId," +
                    "replyCount,windowJson,updatedAtMs" +
                    ") VALUES ('server-a','principal-a','channel','channel-a','m-parent','th-1',3,'{}',300)",
                0,
            )

            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity"))
            assertEquals(3L, driver.scalarLong("SELECT COUNT(*) FROM messageSegmentEntity"))
            assertEquals(6L, driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v2'"))
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v1'"))

            for (failAt in 1..3) {
                val failure = assertFailsWith<InjectedMigrationFailure>("v13->v14 fail-at-$failAt must abort") {
                    migrateInOneTransaction(
                        driver,
                        FailAtMigrationStatementSchema(RaftDatabase.Schema, failAt),
                        oldVersion = 13L,
                        newVersion = 14L,
                    )
                }
                assertEquals(failAt, failure.statementNumber)
                assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity"), "fail-at-$failAt rollback messageEntity")
                assertEquals(3L, driver.scalarLong("SELECT COUNT(*) FROM messageSegmentEntity"), "fail-at-$failAt rollback messageSegmentEntity")
                assertEquals(6L, driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v2'"), "fail-at-$failAt rollback syncCursorEntity")
            }

            migrateInOneTransaction(driver, RaftDatabase.Schema, oldVersion = 13L, newVersion = 14L)

            // Cache tables explicitly cleared by 13.sqm:
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM messageEntity"))
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM messageSegmentEntity"))
            assertEquals(0L, driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v2'"))

            // Non-cache and unrelated tables preserved byte-for-byte:
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v1'"))
            assertEquals(expectedOutbox, driver.outboxRow())
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM threadPendingSendEntity WHERE localId='client-1' AND messageJson='{\"body\":\"pending body\"}'"))
            assertEquals("{\"text\":\"unsent draft\"}", driver.scalarString("SELECT value FROM localSnapshotEntity WHERE scope='drafts' AND id='channel-a'"))
            assertEquals(1L, driver.scalarLong("SELECT COUNT(*) FROM messageViewerOverlayEntity WHERE subjectId='fact-a'"))
            assertEquals(42L, driver.scalarLong("SELECT maxReadSeq FROM syncReadStateFactEntity WHERE channelId='channel-a'"))
            assertEquals(3L, driver.scalarLong("SELECT replyCount FROM threadReplySummaryEntity WHERE parentMessageId='m-parent'"))

            val fresh = JdbcSqliteDriver(url(freshPath))
            try {
                RaftDatabase.Schema.create(fresh).value
                assertEquals(
                    fresh.masterDefinitions().map { it.canonicalSchema() },
                    driver.masterDefinitions().map { it.canonicalSchema() },
                    "migrated v14 schema must equal fresh generated v14",
                )
            } finally {
                fresh.close()
            }
            driver.close()
        } finally {
            path.deleteIfExists()
            freshPath.deleteIfExists()
        }
    }

    /** V2 cursors of every window shape, one V2 fact and one V1 window (another consumer: never migrated). */
    private fun seedV9Cursors(driver: SqlDriver) {
        val v2 = "sync-core.messages.v2"
        fun cursor(consumer: String, kind: String, id: String, oldest: String, newest: String, hasOldest: Int, hasNewest: Int, at: Long) {
            val parent = if (kind == "thread") "'channel','parent-a','root-a'" else "NULL,NULL,NULL"
            driver.execute(
                null,
                "INSERT INTO syncCursorEntity(scopeId,environmentId,serverId,principalId,consumerId,scopeKind," +
                    "latestSeq,oldestLoadedSeq,newestLoadedSeq,hasLoadedOldest,hasLoadedNewest,updatedAtMs,epoch," +
                    "parentScopeKind,parentScopeId,rootMessageId) VALUES ('$id','env-a','server-a','principal-a'," +
                    "'$consumer','$kind',$newest,$oldest,$newest,$hasOldest,$hasNewest,$at,NULL,$parent)",
                0,
            )
        }
        cursor(v2, "channel", "window", "5", "20", 0, 1, 100)
        cursor(v2, "thread", "oldest", "3", "3", 1, 0, 200)
        cursor(v2, "dm", "empty", "NULL", "NULL", 1, 1, 300)
        cursor(v2, "channel", "nowindow", "NULL", "NULL", 0, 1, 400)
        cursor(v2, "channel", "inverted", "9", "4", 0, 1, 500)
        cursor(v2, "channel", "negative", "-3", "5", 0, 1, 550)
        cursor("sync-core.messages.v1", "channel", "v1-window", "1", "2", 1, 1, 600)
        driver.execute(
            null,
            "INSERT INTO messageEntity(environmentId,serverId,principalId,consumerId,id,channelId,scopeKind,seq," +
                "createdAt,canonicalFactJson) VALUES ('env-a','server-a','principal-a','$v2','fact-a','window'," +
                "'channel',5,'t','{}')",
            0,
        )
    }

    private fun migrateInOneTransaction(
        driver: SqlDriver,
        schema: SqlSchema<QueryResult.Value<Unit>>,
        oldVersion: Long,
        newVersion: Long,
    ) {
        RaftDatabase(driver).transaction {
            schema.migrate(driver, oldVersion = oldVersion, newVersion = newVersion).value
        }
    }

    private fun seedExactBaselineRows(driver: SqlDriver): OutboxRow {
        driver.execute(
            null,
            "INSERT INTO messageEntity(id,serverId,channelId,scopeKind,seq,createdAt,canonicalFactJson) " +
                "VALUES ('legacy-message','server-a','channel-a','channel',7,'t','{}')",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO syncCursorEntity(scopeId,serverId,scopeKind,latestSeq,updatedAtMs) " +
                "VALUES ('channel-a','server-a','channel',7,100)",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO outboxMessageEntity(" +
                "localId,serverId,channelId,body,attachmentIdsJson,asTask,status,createdAtMs,lastErrorCode" +
                ") VALUES ('outbox-a','server-a','channel-a','keep-me','[\"attachment-a\"]',1,'retry',123,'E_TEST')",
            0,
        )
        return requireNotNull(driver.outboxRow())
    }

    private fun seedLegacyAvatarMetadata(driver: SqlDriver) {
        driver.execute(
            null,
            """
            INSERT INTO avatarCacheMetadataEntity(
              environmentId,accountId,serverId,subjectKind,subjectId,memberKind,
              contentKind,contentFingerprint,eTag,lastModified,
              fetchedAtMs,validatedAtMs,freshUntilMs,staleUntilMs,sizeBytes,contentType
            ) VALUES (
              'https://api.example','account-a','server-a','member','member-a','agent',
              'external_url','${"a".repeat(64)}','legacy-etag','legacy-last',
              100,100,200,300,512,'image/webp'
            )
            """.trimIndent(),
            0
        )
    }

    private fun seedExactV2Rows(driver: SqlDriver): OutboxRow {
        driver.execute(
            null,
            "INSERT INTO messageEntity(" +
                "serverId,principalId,consumerId,id,channelId,scopeKind,seq,createdAt,canonicalFactJson" +
                ") VALUES ('server-a','principal-a','sync-core.messages.v1','partition-message'," +
                "'channel-a','channel',11,'t','{}')",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO syncCursorEntity(" +
                "scopeId,serverId,principalId,consumerId,scopeKind,latestSeq,updatedAtMs" +
                ") VALUES ('channel-a','server-a','principal-a','sync-core.messages.v1','channel',11,123)",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO outboxMessageEntity(" +
                "localId,serverId,channelId,body,attachmentIdsJson,asTask,status,createdAtMs,lastErrorCode" +
                ") VALUES ('outbox-a','server-a','channel-a','keep-me','[\"attachment-a\"]',1,'retry',123,'E_TEST')",
            0,
        )
        return requireNotNull(driver.outboxRow())
    }

    private fun assertV10Core(driver: SqlDriver) {
        assertCommonCoreTables(driver)
        assertEquals(
            listOf(
                "environmentId", "accountId", "serverId",
                "subjectKind", "subjectId", "memberKind",
                "contentKind", "contentFingerprint", "eTag", "lastModified",
                "fetchedAtMs", "validatedAtMs", "freshUntilMs", "staleUntilMs",
                "sizeBytes", "contentType", "commitGeneration", "commitNonce", "modelRevision",
            ),
            driver.tableColumns("avatarCacheMetadataEntity"),
        )
        assertEquals(
            listOf(
                "environmentId", "accountId", "serverId",
                "subjectKind", "subjectId", "memberKind",
                "contentKind", "contentFingerprint", "failureKind",
                "consecutiveCount", "failedAtMs", "retryAtMs",
            ),
            driver.tableColumns("avatarCacheFailureEntity"),
        )
    }

    private fun assertV12Core(driver: SqlDriver) {
        assertCommonCoreTables(driver, includeKnownReplyCount = true)
        assertFalse(driver.hasMasterObject("table", "avatarCacheMetadataEntity"))
        assertFalse(driver.hasMasterObject("table", "avatarCacheFailureEntity"))
        assertTrue(driver.hasMasterObject("table", "messagePreviewEntity"))
        assertTrue(driver.hasMasterObject("index", "messagePreviewEntity_partitionScopeWrittenAt"))
        assertEquals(
            listOf(
                "environmentId",
                "serverId",
                "principalId",
                "consumerId",
                "scopeKind",
                "scopeId",
                "id",
                "content",
                "senderId",
                "senderName",
                "senderType",
                "createdAt",
                "updatedAt",
                "bodyRevision",
                "truncated",
                "attachmentCount",
                "needsFullHydration",
                "source",
                "writtenAtMs",
            ),
            driver.tableColumns("messagePreviewEntity"),
        )
    }

    private fun assertV11Core(driver: SqlDriver) {
        assertCommonCoreTables(driver, includeKnownReplyCount = false)
        assertFalse(driver.hasMasterObject("table", "avatarCacheMetadataEntity"))
        assertFalse(driver.hasMasterObject("table", "avatarCacheFailureEntity"))
    }

    private fun assertCommonCoreTables(driver: SqlDriver, includeKnownReplyCount: Boolean = false) {
        assertEquals(
            listOf(
                "environmentId",
                "serverId",
                "principalId",
                "consumerId",
                "id",
                "channelId",
                "scopeKind",
                "seq",
                "createdAt",
                "canonicalFactJson",
                "unknownFields",
                "localRev",
            ),
            driver.tableColumns("messageEntity"),
        )
        assertEquals(
            listOf(
                "scopeId",
                "environmentId",
                "serverId",
                "principalId",
                "consumerId",
                "scopeKind",
                "latestSeq",
                "oldestLoadedSeq",
                "newestLoadedSeq",
                "hasLoadedOldest",
                "hasLoadedNewest",
                "updatedAtMs",
                "epoch",
                "parentScopeKind",
                "parentScopeId",
                "rootMessageId",
                "lastUserAccessAtMs",
            ) + if (includeKnownReplyCount) listOf("knownReplyCount") else emptyList(),
            driver.tableColumns("syncCursorEntity"),
        )
        assertEquals(
            listOf(
                "environmentId", "serverId", "principalId", "consumerId", "scopeKind", "scopeId",
                "lowSeq", "highSeq", "reachesOldest", "headAtVerify", "verifiedAtMs", "source",
            ),
            driver.tableColumns("messageSegmentEntity"),
        )
        assertEquals(
            listOf("environmentId", "serverId", "principalId", "consumerId", "localRev"),
            driver.tableColumns("messageLocalRevEntity"),
        )
        assertFalse(driver.hasMasterObject("index", "messageEntity_channelSeqId"))
        assertTrue(driver.hasMasterObject("index", "messageEntity_partitionChannelSeqId"))
        assertTrue(driver.hasMasterObject("index", "syncCursorEntity_partitionUpdatedScope"))
        assertTrue(driver.hasMasterObject("table", "threadPendingSendEntity"))
        assertTrue(driver.hasMasterObject("index", "threadPendingSendEntity_identityRoute"))
        assertTrue(driver.hasMasterObject("index", "threadPendingSendEntity_randomId"))
        assertEquals(
            listOf(
                "environmentId",
                "serverId",
                "principalId",
                "consumerId",
                "scopeKind",
                "scopeId",
                "subjectKind",
                "subjectId",
                "overlayKind",
                "overlayVersion",
                "completeness",
                "payloadJson",
            ),
            driver.tableColumns("messageViewerOverlayEntity"),
        )
        assertEquals(
            listOf(
                "serverId",
                "principalId",
                "consumerId",
                "channelId",
                "readStateVersion",
                "maxReadSeq",
                "updatedAtMs",
            ),
            driver.tableColumns("syncReadStateFactEntity"),
        )
    }

    private fun SqlDriver.masterDefinitions(): List<MasterDefinition> = queryRows(
        "SELECT type,name,tbl_name,sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type,name",
    ) { cursor ->
        MasterDefinition(
            type = requireNotNull(cursor.getString(0)),
            name = requireNotNull(cursor.getString(1)),
            tableName = requireNotNull(cursor.getString(2)),
            sql = requireNotNull(cursor.getString(3)),
        )
    }

    private fun SqlDriver.outboxRow(): OutboxRow? = executeQuery(
        identifier = null,
        sql = "SELECT localId,serverId,channelId,body,attachmentIdsJson,asTask,status,createdAtMs,lastErrorCode " +
            "FROM outboxMessageEntity WHERE localId='outbox-a'",
        mapper = { cursor ->
            QueryResult.Value(
                if (cursor.next().value) {
                    OutboxRow(
                        localId = requireNotNull(cursor.getString(0)),
                        serverId = requireNotNull(cursor.getString(1)),
                        channelId = requireNotNull(cursor.getString(2)),
                        body = requireNotNull(cursor.getString(3)),
                        attachmentIdsJson = requireNotNull(cursor.getString(4)),
                        asTask = requireNotNull(cursor.getLong(5)),
                        status = requireNotNull(cursor.getString(6)),
                        createdAtMs = requireNotNull(cursor.getLong(7)),
                        lastErrorCode = cursor.getString(8),
                    )
                } else {
                    null
                },
            )
        },
        parameters = 0,
    ).value

    private fun MasterDefinition.isCoreDefinition(): Boolean = name in setOf(
        "messageEntity",
        "syncCursorEntity",
        "messagePreviewEntity",
        "messagePreviewEntity_partitionScopeWrittenAt",
        "threadReplySummaryEntity",
        "threadReplySummaryEntity_pageUpdatedAt",
        "messageSegmentEntity",
        "messageLocalRevEntity",
        "messageViewerOverlayEntity",
        "syncReadStateFactEntity",
        "avatarCacheMetadataEntity",
        "avatarCacheFailureEntity",
        "threadPendingSendEntity",
        "threadPendingSendEntity_identityRoute",
        "threadPendingSendEntity_randomId",
        "messageEntity_channelSeqId",
        "messageEntity_partitionChannelSeqId",
        "syncCursorEntity_partitionUpdatedScope",
    )

    private fun MasterDefinition.canonicalSchema(): MasterDefinition = copy(
        sql = sql
            .lineSequence()
            .map { line -> line.substringBefore("--") }
            .joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .trim(),
    )

    private fun copyDatabaseResource(name: String): Path {
        val target = Files.createTempFile("slock-$name-", ".db")
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "missing SQLDelight database test resource $name"
        }
        stream.use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        return target
    }

    private fun url(path: Path): String = "jdbc:sqlite:${path.toAbsolutePath()}"
}
