package build.raft.app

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
import org.robolectric.RuntimeEnvironment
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
    // Fails here, by name, when latex-fonts-katex is not packaged.
    RuntimeEnvironment.getApplication().assets
        .open("composeResources/com.hrm.latex.fonts.katex.resources/font/katex_main_regular.ttf").close()
    val config = LatexConfig(fontSize = 18.sp)
    var ready = false
    var measurer: LatexMeasurerState? = null
    setContent {
        ready = rememberRaftMathSetup(15.sp, Color.Black) != null
        measurer = rememberLatexMeasurer(config)
    }
    // The load runs on Dispatchers.Default, which the test clock does not drive, and Compose hears
    // of it through the main looper, which only waitForIdle runs here.
    val deadline = System.nanoTime() + 30_000_000_000
    while (true) {
        waitForIdle()
        if (ready) break
        if (System.nanoTime() > deadline) {
            val height = runOnIdle { measurer?.measure("x", config)?.contentHeightPx }
            error("waited 30 s for the KaTeX fonts; x is $height px high at ${with(density) { 18.sp.toPx() }} px")
        }
        Thread.sleep(10)
    }
}
