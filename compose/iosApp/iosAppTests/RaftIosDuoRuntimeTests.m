#import <XCTest/XCTest.h>
#import "../iosApp/Cmp/RaftIosDuoGeometry.h"
#import "../iosApp/Cmp/RaftPageViewController.h"

@interface RaftPageViewController (RaftIosDuoVerticalBarRehostingTesting)
- (void)raftVerticalBarEdgeTraitsDidChange;
@end

@protocol RaftIosDuoTestNavigationHost <NSObject>
- (instancetype)initWithRootViewController:(UIViewController *)rootViewController;
@property (nonatomic, readonly) UINavigationController *hostedNavigationController;
@end

@protocol RaftIosDuoTestTabBarController <NSObject>
+ (UIViewController<RaftIosDuoTestTabBarController> *)raftMakeForTestingWithContentController:
    (UIViewController *)contentController;
@property (nonatomic, strong, nullable) NSNumber *raftSideColumnActiveOverride;
@end

@interface RaftIosDuoRecordingSideActionHost : NSObject
@property (nonatomic, assign) NSUInteger refreshCount;
- (void)refreshForCurrentVerticalBar;
@end

@implementation RaftIosDuoRecordingSideActionHost
- (void)refreshForCurrentVerticalBar {
    self.refreshCount += 1;
}
@end

// A view that answers the iOS 27 `reservedRegionsOfKind:options:` selector with an array it owns,
// as UIKit does on iOS 27.2.
@interface RaftIosDuoRuntimeFakeView : UIView
@property (nonatomic, strong) NSArray *regions;
@end

@implementation RaftIosDuoRuntimeFakeView
- (NSArray *)reservedRegionsOfKind:(id)kind options:(NSUInteger)options {
    return self.regions;
}
@end

@interface RaftIosDuoRuntimeTests : XCTestCase
@end

@implementation RaftIosDuoRuntimeTests

- (void)drainMainQueueUntil:(BOOL (^)(void))condition timeout:(NSTimeInterval)timeout {
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:timeout];
    while (!condition() && [deadline timeIntervalSinceNow] > 0) {
        [[NSRunLoop mainRunLoop] runMode:NSDefaultRunLoopMode
                              beforeDate:[NSDate dateWithTimeIntervalSinceNow:0.01]];
    }
    // Drain one extra main-queue turn so any trailing coalesced block also finishes.
    XCTestExpectation *settled = [self expectationWithDescription:@"main queue settled"];
    dispatch_async(dispatch_get_main_queue(), ^{
        [settled fulfill];
    });
    [self waitForExpectations:@[ settled ] timeout:timeout];
}

- (void)makeVerticalBarHost:(UIViewController<RaftIosDuoTestNavigationHost> * _Nullable * _Nonnull)outHost
                  shellPage:(RaftPageViewController * _Nullable * _Nonnull)outShellPage
                     tabBar:(UIViewController<RaftIosDuoTestTabBarController> * _Nullable * _Nonnull)outTabBar
                     window:(UIWindow * _Nullable * _Nonnull)outWindow
          initialSideColumn:(BOOL)initialSideColumn {
    Class hostClass = NSClassFromString(@"iosApp.RaftIosNavigationHostViewController");
    Class tabBarClass = NSClassFromString(@"iosApp.RaftIosTabBarController");
    XCTAssertNotNil(hostClass, @"iosApp.RaftIosNavigationHostViewController must be linked into the host app");
    XCTAssertNotNil(tabBarClass, @"iosApp.RaftIosTabBarController must be linked into the host app");
    if (hostClass == Nil || tabBarClass == Nil) {
        return;
    }

    RaftPageViewController *shellPage =
        [[RaftPageViewController alloc] initWithPageName:@"compose_slock_app_shell" pageData:@{}];
    UIViewController<RaftIosDuoTestTabBarController> *tabBar =
        [(Class<RaftIosDuoTestTabBarController>)tabBarClass
            raftMakeForTestingWithContentController:[UIViewController new]];
    tabBar.raftSideColumnActiveOverride = @(initialSideColumn);
    [shellPage raftAttachContentController:tabBar
                                 sendEvent:^(__unused NSString *event, __unused NSDictionary *data) {}];

    UIViewController<RaftIosDuoTestNavigationHost> *host =
        (UIViewController<RaftIosDuoTestNavigationHost> *)
        [(id<RaftIosDuoTestNavigationHost>)[hostClass alloc] initWithRootViewController:shellPage];
    // Hidden window keeps `view.window != nil` without stealing key-window focus or touching the
    // simulator's keyboard/first-responder state for later tests.
    UIWindowScene *scene = nil;
    for (UIScene *connected in UIApplication.sharedApplication.connectedScenes) {
        if ([connected isKindOfClass:UIWindowScene.class]) {
            scene = (UIWindowScene *)connected;
            break;
        }
    }
    UIWindow *window = nil;
    if (scene != nil) {
        window = [[UIWindow alloc] initWithWindowScene:scene];
    } else {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
        window = [[UIWindow alloc] initWithFrame:CGRectMake(0, 0, 466, 678)];
#pragma clang diagnostic pop
    }
    window.frame = CGRectMake(0, 0, 466, 678);
    window.hidden = YES;
    [window addSubview:host.view];
    host.view.frame = window.bounds;
    [host beginAppearanceTransition:YES animated:NO];
    [host.view layoutIfNeeded];
    [host.hostedNavigationController.view layoutIfNeeded];
    [shellPage.view layoutIfNeeded];
    [tabBar.view layoutIfNeeded];
    [host endAppearanceTransition];

    XCTAssertNotNil(host.view.window);
    XCTAssertNotNil(tabBar.view.window);
    XCTAssertEqual(tabBar.parentViewController, shellPage);
    XCTAssertEqual(tabBar.navigationController, host.hostedNavigationController);

    NSUInteger expectedHostChildren = initialSideColumn ? 2u : 1u;
    NSUInteger expectedTabBarChildren = initialSideColumn ? 1u : 2u;
    [self drainMainQueueUntil:^BOOL {
        return host.childViewControllers.count == expectedHostChildren &&
               tabBar.childViewControllers.count == expectedTabBarChildren;
    } timeout:2.0];
    XCTAssertEqual(host.childViewControllers.count, expectedHostChildren);
    XCTAssertEqual(tabBar.childViewControllers.count, expectedTabBarChildren);

    *outHost = host;
    *outShellPage = shellPage;
    *outTabBar = tabBar;
    *outWindow = window;
}

// 1.17.1 crashed at launch on iOS 27.2: the returned array was read into a __strong variable
// through NSInvocation, so ARC released an object it never retained. The caller's reference
// must be left exactly as it was.
- (void)testReservedRegionsDoesNotOverReleaseTheReturnedArray {
    RaftIosDuoRuntimeFakeView *view = [[RaftIosDuoRuntimeFakeView alloc] initWithFrame:CGRectZero];
    view.regions = [NSArray arrayWithObjects:[NSObject new], [NSObject new], nil];
    CFIndex before = CFGetRetainCount((__bridge CFTypeRef)view.regions);

    for (int i = 0; i < 3; i++) {
        @autoreleasepool {
            NSArray *found = RaftIosReservedRegionsForKind(view, [NSObject new]);
            XCTAssertEqual(found.count, 2u);
        }
    }

    XCTAssertEqual(CFGetRetainCount((__bridge CFTypeRef)view.regions), before);
}

- (void)testReservedRegionsIsEmptyWithoutTheSelector {
    XCTAssertEqualObjects(RaftIosReservedRegionsForKind([UIView new], [NSObject new]), @[]);
    XCTAssertEqualObjects(RaftIosReservedRegionsForKind(nil, [NSObject new]), @[]);
}

// The 27.1-only `axisBehavior` is compiled behind an SDK guard (Xcode 27.0 / 26.6 still build):
// where it is supported every item is marked, elsewhere nothing is touched and the host is told.
- (void)testVerticalPreferredMarksEveryItemOnlyWhereSupported {
    UIBarButtonItem *back = [[UIBarButtonItem alloc] initWithTitle:@"Back" style:UIBarButtonItemStylePlain target:nil action:nil];
    UIBarButtonItem *search = [[UIBarButtonItem alloc] initWithTitle:@"Search" style:UIBarButtonItemStylePlain target:nil action:nil];
    BOOL supported = RaftIosVerticalBarItemsSupported();

    XCTAssertEqual(RaftIosMakeBarButtonItemsVerticalPreferred(@[ back, search ]), supported);
    XCTAssertEqual(RaftIosBarButtonItemIsVerticalPreferred(back), supported);
    XCTAssertEqual(RaftIosBarButtonItemIsVerticalPreferred(search), supported);
    if (@available(iOS 27.1, *)) {
    } else {
        XCTAssertFalse(supported, @"vertical bar items need iOS 27.1 at run time");
    }
}

- (void)testConfigureNavigationItemForVerticalBarIsSafeOnAllSdks {
    UINavigationItem *item = [[UINavigationItem alloc] initWithTitle:@"Thread"];
    XCTAssertNoThrow(RaftIosConfigureNavigationItemForVerticalBar(item));
}

// Hands 14eb07bb: on iPhone Duo, transitioning from `sideColumn=1` to `sideColumn=0` inside
// UIKit's verticalBarEdge trait callback previously posted the navigation-change notification
// synchronously and removed `systemTabBarController` from `host.children` mid-enumeration.
- (void)testVerticalBarEdgeTraitsDidChangeDefersNotificationAndDoesNotMutateHostChildrenSynchronously {
    UIViewController<RaftIosDuoTestNavigationHost> *host = nil;
    RaftPageViewController *shellPage = nil;
    UIViewController<RaftIosDuoTestTabBarController> *tabBar = nil;
    UIWindow *window = nil;
    [self makeVerticalBarHost:&host
                    shellPage:&shellPage
                       tabBar:&tabBar
                       window:&window
            initialSideColumn:YES];
    if (host == nil) {
        return;
    }

    RaftIosDuoRecordingSideActionHost *sideActions = [RaftIosDuoRecordingSideActionHost new];
    shellPage.raftSideActionHost = sideActions;
    __block NSUInteger notificationCount = 0;
    id token = [[NSNotificationCenter defaultCenter]
        addObserverForName:RaftPageViewControllerNavigationStackDidChangeNotification
                    object:host.hostedNavigationController
                     queue:nil
                usingBlock:^(__unused NSNotification *note) {
        notificationCount += 1;
    }];

    @try {
        NSArray<UIViewController *> *childrenBefore = [host.childViewControllers copy];
        NSArray<UIView *> *subviewsBefore = [host.view.subviews copy];
        tabBar.raftSideColumnActiveOverride = @NO;

        [shellPage raftVerticalBarEdgeTraitsDidChange];

        // Synchronous assertions immediately after the trait callback returns: nothing on `host`
        // or the navigation-stack observers may have been mutated yet.
        XCTAssertEqual(notificationCount, 0u);
        XCTAssertEqual(sideActions.refreshCount, 0u);
        XCTAssertEqual(host.childViewControllers.count, 2u);
        XCTAssertEqualObjects(host.childViewControllers, childrenBefore);
        XCTAssertEqualObjects(host.view.subviews, subviewsBefore);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);

        // Next main-queue turn delivers the deferred notification and un-hoists cleanly onto tabBar.
        [self drainMainQueueUntil:^BOOL {
            return host.childViewControllers.count == 1u &&
                   tabBar.childViewControllers.count == 2u &&
                   notificationCount == 1u &&
                   sideActions.refreshCount == 1u;
        } timeout:2.0];

        XCTAssertEqual(notificationCount, 1u);
        XCTAssertEqual(sideActions.refreshCount, 1u);
        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(host.view.subviews.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 2u);
    } @finally {
        [[NSNotificationCenter defaultCenter] removeObserver:token];
        shellPage.raftSideActionHost = nil;
        [host beginAppearanceTransition:NO animated:NO];
        [host.view removeFromSuperview];
        [host endAppearanceTransition];
        window.windowScene = nil;
    }
}

// Reverse transition (`sideColumn=0 -> 1`) with repeated trait/layout/stack callbacks in the same
// turn must leave `host.children` untouched synchronously and coalesce into a single async hoist.
- (void)testVerticalBarEdgeTraitsDidChangeAndLayoutCallbacksCoalesceAndDeferHoistingZeroToOne {
    UIViewController<RaftIosDuoTestNavigationHost> *host = nil;
    RaftPageViewController *shellPage = nil;
    UIViewController<RaftIosDuoTestTabBarController> *tabBar = nil;
    UIWindow *window = nil;
    [self makeVerticalBarHost:&host
                    shellPage:&shellPage
                       tabBar:&tabBar
                       window:&window
            initialSideColumn:NO];
    if (host == nil) {
        return;
    }

    RaftIosDuoRecordingSideActionHost *sideActions = [RaftIosDuoRecordingSideActionHost new];
    shellPage.raftSideActionHost = sideActions;
    __block NSUInteger notificationCount = 0;
    id token = [[NSNotificationCenter defaultCenter]
        addObserverForName:RaftPageViewControllerNavigationStackDidChangeNotification
                    object:host.hostedNavigationController
                     queue:nil
                usingBlock:^(__unused NSNotification *note) {
        notificationCount += 1;
    }];

    @try {
        tabBar.raftSideColumnActiveOverride = @YES;

        [shellPage raftVerticalBarEdgeTraitsDidChange];
        [shellPage raftVerticalBarEdgeTraitsDidChange];
        [tabBar viewDidLayoutSubviews];
        [tabBar viewDidLayoutSubviews];
        [[NSNotificationCenter defaultCenter]
            postNotificationName:RaftPageViewControllerNavigationStackDidChangeNotification
                          object:host.hostedNavigationController];

        // Still on `tabBar` synchronously across all 5 callbacks; the two trait callbacks have not
        // posted synchronously yet (only the 1 manual notification above was delivered).
        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 2u);
        XCTAssertEqual(notificationCount, 1u);
        XCTAssertEqual(sideActions.refreshCount, 0u);

        [self drainMainQueueUntil:^BOOL {
            return host.childViewControllers.count == 2u &&
                   tabBar.childViewControllers.count == 1u &&
                   notificationCount == 2u &&
                   sideActions.refreshCount == 1u;
        } timeout:2.0];

        // The two `raftVerticalBarEdgeTraitsDidChange` calls coalesced into one notification/refresh.
        XCTAssertEqual(notificationCount, 2u);
        XCTAssertEqual(sideActions.refreshCount, 1u);
        XCTAssertEqual(host.childViewControllers.count, 2u);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);
    } @finally {
        [[NSNotificationCenter defaultCenter] removeObserver:token];
        shellPage.raftSideActionHost = nil;
        [host beginAppearanceTransition:NO animated:NO];
        [host.view removeFromSuperview];
        [host endAppearanceTransition];
        window.windowScene = nil;
    }
}

// `viewDidLayoutSubviews` alone when `sideColumn` flips (`1 -> 0`) must also defer reparenting
// instead of mutating `host.children` synchronously mid-layout pass.
- (void)testViewDidLayoutSubviewsSideColumnFlipDefersReparentWithoutMutatingHostChildren {
    UIViewController<RaftIosDuoTestNavigationHost> *host = nil;
    RaftPageViewController *shellPage = nil;
    UIViewController<RaftIosDuoTestTabBarController> *tabBar = nil;
    UIWindow *window = nil;
    [self makeVerticalBarHost:&host
                    shellPage:&shellPage
                       tabBar:&tabBar
                       window:&window
            initialSideColumn:YES];
    if (host == nil) {
        return;
    }

    @try {
        tabBar.raftSideColumnActiveOverride = @NO;

        [tabBar viewDidLayoutSubviews];

        XCTAssertEqual(host.childViewControllers.count, 2u);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);

        [self drainMainQueueUntil:^BOOL {
            return host.childViewControllers.count == 1u &&
                   tabBar.childViewControllers.count == 2u;
        } timeout:2.0];

        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 2u);
    } @finally {
        [host beginAppearanceTransition:NO animated:NO];
        [host.view removeFromSuperview];
        [host endAppearanceTransition];
        window.windowScene = nil;
    }
}

// Detaching `RaftIosTabBarController` while a deferred reparent is queued must cancel the pending
// sync so it does not re-attach `systemTabBarController` onto a detached controller.
- (void)testDetachingTabBarControllerCancelsPendingDeferredReparent {
    UIViewController<RaftIosDuoTestNavigationHost> *host = nil;
    RaftPageViewController *shellPage = nil;
    UIViewController<RaftIosDuoTestTabBarController> *tabBar = nil;
    UIWindow *window = nil;
    [self makeVerticalBarHost:&host
                    shellPage:&shellPage
                       tabBar:&tabBar
                       window:&window
            initialSideColumn:YES];
    if (host == nil) {
        return;
    }

    @try {
        tabBar.raftSideColumnActiveOverride = @NO;
        [tabBar viewDidLayoutSubviews];
        XCTAssertEqual(host.childViewControllers.count, 2u);

        [tabBar willMoveToParentViewController:nil];
        [tabBar.view removeFromSuperview];
        [tabBar removeFromParentViewController];
        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);

        [self drainMainQueueUntil:^BOOL { return YES; } timeout:1.0];

        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);
    } @finally {
        [host beginAppearanceTransition:NO animated:NO];
        [host.view removeFromSuperview];
        [host endAppearanceTransition];
        window.windowScene = nil;
    }
}

// Pushed-page path: while `compose_thread` sits above `shellPage`, flipping `sideColumn` from
// `1 -> 0` inside the pushed page's trait callback must leave `host.children` and `host.view.subviews`
// untouched synchronously and un-hoist cleanly on the next main-queue turn.
- (void)testPushedPageVerticalBarEdgeTraitsDidChangeDefersUnhoistingWithoutMutatingHostChildrenOrSubviews {
    UIViewController<RaftIosDuoTestNavigationHost> *host = nil;
    RaftPageViewController *shellPage = nil;
    UIViewController<RaftIosDuoTestTabBarController> *tabBar = nil;
    UIWindow *window = nil;
    [self makeVerticalBarHost:&host
                    shellPage:&shellPage
                       tabBar:&tabBar
                       window:&window
            initialSideColumn:YES];
    if (host == nil) {
        return;
    }

    @try {
        RaftPageViewController *pushedPage =
            [[RaftPageViewController alloc] initWithPageName:@"compose_thread" pageData:@{}];
        [pushedPage raftAttachContentController:[UIViewController new]
                                      sendEvent:^(__unused NSString *event, __unused NSDictionary *data) {}];
        [host.hostedNavigationController pushViewController:pushedPage animated:NO];
        [host.view layoutIfNeeded];
        [host.hostedNavigationController.view layoutIfNeeded];
        [pushedPage.view layoutIfNeeded];
        [self drainMainQueueUntil:^BOOL {
            return host.hostedNavigationController.topViewController == pushedPage &&
                   host.childViewControllers.count == 2u;
        } timeout:2.0];
        XCTAssertEqual(host.hostedNavigationController.topViewController, pushedPage);
        XCTAssertEqual(host.childViewControllers.count, 2u);
        XCTAssertEqual(host.view.subviews.count, 2u);

        NSArray<UIViewController *> *childrenBefore = [host.childViewControllers copy];
        NSArray<UIView *> *subviewsBefore = [host.view.subviews copy];
        tabBar.raftSideColumnActiveOverride = @NO;

        [pushedPage raftVerticalBarEdgeTraitsDidChange];

        XCTAssertEqual(host.childViewControllers.count, 2u);
        XCTAssertEqualObjects(host.childViewControllers, childrenBefore);
        XCTAssertEqualObjects(host.view.subviews, subviewsBefore);
        XCTAssertEqual(tabBar.childViewControllers.count, 1u);

        [self drainMainQueueUntil:^BOOL {
            return host.childViewControllers.count == 1u &&
                   host.view.subviews.count == 1u &&
                   tabBar.childViewControllers.count == 2u;
        } timeout:2.0];

        XCTAssertEqual(host.childViewControllers.count, 1u);
        XCTAssertEqual(host.view.subviews.count, 1u);
        XCTAssertEqual(tabBar.childViewControllers.count, 2u);
    } @finally {
        [host beginAppearanceTransition:NO animated:NO];
        [host.view removeFromSuperview];
        [host endAppearanceTransition];
        window.windowScene = nil;
    }
}

@end
