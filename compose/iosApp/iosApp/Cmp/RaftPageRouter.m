#import "RaftPageRouter.h"
#import "RaftPageViewController.h"
#import "iosApp-Swift.h"
#import <objc/runtime.h>

static NSString *const RaftRouterReplaceCurrentPageKey = @"slockReplaceCurrentPage";
/// Shared `AUTH_REPLACE_SHELL_ROOT`: same-shell server selection replaces down to one shell root.
static NSString *const RaftRouterReplaceShellRootKey = @"slockReplaceShellRoot";
/// Shared `RAFT_CLEAR_TO_SHELL_ROOT`: clear pages stacked above the live shell root before showing the target page (or pop to the shell root itself).
static NSString *const RaftRouterClearToShellRootKey = @"slockClearToShellRoot";
/// Shared `RAFT_OPEN_WITHOUT_ANIMATION`: the page takes the place of what its source shows over itself.
static NSString *const RaftRouterOpenWithoutAnimationKey = @"slockOpenWithoutAnimation";
/// Shared `RAFT_ARTIFACT_VIEWER_STANDALONE_WINDOW_KEY`: root of a standalone iPad Artifact UIWindowScene (#proj-mobile:#742).
static NSString *const RaftRouterStandaloneArtifactWindowKey = @"slockArtifactStandaloneWindow";
static char RaftRouterRetiredByLoginKey;

static NSDictionary *RaftRouterIdentityPageData(NSDictionary *pageData) {
    if (![pageData isKindOfClass:NSDictionary.class]) {
        return @{};
    }
    static NSSet<NSString *> *blockedKeys;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        blockedKeys = [NSSet setWithArray:@[
            @"messages",
            @"tasks",
            @"members",
            @"files",
            @"attachments",
            @"profiles",
            @"plans",
            @"computers",
            @"suggestions",
            @"composerState",
            @"snapshot"
        ]];
    });
    NSMutableDictionary *sanitized = [pageData mutableCopy];
    for (NSString *key in blockedKeys) {
        if (sanitized[key] != nil) {
            [sanitized removeObjectForKey:key];
            NSLog(@"[RaftPageRouter][warn] dropped non-identity router payload key=%@", key);
        }
    }
    return sanitized;
}

static BOOL RaftRouterBool(id value) {
    if ([value isKindOfClass:NSNumber.class]) {
        return [(NSNumber *)value boolValue];
    }
    if ([value respondsToSelector:@selector(stringValue)]) {
        NSString *text = [[[value stringValue] stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet] lowercaseString];
        return [text isEqualToString:@"true"] || [text isEqualToString:@"1"] || [text isEqualToString:@"yes"];
    }
    return NO;
}

static BOOL RaftRouterIsStandaloneArtifactWindow(UIViewController *controller) {
    if (![controller isKindOfClass:RaftPageViewController.class]) {
        return NO;
    }
    return RaftRouterBool(((RaftPageViewController *)controller).raftPageData[RaftRouterStandaloneArtifactWindowKey]);
}

@implementation RaftPageRouter

- (void)openPageWithName:(NSString *)pageName pageData:(NSDictionary *)pageData controller:(UIViewController *)controller {
    NSDictionary *sanitizedPageData = RaftRouterIdentityPageData(pageData);
    UINavigationController *navigationController = controller.navigationController;
    BOOL replaceCurrent = RaftRouterBool(sanitizedPageData[RaftRouterReplaceCurrentPageKey]);
    if (replaceCurrent && [pageName isEqualToString:@"compose_login"]) {
        if (RaftRouterIsStandaloneArtifactWindow(controller)) {
            [RaftIosArtifactWindowBridge destroySceneSessionForWindowScene:controller.viewIfLoaded.window.windowScene
                                                                    reason:@"login_redirect"];
            return;
        }
        // A removed page can still have a window during its exit animation.
        // Retire its terminal callbacks before mutating UIKit containment.
        if ([objc_getAssociatedObject(controller, &RaftRouterRetiredByLoginKey) boolValue]) {
            return;
        }
        // Logout completion, mounted-page terminal observers and late auth-loss
        // requests can all target login. The first replacement owns the stack;
        // later requests must preserve that login instance and its input state.
        UIViewController *top = navigationController.topViewController;
        if ([top isKindOfClass:RaftPageViewController.class] &&
            ((RaftPageViewController *)top).raftIsLoginPage) {
            return;
        }
    }
    if (navigationController) {
        BOOL clearToShellRoot = RaftRouterBool(sanitizedPageData[RaftRouterClearToShellRootKey]);
        if (clearToShellRoot && navigationController.viewControllers.count > 0) {
            if (navigationController.presentedViewController != nil &&
                !navigationController.presentedViewController.isBeingDismissed) {
                [navigationController dismissViewControllerAnimated:NO completion:nil];
            }
            BOOL animated = !RaftRouterBool(sanitizedPageData[RaftRouterOpenWithoutAnimationKey]);
            UIViewController *shellRoot =
                [navigationController.viewControllers containsObject:controller]
                    ? controller
                    : navigationController.viewControllers.firstObject;
            if ([pageName isEqualToString:@"compose_slock_app_shell"]) {
                [RaftIosPageOpenGate cancelPendingForNavigationController:navigationController];
                if (shellRoot != nil &&
                    (navigationController.viewControllers.count > 1 ||
                     navigationController.topViewController != shellRoot)) {
                    if (animated) {
                        [RaftIosDisplayLinkJankTracker noteNavTransitionRequested];
                    }
                    [navigationController setViewControllers:@[shellRoot] animated:animated];
                }
                return;
            }
            __weak UINavigationController *weakNavigationController = navigationController;
            __weak UIViewController *weakController = controller;
            [RaftIosPageOpenGate openPageWithName:pageName
                                         pageData:sanitizedPageData
                             navigationController:navigationController
                              bypassTopRouteCheck:YES
                                             push:^UIViewController *{
                UINavigationController *strongNavigationController = weakNavigationController;
                if (!strongNavigationController) {
                    return nil;
                }
                if (animated) {
                    [RaftIosDisplayLinkJankTracker noteNavTransitionRequested];
                }
                UIViewController *renderViewController =
                    [RaftPageControllerFactory controllerForPageName:pageName pageData:sanitizedPageData];
                UIViewController *strongController = weakController;
                UIViewController *root =
                    (strongController != nil &&
                     [strongNavigationController.viewControllers containsObject:strongController])
                        ? strongController
                        : strongNavigationController.viewControllers.firstObject;
                if (root != nil && strongNavigationController.viewControllers.count > 1) {
                    [strongNavigationController setViewControllers:@[root, renderViewController] animated:animated];
                } else {
                    [strongNavigationController pushViewController:renderViewController animated:animated];
                }
                return renderViewController;
            }];
            return;
        }
        if (replaceCurrent && navigationController.viewControllers.count > 0) {
            NSMutableArray<UIViewController *> *viewControllers = [navigationController.viewControllers mutableCopy];
            BOOL openWithoutAnimation = RaftRouterBool(sanitizedPageData[RaftRouterOpenWithoutAnimationKey]);
            BOOL isLogin = [pageName isEqualToString:@"compose_login"];
            NSUInteger targetIndex = viewControllers.count - 1;
            if (isLogin) {
                objc_setAssociatedObject(viewControllers.lastObject, &RaftRouterRetiredByLoginKey,
                                         @YES, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
            } else if (openWithoutAnimation) {
                // Seamless in-place replacement (e.g., pending task -> conversation) replaces only
                // the requesting stack entry so a covering page is never clobbered; if the source
                // was already popped, leave the stack untouched.
                targetIndex = [viewControllers indexOfObjectIdenticalTo:controller];
                if (targetIndex == NSNotFound) {
                    return;
                }
            }
            BOOL animated = !openWithoutAnimation;
            if (animated) {
                [RaftIosDisplayLinkJankTracker noteNavTransitionRequested];
            }
            UIViewController *renderViewController = [RaftPageControllerFactory controllerForPageName:pageName pageData:sanitizedPageData];
            BOOL replaceShellRoot =
                [pageName isEqualToString:@"compose_slock_app_shell"] &&
                RaftRouterBool(sanitizedPageData[RaftRouterReplaceShellRootKey]);
            if (replaceShellRoot) {
                [navigationController setViewControllers:@[renderViewController] animated:animated];
            } else {
                [viewControllers replaceObjectAtIndex:targetIndex withObject:renderViewController];
                [navigationController setViewControllers:viewControllers animated:animated];
            }
        } else {
            // task #151: not the page on top again, and not over a transition still running (a
            // different page waits for it, latest wins): RaftIosPageOpenGate.
            BOOL animated = !RaftRouterBool(sanitizedPageData[RaftRouterOpenWithoutAnimationKey]);
            __weak UINavigationController *weakNavigationController = navigationController;
            [RaftIosPageOpenGate openPageWithName:pageName
                                         pageData:sanitizedPageData
                             navigationController:navigationController
                                             push:^UIViewController *{
                UINavigationController *strongNavigationController = weakNavigationController;
                if (!strongNavigationController) {
                    return nil;
                }
                if (animated) {
                    [RaftIosDisplayLinkJankTracker noteNavTransitionRequested];
                }
                UIViewController *renderViewController =
                    [RaftPageControllerFactory controllerForPageName:pageName pageData:sanitizedPageData];
                [strongNavigationController pushViewController:renderViewController animated:animated];
                return renderViewController;
            }];
        }
        return;
    }
    UIViewController *renderViewController = [RaftPageControllerFactory controllerForPageName:pageName pageData:sanitizedPageData];
    UINavigationController *presentedNavigationController =
        [[UINavigationController alloc] initWithRootViewController:renderViewController];
    [controller presentViewController:presentedNavigationController animated:YES completion:nil];
}

- (void)closePage:(UIViewController *)controller {
    UINavigationController *navigationController = controller.navigationController;
    if (navigationController && navigationController.viewControllers.count > 1) {
        [RaftIosDisplayLinkJankTracker noteNavTransitionRequested];
        [navigationController popViewControllerAnimated:YES];
        return;
    }
    if (controller.presentingViewController) {
        [controller dismissViewControllerAnimated:YES completion:nil];
        return;
    }
    if (RaftRouterIsStandaloneArtifactWindow(controller) &&
        (navigationController == nil || navigationController.viewControllers.count <= 1)) {
        [RaftIosArtifactWindowBridge destroySceneSessionForWindowScene:controller.viewIfLoaded.window.windowScene
                                                                reason:@"close_page"];
        return;
    }
    NSLog(@"[RaftPageRouter][warn] closePage no-op: missing navigation stack");
}

@end
