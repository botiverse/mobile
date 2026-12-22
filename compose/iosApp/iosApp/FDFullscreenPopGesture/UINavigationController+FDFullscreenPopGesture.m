// The MIT License (MIT)
//
// Copyright (c) 2015-2016 forkingdog ( https://github.com/forkingdog )
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.

#import "UINavigationController+FDFullscreenPopGesture.h"
#import "RaftPageViewController.h"
#import "RaftInteractivePopGestureAdmission.h"
#import <WebKit/WebKit.h>
#import <objc/runtime.h>

@interface _FDFullscreenPopGestureRecognizerDelegate : NSObject <UIGestureRecognizerDelegate>

@property (nonatomic, weak) UINavigationController *navigationController;
@property (nonatomic, assign) BOOL touchBeganInEdgeZone;
@property (nonatomic, weak) UIView *touchView;
/// The page the touch began on and the start point in its view (content-consumption probe).
@property (nonatomic, weak) UIViewController *touchPage;
@property (nonatomic, assign) CGPoint touchLocationInPage;
/// Latest local keyboard end frame in screen coordinates (evaluated live against the touch window).
@property (nonatomic, assign) BOOL hasKeyboardEndFrame;
@property (nonatomic, assign) CGRect keyboardEndFrame;
/// Fallback visibility for notifications without UIKeyboardFrameEndUserInfoKey (or when no window is attached).
@property (nonatomic, assign) BOOL keyboardVisibleFallback;

@end

static BOOL RaftViewIsInsideWKWebView(UIView *view, UIView *rootView)
{
    UIView *ancestor = view;
    while (ancestor && ancestor != rootView) {
        if ([ancestor isKindOfClass:WKWebView.class]) {
            return YES;
        }
        ancestor = ancestor.superview;
    }
    return NO;
}

/**
 * Whether the touch is on text whose own gestures (caret, selection, focus) must keep it: UIKit's
 * text controls (UITextField, UITextView), any non-web UITextInput while it is first responder
 * (Compose editors, PDFKit selection), or a WKWebView's UITextInput only while actively editing or
 * selecting text (software keyboard visible, uncommitted IME marked text, or non-empty selection).
 * WebKit's content view adopts UITextInput and stays first responder after any plain tap on a page
 * or link without focusing an input; treating that idle first-responder state as text editing broke
 * back-swipe on any tapped Artifact or web page (#wg-mobile-sync:#503, #wg-mobile-sync:#593).
 */
static BOOL RaftInteractivePopTextInputConflict(UIView *view, UIView *rootView, BOOL keyboardVisible)
{
    UIView *candidate = view;
    while (candidate && candidate != rootView) {
        if ([candidate conformsToProtocol:@protocol(UITextInput)]) {
            BOOL isTextControl =
                [candidate isKindOfClass:UITextField.class] ||
                [candidate isKindOfClass:UITextView.class];
            BOOL isFirstResponder = candidate.isFirstResponder;
            BOOL insideWebView = NO;
            BOOL hasMarkedText = NO;
            BOOL hasNonEmptySelection = NO;
            if (!isTextControl && isFirstResponder) {
                insideWebView = RaftViewIsInsideWKWebView(candidate, rootView);
                if (insideWebView) {
                    id<UITextInput> input = (id<UITextInput>)candidate;
                    if ([input respondsToSelector:@selector(markedTextRange)]) {
                        hasMarkedText = input.markedTextRange != nil;
                    }
                    if ([input respondsToSelector:@selector(selectedTextRange)]) {
                        UITextRange *selected = input.selectedTextRange;
                        hasNonEmptySelection = selected != nil && !selected.isEmpty;
                    }
                }
            }
            RaftInteractivePopTextInputState state = {
                .isTextControl = isTextControl,
                .isFirstResponder = isFirstResponder,
                .insideWebView = insideWebView,
                .keyboardVisible = keyboardVisible,
                .hasMarkedText = hasMarkedText,
                .hasNonEmptySelection = hasNonEmptySelection,
            };
            if (RaftInteractivePopTextInputShouldBlockSwipe(state)) {
                return YES;
            }
        }
        candidate = candidate.superview;
    }
    return NO;
}

static BOOL RaftKeyboardNotificationIsForeignApp(NSNotification *notification)
{
    NSNumber *isLocal = notification.userInfo[UIKeyboardIsLocalUserInfoKey];
    return [isLocal isKindOfClass:NSNumber.class] && !isLocal.boolValue;
}

static BOOL RaftKeyboardEndFrameOverlapsViewWindow(CGRect endFrame, UIView *referenceView, BOOL fallbackWhenNoWindow)
{
    if (CGRectIsNull(endFrame) || CGRectIsEmpty(endFrame) ||
        CGRectGetWidth(endFrame) <= 1.0 || CGRectGetHeight(endFrame) <= 1.0) {
        return NO;
    }
    UIWindow *window = referenceView.window;
    if (window == nil) {
        return fallbackWhenNoWindow;
    }
    UIScreen *screen = window.windowScene.screen;
    CGRect frameInWindow =
        screen != nil
            ? [window convertRect:endFrame fromCoordinateSpace:screen.coordinateSpace]
            : [window convertRect:endFrame fromWindow:nil];
    CGRect overlap = CGRectIntersection(frameInWindow, window.bounds);
    return !CGRectIsNull(overlap) &&
           !CGRectIsEmpty(overlap) &&
           CGRectGetWidth(overlap) > 1.0 &&
           CGRectGetHeight(overlap) > 1.0;
}

static BOOL RaftInteractivePopHorizontalScrollCanConsumeDirection(
    UIView *view,
    UIView *rootView,
    BOOL movingRight
)
{
    UIView *candidate = view;
    while (candidate && candidate != rootView) {
        if ([candidate isKindOfClass:UIScrollView.class]) {
            UIScrollView *scrollView = (UIScrollView *)candidate;
            CGFloat minimumOffset = -scrollView.adjustedContentInset.left;
            CGFloat maximumOffset = MAX(
                minimumOffset,
                scrollView.contentSize.width - CGRectGetWidth(scrollView.bounds) + scrollView.adjustedContentInset.right
            );
            if (maximumOffset > minimumOffset + 1.0) {
                CGFloat offset = scrollView.contentOffset.x;
                if (movingRight ? offset > minimumOffset + 0.5 : offset < maximumOffset - 0.5) {
                    return YES;
                }
            }
        }
        candidate = candidate.superview;
    }
    return NO;
}

@implementation _FDFullscreenPopGestureRecognizerDelegate

- (instancetype)init
{
    self = [super init];
    if (self) {
        NSNotificationCenter *center = [NSNotificationCenter defaultCenter];
        [center addObserver:self
                   selector:@selector(raft_keyboardWillOrDidShow:)
                       name:UIKeyboardWillShowNotification
                     object:nil];
        [center addObserver:self
                   selector:@selector(raft_keyboardWillOrDidShow:)
                       name:UIKeyboardDidShowNotification
                     object:nil];
        [center addObserver:self
                   selector:@selector(raft_keyboardWillOrDidHide:)
                       name:UIKeyboardWillHideNotification
                     object:nil];
        [center addObserver:self
                   selector:@selector(raft_keyboardWillOrDidHide:)
                       name:UIKeyboardDidHideNotification
                     object:nil];
        [center addObserver:self
                   selector:@selector(raft_keyboardFrameDidChange:)
                       name:UIKeyboardWillChangeFrameNotification
                     object:nil];
        [center addObserver:self
                   selector:@selector(raft_keyboardFrameDidChange:)
                       name:UIKeyboardDidChangeFrameNotification
                     object:nil];
    }
    return self;
}

- (void)dealloc
{
    [[NSNotificationCenter defaultCenter] removeObserver:self];
}

- (void)raft_keyboardWillOrDidShow:(NSNotification *)notification
{
    if (RaftKeyboardNotificationIsForeignApp(notification)) {
        self.hasKeyboardEndFrame = NO;
        self.keyboardEndFrame = CGRectZero;
        self.keyboardVisibleFallback = NO;
        return;
    }
    NSValue *frameValue = notification.userInfo[UIKeyboardFrameEndUserInfoKey];
    if ([frameValue isKindOfClass:NSValue.class]) {
        self.hasKeyboardEndFrame = YES;
        self.keyboardEndFrame = frameValue.CGRectValue;
    } else {
        self.hasKeyboardEndFrame = NO;
        self.keyboardEndFrame = CGRectZero;
    }
    self.keyboardVisibleFallback = YES;
}

- (void)raft_keyboardWillOrDidHide:(__unused NSNotification *)notification
{
    self.hasKeyboardEndFrame = NO;
    self.keyboardEndFrame = CGRectZero;
    self.keyboardVisibleFallback = NO;
}

- (void)raft_keyboardFrameDidChange:(NSNotification *)notification
{
    if (RaftKeyboardNotificationIsForeignApp(notification)) {
        self.hasKeyboardEndFrame = NO;
        self.keyboardEndFrame = CGRectZero;
        self.keyboardVisibleFallback = NO;
        return;
    }
    NSValue *frameValue = notification.userInfo[UIKeyboardFrameEndUserInfoKey];
    if ([frameValue isKindOfClass:NSValue.class]) {
        self.hasKeyboardEndFrame = YES;
        self.keyboardEndFrame = frameValue.CGRectValue;
    }
}

- (BOOL)raft_isKeyboardVisibleInView:(UIView *)referenceView
{
    if (self.hasKeyboardEndFrame) {
        return RaftKeyboardEndFrameOverlapsViewWindow(
            self.keyboardEndFrame,
            referenceView,
            self.keyboardVisibleFallback
        );
    }
    return self.keyboardVisibleFallback;
}

- (BOOL)gestureRecognizer:(UIGestureRecognizer *)gestureRecognizer shouldReceiveTouch:(UITouch *)touch
{
    // Text inputs keep selection/focus gestures. Child horizontal scroll views are
    // considered after direction is known; admitted content pans wait for pop
    // to either accept the back direction or yield to consumable scrolling.
    if (gestureRecognizer.numberOfTouches > 0) return YES;
    self.touchView = touch.view;
    BOOL keyboardVisible = [self raft_isKeyboardVisibleInView:gestureRecognizer.view];
    if (RaftInteractivePopTextInputConflict(touch.view, gestureRecognizer.view, keyboardVisible)) {
        self.touchBeganInEdgeZone = NO;
        return NO;
    }
    UINavigationController *navigationController = self.navigationController;
    UIViewController *topViewController = navigationController.viewControllers.lastObject;
    CGPoint location = [touch locationInView:gestureRecognizer.view];
    self.touchPage = topViewController;
    self.touchLocationInPage = [touch locationInView:topViewController.view];
    RaftInteractivePopTouchAdmission admission = {
        .navigationStackCount = navigationController.viewControllers.count,
        .interactivePopDisabled = topViewController.fd_interactivePopDisabled,
        .allowsFullScreen = topViewController.fd_interactivePopAllowsFullScreen,
        .transitioning = [[navigationController valueForKey:@"_isTransitioning"] boolValue],
        .maxAllowedInitialDistance = topViewController.fd_interactivePopMaxAllowedInitialDistanceToLeftEdge,
        .touchLocationX = location.x,
        .viewWidth = CGRectGetWidth(gestureRecognizer.view.bounds),
        .isLeftToRight = [UIApplication sharedApplication].userInterfaceLayoutDirection == UIUserInterfaceLayoutDirectionLeftToRight,
    };
    self.touchBeganInEdgeZone = RaftInteractivePopTouchBeginsInEdgeZone(admission);
    return YES;
}

- (BOOL)gestureRecognizerShouldBegin:(UIPanGestureRecognizer *)gestureRecognizer
{
    CGPoint translation = [gestureRecognizer translationInView:gestureRecognizer.view];
    CGPoint velocity = [gestureRecognizer velocityInView:gestureRecognizer.view];
    // Compose scrollers are not UIScrollViews: the page reports whether its content at the touch
    // start can still scroll in the back direction (TabPager past page 0, a row away from its start).
    BOOL (^contentProbe)(CGPoint) = self.touchPage.fd_interactivePopContentConsumesBackSwipe;
    RaftInteractivePopGestureAdmission admission = {
        .touchBeganInEdgeZone = self.touchBeganInEdgeZone,
        .transitioning = [[self.navigationController valueForKey:@"_isTransitioning"] boolValue],
        .contentConsumesBackSwipe =
            self.touchBeganInEdgeZone && contentProbe != nil && contentProbe(self.touchLocationInPage),
        .translationX = translation.x,
        .translationY = translation.y,
        .velocityX = velocity.x,
        .velocityY = velocity.y,
        .isLeftToRight = [UIApplication sharedApplication].userInterfaceLayoutDirection == UIUserInterfaceLayoutDirectionLeftToRight,
    };
    if (!RaftInteractivePopGestureShouldBegin(admission)) {
        return NO;
    }
    // Admission has established the back direction: physically right in LTR,
    // left in RTL. Scroll consumption is expressed in physical coordinates.
    BOOL movingRight = admission.isLeftToRight;
    if (RaftInteractivePopHorizontalScrollCanConsumeDirection(
            self.touchView,
            gestureRecognizer.view,
            movingRight
        )) {
        return NO;
    }
    // The page takes this swipe as one Back itself (the Artifact viewer while its page has an
    // overlay open): no pop.
    BOOL (^taker)(void) = self.touchPage.fd_interactivePopTakesBackSwipe;
    if (taker != nil && taker()) {
        return NO;
    }
    return YES;
}

- (BOOL)gestureRecognizer:(UIGestureRecognizer *)gestureRecognizer shouldBeRequiredToFailByGestureRecognizer:(UIGestureRecognizer *)otherGestureRecognizer
{
    UIView *rootView = self.navigationController.view;
    UIScrollView *scrollView =
        [otherGestureRecognizer.view isKindOfClass:UIScrollView.class]
            ? (UIScrollView *)otherGestureRecognizer.view
            : nil;
    BOOL otherIsContentScrollPan =
        scrollView != nil &&
        otherGestureRecognizer == scrollView.panGestureRecognizer &&
        scrollView != gestureRecognizer.view &&
        [scrollView isDescendantOfView:rootView];
    // Order only each scroll view's own pan. A pager at its leading boundary
    // can otherwise prevent admitted pop; when direction/consumption rejects
    // pop, the waiting scroll pan proceeds. Custom gestures keep their existing
    // arbitration rather than being forced to wait for navigation.
    return RaftInteractivePopShouldBeRequiredToFailBy(self.touchBeganInEdgeZone, otherIsContentScrollPan);
}

@end

typedef void (^_FDViewControllerWillAppearInjectBlock)(UIViewController *viewController, BOOL animated);

@interface UIViewController (FDFullscreenPopGesturePrivate)

@property (nonatomic, copy) _FDViewControllerWillAppearInjectBlock fd_willAppearInjectBlock;

@end

@implementation UIViewController (FDFullscreenPopGesturePrivate)

+ (void)load
{
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        Method viewWillAppear_originalMethod = class_getInstanceMethod(self, @selector(viewWillAppear:));
        Method viewWillAppear_swizzledMethod = class_getInstanceMethod(self, @selector(fd_viewWillAppear:));
        method_exchangeImplementations(viewWillAppear_originalMethod, viewWillAppear_swizzledMethod);

        Method viewWillDisappear_originalMethod = class_getInstanceMethod(self, @selector(viewWillDisappear:));
        Method viewWillDisappear_swizzledMethod = class_getInstanceMethod(self, @selector(fd_viewWillDisappear:));
        method_exchangeImplementations(viewWillDisappear_originalMethod, viewWillDisappear_swizzledMethod);
    });
}

- (void)fd_viewWillAppear:(BOOL)animated
{
    // Forward to primary implementation.
    [self fd_viewWillAppear:animated];

    if (self.fd_willAppearInjectBlock) {
        self.fd_willAppearInjectBlock(self, animated);
    }
}

- (void)fd_viewWillDisappear:(BOOL)animated
{
    // Forward to primary implementation.
    [self fd_viewWillDisappear:animated];

//    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(0 * NSEC_PER_SEC)), dispatch_get_main_queue(), ^{
//        UIViewController *viewController = self.navigationController.viewControllers.lastObject;
//        if (viewController && !viewController.fd_prefersNavigationBarHidden) {
//            [self.navigationController setNavigationBarHidden:NO animated:NO];
//        }
//    });
}

- (_FDViewControllerWillAppearInjectBlock)fd_willAppearInjectBlock
{
    return objc_getAssociatedObject(self, _cmd);
}

- (void)setFd_willAppearInjectBlock:(_FDViewControllerWillAppearInjectBlock)block
{
    objc_setAssociatedObject(self, @selector(fd_willAppearInjectBlock), block, OBJC_ASSOCIATION_COPY_NONATOMIC);
}

@end

@implementation UINavigationController (FDFullscreenPopGesture)

+ (void)load
{
    // Inject "-pushViewController:animated:"
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        Class class = [self class];

        SEL originalSelector = @selector(pushViewController:animated:);
        SEL swizzledSelector = @selector(fd_pushViewController:animated:);

        Method originalMethod = class_getInstanceMethod(class, originalSelector);
        Method swizzledMethod = class_getInstanceMethod(class, swizzledSelector);

        BOOL success = class_addMethod(class, originalSelector, method_getImplementation(swizzledMethod), method_getTypeEncoding(swizzledMethod));
        if (success) {
            class_replaceMethod(class, swizzledSelector, method_getImplementation(originalMethod), method_getTypeEncoding(originalMethod));
        } else {
            method_exchangeImplementations(originalMethod, swizzledMethod);
        }
    });
}

- (void)fd_pushViewController:(UIViewController *)viewController animated:(BOOL)animated
{
    if (![self.interactivePopGestureRecognizer.view.gestureRecognizers containsObject:self.fd_fullscreenPopGestureRecognizer]) {

        // Add our own gesture recognizer to where the onboard screen edge pan gesture recognizer is attached to.
        [self.interactivePopGestureRecognizer.view addGestureRecognizer:self.fd_fullscreenPopGestureRecognizer];

        // Forward the gesture events to the private handler of the onboard gesture recognizer.
        NSArray *internalTargets = [self.interactivePopGestureRecognizer valueForKey:@"targets"];
        id internalTarget = [internalTargets.firstObject valueForKey:@"target"];
        SEL internalAction = NSSelectorFromString(@"handleNavigationTransition:");
        self.fd_fullscreenPopGestureRecognizer.delegate = self.fd_popGestureRecognizerDelegate;
        [self.fd_fullscreenPopGestureRecognizer addTarget:internalTarget action:internalAction];

        // Disable the onboard gesture recognizer.
        self.interactivePopGestureRecognizer.enabled = NO;
    }

    RaftPageViewController *renderViewController =
        [viewController isKindOfClass:RaftPageViewController.class]
            ? (RaftPageViewController *)viewController
            : nil;
    if (renderViewController) {
        // Every pushed page can be swiped back from anywhere, like a native page. CMP content has
        // no UIScrollView: its horizontal scrollers report back-direction consumption through
        // fd_interactivePopContentConsumesBackSwipe (shared rememberRaftBackSwipeScroll), and at
        // their start they leave back drags unconsumed so the Compose touch recogniser does not
        // claim them first.
        renderViewController.fd_interactivePopAllowsFullScreen = YES;
    }

    // Handle perferred navigation bar appearance.
    [self fd_setupViewControllerBasedNavigationBarAppearanceIfNeeded:viewController];

    // Forward to primary implementation.
    if (![self.viewControllers containsObject:viewController]) {
        [self fd_pushViewController:viewController animated:animated];
    }
}

- (void)fd_setupViewControllerBasedNavigationBarAppearanceIfNeeded:(UIViewController *)appearingViewController
{
    if (!self.fd_viewControllerBasedNavigationBarAppearanceEnabled) {
        return;
    }

    __weak typeof(self) weakSelf = self;
    _FDViewControllerWillAppearInjectBlock block = ^(UIViewController *viewController, BOOL animated) {
        __strong typeof(weakSelf) strongSelf = weakSelf;
        if (strongSelf) {
            [strongSelf setNavigationBarHidden:viewController.fd_prefersNavigationBarHidden animated:animated];
        }
    };

    // Setup will appear inject block to appearing view controller.
    // Setup disappearing view controller as well, because not every view controller is added into
    // stack by pushing, maybe by "-setViewControllers:".
    appearingViewController.fd_willAppearInjectBlock = block;
    UIViewController *disappearingViewController = self.viewControllers.lastObject;
    if (disappearingViewController && !disappearingViewController.fd_willAppearInjectBlock) {
        disappearingViewController.fd_willAppearInjectBlock = block;
    }
}

- (_FDFullscreenPopGestureRecognizerDelegate *)fd_popGestureRecognizerDelegate
{
    _FDFullscreenPopGestureRecognizerDelegate *delegate = objc_getAssociatedObject(self, _cmd);

    if (!delegate) {
        delegate = [[_FDFullscreenPopGestureRecognizerDelegate alloc] init];
        delegate.navigationController = self;

        objc_setAssociatedObject(self, _cmd, delegate, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
    }
    return delegate;
}

- (UIPanGestureRecognizer *)fd_fullscreenPopGestureRecognizer
{
    UIPanGestureRecognizer *panGestureRecognizer = objc_getAssociatedObject(self, _cmd);

    if (!panGestureRecognizer) {
        panGestureRecognizer = [[UIPanGestureRecognizer alloc] init];
        panGestureRecognizer.maximumNumberOfTouches = 1;

        objc_setAssociatedObject(self, _cmd, panGestureRecognizer, OBJC_ASSOCIATION_RETAIN_NONATOMIC);
    }
    return panGestureRecognizer;
}

- (BOOL)fd_viewControllerBasedNavigationBarAppearanceEnabled
{
    NSNumber *number = objc_getAssociatedObject(self, _cmd);
    if (number) {
        return number.boolValue;
    }
    self.fd_viewControllerBasedNavigationBarAppearanceEnabled = YES;
    return YES;
}

- (void)setFd_viewControllerBasedNavigationBarAppearanceEnabled:(BOOL)enabled
{
    SEL key = @selector(fd_viewControllerBasedNavigationBarAppearanceEnabled);
    objc_setAssociatedObject(self, key, @(enabled), OBJC_ASSOCIATION_RETAIN_NONATOMIC);
}

@end

@implementation UIViewController (FDFullscreenPopGesture)

- (BOOL)fd_interactivePopAllowsFullScreen
{
    return [objc_getAssociatedObject(self, _cmd) boolValue];
}

- (void)setFd_interactivePopAllowsFullScreen:(BOOL)enabled
{
    objc_setAssociatedObject(self, @selector(fd_interactivePopAllowsFullScreen), @(enabled), OBJC_ASSOCIATION_RETAIN_NONATOMIC);
}

- (BOOL)fd_interactivePopDisabled
{
    return [objc_getAssociatedObject(self, _cmd) boolValue];
}

- (void)setFd_interactivePopDisabled:(BOOL)disabled
{
    objc_setAssociatedObject(self, @selector(fd_interactivePopDisabled), @(disabled), OBJC_ASSOCIATION_RETAIN_NONATOMIC);
}

- (BOOL)fd_prefersNavigationBarHidden
{
    return [objc_getAssociatedObject(self, _cmd) boolValue];
}

- (void)setFd_prefersNavigationBarHidden:(BOOL)hidden
{
    objc_setAssociatedObject(self, @selector(fd_prefersNavigationBarHidden), @(hidden), OBJC_ASSOCIATION_RETAIN_NONATOMIC);
}

- (BOOL (^)(CGPoint))fd_interactivePopContentConsumesBackSwipe
{
    return objc_getAssociatedObject(self, _cmd);
}

- (void)setFd_interactivePopContentConsumesBackSwipe:(BOOL (^)(CGPoint))probe
{
    objc_setAssociatedObject(self, @selector(fd_interactivePopContentConsumesBackSwipe), probe, OBJC_ASSOCIATION_COPY_NONATOMIC);
}

- (BOOL (^)(void))fd_interactivePopTakesBackSwipe
{
    return objc_getAssociatedObject(self, _cmd);
}

- (void)setFd_interactivePopTakesBackSwipe:(BOOL (^)(void))taker
{
    objc_setAssociatedObject(self, @selector(fd_interactivePopTakesBackSwipe), taker, OBJC_ASSOCIATION_COPY_NONATOMIC);
}

- (CGFloat)fd_interactivePopMaxAllowedInitialDistanceToLeftEdge
{
#if CGFLOAT_IS_DOUBLE
    return [objc_getAssociatedObject(self, _cmd) doubleValue];
#else
    return [objc_getAssociatedObject(self, _cmd) floatValue];
#endif
}

- (void)setFd_interactivePopMaxAllowedInitialDistanceToLeftEdge:(CGFloat)distance
{
    SEL key = @selector(fd_interactivePopMaxAllowedInitialDistanceToLeftEdge);
    objc_setAssociatedObject(self, key, @(MAX(0, distance)), OBJC_ASSOCIATION_RETAIN_NONATOMIC);
}

@end
