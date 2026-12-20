package com.xiaozhou.yuanzheng

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 手机内识别器（Kotlin 版）。
 *
 * 算法与 11_识别\recognize.py 一一对应，模板直接取自 assets/recog/：
 *   pages/  10 个页面的标志小图（坐标固定在 2160×1080 的截图里）
 *   digits/ 0-9 的字形（缺 7，见 README）
 *
 * 不用 OpenCV：全部手写，APK 只多几百 KB。
 */
class Recognizer(private val ctx: Context) {

    data class Card(val no: Int, val marching: Boolean, val text: String?, val conf: Double)
    data class Result(
        val page: String,
        val score: Double,
        val region: String?,
        val cards: List<Card>,
        val ms: Long,
    )

    companion object {
        /** 模板基准分辨率。手机上取到的帧不是这个尺寸就不认 —— 见 README 风险 2 */
        const val W = 2160
        const val H = 1080

        val CAP_X = intArrayOf(248, 700, 1158, 1616)
        const val CARD_W = 444
        val ROW1 = intArrayOf(492, 575)   // 空闲卡：远征时间
        val ROW2 = intArrayOf(578, 662)   // 远征中：剩余

        private const val PAGE_TH = 0.90
        private const val UNIT_W = 23       // 单个数字宽（1 只有 9px）
        private const val MIN_DH = 32       // 数字高下限
        private const val MAX_DH = 39       // 数字高上限（中文标签 41、冒号 25 排除）

        private val PAGE_ORDER = arrayOf(
            "result", "march", "comeback", "confirm",
            "team_select", "catalog", "home_menu", "expedition", "home", "login"
        )

        private val PAGE_POS = mapOf(
            "expedition" to intArrayOf(840, 95),
            "team_select" to intArrayOf(1020, 25),
            "result" to intArrayOf(860, 40),
            "march" to intArrayOf(720, 430),
            "home" to intArrayOf(1950, 820),
            "comeback" to intArrayOf(900, 450),
            "login" to intArrayOf(800, 690),
            "confirm" to intArrayOf(950, 110),
            "catalog" to intArrayOf(995, 45),
            "home_menu" to intArrayOf(1655, 630),
        )

        val REGION_NAMES = arrayOf("维新的记忆", "江户的记忆", "织丰的记忆", "战国的记忆", "武家的记忆")
        private val REGION_BOX = arrayOf(
            intArrayOf(470, 770), intArrayOf(770, 1050), intArrayOf(1050, 1330),
            intArrayOf(1330, 1610), intArrayOf(1610, 1960)
        )
        private val THUMB_Y = intArrayOf(195, 395)

        /** 20 张图的固定远征时间（秒）。名字靠位置定，时间只做复核 */
        private val DURATIONS = arrayOf(
            intArrayOf(600, 1800, 1200, 3600),
            intArrayOf(5400, 10800, 7200, 9000),
            intArrayOf(14400, 10800, 36000, 28800),
            intArrayOf(7200, 18000, 43200, 21600),
            intArrayOf(43200, 64800, 54000, 86400),
        )
    }

    // ── 模板 ────────────────────────────────────────────
    private class Gray(val w: Int, val h: Int, val d: ByteArray)

    private val pages = HashMap<String, Gray>()
    private val digits = HashMap<Char, ByteArray>()

    // 复用缓冲，避免每帧分配 2MB
    private val frameBuf = ByteArray(W * H)
    private val pxBuf = IntArray(W * H)

    init {
        PAGE_ORDER.forEach { n ->
            runCatching {
                ctx.assets.open("recog/pages/$n.png").use { ins ->
                    val b = BitmapFactory.decodeStream(ins) ?: return@runCatching
                    pages[n] = toGray(b)
                    b.recycle()
                }
            }
        }
        for (c in "0123456789") {
            runCatching {
                ctx.assets.open("recog/digits/$c.png").use { ins ->
                    val b = BitmapFactory.decodeStream(ins) ?: return@runCatching
                    val px = IntArray(b.width * b.height)
                    b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                    val out = ByteArray(px.size)
                    for (i in px.indices) out[i] = (px[i] and 0xFF).toByte()  // 单通道图取 R
                    digits[c] = out
                    b.recycle()
                }
            }
        }
    }

    val loadedPages: Int get() = pages.size
    val loadedDigits: Int get() = digits.size

    // ── 主入口 ──────────────────────────────────────────
    fun recognize(bmp: Bitmap): Result {
        val t0 = System.currentTimeMillis()
        if (bmp.width != W || bmp.height != H) {
            return Result("size_${bmp.width}x${bmp.height}", 0.0, null, emptyList(),
                System.currentTimeMillis() - t0)
        }
        grayOf(bmp)   // 填进 frameBuf
        val (page, score) = detectPage()
        var region: String? = null
        var cards = emptyList<Card>()
        if (page == "expedition") {
            val idx = detectRegion()
            region = REGION_NAMES[idx]
            cards = readCards(idx)
        }
        return Result(page, score, region, cards, System.currentTimeMillis() - t0)
    }

    // ── 页面判定 ────────────────────────────────────────
    private fun detectPage(): Pair<String, Double> {
        val scores = HashMap<String, Double>()
        pages.forEach { (n, t) ->
            val pos = PAGE_POS[n] ?: return@forEach
            scores[n] = nccAt(pos[0], pos[1], t)
        }
        PAGE_ORDER.forEach { n ->
            val s = scores[n]
            if (s != null && s >= PAGE_TH) return n to s
        }
        val best = scores.maxByOrNull { it.value }
        return if (best == null) "unknown" to 0.0 else "unknown(${best.key})" to best.value
    }

    /** 在 (x,y) 处抠一块与模板同尺寸，算归一化相关 */
    private fun nccAt(x: Int, y: Int, t: Gray): Double {
        val tw = t.w
        val th = t.h
        if (x < 0 || y < 0 || x + tw > W || y + th > H) return 0.0

        var sa = 0.0
        var sb = 0.0
        val n = (tw * th).toDouble()
        for (yy in 0 until th) {
            var fi = (y + yy) * W + x
            var ti = yy * tw
            for (xx in 0 until tw) {
                sa += frameBuf[fi].toInt() and 0xFF
                sb += t.d[ti].toInt() and 0xFF
                fi++; ti++
            }
        }
        val ma = sa / n
        val mb = sb / n

        var num = 0.0
        var da = 0.0
        var db = 0.0
        for (yy in 0 until th) {
            var fi = (y + yy) * W + x
            var ti = yy * tw
            for (xx in 0 until tw) {
                val va = (frameBuf[fi].toInt() and 0xFF) - ma
                val vb = (t.d[ti].toInt() and 0xFF) - mb
                num += va * vb
                da += va * va
                db += vb * vb
                fi++; ti++
            }
        }
        val den = sqrt(da * db)
        return if (den < 1e-6) 0.0 else num / den
    }

    // ── 大区域（外圈 10px 亮绿占比最高者）─────────────
    private fun detectRegion(): Int {
        var bestIdx = 0
        var bestRatio = -1.0
        for (i in REGION_BOX.indices) {
            val ratio = colorRingGreenRatio(
                REGION_BOX[i][0], REGION_BOX[i][1], THUMB_Y[0], THUMB_Y[1]
            )
            if (ratio > bestRatio) {
                bestRatio = ratio
                bestIdx = i
            }
        }
        return bestIdx
    }

    private var lastArgb: IntArray = IntArray(W * H)

    private fun colorRingGreenRatio(x0: Int, x1: Int, y0: Int, y1: Int): Double {
        var hit = 0
        var total = 0
        for (yy in y0 until y1) {
            for (xx in x0 until x1) {
                val edge = yy - y0 < 10 || y1 - 1 - yy < 10 || xx - x0 < 10 || x1 - 1 - xx < 10
                if (!edge) continue
                total++
                val c = lastArgb[yy * W + xx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (g > 100 && g - r > 30 && g - b > 20) hit++
            }
        }
        return if (total == 0) 0.0 else hit.toDouble() / total
    }

    // ── 四张卡片 ────────────────────────────────────────
    private fun readCards(regionIdx: Int): List<Card> {
        val out = ArrayList<Card>(4)
        for (i in CAP_X.indices) {
            val cx = CAP_X[i]
            val marching = isMarching(cx)
            val rows = if (marching) ROW2 else ROW1
            val text = readRow(cx, rows[0], rows[1])
            val dur = DURATIONS.getOrNull(regionIdx)?.getOrNull(i)
            val conf = 0.0
            out.add(Card(i + 1, marching, text, conf))
        }
        return out
    }

    /** 卡片第一行左侧有没有红底标签 */
    private fun isMarching(cx: Int): Boolean {
        var red = 0
        for (yy in ROW1[0] until ROW1[1]) {
            var idx = yy * W + cx
            for (xx in 0 until 150) {
                val c = lastArgb[idx + xx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 120 && r - g > 50 && r - b > 50) red++
            }
        }
        return red > 1200
    }

    /** 读一行 8 字符（hh:mm:ss）里的 6 个数字 */
    private fun readRow(cx: Int, y0: Int, y1: Int): String? {
        val h = y1 - y0
        val w = CARD_W
        // 1) 抠 ROI 并灰度
        val roi = ByteArray(w * h)
        for (yy in 0 until h) {
            var fi = (y0 + yy) * W + cx
            var oi = yy * w
            for (xx in 0 until w) {
                roi[oi] = frameBuf[fi]
                fi++; oi++
            }
        }
        // 2) Otsu 二值化：暗变前景（与 cv2 THRESH_BINARY_INV 一致）
        val hist = IntArray(256)
        for (v in roi) hist[v.toInt() and 0xFF]++
        val th = otsu(hist, roi.size)
        val fg = BooleanArray(w * h)
        for (i in roi.indices) fg[i] = (roi[i].toInt() and 0xFF) < th

        // 3) 垂直投影找列段
        val segs = ArrayList<IntArray>()
        var start = -1
        for (x in 0 until w) {
            var on = false
            for (y in 0 until h) {
                if (fg[y * w + x]) { on = true; break }
            }
            if (on && start < 0) start = x
            else if (!on && start >= 0) { segs.add(intArrayOf(start, x)); start = -1 }
        }
        if (start >= 0) segs.add(intArrayOf(start, w))

        // 4) 只留数字高度（32-39），再按宽 23 拆
        val blocks = ArrayList<IntArray>()   // x0, x1, y0, y1
        for (s in segs) {
            val x0 = s[0]
            val x1 = s[1]
            var ymin = h
            var ymax = -1
            for (y in 0 until h) {
                var idx = y * w + x0
                for (x in x0 until x1) {
                    if (fg[idx + (x - x0)]) { if (y < ymin) ymin = y; if (y > ymax) ymax = y; break }
                }
            }
            if (ymax < 0) continue
            val hh = ymax - ymin + 1
            if (hh < MIN_DH || hh > MAX_DH) continue
            val bw = x1 - x0
            val n = max(1, (bw.toDouble() / UNIT_W).roundToInt())
            for (k in 0 until n) {
                blocks.add(intArrayOf(x0 + bw * k / n, x0 + bw * (k + 1) / n, ymin, ymax))
            }
        }
        if (blocks.size != 6) return null

        // 5) 缩到 32×32 比对
        val sb = StringBuilder()
        for (bl in blocks) {
            val patch = resize32(fg, w, bl[0], bl[1], bl[2], bl[3])
            var best = '?'
            var bestD = Double.MAX_VALUE
            digits.forEach { (d, t) ->
                var s = 0
                for (i in 0 until 1024) {
                    val a = if (patch[i]) 255 else 0
                    s += abs(a - (t[i].toInt() and 0xFF))
                }
                val dist = s / 1024.0
                if (dist < bestD) { bestD = dist; best = d }
            }
            sb.append(best)
        }
        return "${sb[0]}${sb[1]}:${sb[2]}${sb[3]}:${sb[4]}${sb[5]}"
    }

    private fun resize32(fg: BooleanArray, w: Int, x0: Int, x1: Int, y0: Int, y1: Int): BooleanArray {
        val sw = max(1, x1 - x0)
        val sh = max(1, y1 - y0)
        val out = BooleanArray(32 * 32)
        for (ty in 0 until 32) {
            val sy0 = y0 + ty * sh / 32
            val sy1 = max(sy0 + 1, y0 + (ty + 1) * sh / 32)
            for (tx in 0 until 32) {
                val sx0 = x0 + tx * sw / 32
                val sx1 = max(sx0 + 1, x0 + (tx + 1) * sw / 32)
                var on = 0
                var all = 0
                for (yy in sy0 until min(sy1, y0 + sh)) {
                    for (xx in sx0 until min(sx1, x0 + sw)) {
                        all++
                        if (fg[yy * w + xx]) on++
                    }
                }
                out[ty * 32 + tx] = all > 0 && on * 2 >= all
            }
        }
        return out
    }

    private fun otsu(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0 until 256) sum += i.toDouble() * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = 0.0
        var th = 0
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val v = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (v > maxVar) { maxVar = v; th = t }
        }
        return th
    }

    // ── 工具 ────────────────────────────────────────────
    private fun grayOf(b: Bitmap): ByteArray {
        b.getPixels(pxBuf, 0, W, 0, 0, W, H)
        lastArgb = pxBuf
        for (i in 0 until W * H) {
            val c = pxBuf[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val bl = c and 0xFF
            frameBuf[i] = ((r * 299 + g * 587 + bl * 114) / 1000).toByte()
        }
        return frameBuf
    }

    private fun toGray(b: Bitmap): Gray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val out = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val bl = c and 0xFF
            out[i] = ((r * 299 + g * 587 + bl * 114) / 1000).toByte()
        }
        return Gray(b.width, b.height, out)
    }
}
