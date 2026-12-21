package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.sp
import build.raft.app.markdown.raftKatexFontsReady
import build.raft.app.markdown.rememberRaftMathSetup
import com.hrm.latex.renderer.measure.LatexMeasurerState
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import com.hrm.latex.renderer.model.systemLatexFontFamilies
import kotlin.test.Test
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A formula shows as its source until the KaTeX fonts are loaded, never in system fonts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
@OptIn(ExperimentalTestApi::class)
class MarkdownMathFontsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun aFormulaIsLaidOutOnlyWithTheKatexFonts() {
        // The library's state before its fonts are loaded: system fonts.
        val systemFonts = LatexConfig(fontSize = 18.sp, fontFamilies = systemLatexFontFamilies())
        var measurer: LatexMeasurerState? = null
        runRobolectricComposeUiTest {
            setContent { measurer = rememberLatexMeasurer(systemFonts) }
            runOnIdle {
                assertFalse(checkNotNull(measurer).raftKatexFontsReady(systemFonts, with(density) { 18.sp.toPx() }))
            }
        }
        awaitRaftMathFonts()
    }
}

/** Composes a formula setup until the library has loaded the KaTeX fonts (once per process). */
@OptIn(ExperimentalTestApi::class)
internal fun awaitRaftMathFonts() = runRobolectricComposeUiTest {
    var ready by mutableStateOf(false)
    setContent { ready = rememberRaftMathSetup(15.sp, Color.Black) != null }
    // The load runs on Dispatchers.Default, which the test clock does not drive.
    waitUntil("the KaTeX fonts of latex-fonts-katex are loaded", timeoutMillis = 30_000) { ready }
}
