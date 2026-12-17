package build.raft.app.markdown

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

class RaftAutospaceRenderNodeTest {
    @Test
    fun renderNodeModifierAppliesOnlyOnAndroidWhenAutospaceSpansExist() {
        assertSame(Modifier, raftAutospaceRenderNodeModifier(hasAutospaceSpans = false, isAndroid = true))
        assertSame(Modifier, raftAutospaceRenderNodeModifier(hasAutospaceSpans = true, isAndroid = false))
        assertSame(Modifier, raftAutospaceRenderNodeModifier(hasAutospaceSpans = false, isAndroid = false))

        val androidLayer = raftAutospaceRenderNodeModifier(hasAutospaceSpans = true, isAndroid = true)
        assertNotEquals(Modifier, androidLayer)
        // Reuses one immutable singleton (zero per-recomposition allocation).
        assertSame(androidLayer, raftAutospaceRenderNodeModifier(hasAutospaceSpans = true, isAndroid = true))
        // Default CompositingStrategy.Auto and clip = false (never Offscreen).
        assertEquals(
            Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Auto, clip = false),
            androidLayer,
        )
        assertNotEquals(
            Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen, clip = false),
            androidLayer,
        )
    }
}
