package build.raft.designsystem.components

import kotlin.concurrent.Volatile

/**
 * How much node work the design system's modifier elements do: a node created when an element
 * first comes into a chain, and an `update` when a recomposition passes an element that is not
 * equal to the last one. With every DS modifier a `ModifierNodeElement` that compares equal for
 * the same arguments (#proj-mobile:#547), a recomposition that changes nothing a modifier takes
 * should update nothing: the perf gate (#proj-mobile:#548) holds [updateCount] to 0 there.
 *
 * Off by default, and then each element pays one read of [enabled]. Turn it on in a test, or in a
 * perf build (Android turns it on with the performance trace ring and logs [summaryLine] with its
 * SlockPerf lines). Counted on the UI thread; a reader on another thread may see a count a frame
 * late.
 */
object RaftModifierCounters {
    @Volatile
    var enabled: Boolean = false

    /** The counted elements, by the modifier that makes them. */
    enum class Component(val label: String) {
        Clickable("raftClickable"),
        ClickableFocusRing("raftClickableFocusRing"),
        Copyable("raftCopyable"),
        CoverStateOverlay("raftCoverStateOverlay"),
        PointerHover("raftPointerHover"),
        PointerHoverPosition("raftPointerHoverPosition"),
        TouchTarget("raftTouchTarget"),
        SafeArea("raftSafeArea"),
        TapSink("raftTapSink"),
        Scrollbar("raftScrollbar"),
        ToastAvoid("raftToastAvoid"),
        ThemeDecor("raftThemeDecor"),
    }

    private val creates = IntArray(Component.entries.size)
    private val updates = IntArray(Component.entries.size)

    @PublishedApi
    internal fun countCreate(component: Component) {
        creates[component.ordinal]++
    }

    @PublishedApi
    internal fun countUpdate(component: Component) {
        updates[component.ordinal]++
    }

    /** Called by each element's `create()`: one read of [enabled] when off. */
    internal inline fun created(component: Component) {
        if (enabled) countCreate(component)
    }

    /** Called by each element's `update(node)`. */
    internal inline fun updated(component: Component) {
        if (enabled) countUpdate(component)
    }

    /** Nodes created since the last [reset], all components. */
    val createCount: Int get() = creates.sum()

    /** Node updates since the last [reset], all components. */
    val updateCount: Int get() = updates.sum()

    fun createCount(component: Component): Int = creates[component.ordinal]

    fun updateCount(component: Component): Int = updates[component.ordinal]

    fun reset() {
        creates.fill(0)
        updates.fill(0)
    }

    /** The SlockPerf summary fields (#proj-mobile:#548's contract): `ds_node_updates_count=… ds_node_creates_count=…`. */
    fun summaryLine(): String = "ds_node_updates_count=$updateCount ds_node_creates_count=$createCount"

    /** One `component=<label> creates=<n> updates=<n>` per component that did any work. */
    fun componentLines(): List<String> =
        Component.entries.mapNotNull { c ->
            val made = creates[c.ordinal]
            val updated = updates[c.ordinal]
            if (made == 0 && updated == 0) null else "component=${c.label} creates=$made updates=$updated"
        }
}
