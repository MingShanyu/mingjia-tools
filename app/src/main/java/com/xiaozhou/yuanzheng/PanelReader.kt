package com.xiaozhou.yuanzheng

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 读主页「状况」面板左侧那五条队伍。
 *
 * 只认一张图：
 *   第一部队 [远征中(00:08:16)]
 *   第二部队 [待机中]
 *   ……
 *
 * 为什么改成只认这一张：远征页要一页页翻（5 个区域 × 4 张卡），
 * 这面板一屏就能看全五条队。位置固定、字号固定，够用。
 *
 * 坐标全部按 2160×1080 量出来（他那台 MIX 2S），别的尺寸按比例缩放。
 *
 * ── 2026-12-09 下午：时间读数整个换掉 ──────────────────────────
 * 老办法是「连通域 + 宽了就劈一半」。12-09 真机翻车了两处：
 *   2队 00:53:00 读成 00:53:10（错数字，还过了门槛，不吐 ?）
 *   3队 4队 整行吐 ?
 * 根因是这游戏的数字是**贴着排的**（0 和 2 之间 0.3 像素间隙，连通域直接连成一块），
 * 劈一半时劈点落在字的中间，切出半张图。
 *
 * 现在改成固定格位：时间串是等宽渲染，7 行样本量出来格位一模一样，字永远落在自己格里。
 *   0 0 : 5 3 : 0 0
 *   6 21  36  43  58  73  80  95  110     （相对 TIME_X0=356 的偏移）
 * 再过一道「分数 + 分差」双门槛，不够就吐 ?，宁可不写，不写错。
 */
class PanelReader(private val ctx: Context) {
    /** 2026-12-30：最近一帧「面板为什么没认出来」的实报原因，给设置页检查页显示用。
     *  只记原因，不改任何识别结果；不开 VERBOSE 日志玩家也能看见卡在哪一关。 */
    @Volatile var lastFailReason = ""

    data class Row(
        val no: Int,
        val running: Boolean,
        val clock: String?,
        val sec: Int?,
        val score: Double = 0.0,     // 这一行六个字最低的那个分，给日志用
        val code: String? = null,    // 认出来的远征编号（C1 / D2…）；没认出来就是 null
        val area: String? = null,    // 只认出是哪个区域（维新/江户/织丰/战国/武家）
        val nameScore: Double = 0.0,
        // 名字没认出来时，把这一行的归一化图（480×32）带回去。
        // 详情页让用户点一次「这队去哪」，它就成了新模板 —— 字库自己长，不用凑图。
        val namePatch: ByteArray? = null,
        // 「确认在家」：不是「没读到」，是名字那一行**一个字都没有**。
        // 这两个必须分开 —— 分不开的话，面板没对准的那一帧也会把在途的队清掉。
        val idle: Boolean = false,
        // 1.0.8b：来自滑窗补救的读数（「猜」的），Data 那边要两帧确认才写。
        val timeGuess: Boolean = false,
        val nameGuess: Boolean = false
    )

    companion object {
        const val BASE_W = 2160f
        const val BASE_H = 1080f

        // 归一化画布：字形缩到「高 22、宽 20 以内、居中」
        const val PW = 20
        const val PH = 22

        // 五行红标签实测：x 94..244，y 起点 58 / 232 / 404 / 576 / 748
        const val RED_X0 = 88f
        const val RED_X1 = 252f
        const val ROW_H = 44f

        const val TXT_X0 = 246f
        const val TXT_X1 = 540f
        const val LONG_END_X = 400f   // 待机中末端 346，远征中末端 475

        const val TIME_X0 = 356f
        const val TIME_X1 = 486f

        // 六个数字格的左右边界（相对 TIME_X0，2160×1080 实测）
        val TIME_CELLS = arrayOf(
            intArrayOf(6, 21), intArrayOf(21, 36),
            intArrayOf(43, 58), intArrayOf(58, 73),
            intArrayOf(80, 95), intArrayOf(95, 110)
        )

        // 一个字符认下来的底线：最高分够高，且和第二名拉开
        const val CHAR_MIN = 0.82
        const val CHAR_MARGIN = 0.10
        // 1.0.12r：余量特别大时放宽半分（2160×1080 夜色 E3 末位「1」分 0.759、第二名 0.429，余量 0.33）
        // 1.0.12t：0.76 太贴边（实测 0.759 差 0.001 仍被卡）→ 放 0.74（余量门槛 0.25 不动）
        const val CHAR_MIN_LOOSE = 0.74
        const val CHAR_MARGIN_WIDE = 0.25

        // 1.0.12a：时间条多阈值 —— 主阈值没读全时，把分界线上下挪几档各读一遍（跟名字 NAME_THRS 同思路）
        val TIME_TH_ADDS = intArrayOf(-32, 32, -16, 16)

        // ── 2026-12-13 三比例实测：格位按「红条自己的宽度」走，不按屏幕比例 ──
        // 下面这张表的量纲是「红条宽 = 148 像素」的老基准（2160×1080 上实测的那块红条）。
        // 换机器时红条会跟着一起宽窄，所以比例还是那一套比例 —— 但基准必须是红条，不是屏幕。
        // 反例：2400×1080 的红条和 2160×1080 一样宽（148），屏幕却宽了 11%，
        //       拿屏幕比例一乘，六个格位整体右移 40px，全落空（实测老路径 0/5）。
        val CELL_REL = intArrayOf(0, 15, 37, 52, 74, 89)  // 六个数字格左缘
        const val CELL_W = 15f                            // 格宽
        const val CELL_NORM = 148f                        // 基准红条宽
        const val BASE_OFF = 0.812f                       // 未校准时的默认整体偏移

        // ── 2026-12-15（1.0.8）：单条锚点起推 + 公式 s 先验 ──
        // 画板 2000×1125 实测反推（13 档 MuMu 重开验证 13/13）：s = min(宽÷2000, 高÷1125)。
        // 1 倍（2000×1200）红条宽 156；13 档量到的条宽跟 156×s 差 ≤2px（阈值修边/取整）。
        // 行距÷条宽 = 1.150~1.166、首行中心离内容区顶÷条宽 = 0.528~0.535、x0÷条宽 = 0.625~0.649。
        // ⚠ 公式只当先验/兜底：每帧锚点仍是红条实测，公式不替代量。
        const val CANVAS_W = 2000f
        const val CANVAS_H = 1125f
        const val BAR_AT_1X = 156f
        const val GAP_REL = 1.155f      // 行距 ÷ 条宽
        const val ROW0_REL = 0.530f     // 首行中心离内容区顶 ÷ 条宽
        const val ANCHOR_W_TOL = 0.18f  // 锚条宽与公式预测量（156×s）的容差 ±18%
        const val CHAIN_MIN = 3         // 锚 + 至少再对上 2 条，才认这条链

        const val UP = 4            // 放大倍数，跟建库那边一致
        const val DIGIT_H_MIN = 17f // 原图尺度

        // ── 名字行（红标签下面第二行，「第三 织丰记忆 美浓国决战」那一行）──
        // 相对红标签顶部的偏移，2160×1080 实测：红标签 232，名字行 324..351
        const val NAME_Y0 = 84f
        const val NAME_Y1 = 130f
        const val NAME_X0 = 78f
        // ⚠ 530 不是 660：名字文字最右到 492（「甲相骏三国同盟」「鸟羽·伏见之战」这种长名），
        //   而右侧「远征 / 目录」两个竖排按钮是**白底黑字**，白底从 555 起、整行 46px 全是白像素。
        //   窗口开到 660 会把那块白底当成字，待机行也会被读成「有名字」——12-09 就是栽在这儿。
        //   490~554 这段是干净的，取 530 既装得下长名，又把按钮挡在外面。
        const val NAME_X1 = 530f
        const val NAM_W = 160             // 归一化画布：整行统一拉成这个尺寸
        const val NAM_H = 11              // ★ 12-10 真机实测：480×32 下 JPEG 模板 vs 原生帧只到 0.64
                                           //   （内容一模一样，字的胖瘦不同）；降到 160×11 后
                                           //   正样本 0.755~0.813、负样本最高 0.563，拉开 0.19
        // 0.80 太紧：真机 JPEG 压到 q=85 时最低自匹配就掉到 0.805，只剩 0.005 余量。
        // 实测跨条最高只有 0.511，留 0.72 照样分得开，且 q=40 还能全中。
        // ⚠️ 2026-12-13 晚 MuMu 实测：MediaProjection 抓到的画面比 screencap 亮一截
        //    （同一行窗口均值 130 vs 99），二值化后笔画粗一圈，整行 NCC 从 0.86 掉到 0.60~0.65。
        //    所以底线从 0.70 放到 0.60；负样本跨条最高 0.51，仍有 0.09 的间隔。
        const val NAME_MIN = 0.60
        const val NAME_MARGIN = 0.12      // 且要比第二名高这么多（MuMu 帧实测 0.148~0.37）
        // 「XX的记忆」实测簇宽 154（旧的 106 只够四个字，第五个字一直没进去）
        const val AREA_W = 150f
        const val AREA_MIN = 0.60      // ★ 160×11 实测「江户的记忆」0.654~0.709，第二名 0.34~0.38
        // 1.0.10b：名字行的二值化阈值不再只认 185 一个，见 readNameAt。
        // 白字边上的灰像素算不算笔画，全看这一帧整体亮暗：同一个 D4，185 认 0.828、170 认 0.919。
        val NAME_THRS = intArrayOf(155, 170, 185, 200)

        // 区域模板文件名（拼音首字母）→ 中文
        val AREA_NAMES = mapOf(
            "wx" to "维新", "jh" to "江户", "zf" to "织丰",
            "zg" to "战国", "wh" to "武家"
        )
    }

    private class Gray(val w: Int, val h: Int, val d: ByteArray)

    private class Tpl(val ch: Char, val v: ByteArray)

    /** 名字行模板：id 是远征编号（C1）或区域拼音（zf） */
    private class NameTpl(val id: String, val v: ByteArray)

    /** readName 的结果：编号 / 区域 / 分数 / 认不出时把那一行的图带出来 */
    private data class NameHit(
        val code: String?,
        val area: String?,
        val score: Double,
        val patch: ByteArray? = null,
        val guess: Boolean = false
    )

    @Volatile private var tpls: List<Tpl> = emptyList()
    private var nameTpls: List<NameTpl> = emptyList()
    private var areaTpls: List<NameTpl> = emptyList()
    private var warn = ""
    /** 已经自动存过模板的编号（只在内存里记，免得每帧去 stat 文件） */
    private val autoSaved = HashSet<String>()

    init {
        loadTemplates()
        loadNameTemplates()
    }

    fun status(): String {
        if (tpls.isEmpty()) return "面板数字库没加载上：$warn"
        val d = tpls.groupBy { it.ch }.size
        return "面板数字库 $d 个字符 · 远征名 ${nameTpls.size} 条 · 区域 ${areaTpls.size} 个"
    }

    private fun loadTemplates() {
        val list = ArrayList<Tpl>()
        val names = runCatching { ctx.assets.list("recog/panel_digits") }.getOrNull() ?: emptyArray()
        for (n in names) {
            if (!n.endsWith(".png")) continue
            val ch = n[0]
            if (!ch.isDigit()) continue
            runCatching {
                val ins = ctx.assets.open("recog/panel_digits/$n")
                val b = BitmapFactory.decodeStream(ins)
                ins.close()
                if (b == null) return@runCatching
                list.add(Tpl(ch, canvasOf(grayOf(b))))
            }.onFailure { warn = it.message ?: "读取失败" }
        }
        // 1.0.12a：本机学的数字样本（filesDir/digit_rows）也一起参与比对。
        // 同数字多套只取最高（classify 已按数字取最高），不会互相压分。
        tpls = list + loadLocalDigits()
    }

    /** 本地数字样本：filesDir/digit_rows/<数字>_<时间戳>.png，PNG 是 20×22 的灰度（0~255） */
    private fun loadLocalDigits(): List<Tpl> {
        val dir = localDir("digit_rows")
        if (!dir.isDirectory) return emptyList()
        val out = ArrayList<Tpl>()
        for (f in dir.listFiles() ?: emptyArray()) {
            if (!f.name.endsWith(".png")) continue
            val ch = f.name[0]
            if (!ch.isDigit()) continue
            val b = BitmapFactory.decodeFile(f.absolutePath) ?: continue
            if (b.width != PW || b.height != PH) continue
            val px = IntArray(PW * PH)
            b.getPixels(px, 0, PW, 0, 0, PW, PH)
            out.add(Tpl(ch, ByteArray(PW * PH) { i -> (px[i] and 0xFF).toByte() }))
        }
        return out
    }

    /**
     * 名字行模板。
     *   recog/name_rows/  C1.png …  整行「XX的记忆 远征名」
     *   recog/area_rows/  zf.png …  只有左边「XX的记忆」五个字，整行认不出时退一级用
     *
     * 这条链是「字 → 库」的入口：认出行名 → 编号 → 去 data.js 那份表里拿
     * 区域、单程分钟、四项资源、小判、加速符、经验。没有它，详情页就只剩一个倒计时。
     */
    private fun loadNameTemplates() {
        // assets 在前、本地在后：distinctBy 留第一个，所以**打包进来的整行模板优先**。
        // 反过来（本地优先）会让 12-09 之前那些「按错误切法存的」旧自学模板顶掉新模板 ——
        // 它们是拿半截行 / 带箭头白底的图存的，比没有更糟。本地只补 assets 里缺的编号。
        // ⚠️ 2026-12-13 晚：原来 distinctBy { it.id }，一个编号只留一条。
        //    可同一行字在不同抓帧路径下笔画粗细不同（平板截屏 vs MuMu 录屏），
        //    一套模板顾不了两边。改成按「编号+内容」去重，同编号多套并存，
        //    bestMatch 取最高分 —— 谁像用谁，互不打架。
        nameTpls = (loadDir("recog/name_rows") + loadLocalNameTpls())
            .distinctBy { it.id + "#" + it.v.contentHashCode() }
        areaTpls = loadDir("recog/area_rows")
    }

    // ---- 本地模板（用户自己补的）与待指定样本 ----
    //
    // 为什么要有这套：assets 是只读的，20 条远征的整行模板我手上只有 5 条。
    // 与其让他派五队、截图、发我、我再打包，不如让他自己点一次 ——
    // 点完这条就永久认得，字库从此自己长。

    private fun localDir(name: String): java.io.File = java.io.File(ctx.filesDir, name)

    private fun loadLocalNameTpls(): List<NameTpl> {
        val dir = localDir("name_rows")
        if (!dir.isDirectory) return emptyList()
        val out = ArrayList<NameTpl>()
        for (f in dir.listFiles() ?: emptyArray()) {
            if (!f.name.endsWith(".png")) continue
            val v = readPatch(f) ?: continue
            // 文件名可能是「A2_auto.png」——下划线后面是来源标记，编号只取前半段
            out.add(NameTpl(f.name.removeSuffix(".png").substringBefore('_'), v))
        }
        return out
    }

    /** 480×32 灰度图 ⇄ ByteArray，走 PNG 存盘（一张 15KB，几十条也无所谓） */
    private fun readPatch(f: java.io.File): ByteArray? {
        val b = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        if (b.width != NAM_W || b.height != NAM_H) return null
        val px = IntArray(NAM_W * NAM_H)
        b.getPixels(px, 0, NAM_W, 0, 0, NAM_W, NAM_H)
        return ByteArray(NAM_W * NAM_H) { i -> (px[i] and 0xFF).toByte() }
    }

    private fun writePatch(f: java.io.File, patch: ByteArray): Boolean {
        if (patch.size != NAM_W * NAM_H) return false
        val parent = f.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        val bmp = Bitmap.createBitmap(NAM_W, NAM_H, Bitmap.Config.ARGB_8888)
        val px = IntArray(NAM_W * NAM_H)
        for (i in patch.indices) {
            val v = patch[i].toInt() and 0xFF
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        bmp.setPixels(px, 0, NAM_W, 0, 0, NAM_W, NAM_H)
        return runCatching {
            java.io.FileOutputStream(f).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.isSuccess
    }

    /** 采集服务把「认不出名字的那一行」存这儿，详情页要手动指定时再取 */
    fun savePending(no: Int, patch: ByteArray): Boolean =
        writePatch(java.io.File(localDir("pending"), "$no.png"), patch)

    fun pendingPatch(no: Int): ByteArray? {
        val f = java.io.File(localDir("pending"), "$no.png")
        return if (f.isFile) readPatch(f) else null
    }

    fun clearPending(no: Int) {
        runCatching { java.io.File(localDir("pending"), "$no.png").delete() }
    }

    /** 用户指定了「这一队在哪条远征」→ 那一行的图存成模板，下次自己认得出 */
    fun saveNameTpl(code: String, patch: ByteArray): Boolean {
        if (!writePatch(java.io.File(localDir("name_rows"), "$code.png"), patch)) return false
        loadNameTemplates()
        return true
    }

    // ---- 1.0.12a：数字样本的本机自学习 ----
    // 和名字同一套思路：认得很准的帧自动存、玩家对着截图填的对答案也存；
    // 存成本机 filesDir/digit_rows/ 里的 PNG（20×22 灰度），不上传、不联网。
    // 每个数字的「自动学」封顶 4 套，防每帧写盘；玩家手动教的（auto=false）不受限。
    private val digitAutoCount = HashMap<Char, Int>()

    private fun writeDigit(f: java.io.File, q: ByteArray): Boolean {
        if (q.size != PW * PH) return false
        val parent = f.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        val bmp = Bitmap.createBitmap(PW, PH, Bitmap.Config.ARGB_8888)
        val px = IntArray(PW * PH)
        for (i in q.indices) {
            val v = q[i].toInt() and 0xFF
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        bmp.setPixels(px, 0, PW, 0, 0, PW, PH)
        return runCatching {
            java.io.FileOutputStream(f).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.isSuccess
    }

    /**
     * 存一条数字样本；回存成的文件名（失败 null）。
     * 1.0.12j：文件名带来源后缀 —— 手动教 `_m`、自动学 `_a`，样本页靠它分「自动/手动」；
     * 自动封顶 4 张只数 `_a`（不再把手动样本算进名额）。
     */
    fun saveDigitTpl(ch: Char, q: ByteArray, auto: Boolean = false): String? {
        if (ch !in '0'..'9' || q.size != PW * PH) return null
        val dir = localDir("digit_rows")
        if (auto) {
            val c = digitAutoCount[ch] ?: 0
            if (c >= 4) return null
            // 只数自动的：新自动 `_a` ＋ 旧的无后缀；手动教的 `_m` 不占名额
            val have = dir.listFiles()?.count {
                it.name.startsWith("${ch}_") && it.name.endsWith(".png") && !it.name.endsWith("_m.png")
            } ?: 0
            if (have >= 4) return null
        }
        val nm = "${ch}_${System.currentTimeMillis()}${if (auto) "_a" else "_m"}.png"
        val f = java.io.File(dir, nm)
        if (!writeDigit(f, q)) return null
        if (auto) digitAutoCount[ch] = (digitAutoCount[ch] ?: 0) + 1
        tpls = tpls + Tpl(ch, q)
        return nm
    }

    private fun loadDir(dir: String): List<NameTpl> {
        val out = ArrayList<NameTpl>()
        val names = runCatching { ctx.assets.list(dir) }.getOrNull() ?: return out
        for (n in names) {
            if (!n.endsWith(".png")) continue
            runCatching {
                ctx.assets.open("$dir/$n").use { ins ->
                    val b = BitmapFactory.decodeStream(ins) ?: return@use
                    val g = grayOf(b)
                    // 模板本身就是 480×32（建库脚本按同一套 stretch 归一化过），直接拿来用。
                    // 再 normFixed 一次 = 把包围盒裁了又拉一遍，跟现场切出来的差一层，
                    // 分数会白掉一截 —— 这一步看着无害，其实是隐形的偏移。
                    val v = if (b.width == NAM_W && b.height == NAM_H) g.d
                            else normFixed(g, NAM_W, NAM_H)
                    out.add(NameTpl(n.removeSuffix(".png"), v))
                }
            }.onFailure { warn = it.message ?: "名字模板读取失败" }
        }
        return out
    }

    /** 裁外框 → 拉成固定 W×H（块平均）。模板和现场必须走同一个函数，否则一个锐一个糊 */
    private fun normFixed(g: Gray, W: Int, H: Int): ByteArray {
        var x0 = g.w; var x1 = -1; var y0 = g.h; var y1 = -1
        for (y in 0 until g.h) for (x in 0 until g.w) {
            if ((g.d[y * g.w + x].toInt() and 0xFF) > 100) {
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
            }
        }
        if (x1 < 0) return ByteArray(W * H)
        return stretch(g.d, g.w, x0, y0, x1 - x0 + 1, y1 - y0 + 1, W, H)
    }

    /** 二进制掩膜（0/255）→ W×H，块平均。宽高一律拉伸，两边一致就不影响比对 */
    private fun stretch(
        src: ByteArray, srcW: Int, bx: Int, by: Int,
        cw: Int, chh: Int, W: Int, H: Int
    ): ByteArray {
        val out = ByteArray(W * H)
        for (y in 0 until H) {
            val sy0 = by + y * chh / H
            val sy1 = max(sy0 + 1, by + (y + 1) * chh / H)
            for (x in 0 until W) {
                val sx0 = bx + x * cw / W
                val sx1 = max(sx0 + 1, bx + (x + 1) * cw / W)
                var sum = 0
                var cnt = 0
                for (yy in sy0 until sy1) for (xx in sx0 until sx1) {
                    sum += src[yy * srcW + xx].toInt() and 0xFF
                    cnt++
                }
                out[y * W + x] = (sum / max(1, cnt)).toByte()
            }
        }
        return out
    }

    private fun bestMatch(q: ByteArray, ts: List<NameTpl>): Triple<String?, Double, Double> {
        // ⚠️ 1.0.11a 修（2026-12-19）：同一编号可能有多套样本（assets 一条 + 自学 auto 一条）。
        //   旧写法把「全部模板的第二高分」当第二名 —— 同编号的 B1_auto 0.913 压着 B1 0.921，
        //   分差只剩 0.008 < 0.12 → B1 不过线 → 退去认区域名「江户 0.86」→ 第 1 队永远读不全。
        //   分差是用来防「认错编号」的，同一个编号自己人不能压自己人：先按编号取最高分，再比。
        val byId = HashMap<String?, Double>()
        for (t in ts) {
            val s = ncc(q, t.v)
            val cur = byId[t.id]
            if (cur == null || s > cur) byId[t.id] = s
        }
        var b1 = -2.0
        var b2 = -2.0
        var id: String? = null
        for ((k, s) in byId) {
            if (s > b1) {
                b2 = b1; b1 = s; id = k
            } else if (s > b2) b2 = s
        }
        return Triple(id, b1, b1 - b2)
    }

    private fun grayOf(b: Bitmap): Gray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val out = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            out[i] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114)
                .div(1000).toByte()
        }
        return Gray(b.width, b.height, out)
    }

    /**
     * 裁外框 + 按面积平均缩到高 PH，居中放进 PW×PH 画布。
     * 建库和读数必须走同一个函数，否则两边一个锐一个糊，分数会掉。
     */
    private fun canvasOf(g: Gray): ByteArray {
        var x0 = g.w; var x1 = -1; var y0 = g.h; var y1 = -1
        for (y in 0 until g.h) for (x in 0 until g.w) {
            if ((g.d[y * g.w + x].toInt() and 0xFF) > 100) {
                if (x < x0) x0 = x; if (x > x1) x1 = x
                if (y < y0) y0 = y; if (y > y1) y1 = y
            }
        }
        if (x1 < 0) return ByteArray(PW * PH)
        return resample(g.d, g.w, x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }

    /** 二进制掩膜（0/1）→ PH 高的画布，块平均 */
    private fun resample(src: ByteArray, srcW: Int, bx: Int, by: Int, cw: Int, chh: Int): ByteArray {
        val nw = max(1, (cw.toFloat() * PH / chh).roundToInt()).coerceAtMost(PW)
        val buf = ByteArray(PW * PH)
        val xoff = (PW - nw) / 2
        for (y in 0 until PH) {
            val sy0 = by + y * chh / PH
            val sy1 = max(sy0 + 1, by + (y + 1) * chh / PH)
            for (x in 0 until nw) {
                val sx0 = bx + x * cw / nw
                val sx1 = max(sx0 + 1, bx + (x + 1) * cw / nw)
                var sum = 0
                var cnt = 0
                for (yy in sy0 until sy1) for (xx in sx0 until sx1) {
                    sum += src[yy * srcW + xx].toInt() and 0xFF
                    cnt++
                }
                if (cnt > 0) buf[y * PW + (x + xoff)] = (sum / cnt).toByte()
            }
        }
        return buf
    }

    // ---------- 主入口 ----------
    fun read(bmp: Bitmap): List<Row>? {
        val gw = bmp.width
        val gh = bmp.height
        // 竖屏（游戏没在前台 / 还没转过来）就别当面板看，交给页面识别去报尺寸
        if (gw <= gh) {
            lastFailReason = "竖屏画面 ${gw}×${gh} —— 游戏横过来再点「读取状况」"
            return null
        }
        val sx = gw / BASE_W
        val sy = gh / BASE_H
        val g = grayOf(bmp)

        // 1) 找五条红标签（行投影）
        val rg = findRedGeom(bmp)
        if (rg == null) {
            lastFailReason = "横屏 ${gw}×${gh} 里没找到左侧五条红带 —— 先在游戏里点开「状况」页"
            YzLog.d("YZ", "findRedGeom null ${gw}x$gh")
            return null
        }
        lastFailReason = ""

        // 正好 2160×1080 走老路径：那条路在他那台 MIX 2S 上已验证，连远征名字一起认。
        // 别的尺寸一律走格位路径 —— 老路径里所有坐标都乘 sx，而实测界面是按 dp 排的，
        // 乘比例必然错（2400×1080 实测：老路径 0/5，格位路径 5/5）。
        val legacy = abs(gw - BASE_W) <= 4f && abs(gh - BASE_H) <= 4f

        // 2) 先用第一条实测到的行校准一次格位偏移，五行共用（同一块 HUD，格位只有一套）
        var firstReal = 0
        for (i in 0 until 5) if (rg.real[i]) { firstReal = i; break }
        val base = calibrateBase(g, rg.centers[firstReal], rg.h, rg.x0, rg.x1)
        YzLog.d("YZ", "格位基准 ${"%.3f".format(base)} redW=${rg.x1 - rg.x0 + 1} " +
                "bandH=${rg.h} 实测条=${rg.real.count { it }}/5 legacy=$legacy")

        val rows = ArrayList<Row>(5)
        for (i in 0 until 5) {
            // 1.0.8：这一条红条没实测到、位置是按行距预测补的 —— 不读，直接记未读到。
            // 不读是因为「无红条的预测行」若被当成待机行（idle），会把在途的队误清掉。
            if (!rg.real[i]) {
                rows.add(Row(i + 1, false, null, null))
                continue
            }
            rows.add(
                if (legacy) readRow(bmp, g, rg.tops[i], (ROW_H * sy).toInt(), sx, sy, i + 1)
                else {
                    var r = readRowAuto(g, rg.centers[i], rg.h, rg.x0, rg.x1, base, i + 1)
                    // 这一行没读全（或只是滑窗猜出来的），就单独再校准一次（个别行被亮背景压得偏）
                    if (r.running && (r.clock == null || r.timeGuess)) {
                        val b2 = calibrateBase(g, rg.centers[i], rg.h, rg.x0, rg.x1)
                        if (abs(b2 - base) > 0.0005f) {
                            r = readRowAuto(g, rg.centers[i], rg.h, rg.x0, rg.x1, b2, i + 1)
                        }
                    }
                    r
                }
            )
        }
        return rows
    }

    /** 红标签的实测几何：五条行带中心 y、左边界、右边界、单条高；real[i]=这一条是实测到的（不是按行距预测补的） */
    private class RedGeom(
        val centers: IntArray, val tops: IntArray, val x0: Int, val x1: Int, val h: Int,
        val real: BooleanArray = BooleanArray(5) { true }
    )

    /**
     * 找左侧五条红标签，并把红块自己的左右边界一起量出来。
     *
     * ⚠ 2026-12-13 改：原来这里是「搜索窗按 sx 算、间距按 172*sy 卡」，换机器就错。
     *   平板实测（2000×1200，内容区 2000×1127）：红块在 x 98..253、五条间距 180。
     *   而 sx=0.926 算出来的窗口右边界只有 233 —— 红块右边被切掉一截；
     *   间距校验用 172*1.111=191，跟实测 180 差 11，也只是勉强没被拒。
     *   更要命的是后面所有横向位置都乘 sx，而实测数字串宽度只有 109（基准 130 缩了 16%）、
     *   红块间距反而大了 4.7% —— 一个缩小一个变大，根本不是等比缩放，是 dp 排版。
     *   所以这里一个比例都不用：搜索窗按屏宽取，红块边界实测，后面全从这里起算。
     *
     * ⚠ 2026-12-13 二次改（三比例实测后才看出来）：红标签**会被切成两段**。
     *   牌子顶上那条暗红是渐变/折角，过不了「红」的判定，中间断一两行，
     *   一条牌子被切成 6~12px 两截。2160×1080 上实测：
     *     60-77 ｜ 83-98   232-254 ｜ 259-271   417-430 ｜ 433-445   577-591 ｜ 603-617
     *   不合并的话直接凑出 10 条，间距校验通不过，整个面板判成「不是面板页」。
     *   三条实测图上的断缝：2px / 6px / 5px / 3px / 12px —— 按屏高的 0.6%（≥4px）合并。
     *
     *   合并之后单条高度还不一样（39/40/29/41/41）：缺的那一截是顶上的暗红被吃不掉。
     *   所以「行高」取中位数，「行位置」改用**中心**——中心不受顶端缺一截影响。
     */
    private fun findRedGeom(bmp: Bitmap): RedGeom? {
        val w = bmp.width
        val h = bmp.height
        val wx = (w * 0.25f).toInt().coerceIn(60, w)
        // ⚠️ 2026-12-13 晚（MuMu 1600×900 实测）：stride 只给 wx 时读回来整片是 0，
        //    一行红像素都统计不到（runs=0），findRedGeom 永远 null。
        //    改成按位图整行读、统计仍只看左边 wx 列。
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        YzLog.d("YZ", "像素采样 0=${Integer.toHexString(px[0])} " +
            "65/100=${Integer.toHexString(px[65 * w + 100])} " +
            "65/150=${Integer.toHexString(px[65 * w + 150])} " +
            "65/300=${Integer.toHexString(px[65 * w + 300])}")

        // 每行红色像素数
        val cnt = IntArray(h)
        for (y in 0 until h) {
            var c = 0
            val base = y * w
            for (x in 0 until wx) {
                val v = px[base + x]
                val r = (v shr 16) and 0xFF
                val gg = (v shr 8) and 0xFF
                val b = v and 0xFF
                if (r > 110 && r - gg > 55 && r - b > 55) c++
            }
            cnt[y] = c
        }

        // 红块宽约占屏宽 7%，门限取 4%：太低会把别处的红色也算进来
        val need = (w * 0.04f).toInt().coerceAtLeast(24)
        val minRun = (h * 0.006f).toInt().coerceAtLeast(6)
        val runs = ArrayList<IntArray>()
        var st = -1
        for (y in 0 until h) {
            val on = cnt[y] >= need
            if (on && st < 0) st = y
            else if (!on && st >= 0) {
                runs.add(intArrayOf(st, y - 1))
                st = -1
            }
        }
        if (st >= 0) runs.add(intArrayOf(st, h - 1))

        // 合并被渐变切断的同一块牌子
        val mergeGap = max(4, (h * 0.006f).toInt())
        val merged = ArrayList<IntArray>()
        for (r in runs) {
            val last = if (merged.isEmpty()) null else merged[merged.size - 1]
            if (last != null && r[0] - last[1] <= mergeGap) last[1] = r[1]
            else merged.add(intArrayOf(r[0], r[1]))
        }
        val bands = merged.filter { it[1] - it[0] + 1 >= minRun }
        YzLog.d("YZ", "红带 h=$h wx=$wx need=$need minRun=$minRun runs=${runs.size} merged=${merged.size} bands=${bands.size} 高度=${bands.map { it[1] - it[0] + 1 }}")
        if (bands.isEmpty()) return null

        val hs = bands.map { it[1] - it[0] + 1 }.sorted()
        val bandH = hs[hs.size / 2]
        val cents = IntArray(bands.size) { (bands[it][0] + bands[it][1]) / 2 }

        // ── 快路径（老规矩）：能凑齐连续五条等间距，就照 12-13 以来验过的那条路走 ──
        if (bands.size >= 5) {
            // 五条应当等间距；从中间挑连续五条（page 上别的红元素会混进来）
            var bestDev = Float.MAX_VALUE
            var bestAt = -1
            var bestAvg = 0f
            for (i in 0..cents.size - 5) {
                val g = IntArray(4) { cents[i + it + 1] - cents[i + it] }
                val avg = g.average().toFloat()
                var dev = 0f
                for (v in g) dev = max(dev, abs(v - avg) / max(1f, avg))
                if (dev < bestDev) {
                    bestDev = dev; bestAt = i; bestAvg = avg
                }
            }
            YzLog.d("YZ", "五条筛选 bandH=$bandH bestAt=$bestAt bestAvg=$bestAvg bestDev=$bestDev cents=${cents.toList()}")
            if (bestAt >= 0 && bestAvg >= bandH * 1.5f && bestDev <= 0.12f) {
                val centers = IntArray(5) { cents[bestAt + it] }
                // 实测红块左右边界：取中间那条，中心上下各 0.2 个行高
                val rx = measureBandX(px, w, wx, centers[2], bandH, h)
                if (rx != null) {
                    val sF = minOf(w / CANVAS_W, h / CANVAS_H)
                    val predW = BAR_AT_1X * sF
                    val rw = rx[1] - rx[0] + 1
                    // 1.0.12u：条宽必须跟公式预测（156×s）对得上，否则说明量到了背景杂色，
                    // 不直接信，落到单锚起推那条带先验校验的路（同样过不了就宁可空）。
                    if (rw >= predW * 0.75f && rw <= predW * 1.25f) {
                        val tops = IntArray(5) { centers[it] - bandH / 2 }
                        return RedGeom(centers, tops, rx[0], rx[1], bandH)
                    }
                    YzLog.d("YZ", "快路径条宽异常 rw=$rw predW=${"%.1f".format(predW)} x=${rx[0]}..${rx[1]} 转单锚起推")
                }
            }
        }

        // ── 1.0.8 新路：单条（或不足五条）锚点起推 + 公式 s 先验 ──
        // 从任意一条像红条的红带出发，按「行距 = 条宽 × 1.155」找同链的其余条；
        // 至少对上 3 条（锚 + 2）才认。缺的行位置用行距预测补，但后来标记 real=false（不读）。
        return inferFromChain(px, w, h, wx, bands)
    }

    /**
     * 量一条红带的左右边界（1.0.12u 改）。
     *
     * ⚠️ 老写法（≤12t）：取中心上下各 1/5 带高那几行里**所有**红像素的 min/max x。
     *    2026-12-24 景趣（换成带红花的那个）实测：时间数字背后透出的红花花瓣只要卡到红阈值，
     *    右边界就从 301 被拉到 584 左右，条宽 185 → 469（约 2.5 倍），后面所有时间格位和
     *    名字窗按错条宽放大，整行名字全认不出、时间全靠 rescueTime 硬猜（00:00:01 那种）。
     *    截屏 PNG 上花瓣差一点不过线（r-b=47），所以离线/截屏一直复现不出；VirtualDisplay
     *    的 ARGB 帧上就过了线。
     *
     * 新写法：整条红带高度内按列统计，这一列至少 30% 的行是红才算「条身」，
     *    取最长连续段（可跨 ≤ 带高/12 的缝，徽章里白字笔画会挖出几个空列）。
     *    徽章是实心红块，列占比 0.38~1.0；花瓣碎片只在几行出现，占比低且段短，自然被切掉。
     */
    private fun measureBandX(px: IntArray, w: Int, wx: Int, yc: Int, bandH: Int, h: Int): IntArray? {
        val half = (bandH * 0.42f).toInt()
        val y0 = (yc - half).coerceAtLeast(0)
        val y1 = (yc + half).coerceAtMost(h - 1)
        val rows = y1 - y0 + 1
        if (rows < 4) return null
        val col = IntArray(wx)
        for (y in y0..y1) {
            val base = y * w
            for (x in 0 until wx) {
                val v = px[base + x]
                val r = (v shr 16) and 0xFF
                val gg = (v shr 8) and 0xFF
                val b = v and 0xFF
                if (r > 110 && r - gg > 55 && r - b > 55) col[x]++
            }
        }
        val need = (rows * 0.30f).toInt().coerceAtLeast(2)
        val bridge = max(2, bandH / 12)
        var bestS = -1
        var bestE = -1
        var runS = -1
        var lastOn = -1
        for (x in 0 until wx) {
            if (col[x] >= need) {
                if (runS < 0) runS = x
                else if (x - lastOn > bridge) {
                    if (lastOn - runS > bestE - bestS) { bestS = runS; bestE = lastOn }
                    runS = x
                }
                lastOn = x
            }
        }
        if (runS >= 0 && lastOn - runS > bestE - bestS) { bestS = runS; bestE = lastOn }
        return if (bestS < 0) null else intArrayOf(bestS, bestE)
    }

    /** 一条红带：中心 y、上下界、左右界 */
    private class RedBand(val c: Int, val y0: Int, val y1: Int, val x0: Int, val x1: Int) {
        val w: Int get() = x1 - x0 + 1
        val h: Int get() = y1 - y0 + 1
    }

    /**
     * 单条锚点起推（1.0.8）。
     *
     * 先验：公式 s = min(宽÷2000, 高÷1125)，预测条宽 = 156 × s。只有条宽落在预测 ±18% 的
     * 红带才有资格当锚（先挡住红色杂物）。
     * 起推：从锚出发，把所有「中心离锚 = 整数 ×（锚条宽×1.155）、残差 ≤ 行距 12%、条宽相近」的
     * 红条收进来 -> slots[k]，k 是相对锚的行号差。
     * 验真：同链 ≥ CHAIN_MIN 条（锚 + 2）才认；不足就返回 null（宁可空，不吐错）。
     * 行号：锚是第几行，用公式 s 反推内容区顶（上下黑边的半数）后量锚的相对高度定。
     * 补位：缺的行中心 = 锚中心的整数倍行距处，real=false（read() 里不读）。
     */
    private fun inferFromChain(px: IntArray, w: Int, h: Int, wx: Int, bands: List<IntArray>): RedGeom? {
        val sF = minOf(w / CANVAS_W, h / CANVAS_H)
        val predW = BAR_AT_1X * sF
        val infos = ArrayList<RedBand>(bands.size)
        for (b in bands) {
            val bh = b[1] - b[0] + 1
            val c = (b[0] + b[1]) / 2
            val rx = measureBandX(px, w, wx, c, bh, h) ?: continue
            infos.add(RedBand(c, b[0], b[1], rx[0], rx[1]))
        }
        if (infos.isEmpty()) return null

        // 先验 ①：条宽要跟公式预测（156×s）对得上
        val anchors = infos.filter { it.w >= predW * (1 - ANCHOR_W_TOL) && it.w <= predW * (1 + ANCHOR_W_TOL) }
        if (anchors.isEmpty()) return null

        val yTop = max(0f, (h - CANVAS_H * sF) / 2f)
        var best: RedGeom? = null
        var bestCnt = 0
        var bestResid = Float.MAX_VALUE
        for (a in anchors) {
            val gap = a.w * GAP_REL
            val slots = HashMap<Int, RedBand>()
            val resid = HashMap<Int, Float>()
            for (b in infos) {
                // 同一条链上的条宽应一致（±12%）
                if (b.w < a.w * 0.88f || b.w > a.w * 1.12f) continue
                val k = ((b.c - a.c) / gap + if (b.c >= a.c) 0.5f else -0.5f).toInt()
                if (abs(k) > 4) continue
                val r = abs(b.c - a.c - k * gap)
                if (r > gap * 0.12f) continue
                val old = resid[k]
                if (old == null || r < old) {
                    slots[k] = b
                    resid[k] = r
                }
            }
            if (slots.size < CHAIN_MIN) continue

            // 先验 ②：锚是第几行 —— 内容区顶 + 首行相对高度，推出来要落在 0..4 里
            val anchorRow = ((a.c - yTop) / a.w - ROW0_REL) / GAP_REL
            val row0 = anchorRow.roundToInt()
            if (row0 < 0 || row0 > 4) continue

            val centers = IntArray(5)
            val real = BooleanArray(5)
            var totR = 0f
            for (j in 0 until 5) {
                val b = slots[j - row0]
                if (b != null) {
                    centers[j] = b.c
                    real[j] = true
                    totR += resid[j - row0] ?: 0f
                } else {
                    centers[j] = (a.c + (j - row0) * gap).roundToInt()
                }
            }
            val avgR = totR / slots.size
            if (slots.size > bestCnt || (slots.size == bestCnt && avgR < bestResid)) {
                bestCnt = slots.size
                bestResid = avgR
                val tops = IntArray(5) { centers[it] - a.h / 2 }
                best = RedGeom(centers, tops, a.x0, a.x1, a.h, real)
                YzLog.d("YZ", "单锚起推 锚c=${a.c} 条宽=${a.w} 条高=${a.h} -> 对上${slots.size}条 " +
                    "行号${row0 + 1} 残差${"%.2f".format(avgR)} 预测条宽${"%.1f".format(predW)} " +
                    "yTop=${"%.1f".format(yTop)} real=${real.count { it }}/5")
            }
        }
        if (best == null) {
            YzLog.d("YZ", "单锚起推 没凑够链（需要≥${CHAIN_MIN}条） anchors=${anchors.size} predW=${"%.1f".format(predW)} " +
                "条宽=${infos.map { it.w }} c=${infos.map { it.c }}")
        }
        return best
    }

    private fun readRow(bmp: Bitmap, g: Gray, y0: Int, rh: Int, sx: Float, sy: Float, no: Int): Row {
        val tx0 = (TXT_X0 * sx).toInt()
        val tx1 = (TXT_X1 * sx).toInt().coerceAtMost(g.w)
        val yy1 = (y0 + rh + 6 * sy).toInt().coerceAtMost(g.h)
        val yy0 = y0.coerceAtLeast(0)
        if (tx1 <= tx0 || yy1 <= yy0) return Row(no, false, null, null)

        // 状态：右端最远的前景 x 超过 400*sx 就是「远征中」
        var lastX = 0
        for (x in tx0 until tx1) {
            var cnt = 0
            for (y in yy0 until yy1) {
                if ((g.d[y * g.w + x].toInt() and 0xFF) > 185) cnt++
            }
            if (cnt >= 3) lastX = x
        }
        // 1.0.12l：先量第二行（名字行）的白点数 —— 待机行 0，在途行 1500 往上（同 readRowAuto 的门限 40）
        val nameInkCount = nameInk(g, y0, sx, sy)
        if (lastX < (LONG_END_X * sx).toInt()) {
            // 不是「远征中」，但还得再分一层：**真的在家** 还是 **这一帧没读对**。
            // 游戏里待机那一行，红标签底下第二行本来就是空的 —— 一个字都没有。
            // 反过来，只要是派出去了，那行一定有「XX的记忆 某条远征」，笔画上千。
            // 实测：待机行 0，有名字的行 1500 往上，中间一大段空档，40 这个门限很安全。
            return Row(no, false, null, null, idle = nameInkCount < 40)
        }
        // ⚠️ 1.0.12l（2026-12-23）：第二行一个字都没有 → 这一行不是在途，当「在家·待机」。
        //   撞出来的场景：「有队员正在修复中」七个白字比「待机中」长，右缘越过 LONG_END_X（实测 514 > 400），
        //   被当成「远征中、但时间读不出」→ Data 那边按「这一帧没读对，一律不动」→ 2 队的旧到点时刻
        //   永远挂着「已结束·可收」。在途行第二行有「XX的记忆 地名」两千个白点往上，修复中/待机行 0，
        //   中间空档很大（readRowAuto 1.0.8f 早就这么判，legacy 这条老路径少了这一段）。
        if (nameInkCount < 40) return Row(no, false, null, null, idle = true)

        // 时间：按固定格位取六个数字
        val a0 = (TIME_X0 * sx).toInt()
        val a1 = (TIME_X1 * sx).toInt().coerceAtMost(bmp.width)
        val bw = a1 - a0
        val bh = yy1 - yy0
        if (bw < 20 || bh < 10) return Row(no, true, null, null)

        val (s, score) = readTime(bmp, a0, yy0, bw, bh, sx)
        // 名字行：认出来就把编号带上，认不出至少带上区域
        val nh = readName(g, y0, sx, sy)
        // 只有「具体哪条没认出来」才值得把图留给用户指定；认出编号的不用
        val patch = if (nh.code == null) nh.patch else null
        if (s.length == 6 && s.all { it.isDigit() }) {
            val sec = s.substring(0, 2).toInt() * 3600 +
                    s.substring(2, 4).toInt() * 60 +
                    s.substring(4, 6).toInt()
            if (s.substring(0, 2).toInt() > 23 || s.substring(2, 4).toInt() > 59 ||
                s.substring(4, 6).toInt() > 59) {
                // 结构都不对，别信
                return Row(no, true, null, null, score, nh.code, nh.area, nh.score, patch)
            }
            return Row(no, true, "%s:%s:%s".format(s.substring(0, 2), s.substring(2, 4), s.substring(4, 6)),
                sec, score, nh.code, nh.area, nh.score, patch)
        }
        return Row(no, true, null, null, score, nh.code, nh.area, nh.score, patch)
    }

    /**
     * 按红标签的实测位置读一行。
     *
     * 三代写法的演进，留在这儿当路标，别有人再走回头路：
     *   ① 固定坐标 × sx —— 只有 2160×1080 对，换机器就偏（1.0.7b 之前，平板实测偏 35px）
     *   ② 按白像素切段 + 冒号对齐 —— 三比例 15 行实测 0/15。字只有 13~15px 宽、缝 1px，
     *      阈值高一点字碎成竖条，低一点相邻两个字粘住。切段这条路本身是死的。
     *   ③ 现在：**格位**。时间是等宽排的、位置固定，压根不用切段。
     *      格位不用屏幕比例算，用**红条自己的宽度**算 —— 实测红条 148 与 156 两种宽度，
     *      格位跟着差 4%；而屏幕宽度差 20%。拿屏幕比例乘，必然错。
     *      再每帧校准一次整体偏移（0.74~0.90 扫一遍，取「六个字里最差那个分」最高的位置）。
     *
     * 三张真机截图（2000×1200 / 2160×1080 / 2400×1080）共十五行：15/15 全对，分数 0.85~0.97。
     * 同一批图跑老的固定格位：只有正好 2160×1080 那张能到 4/5，2400 那张 0/5。
     */
    private fun readRowAuto(g: Gray, cy: Int, bandH: Int, redX0: Int, redX1: Int, base: Float, no: Int): Row {
        var img = buildRowImg(g, cy, bandH, redX0, redX1) ?: return Row(no, false, null, null)
        val redW1 = redX1 - redX0 + 1

        var cells = readCells(img, redW1, redX1, base)
        // 1.0.12a：主阈值没读全 → 换几档二值化阈值（分界线上下各挪几像素）再读，
        //   取「六位全对」或「认出最多」的那档（好帧第一档就过，不多花时间）。
        if (!validClock(cells.first)) {
            var bestOk = false
            for (d in TIME_TH_ADDS) {
                val ig = buildRowImg(g, cy, bandH, redX0, redX1, d) ?: continue
                val r2 = readCells(ig, redW1, redX1, base)
                val ok2 = validClock(r2.first)
                val better = when {
                    ok2 && !bestOk -> true
                    ok2 && bestOk -> r2.second > cells.second
                    !ok2 && !bestOk ->
                        r2.third > cells.third || (r2.third == cells.third && r2.second > cells.second)
                    else -> false
                }
                if (better) { cells = r2; img = ig; bestOk = ok2 }
            }
        }
        val s6 = cells.first
        val sc = cells.second
        var clock: String? = if (validClock(s6)) s6 else null
        var timeSc = sc
        var timeGuess = false
        // 1.0.14f（12-27 回归后修）：先把「待机行」认出来 —— 名字行（第二行）一个字都没有 → 这队在家。
        //   以前这道门只在 clock == null 时生效；实测 2340×1080 / 1600×720 / 1440×900 白天 / 1024×768
        //   四档：待机行的「待机中」被**快路径**直接读成 11:11:11（不走滑窗），clock 非空就绕过了这道门，
        //   进了「在途」分支 → 读到名字空 → 读不全 30 秒超时。现在拿到 clock 后、认名字前无条件先看名字行：
        //   待机行名字行 0 个白点，在途行 1500 往上（12-15 实测），40 这个门限不动。
        val nlInk0 = nameLineInk(g, cy, redX0, redX1)
        if (nlInk0 < 40) return Row(no, false, null, null, idle = true)
        if (clock == null) {
            // 1.0.8b 补救：快路径没读全，才让每格左右滑窗再认一次。
            // 滑出来的字一律是「猜」的 —— 要 Data 那边两帧对上才写。
            val r = rescueTime(img, redX1 - redX0 + 1, redX1, base)
            if (r != null) {
                clock = r.first
                timeSc = r.second
                timeGuess = true
            }
        }
        if (clock != null) {
            val hh = clock.substring(0, 2).toInt()
            val mm = clock.substring(2, 4).toInt()
            val ss = clock.substring(4, 6).toInt()
            // 名字：时间读到了才读（时间读不出的行，Data 那边也不会拿去写盘）。
            // ⚠️ 12-13 晚补：格位这条路以前压根没读名字，MuMu 上就是「时间全对、地名空」。
            val nh = readNameNear(g, cy, redX0, redX1, no)
            YzLog.d("YZ", "名字 行$no ${nh.code ?: nh.area ?: "没认出"} " +
                "分${"%.2f".format(nh.score)}${if (nh.guess) " 滑" else ""}" +
                "${if (timeGuess) " 时间滑" else ""}")
            return Row(
                no, true, "%02d:%02d:%02d".format(hh, mm, ss),
                hh * 3600 + mm * 60 + ss, timeSc,
                nh.code, nh.area, nh.score, if (nh.code == null) nh.patch else null,
                timeGuess = timeGuess, nameGuess = nh.guess
            )
        }
        // 走到这里说明名字行有字（上面已经判过待机），但时间既没读出也没猜出。
        YzLog.w("YZ", "AUTO 行$no 读不出 $s6 分$sc nl=$nlInk0")
        return Row(no, true, null, null, sc)
    }

    /** 名字行窗口里有多少个白点（跟 readNameNear 同一块框）：待机行 0，在途行两千往上 */
    private fun nameLineInk(g: Gray, cy: Int, redX0: Int, redX1: Int): Int {
        val redW = (redX1 - redX0 + 1).toFloat()
        if (redW < 40f) return 0
        val sc = redW / CELL_NORM
        val x0 = (redX0 - 16f * sc).toInt().coerceIn(0, g.w - 1)
        val x1 = (redX0 + 436f * sc).toInt().coerceIn(x0 + 1, g.w)
        val y0 = (cy + 62f * sc).toInt().coerceIn(0, g.h - 1)
        val y1 = (cy + 106f * sc).toInt().coerceIn(y0 + 1, g.h)
        var c = 0
        for (y in y0 until y1) {
            val base = y * g.w
            for (x in x0 until x1) {
                if ((g.d[base + x].toInt() and 0xFF) > 185) c++
            }
        }
        return c
    }

    /**
     * 格位路径的名字窗口 —— 用的还是**红条宽**这把尺子，跟时间格位同源。
     *
     * 实测基准（2160×1080、红条宽 148）：红条中心 y=254，名字行 y 324..351，
     * 名字 x 78..530，红条左边界 94。换算成相对量：
     *   纵向 cy+70 .. cy+97；横向 redX0-16 .. redX0+436。
     * 上下各留 8px 余量：readNameAt 自己会按笔画裁到真行，
     * 窗口窄了才会把字的上下截掉（截掉一半的「记」和「忆」分不开）。
     */
    private fun readNameNear(g: Gray, cy: Int, redX0: Int, redX1: Int, no: Int): NameHit {
        if (nameTpls.isEmpty() && areaTpls.isEmpty()) return NameHit(null, null, 0.0)
        val redW = (redX1 - redX0 + 1).toFloat()
        if (redW < 40f) return NameHit(null, null, 0.0)
        val sc = redW / CELL_NORM
        val x0 = (redX0 - 16f * sc).toInt().coerceIn(0, g.w - 2)
        val x1 = (redX0 + 436f * sc).toInt().coerceIn(x0 + 1, g.w)
        val y0 = (cy + 62f * sc).toInt().coerceIn(0, g.h - 2)
        val y1 = (cy + 106f * sc).toInt().coerceIn(y0 + 1, g.h)
        // 12-13 晚：MuMu 上「Python 同一帧算 0.86、App 算 0.65」，先确认框的是不是同一块。
        YzLog.d("YZ", "名字窗 行$no x$x0..$x1 y$y0..$y1 " +
            "sc=${"%.3f".format(sc)} 红条=$redX0..$redX1 cy=$cy")
        val hit = readNameAt(g, x0, x1, y0, y1, AREA_W * sc)
        // 快路径：整条认出来了就直接交差，不多花时间（好帧不受影响）。
        if (hit.code != null) return hit

        // 1.0.8b 补救：名字窗口左右各挪 1~2 个原像素再比一次，取最像的。
        // 挪出来的标「猜」—— Data 那边要两帧同编号才写。
        // 1.0.10b：只认出区域（code=null、area 有值）也往下走 —— 以前 area 一出就直接 return，
        //          手机帧窗口偏 1~2px 时 code 差一口气、区域却过线，就永远没机会挪这一下。
        var best: NameHit? = if (hit.area != null) hit.copy(guess = true) else null
        for (dx in intArrayOf(-2, -1, 1, 2)) {
            val sx0 = (x0 + dx).coerceIn(0, g.w - 2)
            val sx1 = (x1 + dx).coerceIn(sx0 + 1, g.w)
            val h2 = readNameAt(g, sx0, sx1, y0, y1, AREA_W * sc)
            if (h2.code == null && h2.area == null) continue
            val cur = best
            val better = cur == null ||
                (h2.code != null && cur.code == null) ||
                ((h2.code != null) == (cur.code != null) && h2.score > cur.score)
            if (better) best = h2.copy(guess = true)
        }
        if (best != null) return best

        // 认不出的那一条，把 App 眼里的这块图原样存下来。
        // 只为对账：Python 在同一张截图上能到 0.86、App 只有 0.65，差在「看到的像素」还是「算法」，
        // 存下来一眼就知道，不用再猜。
        dumpWindow(g, x0, x1, y0, y1, no)
        return hit
    }

    private fun dumpWindow(g: Gray, x0: Int, x1: Int, y0: Int, y1: Int, no: Int) {
        runCatching {
            val w = x1 - x0
            val h = y1 - y0
            if (w <= 0 || h <= 0) return
            val px = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val v = g.d[(y0 + y) * g.w + (x0 + x)].toInt() and 0xFF
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            val b = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            val d = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            java.io.FileOutputStream(java.io.File(d, "name_fail_$no.png")).use {
                b.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            b.recycle()
        }
    }

    /** 一行的时间串窗口：4 倍放大、横向模糊、Otsu 之后的二值图 */
    private class RowImg(
        val bin: ByteArray, val uw: Int, val uh: Int,
        val bh: Int, val wx0: Int, val rightInk: Int
    )

    private fun buildRowImg(g: Gray, cy: Int, bandH: Int, redX0: Int, redX1: Int, thAdd: Int = 0): RowImg? {
        val redW = redX1 - redX0 + 1
        if (redW < 40 || bandH < 10) return null
        val dy = max(6, (bandH * 0.70f).toInt())
        val y0 = (cy - dy).coerceAtLeast(0)
        val y1 = (cy + dy).coerceAtMost(g.h - 1)
        val bh = y1 - y0 + 1
        val wx0 = (redX1 + redW * 0.70f).toInt().coerceIn(0, g.w - 24)
        val wx1 = (redX1 + redW * 1.60f).toInt().coerceIn(wx0 + 24, g.w)
        val cw = wx1 - wx0
        val uw = cw * UP
        val uh = bh * UP

        val gv = scaleGray(g, wx0, y0, cw, bh, uw, uh)
        val soft = blur3(gv, uw, uh)
        // ⚠️ 2026-12-18（K60 3200×1440、玩家暗景趣）：第一行时间字压在中灰条上（底 ~90），
        //   下半窗又是纯黑（~4）→ Otsu 只比较「黑 vs 灰」把阈值打到 59，灰条整片算成墨、
        //   六个字糊成一坨 → 第一部队永远读不出（第 2~5 行底是深灰 ~30，不受影响）。
        //   字是白的（200+），阈值下限钉在「亮档 99 分位 × 0.55」（白字 255 → 140），
        //   逼刀口落在灰底与白字之间；正常帧原阈值 93~130，不受影响。
        val th = (maxOf(otsu(soft), brightFloor(soft)) + thAdd).coerceIn(1, 254)

        var right = 0
        val rx = (uw * 0.62f).toInt()
        for (y in 0 until uh) {
            val rb = y * uw
            for (x in rx until uw) if (soft[rb + x] > th) right++
        }

        val bin = ByteArray(uw * uh)
        for (i in soft.indices) bin[i] = (if (soft[i] > th) 255 else 0).toByte()
        return RowImg(bin, uw, uh, bh, wx0, right)
    }

    /** 双线性放大（跟老路径的 createScaledBitmap(true) 一个意思） */
    private fun scaleGray(g: Gray, x0: Int, y0: Int, cw: Int, ch: Int, uw: Int, uh: Int): IntArray {
        val out = IntArray(uw * uh)
        val fx = FloatArray(uw)
        val ix = IntArray(uw)
        val tx = FloatArray(uw)
        for (x in 0 until uw) {
            val f = ((x + 0.5f) / UP - 0.5f).coerceIn(0f, (cw - 1).toFloat())
            val i = f.toInt()
            ix[x] = i
            tx[x] = f - i
            fx[x] = f
        }
        for (y in 0 until uh) {
            val f = ((y + 0.5f) / UP - 0.5f).coerceIn(0f, (ch - 1).toFloat())
            val iy = y0 + f.toInt()
            val ty = f - f.toInt()
            val iy1 = (iy + 1).coerceAtMost(y0 + ch - 1)
            val rb = y * uw
            for (x in 0 until uw) {
                val a0 = iy * g.w + x0 + ix[x]
                val a1 = iy1 * g.w + x0 + ix[x]
                val b0 = iy * g.w + x0 + (ix[x] + 1).coerceAtMost(cw - 1)
                val b1 = iy1 * g.w + x0 + (ix[x] + 1).coerceAtMost(cw - 1)
                val v00 = (g.d[a0].toInt() and 0xFF).toFloat()
                val v01 = (g.d[b0].toInt() and 0xFF).toFloat()
                val v10 = (g.d[a1].toInt() and 0xFF).toFloat()
                val v11 = (g.d[b1].toInt() and 0xFF).toFloat()
                val top = v00 + (v01 - v00) * tx[x]
                val bot = v10 + (v11 - v10) * tx[x]
                out[rb + x] = (top + (bot - top) * ty).toInt()
            }
        }
        return out
    }

    /**
     * 扫一遍格位偏移，挑「认出格数最多、其次平均分最高」的位置。先粗扫再细扫。
     *
     * ⚠️ 2026-12-14 改：原来要求 `s != null`（六格全认出）才采纳。
     *   可平板那种「数字框整体偏 1~2px」的情况下，**每一档都有一格崩**、每档都是 null，
     *   bestScore 一直停在 -2，最后直接返回默认 0.812 —— 校准形同虚设，还锁死在错的格位上。
     *   现在改成：哪怕有格认不出，也按「认出几格 + 已比格的平均分」来挑。
     *   连 3 格都认不出，说明这行压根没数字、或者框整个劈了，才退回默认值。
     */
    private fun calibrateBase(g: Gray, cy: Int, bandH: Int, redX0: Int, redX1: Int): Float {
        val img = buildRowImg(g, cy, bandH, redX0, redX1) ?: return BASE_OFF
        val redW = redX1 - redX0 + 1
        var bestBase = BASE_OFF
        var bestN = -1
        var bestScore = -2.0
        fun probe(b: Float) {
            val (_, sc, n) = readCells(img, redW, redX1, b)
            // 先认得出几格，格数一样才比分数 —— 五格认清永远压过四格高分的
            if (n > bestN || (n == bestN && sc > bestScore)) {
                bestN = n
                bestScore = sc
                bestBase = b
            }
        }
        var b = 0.74f
        while (b <= 0.901f) {
            probe(b)
            b += 0.004f
        }
        // 细扫：0.004 一档太粗，六个格位一起挪 0.6px 就能把「5」和「6」挪到分不开
        val c = bestBase
        var f = c - 0.004f
        while (f <= c + 0.0041f) {
            probe(f)
            f += 0.001f
        }
        if (bestN < 3) return BASE_OFF
        return bestBase
    }

    /**
     * 按格位取六个数字。
     *
     * ⚠️ 2026-12-14 改：以前任何一格认不出就 `return Pair(null, sc)`，**整档作废**。
     *   于是 calibrateBase 拿不到「部分成功」的分：六格里只要有一格永远认不出，
     *   所有偏移档全被丢掉 → 返回默认 0.812 → 位置还偏 → 还是认不出，死结成环。
     *   现在一格崩了照样把剩下几格比完，返回「认出几格(n) + 已比格的平均分」。
     *   整行能不能用，仍然由 s == null 说了算，调用方逻辑一点没变。
     *
     * 分数从「最差那个」改成「平均」：位置偏时崩掉的那格分数极低，
     * 用最差分会把「其实更准」的档一起压死；平均分才反映整体对得准不准。
     */
    private fun readCells(img: RowImg, redW: Int, redX1: Int, base: Float): Triple<String?, Double, Int> {
        val sb = StringBuilder()
        var sum = 0.0
        var n = 0
        var bad = false
        val minH = max(6, (img.bh * UP * 0.30f).toInt())
        for (k in CELL_REL.indices) {
            val left = redX1 + redW * (base + CELL_REL[k] / CELL_NORM)
            val right = left + redW * (CELL_W / CELL_NORM)
            val a = ((left - img.wx0) * UP).roundToInt().coerceIn(0, img.uw - 2)
            val b = ((right - img.wx0) * UP).roundToInt().coerceIn(a + 1, img.uw)
            val q = pickCell(img.bin, img.uw, img.uh, a, b, minH)
            if (q == null) {
                bad = true
                continue
            }
            val cl = classify(q)
            val ch = cl.ch; val sc = cl.b1; val mg = cl.mg
            n++
            sum += sc
            // 1.0.12a：认得很准（≥0.90 且分差够）→ 把这一格的样本存进本机字库，下次更稳
            if (ch != '?' && sc >= 0.90 && mg >= CHAR_MARGIN) {
                runCatching { saveDigitTpl(ch, q, auto = true) }
            }
            if (ch == '?') {
                // 12-13 晚：MuMu 上两行读不出，只知道「最差分 0.88」，不知道是哪一格。
                // 这一行把格号、分、分差一起打出来 —— 补样本时直接照着它补，不用猜。
                bad = true
                YzLog.w("YZ", "CELL? 第${k + 1}格 分${"%.3f".format(sc)} " +
                    "差${"%.3f".format(mg)} base=${"%.3f".format(base)}")
                continue
            }
            sb.append(ch)
        }
        if (n == 0) return Triple(null, 0.0, 0)
        return Triple(if (bad) null else sb.toString(), sum / n, n)
    }

    /**
     * 1.0.8b 补救：快路径整行没读全时，每格在期望位置左右各挪 1~2 个原像素，
     * 每个位置认一次，挑最高的。挪出来的最高分会「虚高」，所以整行标「猜」，
     * 由 Data 那边两帧对上才写。
     *
     * 返回 [六位时间, 平均分, 猜出来的格数]；拼不出合法时间就返回 null。
     */
    private fun rescueTime(img: RowImg, redW: Int, redX1: Int, base: Float): Triple<String, Double, Int>? {
        val minH = max(6, (img.bh * UP * 0.30f).toInt())
        val sb = StringBuilder()
        var sum = 0.0
        var guessed = 0
        for (k in CELL_REL.indices) {
            val left = redX1 + redW * (base + CELL_REL[k] / CELL_NORM)
            val right = left + redW * (CELL_W / CELL_NORM)
            val a0 = ((left - img.wx0) * UP).roundToInt()
            val b0 = ((right - img.wx0) * UP).roundToInt()
            var chOver = '?'; var scOver = -1.0
            var chGuess = '?'; var scGuess = -1.0
            for (dx in -2..2) {
                val a = (a0 + dx * UP).coerceIn(0, img.uw - 2)
                val b = (b0 + dx * UP).coerceIn(a + 1, img.uw)
                val q = pickCell(img.bin, img.uw, img.uh, a, b, minH) ?: continue
                val cl = classify(q)
                if (cl.ch != '?') {
                    if (cl.b1 > scOver) { scOver = cl.b1; chOver = cl.ch }
                } else if (cl.best != '?' && cl.b1 > scGuess) {
                    scGuess = cl.b1; chGuess = cl.best
                }
            }
            if (chOver != '?') {
                sb.append(chOver); sum += scOver
            } else if (chGuess != '?') {
                sb.append(chGuess); sum += scGuess; guessed++
            } else {
                return null
            }
        }
        val s = sb.toString()
        if (s.length != 6) return null
        val hh = s.substring(0, 2).toInt()
        val mm = s.substring(2, 4).toInt()
        val ss = s.substring(4, 6).toInt()
        if (hh > 23 || mm > 59 || ss > 59) return null
        return Triple(s, sum / 6.0, guessed)
    }

    /** 一格之内先切掉空列、只留笔画最多的那一段，再取包围盒归一化 */
    private fun pickCell(bin: ByteArray, uw: Int, uh: Int, a: Int, b: Int, minH: Int): ByteArray? {
        val w = b - a
        if (w < 3) return null
        val prof = IntArray(w)
        for (y in 0 until uh) {
            val rb = y * uw
            for (x in 0 until w) if (bin[rb + a + x].toInt() != 0) prof[x]++
        }
        var bestA = -1
        var bestB = -1
        var bestSum = -1
        var st = -1
        var gap = 0
        for (i in 0 until w) {
            if (prof[i] > 0) {
                if (st < 0) st = i
                gap = 0
            } else if (st >= 0) {
                gap++
                if (gap >= 4) {
                    var sum = 0
                    for (k in st until i - gap + 1) sum += prof[k]
                    if (sum > bestSum) {
                        bestSum = sum; bestA = st; bestB = i - gap
                    }
                    st = -1; gap = 0
                }
            }
        }
        if (st >= 0) {
            var sum = 0
            for (k in st until w) sum += prof[k]
            if (sum > bestSum) {
                bestSum = sum; bestA = st; bestB = w - 1
            }
        }
        if (bestA < 0 || bestB < bestA) return null

        var bx0 = Int.MAX_VALUE
        var bx1 = -1
        var by0 = Int.MAX_VALUE
        var by1 = -1
        for (y in 0 until uh) for (x in bestA..bestB) {
            if (bin[y * uw + a + x].toInt() != 0) {
                if (x < bx0) bx0 = x
                if (x > bx1) bx1 = x
                if (y < by0) by0 = y
                if (y > by1) by1 = y
            }
        }
        if (bx1 < 0) return null
        if (by1 - by0 + 1 < minH) return null
        return resample(bin, uw, a + bx0, by0, bx1 - bx0 + 1, by1 - by0 + 1)
    }

    /**
     * 名字行窗口里有多少个白像素。
     * 待机那行实测 0（第二行本来就空着），派出去了的行 1500 往上。
     * 只用来分「在家」和「没读到」，不参与具体是哪条远征的判断。
     */
    private fun nameInk(g: Gray, y0: Int, sx: Float, sy: Float): Int {
        val x0 = (NAME_X0 * sx).toInt().coerceIn(0, g.w - 1)
        val x1 = (NAME_X1 * sx).toInt().coerceIn(x0 + 1, g.w)
        val ny0 = (y0 + NAME_Y0 * sy).toInt().coerceIn(0, g.h - 1)
        val ny1 = (y0 + NAME_Y1 * sy).toInt().coerceIn(ny0 + 1, g.h)
        var c = 0
        for (y in ny0 until ny1) {
            val base = y * g.w
            for (x in x0 until x1) {
                if ((g.d[base + x].toInt() and 0xFF) > 185) c++
            }
        }
        return c
    }

    /**
     * 读名字行：「第三 织丰记忆 美浓国决战」那一行。
     *
     * 为什么读这一行而不是上面那行编号（三一 / 四二）：编号那行被红标签压掉了上半截，
     * 放大 6 倍只剩底下两三笔，物理上读不出来。名字这行是完整的白字，28 像素高。
     *
     * 两级：
     *   1) 整行比 —— 认到具体远征（C1），拿到全部数据
     *   2) 整行不行就只认左边「XX的记忆」—— 至少知道是哪个区域（区域模板从整行模板里切出来的）
     */
    private fun readName(g: Gray, y0: Int, sx: Float, sy: Float): NameHit {
        if (nameTpls.isEmpty() && areaTpls.isEmpty()) return NameHit(null, null, 0.0)
        val x0 = (NAME_X0 * sx).toInt().coerceIn(0, g.w - 1)
        val x1 = (NAME_X1 * sx).toInt().coerceIn(x0 + 1, g.w)
        val ny0 = (y0 + NAME_Y0 * sy).toInt().coerceIn(0, g.h - 1)
        val ny1 = (y0 + NAME_Y1 * sy).toInt().coerceIn(ny0 + 1, g.h)
        return readNameAt(g, x0, x1, ny0, ny1, AREA_W * sx)
    }

    /**
     * 名字行的读取本体 —— 只认一个矩形，不关心坐标是怎么算出来的。
     *
     * ⚠️ 2026-12-13 晚拆出来的原因：老路径（2160×1080）用屏幕比例算窗口，
     *    格位路径（其它分辨率）根本**没有调名字识别**，所以 MuMu 上
     *    时间读得全对、地名却一直是空的（APPLY 里 T1=远征进行中[]）。
     *    拆成「算窗口」和「认字」两件事，两条路才能共用同一套模板。
     */
    private fun readNameAt(g: Gray, x0: Int, x1: Int, ny0: Int, ny1: Int, areaW: Float): NameHit {
        if (nameTpls.isEmpty() && areaTpls.isEmpty()) return NameHit(null, null, 0.0)
        if (x1 - x0 < 60 || ny1 - ny0 < 12) return NameHit(null, null, 0.0)

        val w = x1 - x0
        val h = ny1 - ny0

        // 1.0.10b：同一行用几个二值化阈值各认一遍，取「过线的里面分最高的」。
        // 定死 185 时，白字边上的灰像素算不算笔画全看这一帧的亮暗；同一行换个阈值分数能差 0.09
        // （华为 Pura 70 帧：D4 在 185 是 0.828、170 是 0.919；MuMu 2760×1256 上 E2 从 0.807 抬到 0.886）。
        // 过线条件（0.60＋0.12 分差）一点没松，只是把「阈值选得不巧」的冤枉丢掉。
        var bestCode: NameHit? = null
        var bestArea: NameHit? = null
        var bestFail: NameHit? = null

        for (thr in NAME_THRS) {
            val b = ByteArray(w * h)
            val colOn = IntArray(w)
            for (y in 0 until h) for (x in 0 until w) {
                val v = g.d[(ny0 + y) * g.w + (x0 + x)].toInt() and 0xFF
                if (v > thr) {
                    b[y * w + x] = 255.toByte()
                    colOn[x]++
                }
            }

            // 整行当一个整体：第一个有笔画的列 → 最后一个。
            // 老代码按 20px 间隙断开、只取「最长的一簇」——可「维新的记忆」和地名之间
            // 实测隔了 25px，整行被劈成两截：有时拿前半截、有时拿后半截，
            // 还有时拿右边那块按钮白底。名字一直认不准，根子就在这一句。
            var bi0 = -1
            var bi1 = -1
            for (x in 0 until w) {
                if (colOn[x] < 2) continue
                if (bi0 < 0) bi0 = x
                bi1 = x
            }
            if (bi1 < 0) continue
            val bw = bi1 - bi0 + 1

            // 行聚类
            var yr0 = h
            var yr1 = -1
            for (y in 0 until h) {
                var c = 0
                for (x in bi0..bi1) if (b[y * w + x].toInt() != 0) c++
                if (c >= 2) {
                    if (y < yr0) yr0 = y
                    if (y > yr1) yr1 = y
                }
            }
            if (yr1 < 0) continue
            val bh = yr1 - yr0 + 1
            if (bw < 60 || bh < 12) continue

            // ① 整行
            val q = stretch(b, w, bi0, yr0, bw, bh, NAM_W, NAM_H)
            val (code, sc, mg) = bestMatch(q, nameTpls)
            if (code != null && sc >= NAME_MIN && mg >= NAME_MARGIN) {
                if (bestCode == null || sc > bestCode.score) {
                    val chapter = YZ_TABLE[code]?.m ?: ""
                    val area = AREA_NAMES.entries.firstOrNull { chapter.contains(it.value) }?.value
                    bestCode = NameHit(code, area, sc, q)
                }
                continue
            }

            // ② 退一级：只认「XX的记忆」，宽度实测 104~106
            //    区域认出来也只算「知道大概在哪」——具体哪条还得用户点一下，
            //    所以这里也要把图带回去当模板来源。
            if (areaTpls.isNotEmpty()) {
                val aw = areaW.toInt().coerceIn(20, bw)
                val qa = stretch(b, w, bi0, yr0, aw, bh, NAM_W, NAM_H)
                val (aid, s2, _) = bestMatch(qa, areaTpls)
                if (aid != null && s2 >= AREA_MIN) {
                    if (bestArea == null || s2 > bestArea.score) {
                        bestArea = NameHit(null, AREA_NAMES[aid], s2, q)
                    }
                    continue
                }
            }
            if (bestFail == null || sc > bestFail.score) bestFail = NameHit(null, null, sc, q)
        }

        val bc = bestCode
        if (bc != null) {
            // 认得很准的样本自己存一条：这台机器的笔画粗细、亮度，下次直接照它比。
            // 换设备 / 换系统不用再等人补模板 —— 门槛 0.90 以上才存，错的不收。
            if (bc.score >= 0.90 && autoSaved.add(bc.code!!)) {
                runCatching {
                    writePatch(java.io.File(localDir("name_rows"), "${bc.code}_auto.png"), bc.patch!!)
                }
            }
            return bc
        }
        val ba = bestArea
        if (ba != null) return ba
        return bestFail ?: NameHit(null, null, 0.0)
    }

    /** 时间区 → 六位数字（读不出的位是 ?） */
    private fun validClock(s: String?): Boolean {
        if (s == null || s.length != 6 || !s.all { it.isDigit() }) return false
        val hh = s.substring(0, 2).toInt()
        val mm = s.substring(2, 4).toInt()
        val ss = s.substring(4, 6).toInt()
        return hh <= 23 && mm <= 59 && ss <= 59
    }

    /**
     * 1.0.12a：玩家对着截图填了标准答案 → 用这一帧学模板。
     *   clock = 那一队这一帧的剩余时间（HH:MM:SS 六位），code = 地名编号（可空）。
     *   数字：按六格切出来，各存成「这台机的数字样本」（digit_rows）；
     *   名字：整行名字切出来，存成 name_rows/<code>.png。
     * 只会在截图本来就是这个分辨率/面板时成功；返回是否学进了至少一样。
     */
    fun learnFromShot(bmp: Bitmap, no: Int, clock: String?, code: String?): List<String> {
        val out = ArrayList<String>()
        if (no !in 1..5) return out
        val g = grayOf(bmp)
        val rg = findRedGeom(bmp) ?: return out
        val i = no - 1
        if (!rg.real[i]) return out
        val cy = rg.centers[i]
        val redW = rg.x1 - rg.x0 + 1
        if (validClock(clock)) {
            val base = calibrateBase(g, cy, rg.h, rg.x0, rg.x1)
            val img = buildRowImg(g, cy, rg.h, rg.x0, rg.x1)
            if (img != null) {
                val minH = max(6, (img.bh * UP * 0.30f).toInt())
                for (k in CELL_REL.indices) {
                    val left = rg.x1 + redW * (base + CELL_REL[k] / CELL_NORM)
                    val right = left + redW * (CELL_W / CELL_NORM)
                    val a = ((left - img.wx0) * UP).roundToInt().coerceIn(0, img.uw - 2)
                    val b = ((right - img.wx0) * UP).roundToInt().coerceIn(a + 1, img.uw)
                    val q = pickCell(img.bin, img.uw, img.uh, a, b, minH) ?: continue
                    val nm = saveDigitTpl(clock!![k], q, auto = false)
                    if (nm != null) out.add("digit_rows/$nm")
                }
            }
        }
        if (!code.isNullOrBlank()) {
            val patch = namePatchFromFrame(g, cy, rg.x0, rg.x1, code!!)
            if (patch != null && saveNameTpl(code, patch)) out.add("name_rows/$code.png")
        }
        return out
    }

    // ---- 1.0.12j：样本管理（样本页看 / 删本机学到的数字与地名样本） ----

    /** 一条本机样本；rel＝相对 localDir 的路径（如 digit_rows/7_1735…_m.png） */
    data class SampleFile(
        val dir: String, val name: String, val key: String,
        val auto: Boolean, val early: Boolean, val at: Long
    ) {
        val rel: String get() = "$dir/$name"
    }

    /** 扫本机学到的样本：digit_rows/<数字>_<ts>[_m|_a].png、name_rows/<编号>[_auto].png；内置 assets 不算 */
    fun localSampleList(): List<SampleFile> {
        val out = ArrayList<SampleFile>()
        for (f in localDir("digit_rows").listFiles() ?: emptyArray()) {
            if (!f.name.endsWith(".png")) continue
            val base = f.name.removeSuffix(".png")
            val key = base.substringBefore('_')
            if (key.isEmpty() || !key[0].isDigit()) continue
            val auto = base.endsWith("_a")
            val early = !auto && !base.endsWith("_m")
            val at = base.substringAfter('_', "").substringBefore('_').toLongOrNull() ?: f.lastModified()
            out.add(SampleFile("digit_rows", f.name, key, auto, early, at))
        }
        for (f in localDir("name_rows").listFiles() ?: emptyArray()) {
            if (!f.name.endsWith(".png")) continue
            val base = f.name.removeSuffix(".png")
            val auto = base.endsWith("_auto")
            val key = if (auto) base.removeSuffix("_auto") else base
            out.add(SampleFile("name_rows", f.name, key, auto, false, f.lastModified()))
        }
        return out.sortedWith(
            compareBy<SampleFile>({ if (it.dir == "digit_rows") 0 else 1 }, { it.key }, { it.at })
        )
    }

    /** 删掉指定的本机样本（rel 形如 digit_rows/… 或 name_rows/…）；删完立刻重读内存模板；回删掉几条 */
    fun deleteSamples(rels: Collection<String>): Int {
        var n = 0
        for (rel in rels) {
            val cut = rel.indexOf('/')
            if (cut <= 0) continue
            val f = java.io.File(localDir(rel.substring(0, cut)), rel.substring(cut + 1))
            if (f.exists() && f.delete()) n++
        }
        if (n > 0) {
            digitAutoCount.clear()
            reloadAll()
        }
        return n
    }

    /** 清掉本机学的「自动样本」：digit_rows 里 _a 结尾的 ＋ name_rows 里 _auto 结尾的；手动教的不动 */
    fun deleteAllAutoSamples(): Int =
        deleteSamples(localSampleList().filter { it.auto }.map { it.rel })

    /** 清掉全部本机样本：自己学 / 自己教的全删；内置 assets 模板不动 */
    fun deleteAllLocalSamples(): Int =
        deleteSamples(localSampleList().map { it.rel })

    /** 删完样本 / 改完模板后重读内存（不重读的话本进程还拿旧模板比对） */
    fun reloadAll() {
        loadTemplates()
        loadNameTemplates()
    }

    /** 从一帧里切出这一行名字的归一化图（160×11）：几档阈值里挑跟该编号现有模板最像的那一档 */
    private fun namePatchFromFrame(g: Gray, cy: Int, redX0: Int, redX1: Int, code: String): ByteArray? {
        val redW = (redX1 - redX0 + 1).toFloat()
        if (redW < 40f) return null
        val sc = redW / CELL_NORM
        val x0 = (redX0 - 16f * sc).toInt().coerceIn(0, g.w - 2)
        val x1 = (redX0 + 436f * sc).toInt().coerceIn(x0 + 1, g.w)
        val y0 = (cy + 62f * sc).toInt().coerceIn(0, g.h - 2)
        val y1 = (cy + 106f * sc).toInt().coerceIn(y0 + 1, g.h)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 60 || h < 12) return null
        var best: ByteArray? = null
        var bestSc = -1.0
        for (thr in NAME_THRS) {
            val b = ByteArray(w * h)
            val colOn = IntArray(w)
            for (y in 0 until h) for (x in 0 until w) {
                val v = g.d[(y0 + y) * g.w + (x0 + x)].toInt() and 0xFF
                if (v > thr) {
                    b[y * w + x] = 255.toByte()
                    colOn[x]++
                }
            }
            var bi0 = -1
            var bi1 = -1
            for (x in 0 until w) {
                if (colOn[x] < 2) continue
                if (bi0 < 0) bi0 = x
                bi1 = x
            }
            if (bi1 < 0) continue
            val bw = bi1 - bi0 + 1
            var yr0 = h
            var yr1 = -1
            for (y in 0 until h) {
                var c = 0
                for (x in bi0..bi1) if (b[y * w + x].toInt() != 0) c++
                if (c >= 2) {
                    if (y < yr0) yr0 = y
                    if (y > yr1) yr1 = y
                }
            }
            if (yr1 < 0) continue
            val bh = yr1 - yr0 + 1
            if (bw < 60 || bh < 12) continue
            val q = stretch(b, w, bi0, yr0, bw, bh, NAM_W, NAM_H)
            val same = nameTpls.filter { it.id == code }
            val s2 = if (same.isEmpty()) 0.0 else same.maxOf { ncc0(q, it.v) }
            if (s2 > bestSc) {
                bestSc = s2
                best = q
            }
        }
        return best
    }

    private fun readTime(bmp: Bitmap, a0: Int, yy0: Int, bw: Int, bh: Int, sx: Float): Pair<String, Double> {
        val roi = Bitmap.createBitmap(bmp, a0, yy0, bw, bh)
        val uw = bw * UP
        val uh = bh * UP
        val up = Bitmap.createScaledBitmap(roi, uw, uh, true)
        val px = IntArray(uw * uh)
        up.getPixels(px, 0, uw, 0, 0, uw, uh)
        val gv = IntArray(uw * uh)
        for (i in px.indices) {
            val c = px[i]
            gv[i] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        val soft = blur3(gv, uw, uh)
        // 1.0.12t：第一行数字压在顶部灰绿横条上（中灰底 ~90）→ Otsu 阈值被打到 63，整格全白、六位全废。
        //   跟 buildRowImg（12-18）同一招：亮档 99 分位×0.55 兜底（白字 → ~137），刀口落回灰底与白字之间；
        //   其他行 otsu 本来就更高，不受影响。
        val th = maxOf(otsu(soft), brightFloor(soft))
        val bin = ByteArray(uw * uh)
        for (i in soft.indices) bin[i] = (if (soft[i] > th) 255 else 0).toByte()

        val sb = StringBuilder()
        val dbg = StringBuilder()
        var worst = 1.0
        for ((idx, cell) in TIME_CELLS.withIndex()) {
            val x0 = (cell[0] * sx * UP).roundToInt().coerceIn(0, uw - 1)
            val x1 = (cell[1] * sx * UP).roundToInt().coerceIn(x0 + 1, uw)
            // 先按「连续 ≥4 列没有笔画」切段，只留像素最多的那一段。
            // 为什么：下一个字的笔尖偶尔会越界钻进这一格 —— 图5 第三队 14:59:37 的「1」
            // 右下角就挂了一小块「4」的笔尖，包围盒从 41px 被撑到 52px，
            // 分数从 0.99 掉到 0.39，整格弃权。字形没变，是框错了。
            val colCnt = IntArray(x1 - x0)
            for (y in 0 until uh) for (x in x0 until x1) {
                if (bin[y * uw + x].toInt() != 0) colCnt[x - x0]++
            }
            var segA = -1
            var segSum = 0
            var gap = 0
            var bestA = -1
            var bestB = -1
            var bestSum = -1
            for (i in colCnt.indices) {
                if (colCnt[i] > 0) {
                    if (segA < 0) { segA = i; segSum = 0 }
                    segSum += colCnt[i]
                    gap = 0
                } else if (segA >= 0) {
                    gap++
                    if (gap >= 4) {
                        if (segSum > bestSum) { bestSum = segSum; bestA = segA; bestB = i - gap }
                        segA = -1
                        gap = 0
                    }
                }
            }
            if (segA >= 0 && segSum > bestSum) { bestA = segA; bestB = colCnt.size - 1 }
            if (bestA < 0) {
                sb.append('?'); worst = 0.0; continue
            }
            var bx0 = uw; var bx1 = -1; var by0 = uh; var by1 = -1
            for (y in 0 until uh) for (i in bestA..bestB) {
                val x = x0 + i
                if (bin[y * uw + x].toInt() != 0) {
                    if (x < bx0) bx0 = x; if (x > bx1) bx1 = x
                    if (y < by0) by0 = y; if (y > by1) by1 = y
                }
            }
            if (bx1 < 0 || (by1 - by0 + 1) < (DIGIT_H_MIN * UP * 0.8f).toInt()) {
                sb.append('?'); dbg.append("[空]"); worst = 0.0; continue
            }
            val cw = bx1 - bx0 + 1
            val chh = by1 - by0 + 1
            val q = resample(bin, uw, bx0, by0, cw, chh)
            val cl = classify(q)
            val ch = cl.ch; val sc = cl.b1; val mg = cl.mg
            dbg.append("%c%.2f/%.2f ".format(ch, sc, mg))
            if (ch == '?' || idx >= 6) {
                sb.append('?')
                worst = 0.0
            } else {
                sb.append(ch)
                if (sc < worst) worst = sc
            }
            if (ch == '?') worst = 0.0
        }
        // 只在读不全的时候打一行日志：哪一位、分数多少、分差多少
        if (sb.contains('?')) YzLog.w("YZ", "TIME? $sb = $dbg")
        return sb.toString() to worst
    }

    /** 一格数字的判定：ch='?' 表示没过线；best 是最像的那个字（没过线也带着，补救时当「猜」用） */
    private class Cls(val ch: Char, val best: Char, val b1: Double, val mg: Double)

    private fun classify(q: ByteArray): Cls {
        if (tpls.isEmpty()) return Cls('?', '?', 0.0, 0.0)
        // 同一个数字有好几张模板（0 有 10 张），分差要拿「不同的字」去比，
        // 不然 0 自己跟自己比，分差 0.02，永远过不了门槛 —— 12-09 踩过。
        val per = DoubleArray(10) { -1.0 }
        for (t in tpls) {
            val i = t.ch - '0'
            if (i !in 0..9) continue
            val s = ncc(q, t.v)
            if (s > per[i]) per[i] = s
        }
        var b1 = -2.0; var b2 = -2.0; var c1 = '?'; var c2 = '?'
        for (i in 0..9) {
            val s = per[i]
            if (s < -1.0) continue
            if (s > b1) { b2 = b1; c2 = c1; b1 = s; c1 = ('0' + i) }
            else if (s > b2) { b2 = s; c2 = ('0' + i) }
        }
        val mg = b1 - b2
        // 1.0.12r：余量很大（≥0.25）时分数放宽到 0.76（E3 末位「1」0.759/余量 0.33 原被 0.82 挡掉）
        val okScore = b1 >= CHAR_MIN || (b1 >= CHAR_MIN_LOOSE && mg >= CHAR_MARGIN_WIDE)
        if (!okScore || mg < CHAR_MARGIN) {
            YzLog.w("YZ", "CHAR? 最像$c1 %.3f，其次$c2 %.3f".format(b1, b2))
            return Cls('?', c1, b1, mg)
        }
        return Cls(c1, c1, b1, mg)
    }

    // ---------- 1.0.12k：天守阁右栏数字用 ----------

    /** 单字比对结果：ch='?' 表示没过门槛；best 是最像的数字；score 最高分；margin 与第二名分差 */
    data class DigitScore(val ch: Char, val best: Char, val score: Double, val margin: Double)

    /**
     * 跟 classify 同一套 tpls（内置 panel_digits ＋ 本机 digit_rows），
     * 只是门槛由调用方给 —— 右栏字号不同，门槛单独调（TenshuReader.DIGIT_TH）。
     * 右栏只认、不往字库写样本。
     */
    fun classifyDigit(q: ByteArray, minScore: Double, minMargin: Double): DigitScore {
        if (tpls.isEmpty()) return DigitScore('?', '?', 0.0, 0.0)
        val per = digitScores(q)
        var b1 = -2.0; var b2 = -2.0; var c1 = '?'; var c2 = '?'
        for (i in 0..9) {
            val s = per[i]
            if (s < -1.0) continue
            if (s > b1) { b2 = b1; c2 = c1; b1 = s; c1 = ('0' + i) }
            else if (s > b2) { b2 = s; c2 = ('0' + i) }
        }
        val mg = b1 - b2
        return if (b1 >= minScore && mg >= minMargin) DigitScore(c1, c1, b1, mg)
        else DigitScore('?', c1, b1, mg)
    }

    /** 每个数字的最高分（诊断用；-1 表示没有该数字的模板） */
    fun digitScores(q: ByteArray): DoubleArray {
        val per = DoubleArray(10) { -1.0 }
        if (q.size != PW * PH) return per
        for (t in tpls) {
            val i = t.ch - '0'
            if (i !in 0..9) continue
            val s = ncc0(q, t.v)
            if (s > per[i]) per[i] = s
        }
        return per
    }

    private fun blur3(src: IntArray, w: Int, h: Int): IntArray {
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            val a = src[y * w + (x - 1).coerceAtLeast(0)]
            val b = src[y * w + x]
            val c = src[y * w + (x + 1).coerceAtMost(w - 1)]
            tmp[y * w + x] = (a + b + b + c + 2) / 4
        }
        for (y in 0 until h) for (x in 0 until w) {
            val a = tmp[(y - 1).coerceAtLeast(0) * w + x]
            val b = tmp[y * w + x]
            val c = tmp[(y + 1).coerceAtMost(h - 1) * w + x]
            out[y * w + x] = (a + b + b + c + 2) / 4
        }
        return out
    }

    private fun otsu(v: IntArray): Int {
        val hist = IntArray(256)
        for (x in v) hist[x.coerceIn(0, 255)]++
        var sum = 0.0
        for (t in 0..255) sum += t.toDouble() * hist[t]
        var sumB = 0.0
        var wB = 0
        var best = -1.0
        var th = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = v.size - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; th = t }
        }
        return th
    }

    /** 亮档 99 分位 × 0.55：给 Otsu 的阈值兜底（白字被中灰底夹住时用），白字 255 → 140 */
    private fun brightFloor(v: IntArray): Int {
        val hist = IntArray(256)
        for (x in v) hist[x.coerceIn(0, 255)]++
        val need = max(1, v.size / 100)
        var acc = 0
        for (t in 255 downTo 0) {
            acc += hist[t]
            if (acc >= need) return (t * 0.55f).toInt()
        }
        return 0
    }

    private fun ncc0(a: ByteArray, b: ByteArray): Double {
        val n = a.size.toDouble()
        var sa = 0.0; var sb = 0.0
        for (i in a.indices) { sa += a[i].toInt() and 0xFF; sb += b[i].toInt() and 0xFF }
        val ma = sa / n; val mb = sb / n
        var num = 0.0; var da = 0.0; var db = 0.0
        for (i in a.indices) {
            val x = (a[i].toInt() and 0xFF) - ma
            val y = (b[i].toInt() and 0xFF) - mb
            num += x * y; da += x * x; db += y * y
        }
        val d = Math.sqrt(da * db)
        return if (d < 1e-6) 0.0 else num / d
    }

    fun ncc(a: ByteArray, b: ByteArray): Double = ncc0(a, b)
}

/**
 * 全局就一个识别器。
 *
 * 为什么必须共用：用户在详情页点了一次「这队去哪」，那条模板是当场存下的，
 * 采集服务手里那份必须跟着换 —— 各 new 一个的话，服务还在用旧模板，
 * 要等它重启才认得出来（而他根本不会去重启）。
 *
 * nameTpls 是「整个 List 换掉」，不是原地改，所以服务线程读到旧的那份也不会崩，
 * 最多晚一帧生效。
 */
object Panels {
    @Volatile private var inst: PanelReader? = null

    fun of(ctx: Context): PanelReader =
        inst ?: synchronized(this) {
            inst ?: PanelReader(ctx.applicationContext).also { inst = it }
        }
}
