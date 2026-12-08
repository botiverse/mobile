package build.raft.app.nav

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.cmp.host.RaftPageOpenTransition
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.cmp.host.RaftHostEvents
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * One open page: the Android Activity / iOS view controller counterpart, and the Navigation 3 key
 * of its back stack entry. Identity is the instance; [key] is what a host saves, [args] what the
 * page renders with (the key's pageData plus the host's facts).
 */
class RaftStackPage internal constructor(
    val key: RaftPageKey,
    val args: RaftCmpPageArgs,
) {
    val events = RaftHostEvents()

    /** The entry's Navigation 3 content key ([RaftPageKey.contentKey]). */
    val contentKey: String
        get() = key.contentKey

    /** Allowlisted conversation surface for frame-metrics telemetry, or null for non-thread pages. */
    val traceSurface: String? by lazy(LazyThreadSafetyMode.NONE) {
        raftPageTraceSurfaceOf(key.pageName, key.pageData)
    }

    override fun toString(): String = "RaftStackPage($contentKey)"
}

/**
 * A window's page back stack ([pages], drawn by a `NavDisplay` with [RaftStackSceneStrategy]). Same
 * routing contract as the Android host (RaftCmpActivity): `slockReplaceCurrentPage` replaces the
 * opener and opening the app shell starts a fresh stack. Opening the route already on top
 * ([raftPageRouteIdentity]: same thread / conversation / anchor) is a no-op (task #151).
 * Unlike Android, the root page never
 * closes: Back on it does nothing, closePage from the root page is ignored even while pages are
 * open over it (Tenny; artin's Esc in a chat quit the desktop app). Shared pages reach it through
 * [navigatorFor] (the unchanged [RaftCmpNavigator] `openPage` / `closePage`).
 *
 * [hostPageData] adds the host's facts (time context, insets, ...) to each page's args (page name,
 * key pageData); [log] gets one line per open / close.
 *
 * Saving: a host keeps [savedKeys] (identity only, the pages over the root) and hands them back to
 * [restore] in a new stack; the id serial restarts above the highest restored id, so a page opened
 * after a restore never reuses a restored page's content key (its saved UI state).
 */
class RaftPageStack(
    private val hostPageData: (pageName: String, pageData: JsonObject) -> JsonObject = { _, data -> data },
    private val log: (String) -> Unit = {},
    /** What a push does to the opener's open guard: Untimed where the stack draws no push slide (desktop). */
    private val pushTransition: RaftPageOpenTransition = RaftPageOpenTransition.Timed,
) {
    private var nextId = 0L

    /** Called as an open or a close changes [pages], before it is drawn (a host's transition timing). */
    var onChangeRequested: (() -> Unit)? = null

    /** The back stack, bottom first; the last entry is the page on screen. */
    val pages: SnapshotStateList<RaftStackPage> = mutableStateListOf(page(RAFT_APP_SHELL_PAGE, JsonObject(emptyMap())))

    fun navigatorFor(page: RaftStackPage): RaftCmpNavigator =
        object : RaftCmpNavigator {
            override fun openPage(pageName: String, pageData: JsonObject) = open(pageName, pageData, from = page)

            override fun closePage() = close(page)

            override fun openTransition(pageName: String, pageData: JsonObject) = pushTransition

            override fun topPage(): RaftCmpPageArgs? =
                pages.lastOrNull()?.let { RaftCmpPageArgs(it.key.pageName, it.key.pageData) }
        }

    fun open(pageName: String, pageData: JsonObject, from: RaftStackPage?) {
        log("open page=$pageName from=${from?.args?.pageName} data=${raftRedactedPageDataForLog(pageData).take(200)}")
        val replace = (pageData[RAFT_REPLACE_CURRENT_PAGE] as? JsonPrimitive)?.booleanOrNull == true
        val clearToShellRoot =
            (pageData[build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT] as? JsonPrimitive)?.booleanOrNull == true
        if (clearToShellRoot && pageName == RAFT_APP_SHELL_PAGE) {
            if (pages.size > 1) {
                onChangeRequested?.invoke()
                while (pages.size > 1) {
                    pages.removeAt(pages.lastIndex)
                }
            }
            return
        }
        val top = pages.lastOrNull()
        if (!replace && !clearToShellRoot && pageName != RAFT_APP_SHELL_PAGE && top != null &&
            raftPageRouteIdentity(top.key.pageName, top.key.pageData) == raftPageRouteIdentity(pageName, pageData)
        ) {
            // task #151: the page is already on screen (a double tap, a notification or link for
            // the page shown): a second entry would stack the same page twice.
            log("open page=$pageName ignored: same route as the top page ${top.contentKey}")
            return
        }
        val next = page(pageName, pageData)
        onChangeRequested?.invoke()
        when {
            pageName == RAFT_APP_SHELL_PAGE -> {
                pages.clear()
                pages.add(next)
            }
            clearToShellRoot -> {
                while (pages.size > 1) {
                    pages.removeAt(pages.lastIndex)
                }
                pages.add(next)
            }
            replace && from != null && pages.contains(from) -> pages[pages.indexOf(from)] = next
            else -> pages.add(next)
        }
    }

    fun close(page: RaftStackPage) {
        // The bottom entry stays, covered or not: the shell's root back handler calls closePage
        // when it has nothing left to pop (Android finishes the Activity there).
        if (page === pages.firstOrNull()) {
            log("close page=${page.args.pageName} ignored: root page")
            return
        }
        log("close page=${page.args.pageName}")
        if (pages.remove(page)) onChangeRequested?.invoke()
    }

    /** Closes the top page; false (nothing done) when only the root page is left. */
    fun back(): Boolean {
        if (pages.size <= 1) return false
        close(pages.last())
        return true
    }

    /** The keys of the pages over the root page, bottom first: what a host saves. */
    fun savedKeys(): List<RaftPageKey> = pages.drop(1).map { it.key }

    /**
     * Puts [keys] (a [savedKeys] list) back over the root page. Only a stack with nothing open over
     * its root accepts them; keys that repeat a content key, or reuse the root's, are refused whole
     * (false, nothing changed). The id serial continues above the highest restored id.
     */
    fun restore(keys: List<RaftPageKey>): Boolean {
        if (keys.isEmpty()) return true
        val root = pages.firstOrNull() ?: return false
        val contentKeys = keys.map { it.contentKey }
        if (pages.size != 1 || contentKeys.toSet().size != keys.size || root.contentKey in contentKeys) {
            log("restore refused pages=${pages.size} keys=$contentKeys")
            return false
        }
        pages.addAll(keys.map { key -> RaftStackPage(key, RaftCmpPageArgs(key.pageName, hostPageData(key.pageName, key.pageData))) })
        nextId = maxOf(nextId, keys.maxOf { it.id } + 1)
        log("restore pages=$contentKeys nextId=$nextId")
        return true
    }

    private fun page(pageName: String, pageData: JsonObject): RaftStackPage {
        val key =
            RaftPageKey.create(pageName, pageData, nextId++) { field ->
                log("open page=$pageName dropped non-identity pageData key=$field")
            }
        return RaftStackPage(key, RaftCmpPageArgs(pageName, hostPageData(pageName, key.pageData)))
    }
}

private val RaftPageStackRedactedUrlKeys =
    setOf(
        build.raft.app.settings.SETTINGS_WEB_VIEW_TARGET_URL,
        build.raft.app.RAFT_IN_APP_BROWSER_URL_KEY,
    )

/** Redacts web URL fields in [pageData] to origin + first path segment before writing stack logs. */
internal fun raftRedactedPageDataForLog(pageData: JsonObject): String {
    if (RaftPageStackRedactedUrlKeys.none { it in pageData }) return pageData.toString()
    val sanitized =
        JsonObject(
            pageData.mapValues { (key, value) ->
                val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (key in RaftPageStackRedactedUrlKeys && raw != null) {
                    JsonPrimitive(build.raft.app.raftOwnWebUrlForLog(raw))
                } else {
                    value
                }
            }
        )
    return sanitized.toString()
}
