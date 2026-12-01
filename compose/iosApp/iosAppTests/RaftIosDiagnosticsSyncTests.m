#import <XCTest/XCTest.h>
#import <QuartzCore/QuartzCore.h>
#import "../iosApp/Host/HRBridgeModule.h"

/**
 * Verifies that synchronous critical iOS diagnostics (`RaftIosDiagnosticsRecordUnhandledException`
 * and `RaftIosDiagnosticsRecordCriticalSynchronously`) actually flush and fsync to disk before
 * returning, never drop under queue backlog, handle re-entrant owner-queue calls without
 * deadlocking, and bound wait time when the owner queue is wedged (`#wg-mobile-feedback:#351`).
 */
@interface RaftIosDiagnosticsSyncTests : XCTestCase
@end

@implementation RaftIosDiagnosticsSyncTests

- (nullable NSDictionary *)findEntryContainingMarker:(NSString *)marker atLogPath:(NSString *)path {
    NSError *readError = nil;
    NSString *contents = [NSString stringWithContentsOfFile:path encoding:NSUTF8StringEncoding error:&readError];
    XCTAssertNil(readError, @"expected active diagnostics log at %@ to be readable immediately", path);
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
        XCTAssertNil(jsonError, @"diagnostics line containing %@ was not valid JSON: %@", marker, line);
        if ([parsed isKindOfClass:NSDictionary.class]) {
            return (NSDictionary *)parsed;
        }
    }
    return nil;
}

- (void)testUnhandledExceptionFlushesSynchronouslyToDiskBeforeReturn {
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"IllegalStateException: inner_cause_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.Foo.bar(Foo.kt:42)\nat build.raft.app.Baz.draw(Baz.kt:99)\nmarker=%@", marker];

    RaftIosDiagnosticsRecordUnhandledException(@"compose_thread", 0, reason, stack);

    // Immediately read directly from disk without draining the diagnostics owner queue:
    // proves the record is durable before Kotlin/Native calls abort().
    NSString *logPath = RaftIosDiagnosticsActiveLogPath();
    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:logPath];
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

    RaftIosDiagnosticsRecordCriticalSynchronously(@"TestFatalSync", marker);

    NSString *logPath = RaftIosDiagnosticsActiveLogPath();
    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:logPath];
    XCTAssertNotNil(entry, @"synchronous critical diagnostics record must be on disk before returning");
    XCTAssertEqualObjects(entry[@"level"], @"error");
    XCTAssertEqualObjects(entry[@"tag"], @"TestFatalSync");
    XCTAssertEqualObjects(entry[@"critical"], @YES);
}

- (void)testUnhandledExceptionSurvivesQueueCongestionPastOutstandingLimit {
    NSString *burstPrefix = [NSString stringWithFormat:@"burst_%@", NSUUID.UUID.UUIDString];
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"RuntimeException: congested_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.Congested.run(Congested.kt:17)\nmarker=%@", marker];

    // Exceed both RaftDiagnosticsOrdinaryOutstandingLimit (496) and RaftDiagnosticsOutstandingLimit (512).
    for (NSInteger index = 0; index < 600; index++) {
        RaftIosDiagnosticsRecord(
            @"info",
            @"TestBurst",
            [NSString stringWithFormat:@"%@_%ld", burstPrefix, (long)index]
        );
    }

    CFTimeInterval start = CACurrentMediaTime();
    RaftIosDiagnosticsRecordUnhandledException(@"compose_thread", 0, reason, stack);
    CFTimeInterval elapsedSeconds = CACurrentMediaTime() - start;

    NSString *logPath = RaftIosDiagnosticsActiveLogPath();
    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:logPath];
    XCTAssertNotNil(entry, @"fatal unhandled exception must not be dropped when the async queue is saturated");
    XCTAssertEqualObjects(entry[@"event"], @"kuikly_unhandled_exception");
    XCTAssertEqualObjects(entry[@"critical"], @YES);
    XCTAssertLessThan(elapsedSeconds, 2.0, @"congested flush should complete within the 2s sync budget (took %.3fs)", elapsedSeconds);
}

- (void)testReentrantSynchronousWriteOnOwnerQueueDoesNotDeadlock {
    NSString *marker = NSUUID.UUID.UUIDString;
    NSString *reason = [NSString stringWithFormat:@"IllegalArgumentException: reentrant_%@", marker];
    NSString *stack = [NSString stringWithFormat:@"at build.raft.app.OwnerQueue.boom(OwnerQueue.kt:8)\nmarker=%@", marker];

    // The block is queued behind whatever is already on the owner queue (launch and auth logging,
    // and the 600-entry burst testUnhandledExceptionSurvivesQueueCongestionPastOutstandingLimit
    // leaves). On a loaded CI simulator that backlog took longer than 2 s to drain (release/1.33.0
    // run 46601639511, job 142532289491: the block had not run, entry nil), the same as #6258 saw
    // for the blocked-queue case. When the block starts is a precondition, not what is under test:
    // wait for it generously. What is under test is timed from inside the block: once on the owner
    // queue, the re-entrant synchronous write returns inline (no deadlock: a dispatch_sync onto its
    // own queue would never return, and a timed wait would give up after its budget with the entry
    // still queued behind this very block, so not on disk) with the entry on disk before it returns.
    // The entry being on disk at return is what tells the inline path from the timed wait; the
    // elapsed time only bounds it loosely, since the inline write includes an fsync, which took
    // 2.3 s on a loaded CI simulator (main run 46671171551).
    XCTestExpectation *done = [self expectationWithDescription:@"re-entrant write completes on owner queue"];
    __block CFTimeInterval writeSeconds = -1;
    __block NSDictionary *entryAtReturn = nil;
    NSString *logPath = RaftIosDiagnosticsActiveLogPath();
    RaftIosDiagnosticsDispatchOnOwnerQueueForTesting(^{
        CFTimeInterval start = CACurrentMediaTime();
        RaftIosDiagnosticsRecordUnhandledException(@"owner_queue", 0, reason, stack);
        writeSeconds = CACurrentMediaTime() - start;
        entryAtReturn = [self findEntryContainingMarker:marker atLogPath:logPath];
        [done fulfill];
    });

    [self waitForExpectations:@[done] timeout:30.0];

    XCTAssertGreaterThanOrEqual(writeSeconds, 0, @"the re-entrant write ran on the owner queue");
    XCTAssertLessThan(writeSeconds, 10.0, @"the re-entrant write on the owner queue returned (took %.3fs)", writeSeconds);
    XCTAssertNotNil(entryAtReturn, @"the entry was on disk when the re-entrant write returned on the owner queue");
    NSDictionary *entry = [self findEntryContainingMarker:marker atLogPath:logPath];
    XCTAssertNotNil(entry, @"re-entrant synchronous write on the owner queue must flush inline without deadlocking");
    XCTAssertEqualObjects(entry[@"event"], @"kuikly_unhandled_exception");
    XCTAssertEqualObjects(entry[@"critical"], @YES);
}

- (void)testBoundedTimeoutReturnsCleanlyWhenOwnerQueueIsBlocked {
    NSString *marker = [NSString stringWithFormat:@"timeout_probe_%@", NSUUID.UUID.UUIDString];
    dispatch_semaphore_t ownerEntered = dispatch_semaphore_create(0);
    dispatch_semaphore_t releaseOwner = dispatch_semaphore_create(0);

    RaftIosDiagnosticsDispatchOnOwnerQueueForTesting(^{
        dispatch_semaphore_signal(ownerEntered);
        dispatch_semaphore_wait(releaseOwner, dispatch_time(DISPATCH_TIME_NOW, (int64_t)(5 * NSEC_PER_SEC)));
    });

    // The blocker is queued behind whatever the host app has already logged (launch, auth restore),
    // and on a loaded CI simulator that backlog took longer than 2 s to drain (run 46579011783:
    // the blocker had not started yet, so the case failed before the timeout under test ran). Its
    // start is a precondition, not the bound under test: wait for it generously, and stop the case
    // if it never starts rather than measuring a timeout against a queue it is not blocking.
    long blockerStarted = dispatch_semaphore_wait(
        ownerEntered,
        dispatch_time(DISPATCH_TIME_NOW, (int64_t)(30 * NSEC_PER_SEC))
    );
    if (blockerStarted != 0) {
        dispatch_semaphore_signal(releaseOwner);
        XCTFail(@"owner queue blocker did not start within 30 s");
        return;
    }

    CFTimeInterval start = CACurrentMediaTime();
    BOOL flushed = RaftIosDiagnosticsRecordCriticalSynchronouslyWithTimeoutForTesting(@"TestTimeout", marker, 80);
    CFTimeInterval elapsedSeconds = CACurrentMediaTime() - start;

    // Release the blocker so the queued work finishes cleanly before test teardown.
    dispatch_semaphore_signal(releaseOwner);

    XCTAssertFalse(flushed, @"synchronous write must return NO when the owner queue stays blocked past timeout");
    XCTAssertGreaterThanOrEqual(elapsedSeconds, 0.05, @"synchronous write returned earlier than the configured timeout");
    XCTAssertLessThan(elapsedSeconds, 1.5, @"synchronous write must bound its wait so termination never hangs (took %.3fs)", elapsedSeconds);

    // Drain owner queue with a follow-up synchronous probe to confirm the previously queued
    // record still finishes cleanly after the blocker releases (and leaves queue state healthy).
    // Recovery is what this checks, not speed: the budget only bounds a wedged queue.
    NSString *afterMarker = [NSString stringWithFormat:@"after_release_%@", NSUUID.UUID.UUIDString];
    BOOL recovered = RaftIosDiagnosticsRecordCriticalSynchronouslyWithTimeoutForTesting(@"TestTimeout", afterMarker, 10000);
    XCTAssertTrue(recovered, @"subsequent synchronous write must succeed once owner queue unblocks");
    NSString *logPath = RaftIosDiagnosticsActiveLogPath();
    XCTAssertNotNil([self findEntryContainingMarker:marker atLogPath:logPath]);
    XCTAssertNotNil([self findEntryContainingMarker:afterMarker atLogPath:logPath]);
}

@end
