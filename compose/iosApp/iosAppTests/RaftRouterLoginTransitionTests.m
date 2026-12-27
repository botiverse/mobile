#import <XCTest/XCTest.h>
#import <SafariServices/SafariServices.h>
#import "../iosApp/Cmp/RaftPageRouter.h"
#import "../iosApp/Cmp/RaftPageViewController.h"
#import "../iosApp/FDFullscreenPopGesture/UINavigationController+FDFullscreenPopGesture.h"

// Keep real UIKit containment without attaching the navigation stack to a
// window or loading a page view. These tests count transition requests; they do
// not claim that an on-screen animation or shared logout flow has completed.
@interface RaftRouterRecordingNavigationController : UINavigationController
@property (nonatomic, assign) NSUInteger replacementCount;
@property (nonatomic, assign) NSUInteger pushCount;
@property (nonatomic, assign) BOOL lastRequestedAnimation;
@property (nonatomic, assign) BOOL lastNavBarHidden;
@property (nonatomic, assign) BOOL lastNavBarHiddenAnimated;
@property (nonatomic, assign) NSUInteger navBarHiddenCallCount;
- (void)seedViewControllers:(NSArray<UIViewController *> *)viewControllers;
@end

@implementation RaftRouterRecordingNavigationController

- (void)setNavigationBarHidden:(BOOL)hidden animated:(BOOL)animated {
    self.navBarHiddenCallCount += 1;
    self.lastNavBarHidden = hidden;
    self.lastNavBarHiddenAnimated = animated;
    [super setNavigationBarHidden:hidden animated:NO];
}

- (void)seedViewControllers:(NSArray<UIViewController *> *)viewControllers {
    [super setViewControllers:viewControllers animated:NO];
    self.replacementCount = 0;
    self.pushCount = 0;
}

- (void)setViewControllers:(NSArray<UIViewController *> *)viewControllers animated:(BOOL)animated {
    self.replacementCount += 1;
    self.lastRequestedAnimation = animated;
    [super setViewControllers:viewControllers animated:NO];
}

- (void)pushViewController:(UIViewController *)viewController animated:(BOOL)animated {
    self.pushCount += 1;
    self.lastRequestedAnimation = animated;
    // The production full-screen-pop push hook loads navigation views. This
    // recorder observes the push request and uses public UIKit containment to
    // apply its resulting stack without exercising that unrelated gesture hook.
    [super setViewControllers:[self.viewControllers arrayByAddingObject:viewController] animated:NO];
}

@end

@interface RaftRouterRecordingSourceController : UIViewController
@property (nonatomic, assign) NSUInteger presentationCount;
@property (nonatomic, strong) UIViewController *recordedPresentation;
@end

@implementation RaftRouterRecordingSourceController

- (void)presentViewController:(UIViewController *)viewControllerToPresent
                    animated:(BOOL)animated
                  completion:(void (^)(void))completion {
    self.presentationCount += 1;
    self.recordedPresentation = viewControllerToPresent;
}

@end

@interface RaftStubPresentedPageViewController : RaftPageViewController
@property (nonatomic, strong, nullable) UIViewController *stubPresentedViewController;
@end

@implementation RaftStubPresentedPageViewController

- (UIViewController *)presentedViewController {
    return self.stubPresentedViewController ?: [super presentedViewController];
}

@end

@interface RaftRouterLoginTransitionTests : XCTestCase
@property (nonatomic, strong) RaftPageRouter *router;
@end

@implementation RaftRouterLoginTransitionTests

- (void)setUp {
    [super setUp];
    self.router = [RaftPageRouter new];
}

- (void)tearDown {
    self.router = nil;
    [super tearDown];
}

- (RaftPageViewController *)renderPage:(NSString *)pageName {
    RaftPageViewController *page =
        [[RaftPageViewController alloc] initWithPageName:pageName pageData:@{}];
    XCTAssertFalse(page.isViewLoaded, @"Constructing a route must not start shared rendering");
    return page;
}

- (RaftRouterRecordingNavigationController *)navigationWithPages:(NSArray<UIViewController *> *)pages {
    RaftRouterRecordingNavigationController *navigation =
        [[RaftRouterRecordingNavigationController alloc] initWithNavigationBarClass:nil toolbarClass:nil];
    [navigation seedViewControllers:pages];
    XCTAssertEqualObjects(navigation.viewControllers, pages);
    for (UIViewController *page in pages) {
        XCTAssertEqual(page.navigationController, navigation, @"Use real UIKit containment");
        XCTAssertFalse(page.isViewLoaded, @"The fixture must not start shared rendering");
    }
    return navigation;
}

- (void)replaceWithLoginFrom:(UIViewController *)source {
    [self.router openPageWithName:@"compose_login"
                       pageData:@{@"slockReplaceCurrentPage": @YES}
                     controller:source];
}

- (RaftPageViewController *)loginInNavigation:(UINavigationController *)navigation {
    UIViewController *top = navigation.topViewController;
    XCTAssertTrue([top isKindOfClass:RaftPageViewController.class]);
    if (![top isKindOfClass:RaftPageViewController.class]) {
        return nil;
    }
    RaftPageViewController *login = (RaftPageViewController *)top;
    XCTAssertTrue(login.raftIsLoginPage);
    XCTAssertFalse(login.isViewLoaded, @"Router admission must not load the shared login page");
    return login;
}

- (void)testAccountTerminalThenShellAuthLossKeepsFirstLoginInstance {
    RaftPageViewController *shell = [self renderPage:@"compose_slock_app_shell"];
    RaftRouterRecordingSourceController *account = [RaftRouterRecordingSourceController new];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[shell, account]];

    [self replaceWithLoginFrom:account];
    RaftPageViewController *login = [self loginInNavigation:navigation];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertTrue(navigation.lastRequestedAnimation);
    XCTAssertEqual(navigation.viewControllers.count, 2u);
    XCTAssertEqual(navigation.viewControllers.firstObject, shell);
    XCTAssertNil(account.navigationController);

    // The underlying mounted shell observes auth loss after Account was removed.
    [self replaceWithLoginFrom:shell];
    [self replaceWithLoginFrom:shell];
    XCTAssertEqual(navigation.topViewController, login, @"Preserve the first login's identity and input state");
    XCTAssertEqual(navigation.replacementCount, 1u, @"Only the first terminal event requests an animation");
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertEqual(navigation.viewControllers.count, 2u);

    // Account's asynchronous logout completion can arrive after both observers.
    [self replaceWithLoginFrom:account];
    XCTAssertEqual(account.presentationCount, 0u, @"A removed source cannot open a second modal login");
    XCTAssertEqual(navigation.topViewController, login);
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertFalse(account.isViewLoaded);
}

- (void)testRetiredAccountCannotPresentWhileItsOutgoingViewStillHasAWindow {
    UIViewController *shell = [UIViewController new];
    RaftRouterRecordingSourceController *account = [RaftRouterRecordingSourceController new];
    RaftRouterRecordingNavigationController *navigation =
        [[RaftRouterRecordingNavigationController alloc] initWithNavigationBarClass:nil toolbarClass:nil];
    [navigation seedViewControllers:@[shell, account]];
    XCTAssertEqual(account.navigationController, navigation);
    XCTAssertFalse(navigation.isViewLoaded);

    // Model an outgoing transition view retained by UIKit after containment
    // changes. This window stays hidden and never becomes key; the navigation
    // stack and the new login are never mounted into it.
    UIWindow *transitionWindow = [[UIWindow alloc] initWithFrame:CGRectMake(0, 0, 320, 640)];
    [transitionWindow addSubview:account.view];
    XCTAssertTrue(transitionWindow.isHidden);
    XCTAssertFalse(transitionWindow.isKeyWindow);
    XCTAssertEqual(account.viewIfLoaded.window, transitionWindow);

    [self replaceWithLoginFrom:account];
    RaftPageViewController *login = [self loginInNavigation:navigation];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertNil(account.navigationController);
    XCTAssertNil(account.presentingViewController);
    XCTAssertEqual(account.viewIfLoaded.window, transitionWindow,
                   @"The late completion must exercise a retired source whose view still has a window");

    [self replaceWithLoginFrom:account];
    XCTAssertEqual(account.presentationCount, 0u,
                   @"Retirement must block a modal login during the outgoing view's transition lifetime");
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertEqual(navigation.topViewController, login);
    XCTAssertFalse(login.isViewLoaded);
    XCTAssertTrue(transitionWindow.isHidden);
    XCTAssertFalse(transitionWindow.isKeyWindow);
    [account.viewIfLoaded removeFromSuperview];
}

- (void)testExistingLoginSuppressesReplacementWithoutPriorRouterRequest {
    RaftPageViewController *shell = [self renderPage:@"compose_slock_app_shell"];
    RaftPageViewController *login = [self renderPage:@"compose_login"];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[shell, login]];

    [self replaceWithLoginFrom:shell];
    [self replaceWithLoginFrom:login];
    XCTAssertEqual(navigation.topViewController, login);
    XCTAssertEqual(navigation.replacementCount, 0u, @"Admission depends on the live top page, not past requests");
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertFalse(login.isViewLoaded);
}

- (void)testRetiredSourceIsIgnoredWhetherOrNotItsViewWasLoaded {
    for (NSNumber *loadView in @[@NO, @YES]) {
        RaftRouterRecordingSourceController *source = [RaftRouterRecordingSourceController new];
        RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[source]];
        if (loadView.boolValue) {
            [source loadViewIfNeeded];
        }
        [self replaceWithLoginFrom:source];
        RaftPageViewController *login = [self loginInNavigation:navigation];
        XCTAssertEqual(navigation.replacementCount, 1u);
        XCTAssertNil(source.navigationController);
        XCTAssertNil(source.presentingViewController);
        XCTAssertNil(source.viewIfLoaded.window);

        [self replaceWithLoginFrom:source];
        [self replaceWithLoginFrom:source];
        XCTAssertEqual(source.presentationCount, 0u);
        XCTAssertEqual(navigation.replacementCount, 1u);
        XCTAssertEqual(navigation.topViewController, login);
        XCTAssertEqual(source.isViewLoaded, loadView.boolValue, @"Admission must not load a retired source's view");
    }
}

- (void)testUnretiredSourceWithoutNavigationKeepsPresentationFallback {
    RaftRouterRecordingSourceController *source = [RaftRouterRecordingSourceController new];
    XCTAssertNil(source.navigationController);

    [self replaceWithLoginFrom:source];
    XCTAssertEqual(source.presentationCount, 1u, @"An ordinary source keeps the existing modal fallback");
    XCTAssertTrue([source.recordedPresentation isKindOfClass:UINavigationController.class]);
    if ([source.recordedPresentation isKindOfClass:UINavigationController.class]) {
        UINavigationController *presentedNavigation = (UINavigationController *)source.recordedPresentation;
        XCTAssertTrue([presentedNavigation.topViewController isKindOfClass:RaftPageViewController.class]);
        if ([presentedNavigation.topViewController isKindOfClass:RaftPageViewController.class]) {
            XCTAssertTrue(((RaftPageViewController *)presentedNavigation.topViewController).raftIsLoginPage);
        }
        XCTAssertEqual(presentedNavigation.viewControllers.count, 1u);
    }
    XCTAssertNil(source.presentedViewController, @"The recorder must not actually present a modal");
}

- (void)testAnotherLogoutCycleCanReplaceAfterTopPageChanges {
    UIViewController *source = [UIViewController new];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[source]];
    [self replaceWithLoginFrom:source];
    RaftPageViewController *firstLogin = [self loginInNavigation:navigation];

    [self.router openPageWithName:@"compose_slock_app_shell"
                       pageData:@{@"slockReplaceCurrentPage": @YES}
                     controller:firstLogin];
    RaftPageViewController *newShell = (RaftPageViewController *)navigation.topViewController;
    XCTAssertTrue(newShell.raftIsAppShellPage);
    XCTAssertFalse(newShell.raftIsLoginPage);
    XCTAssertEqual(navigation.replacementCount, 2u);

    [self replaceWithLoginFrom:newShell];
    RaftPageViewController *secondLogin = [self loginInNavigation:navigation];
    XCTAssertNotEqual(secondLogin, firstLogin, @"A later authenticated cycle must receive a new login page");
    XCTAssertEqual(navigation.replacementCount, 3u);
    XCTAssertEqual(navigation.viewControllers.count, 1u);
    [self replaceWithLoginFrom:secondLogin];
    XCTAssertEqual(navigation.topViewController, secondLogin);
    XCTAssertEqual(navigation.replacementCount, 3u);
}

- (void)testLoginAdmissionIsIndependentForSeparateNavigationStacks {
    UIViewController *firstSource = [UIViewController new];
    UIViewController *secondSource = [UIViewController new];
    RaftRouterRecordingNavigationController *firstNavigation = [self navigationWithPages:@[firstSource]];
    RaftRouterRecordingNavigationController *secondNavigation = [self navigationWithPages:@[secondSource]];

    [self replaceWithLoginFrom:firstSource];
    RaftPageViewController *firstLogin = [self loginInNavigation:firstNavigation];
    [self replaceWithLoginFrom:firstLogin];
    [self replaceWithLoginFrom:secondSource];
    RaftPageViewController *secondLogin = [self loginInNavigation:secondNavigation];
    XCTAssertNotEqual(firstLogin, secondLogin);
    XCTAssertEqual(firstNavigation.replacementCount, 1u);
    XCTAssertEqual(secondNavigation.replacementCount, 1u, @"Another stack's login must not suppress this transition");
    XCTAssertEqual(firstNavigation.topViewController, firstLogin);
    XCTAssertEqual(firstNavigation.viewControllers.count, 1u);
    XCTAssertEqual(secondNavigation.viewControllers.count, 1u);
}

- (void)testRepeatedNonLoginReplacementsRemainAllowed {
    UIViewController *source = [UIViewController new];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[source]];
    [self.router openPageWithName:@"compose_slock_app_shell"
                       pageData:@{@"slockReplaceCurrentPage": @YES}
                     controller:source];
    UIViewController *firstShell = navigation.topViewController;
    [self.router openPageWithName:@"compose_slock_app_shell"
                       pageData:@{@"slockReplaceCurrentPage": @YES}
                     controller:firstShell];
    RaftPageViewController *secondShell = (RaftPageViewController *)navigation.topViewController;
    XCTAssertNotEqual(secondShell, firstShell);
    XCTAssertTrue(secondShell.raftIsAppShellPage);
    XCTAssertFalse(secondShell.raftIsLoginPage);
    XCTAssertEqual(navigation.replacementCount, 2u);
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertEqual(navigation.viewControllers.count, 1u);
    XCTAssertFalse(secondShell.isViewLoaded);
}

- (void)testLoginPushesAreNotCoalescedWithExistingLogin {
    RaftPageViewController *initialLogin = [self renderPage:@"compose_login"];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[initialLogin]];
    for (NSDictionary *pageData in @[@{}, @{@"slockReplaceCurrentPage": @NO}]) {
        UIViewController *priorLogin = navigation.topViewController;
        [self.router openPageWithName:@"compose_login" pageData:pageData controller:priorLogin];
        RaftPageViewController *nextLogin = [self loginInNavigation:navigation];
        XCTAssertNotEqual(nextLogin, priorLogin);
        XCTAssertTrue(navigation.lastRequestedAnimation);
    }
    XCTAssertEqual(navigation.pushCount, 2u);
    XCTAssertEqual(navigation.replacementCount, 0u);
    XCTAssertEqual(navigation.viewControllers.count, 3u);
    XCTAssertEqual(navigation.viewControllers.firstObject, initialLogin);
}

- (void)testReplaceCurrentHonorsOpenWithoutAnimation {
    RaftPageViewController *shell = [self renderPage:@"compose_slock_app_shell"];
    RaftPageViewController *pendingTask = [self renderPage:@"compose_task_pending"];
    RaftRouterRecordingNavigationController *navigation = [self navigationWithPages:@[shell, pendingTask]];

    [self.router openPageWithName:@"compose_thread"
                         pageData:@{
                             @"slockReplaceCurrentPage": @YES,
                             @"slockOpenWithoutAnimation": @YES,
                         }
                       controller:pendingTask];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertFalse(navigation.lastRequestedAnimation,
                   @"Replacing a pending task page with its conversation must honor slockOpenWithoutAnimation");
    XCTAssertEqual(navigation.viewControllers.count, 2u);
    XCTAssertEqual(navigation.viewControllers.firstObject, shell);
    XCTAssertNotEqual(navigation.topViewController, pendingTask);

    UIViewController *thread = navigation.topViewController;
    [self.router openPageWithName:@"compose_thread"
                         pageData:@{@"slockReplaceCurrentPage": @YES}
                       controller:thread];
    XCTAssertEqual(navigation.replacementCount, 2u);
    XCTAssertTrue(navigation.lastRequestedAnimation,
                  @"Replacement without slockOpenWithoutAnimation keeps animated=YES");
}

- (void)testReplaceCurrentReplacesSourceControllerIndexNotUnrelatedTop {
    RaftPageViewController *shell = [self renderPage:@"compose_slock_app_shell"];
    RaftPageViewController *pendingTask = [self renderPage:@"compose_task_pending"];
    RaftPageViewController *coveringPage = [self renderPage:@"compose_thread"];
    RaftRouterRecordingNavigationController *navigation =
        [self navigationWithPages:@[shell, pendingTask, coveringPage]];

    [self.router openPageWithName:@"compose_thread"
                         pageData:@{
                             @"slockReplaceCurrentPage": @YES,
                             @"slockOpenWithoutAnimation": @YES,
                         }
                       controller:pendingTask];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertEqual(navigation.viewControllers.count, 3u);
    XCTAssertEqual(navigation.viewControllers[0], shell);
    XCTAssertNotEqual(navigation.viewControllers[1], pendingTask,
                      @"Source controller at index 1 must be replaced in place");
    XCTAssertEqual(navigation.viewControllers[2], coveringPage,
                   @"Covering page above the source controller must stay untouched");

    // Replacing again from the already-removed pendingTask with slockOpenWithoutAnimation is a safe no-op.
    [self.router openPageWithName:@"compose_thread"
                         pageData:@{
                             @"slockReplaceCurrentPage": @YES,
                             @"slockOpenWithoutAnimation": @YES,
                         }
                       controller:pendingTask];
    XCTAssertEqual(navigation.replacementCount, 1u,
                   @"Detached source with slockOpenWithoutAnimation must not replace another controller on the stack");

    // Ordinary slockReplaceCurrentPage (without slockOpenWithoutAnimation) from an embedded child
    // controller keeps replacing the top stack entry so container-hosted flows (auth/OAuth/gates) stay intact.
    UIViewController *embeddedChild = [UIViewController new];
    [coveringPage addChildViewController:embeddedChild];
    [embeddedChild didMoveToParentViewController:coveringPage];
    XCTAssertEqual(embeddedChild.navigationController, navigation);
    XCTAssertEqual([navigation.viewControllers indexOfObjectIdenticalTo:embeddedChild], NSNotFound);

    [self.router openPageWithName:@"compose_slock_app_shell"
                         pageData:@{@"slockReplaceCurrentPage": @YES}
                       controller:embeddedChild];
    XCTAssertEqual(navigation.replacementCount, 2u);
    XCTAssertTrue(navigation.lastRequestedAnimation);
    XCTAssertEqual(navigation.viewControllers.count, 3u);
    XCTAssertNotEqual(navigation.topViewController, coveringPage,
                      @"Ordinary replaceCurrent from an embedded child controller must still replace the top entry");
    XCTAssertTrue(((RaftPageViewController *)navigation.topViewController).raftIsAppShellPage);
}

- (void)testReplaceShellRootReplacesExistingAppShellAndChooserWithSingleRoot {
    RaftPageViewController *oldShell = [self renderPage:@"compose_slock_app_shell"];
    RaftPageViewController *chooseServer = [self renderPage:@"compose_auth_choose_server"];
    RaftRouterRecordingNavigationController *navigation =
        [self navigationWithPages:@[oldShell, chooseServer]];

    [self.router openPageWithName:@"compose_slock_app_shell"
                         pageData:@{
                             @"slockReplaceCurrentPage": @YES,
                             @"slockReplaceShellRoot": @YES,
                             @"slockShellServerId": @"server-b",
                         }
                       controller:chooseServer];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertEqual(navigation.viewControllers.count, 1u,
                   @"Replacing shell root after creating/selecting a server must not stack two AppShells");
    RaftPageViewController *newShell = (RaftPageViewController *)navigation.topViewController;
    XCTAssertNotEqual(newShell, oldShell);
    XCTAssertNotEqual(newShell, chooseServer);
    XCTAssertTrue(newShell.raftIsAppShellPage);
}

- (void)testClearToShellRootPopsStaleServerPagesAndPreservesLiveShellRoot {
    RaftPageViewController *shell = [self renderPage:@"compose_slock_app_shell"];
    RaftPageViewController *threadA = [self renderPage:@"compose_thread"];
    RaftPageViewController *replyA = [self renderPage:@"compose_thread"];
    RaftRouterRecordingNavigationController *navigation =
        [self navigationWithPages:@[shell, threadA, replyA]];

    // Cross-server open clears Server A's channel + reply thread and places Server B's page over the live shell.
    [self.router openPageWithName:@"compose_thread"
                         pageData:@{
                             @"slockClearToShellRoot": @YES,
                             @"slockShellServerId": @"server-b",
                             @"instanceId": @"channel:b-1",
                         }
                       controller:shell];
    XCTAssertEqual(navigation.replacementCount, 1u);
    XCTAssertEqual(navigation.pushCount, 0u);
    XCTAssertEqual(navigation.viewControllers.count, 2u,
                   @"Cross-server open must leave [AppShell, ThreadB] without stale Server A pages");
    XCTAssertEqual(navigation.viewControllers[0], shell,
                   @"Live AppShell root must be preserved across clear-to-shell-root");
    XCTAssertNotEqual(navigation.viewControllers[1], threadA);
    XCTAssertNotEqual(navigation.viewControllers[1], replyA);
    XCTAssertEqualObjects(((RaftPageViewController *)navigation.viewControllers[1]).raftPageName, @"compose_thread");

    // Activity-target clear-to-shell-root pops back to the live shell root without recreating it.
    [self.router openPageWithName:@"compose_slock_app_shell"
                         pageData:@{
                             @"slockClearToShellRoot": @YES,
                             @"slockShellServerId": @"server-b",
                         }
                       controller:shell];
    XCTAssertEqual(navigation.replacementCount, 2u);
    XCTAssertEqual(navigation.viewControllers.count, 1u,
                   @"Activity pop-to-root must clear covering pages above AppShell");
    XCTAssertEqual(navigation.topViewController, shell,
                   @"Activity pop-to-root must preserve the live AppShell instance");
}

- (void)testViewWillDisappearSkipsCoverHookWhenPresentingSafariViewController {
    RaftStubPresentedPageViewController *page =
        [[RaftStubPresentedPageViewController alloc] initWithPageName:@"compose_settings_computers" pageData:@{}];
    __block NSUInteger coverCount = 0;
    page.raftPageWillBeCoveredHook = ^{
        coverCount += 1;
    };

    // Presenting SFSafariViewController (e.g. runtime OAuth "Open Sign-in Page") must keep the
    // page's open sign-in dialog and Computer login session alive until the user closes Safari.
    page.stubPresentedViewController =
        [[SFSafariViewController alloc] initWithURL:[NSURL URLWithString:@"https://accounts.google.com/o/oauth2/v2/auth"]];
    [page viewWillDisappear:NO];
    XCTAssertEqual(coverCount, 0u,
                   @"Presenting SFSafariViewController must not fire raftPageWillBeCoveredHook");

    // A normal navigation push (no Safari modal) and a non-Safari modal presentation still fire it.
    page.stubPresentedViewController = nil;
    [page viewWillDisappear:NO];
    XCTAssertEqual(coverCount, 1u,
                   @"A normal page cover must still fire raftPageWillBeCoveredHook");

    page.stubPresentedViewController = [UINavigationController new];
    [page viewWillDisappear:NO];
    XCTAssertEqual(coverCount, 2u,
                   @"A non-Safari modal presentation must still fire raftPageWillBeCoveredHook");
}

- (void)testNativeNavBarInterceptsBackDisablesSystemInteractivePopGestureUntilCleared {
    RaftPageViewController *page = [self renderPage:@"compose_thread"];
    XCTAssertFalse([page raftShouldEnableSystemInteractivePopGesture],
                   @"Pages without native nav bar rely on FDFullscreenPopGesture, not system edge pop");

    page.raftUsesNativeNavBar = YES;
    XCTAssertTrue([page raftShouldEnableSystemInteractivePopGesture],
                  @"Normal pushed native-nav pages allow UIKit interactive pop");

    page.raftNativeNavBarInterceptsBack = YES;
    XCTAssertFalse([page raftShouldEnableSystemInteractivePopGesture],
                   @"Intercepting Back (e.g. open phone Tasks/Files cover) must yield system edge pop to the cover");

    page.raftNativeNavBarInterceptsBack = NO;
    XCTAssertTrue([page raftShouldEnableSystemInteractivePopGesture],
                  @"Clearing Back interception must restore UIKit interactive pop");

    // Declining/hiding the native nav bar on a mapped page must re-enable FDFullscreenPopGesture
    // and disable UIKit's system interactive pop instead of leaving both swipe gestures dead.
    XCTAssertTrue(page.fd_interactivePopDisabled,
                  @"Visible native-bar page disables FD full-screen pop in favor of UIKit edge pop");
    page.raftNativeNavBarHeadHidden = YES;
    XCTAssertFalse(page.fd_interactivePopDisabled,
                   @"Hiding/declining the native bar must hand swipe-back back to FDFullscreenPopGesture");
    XCTAssertFalse([page raftShouldEnableSystemInteractivePopGesture],
                   @"Hidden native bar must not claim UIKit system interactive pop");

    page.raftNativeNavBarHeadHidden = NO;
    XCTAssertTrue(page.fd_interactivePopDisabled,
                  @"Restoring the native bar must re-disable FD full-screen pop");
    XCTAssertTrue([page raftShouldEnableSystemInteractivePopGesture],
                  @"Restoring the native bar must re-enable UIKit system interactive pop");
}

- (void)testUnmappedPageViewWillAppearAnimatesBarHideWhenComingFromVisibleNativeBar {
    RaftPageViewController *mappedRoot = [self renderPage:@"compose_thread"];
    mappedRoot.raftUsesNativeNavBar = YES;
    RaftPageViewController *unmappedDetail = [self renderPage:@"compose_file_preview"];

    RaftRouterRecordingNavigationController *nav =
        [[RaftRouterRecordingNavigationController alloc] initWithRootViewController:mappedRoot];
    [nav setNavigationBarHidden:NO animated:NO];
    [nav seedViewControllers:@[mappedRoot, unmappedDetail]];
    nav.navBarHiddenCallCount = 0;

    // Animated push from a visible native nav bar onto an unmapped page animates hiding the bar.
    [unmappedDetail viewWillAppear:YES];
    XCTAssertTrue(nav.lastNavBarHidden);
    XCTAssertTrue(nav.lastNavBarHiddenAnimated,
                  @"Pushing an unmapped page from a visible native nav bar must animate hiding the bar");

    // Non-animated appearance (e.g. root/initial restore) stays instant.
    [nav setNavigationBarHidden:NO animated:NO];
    [unmappedDetail viewWillAppear:NO];
    XCTAssertTrue(nav.lastNavBarHidden);
    XCTAssertFalse(nav.lastNavBarHiddenAnimated,
                   @"Non-animated appearance must not animate navigation bar visibility");
}

- (void)testStatusBarScrollToTopTrapLifecycleUniquenessAndRepeatTaps {
    RaftStubPresentedPageViewController *page =
        [[RaftStubPresentedPageViewController alloc] initWithPageName:@"compose_thread" pageData:@{}];
    UIViewController *content = [UIViewController new];
    // Simulate Compose's internal OverlayInputView (a UIScrollView defaulting to scrollsToTop=YES).
    UIScrollView *overlayInput = [[UIScrollView alloc] initWithFrame:CGRectMake(0, 0, 390, 844)];
    overlayInput.scrollsToTop = YES;
    [content.view addSubview:overlayInput];
    [page raftAttachContentController:content sendEvent:^(__unused NSString *event, __unused NSDictionary *data) {}];

    page.view.frame = CGRectMake(0, 0, 390, 844);
    [page.view layoutIfNeeded];

    UIScrollView *trap = page.raftStatusBarScrollToTopTrapView;
    XCTAssertNotNil(trap, @"Loading the page view must install the invisible status-bar trap");
    XCTAssertFalse(trap.scrollsToTop, @"Trap must stay inactive before the page appears and reports availability");
    XCTAssertNil([trap hitTest:CGPointMake(20, 20) withEvent:nil],
                 @"Trap must never intercept normal touch hit-testing");
    XCTAssertTrue([trap pointInside:CGPointMake(20, 20) withEvent:nil],
                  @"Trap must match bounds containment so UIKit status-bar tap scan finds it");
    XCTAssertFalse(trap.panGestureRecognizer.enabled);
    XCTAssertFalse(trap.pinchGestureRecognizer.enabled);

    __block NSUInteger triggerCount = 0;
    page.raftStatusBarScrollToTopHook = ^{
        triggerCount += 1;
    };

    // Visible but no active conversation yet -> trap stays off, overlayInput untouched.
    [page viewWillAppear:NO];
    [page viewDidAppear:NO];
    XCTAssertFalse(trap.scrollsToTop);
    XCTAssertTrue(overlayInput.scrollsToTop);

    // Active open conversation -> trap activates and disables competing descendant scrollsToTop.
    [page raftSetStatusBarScrollToTopAvailable:YES];
    XCTAssertTrue(trap.scrollsToTop);
    XCTAssertFalse(overlayInput.scrollsToTop,
                   @"Competing UIScrollView inside Compose content must yield scrollsToTop to the trap");
    XCTAssertEqualWithAccuracy(trap.contentOffset.y, 1.0, 0.01);
    XCTAssertGreaterThan(trap.contentSize.height, trap.bounds.size.height);

    // Status-bar tap triggers hook and returns NO so contentOffset stays at 1.0 for repeat taps.
    id<UIScrollViewDelegate> trapDelegate = trap.delegate;
    XCTAssertNotNil(trapDelegate);
    XCTAssertFalse([trapDelegate scrollViewShouldScrollToTop:trap]);
    XCTAssertEqual(triggerCount, 1u);
    XCTAssertEqualWithAccuracy(trap.contentOffset.y, 1.0, 0.01);

    XCTAssertFalse([trapDelegate scrollViewShouldScrollToTop:trap]);
    XCTAssertEqual(triggerCount, 2u);

    // Late-mounted IME UITextView added when keyboard appears must also have scrollsToTop cleared.
    UITextView *imeTextView = [[UITextView alloc] initWithFrame:CGRectMake(0, 0, 10, 10)];
    imeTextView.scrollsToTop = YES;
    [content.view addSubview:imeTextView];
    [NSNotificationCenter.defaultCenter postNotificationName:UIKeyboardWillShowNotification object:nil];
    XCTAssertFalse(imeTextView.scrollsToTop,
                   @"Keyboard show notification must clear scrollsToTop on late-mounted IME UITextViews");
    XCTAssertTrue(trap.scrollsToTop);

    // Presented modal suppresses status-bar trap activation and blocks callback.
    page.stubPresentedViewController = [UIViewController new];
    [page.view setNeedsLayout];
    [page.view layoutIfNeeded];
    XCTAssertFalse(trap.scrollsToTop);
    XCTAssertFalse([trapDelegate scrollViewShouldScrollToTop:trap]);
    XCTAssertEqual(triggerCount, 2u);

    // Dismissing modal restores activation.
    page.stubPresentedViewController = nil;
    [page.view setNeedsLayout];
    [page.view layoutIfNeeded];
    XCTAssertTrue(trap.scrollsToTop);

    // Disappearing disables trap.
    [page viewWillDisappear:NO];
    XCTAssertFalse(trap.scrollsToTop);
    XCTAssertFalse([trapDelegate scrollViewShouldScrollToTop:trap]);
    XCTAssertEqual(triggerCount, 2u);

    // Reappearing with availability false keeps trap off.
    [page raftSetStatusBarScrollToTopAvailable:NO];
    [page viewWillAppear:NO];
    [page viewDidAppear:NO];
    XCTAssertFalse(trap.scrollsToTop);
}

- (void)testHostPageDidReappearEventOnlyEmitsAfterInitialAppearance {
    for (NSString *pageName in @[@"compose_thread", @"compose_slock_app_shell"]) {
        RaftPageViewController *page =
            [[RaftPageViewController alloc] initWithPageName:pageName pageData:@{}];
        UIViewController *content = [UIViewController new];
        NSMutableArray<NSString *> *events = [NSMutableArray array];
        [page raftAttachContentController:content sendEvent:^(NSString *event, __unused NSDictionary *data) {
            if ([event isEqualToString:@"slockHostPageDidReappear"]) {
                [events addObject:event];
            }
        }];
        [page loadViewIfNeeded];

        [page viewWillAppear:NO];
        [page viewDidAppear:NO];
        XCTAssertEqual(events.count, 0u,
                       @"Initial viewDidAppear on %@ must not emit slockHostPageDidReappear", pageName);

        [page viewWillDisappear:NO];
        [page viewDidDisappear:NO];

        [page viewWillAppear:NO];
        [page viewDidAppear:NO];
        XCTAssertEqual(events.count, 1u,
                       @"Reappearing after a pop on %@ must emit slockHostPageDidReappear", pageName);

        [page viewWillAppear:NO];
        [page viewDidAppear:NO];
        XCTAssertEqual(events.count, 2u,
                       @"Subsequent reappearances on %@ must keep emitting slockHostPageDidReappear", pageName);
    }
}

@end
