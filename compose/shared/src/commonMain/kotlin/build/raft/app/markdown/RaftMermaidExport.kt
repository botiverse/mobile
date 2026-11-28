package build.raft.app.markdown

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import build.raft.app.RaftColor
import build.raft.mermaid.compose.MeasuredMermaidScene
import build.raft.mermaid.compose.drawMermaidScene
import build.raft.mermaid.compose.measureMermaidScene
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
import build.raft.mermaid.layout.StrokePattern
import build.raft.mermaid.layout.TextAnchor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val RAFT_MERMAID_EXPORT_BACKGROUND_HEX = "#ffffff"
private const val RAFT_MERMAID_PNG_MAX_SCALE = 2.0
private const val RAFT_MERMAID_PNG_MAX_SIDE_PX = 4096.0
private const val RAFT_MERMAID_COORD_EPSILON = 1e-4

internal data class RaftMermaidPngSize(
    val width: Int,
    val height: Int,
    val scale: Float,
)

private data class SvgResolvedColor(
    val paint: String,
    val opacity: Double,
)

/**
 * Target PNG pixel size and scale matching web `mermaidDownload.ts` (`svgToPngBlob`):
 * up to 2x scale, clamped so the longer side never exceeds 4096px.
 */
internal fun raftMermaidPngDimensions(sceneWidth: Double, sceneHeight: Double): RaftMermaidPngSize? {
    if (!sceneWidth.isFinite() || !sceneHeight.isFinite() || sceneWidth <= 0.0 || sceneHeight <= 0.0) {
        return null
    }
    val maxDimension = max(sceneWidth, sceneHeight)
    val scale = min(RAFT_MERMAID_PNG_MAX_SCALE, RAFT_MERMAID_PNG_MAX_SIDE_PX / max(1.0, maxDimension))
    val width = max(1, (sceneWidth * scale).roundToInt())
    val height = max(1, (sceneHeight * scale).roundToInt())
    return RaftMermaidPngSize(width = width, height = height, scale = scale.toFloat())
}

/**
 * Serializes a rendered [LayoutScene] to a standalone SVG 1.1 document (matching web's
 * `background-color: #ffffff` paper fill and all 7 `build.raft.mermaid.layout` draw commands).
 */
internal fun raftMermaidSceneToSvg(
    scene: LayoutScene,
    backgroundHex: String = RAFT_MERMAID_EXPORT_BACKGROUND_HEX,
): String {
    val width = scene.width.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    val height = scene.height.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    val defs = StringBuilder()
    val body = StringBuilder()
    var nextGradientIndex = 0

    for (command in scene.commands) {
        when (command) {
            is DrawRect -> {
                body.append("<rect x=\"").append(svgNum(command.rect.x))
                body.append("\" y=\"").append(svgNum(command.rect.y))
                body.append("\" width=\"").append(svgNum(command.rect.width))
                body.append("\" height=\"").append(svgNum(command.rect.height)).append('"')
                if (command.cornerRadius > 0.0) {
                    val r = svgNum(command.cornerRadius)
                    body.append(" rx=\"").append(r).append("\" ry=\"").append(r).append('"')
                }
                appendFillAttrs(body, command.fill)
                appendStrokeAttrs(body, command.stroke, command.strokeWidth, StrokePattern.SOLID)
                body.append("/>\n")
            }

            is DrawEllipse -> {
                body.append("<ellipse cx=\"").append(svgNum(command.center.x))
                body.append("\" cy=\"").append(svgNum(command.center.y))
                body.append("\" rx=\"").append(svgNum(command.radiusX))
                body.append("\" ry=\"").append(svgNum(command.radiusY)).append('"')
                appendFillAttrs(body, command.fill, extraOpacity = command.fillOpacity)
                appendStrokeAttrs(body, command.stroke, command.strokeWidth, StrokePattern.SOLID)
                body.append("/>\n")
            }

            is DrawLine -> {
                body.append("<line x1=\"").append(svgNum(command.from.x))
                body.append("\" y1=\"").append(svgNum(command.from.y))
                body.append("\" x2=\"").append(svgNum(command.to.x))
                body.append("\" y2=\"").append(svgNum(command.to.y)).append('"')
                appendStrokeAttrs(body, command.stroke, command.strokeWidth, command.pattern)
                body.append("/>\n")
            }

            is DrawPolyline -> {
                if (command.points.isNotEmpty()) {
                    body.append("<polyline fill=\"none\" points=\"")
                    command.points.forEachIndexed { index, point ->
                        if (index > 0) body.append(' ')
                        body.append(svgNum(point.x)).append(',').append(svgNum(point.y))
                    }
                    body.append('"')
                    appendStrokeAttrs(body, command.stroke, command.strokeWidth, command.pattern)
                    body.append("/>\n")
                }
            }

            is DrawPolygon -> {
                if (command.points.isNotEmpty()) {
                    val gradient = command.gradient
                    body.append("<polygon points=\"")
                    command.points.forEachIndexed { index, point ->
                        if (index > 0) body.append(' ')
                        body.append(svgNum(point.x)).append(',').append(svgNum(point.y))
                    }
                    body.append('"')
                    if (gradient != null) {
                        val id = "mermaid-grad-${nextGradientIndex++}"
                        appendLinearGradientDef(defs, id, gradient)
                        body.append(" fill=\"url(#").append(id).append(")\"")
                    } else {
                        appendFillAttrs(body, command.fill)
                    }
                    body.append("/>\n")
                }
            }

            is DrawPath -> {
                val pathData = serializeSvgPathData(command)
                if (pathData.isNotEmpty()) {
                    body.append("<path fill=\"none\" d=\"").append(pathData).append('"')
                    appendStrokeAttrs(body, command.stroke, command.strokeWidth, command.pattern)
                    body.append("/>\n")
                }
            }

            is DrawText -> {
                val anchor =
                    when (command.anchor) {
                        TextAnchor.START -> "start"
                        TextAnchor.MIDDLE -> "middle"
                        TextAnchor.END -> "end"
                    }
                body.append("<text x=\"").append(svgNum(command.origin.x))
                body.append("\" y=\"").append(svgNum(command.origin.y))
                body.append("\" text-anchor=\"").append(anchor)
                body.append("\" font-size=\"").append(svgNum(command.style.fontSize)).append('"')
                if (command.style.fontFamily.isNotBlank()) {
                    body.append(" font-family=\"").append(escapeSvgXml(command.style.fontFamily)).append('"')
                }
                if (command.style.fontWeight != 400) {
                    body.append(" font-weight=\"").append(command.style.fontWeight).append('"')
                }
                if (command.style.italic) {
                    body.append(" font-style=\"italic\"")
                }
                appendFillAttrs(body, command.style.color)
                body.append('>')
                body.append(escapeSvgXml(command.text))
                body.append("</text>\n")
            }
        }
    }

    val safeBg = escapeSvgXml(backgroundHex)
    val wStr = svgNum(width)
    val hStr = svgNum(height)
    return buildString {
        append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(wStr)
        append("\" height=\"").append(hStr)
        append("\" viewBox=\"0 0 ").append(wStr).append(' ').append(hStr)
        append("\" style=\"background-color:").append(safeBg).append("\">\n")
        scene.accessibilityTitle?.takeIf { it.isNotBlank() }?.let { title ->
            append("<title>").append(escapeSvgXml(title)).append("</title>\n")
        }
        scene.accessibilityDescription?.takeIf { it.isNotBlank() }?.let { desc ->
            append("<desc>").append(escapeSvgXml(desc)).append("</desc>\n")
        }
        if (defs.isNotEmpty()) {
            append("<defs>\n").append(defs).append("</defs>\n")
        }
        append("<rect width=\"100%\" height=\"100%\" fill=\"").append(safeBg).append("\"/>\n")
        append(body)
        append("</svg>\n")
    }
}

/**
 * Renders a pre-measured [MeasuredMermaidScene] onto an offscreen [ImageBitmap] at the web-parity
 * PNG export dimensions ([raftMermaidPngDimensions]). Must run on a thread safe for Compose drawing
 * (the caller's main thread); the returned [ImageBitmap] can then be PNG-compressed off-main via
 * [raftEncodeToPngBytes].
 */
internal fun raftRenderMermaidSceneToBitmap(measured: MeasuredMermaidScene): ImageBitmap? {
    val size = raftMermaidPngDimensions(measured.scene.width, measured.scene.height) ?: return null
    return runCatching {
        val bitmap = ImageBitmap(size.width, size.height)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = Canvas(bitmap),
            size = Size(size.width.toFloat(), size.height.toFloat()),
        ) {
            drawRect(RaftColor.StickerPaper)
            drawMermaidScene(measured, size.scale)
        }
        bitmap
    }.getOrNull()
}

/** Convenience helper for callers/tests that have a [LayoutScene] and [TextMeasurer]. */
internal fun raftMermaidSceneToPngBytes(
    scene: LayoutScene,
    textMeasurer: TextMeasurer,
    diagramTextStyle: TextStyle,
): ByteArray? {
    val measured = measureMermaidScene(scene, textMeasurer, diagramTextStyle)
    val bitmap = raftRenderMermaidSceneToBitmap(measured) ?: return null
    return bitmap.raftEncodeToPngBytes()
}

internal expect fun ImageBitmap.raftEncodeToPngBytes(): ByteArray?

/**
 * Normalizes a [SceneColor] for SVG 1.1 compatibility: `mermaid-layout-simple` emits 8-digit
 * `#RRGGBBAA` (e.g. `#00000000` for transparent fills/strokes), which SVG 1.1 viewers reject and
 * fall back to opaque black. Zero alpha becomes `none`; partial alpha becomes `#RRGGBB` + opacity.
 */
private fun resolveSvgColor(color: SceneColor?): SvgResolvedColor? {
    val raw = color?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.equals("none", ignoreCase = true) || raw.equals("transparent", ignoreCase = true)) {
        return SvgResolvedColor(paint = "none", opacity = 0.0)
    }
    if (raw.startsWith("#")) {
        val hex = raw.substring(1)
        val isHex = hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        if (isHex) {
            when (hex.length) {
                8 -> {
                    val alpha = hex.substring(6, 8).toInt(16)
                    if (alpha == 0) return SvgResolvedColor(paint = "none", opacity = 0.0)
                    return SvgResolvedColor(paint = "#${hex.substring(0, 6)}", opacity = alpha / 255.0)
                }
                4 -> {
                    val aDigit = hex.substring(3, 4).toInt(16)
                    if (aDigit == 0) return SvgResolvedColor(paint = "none", opacity = 0.0)
                    val r = hex[0]
                    val g = hex[1]
                    val b = hex[2]
                    return SvgResolvedColor(paint = "#$r$r$g$g$b$b", opacity = (aDigit * 17) / 255.0)
                }
            }
        }
    }
    return SvgResolvedColor(paint = escapeSvgXml(raw), opacity = 1.0)
}

private fun appendFillAttrs(
    out: StringBuilder,
    fill: SceneColor?,
    extraOpacity: Double = 1.0,
) {
    val resolved = resolveSvgColor(fill)
    if (resolved == null || resolved.paint == "none") {
        out.append(" fill=\"none\"")
        return
    }
    val combinedOpacity = (resolved.opacity * extraOpacity).coerceIn(0.0, 1.0)
    if (combinedOpacity <= 0.0) {
        out.append(" fill=\"none\"")
        return
    }
    out.append(" fill=\"").append(resolved.paint).append('"')
    if (combinedOpacity < 1.0) {
        out.append(" fill-opacity=\"").append(svgNum(combinedOpacity)).append('"')
    }
}

private fun appendStrokeAttrs(
    out: StringBuilder,
    stroke: SceneColor?,
    strokeWidth: Double,
    pattern: StrokePattern,
) {
    if (strokeWidth <= 0.0) return
    val resolved = resolveSvgColor(stroke) ?: return
    if (resolved.paint == "none" || resolved.opacity <= 0.0) return
    out.append(" stroke=\"").append(resolved.paint).append('"')
    if (resolved.opacity < 1.0) {
        out.append(" stroke-opacity=\"").append(svgNum(resolved.opacity)).append('"')
    }
    out.append(" stroke-width=\"").append(svgNum(strokeWidth)).append('"')
    if (pattern == StrokePattern.DASHED) {
        out.append(" stroke-dasharray=\"6 4\"")
    }
}

private fun appendLinearGradientDef(
    defs: StringBuilder,
    id: String,
    gradient: SceneLinearGradient,
) {
    val startResolved = resolveSvgColor(gradient.startColor) ?: SvgResolvedColor("#000000", 0.0)
    val endResolved = resolveSvgColor(gradient.endColor) ?: SvgResolvedColor("#000000", 0.0)
    val baseOpacity = gradient.opacity.coerceIn(0.0, 1.0)
    val startOpacity = (startResolved.opacity * baseOpacity).coerceIn(0.0, 1.0)
    val endOpacity = (endResolved.opacity * baseOpacity).coerceIn(0.0, 1.0)
    val startPaint = if (startResolved.paint == "none") "#000000" else startResolved.paint
    val endPaint = if (endResolved.paint == "none") "#000000" else endResolved.paint

    defs.append("<linearGradient id=\"").append(id)
    defs.append("\" gradientUnits=\"userSpaceOnUse\" x1=\"").append(svgNum(gradient.from.x))
    defs.append("\" y1=\"").append(svgNum(gradient.from.y))
    defs.append("\" x2=\"").append(svgNum(gradient.to.x))
    defs.append("\" y2=\"").append(svgNum(gradient.to.y)).append("\">\n")
    defs.append("<stop offset=\"0%\" stop-color=\"").append(startPaint).append('"')
    if (startOpacity < 1.0) defs.append(" stop-opacity=\"").append(svgNum(startOpacity)).append('"')
    defs.append("/>\n")
    defs.append("<stop offset=\"100%\" stop-color=\"").append(endPaint).append('"')
    if (endOpacity < 1.0) defs.append(" stop-opacity=\"").append(svgNum(endOpacity)).append('"')
    defs.append("/>\n")
    defs.append("</linearGradient>\n")
}

private fun serializeSvgPathData(command: DrawPath): String {
    if (command.segments.isEmpty()) return ""
    val out = StringBuilder()
    var hasCurrentPoint = false
    var currentX = 0.0
    var currentY = 0.0

    for (segment in command.segments) {
        when (segment) {
            is PathMove -> {
                if (out.isNotEmpty()) out.append(' ')
                out.append("M ").append(svgNum(segment.to.x)).append(' ').append(svgNum(segment.to.y))
                currentX = segment.to.x
                currentY = segment.to.y
                hasCurrentPoint = true
            }

            is PathLine -> {
                if (out.isNotEmpty()) out.append(' ')
                out.append(if (hasCurrentPoint) "L " else "M ")
                    .append(svgNum(segment.to.x)).append(' ').append(svgNum(segment.to.y))
                currentX = segment.to.x
                currentY = segment.to.y
                hasCurrentPoint = true
            }

            is PathQuadratic -> {
                if (out.isNotEmpty()) out.append(' ')
                if (!hasCurrentPoint) {
                    out.append("M ").append(svgNum(segment.control.x)).append(' ').append(svgNum(segment.control.y)).append(' ')
                }
                out.append("Q ")
                    .append(svgNum(segment.control.x)).append(' ').append(svgNum(segment.control.y)).append(' ')
                    .append(svgNum(segment.to.x)).append(' ').append(svgNum(segment.to.y))
                currentX = segment.to.x
                currentY = segment.to.y
                hasCurrentPoint = true
            }

            is PathArc -> {
                val start = segment.start
                if (!hasCurrentPoint) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append("M ").append(svgNum(start.x)).append(' ').append(svgNum(start.y))
                    hasCurrentPoint = true
                } else if (abs(currentX - start.x) > RAFT_MERMAID_COORD_EPSILON || abs(currentY - start.y) > RAFT_MERMAID_COORD_EPSILON) {
                    // Matches MermaidCanvasKt.drawPath, which calls path.lineTo(segment.start) before arcTo.
                    out.append(" L ").append(svgNum(start.x)).append(' ').append(svgNum(start.y))
                }
                val r = abs(segment.radius)
                val largeArcFlag = if (abs(segment.sweepAngle) > PI) 1 else 0
                val sweepFlag = if (segment.sweepAngle >= 0.0) 1 else 0
                val end = segment.end
                out.append(" A ").append(svgNum(r)).append(' ').append(svgNum(r))
                    .append(" 0 ").append(largeArcFlag).append(' ').append(sweepFlag).append(' ')
                    .append(svgNum(end.x)).append(' ').append(svgNum(end.y))
                currentX = end.x
                currentY = end.y
            }
        }
    }
    return out.toString()
}

private fun svgNum(value: Double): String {
    if (!value.isFinite()) return "0"
    val scaled = (value * 1000.0).roundToLong()
    if (scaled == 0L) return "0"
    val negative = scaled < 0L
    val absScaled = if (negative) -scaled else scaled
    val whole = absScaled / 1000L
    val frac = (absScaled % 1000L).toInt()
    val prefix = if (negative) "-" else ""
    if (frac == 0) return "$prefix$whole"
    val fracStr = frac.toString().padStart(3, '0').trimEnd('0')
    return "$prefix$whole.$fracStr"
}

private fun escapeSvgXml(text: String): String =
    buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
