package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import build.raft.app.data.KeyValueRaftHomeSectionCollapseStore
import build.raft.app.data.RaftHomeSectionCollapseStore
import build.raft.app.data.raftSharedPreferenceStore

/** The signed-in person's remembered Home section choices; null where this device has no storage. */
@Composable
internal fun rememberHomeSectionCollapseStore(userId: String): RaftHomeSectionCollapseStore? =
    remember(userId) {
        runCatching { raftSharedPreferenceStore() }.getOrNull()
            ?.let { KeyValueRaftHomeSectionCollapseStore(it, userId) }
    }

/**
 * Collapsed Home sections: a header tap shows at once and is stored; everything else reads the
 * stored choice on the first frame. Without a [store] a tap lasts as long as the screen.
 */
internal class HomeSectionCollapseState(private val store: RaftHomeSectionCollapseStore?) {
    private val taps = mutableStateMapOf<String, Boolean>()
    private val stored = HashMap<String, Boolean>()

    fun isCollapsed(section: String): Boolean =
        taps[section] ?: stored.getOrPut(section) { store?.isCollapsed(section) ?: false }

    fun setCollapsed(section: String, collapsed: Boolean) {
        taps[section] = collapsed
        store?.setCollapsed(section, collapsed)
    }
}
