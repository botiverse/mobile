#import "RaftPageViewController.h"
#import "RaftAdaptiveNavigationSession.h"
#import "RaftAdaptiveEditorSnapshot.h"
#import "RaftIosDuoGeometry.h"
#import "HRBridgeModule.h"
#import "UINavigationController+FDFullscreenPopGesture.h"
#import "iosApp-Swift.h"
#import <SafariServices/SafariServices.h>
#import <shared/shared.h>
#import <math.h>

NSString *const RaftPageViewControllerNavigationStackDidChangeNotification =
    @"RaftPageViewControllerNavigationStackDidChangeNotification";

static const NSTimeInterval RaftPageMillisPerDay = 86400000.0;
static const NSTimeInterval RaftPageMillisPerMinute = 60000.0;
static NSString *const RaftAppShellPageName = @"compose_slock_app_shell";
// Shared RAFT_APP_SHELL_HOST_DID_APPEAR_PAGER_EVENT: the shell is on screen again (a pop).
static NSString *const RaftAppShellHostDidAppearPagerEvent = @"slockAppShellHostDidAppear";
// Shared RAFT_HOST_PAGE_DID_REAPPEAR_PAGER_EVENT: any page reappeared after a native pop/dismiss,
// because Compose pageDidAppear does not reliably follow a UIKit pop (RaftSearchTabHandoff).
static NSString *const RaftHostPageDidReappearPagerEvent = @"slockHostPageDidReappear";
static NSString *const RaftAdaptivePanePagerEvent = @"slockAdaptivePaneChanged";
static NSString *const RaftAdaptiveNativeCommitResultEvent = @"slockAdaptiveNativeCommitResult";
// Shared contract (RaftAppSafeArea.kt): live window insets in pixels, keyed by pageData slockWindowId.
static NSString *const RaftWindowInsetsPagerEvent = @"slockWindowInsetsChanged";
static NSString *const RaftHostWindowIdKey = @"slockWindowId";
// Kuikly pager event the shared BasePager reads (`isNightMode`).
static NSString *const RaftThemeDidChangePagerEvent = @"themeDidChanged";

static void RaftPagePutHostTimeContextIfMissing(NSMutableDictionary *pageData) {
    NSDate *now = [NSDate date];
    NSTimeInterval nowMillis = [now timeIntervalSince1970] * 1000.0;
    NSInteger offsetMinutes = [[NSTimeZone localTimeZone] secondsFromGMTForDate:now] / 60;
    if (pageData[@"localOffsetMinutes"] == nil) {
        pageData[@"localOffsetMinutes"] = @(offsetMinutes);
    }
    if (pageData[@"todayEpochDay"] == nil) {
        long long todayEpochDay =
            (long long)floor((nowMillis + offsetMinutes * RaftPageMillisPerMinute) / RaftPageMillisPerDay);
        pageData[@"todayEpochDay"] = @(todayEpochDay);
    }
    if (pageData[@"nowEpochMillis"] == nil) {
        pageData[@"nowEpochMillis"] = @((long long)nowMillis);
    }
}

static UIWindow *RaftPageCurrentKeyWindow(void) {
    NSSet<UIScene *> *connectedScenes = UIApplication.sharedApplication.connectedScenes;
    for (UIScene *scene in connectedScenes) {
        if (![scene isKindOfClass:UIWindowScene.class]) {
            continue;
        }
        UIWindowScene *windowScene = (UIWindowScene *)scene;
        if (windowScene.activationState != UISceneActivationStateForegroundActive &&
            windowScene.activationState != UISceneActivationStateForegroundInactive) {
            continue;
        }
        for (UIWindow *window in windowScene.windows) {
            if (window.isKeyWindow) {
                return window;
            }
        }
    }
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
    for (UIWindow *window in UIApplication.sharedApplication.windows) {
        if (window.isKeyWindow) {
            return window;
        }
    }
    return UIApplication.sharedApplication.windows.firstObject;
#pragma clang diagnostic pop
}

/**
 * Inset key for the shared window-inset snapshots (RaftAppSafeArea.kt): one per page controller,
 * because the controller publishes its own view's safeAreaInsets. The page's pageData is fixed at
 * init, before the page has a window, so a scene id resolved then (from the key window) could name
 * another Raft scene and two scenes would share one entry.
 *
 * Who uses which key:
 * - A page with its own RaftPageViewController (pushed, presented, a tab root) always gets this
 *   controller's key; p_mergeHostContextIntoPageData overwrites any id copied in through pageData,
 *   which would name the page it was copied from.
 * - A child page embedded inline (shared RaftChildPage) has no controller and no view publishing
 *   insets; it draws in this controller's view, so the shared side copies this key into the child's
 *   pageData and the child reads this controller's snapshot.
 * The snapshot is removed when the controller is deallocated (-dealloc).
 */
static NSString *RaftPageWindowId(NSString *controllerToken) {
    return [@"ios:page:" stringByAppendingString:controllerToken ?: @"default"];
}

/**
 * Invisible scroll-to-top trap (raft-design #1496 `conversation.md`): UIKit delivers a status-bar
 * tap only when a single visible `UIScrollView` overlapping the tap X coordinate has
 * `scrollsToTop == YES`, `scrollEnabled == YES`, `userInteractionEnabled == YES`,
 * `contentSize.height > bounds.height`, and `contentOffset.y > -adjustedContentInset.top`.
 * Returning nil from `-hitTest:withEvent:` (plus disabling pan/pinch recognizers) passes every
 * normal touch straight through to Compose and `FDFullscreenPopGesture`, while standard
 * `-pointInside:withEvent:` lets UIKit's status-bar tap scan find the trap across the full width.
 */
@interface RaftStatusBarScrollToTopTrapView : UIScrollView
@end

@implementation RaftStatusBarScrollToTopTrapView

- (UIView *)hitTest:(CGPoint)point withEvent:(UIEvent *)event {
    return nil;
}

@end

@interface RaftPageViewController () <UIScrollViewDelegate>
@end

@implementation RaftPageViewController {
    NSString *_raftControllerToken;
    NSUInteger _raftNavigationRevision;
    NSString *_raftNavigationGeometry;
    RaftAdaptiveNavigationSession *_raftNavigationSession;
    __weak RaftPageViewController *_raftNavigationTarget;
    __weak UIWindow *_raftNavigationWindow;
    NSDictionary *_raftPreparedCmpEditorState;
    NSString *_raftPreparedCmpRequestId;
    NSString *_pageName;
    NSDictionary *_pageData;
    UIViewController *_contentController;
    void (^_sendEvent)(NSString *event, NSDictionary *data);
    BOOL _raftAdaptivePanePublishingActive;
    BOOL _raftVerticalBarNavigationChangePending;
    BOOL _raftHasHostAppeared;
    BOOL _raftToastPageAppearing;
    RaftStatusBarScrollToTopTrapView *_raftStatusBarScrollToTopTrap;
    BOOL _raftStatusBarScrollToTopAvailable;
    BOOL _raftPageVisibleForStatusBarScrollToTop;
    RaftIosAdaptivePanePublisher *_raftAdaptivePanePublisher;
    RaftIosWindowInsetsPublisher *_raftWindowInsetsPublisher;
    NSNumber *_darkTheme;
    NSTimeInterval _raftPageInitUptime;
    NSString *_raftStaticTraceSurface;
}

- (instancetype)initWithPageName:(NSString *)pageName pageData:(NSDictionary *)pageData {
    if (self = [super initWithNibName:nil bundle:nil]) {
        _raftPageInitUptime = NSProcessInfo.processInfo.systemUptime;
        _raftControllerToken = NSUUID.UUID.UUIDString;
        _raftNavigationSession = [RaftAdaptiveNavigationSession new];
        _raftWindowInsetsPublisher = [[RaftIosWindowInsetsPublisher alloc] init];
        [NSNotificationCenter.defaultCenter addObserver:self
            selector:@selector(raftInvalidateAdaptiveNavigation)
            name:UIApplicationWillResignActiveNotification object:nil];
        [NSNotificationCenter.defaultCenter addObserver:self
            selector:@selector(raftKeyboardDidShowForStatusBarScrollToTop:)
            name:UIKeyboardWillShowNotification object:nil];
        [NSNotificationCenter.defaultCenter addObserver:self
            selector:@selector(raftKeyboardDidShowForStatusBarScrollToTop:)
            name:UIKeyboardDidShowNotification object:nil];
        _pageName = [pageName copy] ?: @"";
        _pageData = [[self p_mergeHostContextIntoPageData:pageData] copy];
        if (![_pageName isEqualToString:RaftAppShellPageName]) {
            NSString *payloadJson = [_pageData[@"payload"] isKindOfClass:NSString.class]
                ? (NSString *)_pageData[@"payload"] : nil;
            NSString *serverPageTab = [_pageData[@"tab"] isKindOfClass:NSString.class]
                ? (NSString *)_pageData[@"tab"] : nil;
            _raftStaticTraceSurface =
                [[SharedRaftIosHostHooks.shared navTraceSurfacePageName:_pageName
                                                      threadPayloadJson:payloadJson
                                                          serverPageTab:serverPageTab
                                                        shellInitialTab:nil
                                                               windowId:nil] copy];
        }
        _raftAdaptivePanePublisher = [[RaftIosAdaptivePanePublisher alloc] init];
        // Pages draw their own top bar; every pushed page can be swiped back from anywhere (the
        // FD push swizzle reads both). Compose horizontal scrollers that can still scroll in the
        // back direction keep the drag through -raftContentConsumesBackSwipe (the probe below).
        self.fd_prefersNavigationBarHidden = YES;
        self.fd_interactivePopAllowsFullScreen = YES;
        __weak RaftPageViewController *weakSelf = self;
        self.fd_interactivePopContentConsumesBackSwipe = ^BOOL(CGPoint locationInView) {
            return [weakSelf raftContentConsumesBackSwipeAtPoint:locationInView];
        };
        self.fd_interactivePopTakesBackSwipe = ^BOOL {
            RaftPageViewController *strongSelf = weakSelf;
            BOOL (^taker)(void) = strongSelf.raftBackSwipeTaker;
            return taker != nil && taker();
        };
    }
    return self;
}

- (NSString *)raftPageName {
    return _pageName;
}

- (NSDictionary *)raftPageData {
    return _pageData;
}

- (BOOL)raftIsAppShellPage {
    return [_pageName isEqualToString:RaftAppShellPageName];
}

- (BOOL)raftIsLoginPage {
    return [_pageName isEqualToString:@"compose_login"];
}

#pragma mark - Content

- (void)raftAttachContentController:(UIViewController *)content
                           sendEvent:(void (^)(NSString *event, NSDictionary *data))sendEvent {
    NSAssert(_contentController == nil, @"Page content is attached once");
    if (_contentController != nil) {
        return;
    }
    _contentController = content;
    _sendEvent = [sendEvent copy];
    [self raftEmbedContentIfNeeded];
}

- (void)raftEmbedContentIfNeeded {
    UIViewController *content = _contentController;
    if (content == nil || !self.isViewLoaded || content.parentViewController == self) {
        return;
    }
    [self addChildViewController:content];
    content.view.frame = self.view.bounds;
    content.view.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    [self.view addSubview:content.view];
    [content didMoveToParentViewController:self];
}

- (BOOL)raftContentConsumesBackSwipeAtPoint:(CGPoint)locationInView {
    BOOL (^probe)(CGPoint) = self.raftBackSwipeContentProbe;
    UIView *contentView = _contentController.isViewLoaded ? _contentController.view : nil;
    if (probe == nil || contentView == nil || !self.isViewLoaded) {
        return NO;
    }
    return probe([self.view convertPoint:locationInView toView:contentView]);
}

- (void)raftSendEvent:(NSString *)event data:(NSDictionary *)data {
    void (^sendEvent)(NSString *, NSDictionary *) = _sendEvent;
    if (sendEvent == nil || event.length == 0) {
        return;
    }
    sendEvent(event, data ?: @{});
}

- (void)raftNotifyOverlayStatusBarAppearanceForWindow:(UIWindow *)window {
    UIWindowScene *scene = window.windowScene;
    if (scene != nil) {
        [[NSNotificationCenter defaultCenter] postNotificationName:@"RaftIosPageStatusBarAppearanceDidChange"
                                                            object:scene];
    }
}

- (void)raftSetDarkTheme:(BOOL)dark {
    if (_darkTheme != nil && _darkTheme.boolValue == dark) {
        return;
    }
    _darkTheme = @(dark);
    [self setNeedsStatusBarAppearanceUpdate];
    [self raftNotifyOverlayStatusBarAppearanceForWindow:self.viewIfLoaded.window];
}

- (UIScrollView *)raftStatusBarScrollToTopTrapView {
    return _raftStatusBarScrollToTopTrap;
}

- (void)raftSetStatusBarScrollToTopAvailable:(BOOL)available {
    _raftStatusBarScrollToTopAvailable = available;
    [self raftSyncStatusBarScrollToTopTrap];
}

- (void)raftInstallStatusBarScrollToTopTrapIfNeeded {
    if (_raftStatusBarScrollToTopTrap != nil || !self.isViewLoaded) {
        return;
    }
    RaftStatusBarScrollToTopTrapView *trap =
        [[RaftStatusBarScrollToTopTrapView alloc] initWithFrame:self.view.bounds];
    trap.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    trap.backgroundColor = UIColor.clearColor;
    trap.opaque = NO;
    trap.scrollEnabled = YES;
    trap.scrollsToTop = NO;
    trap.bounces = NO;
    trap.showsVerticalScrollIndicator = NO;
    trap.showsHorizontalScrollIndicator = NO;
    trap.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentNever;
    trap.panGestureRecognizer.enabled = NO;
    trap.pinchGestureRecognizer.enabled = NO;
    trap.isAccessibilityElement = NO;
    trap.accessibilityElementsHidden = YES;
    trap.delegate = self;
    [RaftIosComposeScrollEdgeEffects hideEdgeEffectsOnScrollView:trap];
    [self.view insertSubview:trap atIndex:0];
    _raftStatusBarScrollToTopTrap = trap;
}

- (BOOL)raftStatusBarScrollToTopTrapShouldBeActive {
    if (!_raftPageVisibleForStatusBarScrollToTop || !_raftStatusBarScrollToTopAvailable) {
        return NO;
    }
    if (self.isBeingDismissed || self.isMovingFromParentViewController) {
        return NO;
    }
    UINavigationController *nav = self.navigationController;
    if (nav != nil && nav.topViewController != self) {
        return NO;
    }
    if (self.presentedViewController != nil && !self.presentedViewController.isBeingDismissed) {
        return NO;
    }
    if (nav != nil && nav.presentedViewController != nil && !nav.presentedViewController.isBeingDismissed) {
        return NO;
    }
    for (UIViewController *ancestor = self.parentViewController; ancestor != nil; ancestor = ancestor.parentViewController) {
        if (ancestor.presentedViewController != nil && !ancestor.presentedViewController.isBeingDismissed) {
            return NO;
        }
    }
    return YES;
}

- (void)raftDisableCompetingScrollsToTopInView:(UIView *)view {
    if (view == nil || view == _raftStatusBarScrollToTopTrap) {
        return;
    }
    if ([view isKindOfClass:UIScrollView.class]) {
        UIScrollView *scrollView = (UIScrollView *)view;
        if (scrollView.scrollsToTop) {
            scrollView.scrollsToTop = NO;
        }
    }
    for (UIView *subview in view.subviews) {
        [self raftDisableCompetingScrollsToTopInView:subview];
    }
}

- (void)raftSyncStatusBarScrollToTopTrap {
    if (!self.isViewLoaded) {
        return;
    }
    [self raftInstallStatusBarScrollToTopTrapIfNeeded];
    RaftStatusBarScrollToTopTrapView *trap = _raftStatusBarScrollToTopTrap;
    if (trap == nil) {
        return;
    }
    CGRect bounds = self.view.bounds;
    CGFloat width = MAX(CGRectGetWidth(bounds), 1.0);
    CGFloat height = MAX(CGRectGetHeight(bounds), 1.0);
    CGRect targetFrame = CGRectMake(0.0, 0.0, width, height);
    if (!CGRectEqualToRect(trap.frame, targetFrame)) {
        trap.frame = targetFrame;
    }
    CGSize targetContentSize = CGSizeMake(width, height + 100.0);
    if (!CGSizeEqualToSize(trap.contentSize, targetContentSize)) {
        trap.contentSize = targetContentSize;
    }
    if (fabs(trap.contentOffset.y - 1.0) > 0.01 || fabs(trap.contentOffset.x) > 0.01) {
        [trap setContentOffset:CGPointMake(0.0, 1.0) animated:NO];
    }
    [RaftIosComposeScrollEdgeEffects hideEdgeEffectsOnScrollView:trap];
    BOOL active = [self raftStatusBarScrollToTopTrapShouldBeActive];
    if (active) {
        [self raftDisableCompetingScrollsToTopInView:self.view];
    }
    if (trap.scrollsToTop != active) {
        trap.scrollsToTop = active;
    }
}

- (void)raftKeyboardDidShowForStatusBarScrollToTop:(NSNotification *)notification {
    // Compose mounts its hidden IME UITextView dynamically when the keyboard opens; ensure its
    // default scrollsToTop=YES does not break uniqueness with our trap.
    if ([self raftStatusBarScrollToTopTrapShouldBeActive]) {
        [self raftSyncStatusBarScrollToTopTrap];
    }
}

#pragma mark - UIScrollViewDelegate

- (BOOL)scrollViewShouldScrollToTop:(UIScrollView *)scrollView {
    if (scrollView != _raftStatusBarScrollToTopTrap) {
        return YES;
    }
    if (![self raftStatusBarScrollToTopTrapShouldBeActive]) {
        return NO;
    }
    void (^hook)(void) = self.raftStatusBarScrollToTopHook;
    if (hook != nil) {
        hook();
    }
    // Keep contentOffset.y at 1.0 so repeat status-bar taps continue to trigger.
    return NO;
}

- (UIStatusBarStyle)preferredStatusBarStyle {
    if (_darkTheme == nil) {
        return UIStatusBarStyleDefault;
    }
    return _darkTheme.boolValue ? UIStatusBarStyleLightContent : UIStatusBarStyleDarkContent;
}

- (UIViewController *)childViewControllerForStatusBarStyle {
    return nil;
}

#pragma mark - Lifecycle

- (void)viewDidLoad {
    [super viewDidLoad];
    // Not a fixed white: under a dark app theme a pushed page flashed white until its first
    // composition painted the canvas (RaftCmpIos raftPaintHostCanvas).
    self.view.backgroundColor = self.raftInitialBackgroundColor ?: UIColor.systemBackgroundColor;
    [self raftInstallStatusBarScrollToTopTrapIfNeeded];
    [self raftEmbedContentIfNeeded];
    [self raftSyncStatusBarScrollToTopTrap];
    [self.navigationController setNavigationBarHidden:![self raftShowsNativeNavBar] animated:NO];
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(raftTabBarDidLayout:)
                                                 name:RaftIosTabBarController.didLayoutNotificationName
                                               object:nil];
    [self raftObserveVerticalBarEdge];
    [self raftLogFilePreviewLifecycleStage:@"did_load" animated:nil];
}

- (void)raftLogFilePreviewLifecycleStage:(NSString *)stage animated:(NSNumber *)animated {
    if (![_pageName isEqualToString:@"compose_file_preview"]) {
        return;
    }
    long long elapsedMs = (long long)llround(fmax(0.0, (NSProcessInfo.processInfo.systemUptime - _raftPageInitUptime) * 1000.0));
    NSString *animatedField = animated != nil ? (animated.boolValue ? @"true" : @"false") : @"none";
    NSString *message = [NSString stringWithFormat:
        @"file_preview_vc_lifecycle stage=%@ elapsedSinceInitMs=%lld animated=%@",
        stage ?: @"unknown",
        elapsedMs,
        animatedField];
    RaftIosDiagnosticsRecord(@"info", @"SlockFilePreview", message);
}

/// The vertical bar can move to the other edge with no resize and so no layout pass (a Split View
/// half moved to the other side), so the window facts are republished when the traits UIKit names
/// for it change. Those traits are iOS 27.1 API, reached at runtime like the edge itself.
- (void)raftObserveVerticalBarEdge {
    if (@available(iOS 17.0, *)) {
        NSString *key = @"systemTraitsAffectingVerticalBarEdge";
        if (![UITraitCollection respondsToSelector:NSSelectorFromString(key)]) {
            return;
        }
        NSArray *traits = [UITraitCollection valueForKey:key];
        if (traits.count > 0) {
            [self registerForTraitChanges:traits withAction:@selector(raftVerticalBarEdgeTraitsDidChange)];
        }
    }
}

- (void)raftNotifyVerticalBarNavigationChange {
    if (self.navigationController != nil) {
        [[NSNotificationCenter defaultCenter]
            postNotificationName:RaftPageViewControllerNavigationStackDidChangeNotification
                          object:self.navigationController];
    }
    SEL refreshSelector = NSSelectorFromString(@"refreshForCurrentVerticalBar");
    if (self.raftSideActionHost != nil && [self.raftSideActionHost respondsToSelector:refreshSelector]) {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Warc-performSelector-leaks"
        [self.raftSideActionHost performSelector:refreshSelector];
#pragma clang diagnostic pop
    }
}

- (void)raftScheduleVerticalBarNavigationChange {
    if (_raftVerticalBarNavigationChangePending) {
        return;
    }
    _raftVerticalBarNavigationChangePending = YES;
    __weak typeof(self) weakSelf = self;
    dispatch_async(dispatch_get_main_queue(), ^{
        RaftPageViewController *strongSelf = weakSelf;
        if (strongSelf == nil) {
            return;
        }
        strongSelf->_raftVerticalBarNavigationChangePending = NO;
        if (strongSelf.navigationController == nil && strongSelf.viewIfLoaded.window == nil) {
            return;
        }
        [strongSelf raftNotifyVerticalBarNavigationChange];
    });
}

- (void)raftVerticalBarEdgeTraitsDidChange {
    [self raftPublishAdaptivePaneForCurrentBounds:@"verticalBarEdge"];
    // Defer notification & side-action bar updates to the next main-queue turn so UIKit finishes
    // its trait-propagation traversal before any ancestor childViewControllers/subviews change
    // (Hands 14eb07bb: NSGenericException collection mutated while enumerated).
    [self raftScheduleVerticalBarNavigationChange];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    [self raftRefreshNavigationGeometry];
    [self raftPublishAdaptivePaneForCurrentBounds:@"layout"];
    [self raftPublishWindowInsets];
    // iOS 26+: no system scroll edge effect (Reduce Transparency keyline under the status bar)
    // on Compose's internal scroll views.
    [RaftIosComposeScrollEdgeEffects hideInView:self.view];
    [self raftSyncStatusBarScrollToTopTrap];
    // Attach the native UIMenu outside-tap pass-through guard directly to the live UIWindow
    // (works on SwiftUI's default WindowGroup UIWindow as well as RaftIosWindow).
    [RaftIosNativeMenuTouchGuardInstaller installIfNeededInWindow:self.view.window];
    if (self.raftNativeNavBarLayoutHook != nil) {
        self.raftNativeNavBarLayoutHook(@"layout");
    }
}

/// The native tab bar laid out: it decides how much of the iPhone Duo side column it takes, so
/// the window facts are republished now that the bar's size is known.
- (void)raftTabBarDidLayout:(NSNotification *)notification {
    [self raftPublishAdaptivePaneForCurrentBounds:@"tabBarLayout"];
}

- (void)viewSafeAreaInsetsDidChange {
    [super viewSafeAreaInsetsDidChange];
    [self raftPublishWindowInsets];
}

- (BOOL)raftIsPresentedAsSheetInWindow:(UIWindow *)window {
    UIViewController *presented = self.navigationController ?: self;
    if (presented.presentingViewController == nil ||
        ![RaftIosWindowInsetsPublisher isSheetStyle:presented.modalPresentationStyle]) {
        return NO;
    }
    if (window == nil) {
        return YES;
    }
    UIView *presentedView = presented.presentationController.presentedView;
    if (presentedView == nil) {
        return YES;
    }
    return !CGRectEqualToRect(presentedView.frame, window.bounds);
}

- (void)viewWillAppear:(BOOL)animated {
    [super viewWillAppear:animated];
    [self raftLogFilePreviewLifecycleStage:@"will_appear" animated:@(animated)];
    [self raftTrackNavTransitionIfNeededAnimated:animated];
    _raftToastPageAppearing = YES;
    _raftPageVisibleForStatusBarScrollToTop = YES;
    [self raftSyncStatusBarScrollToTopTrap];
    UIWindow *window = self.viewIfLoaded.window;
    void (^overlaySceneHook)(UIWindowScene * _Nullable) = self.raftToastOverlaySceneHook;
    if (overlaySceneHook != nil) {
        overlaySceneHook(window.windowScene);
    }
    void (^toastAvoidHook)(BOOL) = self.raftToastAvoidanceActiveHook;
    if (toastAvoidHook != nil) {
        toastAvoidHook(![self raftIsPresentedAsSheetInWindow:window]);
    }
    [self raftNotifyOverlayStatusBarAppearanceForWindow:window];
    // PROTOTYPE: a native-bar page shows the real bar (animated with the push / pop); when
    // transitioning between a mapped page and an unmapped page, pass `animated` so UIKit slides
    // the bar smoothly instead of snapping at frame 0. Root/initial appearance (`!animated`)
    // stays instant.
    UINavigationController *nav = self.navigationController;
    BOOL shouldHideNavBar = ![self raftShowsNativeNavBar];
    BOOL animateNavBar = animated && (self.raftUsesNativeNavBar || (nav != nil && !nav.isNavigationBarHidden));
    [nav setNavigationBarHidden:shouldHideNavBar animated:animateNavBar];
    [self raftNotifyVerticalBarNavigationChange];
}

- (nullable NSString *)raftTraceSurface {
    if (!self.raftIsAppShellPage) {
        return _raftStaticTraceSurface;
    }
    NSString *windowId = [_pageData[RaftHostWindowIdKey] isKindOfClass:NSString.class]
        ? (NSString *)_pageData[RaftHostWindowIdKey] : nil;
    NSString *shellInitialTab = [_pageData[@"slockInitialTab"] isKindOfClass:NSString.class]
        ? (NSString *)_pageData[@"slockInitialTab"] : nil;
    return [SharedRaftIosHostHooks.shared navTraceSurfacePageName:_pageName
                                                threadPayloadJson:nil
                                                    serverPageTab:nil
                                                  shellInitialTab:shellInitialTab
                                                         windowId:windowId];
}

- (void)raftTrackNavTransitionIfNeededAnimated:(BOOL)animated {
    if (!animated) {
        return;
    }
    id<UIViewControllerTransitionCoordinator> coordinator = self.transitionCoordinator;
    if (coordinator == nil) {
        return;
    }
    UIViewController *fromController =
        [coordinator viewControllerForKey:UITransitionContextFromViewControllerKey];
    UIViewController *toController =
        [coordinator viewControllerForKey:UITransitionContextToViewControllerKey];
    if (toController != self ||
        ![fromController isKindOfClass:RaftPageViewController.class] ||
        ![toController isKindOfClass:RaftPageViewController.class]) {
        return;
    }
    NSString *navKind = nil;
    if (self.isMovingToParentViewController) {
        navKind = @"push";
    } else if (fromController.isMovingFromParentViewController) {
        navKind = @"pop";
    } else {
        return;
    }
    RaftPageViewController *fromPageController = (RaftPageViewController *)fromController;
    uint64_t token = [RaftIosDisplayLinkJankTracker
        beginNavTransitionWithKind:navKind
                          fromPage:fromPageController.raftPageName ?: @""
                            toPage:self.raftPageName ?: @""
                       fromSurface:[fromPageController raftTraceSurface]
                         toSurface:[self raftTraceSurface]
                       interactive:coordinator.isInteractive];
    if (token == 0) {
        return;
    }
    [coordinator animateAlongsideTransition:nil
                                 completion:^(id<UIViewControllerTransitionCoordinatorContext> context) {
        NSString *outcome = context.isCancelled ? @"cancelled" : @"completed";
        [RaftIosDisplayLinkJankTracker endNavTransitionWithToken:token outcome:outcome];
    }];
}

/// PROTOTYPE: true when this page owns a visible native UINavigationBar (not declined/hidden).
- (BOOL)raftUsesVisibleNativeNavBar {
    return self.raftUsesNativeNavBar && !self.raftNativeNavBarHeadHidden;
}

/// PROTOTYPE: the real bar shows for a native-bar page while one of its heads publishes. It also
/// shows while it holds the Duo side column's buttons (RaftIosSideActionHost).
- (BOOL)raftShowsNativeNavBar {
    return [self raftUsesVisibleNativeNavBar] || self.raftSideActionsShown;
}

- (void)raftSyncNativeNavBarPopGestures {
    self.fd_prefersNavigationBarHidden = ![self raftShowsNativeNavBar];
    // The system interactive pop gesture swipes a visible native-bar page back; whenever a mapped
    // page declines or hides the native bar, hand swipe-back back to FDFullscreenPopGesture
    // instead of leaving both pop gestures disabled.
    self.fd_interactivePopDisabled = [self raftUsesVisibleNativeNavBar];
    if (RaftNativeNavProto.enabled) {
        UINavigationController *nav = self.navigationController;
        if (nav != nil && nav.topViewController == self && nav.transitionCoordinator == nil) {
            nav.interactivePopGestureRecognizer.enabled = [self raftShouldEnableSystemInteractivePopGesture];
        }
    }
}

- (void)setRaftSideActionsShown:(BOOL)raftSideActionsShown {
    if (_raftSideActionsShown == raftSideActionsShown) {
        return;
    }
    _raftSideActionsShown = raftSideActionsShown;
    self.fd_prefersNavigationBarHidden = ![self raftShowsNativeNavBar];
    if (self.navigationController.topViewController == self) {
        [self.navigationController setNavigationBarHidden:![self raftShowsNativeNavBar] animated:NO];
    }
    [self raftPublishWindowInsets];
}

- (void)setRaftNativeNavBarHeadHidden:(BOOL)raftNativeNavBarHeadHidden {
    _raftNativeNavBarHeadHidden = raftNativeNavBarHeadHidden;
    [self raftSyncNativeNavBarPopGestures];
}

- (BOOL)raftShouldEnableSystemInteractivePopGesture {
    return [self raftUsesVisibleNativeNavBar] && !self.raftNativeNavBarInterceptsBack;
}

- (void)setRaftNativeNavBarInterceptsBack:(BOOL)raftNativeNavBarInterceptsBack {
    if (_raftNativeNavBarInterceptsBack == raftNativeNavBarInterceptsBack) {
        return;
    }
    _raftNativeNavBarInterceptsBack = raftNativeNavBarInterceptsBack;
    [self raftSyncNativeNavBarPopGestures];
}

- (void)setRaftUsesNativeNavBar:(BOOL)raftUsesNativeNavBar {
    _raftUsesNativeNavBar = raftUsesNativeNavBar;
    [self raftSyncNativeNavBarPopGestures];
}

// Page visibility: the embedded Compose controller receives these appearance callbacks (automatic
// child forwarding); its lifecycle drives the viewDidAppear / viewDidDisappear pager events
// (RaftPagerHost), so they are not sent again here.
- (void)viewDidAppear:(BOOL)animated {
    [super viewDidAppear:animated];
    [self raftLogFilePreviewLifecycleStage:@"did_appear" animated:@(animated)];
    _raftToastPageAppearing = YES;
    _raftPageVisibleForStatusBarScrollToTop = YES;
    [self raftSyncStatusBarScrollToTopTrap];
    UIWindow *window = self.viewIfLoaded.window;
    void (^overlaySceneHook)(UIWindowScene * _Nullable) = self.raftToastOverlaySceneHook;
    if (overlaySceneHook != nil) {
        overlaySceneHook(window.windowScene);
    }
    void (^toastAvoidHook)(BOOL) = self.raftToastAvoidanceActiveHook;
    if (toastAvoidHook != nil) {
        toastAvoidHook(![self raftIsPresentedAsSheetInWindow:window]);
    }
    [self raftNotifyOverlayStatusBarAppearanceForWindow:window];
    [self.navigationController setNavigationBarHidden:![self raftShowsNativeNavBar] animated:NO];
    // PROTOTYPE: the system edge swipe for native-bar pages (FD's full-page pan stays off for
    // them through fd_interactivePopDisabled); FD keeps the swipe for every other page. Switched
    // only once the page is shown: disabling a recogniser mid-swipe would cancel it.
    if (RaftNativeNavProto.enabled) {
        self.navigationController.interactivePopGestureRecognizer.enabled =
            [self raftShouldEnableSystemInteractivePopGesture];
    }
    if (self.raftNativeNavBarLayoutHook != nil) {
        self.raftNativeNavBarLayoutHook(@"appear");
    }
    _raftAdaptivePanePublishingActive = YES;
    [self raftPublishAdaptivePaneForCurrentBounds:@"appear"];
    [self raftPublishWindowInsets];
    [self raftNotifyVerticalBarNavigationChange];
    [RaftIosComposeScrollEdgeEffects hideInView:self.view];
    [RaftIosNativeMenuTouchGuardInstaller installIfNeededInWindow:self.view.window];
    [RaftIosDisplayLinkJankTracker noteRoute:self.raftPageName operation:@"page_appear"];
    BOOL reappeared = _raftHasHostAppeared;
    _raftHasHostAppeared = YES;
    if (self.raftIsAppShellPage) {
        [self raftAppShellDidAppear];
    }
    if (reappeared) {
        [self raftSendEvent:RaftHostPageDidReappearPagerEvent data:@{}];
    }
}

/// Back on the shell (a pushed page was popped): tell the shared shell directly, because its
/// Compose pageDidAppear does not reliably follow a native pop.
- (void)raftAppShellDidAppear {
    if (!self.raftIsAppShellPage) {
        return;
    }
    [self raftSendEvent:RaftAppShellHostDidAppearPagerEvent data:@{}];
}

/// Presenting `SFSafariViewController` (e.g. a runtime OAuth sign-in page opened through
/// `openUrl(browser = true)`) temporarily covers the page while the person signs in and returns:
/// unlike a Raft navigation push or modal page, it must not dismiss open overlays (which would
/// close `ComputerRuntimeSignInDialog` and cancel the running Computer login).
- (BOOL)raftIsPresentingExternalBrowser {
    if (self.isBeingDismissed || self.isMovingFromParentViewController) {
        return NO;
    }
    for (UIViewController *controller = self; controller != nil; controller = controller.parentViewController) {
        if ([controller.presentedViewController isKindOfClass:SFSafariViewController.class]) {
            return YES;
        }
    }
    UIViewController *toController =
        [self.transitionCoordinator viewControllerForKey:UITransitionContextToViewControllerKey];
    return [toController isKindOfClass:SFSafariViewController.class];
}

- (void)viewWillDisappear:(BOOL)animated {
    [super viewWillDisappear:animated];
    _raftToastPageAppearing = NO;
    _raftPageVisibleForStatusBarScrollToTop = NO;
    [self raftSyncStatusBarScrollToTopTrap];
    void (^toastAvoidHook)(BOOL) = self.raftToastAvoidanceActiveHook;
    if (toastAvoidHook != nil) {
        toastAvoidHook(NO);
    }
    // Overlays (CMP popups and dialogs, layers of this window) close while the page still
    // composes: once covered it stops, and an overlay left open sits over the next page.
    // An external browser sheet (`SFSafariViewController`) is a transient return-to-dialog detour,
    // not a Raft page push.
    if (![self raftIsPresentingExternalBrowser]) {
        void (^coverHook)(void) = self.raftPageWillBeCoveredHook;
        if (coverHook != nil) {
            coverHook();
        }
    }
    _raftAdaptivePanePublishingActive = NO;
    [self raftInvalidateAdaptiveNavigation];
}

- (void)viewDidDisappear:(BOOL)animated {
    [super viewDidDisappear:animated];
    _raftPageVisibleForStatusBarScrollToTop = NO;
    [self raftSyncStatusBarScrollToTopTrap];
}

- (void)viewWillTransitionToSize:(CGSize)size
       withTransitionCoordinator:(id<UIViewControllerTransitionCoordinator>)coordinator {
    [super viewWillTransitionToSize:size withTransitionCoordinator:coordinator];
    [self raftInvalidateAdaptiveNavigation];
    __weak typeof(self) weakSelf = self;
    [coordinator animateAlongsideTransition:nil completion:^(__unused id<UIViewControllerTransitionCoordinatorContext> context) {
        [weakSelf raftPublishAdaptivePaneForCurrentBounds:@"viewWillTransition"];
        [weakSelf raftPublishWindowInsets];
    }];
}

- (void)traitCollectionDidChange:(UITraitCollection *)previousTraitCollection {
    [super traitCollectionDidChange:previousTraitCollection];
    if (previousTraitCollection == nil ||
        previousTraitCollection.horizontalSizeClass != self.traitCollection.horizontalSizeClass ||
        previousTraitCollection.verticalSizeClass != self.traitCollection.verticalSizeClass) {
        [self raftPublishAdaptivePaneForCurrentBounds:@"sizeClass"];
    }
    if (previousTraitCollection != nil &&
        previousTraitCollection.userInterfaceStyle != self.traitCollection.userInterfaceStyle) {
        // The CMP theme follows the trait itself (RaftTheme); this is the Kuikly pager event pages
        // that track night mode (BasePager.isNightMode) listen to.
        BOOL night = self.traitCollection.userInterfaceStyle == UIUserInterfaceStyleDark;
        [self raftSendEvent:RaftThemeDidChangePagerEvent data:@{ @"isNightMode": @(night) }];
    }
}

#pragma mark - Adaptive navigation (A4 native primitives)

// Shared admission remains false until the entire restore protocol works.
- (void)raftInvalidateAdaptiveNavigation {
    _raftNavigationRevision += 1;
}

- (void)raftRefreshNavigationGeometry {
    UIWindow *window = self.viewIfLoaded.window;
    NSString *geometry = [NSString stringWithFormat:@"%@|%@|%g", NSStringFromCGRect(window.bounds),
                          NSStringFromCGRect(self.viewIfLoaded.bounds), window.screen.scale];
    if (![_raftNavigationGeometry isEqual:geometry]) {
        _raftNavigationGeometry = geometry;
        [self raftInvalidateAdaptiveNavigation];
    }
}

- (RaftPageViewController *)raftAdaptiveNavigationTarget {
    // Never fall back to the key window/top controller: a stale module must not acquire a new owner.
    if (self.raftIsAppShellPage || ![_pageName isEqualToString:@"compose_thread"]) return nil;
    UINavigationController *nav = self.navigationController;
    UIWindow *window = self.viewIfLoaded.window;
    if (!_raftAdaptivePanePublishingActive || window == nil || !window.isKeyWindow ||
        window.windowScene.activationState != UISceneActivationStateForegroundActive ||
        nav.topViewController != self || nav.viewControllers.count < 2 ||
        nav.transitionCoordinator != nil || self.transitionCoordinator != nil ||
        self.presentedViewController != nil || nav.presentedViewController != nil ||
        self.isBeingDismissed || self.isMovingFromParentViewController ||
        window.bounds.size.width < 744.0) return nil; // shared DualPaneMinimumWidthDp
    // A SwiftUI/container ancestor can present a sheet without disappearing this child.
    for (UIViewController *ancestor = self.parentViewController; ancestor; ancestor = ancestor.parentViewController) {
        if (ancestor.presentedViewController || ancestor.transitionCoordinator || ancestor.isBeingDismissed) return nil;
    }
    UIViewController *previous = nav.viewControllers[nav.viewControllers.count - 2];
    if (![previous isKindOfClass:RaftPageViewController.class] ||
        !((RaftPageViewController *)previous).raftIsAppShellPage) return nil;
    return (RaftPageViewController *)previous;
}

- (NSDictionary *)raftAdaptiveNavigationContext:(RaftPageViewController *)target {
    [self raftRefreshNavigationGeometry];
    return target ? @{ @"sourceControllerToken": _raftControllerToken,
                       @"targetControllerToken": target->_raftControllerToken,
                       @"sourceRevision": @(_raftNavigationRevision),
                       @"geometry": _raftNavigationGeometry ?: @"" } : @{};
}

// Returns YES when any active text input inside `view` holds uncommitted IME marked text
// (Pinyin/Kana/Hangul). Adoption must defer until composition ends rather than popping mid-IME.
static BOOL RaftViewHasMarkedTextInput(UIView *view) {
    if (view == nil) return NO;
    if (view.isFirstResponder && [view conformsToProtocol:@protocol(UITextInput)]) {
        id<UITextInput> input = (id<UITextInput>)view;
        if ([input respondsToSelector:@selector(markedTextRange)] && input.markedTextRange != nil) {
            return YES;
        }
    }
    for (UIView *subview in view.subviews) {
        if (RaftViewHasMarkedTextInput(subview)) return YES;
    }
    return NO;
}

static const NSInteger RaftCmpManagedEditorRefTag = -1;

// CMP text fields are owned by Compose rather than Kuikly UITextViews; shared persists and
// fences the draft snapshot across prepare/commit and sends refTag == -1. Native still binds
// the session to this controller's loaded view and rejects whenever an active UITextInput
// holds uncommitted IME markedTextRange.
- (UITextView *)raftAdaptiveEditor {
    return nil;
}

- (NSDictionary *)raftAdaptiveNavigation:(NSDictionary *)params {
    NSAssert(NSThread.isMainThread, @"Adaptive navigation must execute on the main thread");
    NSString *(^string)(NSString *) = ^NSString *(NSString *key) {
        return [params[key] isKindOfClass:NSString.class] ? params[key] : @"";
    };
    NSString *requestId = string(@"requestId");
    NSString *action = string(@"action");
    NSString *token = string(@"token");
    if ([action isEqual:@"cancel"]) {
        if ([_raftPreparedCmpRequestId isEqual:requestId]) {
            _raftPreparedCmpEditorState = nil;
            _raftPreparedCmpRequestId = nil;
        }
        return [_raftNavigationSession cancel:requestId token:token];
    }
    RaftPageViewController *target = [self raftAdaptiveNavigationTarget];
    NSDictionary *context = [self raftAdaptiveNavigationContext:target];
    NSTimeInterval now = NSProcessInfo.processInfo.systemUptime;
    if ([action isEqual:@"prepare"]) {
        NSDictionary *expectedEditor = [params[@"expectedEditor"] isKindOfClass:NSDictionary.class]
            ? params[@"expectedEditor"] : nil;
        NSString *expectedText = expectedEditor[@"text"];
        NSNumber *expectedRefTag = [expectedEditor[@"refTag"] isKindOfClass:NSNumber.class]
            ? expectedEditor[@"refTag"] : nil;
        id editor = nil;
        NSDictionary *editorState = nil;
        BOOL cmpManaged = NO;
        if (expectedRefTag != nil && expectedRefTag.integerValue == RaftCmpManagedEditorRefTag) {
            UIView *hostView = self.viewIfLoaded;
            if (hostView != nil &&
                [expectedText isKindOfClass:NSString.class] &&
                !RaftViewHasMarkedTextInput(hostView)) {
                editor = hostView;
                editorState = @{ @"text": [expectedText copy], @"cmpManaged": @YES };
                cmpManaged = YES;
            }
        } else {
            UITextView *nativeEditor = [self raftAdaptiveEditor];
            editor = nativeEditor;
            editorState = RaftAdaptiveEditorSnapshot(nativeEditor);
            if (![expectedText isKindOfClass:NSString.class] || ![editorState[@"text"] isEqual:expectedText]) {
                editorState = nil;
            }
        }
        NSDictionary *result = [_raftNavigationSession prepare:requestId context:context
                                                         editor:editor editorState:editorState now:now];
        if ([result[@"status"] isEqual:@"prepared"]) {
            _raftNavigationTarget = target;
            _raftNavigationWindow = self.viewIfLoaded.window;
            _raftPreparedCmpEditorState = cmpManaged ? editorState : nil;
            _raftPreparedCmpRequestId = cmpManaged ? [requestId copy] : nil;
        }
        return result;
    }
    if (![action isEqual:@"commit"]) {
        return @{ @"requestId": requestId, @"status": @"rejected", @"reason": @"invalid_action" };
    }
    // Keep the destination alive through pop. Never use a source callback as the success receipt.
    RaftPageViewController *preparedTarget = _raftNavigationTarget;
    if (target != preparedTarget || self.viewIfLoaded.window != _raftNavigationWindow) context = @{};
    id editor = nil;
    NSDictionary *editorState = nil;
    if (_raftPreparedCmpEditorState != nil && [_raftPreparedCmpRequestId isEqual:requestId]) {
        UIView *hostView = self.viewIfLoaded;
        if (hostView != nil && !RaftViewHasMarkedTextInput(hostView)) {
            editor = hostView;
            editorState = _raftPreparedCmpEditorState;
        }
    } else {
        UITextView *nativeEditor = [self raftAdaptiveEditor];
        editor = nativeEditor;
        editorState = RaftAdaptiveEditorSnapshot(nativeEditor);
    }
    NSDictionary *result = [_raftNavigationSession commit:requestId token:token context:context
                                                   editor:editor editorState:editorState now:now perform:^BOOL {
        UINavigationController *nav = self.navigationController;
        // Synchronous removal: UIKit stack mutation and its readback occur in this main-thread turn.
        // No asynchronous animation completion can race a subsequent user navigation.
        if (nav.topViewController != self || nav.viewControllers.count < 2 ||
            nav.viewControllers[nav.viewControllers.count - 2] != preparedTarget) return NO;
        UIViewController *removed = [nav popViewControllerAnimated:NO];
        return removed == self && nav.topViewController == preparedTarget &&
            ![nav.viewControllers containsObject:self];
    }];
    if ([_raftPreparedCmpRequestId isEqual:requestId]) {
        _raftPreparedCmpEditorState = nil;
        _raftPreparedCmpRequestId = nil;
    }
    NSMutableDictionary *receipt = [result mutableCopy];
    receipt[@"sourceControllerToken"] = _raftControllerToken;
    receipt[@"targetControllerToken"] = preparedTarget ? preparedTarget->_raftControllerToken : @"";
    // The destination revalidates requestId/authority before consuming any recovery state.
    // Failure or a missing receipt never permits shared to consume the anchor.
    if (preparedTarget) {
        [preparedTarget raftSendEvent:RaftAdaptiveNativeCommitResultEvent data:receipt];
    }
    return receipt;
}

#pragma mark - Host facts

- (void)raftPublishAdaptivePaneForCurrentBounds:(NSString *)reason {
    if (!_raftAdaptivePanePublishingActive) {
        return;
    }
    // Only this page's own window: the key window can belong to another Raft scene (Split View,
    // two windows, iPhone Duo), whose size would drive this page's layout. The next layout pass in
    // a window publishes.
    UIWindow *window = self.viewIfLoaded.window;
    if (window == nil) {
        return;
    }
    CGSize size = window.bounds.size;
    CGFloat scale = window.screen.scale ?: UIScreen.mainScreen.scale;
    NSDictionary *payload =
        [_raftAdaptivePanePublisher nextPayloadWithWidthPoints:size.width
                                                  heightPoints:size.height
                                                         scale:scale
                                                  sideColumn:RaftIosSideColumnIsActive(window)
                                                     stripEdge:RaftIosSideColumnEdgeName(window)
                                             stripWidthPoints:RaftIosSideColumnWidthPoints(window)
                                    nativeTabBarHeightPoints:RaftIosNativeTabBarHeightPoints(window)
                                             reservedRegions:RaftIosReservedRegions(window)
                                                display:RaftIosDuoDisplayName(window)];
    if (payload == nil) {
        return;
    }
    [self raftSendEvent:RaftAdaptivePanePagerEvent data:payload];
    NSString *message =
        [NSString stringWithFormat:
            @"ios_window_facts page=%@ widthPx=%@ heightPx=%@ density=%@ posture=flat hSizeClass=%ld vSizeClass=%ld "
            @"sideColumn=%@ stripEdge=%@ stripWidthPt=%@ nativeTabBarHeightPt=%@ reservedRegions=%@ display=%@ reason=%@",
            _pageName ?: @"unknown",
            payload[@"widthPx"],
            payload[@"heightPx"],
            payload[@"density"],
            (long)self.traitCollection.horizontalSizeClass,
            (long)self.traitCollection.verticalSizeClass,
            payload[@"sideColumn"],
            payload[@"stripEdge"],
            payload[@"stripWidthPt"],
            payload[@"nativeTabBarHeightPt"],
            payload[@"reservedRegions"],
            payload[@"display"],
            reason ?: @"unknown"];
    RaftIosDiagnosticsRecord(@"info", @"SlockAdaptivePane", message);
}

/**
 * Live window insets (the Android host's slockWindowInsetsChanged contract): this page view's
 * safe area on all four edges in pixels, replacing the attach-time pageData seed. The safe area
 * already includes the status bar on whichever edge it is; statusBarFrame is not used for insets
 * (a right-edge status bar's frame height can be the whole window). Deduplicated.
 */
- (void)raftPublishWindowInsets {
    UIView *view = self.viewIfLoaded;
    UIWindow *window = view.window;
    if (window == nil || _sendEvent == nil) {
        return;
    }
    CGFloat scale = window.screen.scale ?: UIScreen.mainScreen.scale;
    BOOL statusBarHidden = window.windowScene.statusBarManager.isStatusBarHidden;
    NSString *windowId = [_pageData[RaftHostWindowIdKey] isKindOfClass:NSString.class]
        ? _pageData[RaftHostWindowIdKey] : RaftPageWindowId(_raftControllerToken);
    // The content of a page or form sheet (the router presents pages in a navigation controller):
    // its own top safe area is about 0, so shared keeps the sheet's header off its top edge. A
    // sheet that adapts to full screen (compact height) is not one.
    BOOL presentedAsSheet = [self raftIsPresentedAsSheetInWindow:window];
    if (_raftToastPageAppearing) {
        void (^toastAvoidHook)(BOOL) = self.raftToastAvoidanceActiveHook;
        if (toastAvoidHook != nil) {
            toastAvoidHook(!presentedAsSheet);
        }
    }
    // The bar that holds the Duo side column's buttons draws them in the vertical bar; its top
    // band is not the page's, so the page keeps the navigation controller's safe area.
    UIEdgeInsets insets = [RaftIosWindowInsetsPublisher resolvedInsetsWithPage:view.safeAreaInsets
                                                       navigationController:self.navigationController.view.safeAreaInsets
                                                               sideActionsShown:self.raftSideActionsShown && self.navigationController != nil];
    NSDictionary *payload = [_raftWindowInsetsPublisher nextPayloadWithInsets:insets
                                                                        scale:scale
                                                              statusBarHidden:statusBarHidden
                                                             presentedAsSheet:presentedAsSheet
                                                                     windowId:windowId];
    if (payload == nil) {
        return;
    }
    [self raftSendEvent:RaftWindowInsetsPagerEvent data:payload];
}

- (NSDictionary *)p_mergeHostContextIntoPageData:(NSDictionary *)pageParam {
    NSMutableDictionary *mParam = [(pageParam ?: @{}) mutableCopy];
    RaftPagePutHostTimeContextIfMissing(mParam);
    // iOS pageData safeAreaInsets are reported in native pixels, while shared Compose layout
    // uses dp. Mark the unit so shared safe-area helpers convert through LocalDensity (on iOS the
    // Compose density is the screen scale) instead of treating 102px as 102dp.
    mParam[@"slockNativeSafeAreaInsetsArePixels"] = @YES;
    // Provisional seed only (the page has no window yet): the key window's safe area, replaced by
    // this page's first live slockWindowInsetsChanged.
    UIWindow *window = RaftPageCurrentKeyWindow();
    CGFloat scale = window.screen.scale ?: UIScreen.mainScreen.scale;
    [mParam addEntriesFromDictionary:[RaftIosWindowInsetsPublisher pageDataSeedWithInsets:window.safeAreaInsets
                                                                                     scale:scale]];
    // Always this controller's own key: an id inherited through pageData would name another page.
    mParam[RaftHostWindowIdKey] = RaftPageWindowId(_raftControllerToken);
    // Parity with Android RaftCmpActivity.putKuiklyVerificationFlagsIfMissing():
    // enable BasePager store-threading verification in Debug builds only (never Release).
#ifdef DEBUG
    if (mParam[@"slockKuiklyVerifyThread"] == nil) {
        mParam[@"slockKuiklyVerifyThread"] = @YES;
    }
    if (mParam[@"slockKuiklyVerifyReactiveObserver"] == nil) {
        mParam[@"slockKuiklyVerifyReactiveObserver"] = @YES;
    }
#else
    if (mParam[@"slockKuiklyVerifyThread"] == nil) {
        mParam[@"slockKuiklyVerifyThread"] = @NO;
    }
    if (mParam[@"slockKuiklyVerifyReactiveObserver"] == nil) {
        mParam[@"slockKuiklyVerifyReactiveObserver"] = @NO;
    }
#endif
    return mParam;
}

- (void)dealloc {
    _raftStatusBarScrollToTopTrap.delegate = nil;
    [[NSNotificationCenter defaultCenter] removeObserver:self];
    // The shared inset map is keyed per controller; drop this page's entry so it does not live for
    // the whole session. The shared registry is main-thread only.
    NSString *windowId = [_pageData[RaftHostWindowIdKey] isKindOfClass:NSString.class]
        ? [_pageData[RaftHostWindowIdKey] copy] : nil;
    BOOL isAppShell = [_pageName isEqualToString:RaftAppShellPageName];
    if (windowId.length > 0) {
        dispatch_async(dispatch_get_main_queue(), ^{
            [SharedRaftIosHostHooks.shared forgetPageWindowInsetsWindowId:windowId];
            if (isAppShell) {
                [SharedRaftIosHostHooks.shared forgetAppShellNavTraceSurfaceWindowId:windowId];
            }
        });
    }
}

@end
