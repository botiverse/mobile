package build.raft.app.markdown

import build.raft.mermaid.layout.DrawEllipse
import build.raft.mermaid.layout.DrawLine
import build.raft.mermaid.layout.DrawPath
import build.raft.mermaid.layout.DrawPolygon
import build.raft.mermaid.layout.DrawPolyline
import build.raft.mermaid.layout.DrawRect
import build.raft.mermaid.layout.DrawText
import build.raft.mermaid.layout.LayoutScene
import build.raft.mermaid.layout.PathArc
import build.raft.mermaid.layout.PathLine
import build.raft.mermaid.layout.PathMove
import build.raft.mermaid.layout.PathQuadratic
import build.raft.mermaid.layout.SceneColor
import build.raft.mermaid.layout.SceneLinearGradient
import build.raft.mermaid.layout.ScenePoint
import build.raft.mermaid.layout.SceneRect
import build.raft.mermaid.layout.StrokePattern
import build.raft.mermaid.layout.TextAnchor
import build.raft.mermaid.layout.TextStyle
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftMermaidExportTest {

    @Test
    fun pngDimensionsMatchWeb2xScaleAnd4096Clamp() {
        assertNull(raftMermaidPngDimensions(0.0, 100.0))
        assertNull(raftMermaidPngDimensions(100.0, -5.0))
        assertNull(raftMermaidPngDimensions(Double.NaN, 100.0))
        assertNull(raftMermaidPngDimensions(Double.POSITIVE_INFINITY, 100.0))

        // Standard diagram scales up to 2x.
        val normal = assertNotNull(raftMermaidPngDimensions(400.0, 200.0))
        assertEquals(800, normal.width)
        assertEquals(400, normal.height)
        assertEquals(2f, normal.scale)

        // Large diagram clamps longer side to 4096px.
        val large = assertNotNull(raftMermaidPngDimensions(8192.0, 2048.0))
        assertEquals(4096, large.width)
        assertEquals(1024, large.height)
        assertEquals(0.5f, large.scale)
    }

    @Test
    fun sceneToSvgSerializesAllSevenDrawCommandsGradientsArcsAndXmlEscaping() {
        val scene =
            LayoutScene(
                width = 320.5,
                height = 180.0,
                commands =
                    listOf(
                        DrawRect(
                            rect = SceneRect(10.0, 20.0, 100.0, 40.0),
                            cornerRadius = 6.0,
                            fill = SceneColor("#f3f4f6"),
                            stroke = SceneColor("#111827"),
                            strokeWidth = 1.5,
                        ),
                        DrawEllipse(
                            center = ScenePoint(160.0, 40.0),
                            radiusX = 24.0,
                            radiusY = 12.0,
                            fill = SceneColor("#dbeafe"),
                            fillOpacity = 0.5,
                            stroke = SceneColor("#1d4ed8"),
                            strokeWidth = 1.0,
                        ),
                        DrawLine(
                            from = ScenePoint(110.0, 40.0),
                            to = ScenePoint(136.0, 40.0),
                            stroke = SceneColor("#374151"),
                            strokeWidth = 1.25,
                            pattern = StrokePattern.DASHED,
                        ),
                        DrawPolyline(
                            points = listOf(ScenePoint(10.0, 80.0), ScenePoint(50.0, 95.0), ScenePoint(90.0, 80.0)),
                            stroke = SceneColor("#047857"),
                            strokeWidth = 2.0,
                            pattern = StrokePattern.SOLID,
                        ),
                        DrawPolygon(
                            points = listOf(ScenePoint(200.0, 20.0), ScenePoint(240.0, 40.0), ScenePoint(200.0, 60.0)),
                            fill = SceneColor("#fde68a"),
                            gradient =
                                SceneLinearGradient(
                                    from = ScenePoint(200.0, 20.0),
                                    to = ScenePoint(240.0, 60.0),
                                    startColor = SceneColor("#fde68a"),
                                    endColor = SceneColor("#f59e0b"),
                                    opacity = 0.8,
                                ),
                        ),
                        DrawPath(
                            segments =
                                listOf(
                                    PathMove(ScenePoint(10.0, 120.0)),
                                    PathLine(ScenePoint(40.0, 120.0)),
                                    PathQuadratic(control = ScenePoint(60.0, 100.0), to = ScenePoint(80.0, 120.0)),
                                    PathArc(
                                        center = ScenePoint(100.0, 120.0),
                                        radius = 20.0,
                                        startAngle = PI,
                                        sweepAngle = PI * 0.5,
                                    ),
                                ),
                            stroke = SceneColor("#7c3aed"),
                            strokeWidth = 1.5,
                            pattern = StrokePattern.DASHED,
                        ),
                        DrawText(
                            text = "A < B & \"C\"",
                            origin = ScenePoint(60.0, 44.0),
                            anchor = TextAnchor.MIDDLE,
                            style =
                                TextStyle(
                                    fontSize = 14.0,
                                    fontFamily = "Inter",
                                    fontWeight = 600,
                                    color = SceneColor("#111827"),
                                    italic = true,
                                ),
                        ),
                    ),
                accessibilityTitle = "Flow <1>",
                accessibilityDescription = "Start & End",
                layoutValidation = null,
                links = emptyList(),
            )

        val svg = raftMermaidSceneToSvg(scene)
        assertTrue(svg.startsWith("""<svg xmlns="http://www.w3.org/2000/svg" width="320.5" height="180" viewBox="0 0 320.5 180" style="background-color:#ffffff">"""), svg)
        assertTrue(svg.contains("<title>Flow &lt;1&gt;</title>"), svg)
        assertTrue(svg.contains("<desc>Start &amp; End</desc>"), svg)
        assertTrue(svg.contains("""<rect width="100%" height="100%" fill="#ffffff"/>"""), svg)
        assertTrue(svg.contains("""<rect x="10" y="20" width="100" height="40" rx="6" ry="6" fill="#f3f4f6" stroke="#111827" stroke-width="1.5"/>"""), svg)
        assertTrue(svg.contains("""<ellipse cx="160" cy="40" rx="24" ry="12" fill="#dbeafe" fill-opacity="0.5" stroke="#1d4ed8" stroke-width="1"/>"""), svg)
        assertTrue(svg.contains("""<line x1="110" y1="40" x2="136" y2="40" stroke="#374151" stroke-width="1.25" stroke-dasharray="6 4"/>"""), svg)
        assertTrue(svg.contains("""<polyline fill="none" points="10,80 50,95 90,80" stroke="#047857" stroke-width="2"/>"""), svg)
        assertTrue(svg.contains("""<linearGradient id="mermaid-grad-0" gradientUnits="userSpaceOnUse" x1="200" y1="20" x2="240" y2="60">"""), svg)
        assertTrue(svg.contains("""stop-opacity="0.8""""), svg)
        assertTrue(svg.contains("""<polygon points="200,20 240,40 200,60" fill="url(#mermaid-grad-0)"/>"""), svg)
        // PathArc(center=(100,120), r=20, startAngle=PI -> (80,120), sweepAngle=PI/2 -> endAngle=1.5*PI -> (100,100)):
        assertTrue(svg.contains("""d="M 10 120 L 40 120 Q 60 100 80 120 A 20 20 0 0 1 100 100""""), svg)
        assertTrue(svg.contains("""<text x="60" y="44" text-anchor="middle" font-size="14" font-family="Inter" font-weight="600" font-style="italic" fill="#111827">A &lt; B &amp; &quot;C&quot;</text>"""), svg)
        assertTrue(svg.trimEnd().endsWith("</svg>"), svg)
    }

    @Test
    fun svgNormalizesEightDigitHexAlphaAndEmitsImplicitLineBeforeDisjointArc() {
        val scene =
            LayoutScene(
                width = 200.0,
                height = 120.0,
                commands =
                    listOf(
                        DrawRect(
                            rect = SceneRect(0.0, 0.0, 50.0, 30.0),
                            cornerRadius = 0.0,
                            fill = SceneColor("#00000000"),
                            stroke = SceneColor("#00000000"),
                            strokeWidth = 1.0,
                        ),
                        DrawRect(
                            rect = SceneRect(60.0, 0.0, 50.0, 30.0),
                            cornerRadius = 0.0,
                            fill = SceneColor("#33669980"),
                            stroke = SceneColor("#0f08"),
                            strokeWidth = 2.0,
                        ),
                        DrawPath(
                            segments =
                                listOf(
                                    PathMove(ScenePoint(10.0, 50.0)),
                                    // Disjoint start at (100, 50) + negative sweep (-PI -> sweepFlag=0, end=(60, 50))
                                    PathArc(
                                        center = ScenePoint(80.0, 50.0),
                                        radius = 20.0,
                                        startAngle = 0.0,
                                        sweepAngle = -PI,
                                    ),
                                ),
                            stroke = SceneColor("#111827"),
                            strokeWidth = 1.0,
                            pattern = StrokePattern.SOLID,
                        ),
                    ),
                accessibilityTitle = null,
                accessibilityDescription = null,
                layoutValidation = null,
                links = emptyList(),
            )

        val svg = raftMermaidSceneToSvg(scene)
        assertFalse(svg.contains("#00000000"), svg)
        assertTrue(svg.contains("""<rect x="0" y="0" width="50" height="30" fill="none"/>"""), svg)
        assertTrue(svg.contains("""fill="#336699" fill-opacity="0.502""""), svg)
        assertTrue(svg.contains("""stroke="#00ff00" stroke-opacity="0.533" stroke-width="2""""), svg)
        assertTrue(svg.contains("""d="M 10 50 L 100 50 A 20 20 0 0 0 60 50""""), svg)
    }

    @Test
    fun realFlowchartLayoutProducesValidDeterministicSvgAndFilename() {
        val laidOut = assertIs<RaftMermaidLayoutResult.Rendered>(raftMermaidLayout("graph TD\nA[Start] --> B[End]"))
        val svg1 = raftMermaidSceneToSvg(laidOut.scene)
        val svg2 = raftMermaidSceneToSvg(laidOut.scene)
        assertEquals(svg1, svg2)
        assertTrue(svg1.contains("Start"), svg1)
        assertTrue(svg1.contains("End"), svg1)
        assertTrue(raftMermaidDiagramFilename(svg1, "svg").matches(Regex("^mermaid-[0-9a-f]{8}\\.svg$")))
        assertTrue(raftMermaidDiagramFilename(svg1, "png").matches(Regex("^mermaid-[0-9a-f]{8}\\.png$")))
    }
}
