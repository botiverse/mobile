package build.raft.app

import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.OverScroller
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.TextViewCompat
import build.raft.app.shared.R
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun RaftNativeSelectableText(
    text: String,
    style: TextStyle,
    modifier: Modifier,
    selection: RaftNativeTextSelection?,
    scrollsItself: Boolean,
) {
    val viewHolder = remember { arrayOfNulls<TextView>(1) }
    val currentSelection = androidx.compose.runtime.rememberUpdatedState(selection)
    DisposableEffect(selection) {
        selection?.reader = {
            viewHolder[0]?.let { view -> raftNativeSelectedSlice(view.text ?: "", view.selectionStart, view.selectionEnd) }.orEmpty()
        }
        selection?.updateSelectedText(selection.selectedText())
        onDispose {
            selection?.reader = null
            selection?.updateSelectedText("")
        }
    }
    val density = LocalDensity.current
    val typeface =
        style.fontFamily?.let { family ->
            LocalFontFamilyResolver.current.resolve(
                fontFamily = family,
                fontWeight = style.fontWeight ?: FontWeight.Normal,
                fontStyle = style.fontStyle ?: FontStyle.Normal,
                fontSynthesis = style.fontSynthesis ?: FontSynthesis.All,
            ).value as? Typeface
        }
    val fontSizePx = style.fontSize.toPxOrNull(density)
    val lineHeightPx = style.lineHeight.toPxOrNull(density, fontSizePx)
    val textColor = style.color.takeIf { it != Color.Unspecified } ?: Color.Black
    // The design system's selection (RaftTheme: `selection` behind the text, `foreground` handles),
    // not the platform accent (Artea: pink on the emulator, whatever the OEM theme is on a phone).
    val selectionColors = LocalTextSelectionColors.current
    // The scrollbar is a constructor-time attribute: another [scrollsItself] needs another view.
    key(scrollsItself) {
        AndroidView(
            factory = { context ->
                // Scrolling: the platform TextView style plus a vertical scrollbar (View reads
                // `android:scrollbars` in its constructor alone), shown while a long text scrolls.
                // Otherwise what `TextView(context)` uses.
                val defStyleAttr = if (scrollsItself) 0 else android.R.attr.textViewStyle
                val defStyleRes = if (scrollsItself) R.style.RaftNativeSelectableTextScrolling else 0
                object : TextView(context, null, defStyleAttr, defStyleRes) {
                    // Only the fling's: a scroller given to TextView.setScroller would also animate
                    // bringPointIntoView, and a handle's edge autoscroll must follow the finger at once.
                    private val flingScroller = if (scrollsItself) OverScroller(context) else null
                    private val flings =
                        flingScroller?.let { scroller -> GestureDetector(context, RaftTextViewFlingListener(this, scroller)) }

                    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                        super.onSelectionChanged(selStart, selEnd)
                        currentSelection.value?.updateSelectedText(
                            raftNativeSelectedSlice(getText() ?: "", selStart, selEnd)
                        )
                    }

                    override fun onTouchEvent(event: MotionEvent): Boolean {
                        // The movement method (ArrowKeyMovementMethod via setTextIsSelectable) drags the
                        // text; a fling on release keeps it going, as any scrolling view does.
                        flings?.onTouchEvent(event)
                        return super.onTouchEvent(event)
                    }

                    override fun computeScroll() {
                        super.computeScroll()
                        val scroller = flingScroller ?: return
                        if (scroller.computeScrollOffset()) {
                            scrollTo(scrollX, scroller.currY.coerceIn(0, raftTextViewMaxScrollY(this)))
                            postInvalidateOnAnimation()
                        }
                    }
                }.apply {
                    // Stable native id for UIAutomator (task #924 physical admission); the Compose
                    // testTag is additionally exposed as resource-id via testTagsAsResourceId below.
                    id = R.id.thread_message_selection_text
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    includeFontPadding = false
                    setPadding(0, 0, 0, 0)
                    // System-owned selection: platform handles + floating toolbar incl. PROCESS_TEXT.
                    setTextIsSelectable(true)
                    if (scrollsItself) {
                        // The text scrolls inside the view: a handle dragged to its edge makes the
                        // TextView bring that point into view by scrolling itself (Editor's own edge
                        // autoscroll), with no outer scroll to take the drag instead.
                        isVerticalScrollBarEnabled = true
                        isVerticalFadingEdgeEnabled = false
                        overScrollMode = View.OVER_SCROLL_NEVER
                    }
                }.also { viewHolder[0] = it }
            },
            modifier =
                modifier
                    .semantics { testTagsAsResourceId = true }
                    .fillMaxWidth()
                    .wrapContentHeight(),
            update = { view ->
                if (view.text?.toString() != text) view.text = text
                view.setTextColor(textColor.toArgb())
                if (fontSizePx != null) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSizePx)
                if (typeface != null) view.typeface = typeface
                if (lineHeightPx != null) TextViewCompat.setLineHeight(view, lineHeightPx.roundToInt().coerceAtLeast(1))
                view.applyRaftSelectionColors(selectionColors)
            },
        )
    }
}

/** The highlight, and on API 29+ the three selection handles, in the design system's colours. */
private fun TextView.applyRaftSelectionColors(colors: TextSelectionColors) {
    val background = colors.backgroundColor.toArgb()
    if (highlightColor != background) highlightColor = background
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val handle = colors.handleColor.toArgb()
    if (getTag(R.id.thread_message_selection_text) == handle) return
    textSelectHandle?.mutate()?.let { it.setTint(handle); setTextSelectHandle(it) }
    textSelectHandleLeft?.mutate()?.let { it.setTint(handle); setTextSelectHandleLeft(it) }
    textSelectHandleRight?.mutate()?.let { it.setTint(handle); setTextSelectHandleRight(it) }
    setTag(R.id.thread_message_selection_text, handle)
}

/**
 * Fling for a TextView that scrolls itself ([RaftNativeSelectableText] `scrollsItself`): the
 * movement method only drags the text, so a flick ends where the finger lifts. Not after a long
 * press (that gesture selected text, and lifting the finger must leave the text where it is).
 */
private class RaftTextViewFlingListener(
    private val view: TextView,
    private val scroller: OverScroller,
) : GestureDetector.SimpleOnGestureListener() {
    private var longPressed = false

    override fun onDown(e: MotionEvent): Boolean {
        longPressed = false
        if (!scroller.isFinished) scroller.abortAnimation()
        return false
    }

    override fun onLongPress(e: MotionEvent) {
        longPressed = true
    }

    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
        val range = raftTextViewMaxScrollY(view)
        if (longPressed || range <= 0) return false
        scroller.fling(view.scrollX, view.scrollY, 0, -velocityY.roundToInt(), 0, 0, 0, range)
        view.postInvalidateOnAnimation()
        return true
    }
}

/** How far a TextView's text can scroll up inside it: its laid-out text beyond its own height. */
internal fun raftTextViewMaxScrollY(view: TextView): Int {
    val layout = view.layout ?: return 0
    val visible = view.height - view.totalPaddingTop - view.totalPaddingBottom
    return (layout.height - visible).coerceAtLeast(0)
}

private fun TextUnit.toPxOrNull(density: androidx.compose.ui.unit.Density, fontSizePx: Float? = null): Float? =
    when {
        !isSpecified -> null
        isSp -> with(density) { toPx() }
        isEm -> fontSizePx?.let { it * value }
        else -> null
    }
