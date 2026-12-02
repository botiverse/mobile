#import <XCTest/XCTest.h>
#import "../iosApp/Host/HRBridgeModule.h"

/**
 * Verifies that synchronous critical iOS diagnostics (`RaftIosDiagnosticsRecordUnhandledException`
 * and `RaftIosDiagnosticsRecordCriticalSynchronously`) actually flush and fsync to disk before
 * returning, never drop under queue backlog, handle re-entrant owner-queue calls without
 * deadlocking, and bound wait time when the owner queue is wedged (`#wg-mobile-feedback:#351`,
 * `#proj-mobile:#517`).
 *
 * Every case runs against its own fresh `RaftIosDiagnosticsTestRuntime` (isolated serial owner
 * queue, admission state, counters, and temporary log directory) plus deterministic `syncWaitHandler`
 * synchronization where queue contention or timeouts are tested — zero dependency on the live host
 * app's diagnostics backlog and zero wall-clock timing assertions.
 */
@interface RaftIosDiagnosticsSyncTests : XCTestCase
@property (nonatomic, copy, nullable) NSString *tempLogDirectory;
@property (nonatomic, strong, nullable) RaftIosDiagnosticsTestRuntime *runtime;
@end

@implementation RaftIosDiagnosticsSyncTests

- (void)setUp {
    [super setUp];
    self.tempLogDirectory = [NSTemporaryDirectory()
        stringByAppendingPathComponent:[NSString stringWithFormat:@"raft-diag-sync-test-%@",
            NSUUID.UUID.UUIDString.lowercaseString]];
    self.runtime = [[RaftIosDiagnosticsTestRuntime alloc]
        initWithLogDirectoryPath:self.tempLogDirectory
        ordinaryOutstandingLimit:0
                outstandingLimit:0];
}

- (void)tearDown {
    self.runtime.syncWaitHandler = nil;
    [self.runtime drainOwnerQueue];
    self.runtime = nil;
    if (self.tempLogDirectory.length > 0) {
        [[NSFileManager defaultManager] removeItemAtPath:self.tempLogDirectory error:nil];
        self.tempLogDirectory = nil;
    }
    [super tearDown];
}

- (nullable NSDictionary *)readEntryContainingMarker:(NSString *)marker
                                           atLogPath:(NSString *)path
                                      failureMessage:(NSString * _Nullable * _Nullable)failureMessageOut {
    NSError *readError = nil;
    NSString *contents = [NSString stringWithContentsOfFile:path encoding:NSUTF8StringEncoding error:&readError];
    if (readError != nil) {
        if (failureMessageOut != NULL) {
            *failureMessageOut = [NSString stringWithFormat:@"expected active diagnostics log at %@ to be readable immediately: %@", path, readError];
        }
        return nil;
    }
    if (contents.length == 0) {
        return nil;
    }
    NSArray<NSString *> *lines = [contents componentsSeparatedByString:@"\n"];
    for (NSInteger index = (NSInteger)lines.count - 1; index >= 0; index--) {
        NSString *line = lines[(NSUInteger)index];
        if (![line containsString:marker]) {
            continue;
        }
        NSData *data = [line dataUsingEncoding:NSUTF8StringEncoding];
        NSError *jsonError = nil;
        id parsed = [NSJSONSerialization JSONObjectWithData:data options:0 error:&jsonError];
        if (jsonError != nil) {
            if (failureMessageOut != NULL) {
                *failureMessageOut = [NSString stringWithFormat:@"diagnostics line containing %@ was not valid JSON (%@): %@", marker, jsonError, line];
            }
            return nil;
        }
        if ([parsed isKindOfClass:NSDictionary.class]) {
            return (NSDictionary *)parsed;
        }
    }
    return nil;
}

- (nullable NSDictionary *)findEntryContainingMarker:(NSString *)marker atLogPath:(NSString *)path {
    NSString *failureMessage = nil;
    NSDictionary *entry = [self readEntryContainingMarker:marker atLogPath:path failureMessage:&failureMessage];
    XCTAssertNil(failureMessage, @"%@", failureMessage);
    return entry;
}

- (void)testUnhandledExceptionFlushesSynchronouslyToDiskBeforeReturn {
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"IllegalStateException: inner_cause_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.Foo.bar(Foo.kt:42)\nat build.raft.app.Baz.draw(Baz.kt:99)\nmarker=%@", marker];

    BOOL flushed = [self.runtime recordUnhandledExceptionWithPage:@"compose_thread"
                                                             mode:0
                                                           reason:reason
                                                            stack:stack
                                                    timeoutMillis:10000];
    XCTAssertTrue(flushed, @"synchronous unhandled exception write must flush before returning");

    // Immediately read directly from disk without draining the diagnostics owner queue:
    // proves the record is durable before Kotlin/Native calls abort().
    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:self.runtime.activeLogPath];
    XCTAssertNotNil(entry, @"kuikly_unhandled_exception must already be on disk when the recorder returns");
    XCTAssertEqualObjects(entry[@"level"], @"error");
    XCTAssertEqualObjects(entry[@"tag"], @"SlockKuikly");
    XCTAssertEqualObjects(entry[@"event"], @"kuikly_unhandled_exception");
    XCTAssertEqualObjects(entry[@"critical"], @YES);
    XCTAssertEqualObjects(entry[@"mainThread"], @YES);
    NSString *message = entry[@"message"];
    XCTAssertTrue([message containsString:@"page=compose_thread"]);
    XCTAssertTrue([message containsString:reason]);
    XCTAssertTrue([message containsString:@"at build.raft.app.Foo.bar(Foo.kt:42)"]);
}

- (void)testCriticalSynchronousWriteFlushesBeforeReturn {
    NSString *marker = [NSString stringWithFormat:@"critical_sync_%@", NSUUID.UUID.UUIDString];

    BOOL flushed = [self.runtime recordCriticalSynchronouslyWithTag:@"TestFatalSync"
                                                            message:marker
                                                      timeoutMillis:10000];
    XCTAssertTrue(flushed, @"synchronous critical write must flush before returning");

    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:self.runtime.activeLogPath];
    XCTAssertNotNil(entry, @"synchronous critical diagnostics record must be on disk before returning");
    XCTAssertEqualObjects(entry[@"level"], @"error");
    XCTAssertEqualObjects(entry[@"tag"], @"TestFatalSync");
    XCTAssertEqualObjects(entry[@"critical"], @YES);
}

- (void)testUnhandledExceptionSurvivesQueueCongestionPastOutstandingLimit {
    // Use small explicit limits on an isolated runtime so we deterministically saturate BOTH
    // ordinaryOutstandingLimit (4) and outstandingLimit (6) while holding the owner queue, then
    // verify the fatal synchronous record is admitted past both caps and flushed to disk.
    NSString *congestedDir = [self.tempLogDirectory stringByAppendingPathComponent:@"congested"];
    RaftIosDiagnosticsTestRuntime *congestedRuntime = [[RaftIosDiagnosticsTestRuntime alloc]
        initWithLogDirectoryPath:congestedDir
        ordinaryOutstandingLimit:4
                outstandingLimit:6];
    NSString *burstPrefix = [NSString stringWithFormat:@"burst_%@", NSUUID.UUID.UUIDString];
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"RuntimeException: congested_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.Congested.run(Congested.kt:17)\nmarker=%@", marker];

    dispatch_semaphore_t blockerEntered = dispatch_semaphore_create(0);
    dispatch_semaphore_t releaseBlocker = dispatch_semaphore_create(0);
    __block BOOL blockerReleased = NO;
    void (^releaseBlockerOnce)(void) = ^{
        if (!blockerReleased) {
            blockerReleased = YES;
            dispatch_semaphore_signal(releaseBlocker);
        }
    };

    @try {
        [congestedRuntime dispatchOnOwnerQueue:^{
            dispatch_semaphore_signal(blockerEntered);
            dispatch_semaphore_wait(releaseBlocker, dispatch_time(DISPATCH_TIME_NOW, (int64_t)(10 * NSEC_PER_SEC)));
        }];
        long entered = dispatch_semaphore_wait(
            blockerEntered,
            dispatch_time(DISPATCH_TIME_NOW, (int64_t)(10 * NSEC_PER_SEC))
        );
        XCTAssertEqual(entered, 0, @"isolated owner queue blocker must start immediately");
        if (entered != 0) {
            return;
        }

        // Fill ordinary cap (4 accepted, 2 dropped).
        for (NSInteger index = 0; index < 6; index++) {
            uint64_t seq = [congestedRuntime recordWithLevel:@"info"
                                                         tag:@"TestBurst"
                                                     message:[NSString stringWithFormat:@"%@_%ld", burstPrefix, (long)index]
                                               forceCritical:NO];
            if (index < 4) {
                XCTAssertGreaterThan(seq, (uint64_t)0);
            } else {
                XCTAssertEqual(seq, (uint64_t)0);
            }
        }
        XCTAssertEqual(congestedRuntime.outstandingCount, (NSUInteger)4);
        XCTAssertEqual(congestedRuntime.droppedOrdinaryCount, (uint64_t)2);

        // Fill total/critical cap (2 more accepted -> 6/6, 2 dropped).
        for (NSInteger index = 0; index < 4; index++) {
            uint64_t seq = [congestedRuntime recordWithLevel:@"error"
                                                         tag:@"TestBurstCritical"
                                                     message:[NSString stringWithFormat:@"%@_crit_%ld", burstPrefix, (long)index]
                                               forceCritical:YES];
            if (index < 2) {
                XCTAssertGreaterThan(seq, (uint64_t)0);
            } else {
                XCTAssertEqual(seq, (uint64_t)0);
            }
        }
        XCTAssertEqual(congestedRuntime.outstandingCount, (NSUInteger)6);
        XCTAssertEqual(congestedRuntime.droppedCriticalCount, (uint64_t)2);

        uint64_t acceptedCriticalBefore = congestedRuntime.acceptedCriticalCount;
        __block NSUInteger outstandingAtSyncWait = 0;
        __block uint64_t acceptedCriticalAtSyncWait = 0;
        __block int64_t observedBudgetMs = -1;
        congestedRuntime.syncWaitHandler = ^BOOL(dispatch_semaphore_t completion, int64_t timeoutMillis) {
            // Runs right after admission + dispatch_async while the blocker still holds the queue.
            observedBudgetMs = timeoutMillis;
            outstandingAtSyncWait = congestedRuntime.outstandingCount;
            acceptedCriticalAtSyncWait = congestedRuntime.acceptedCriticalCount;
            releaseBlockerOnce();
            return dispatch_semaphore_wait(
                completion,
                dispatch_time(DISPATCH_TIME_NOW, (int64_t)(10 * NSEC_PER_SEC))
            ) == 0;
        };

        BOOL flushed = [congestedRuntime recordUnhandledExceptionWithPage:@"compose_thread"
                                                                     mode:0
                                                                   reason:reason
                                                                    stack:stack
                                                            timeoutMillis:0];
        XCTAssertTrue(flushed, @"fatal unhandled exception must flush once the congested queue drains");
        XCTAssertEqual(observedBudgetMs, (int64_t)2000, @"default sync wait budget must remain 2000 ms");
        XCTAssertEqual(outstandingAtSyncWait, (NSUInteger)7, @"fatal record must be admitted past outstandingLimit");
        XCTAssertEqual(acceptedCriticalAtSyncWait, acceptedCriticalBefore + 1);

        NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:congestedRuntime.activeLogPath];
        XCTAssertNotNil(entry, @"fatal unhandled exception must not be dropped when the async queue is saturated");
        XCTAssertEqualObjects(entry[@"event"], @"kuikly_unhandled_exception");
        XCTAssertEqualObjects(entry[@"critical"], @YES);
        XCTAssertEqualObjects(entry[@"droppedOrdinary"], @2);
        XCTAssertEqualObjects(entry[@"droppedCritical"], @2);
    } @finally {
        congestedRuntime.syncWaitHandler = nil;
        releaseBlockerOnce();
        [congestedRuntime drainOwnerQueue];
    }
}

- (void)testReentrantSynchronousWriteOnOwnerQueueDoesNotDeadlock {
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"IllegalArgumentException: reentrant_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.OwnerQueue.boom(OwnerQueue.kt:8)\nmarker=%@", marker];

    // If the re-entrant call wrongly took the async + semaphore-wait path, it would invoke
    // syncWaitHandler (and deadlock/timeout behind this very block). Proving syncWaitHandler is
    // never called AND the entry is already on disk before return verifies inline execution
    // deterministically with zero wall-clock assertions.
    __block BOOL waitHandlerInvoked = NO;
    self.runtime.syncWaitHandler = ^BOOL(__unused dispatch_semaphore_t completion, __unused int64_t timeoutMillis) {
        waitHandlerInvoked = YES;
        return NO;
    };

    XCTestExpectation *done = [self expectationWithDescription:@"re-entrant write completes inline on owner queue"];
    __block BOOL flushedInline = NO;
    __block NSDictionary *entryAtReturn = nil;
    __block NSString *readFailure = nil;
    NSString *logPath = self.runtime.activeLogPath;
    RaftIosDiagnosticsTestRuntime *runtime = self.runtime;
    [runtime dispatchOnOwnerQueue:^{
        flushedInline = [runtime recordUnhandledExceptionWithPage:@"owner_queue"
                                                             mode:0
                                                           reason:reason
                                                            stack:stack
                                                    timeoutMillis:0];
        NSString *failure = nil;
        entryAtReturn = [self readEntryContainingMarker:marker atLogPath:logPath failureMessage:&failure];
        readFailure = failure;
        [done fulfill];
    }];

    [self waitForExpectations:@[done] timeout:10.0];

    XCTAssertNil(readFailure, @"%@", readFailure);
    XCTAssertFalse(waitHandlerInvoked, @"re-entrant write on owner queue must flush inline without waiting on a semaphore");
    XCTAssertTrue(flushedInline, @"re-entrant synchronous write must report YES");
    XCTAssertNotNil(entryAtReturn, @"the entry must already be on disk when the re-entrant write returns");
    XCTAssertEqualObjects(entryAtReturn[@"event"], @"kuikly_unhandled_exception");
    XCTAssertEqualObjects(entryAtReturn[@"critical"], @YES);
}

- (void)testBoundedTimeoutReturnsCleanlyWhenOwnerQueueIsBlocked {
    NSString *marker = [NSString stringWithFormat:@"timeout_probe_%@", NSUUID.UUID.UUIDString];
    NSString *defaultMarker = [NSString stringWithFormat:@"timeout_default_%@", NSUUID.UUID.UUIDString];
    NSString *afterMarker = [NSString stringWithFormat:@"after_release_%@", NSUUID.UUID.UUIDString];
    dispatch_semaphore_t ownerEntered = dispatch_semaphore_create(0);
    dispatch_semaphore_t releaseOwner = dispatch_semaphore_create(0);
    __block BOOL ownerReleased = NO;
    void (^releaseOwnerOnce)(void) = ^{
        if (!ownerReleased) {
            ownerReleased = YES;
            dispatch_semaphore_signal(releaseOwner);
        }
    };

    @try {
        [self.runtime dispatchOnOwnerQueue:^{
            dispatch_semaphore_signal(ownerEntered);
            dispatch_semaphore_wait(releaseOwner, dispatch_time(DISPATCH_TIME_NOW, (int64_t)(10 * NSEC_PER_SEC)));
        }];

        long blockerStarted = dispatch_semaphore_wait(
            ownerEntered,
            dispatch_time(DISPATCH_TIME_NOW, (int64_t)(10 * NSEC_PER_SEC))
        );
        XCTAssertEqual(blockerStarted, 0, @"isolated owner queue blocker must start immediately");
        if (blockerStarted != 0) {
            return;
        }

        // Observe the exact timeout budget requested and prove completion is genuinely unsignaled
        // while the owner queue is blocked, then simulate timeout immediately without wall-clock sleep.
        __block int64_t observedTimeoutMs = -1;
        __block BOOL signaledWhileBlocked = YES;
        self.runtime.syncWaitHandler = ^BOOL(dispatch_semaphore_t completion, int64_t timeoutMillis) {
            observedTimeoutMs = timeoutMillis;
            signaledWhileBlocked = (dispatch_semaphore_wait(completion, DISPATCH_TIME_NOW) == 0);
            return NO;
        };

        BOOL flushed = [self.runtime recordCriticalSynchronouslyWithTag:@"TestTimeout"
                                                                message:marker
                                                          timeoutMillis:80];
        XCTAssertFalse(flushed, @"synchronous write must return NO when the owner queue stays blocked past timeout");
        XCTAssertEqual(observedTimeoutMs, (int64_t)80, @"explicit timeout budget must be forwarded to the wait seam");
        XCTAssertFalse(signaledWhileBlocked, @"completion semaphore must remain unsignaled while owner queue is blocked");

        // Verify <= 0 falls back to the 2000 ms production timeout budget.
        observedTimeoutMs = -1;
        signaledWhileBlocked = YES;
        BOOL defaultFlushed = [self.runtime recordCriticalSynchronouslyWithTag:@"TestTimeout"
                                                                       message:defaultMarker
                                                                 timeoutMillis:0];
        XCTAssertFalse(defaultFlushed);
        XCTAssertEqual(observedTimeoutMs, (int64_t)2000, @"non-positive timeout must use the 2000 ms production budget");
        XCTAssertFalse(signaledWhileBlocked);

        // Restore real semaphore wait and release the blocker: verify all previously queued writes
        // plus a follow-up synchronous write complete cleanly and land on disk.
        self.runtime.syncWaitHandler = nil;
        releaseOwnerOnce();

        BOOL recovered = [self.runtime recordCriticalSynchronouslyWithTag:@"TestTimeout"
                                                                  message:afterMarker
                                                            timeoutMillis:10000];
        XCTAssertTrue(recovered, @"subsequent synchronous write must succeed once owner queue unblocks");
        NSString *logPath = self.runtime.activeLogPath;
        XCTAssertNotNil([self findEntryContainingMarker:marker atLogPath:logPath]);
        XCTAssertNotNil([self findEntryContainingMarker:defaultMarker atLogPath:logPath]);
        XCTAssertNotNil([self findEntryContainingMarker:afterMarker atLogPath:logPath]);
    } @finally {
        self.runtime.syncWaitHandler = nil;
        releaseOwnerOnce();
    }
}

@end
