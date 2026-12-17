#import <UIKit/UIKit.h>
NS_ASSUME_NONNULL_BEGIN

/**
 * Posted (with `object = self.navigationController`) when a page appears or the window's vertical
 * bar traits change, so the shell's vertical-bar tab host stays synchronized across pushed pages.
 */
FOUNDATION_EXTERN NSString *const RaftPageViewControllerNavigationStackDidChangeNotification;

/**
 * The page host on iOS: one per pushed/presented page (the former KuiklyRenderViewController).
 *
 * Hosts the page's Compose Multiplatform view controller as a child (created by
 * `RaftPageControllerFactory` and attached with -raftAttachContentController:sendEvent:) and keeps
 * the native host duties: the pageData host context (time, pixel safe areas, window id), live
 * window insets, adaptive pane facts, theme changes, the status bar style, and the dormant
 * adaptive navigation transaction. Hardware keys (Tab
 * focus traversal) are handled by the Compose controller itself. Host -> page events go through the CMP page's
 * `RaftHostEvents` (pager events, the Kuikly `sendWithEvent` counterpart).
 */
@interface RaftPageViewController : UIViewController

@property (nonatomic, copy, readonly) NSString *raftPageName;
/** The page's pageData with the host context merged in (what the CMP page is created with). */
@property (nonatomic, copy, readonly) NSDictionary *raftPageData;
@property (nonatomic, assign, readonly) BOOL raftIsAppShellPage;
@property (nonatomic, assign, readonly) BOOL raftIsLoginPage;
/**
 * Container background until the page paints its own canvas colour (set before the view loads;
 * the factory passes the last canvas colour a CMP page reported). Nil: systemBackgroundColor.
 */
@property (nonatomic, strong, nullable) UIColor *raftInitialBackgroundColor;

/**
 * PROTOTYPE (native nav bar): the page's head is the navigation controller's real
 * UINavigationBar (the CMP page publishes title / actions through RaftNativeNavBarBridge)
 * instead of a Compose header, and back is the system interactive pop gesture. Set by
 * `RaftPageControllerFactory` before the view loads.
 */
@property (nonatomic, assign) BOOL raftUsesNativeNavBar;
/** PROTOTYPE: no head on screen publishes (a shell tab with its own Compose head): bar hidden. */
@property (nonatomic, assign) BOOL raftNativeNavBarHeadHidden;
/**
 * PROTOTYPE: true while the page's published native nav bar intercepts Back (e.g. an open
 * Tasks/Files cover on a phone or an in-page sub-view), so the system edge pop yields to the
 * cover's own back swipe instead of popping the whole page.
 */
@property (nonatomic, assign) BOOL raftNativeNavBarInterceptsBack;
/** PROTOTYPE: keeps the Swift RaftNativeNavBarHost alive with the page. */
@property (nonatomic, strong, nullable) id raftNativeNavBarHost;
/**
 * The page's iPhone Duo side column is its navigation bar buttons, drawn by the system in the
 * vertical bar (RaftIosSideActionHost): the navigation bar shows while it holds them.
 */
@property (nonatomic, assign) BOOL raftSideActionsShown;
/** Keeps the Swift RaftIosSideActionHost alive with the page. */
@property (nonatomic, strong, nullable) id raftSideActionHost;
/** Keeps the iOS 26+ native Liquid Glass Home server switcher host alive with the page (#proj-mobile:#369). */
@property (nonatomic, strong, nullable) id raftNativeServerSwitcherHost;
/** PROTOTYPE: called after layout / appearance (reason), for the large-title scroll mirror. */
@property (nonatomic, copy, nullable) void (^raftNativeNavBarLayoutHook)(NSString *reason);

/**
 * @param pageName the page name (the former Kuikly `@Page` name)
 * @param pageData the page's pageData; host context keys are added when missing
 */
- (instancetype)initWithPageName:(NSString *)pageName pageData:(NSDictionary *)pageData NS_DESIGNATED_INITIALIZER;
- (instancetype)initWithNibName:(nullable NSString *)nibNameOrNil bundle:(nullable NSBundle *)nibBundleOrNil NS_UNAVAILABLE;
- (nullable instancetype)initWithCoder:(NSCoder *)coder NS_UNAVAILABLE;
- (instancetype)init NS_UNAVAILABLE;

/**
 * Installs the page content once, before the controller is shown: [content] becomes a child view
 * controller filling this controller's view (embedded when the view loads), and [sendEvent]
 * delivers host -> page events (pager events) to it.
 */
- (void)raftAttachContentController:(UIViewController *)content
                           sendEvent:(void (^)(NSString *event, NSDictionary *data))sendEvent
    NS_SWIFT_NAME(attachContent(_:sendEvent:));

/**
 * Page -> host: whether the page's Compose content at a point (in the content controller's view)
 * would consume a back-direction drag (Kotlin `RaftIosPage.contentConsumesBackSwipe`). Set by
 * `RaftPageControllerFactory`; nil means nothing consumes.
 */
@property (nonatomic, copy, nullable) BOOL (^raftBackSwipeContentProbe)(CGPoint pointInContent);

/**
 * Page -> host: asked when an admitted back swipe is about to start the interactive pop (Kotlin
 * `RaftIosPage.takeBackSwipe`). YES: the page took the swipe as one Back itself and the pop does
 * not begin. Set by `RaftPageControllerFactory`; nil means the swipe pops as usual.
 */
@property (nonatomic, copy, nullable) BOOL (^raftBackSwipeTaker)(void);

/**
 * Host -> page: the page is about to be covered or go (called from -viewWillDisappear:), so the
 * page closes its dialogs, menus and popovers while it still composes (Kotlin
 * `RaftIosPage.pageWillBeCovered`). Backstops pushes the native side makes itself; pushes from
 * Kotlin already close them as they open the page. Set by `RaftPageControllerFactory`.
 */
@property (nonatomic, copy, nullable) void (^raftPageWillBeCoveredHook)(void);

/**
 * Host -> page: binds this page to its hosting `UIWindowScene`'s single window-level toast overlay
 * (`RaftIosToastOverlayRegistry`) when the page appears in a scene. Set by
 * `RaftPageControllerFactory`.
 */
@property (nonatomic, copy, nullable) void (^raftToastOverlaySceneHook)(UIWindowScene * _Nullable windowScene);

/**
 * Host -> page: toggles whether this page's bottom bars/composers and IME inset report into the
 * scene's shared `RaftToastHostState` (`NO` while covered or presented as a non-fullscreen sheet).
 * Set by `RaftPageControllerFactory`.
 */
@property (nonatomic, copy, nullable) void (^raftToastAvoidanceActiveHook)(BOOL active);

/**
 * Host -> page: triggered when the user taps the iOS status bar while this page has an active
 * open conversation (raft-design #1496 `conversation.md`). Set by `RaftPageControllerFactory`.
 */
@property (nonatomic, copy, nullable) void (^raftStatusBarScrollToTopHook)(void);

/**
 * Invisible `UIScrollView` installed behind Compose content so UIKit's status-bar tap gesture
 * routes through `-scrollViewShouldScrollToTop:` when an open conversation is active on this
 * page. Exposed for unit tests.
 */
@property (nonatomic, readonly, nullable) UIScrollView *raftStatusBarScrollToTopTrapView;

/** Whether the system interactive pop gesture should be enabled when this page is top. */
- (BOOL)raftShouldEnableSystemInteractivePopGesture;

/** Full-page back swipe probe: [locationInView] is in this controller's view. */
- (BOOL)raftContentConsumesBackSwipeAtPoint:(CGPoint)locationInView;

/** Host -> page event (a pager event on the CMP page). No-op before content is attached. */
- (void)raftSendEvent:(NSString *)event data:(NSDictionary *)data;

/**
 * Page -> host: whether the page paints a dark colour under the status bar (light status bar
 * content when YES). Judged by luminance, not the dark-mode flag: a themed frame can be dark in
 * light mode (Space, Quest) and Raft Yellow / Bots light blue are light frames.
 */
- (void)raftSetDarkTheme:(BOOL)dark;

/**
 * Page -> host: whether this page currently has an active open conversation that handles an iOS
 * status-bar tap scroll-to-top gesture (raft-design #1496 `conversation.md`).
 */
- (void)raftSetStatusBarScrollToTopAvailable:(BOOL)available;

/** Dormant A4 bridge: prepare/commit/cancel. Only this page's own bridge module may call it. */
- (NSDictionary *)raftAdaptiveNavigation:(NSDictionary *)params;

/**
 * The app shell's viewDidAppear step (no-op on other pages): sends `slockAppShellHostDidAppear`
 * so shared code knows the shell is visible again after a native pop.
 */
- (void)raftAppShellDidAppear;

@end

NS_ASSUME_NONNULL_END
