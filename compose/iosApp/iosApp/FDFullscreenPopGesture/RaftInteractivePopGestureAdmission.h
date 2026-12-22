#ifndef RaftInteractivePopGestureAdmission_h
#define RaftInteractivePopGestureAdmission_h

#include <math.h>
#include <stdbool.h>
#include <stddef.h>

/** Width of the leading-edge strip where a back swipe may start when the page sets no limit. */
#define RAFT_INTERACTIVE_POP_DEFAULT_EDGE_WIDTH 40.0

typedef struct {
    size_t navigationStackCount;
    bool interactivePopDisabled;
    bool allowsFullScreen;
    bool transitioning;
    double maxAllowedInitialDistance;
    double touchLocationX;
    double viewWidth;
    bool isLeftToRight;
} RaftInteractivePopTouchAdmission;

typedef struct {
    bool touchBeganInEdgeZone;
    bool transitioning;
    /** Page content (e.g. a Compose pager past its first page) consumes the back-direction drag. */
    bool contentConsumesBackSwipe;
    double translationX;
    double translationY;
    double velocityX;
    double velocityY;
    bool isLeftToRight;
} RaftInteractivePopGestureAdmission;

static inline double RaftInteractivePopEdgeWidth(double maxAllowedInitialDistance) {
    return maxAllowedInitialDistance > 0.0 ? maxAllowedInitialDistance : RAFT_INTERACTIVE_POP_DEFAULT_EDGE_WIDTH;
}

/**
 * Pure policy for whether a touch starts an edge back swipe. Only touches inside the
 * leading-edge strip qualify unless the page explicitly allows full-screen admission.
 */
static inline bool RaftInteractivePopTouchBeginsInEdgeZone(RaftInteractivePopTouchAdmission input) {
    if (input.navigationStackCount <= 1 || input.interactivePopDisabled || input.transitioning) {
        return false;
    }
    if (input.allowsFullScreen) return true;
    double edgeWidth = RaftInteractivePopEdgeWidth(input.maxAllowedInitialDistance);
    double distanceToLeadingEdge = input.isLeftToRight ? input.touchLocationX : input.viewWidth - input.touchLocationX;
    return distanceToLeadingEdge >= 0.0 && distanceToLeadingEdge <= edgeWidth;
}

/** Pure admission policy for interactive pop gesture shouldBegin. */
static inline bool RaftInteractivePopGestureShouldBegin(RaftInteractivePopGestureAdmission input) {
    if (!input.touchBeganInEdgeZone || input.transitioning) {
        return false;
    }
    double multiplier = input.isLeftToRight ? 1.0 : -1.0;
    // A vertical velocity is still valid motion. Checking only velocityX would
    // fall back to an earlier horizontal translation and steal a vertical drag.
    bool hasVelocity = fabs(input.velocityX) > 1.0 || fabs(input.velocityY) > 1.0;
    double horizontal = hasVelocity ? input.velocityX : input.translationX;
    double vertical = hasVelocity ? input.velocityY : input.translationY;
    bool backDirection = (horizontal * multiplier) > 0.0 && fabs(horizontal) > fabs(vertical);
    // Content that can still scroll in the back direction keeps the drag, edge strip included.
    return backDirection && !input.contentConsumesBackSwipe;
}

typedef struct {
    /** Native UIKit text controls (UITextField, UITextView) always keep their gestures. */
    bool isTextControl;
    /** View is currently first responder. */
    bool isFirstResponder;
    /** View lives inside a WKWebView (WKContentView stays first responder after any plain tap). */
    bool insideWebView;
    /** Software keyboard is currently visible on screen. */
    bool keyboardVisible;
    /** View holds uncommitted IME marked text (`markedTextRange != nil`). */
    bool hasMarkedText;
    /** View has a non-empty text selection (`selectedTextRange != nil && !selectedTextRange.isEmpty`). */
    bool hasNonEmptySelection;
} RaftInteractivePopTextInputState;

/**
 * Pure policy for whether a UITextInput view under a touch should keep the touch from
 * interactive pop. Native UIKit text controls always keep it. Non-web UITextInput views
 * (Compose editors, PDFKit selection) keep it while first responder. WKWebView's content
 * view becomes first responder on any plain tap and does not resign, so inside a WKWebView
 * only active editing/selection (keyboard shown, IME composition, or non-empty selection)
 * blocks the back swipe (#wg-mobile-sync:#593).
 */
static inline bool RaftInteractivePopTextInputShouldBlockSwipe(RaftInteractivePopTextInputState state) {
    if (state.isTextControl) return true;
    if (!state.isFirstResponder) return false;
    if (!state.insideWebView) return true;
    return state.keyboardVisible || state.hasMarkedText || state.hasNonEmptySelection;
}

/**
 * Admitted back touches get priority over UIScrollView's own content pans
 * (pagers, lists), which wait for direction/scroll-conflict checks. Custom
 * recognizers retain their arbitration. Full-screen pages include the content
 * area; edge-only pages retain the leading-edge strip.
 */
static inline bool RaftInteractivePopShouldBeRequiredToFailBy(
    bool touchBeganInEdgeZone,
    bool otherIsContentScrollPan
) {
    return touchBeganInEdgeZone && otherIsContentScrollPan;
}

#endif /* RaftInteractivePopGestureAdmission_h */
