package com.xiaozhou.yuanzheng

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * 2027-01-01：贴纸栏 15 枚自绘圆章（照 v5 UI 稿 1:1 搬成 Compose Canvas）。
 * 全部用基本几何（圆 / 椭圆 / 直线 / 自算坐标的曲线）画的，不引任何外部图标库路径、无 emoji、无字库字形。
 * 坐标沿用 24×24 的稿格，圆心 (12,12)、底盘半径 10.5。
 */
enum class StickerKind(val label: String) {
    SPROUT("芽"), FLOWER("花"), SUN("阳"), MOON("月"), CLOUD("云"),
    RAIN("雨"), SNOW("雪"), LEAF("叶"), WHEAT("麦"), STAR("星"),
    MOUNTAIN("山"), WAVE("浪"), BELL("铃"), COMPASS("罗盘"), FLAME("火")
}

val STICKER_KINDS: List<StickerKind> = StickerKind.entries

/**
 * 一枚圆章：34 单位里画白底圆（chipBg + 1 单位 ring 描边），里面 21 单位画彩色圆盘＋图形。
 * size 就是整枚圆章的外径；scale = size / 34。
 */
@Composable
fun StickerBadge(
    kind: StickerKind,
    bg: Color,
    fg: Color,
    chipBg: Color,
    ring: Color,
    size: Dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.size(size)) {
        val k = this.size.minDimension / 34f
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(chipBg, radius = 17f * k, center = c)
        drawCircle(ring, radius = 17f * k, center = c, style = Stroke(width = 1f * k))
        val u = 21f * k / 24f
        drawStickerGlyph(kind, bg, fg, u, c.x - 12f * u, c.y - 12f * u)
    }
}

private fun DrawScope.drawStickerGlyph(kind: StickerKind, bg: Color, fg: Color, u: Float, ox: Float, oy: Float) {
    withTransform({
        translate(ox, oy)
        scale(u, u, pivot = Offset.Zero)
    }) {
        // 底色圆盘（每枚都有）
        drawCircle(bg, radius = 10.5f, center = Offset(12f, 12f))

        when (kind) {
            StickerKind.SPROUT -> {
                drawLine(fg, Offset(12f, 18.8f), Offset(12f, 11.6f), strokeWidth = 1.5f, cap = StrokeCap.Round)
                drawPath(Path().apply {
                    moveTo(11.7f, 12.4f)
                    cubicTo(8.6f, 12.2f, 6.6f, 10.4f, 6.4f, 7.4f)
                    cubicTo(9.4f, 7.3f, 11.5f, 9.2f, 11.7f, 12.4f)
                    close()
                }, fg)
                drawPath(Path().apply {
                    moveTo(12.3f, 11.4f)
                    cubicTo(12.4f, 8.6f, 14.4f, 6.8f, 17.6f, 6.6f)
                    cubicTo(17.4f, 9.6f, 15.6f, 11.2f, 12.3f, 11.4f)
                    close()
                }, fg)
            }

            StickerKind.FLOWER -> {
                for (i in 0 until 5) {
                    rotate(72f * i, pivot = Offset(12f, 12f)) {
                        drawOval(fg, topLeft = Offset(12f - 2.15f, 7.1f - 3.35f), size = Size(4.3f, 6.7f))
                    }
                }
                drawCircle(bg, radius = 1.8f, center = Offset(12f, 12f))
            }

            StickerKind.SUN -> {
                drawCircle(fg, radius = 3.4f, center = Offset(12f, 12f))
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val cs = cos(a).toFloat()
                    val sn = sin(a).toFloat()
                    drawLine(
                        fg,
                        Offset(12f + 6.0f * cs, 12f + 6.0f * sn),
                        Offset(12f + 8.4f * cs, 12f + 8.4f * sn),
                        strokeWidth = 1.5f, cap = StrokeCap.Round
                    )
                }
            }

            StickerKind.MOON -> {
                drawCircle(fg, radius = 6.2f, center = Offset(11.4f, 12f))
                drawCircle(bg, radius = 5.1f, center = Offset(14.4f, 10f))
            }

            StickerKind.CLOUD -> {
                drawCircle(fg, radius = 2.9f, center = Offset(8.9f, 13.2f))
                drawCircle(fg, radius = 3.6f, center = Offset(12.4f, 11.1f))
                drawCircle(fg, radius = 2.7f, center = Offset(15.5f, 13.4f))
                drawRoundRect(
                    fg,
                    topLeft = Offset(8.4f, 12.4f),
                    size = Size(7.8f, 3.6f),
                    cornerRadius = CornerRadius(1.8f, 1.8f)
                )
            }

            StickerKind.RAIN -> {
                fun drop(cx: Float, cy: Float, sc: Float) {
                    val p = Path().apply {
                        moveTo(cx, cy - 3.2f * sc)
                        cubicTo(cx, cy - 3.2f * sc, cx - 2.5f * sc, cy + 0.4f * sc, cx - 2.5f * sc, cy + 2f * sc)
                        cubicTo(cx - 2.5f * sc, cy + 3.4f * sc, cx - 1.4f * sc, cy + 4.5f * sc, cx, cy + 4.5f * sc)
                        cubicTo(cx + 1.4f * sc, cy + 4.5f * sc, cx + 2.5f * sc, cy + 3.4f * sc, cx + 2.5f * sc, cy + 2f * sc)
                        cubicTo(cx + 2.5f * sc, cy + 0.4f * sc, cx, cy - 3.2f * sc, cx, cy - 3.2f * sc)
                        close()
                    }
                    drawPath(p, fg)
                }
                drop(8.3f, 11.2f, 1f)
                drop(15.7f, 11.2f, 1f)
                drop(12f, 7.4f, 0.82f)
            }

            StickerKind.SNOW -> {
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0 - 90.0)
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    drawLine(fg, Offset(12f, 12f), Offset(12f + 7.2f * dx, 12f + 7.2f * dy), strokeWidth = 1.25f, cap = StrokeCap.Round)
                    val bx = 12f + 4.6f * dx
                    val by = 12f + 4.6f * dy
                    for (d in doubleArrayOf(0.72, -0.72)) {
                        val a2 = a + d
                        drawLine(
                            fg, Offset(bx, by),
                            Offset(bx + 1.9f * cos(a2).toFloat(), by + 1.9f * sin(a2).toFloat()),
                            strokeWidth = 1.25f, cap = StrokeCap.Round
                        )
                    }
                }
            }

            StickerKind.LEAF -> {
                drawPath(Path().apply {
                    moveTo(6.6f, 17.4f)
                    cubicTo(6.6f, 17.4f, 8.0f, 7.6f, 17.8f, 6.2f)
                    cubicTo(18.4f, 15.6f, 11.6f, 18.0f, 6.6f, 17.4f)
                    close()
                }, fg)
                drawLine(bg, Offset(7.8f, 16.2f), Offset(15.2f, 8.8f), strokeWidth = 1.1f, cap = StrokeCap.Round)
            }

            StickerKind.WHEAT -> {
                drawLine(fg, Offset(12f, 19.4f), Offset(12f, 8.2f), strokeWidth = 1.3f, cap = StrokeCap.Round)
                val grains = listOf(
                    Triple(10.3f, 14.6f, -38f), Triple(13.7f, 14.6f, 38f),
                    Triple(10.2f, 11.8f, -38f), Triple(13.8f, 11.8f, 38f),
                    Triple(10.6f, 9.2f, -38f), Triple(13.4f, 9.2f, 38f)
                )
                for ((gx, gy, rot) in grains) {
                    rotate(rot, pivot = Offset(gx, gy)) {
                        drawOval(fg, topLeft = Offset(gx - 1.15f, gy - 2.15f), size = Size(2.3f, 4.3f))
                    }
                }
                drawOval(fg, topLeft = Offset(12f - 1.15f, 7.4f - 2.2f), size = Size(2.3f, 4.4f))
            }

            StickerKind.STAR -> {
                drawPath(Path().apply {
                    moveTo(12f, 4.6f); lineTo(13.5f, 10.5f); lineTo(19.4f, 12f); lineTo(13.5f, 13.5f)
                    lineTo(12f, 19.4f); lineTo(10.5f, 13.5f); lineTo(4.6f, 12f); lineTo(10.5f, 10.5f)
                    close()
                }, fg)
            }

            StickerKind.MOUNTAIN -> {
                drawPath(Path().apply {
                    moveTo(4.8f, 16.9f); lineTo(9.4f, 8.6f); lineTo(12.5f, 13.7f); lineTo(15.1f, 9.9f)
                    lineTo(19.4f, 16.9f); close()
                }, fg)
                drawPath(Path().apply {
                    moveTo(8.1f, 11.1f); lineTo(9.4f, 8.6f); lineTo(10.7f, 11.0f); lineTo(9.9f, 11.9f); close()
                }, bg)
            }

            StickerKind.WAVE -> {
                for (y in floatArrayOf(8.8f, 12.4f, 16f)) {
                    val p = Path().apply {
                        moveTo(5.4f, y)
                        quadraticBezierTo(7.6f, y - 1.9f, 9.8f, y)
                        quadraticBezierTo(12f, y + 1.9f, 14.2f, y)
                        quadraticBezierTo(16.4f, y - 1.9f, 18.6f, y)
                    }
                    drawPath(p, fg, style = Stroke(width = 1.45f, cap = StrokeCap.Round))
                }
            }

            StickerKind.BELL -> {
                drawCircle(fg, radius = 1.1f, center = Offset(12f, 4.9f))
                val arc = Rect(12f - 4.6f, 10.8f - 4.6f, 12f + 4.6f, 10.8f + 4.6f)
                drawPath(Path().apply {
                    moveTo(12f, 6.2f)
                    arcTo(arc, -90f, -90f, false)
                    lineTo(7.4f, 13.8f)
                    lineTo(5.7f, 16.3f)
                    lineTo(18.3f, 16.3f)
                    lineTo(16.6f, 13.8f)
                    lineTo(16.6f, 10.8f)
                    arcTo(arc, 0f, -90f, false)
                    close()
                }, fg)
                drawCircle(fg, radius = 1.8f, center = Offset(12f, 17.8f))
            }

            StickerKind.COMPASS -> {
                drawCircle(fg, radius = 6.6f, center = Offset(12f, 12f), style = Stroke(width = 1.35f))
                drawLine(fg, Offset(6.6f, 12f), Offset(17.4f, 12f), strokeWidth = 1.2f, cap = StrokeCap.Round)
                drawPath(Path().apply {
                    moveTo(12f, 5.2f); lineTo(13.5f, 12f); lineTo(12f, 18.8f); lineTo(10.5f, 12f); close()
                }, fg)
                drawCircle(bg, radius = 1.2f, center = Offset(12f, 12f))
            }

            StickerKind.FLAME -> {
                drawPath(Path().apply {
                    moveTo(12.2f, 4.8f)
                    cubicTo(12.2f, 4.8f, 17.4f, 9.4f, 17.4f, 13.6f)
                    arcTo(Rect(12f - 5.4f, 13.6f - 5.4f, 12f + 5.4f, 13.6f + 5.4f), 0f, 180f, false)
                    cubicTo(6.6f, 11.6f, 7.8f, 10.0f, 9.0f, 9.0f)
                    cubicTo(9.0f, 10.8f, 9.8f, 11.6f, 10.4f, 11.6f)
                    cubicTo(10.0f, 9.0f, 11.0f, 6.8f, 12.2f, 4.8f)
                    close()
                }, fg)
                drawPath(Path().apply {
                    moveTo(12f, 12.6f)
                    cubicTo(12f, 12.6f, 14.0f, 14.6f, 14.0f, 16.0f)
                    arcTo(Rect(12f - 2f, 16f - 2f, 12f + 2f, 16f + 2f), 0f, 180f, false)
                    cubicTo(10.0f, 14.6f, 12f, 12.6f, 12f, 12.6f)
                    close()
                }, bg)
            }
        }
    }
}
