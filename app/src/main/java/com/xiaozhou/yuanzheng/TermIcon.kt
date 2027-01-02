package com.xiaozhou.yuanzheng

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp

/**
 * 2027-01-01：节气格子里的小圆章。八种图形，照 12-28 四季款原稿的 SVG 抄成 Compose Canvas。
 * 坐标都是 24×24 的稿格（原 viewBox 0 0 24 24）。
 */
@Composable
fun TermIcon(kind: TermIcon, iconSize: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(iconSize)) {
        val u = size.minDimension / 24f
        fun o(x: Float, y: Float) = Offset(x * u, y * u)
        fun circle(c: Color, r: Float) = drawCircle(c, radius = r * u, center = o(12f, 12f))
        fun ring(c: Color, r: Float, w: Float) =
            drawCircle(c, radius = r * u, center = o(12f, 12f), style = Stroke(width = w * u))
        fun line(c: Color, x1: Float, y1: Float, x2: Float, y2: Float, w: Float) =
            drawLine(c, o(x1, y1), o(x2, y2), strokeWidth = w * u, cap = StrokeCap.Round)

        when (kind) {
            TermIcon.FLOWER -> {
                circle(Color(0xFFFFF9F4), 10.5f)
                ring(Color(0xFFDDA3AE), 10.5f, 1.2f)
                for (k in 0 until 5) {
                    rotate(72f * k, pivot = o(12f, 12f)) {
                        drawOval(
                            color = Color(0xFFDB93A0),
                            topLeft = o(12f - 2.2f, 7.2f - 3.4f),
                            size = Size(4.4f * u, 6.8f * u)
                        )
                    }
                }
                circle(Color(0xFFC29A3B), 1.4f)
            }

            TermIcon.SPROUT -> {
                val leaf1 = Path().apply {
                    moveTo(12f * u, 13f * u)
                    cubicTo(6f * u, 13f * u, 4f * u, 8f * u, 4f * u, 5f * u)
                    cubicTo(9f * u, 5f * u, 12f * u, 8f * u, 12f * u, 13f * u)
                    close()
                }
                drawPath(leaf1, Color(0xFF7FA277))
                val leaf2 = Path().apply {
                    moveTo(12f * u, 11f * u)
                    cubicTo(18f * u, 11f * u, 20f * u, 6f * u, 20f * u, 4f * u)
                    cubicTo(15f * u, 4f * u, 12f * u, 7f * u, 12f * u, 11f * u)
                    close()
                }
                drawPath(leaf2, Color(0xFF9BC29B))
                line(Color(0xFF7FA277), 12f, 21f, 12f, 11f, 1.8f)
            }

            TermIcon.SUN -> {
                circle(Color(0xFFE2B13C), 4.2f)
                val rays = listOf(
                    floatArrayOf(12f, 2.5f, 12f, 5f), floatArrayOf(12f, 19f, 12f, 21.5f),
                    floatArrayOf(2.5f, 12f, 5f, 12f), floatArrayOf(19f, 12f, 21.5f, 12f),
                    floatArrayOf(5.3f, 5.3f, 7.1f, 7.1f), floatArrayOf(16.9f, 16.9f, 18.7f, 18.7f),
                    floatArrayOf(18.7f, 5.3f, 16.9f, 7.1f), floatArrayOf(7.1f, 16.9f, 5.3f, 18.7f)
                )
                rays.forEach { r -> line(Color(0xFFE2B13C), r[0], r[1], r[2], r[3], 1.6f) }
            }

            TermIcon.SUNFLOWER -> {
                circle(Color(0xFFE2B13C), 10.5f)
                for (k in 0 until 8) {
                    rotate(45f * k, pivot = o(12f, 12f)) {
                        drawOval(
                            color = Color(0xFFFBFEFC),
                            topLeft = o(12f - 1.9f, 5.8f - 3f),
                            size = Size(3.8f * u, 6f * u)
                        )
                    }
                }
                circle(Color(0xFF8A5A2B), 4.6f)
                circle(Color(0xFFC0702B), 2.6f)
            }

            TermIcon.WAVE -> {
                circle(Color(0xFF4F9CB5), 10.5f)
                for (baseY in listOf(8.6f, 12.6f, 16.6f)) {
                    val p = Path().apply {
                        moveTo(4f * u, baseY * u)
                        quadraticBezierTo(8f * u, (baseY - 2.6f) * u, 12f * u, baseY * u)
                        quadraticBezierTo(16f * u, (baseY + 2.6f) * u, 20f * u, baseY * u)
                    }
                    drawPath(p, Color(0xFFF7FDFB), style = Stroke(width = 1.5f * u, cap = StrokeCap.Round))
                }
            }

            TermIcon.MAPLE -> {
                circle(Color(0xFFC0552F), 10.5f)
                val pts = listOf(
                    12f to 4f, 13.5f to 8f, 17f to 7f, 14.5f to 10.5f, 19f to 12f, 14.5f to 13.5f,
                    15.5f to 17f, 12f to 15.5f, 8.5f to 17f, 9.5f to 13.5f, 5f to 12f, 9.5f to 10.5f,
                    7f to 7f, 10.5f to 8f
                )
                val p = Path().apply {
                    pts.forEachIndexed { i, pt ->
                        if (i == 0) moveTo(pt.first * u, pt.second * u) else lineTo(pt.first * u, pt.second * u)
                    }
                    close()
                }
                drawPath(p, Color(0xFFFFF8F0))
            }

            TermIcon.SNOW -> {
                val c = Color(0xFF6E93B0)
                line(c, 12f, 3f, 12f, 21f, 1.5f)
                line(c, 4.2f, 7.5f, 19.8f, 16.5f, 1.5f)
                line(c, 19.8f, 7.5f, 4.2f, 16.5f, 1.5f)
                line(c, 9.6f, 4.8f, 12f, 7.2f, 1.5f)
                line(c, 12f, 7.2f, 14.4f, 4.8f, 1.5f)
                line(c, 9.6f, 19.2f, 12f, 16.8f, 1.5f)
                line(c, 12f, 16.8f, 14.4f, 19.2f, 1.5f)
                line(c, 5f, 10f, 8.4f, 10.8f, 1.5f)
                line(c, 8.4f, 10.8f, 7.2f, 7.4f, 1.5f)
                line(c, 19f, 14f, 15.6f, 13.2f, 1.5f)
                line(c, 15.6f, 13.2f, 16.8f, 16.6f, 1.5f)
                line(c, 19f, 10f, 15.6f, 10.8f, 1.5f)
                line(c, 15.6f, 10.8f, 16.8f, 7.4f, 1.5f)
                line(c, 5f, 14f, 8.4f, 13.2f, 1.5f)
                line(c, 8.4f, 13.2f, 7.2f, 16.6f, 1.5f)
            }

            TermIcon.PLUM -> {
                for (k in 0 until 6) {
                    rotate(60f * k, pivot = o(12f, 12f)) {
                        drawOval(
                            color = Color(0xFFC05A6A),
                            topLeft = o(12f - 3.2f, 6.4f - 4f),
                            size = Size(6.4f * u, 8f * u)
                        )
                    }
                }
                circle(Color(0xFFF2D08A), 2.4f)
            }
        }
    }
}
