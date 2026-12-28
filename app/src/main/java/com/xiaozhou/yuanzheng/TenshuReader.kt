package com.xiaozhou.yuanzheng

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1.0.12k：读「状况」面板**右栏**的 6 个有效格（内番 / 锻冶所一~三 / 修复工场一~二）。
 *
 * 跟远征（PanelReader）分开、各自独立：
 *   - 远征读左栏五条队（红标签＋固定时间格位）；
 *   - 天守阁读右栏日课（白分隔线＋色块标签定行，每格固定 6 个数字格位）。
 *
 * 每格给三种结论之一：
 *   - RUN：读出 hh:mm:ss（时放宽到 0–99，分/秒 0–59）；
 *   - IDLE：带内认到空闲字样（待机中 / 完成 / 未使用）；
 *   - CHECK：有字但既没读出时间串、也没认出空闲字样（不算已读，留给校准）。
 *   带内没字 → NONE（当没读到，不写）。
 *
 * 1.0.12m：不再写死 2160×1080 —— 任意分辨率先把整帧归一化到 2160×1080 参考坐标
 * （游戏 UI 按设计稿 2000×1125 等比缩放＋居中），再走同一套读数；
 * 数字格读法也加了容错：先按「列墨迹里离格心最近的连块」认，读不出再回退固定格位 ±2px。
 *
 * 1.0.12n：右栏位置不靠离线拟合的偏移 —— 跟计时器同一套「公式当先验、位置每帧实测」：
 *   s = min(宽÷2000, 高÷1125) 只当先验；每帧在全幅里找两条白分隔线
 *   （同 x 端点、间距 385.4×s），拿实测到的位置当锚点，再用 s 把格位换算回 2160×1080 参考系读数。
 *   （12m 的 shift（REF_COL_X / NARROW_COL_X / 665 那串）是拿 13 档图反推的常数，已弃用。）
 *
 * 先用两条白分隔线的实测锚点校验是不是「状况」页右栏，
 * 对不上就返回 null —— 这一帧当没看到，不写任何数据。
 *
 * 数字字形跟远征左栏是同一套（实测 0–9 全对），直接复用 PanelReader 的字库；
 * 1.0.12o：右栏校准页填对的时间也会学进同一套字库（learnFromShot，手动样本 `_m`，不占自动名额）；
 * 读到「完成」→ ST_DONE（已完成 · 待收），跟「待机中 / 未使用」的空闲分开。
 */
class TenshuReader(private val ctx: Context) {

    data class Cell(
        val slot: Int,          // Tenshu 的槽号：0 内番；1–3 锻冶所一~三；5–6 修复工场一~二
        val state: Int,         // Tenshu.ST_RUN / ST_IDLE / ST_CHECK / ST_NONE
        val remainSec: Int = 0, // 仅 RUN：剩余秒数
        val text: String = ""   // RUN 时是「时:分:秒」；IDLE 时是认到的字样
    )

    private val panel = Panels.of(ctx)
    private val idleTpls: List<Pair<String, ByteArray>> = loadIdleTpls()

    // ── 可调参数（2026-12-23 用 7 张 2160×1080 原图实测定的；改前先看方案_1.0.12k） ──
    companion object {
        const val BASE_W = 2160
        const val BASE_H = 1080

        // ── 归一化（1.0.12m）：设计稿 2000×1125，参考系 2160×1080 ──
        const val DESIGN_W = 2000.0
        const val DESIGN_H = 1125.0
        const val REF_S = 0.96                      // = 1080/1125，参考系里设计像素→参考像素
        const val RUN_PAD = 4                       // 连块搜索：格位左右各放宽 4px
        val FIXED_DXS = intArrayOf(0, -1, 1, -2, 2) // 固定格回退的平移顺序

        // ── 实测锚点（1.0.12n，跟计时器同一套：公式只当先验，位置每帧实测） ──
        const val WHITE_INK = 190                   // 白线近白阈值（灰度）
        const val LINE_X0_REF = 1523.0              // 2160 参考系里白线左端 x（2160 原图实测）
        const val LINE_LEN_REF = 446.0              // 白线在参考系里的长度（2160 原图实测）
        const val LINE_GAP_D = 385.4167             // 两条白线间距（设计像素）= (806−436)/0.96
        const val RUN_LEN_FRAC = 0.70               // 长段门槛：白线长度的 70%
        const val PAIR_GAP_TOL = 6.0                // 两线间距容差（设计像素）
        const val PAIR_X_TOL = 4.0                  // 两线 x 端点差容差（设计像素）
        const val LINE_MERGE_Y = 3                  // 合并同一条线的相邻行半径

        // 数字：每个字格试这几个亮度阈值，取分数最高的一次（实测 36 个时间全对）
        val INK_THS = intArrayOf(130, 140, 150, 160)
        const val DIGIT_TH = 0.70        // 单字最低分（实测最低 0.774）
        // 1.0.12r：小字号夜色下「0」左半边被阈值削掉，只剩 4–7px 的右竖碎条，跟「1」像 0.705–0.748；
        // 真「1」≥0.78 → 只给「1」单独抬门槛，落在空带里（读不出宁可报要核对，不写错值）
        const val DIGIT_ONE_TH = 0.77
        const val DIGIT_MARGIN = 0.05    // 与第二名最小分差（实测最小 0.097）
        const val DIGIT_H_MIN = 14       // 数字块最小高（修复区字号小，约 21px）
        const val DIGIT_H_MAX = 44
        const val DIGIT_W_MIN = 3

        // 空闲字样：待机中 / 完成 / 未使用（模板 96×22）
        val IDLE_INK_THS = intArrayOf(130, 145, 160, 175)
        const val IDLE_TH = 0.70         // 实测空闲最低 0.788，非空闲最高约 0.37
        const val IDLE_H_MIN = 12
        const val IDLE_W_MIN = 8
        const val IDLE_W = 96
        const val IDLE_H = 22

        // 两条白分隔线的位置（2160×1080 实测 435–438 / 805–808）
        const val LINE1_Y = 436
        const val LINE2_Y = 806
        const val LINE_TOL = 4
        const val LINE_X0 = 1480
        const val LINE_X1 = 2060
        const val LINE_MIN_PX = 400

        // 有字但两边都没认出来 → 判「要核对」的最少亮像素
        const val INK_MIN = 40

        // 数字归一化画布（跟 PanelReader 的字库同规格）
        const val PW = 20
        const val PH = 22

        // 六个数字格位（x0,x1）—— 等宽渲染，2160×1080 实测
        val CELLS_NAIBAN = arrayOf(
            intArrayOf(1744, 1760), intArrayOf(1761, 1776),
            intArrayOf(1782, 1798), intArrayOf(1799, 1813),
            intArrayOf(1819, 1834), intArrayOf(1835, 1850)
        )
        val CELLS_TANJI = arrayOf(
            intArrayOf(1791, 1807), intArrayOf(1808, 1823),
            intArrayOf(1830, 1845), intArrayOf(1846, 1861),
            intArrayOf(1867, 1882), intArrayOf(1883, 1898)
        )
        val CELLS_FIX = arrayOf(
            intArrayOf(1728, 1743), intArrayOf(1744, 1759),
            intArrayOf(1765, 1781), intArrayOf(1782, 1797),
            intArrayOf(1802, 1818), intArrayOf(1819, 1834)
        )
    }

    private class Slot(
        val slot: Int,
        val name: String,
        val y0: Int, val y1: Int,            // 时间带（找数字）
        val cells: Array<IntArray>,
        val idleX0: Int, val idleY0: Int,    // 空闲字样查找区
        val idleX1: Int, val idleY1: Int
    )

    private val slots = arrayOf(
        Slot(0, "内番", 455, 518, CELLS_NAIBAN, 1660, 455, 1970, 520),
        Slot(1, "锻冶所一", 832, 880, CELLS_TANJI, 1675, 832, 1860, 880),
        Slot(2, "锻冶所二", 885, 933, CELLS_TANJI, 1675, 885, 1860, 933),
        Slot(3, "锻冶所三", 939, 987, CELLS_TANJI, 1675, 939, 1860, 987),
        Slot(5, "修复工场一", 105, 148, CELLS_FIX, 1712, 58, 1900, 100),
        Slot(6, "修复工场二", 198, 240, CELLS_FIX, 1712, 151, 1900, 196)
    )

    /**
     * 读一帧。任意分辨率：先归一化到 2160×1080 参考坐标，再两条白线校验。
     * 白线对不上 → null（这帧不写）。否则返回 6 个有效格各一条 Cell（顺序跟 slots 一致）。
     */
    fun read(bmp: Bitmap): List<Cell>? {
        val W = bmp.width
        val H = bmp.height
        if (W < 16 || H < 16) return null
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        val orig = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            // ⚠️ 12-23 实测：录屏帧的 alpha 不全是 255（136–255）。
            //   getPixels 给的是「未预乘」的颜色，直接算灰度会比真实屏幕亮 1.3–1.5 倍，
            //   乘回 alpha/255 还原成真实屏幕亮度，跟离线原图/截图对上。
            val a = (c ushr 24) and 0xFF
            val lum = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 +
                (c and 0xFF) * 114) / 1000
            orig[i] = (lum * a / 255).toByte()
        }
        // 1.0.12n：s 只当先验；右栏位置每帧实测（两条白线配对）
        val s = min(W / DESIGN_W, H / DESIGN_H)
        if (s <= 0.0) return null
        val anchor = findAnchors(orig, W, H, s) ?: return null
        val g = toRef(orig, W, H, anchor.first, anchor.second, s)
        if (!anchorsOk(g)) return null
        val out = ArrayList<Cell>(slots.size)
        for (s2 in slots) out.add(readSlot(g, s2))
        return out
    }

    /**
     * 全幅实测两条白分隔线（1.0.12n）：
     * 先验 s 给出白线长度/间距的预期；每帧逐行找近白长段（≥70% 白线长），
     * 再配对：两条线的 x 端点一致、间距 = 385.4×s（±6 设计像素）。
     * 多组配对时取离先验位置最近的一对。返回 (实测第一条线的 y 均值, 实测白线左端 x)；找不到 → null。
     */
    private fun findAnchors(orig: ByteArray, W: Int, H: Int, s: Double): Pair<Double, Double>? {
        val minLen = max(16, (LINE_LEN_REF * RUN_LEN_FRAC * s).toInt())
        val yl = ArrayList<Int>()
        val x0l = ArrayList<Int>()
        val x1l = ArrayList<Int>()
        for (y in 0 until H) {
            val row = y * W
            var x = 0
            while (x < W) {
                if ((orig[row + x].toInt() and 0xFF) > WHITE_INK) {
                    val st = x
                    while (x + 1 < W && (orig[row + x + 1].toInt() and 0xFF) > WHITE_INK) x++
                    if (x - st + 1 >= minLen) {
                        yl.add(y); x0l.add(st); x1l.add(x)
                    }
                }
                x++
            }
        }
        if (yl.isEmpty()) return null
        val gap = LINE_GAP_D * s
        val gapTol = PAIR_GAP_TOL * s
        val xTol = max(2.0, PAIR_X_TOL * s)
        val y1p = (LINE1_Y / REF_S) * s + (H - DESIGN_H * s) / 2.0
        var bi = -1
        var bj = -1
        var bestD = Double.MAX_VALUE
        for (i in yl.indices) {
            for (j in i + 1 until yl.size) {
                val dy = yl[j] - yl[i]
                if (dy < gap - gapTol) continue
                if (dy > gap + gapTol) break
                if (abs((x0l[i] - x0l[j]).toDouble()) > xTol) continue
                if (abs((x1l[i] - x1l[j]).toDouble()) > xTol) continue
                val d = abs(yl[i] - y1p)
                if (d < bestD) { bestD = d; bi = i; bj = j }
            }
        }
        if (bi < 0) return null
        // 同一条线占 2–4 行：相邻、x 端点相近的候选并进同一组，取 y 均值、x 并集
        fun group(idx: Int): DoubleArray {
            var sy = 0.0
            var n = 0
            var gx0 = Int.MAX_VALUE
            var gx1 = -1
            for (k in yl.indices) {
                if (abs(yl[k] - yl[idx]) <= LINE_MERGE_Y &&
                    abs((x0l[k] - x0l[idx]).toDouble()) <= xTol &&
                    abs((x1l[k] - x1l[idx]).toDouble()) <= xTol) {
                    sy += yl[k]; n++
                    if (x0l[k] < gx0) gx0 = x0l[k]
                    if (x1l[k] > gx1) gx1 = x1l[k]
                }
            }
            return doubleArrayOf(sy / n, gx0.toDouble(), gx1.toDouble())
        }
        val g1 = group(bi)
        val g2 = group(bj)
        // 二次校验：两组的实际间距、x 端点仍然对得上（防把两条不相干的线拼一起）
        if (abs(g2[1] - g1[1]) > xTol || abs(g2[2] - g1[2]) > xTol ||
            abs(g2[0] - g1[0] - gap) > gapTol) return null
        return g1[0] to g1[1]
    }

    /**
     * 任意尺寸帧 → 2160×1080 参考坐标（双线性采样）。
     * 1.0.12n：用每帧实测到的白线位置当锚点，s 换算：
     *   参考系白线左端（1523）↔ 实测 xls；参考系第一条白线（y 436）↔ 实测 y1s。
     * 也就是画面怎么挪、怎么缩，采样都贴着那两条白线走 —— 不再有离线拟合的偏移常数。
     */
    private fun toRef(orig: ByteArray, W: Int, H: Int, y1s: Double, xls: Double, s: Double): ByteArray {
        val xs0 = IntArray(BASE_W)
        val xs1 = IntArray(BASE_W)
        val fxs = FloatArray(BASE_W)
        for (xr in 0 until BASE_W) {
            val sx = xls + (xr - LINE_X0_REF) * s / REF_S
            val x0 = floor(sx).toInt().coerceIn(0, W - 2)
            xs0[xr] = x0
            xs1[xr] = x0 + 1
            fxs[xr] = (sx - x0).toFloat()
        }
        val out = ByteArray(BASE_W * BASE_H)
        for (yr in 0 until BASE_H) {
            val sy = y1s + (yr - LINE1_Y) * s / REF_S
            val y0 = floor(sy).toInt().coerceIn(0, H - 2)
            val y1 = y0 + 1
            val fy = (sy - y0).toFloat()
            val fy1 = 1f - fy
            val r0 = y0 * W
            val r1 = y1 * W
            val o = yr * BASE_W
            for (xr in 0 until BASE_W) {
                val x0 = xs0[xr]
                val x1 = xs1[xr]
                val fx = fxs[xr]
                val fx1 = 1f - fx
                val a = orig[r0 + x0].toInt() and 0xFF
                val b = orig[r0 + x1].toInt() and 0xFF
                val c = orig[r1 + x0].toInt() and 0xFF
                val d = orig[r1 + x1].toInt() and 0xFF
                val v = (a * fx1 + b * fx) * fy1 + (c * fx1 + d * fx) * fy
                out[o + xr] = (if (v < 0f) 0 else if (v > 255f) 255 else v.toInt()).toByte()
            }
        }
        return out
    }

    /** 两条白分隔线：各自在预期 y ±4px 内，横向（x 1480–2060）有 >400 个近白像素（灰度口径 >190） */
    private fun anchorsOk(g: ByteArray): Boolean {
        fun hasLine(yCenter: Int): Boolean {
            for (y in (yCenter - LINE_TOL)..(yCenter + LINE_TOL + 2)) {
                var n = 0
                val row = y * BASE_W
                for (x in LINE_X0..LINE_X1) {
                    if ((g[row + x].toInt() and 0xFF) > 190) n++
                }
                if (n > LINE_MIN_PX) return true
            }
            return false
        }
        return hasLine(LINE1_Y) && hasLine(LINE2_Y)
    }

    private fun readSlot(g: ByteArray, s: Slot): Cell {
        val t = readTime(g, s)
        if (t != null) return Cell(s.slot, Tenshu.ST_RUN, t.second, t.first)

        val idle = readIdle(g, s)
        if (idle != null) {
            // 1.0.12o：锻刀不会自动结束，完成后一直停在「完成」等你去收 → 单独一个状态
            return if (idle == "完成") Cell(s.slot, Tenshu.ST_DONE, 0, idle)
            else Cell(s.slot, Tenshu.ST_IDLE, 0, idle)
        }

        var ink = inkCount(g, s.y0, s.y1, 1675, 1970)
        if (s.slot >= Tenshu.SHUUFU_FIRST) ink += inkCount(g, s.idleY0, s.idleY1, s.idleX0, s.idleX1)
        val st = if (ink >= INK_MIN) Tenshu.ST_CHECK else Tenshu.ST_NONE
        return Cell(s.slot, st)
    }

    private fun inkCount(g: ByteArray, y0: Int, y1: Int, x0: Int, x1: Int): Int {
        var n = 0
        for (y in y0..y1) {
            val row = y * BASE_W
            for (x in x0..x1) if ((g[row + x].toInt() and 0xFF) > 150) n++
        }
        return n
    }

    /**
     * 1.0.12o：天守阁校准页带图填对答案 → 把这一格 6 个数字学进字库（跟远征同一套 digit_rows）。
     * clock 是「答案」的 6 位数字（读出来的或玩家拨对了的）；只认玩家填的答案，不要求识别成什么。
     * 返回存成的样本路径（如 digit_rows/7_..._m.png）；图/格对不上或没存成 → 空列表。
     */
    fun learnFromShot(bmp: Bitmap, slot: Int, clock: String): List<String> {
        val out = ArrayList<String>()
        if (clock.length != 6 || clock.any { it !in '0'..'9' }) return out
        val W = bmp.width
        val H = bmp.height
        if (W < 16 || H < 16) return out
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        val orig = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val a = (c ushr 24) and 0xFF
            val lum = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 +
                (c and 0xFF) * 114) / 1000
            orig[i] = (lum * a / 255).toByte()
        }
        val s = min(W / DESIGN_W, H / DESIGN_H)
        if (s <= 0.0) return out
        val anchor = findAnchors(orig, W, H, s) ?: return out
        val g = toRef(orig, W, H, anchor.first, anchor.second, s)
        if (!anchorsOk(g)) return out
        val sl = slots.firstOrNull { it.slot == slot } ?: return out
        for (k in 0 until 6) {
            val q = canvasFor(g, sl, k) ?: continue
            val nm = panel.saveDigitTpl(clock[k], q, auto = false)
            if (nm != null) out.add("digit_rows/$nm")
        }
        return out
    }

    /** 一格数字格的最佳画布（同 readTime 的取法：连块优先，回退固定格 ±2）；没字 → null */
    private fun canvasFor(g: ByteArray, s: Slot, k: Int): ByteArray? {
        val cx0 = s.cells[k][0]
        val cx1 = s.cells[k][1]
        var bestQ: ByteArray? = null
        var bestScore = -1.0
        for (th in INK_THS) {
            val q = runCanvas(g, s.y0, s.y1, cx0, cx1, th) ?: continue
            val d = panel.classifyDigit(q, DIGIT_TH, DIGIT_MARGIN)
            val sc = if (d.ch != '?') d.score else 0.0
            if (bestQ == null || sc > bestScore) { bestQ = q; bestScore = sc }
        }
        if (bestQ != null) return bestQ
        for (dx in FIXED_DXS) {
            for (th in INK_THS) {
                val q = cellCanvas(g, s.y0, s.y1, cx0 + dx, cx1 + dx, th) ?: continue
                val d = panel.classifyDigit(q, DIGIT_TH, DIGIT_MARGIN)
                val sc = if (d.ch != '?') d.score else 0.0
                if (bestQ == null || sc > bestScore) { bestQ = q; bestScore = sc }
            }
        }
        return bestQ
    }

    /** 1.0.12r：分类收口 —— 「1」要过单独门槛（DIGIT_ONE_TH），不过就当没认出来 */
    private fun cls(q: ByteArray): PanelReader.DigitScore {
        val d = panel.classifyDigit(q, DIGIT_TH, DIGIT_MARGIN)
        if (d.ch == '1' && d.score < DIGIT_ONE_TH) return d.copy(ch = '?')
        return d
    }

    /** 读「时:分:秒」：每格先连块优先，认不出回退固定格位 ±2px；6 格全认到且合法才返回 */
    private fun readTime(g: ByteArray, s: Slot): Pair<String, Int>? {
        val sb = StringBuilder()
        for (k in 0 until 6) {
            val cx0 = s.cells[k][0]
            val cx1 = s.cells[k][1]
            var bestCh = '?'
            var bestScore = -1.0
            for (th in INK_THS) {
                val q = runCanvas(g, s.y0, s.y1, cx0, cx1, th) ?: continue
                val d = cls(q)
                if (d.ch != '?' && d.score > bestScore) {
                    bestCh = d.ch
                    bestScore = d.score
                }
            }
            // 1.0.12s：连块对带孔的「0」只会切半边（按列墨迹，左右两竖是两段，只取离中心最近的一段），
            // 半边 0 有时过得了「1」的门槛 → 当成认出来了，就不再回退固定格位。
            // 认到「1」一律用固定格位复核一遍：那边整格切（两竖都在），是 0 就认得出 0；
            // 固定格位也认 1 / 认不出 → 保留连块给的 1。
            if (bestCh == '1') {
                var fixCh = '?'
                var fixScore = -1.0
                for (th in INK_THS) {
                    for (dx in FIXED_DXS) {
                        val q = cellCanvas(g, s.y0, s.y1, cx0 + dx, cx1 + dx, th) ?: continue
                        val d = cls(q)
                        if (d.ch != '?' && d.score > fixScore) {
                            fixCh = d.ch
                            fixScore = d.score
                        }
                    }
                }
                if (fixCh != '?' && fixCh != '1') {
                    bestCh = fixCh
                    bestScore = fixScore
                }
            }
            if (bestCh == '?') {
                for (th in INK_THS) {
                    for (dx in FIXED_DXS) {
                        val q = cellCanvas(g, s.y0, s.y1, cx0 + dx, cx1 + dx, th) ?: continue
                        val d = cls(q)
                        if (d.ch != '?' && d.score > bestScore) {
                            bestCh = d.ch
                            bestScore = d.score
                        }
                    }
                }
            }
            if (bestCh == '?') return null
            sb.append(bestCh)
        }
        val hh = (sb[0] - '0') * 10 + (sb[1] - '0')
        val mm = (sb[2] - '0') * 10 + (sb[3] - '0')
        val ss = (sb[4] - '0') * 10 + (sb[5] - '0')
        if (mm > 59 || ss > 59) return null
        return sb.toString() to (hh * 3600 + mm * 60 + ss)
    }

    /**
     * 1.0.12m 连块优先：格位左右 ±4px、带高范围内按「列墨迹」找连续段，
     * 取离格心最近的一段，只把这段里的墨迹缩到 20×22（分辨率不同后格位会偏一两像素，这样不被邻字吃掉）
     */
    private fun runCanvas(g: ByteArray, y0: Int, y1: Int, cx0: Int, cx1: Int, th: Int): ByteArray? {
        val wx0 = max(0, cx0 - RUN_PAD)
        val wx1 = min(BASE_W - 1, cx1 + RUN_PAD)
        val w = wx1 - wx0 + 1
        val colInk = BooleanArray(w)
        for (x in wx0..wx1) {
            for (y in y0..y1) {
                if ((g[y * BASE_W + x].toInt() and 0xFF) > th) {
                    colInk[x - wx0] = true
                    break
                }
            }
        }
        val center = (cx0 + cx1) / 2.0
        var bestR0 = -1
        var bestR1 = -1
        var bestD = Double.MAX_VALUE
        var i = 0
        while (i < w) {
            if (!colInk[i]) { i++; continue }
            var j = i
            while (j + 1 < w && colInk[j + 1]) j++
            val r0 = wx0 + i
            val r1 = wx0 + j
            val dd = abs((r0 + r1) / 2.0 - center)
            if (dd < bestD) { bestD = dd; bestR0 = r0; bestR1 = r1 }
            i = j + 1
        }
        if (bestR0 < 0) return null
        var by0 = y1 + 1
        var by1 = y0 - 1
        for (y in y0..y1) {
            val row = y * BASE_W
            for (x in bestR0..bestR1) {
                if ((g[row + x].toInt() and 0xFF) > th) {
                    if (y < by0) by0 = y
                    if (y > by1) by1 = y
                }
            }
        }
        if (by1 < by0) return null
        val cw = bestR1 - bestR0 + 1
        val chh = by1 - by0 + 1
        if (cw < DIGIT_W_MIN || chh < DIGIT_H_MIN || chh > DIGIT_H_MAX) return null
        return resampleCanvas(g, bestR0, by0, cw, chh, th)
    }

    /** 一格（固定数字格位）里的数字 → 20×22 二值画布；格内没够大的字 → null */
    private fun cellCanvas(g: ByteArray, y0: Int, y1: Int, cx0: Int, cx1: Int, th: Int): ByteArray? {
        var bx0 = cx1 + 1
        var bx1 = cx0 - 1
        var by0 = y1 + 1
        var by1 = y0 - 1
        for (y in y0..y1) {
            val row = y * BASE_W
            for (x in cx0..cx1) {
                if ((g[row + x].toInt() and 0xFF) > th) {
                    if (x < bx0) bx0 = x
                    if (x > bx1) bx1 = x
                    if (y < by0) by0 = y
                    if (y > by1) by1 = y
                }
            }
        }
        if (bx1 < bx0) return null
        val cw = bx1 - bx0 + 1
        val chh = by1 - by0 + 1
        if (cw < DIGIT_W_MIN || chh < DIGIT_H_MIN || chh > DIGIT_H_MAX) return null
        return resampleCanvas(g, bx0, by0, cw, chh, th)
    }

    /** src 区域（bx0,by0 起 cw×chh）里 > th 的墨迹 → 高 22 等比、水平居中放进 20×22 二值画布 */
    private fun resampleCanvas(g: ByteArray, bx0: Int, by0: Int, cw: Int, chh: Int, th: Int): ByteArray {
        val nw = max(1, (cw.toFloat() * PH / chh).roundToInt()).coerceAtMost(PW)
        val buf = ByteArray(PW * PH)
        val xoff = (PW - nw) / 2
        for (y in 0 until PH) {
            val sy0 = by0 + y * chh / PH
            val sy1 = max(sy0 + 1, by0 + (y + 1) * chh / PH)
            for (x in 0 until nw) {
                val sx0 = bx0 + x * cw / nw
                val sx1 = max(sx0 + 1, bx0 + (x + 1) * cw / nw)
                var sum = 0
                var cnt = 0
                for (yy in sy0 until sy1) for (xx in sx0 until sx1) {
                    if ((g[yy * BASE_W + xx].toInt() and 0xFF) > th) sum += 255
                    cnt++
                }
                if (cnt > 0) buf[y * PW + x + xoff] = (sum / cnt).toByte()
            }
        }
        return buf
    }

    /** 在空闲查找区里认「待机中 / 完成 / 未使用」；认到返回中文词，没认到 null */
    private fun readIdle(g: ByteArray, s: Slot): String? {
        if (idleTpls.isEmpty()) return null
        var bestName = ""
        var bestScore = -1.0
        for (th in IDLE_INK_THS) {
            val q = wordCanvas(g, s.idleX0, s.idleY0, s.idleX1, s.idleY1, th) ?: continue
            for ((name, t) in idleTpls) {
                val sc = bestShiftNcc(q, t)
                if (sc > bestScore) {
                    bestScore = sc
                    bestName = name
                }
            }
        }
        return if (bestScore >= IDLE_TH) bestName else null
    }

    /** 区域里的整词 → 高 22 等比、居中放进 96×22 画布（跟空闲模板同规格） */
    private fun wordCanvas(g: ByteArray, x0: Int, y0: Int, x1: Int, y1: Int, th: Int): ByteArray? {
        var bx0 = x1 + 1
        var bx1 = x0 - 1
        var by0 = y1 + 1
        var by1 = y0 - 1
        for (y in y0..y1) {
            val row = y * BASE_W
            for (x in x0..x1) {
                if ((g[row + x].toInt() and 0xFF) > th) {
                    if (x < bx0) bx0 = x
                    if (x > bx1) bx1 = x
                    if (y < by0) by0 = y
                    if (y > by1) by1 = y
                }
            }
        }
        if (bx1 < bx0) return null
        val cw = bx1 - bx0 + 1
        val chh = by1 - by0 + 1
        if (chh < IDLE_H_MIN || cw < IDLE_W_MIN) return null
        val nw = max(4, (cw.toFloat() * IDLE_H / chh).roundToInt()).coerceAtMost(IDLE_W)
        val buf = ByteArray(IDLE_W * IDLE_H)
        val xoff = (IDLE_W - nw) / 2
        for (y in 0 until IDLE_H) {
            val sy0 = by0 + y * chh / IDLE_H
            val sy1 = max(sy0 + 1, by0 + (y + 1) * chh / IDLE_H)
            for (x in 0 until nw) {
                val sx0 = bx0 + x * cw / nw
                val sx1 = max(sx0 + 1, bx0 + (x + 1) * cw / nw)
                var sum = 0
                var cnt = 0
                for (yy in sy0 until sy1) for (xx in sx0 until sx1) {
                    if ((g[yy * BASE_W + xx].toInt() and 0xFF) > th) sum += 255
                    cnt++
                }
                if (cnt > 0) buf[y * IDLE_W + x + xoff] = (sum / cnt).toByte()
            }
        }
        return buf
    }

    /** 模板位移对齐（dy ±1、dx ±2）里取最高 ncc —— 抗一两像素抖动 */
    private fun bestShiftNcc(q: ByteArray, t: ByteArray): Double {
        var best = -1.0
        val tmp = ByteArray(q.size)
        for (dy in -1..1) for (dx in -2..2) {
            java.util.Arrays.fill(tmp, 0)
            for (y in 0 until IDLE_H) {
                val ty = y - dy
                if (ty !in 0 until IDLE_H) continue
                for (x in 0 until IDLE_W) {
                    val tx = x - dx
                    if (tx !in 0 until IDLE_W) continue
                    tmp[y * IDLE_W + x] = t[ty * IDLE_W + tx]
                }
            }
            val sc = panel.ncc(q, tmp)
            if (sc > best) best = sc
        }
        return best
    }

    private fun loadIdleTpls(): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        val names = runCatching { ctx.assets.list("recog/tenshu_idle") }.getOrNull() ?: emptyArray()
        for (n in names) {
            if (!n.endsWith(".png")) continue
            runCatching {
                val ins = ctx.assets.open("recog/tenshu_idle/$n")
                val b = BitmapFactory.decodeStream(ins)
                ins.close()
                if (b == null || b.width != IDLE_W || b.height != IDLE_H) return@runCatching
                val px = IntArray(IDLE_W * IDLE_H)
                b.getPixels(px, 0, IDLE_W, 0, 0, IDLE_W, IDLE_H)
                val v = ByteArray(px.size)
                for (i in px.indices) {
                    val c = px[i]
                    v[i] = (((((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 +
                        (c and 0xFF) * 114) / 1000)).toByte()
                }
                val label = when (n) {
                    "daiji.png" -> "待机中"
                    "kanryou.png" -> "完成"
                    "mishiyou.png" -> "未使用"
                    // 1.0.14f（12-27 2160×1080 白天现场）：内番完成后显示的是「内番完成」四字，
                    //   跟锻冶所的「完成」二字不是同一串图 → 旧模板 ncc 只有 0.158 → 卡「要核对」。
                    //   单独一张模板，也归到「完成」→ ST_DONE（已完成 · 待收）。
                    "naiban_kanryou.png" -> "完成"
                    else -> n.removeSuffix(".png")
                }
                out.add(label to v)
            }.onFailure { YzLog.w("YZ", "TSH idle tpl fail $n ${it.message}") }
        }
        return out
    }
}
