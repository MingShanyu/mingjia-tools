package com.xiaozhou.yuanzheng

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

/**
 * 鸣家攻略：把 14_鸣家攻略 里的原稿直接读出来给玩家看。
 *
 *   · 目录页：01 我们的初衷 / 02 需要的权限 / 03 使用教程 / 04 版本日志 / 05 后续更新（顺序＝文件名编号）
 *   · 文章页：把 md 原稿自己解析 —— 标题、**粗体**、[[跳转]]、![[图]]、表格、列表
 *   · 图在 assets/guide/img/（原名，不重命名）；点一下能放大
 *   · 原稿改了 → 双击「同步攻略到APP.bat」→ 重新编译才会进包
 */

data class GuideDoc(val no: String, val file: String, val title: String, val hidden: Boolean = false)

val GuideDocs = listOf(
    // 1.0.13：文件编号 00 → 赞助信排目录第一篇、公开显示（不再藏在《更新发布地》的卡片里）
    GuideDoc("00", "00_写给愿意赞助的人的一封信.md", "写给愿意赞助的人的一封信"),
    GuideDoc("01", "1_我们的初衷.md", "我们的初衷"),
    GuideDoc("02", "2_需要的权限.md", "需要的权限"),
    GuideDoc("03", "3_鸣家工具屋使用教程.md", "使用教程"),
    GuideDoc("04", "4_版本日志.md", "版本日志"),
    GuideDoc("05", "5_后续更新.md", "后续更新"),
    GuideDoc("06", "6_认不出地名怎么办.md", "认不出地名"),
    GuideDoc("07", "7_如何自学习识别.md", "如何自学习识别"),
    GuideDoc("08", "8_如何自校准字库_少数读不全时.md", "如何自校准字库"),
    GuideDoc("09", "9_更新发布地.md", "更新发布地"),
    GuideDoc("10", "10_MUMU模拟器上注意点？.md", "MuMu 模拟器注意点"),
    GuideDoc("11", "11_关于驻地与副官.md", "关于驻地与副官"),
    // 12-28：赞助信里的 [[快速寻找我]]、[[快速赞助通道]] —— 藏在 16_赞助内容页，不进目录，从正文链接／副官页「赞助我们」进
    GuideDoc("--", "快速寻找我.md", "快速寻找我", hidden = true),
    GuideDoc("--", "快速赞助通道.md", "快速赞助通道", hidden = true),
    GuideDoc("--", "想要赞助的初衷.md", "想要赞助的初衷", hidden = true),
)

private fun guideRead(ctx: Context, file: String): String =
    runCatching { ctx.assets.open("guide/$file").bufferedReader().use { it.readText() } }
        .getOrDefault("")

/** 原稿第一行的「副标题：“……”」，目录卡片和文章顶上都用它 */
private fun guideSubtitle(src: String): String {
    val line = src.replace("\uFEFF", "").split("\n").map { it.trim() }
        .firstOrNull { it.startsWith("副标题") } ?: return ""
    return line.removePrefix("副标题").trimStart('：', ':', ' ', '　').trim().trim('“', '”', '"')
}

// ─────────────────────────────────────────────────────────
// 字号：两页共用一档，底部「− Aa ＋」，选完记在手机里
// ─────────────────────────────────────────────────────────
private val GUIDE_FONT_SCALES = listOf(0.85f, 1.0f, 1.15f, 1.3f, 1.45f)
private val GUIDE_FONT_LABELS = listOf("小", "标准", "大", "更大", "最大")

@Composable
private fun GuideFontFrame(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var step by remember { mutableStateOf(prefs.guideFontStep) }
    val base = LocalDensity.current
    Box(Modifier.fillMaxSize()) {
        // 只放大 sp（字和行高），dp 和图片不跟着变
        CompositionLocalProvider(
            LocalDensity provides Density(base.density, base.fontScale * GUIDE_FONT_SCALES[step])
        ) { content() }
        GuideFontBar(
            step = step,
            onChange = { step = it; prefs.guideFontStep = it },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun GuideFontBar(step: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(bottom = 16.dp)
            .navigationBarsPadding()
            .background(CARD, RoundedCornerShape(999.dp))
            .border(1.dp, STROKE, RoundedCornerShape(999.dp))
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(40.dp).fillMaxHeight().clickable(enabled = step > 0) { onChange(step - 1) },
            contentAlignment = Alignment.Center
        ) {
            Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                color = if (step > 0) BLUE else FAINT)
        }
        Text(
            "Aa ${GUIDE_FONT_LABELS[step]}",
            fontSize = 13.sp, color = DIM, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 56.dp)
        )
        Box(
            Modifier.width(40.dp).fillMaxHeight()
                .clickable(enabled = step < GUIDE_FONT_SCALES.lastIndex) { onChange(step + 1) },
            contentAlignment = Alignment.Center
        ) {
            Text("+", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = if (step < GUIDE_FONT_SCALES.lastIndex) BLUE else FAINT)
        }
    }
}

// ─────────────────────────────────────────────────────────
// 目录页
// ─────────────────────────────────────────────────────────
@Composable
fun GuideScreen(onBack: () -> Unit, onOpen: (Int) -> Unit) =
    GuideFontFrame { GuideDirectory(onBack, onOpen) }

@Composable
private fun GuideDirectory(onBack: () -> Unit, onOpen: (Int) -> Unit) {
    val ctx = LocalContext.current
    val subs = remember { GuideDocs.map { d -> guideSubtitle(guideRead(ctx, d.file)) } }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp

        Column(
            Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(20.dp))

            Row(
                Modifier.clickable { onBack() }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("返回", fontSize = 16.sp, color = DIM)
            }

            Spacer(Modifier.height(6.dp))
            Text("鸣家攻略", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TXT)
            Spacer(Modifier.height(4.dp))
            Text("鸣和墨写的教程和说明", fontSize = 14.sp, color = DIM)

            Spacer(Modifier.height(18.dp))

            GuideDocs.forEachIndexed { idx, d ->
                if (d.hidden) return@forEachIndexed
                Row(
                    Modifier.fillMaxWidth()
                        .background(CARD, RoundedCornerShape(14.dp))
                        .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                        .clickable { onOpen(idx) }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.width(30.dp).height(30.dp)
                            .background(Color(0xFFE9EFFB), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(d.no, fontSize = 12.sp, color = BLUE, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TXT)
                        if (subs[idx].isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(subs[idx], fontSize = 14.sp, color = DIM, lineHeight = 20.sp)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("›", fontSize = 18.sp, color = FAINT)
                }
                Spacer(Modifier.height(10.dp))
            }

            Spacer(Modifier.height(92.dp))
        }
    }
}

// ─────────────────────────────────────────────────────────
// 文章页
// ─────────────────────────────────────────────────────────
@Composable
fun GuideDocScreen(docIndex: Int, onBack: () -> Unit, onOpen: (Int) -> Unit) =
    GuideFontFrame { GuideDoc(docIndex, onBack, onOpen) }

@Composable
private fun GuideDoc(docIndex: Int, onBack: () -> Unit, onOpen: (Int) -> Unit) {
    val ctx = LocalContext.current
    val doc = GuideDocs.getOrNull(docIndex) ?: return
    val blocks = remember(docIndex) { GuideParse.parse(guideRead(ctx, doc.file)) }
    // 换篇目（点卡片／点《链接》）时回到该篇顶头，不沿用上一篇滚到的位置
    val docScroll = remember(docIndex) { ScrollState(0) }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp

        Column(
            Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)
                .verticalScroll(docScroll)
        ) {
            Spacer(Modifier.height(20.dp))

            Row(
                Modifier.clickable { onBack() }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("鸣家攻略", fontSize = 16.sp, color = DIM)
            }

            Spacer(Modifier.height(6.dp))
            Text(doc.title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TXT)

            blocks.forEach { GuideBlockView(it, onOpen) }

            Spacer(Modifier.height(96.dp))
        }
    }
}

// ─────────────────────────────────────────────────────────
// md 解析
// ─────────────────────────────────────────────────────────
private sealed interface GuideBlock {
    data class H1(val text: String) : GuideBlock
    data class H2(val text: String) : GuideBlock
    data class H3(val text: String) : GuideBlock
    data class Sub(val text: String) : GuideBlock
    data class Para(val text: String) : GuideBlock
    data class Bullet(val text: String) : GuideBlock
    data class Num(val num: String, val text: String) : GuideBlock
    data class Pic(val name: String, val width: Int?) : GuideBlock
    data class Table(val rows: List<List<String>>) : GuideBlock
    data class Card(val doc: Int) : GuideBlock
    object Divider : GuideBlock
}

private object GuideParse {
    private val numRe = Regex("^(\\d+)\\.\\s+(.*)$")
    private val sepRe = Regex("^:?-{2,}:?$")

    fun parse(src: String): List<GuideBlock> {
        val lines = src.replace("\uFEFF", "").replace("\r\n", "\n").split("\n")
        val out = ArrayList<GuideBlock>()
        val para = StringBuilder()
        fun flush() {
            if (para.isNotBlank()) {
                out.add(GuideBlock.Para(para.toString().trim()))
                para.setLength(0)
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            when {
                line.isEmpty() -> flush()

                line.startsWith("副标题") -> {
                    flush()
                    val t = guideSubtitle(line)
                    if (t.isNotBlank()) out.add(GuideBlock.Sub(t))
                }

                // 单独一行的卡片：[[卡片:写给愿意赞助者的一封信]] → 目录式的卡片，点了翻到那一篇
                line.startsWith("[[卡片:") && line.endsWith("]]") -> {
                    flush()
                    val inner = line.removePrefix("[[卡片:").removeSuffix("]]").trim()
                    val hit = guideDocIndex(inner)
                    if (hit >= 0) out.add(GuideBlock.Card(hit)) else para.append(line)
                }

                line.startsWith("![[") && line.endsWith("]]") -> {
                    flush()
                    val inner = line.removePrefix("![[").removeSuffix("]]")
                    val name = inner.substringBefore("|").trim()
                    val w = inner.substringAfter("|", "").trim().toIntOrNull()
                    if (name.isNotBlank()) out.add(GuideBlock.Pic(name, w))
                }

                line == "---" -> {
                    flush()
                    out.add(GuideBlock.Divider)
                }

                line.startsWith("### ") -> {
                    flush()
                    out.add(GuideBlock.H3(line.removePrefix("### ").trim()))
                }

                line.startsWith("## ") -> {
                    flush()
                    out.add(GuideBlock.H2(line.removePrefix("## ").trim()))
                }

                line.startsWith("# ") -> {
                    flush()
                    out.add(GuideBlock.H1(line.removePrefix("# ").trim()))
                }

                line.startsWith("|") -> {
                    flush()
                    val rows = ArrayList<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        val cells = lines[i].trim().trim('|').split("|").map { it.trim() }
                        if (!(cells.isNotEmpty() && cells.all { sepRe.matches(it) })) rows.add(cells)
                        i++
                    }
                    if (rows.isNotEmpty()) out.add(GuideBlock.Table(rows))
                    continue
                }

                line.startsWith("- ") -> {
                    flush()
                    out.add(GuideBlock.Bullet(line.removePrefix("- ").trim()))
                }

                line.startsWith("· ") -> {
                    flush()
                    out.add(GuideBlock.Bullet(line.removePrefix("· ").trim()))
                }

                numRe.matches(line) -> {
                    flush()
                    val m = numRe.matchEntire(line)!!
                    out.add(GuideBlock.Num(m.groupValues[1], m.groupValues[2].trim()))
                }

                else -> para.append(line)
            }
            i++
        }
        flush()
        return out
    }
}

// ─────────────────────────────────────────────────────────
// 渲染
// ─────────────────────────────────────────────────────────
@Composable
private fun GuideBlockView(b: GuideBlock, onOpen: (Int) -> Unit) {
    when (b) {
        is GuideBlock.Sub -> {
            Spacer(Modifier.height(4.dp))
            Text(b.text, fontSize = 15.sp, color = DIM, lineHeight = 22.sp)
            Spacer(Modifier.height(8.dp))
        }
        is GuideBlock.H1 -> {
            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.padding(top = 4.dp).width(4.dp).height(20.dp)
                        .background(BLUE, RoundedCornerShape(2.dp))
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    b.text.replace("**", ""), fontSize = 21.sp, fontWeight = FontWeight.Bold,
                    color = TXT, lineHeight = 29.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        is GuideBlock.H2 -> {
            Spacer(Modifier.height(18.dp))
            Text(b.text.replace("**", ""), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TXT, lineHeight = 26.sp)
            Spacer(Modifier.height(8.dp))
        }
        is GuideBlock.H3 -> {
            Spacer(Modifier.height(16.dp))
            Text(b.text.replace("**", ""), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TXT, lineHeight = 24.sp)
            Spacer(Modifier.height(6.dp))
        }
        is GuideBlock.Para -> {
            GuideInline(b.text, 17.sp, 29.sp, TXT, onOpen)
            Spacer(Modifier.height(11.dp))
        }
        is GuideBlock.Bullet -> {
            Row(Modifier.fillMaxWidth()) {
                Text("•", fontSize = 17.sp, color = BLUE, lineHeight = 29.sp)
                Spacer(Modifier.width(7.dp))
                GuideInline(b.text, 17.sp, 29.sp, TXT, onOpen, Modifier.weight(1f))
            }
            Spacer(Modifier.height(9.dp))
        }
        is GuideBlock.Num -> {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    "${b.num}.", fontSize = 15.sp, color = BLUE, fontWeight = FontWeight.Medium,
                    lineHeight = 29.sp
                )
                Spacer(Modifier.width(7.dp))
                GuideInline(b.text, 17.sp, 29.sp, TXT, onOpen, Modifier.weight(1f))
            }
            Spacer(Modifier.height(7.dp))
        }
        is GuideBlock.Card -> {
            val ctx = LocalContext.current
            val doc = GuideDocs[b.doc]
            val sub = remember(b.doc) { guideSubtitle(guideRead(ctx, doc.file)) }
            Spacer(Modifier.height(2.dp))
            Row(
                Modifier.fillMaxWidth()
                    .background(CARD, RoundedCornerShape(14.dp))
                    .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                    .clickable { onOpen(b.doc) }
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(doc.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TXT)
                    if (sub.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(sub, fontSize = 14.sp, color = DIM, lineHeight = 20.sp)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text("›", fontSize = 18.sp, color = FAINT)
            }
            Spacer(Modifier.height(10.dp))
        }
        is GuideBlock.Pic -> {
            GuidePic(b.name, b.width)
            Spacer(Modifier.height(10.dp))
        }
        is GuideBlock.Table -> {
            Spacer(Modifier.height(2.dp))
            GuideTable(b.rows)
            Spacer(Modifier.height(12.dp))
        }
        GuideBlock.Divider -> {
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(STROKE))
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GuideInline(
    text: String,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val annotated = remember(text) { guideAnnotated(text) }
    ClickableText(
        text = annotated,
        style = TextStyle(fontSize = fontSize, lineHeight = lineHeight, color = color),
        modifier = modifier,
        onClick = { off ->
            annotated.getStringAnnotations("doc", off, off).firstOrNull()?.let {
                onOpen(it.item.toInt())
            }
        }
    )
}

/** 按文件名／文件名后缀／标题找篇目；找不到 -1（1.0.12l：兼容 Obsidian 全路径双链，取最后一段当文件名再找） */
private fun guideDocIndex(name: String): Int {
    val tail = name.trim().substringAfterLast('/')
    return GuideDocs.indexOfFirst {
        it.file.removeSuffix(".md") == name ||
            it.file.removeSuffix(".md") == tail ||
            it.file.removeSuffix(".md").endsWith("_$name") ||
            it.file.removeSuffix(".md").endsWith("_$tail") ||
            it.title == name ||
            it.title == tail
    }
}

/** **粗体** + [[链接]]（写成《标题》，点了跳那一篇） */
private fun guideAnnotated(src: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < src.length) {
        when {
            src.startsWith("**", i) -> {
                val end = src.indexOf("**", i + 2)
                if (end < 0) {
                    append(src.substring(i))
                    i = src.length
                } else {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(src.substring(i + 2, end))
                    pop()
                    i = end + 2
                }
            }
            src.startsWith("[[", i) -> {
                val end = src.indexOf("]]", i + 2)
                if (end < 0) {
                    append(src.substring(i))
                    i = src.length
                } else {
                    val inner = src.substring(i + 2, end).substringBefore("|").trim()
                    val hit = guideDocIndex(inner)
                    if (hit >= 0) {
                        pushStringAnnotation("doc", hit.toString())
                        pushStyle(SpanStyle(color = BLUE, fontWeight = FontWeight.Medium))
                        append("《${GuideDocs[hit].title}》")
                        pop()
                        pop()
                    } else {
                        append(inner)
                    }
                    i = end + 2
                }
            }
            else -> {
                append(src[i])
                i++
            }
        }
    }
}

@Composable
private fun GuideTable(rows: List<List<String>>) {
    Column(
        Modifier.fillMaxWidth()
            .background(CARD, RoundedCornerShape(12.dp))
            .border(1.dp, STROKE, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        rows.forEachIndexed { r, cells ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                cells.forEachIndexed { c, cell ->
                    if (c > 0) Spacer(Modifier.width(8.dp))
                    Text(
                        text = guideAnnotated(cell),
                        fontSize = if (r == 0) 13.sp else 15.sp,
                        lineHeight = if (r == 0) 19.sp else 23.sp,
                        color = if (r == 0) DIM else TXT,
                        fontWeight = if (r == 0) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (r < rows.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(STROKE))
        }
    }
}

@Composable
private fun GuidePic(name: String, widthHint: Int?) {
    val ctx = LocalContext.current
    val bmp = remember(name) {
        runCatching {
            ctx.assets.open("guide/img/$name").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }
    if (bmp == null) {
        Text("（这张图没打进包里：$name）", fontSize = 13.sp, color = FAINT)
        return
    }
    var zoom by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        // Obsidian 的 |501 是显示宽度，这边照它给 dp；没写的按原图像素宽，封顶一屏
        val want: Dp = if (widthHint != null) widthHint.dp else bmp.width.dp
        val w: Dp = minOf(want, maxWidth)

        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = name,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .width(w)
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, BORDER, RoundedCornerShape(10.dp))
                .clickable { zoom = true }
        )

        if (zoom) {
            Dialog(onDismissRequest = { zoom = false }) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().clickable { zoom = false }
                )
            }
        }
    }
}
