package build.raft.designsystem

import build.raft.designsystem.components.RaftFitToolbarStep
import build.raft.designsystem.components.RaftFitToolbarWidths
import build.raft.designsystem.components.raftFitToolbarStepMeasuring
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * RaftFitToolbar measures a part's given-way form only once a step needs it (#proj-mobile:#269):
 * the step it takes is the one measuring every form first would, and a toolbar whose words fit
 * measures none of them.
 */
class RaftFitToolbarStepMeasuringTest {
    private fun full(all: RaftFitToolbarWidths) =
        all.copy(scopeSelect = 0, filterIcons = 0, displayIcons = 0, secondaryIcons = 0, primaryPlus = 0)

    private fun giveWay(all: RaftFitToolbarWidths, measured: RaftFitToolbarWidths, step: RaftFitToolbarStep) =
        when (step) {
            RaftFitToolbarStep.DisplayIcons -> measured.copy(displayIcons = all.displayIcons)
            RaftFitToolbarStep.FilterIcons -> measured.copy(filterIcons = all.filterIcons)
            RaftFitToolbarStep.SecondaryIcons -> measured.copy(secondaryIcons = all.secondaryIcons)
            RaftFitToolbarStep.PrimaryPlus -> measured.copy(primaryPlus = all.primaryPlus)
            RaftFitToolbarStep.ScopeSelect -> measured.copy(scopeSelect = all.scopeSelect)
            else -> measured
        }

    /** The step measuring every form first takes, the original measure. */
    private fun eager(all: RaftFitToolbarWidths, available: Int, wrap: Boolean) =
        raftFitToolbarStepMeasuring(all, available, wrap) { measured, _ -> measured }.first

    @Test
    fun takesTheStepMeasuringEveryFormFirstWould() {
        val random = Random(269)
        repeat(5_000) {
            fun part(max: Int) = if (random.nextInt(4) == 0) 0 else random.nextInt(1, max)
            val all =
                RaftFitToolbarWidths(
                    gap = 8,
                    scope = part(300),
                    scopeSelect = random.nextInt(1, 200),
                    searchMin = part(120),
                    searchButton = 32,
                    filters = part(400),
                    filterIcons = random.nextInt(1, 200),
                    display = part(300),
                    displayIcons = random.nextInt(1, 120),
                    secondary = part(200),
                    secondaryIcons = random.nextInt(1, 80),
                    more = 32,
                    primary = part(200),
                    primaryPlus = random.nextInt(1, 80),
                )
            val available = random.nextInt(0, 1600)
            val wrap = random.nextBoolean()
            val (step, measured) = raftFitToolbarStepMeasuring(full(all), available, wrap) { m, s -> giveWay(all, m, s) }
            assertEquals(eager(all, available, wrap), step, "$all at $available, wrap $wrap")
            // Every form the chosen step's parts take is measured.
            if (step >= RaftFitToolbarStep.ScopeSelect && all.scope > 0) assertEquals(all.scopeSelect, measured.scopeSelect)
        }
    }

    @Test
    fun wordsThatFitMeasureNoGivenWayForm() {
        val widths = RaftFitToolbarWidths(gap = 8, scope = 240, searchMin = 120, searchButton = 32, filters = 200, display = 140, secondary = 130, more = 32, primary = 160)
        val asked = mutableListOf<RaftFitToolbarStep>()
        val (step, _) = raftFitToolbarStepMeasuring(widths, 2000, wrap = false) { m, s -> m.also { asked += s } }
        assertEquals(RaftFitToolbarStep.None, step)
        assertEquals(listOf(RaftFitToolbarStep.None), asked)
    }

    @Test
    fun measuresTheFormsOnlyUpToTheStepThatFits() {
        // 240 + 120 + 200 + 140 + 130 + 160 + 5 * 8 = 1030: the display icons (60) are the first step to fit.
        val all =
            RaftFitToolbarWidths(
                gap = 8, scope = 240, scopeSelect = 80, searchMin = 120, searchButton = 32, filters = 200, filterIcons = 60,
                display = 140, displayIcons = 60, secondary = 130, secondaryIcons = 32, more = 32, primary = 160, primaryPlus = 40,
            )
        val asked = mutableListOf<RaftFitToolbarStep>()
        val (step, _) = raftFitToolbarStepMeasuring(full(all), 1000, wrap = false) { m, s -> giveWay(all, m, s).also { asked += s } }
        assertEquals(RaftFitToolbarStep.DisplayIcons, step)
        assertEquals(listOf(RaftFitToolbarStep.None, RaftFitToolbarStep.DisplayIcons), asked)
    }
}
