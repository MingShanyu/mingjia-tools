package com.xiaozhou.yuanzheng

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * 2027-01-01 晚：日历页按 v5 UI 稿（整屏四季底 + 日历 + 贴纸托盘）落进 APP。
 * 2027-01-02：按 B 版 UI 稿加「点某天弹卡」——那天自己写的字、贴的每枚贴纸各自写的字、一天可贴多枚。
 *
 * 版式（基准 364 宽等比缩放，数值照 v5 稿 CSS）：
 *   整屏 --bg 季节底 → 月头（‹ 春の暦 / 三月 / 年·干支 ›）→ 春夏秋冬胶囊 → 当月节气行
 *   → 星期（周日红、周六绿）→ 日期格（62 高、5 间距、圆角 5）→ 贴纸托盘（--barbg、圆角 21、
 *   顶行「M月D日 · 节气 ｜ 已贴 N 枚」、下面 15 枚自绘圆章＋「＋」排两行 8／7）
 *   → 底栏沿用 App 原来的 BottomTabBar（不照抄稿子的 tb，跟别的页一致）。
 *
 * 今天：实时取系统日期；每 30 秒看一眼，跨天自动翻到新的一天。
 * 贴纸：从托盘按住圆章拖到任一日期格松手就追加一枚；只有一格一枚时，那枚按住还能拖到别的日期格、
 *       拖回托盘＝撕下；多枚时格内不拖（12 的小圆章按不住），点格子弹卡里改/撕。
 *       存 Prefs.calendarDays（JSON，一天多枚、每枚带自己的字）；旧 calendarStickers 首次读时迁移。
 * 卡：点某一天 → 底部升起卡片：这一天的字、贴着的每枚的字（改写 / 撕下）、「＋ 给这天贴一枚」。
 */
@Composable
fun CalendarScreen(tab: Int, onTab: (Int) -> Unit, tenshuName: String, adjName: String) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }

    // ── 今天：实时取，跨天自动更新 ──
    var today by remember { mutableStateOf(Calendar.getInstance()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            val now = Calendar.getInstance()
            if (now.get(Calendar.YEAR) != today.get(Calendar.YEAR) ||
                now.get(Calendar.DAY_OF_YEAR) != today.get(Calendar.DAY_OF_YEAR)
            ) today = now
        }
    }
    val todayY = today.get(Calendar.YEAR)
    val todayM = today.get(Calendar.MONTH)
    val todayD = today.get(Calendar.DAY_OF_MONTH)

    var year by remember(today) { mutableStateOf(todayY) }
    var month by remember(today) { mutableStateOf(todayM) }
    var selected by remember(today) { mutableStateOf(todayD) }

    // 打开的卡片是哪一天（"年-月-日"）；null = 没开
    var sheetKey by remember { mutableStateOf<String?>(null) }
    // 正在改哪段字（null = 没在改）
    var editTarget by remember { mutableStateOf<EditTarget?>(null) }

    var seasonKey by remember {
        mutableStateOf(prefs.calendarSeason.ifBlank { seasonKeyForMonth(todayM) })
    }
    val season = calSeasonByKey(seasonKey)
    val serif = FontFamily.Serif

    // ── 日历上的字与贴纸：日期 → DayData ──
    val days = remember { loadDays(prefs) }

    fun persist() {
        prefs.calendarDays = encodeDays(days)
    }

    fun applyEdit(t: EditTarget, text: String) {
        val d = days[t.dayKey] ?: return
        if (t.idx < 0) {
            val nd = d.copy(note = text)
            if (nd.note.isEmpty() && nd.st.isEmpty()) days.remove(t.dayKey) else days[t.dayKey] = nd
        } else {
            if (t.idx !in d.st.indices) return
            val nl = d.st.toMutableList()
            nl[t.idx] = nl[t.idx].copy(t = text)
            days[t.dayKey] = d.copy(st = nl)
        }
        persist()
    }

    // ── 拖拽状态（屏幕根坐标，像素）──
    var dragKind by remember { mutableStateOf(-1) }          // 被拖圆章的序号
    var dragFromKey by remember { mutableStateOf<String?>(null) } // 从哪天已贴的上面拿起来的；null = 从托盘拿的
    var dragFromIdx by remember { mutableStateOf(-1) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var hoverDay by remember { mutableStateOf<String?>(null) }
    val cellRects = remember { mutableStateMapOf<String, Rect>() }
    var trayRect by remember { mutableStateOf(Rect.Zero) }
    var pageOrigin by remember { mutableStateOf(Offset.Zero) }

    fun endDrag() {
        dragKind = -1
        dragFromKey = null
        dragFromIdx = -1
        hoverDay = null
    }

    fun finishDrag() {
        val kind = dragKind
        if (kind in STICKER_KINDS.indices) {
            val target = stickerKeyAt(dragPos, year, month, cellRects)
            val fromKey = dragFromKey
            val fromIdx = dragFromIdx
            if (target != null) {
                if (fromKey == null || fromKey != target) {
                    // 从别的日期拖出来的：先从那天的列表里拿掉（连同它写的字一起搬）
                    var carried: StickerOn? = null
                    if (fromKey != null) {
                        val src = days[fromKey]
                        if (src != null && fromIdx in src.st.indices) {
                            carried = src.st[fromIdx]
                            days[fromKey] = src.copy(st = src.st.filterIndexed { i, _ -> i != fromIdx })
                        }
                    }
                    val dst = days[target] ?: DayData()
                    days[target] = dst.copy(st = dst.st + (carried ?: StickerOn(kind)))
                    persist()
                }
            } else if (fromKey != null && trayRect.contains(dragPos)) {
                // 拖回托盘＝撕下
                val src = days[fromKey]
                if (src != null && fromIdx in src.st.indices) {
                    days[fromKey] = src.copy(st = src.st.filterIndexed { i, _ -> i != fromIdx })
                    persist()
                }
            }
        }
        endDrag()
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(season.bg).systemBarsPadding(),
        contentAlignment = Alignment.TopStart
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp
        // 基准宽 364（v5 稿：390 − 13×2）；按内容宽等比缩放
        val contentW = (if (maxWidth > 520.dp) 520.dp else maxWidth) - side * 2
        val s = contentW.value / 364f
        fun sd(v: Float): Dp = (v * s).dp
        fun sx(v: Float): TextUnit = (v * s).sp

        // 0 尺寸锚点：量内容区在屏幕上的起点，给拖拽浮层定位
        Box(
            Modifier.align(Alignment.TopStart).size(0.dp)
                .onGloballyPositioned { pageOrigin = it.boundsInRoot().topLeft }
        )

        val terms = remember(year, month) { termsInMonth(year, month) }
        val first = remember(year, month) {
            Calendar.getInstance().apply { set(year, month, 1) }
        }
        val offset = first.get(Calendar.DAY_OF_WEEK) - 1 // 周日为 0
        val daysInMonth = first.getActualMaximum(Calendar.DAY_OF_MONTH)
        val totalSlots = ((offset + daysInMonth + 6) / 7) * 7
        val rows = totalSlots / 7

        val selTerm = terms.firstOrNull { it.day == selected }
        val isToday = year == todayY && month == todayM && selected == todayD
        val tail = selTerm?.name ?: if (isToday) "今日" else null
        val summary = if (tail != null) "${month + 1}月${selected}日 · $tail" else "${month + 1}月${selected}日"
        val monthPrefix = "$year-$month-"
        val placedCount = days.entries.filter { it.key.startsWith(monthPrefix) }.sumOf { it.value.st.size }

        Column(
            Modifier.fillMaxHeight().widthIn(max = 520.dp).align(Alignment.TopCenter)
                .padding(horizontal = side)
        ) {
            // ── 日历区（可滚动，屏幕矮时兜底；平时正好占满）──
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            ) {
                Spacer(Modifier.height(sd(6f)))

                // 月头：‹  春の暦 / 三月 / 2026·丙午  ›
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = sd(4f))
                        .padding(top = sd(4f), bottom = sd(2f)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "‹", fontSize = sx(22f), fontFamily = serif, color = season.arrow,
                        modifier = Modifier
                            .clip(RoundedCornerShape(sd(8f)))
                            .clickable {
                                if (month == 0) { month = 11; year -= 1 } else month -= 1
                                selected = 1
                            }
                            .padding(horizontal = sd(8f), vertical = sd(2f))
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "${season.kanji} の 暦", fontSize = sx(11f), fontFamily = serif,
                            color = season.gold, letterSpacing = sx(6f)
                        )
                        Text(
                            MONTH_CN[month], fontSize = sx(26f), fontFamily = serif,
                            color = season.ink, letterSpacing = sx(6f), lineHeight = sx(33f)
                        )
                        Text(
                            "$year · ${ganzhiYear(year)}", fontSize = sx(12f), fontFamily = serif,
                            color = season.dim
                        )
                    }
                    Text(
                        "›", fontSize = sx(22f), fontFamily = serif, color = season.arrow,
                        modifier = Modifier
                            .clip(RoundedCornerShape(sd(8f)))
                            .clickable {
                                if (month == 11) { month = 0; year += 1 } else month += 1
                                selected = 1
                            }
                            .padding(horizontal = sd(8f), vertical = sd(2f))
                    )
                }

                // 春夏秋冬 四颗胶囊
                Row(
                    Modifier.fillMaxWidth().padding(top = sd(6f), bottom = sd(8f)),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CAL_SEASONS.forEach { s2 ->
                        val on = s2.key == seasonKey
                        Box(
                            Modifier
                                .padding(horizontal = sd(3f))
                                .clip(RoundedCornerShape(sd(13f)))
                                .background(if (on) season.pillOn else Color.Transparent)
                                .border(
                                    sd(1f),
                                    if (on) season.pillOn else season.cellLine,
                                    RoundedCornerShape(sd(13f))
                                )
                                .clickable { seasonKey = s2.key; prefs.calendarSeason = s2.key }
                                .padding(horizontal = sd(13f), vertical = sd(3f))
                        ) {
                            Text(
                                s2.label, fontSize = sx(12f), fontFamily = serif,
                                color = if (on) season.onPill else season.dim
                            )
                        }
                    }
                }

                // 当月节气行：惊蛰 3/6 · 春分 3/21
                Row(
                    Modifier.fillMaxWidth().padding(bottom = sd(13f)),
                    horizontalArrangement = Arrangement.spacedBy(sd(8f), Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val a = terms.getOrNull(0)
                    val b = terms.getOrNull(1)
                    if (a != null) {
                        Text(
                            "${a.name} ${a.month}/${a.day}", fontSize = sx(12f),
                            fontFamily = serif, color = season.dim, letterSpacing = sx(0.5f)
                        )
                    }
                    if (a != null && b != null) {
                        Text("·", fontSize = sx(12f), fontFamily = serif, color = season.dot)
                    }
                    if (b != null) {
                        Text(
                            "${b.name} ${b.month}/${b.day}", fontSize = sx(12f),
                            fontFamily = serif, color = season.dim, letterSpacing = sx(0.5f)
                        )
                    }
                }

                // 星期行
                Row(Modifier.fillMaxWidth().padding(bottom = sd(6f))) {
                    val wk = listOf("日", "一", "二", "三", "四", "五", "六")
                    wk.forEachIndexed { i, w ->
                        Text(
                            w, fontSize = sx(12f), fontFamily = serif,
                            color = when (i) { 0 -> season.sun; 6 -> season.sat; else -> season.dim },
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 日期格（62 高、5 间距、圆角 5）
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(sd(5f))
                ) {
                    for (r in 0 until rows) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(sd(5f))
                        ) {
                            for (c in 0 until 7) {
                                val slot = r * 7 + c
                                val day = slot - offset + 1
                                if (day in 1..daysInMonth) {
                                    val key = "$year-$month-$day"
                                    DayCell(
                                        modifier = Modifier.weight(1f).height(sd(62f)),
                                        day = day, col = c, season = season,
                                        selected = day == selected,
                                        hovered = hoverDay == key,
                                        term = terms.firstOrNull { it.day == day },
                                        shape = RoundedCornerShape(sd(5f)),
                                        s = s, serif = serif,
                                        stickers = days[key]?.st ?: emptyList(),
                                        stickerLifted = dragFromKey == key && dragKind >= 0,
                                        onPick = { selected = day; sheetKey = key },
                                        onBounds = { cellRects[key] = it },
                                        onStickerDragStart = { k, pos ->
                                            dragKind = k
                                            dragFromKey = key
                                            dragFromIdx = 0
                                            dragPos = pos
                                            hoverDay = null
                                        },
                                        onStickerDrag = { amt ->
                                            dragPos += amt
                                            hoverDay = stickerKeyAt(dragPos, year, month, cellRects)
                                        },
                                        onStickerDragEnd = { finishDrag() },
                                        onStickerDragCancel = { endDrag() }
                                    )
                                } else {
                                    Box(
                                        Modifier.weight(1f).height(sd(62f))
                                            .clip(RoundedCornerShape(sd(5f)))
                                            .background(season.blank)
                                            .border(sd(1f), season.blankLine, RoundedCornerShape(sd(5f)))
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(sd(4f)))
            }

            // ── 贴纸托盘 ──
            Column(
                Modifier.fillMaxWidth()
                    .padding(top = sd(4f), bottom = sd(8f))
                    .clip(RoundedCornerShape(sd(21f)))
                    .background(season.tray)
                    .onGloballyPositioned { trayRect = it.boundsInRoot() }
                    .padding(sd(13f))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = sd(2f), end = sd(2f)).padding(bottom = sd(13f)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(summary, fontSize = sx(13f), fontFamily = serif, color = season.ink)
                    Text("已贴 $placedCount 枚", fontSize = sx(12f), fontFamily = serif, color = season.dim)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = sd(2f)),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    STICKER_KINDS.subList(0, 8).forEachIndexed { i, kind ->
                        val idx = i
                        TrayChip(
                            kind = kind, idx = idx, season = season, size = sd(34f),
                            onDragStart = { pos ->
                                dragKind = idx; dragFromKey = null; dragFromIdx = -1; dragPos = pos; hoverDay = null
                            },
                            onDrag = { amt ->
                                dragPos += amt
                                hoverDay = stickerKeyAt(dragPos, year, month, cellRects)
                            },
                            onDragEnd = { finishDrag() },
                            onDragCancel = { endDrag() }
                        )
                    }
                }
                Spacer(Modifier.height(sd(9f)))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = sd(2f)),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    STICKER_KINDS.subList(8, 15).forEachIndexed { i, kind ->
                        val idx = 8 + i
                        TrayChip(
                            kind = kind, idx = idx, season = season, size = sd(34f),
                            onDragStart = { pos ->
                                dragKind = idx; dragFromKey = null; dragFromIdx = -1; dragPos = pos; hoverDay = null
                            },
                            onDrag = { amt ->
                                dragPos += amt
                                hoverDay = stickerKeyAt(dragPos, year, month, cellRects)
                            },
                            onDragEnd = { finishDrag() },
                            onDragCancel = { endDrag() }
                        )
                    }
                    // 加号（摆设，贴纸系统暂停中，先不接功能）
                    Box(
                        Modifier.size(sd(34f)).clip(CircleShape)
                            .border(sd(1f), season.chipLine, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "＋", fontSize = sx(24f), fontFamily = serif, color = season.dim,
                            modifier = Modifier.offset(y = sd(-1.5f))
                        )
                    }
                }
            }

            BottomTabBar(tab, onTab, tenshuName, adjName)
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
        }

        // ── 拖拽浮层（跟着手指走的那枚）──
        if (dragKind in STICKER_KINDS.indices) {
            val gPx = with(LocalDensity.current) { sd(34f).toPx() }
            StickerBadge(
                kind = STICKER_KINDS[dragKind],
                bg = season.stickerPal[dragKind % season.stickerPal.size],
                fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
                size = sd(34f),
                modifier = Modifier.align(Alignment.TopStart).offset {
                    IntOffset(
                        (dragPos.x - pageOrigin.x - gPx / 2f).roundToInt(),
                        (dragPos.y - pageOrigin.y - gPx / 2f).roundToInt()
                    )
                }
            )
        }

        // ── 点某天弹出来的卡片 ──
        sheetKey?.let { key ->
            val parts = key.split('-')
            val sy = parts.getOrNull(0)?.toIntOrNull() ?: year
            val sm = parts.getOrNull(1)?.toIntOrNull() ?: month
            val sday = parts.getOrNull(2)?.toIntOrNull() ?: 1
            val sTerm = remember(sy, sm) { termsInMonth(sy, sm) }.firstOrNull { it.day == sday }
            DaySheet(
                dayKey = key,
                month0 = sm, day = sday,
                termName = sTerm?.name,
                isToday = sy == todayY && sm == todayM && sday == todayD,
                data = days[key] ?: DayData(),
                season = season, s = s, maxCardH = maxHeight * 0.86f, serif = serif,
                onDismiss = { sheetKey = null },
                onEditNote = { editTarget = EditTarget(key, -1, "这一天的字") },
                onEditSticker = { i -> editTarget = EditTarget(key, i, "这枚贴纸的字") },
                onAddSticker = { k ->
                    val d = days[key] ?: DayData()
                    val ni = d.st.size
                    days[key] = d.copy(st = d.st + StickerOn(k))
                    persist()
                    editTarget = EditTarget(key, ni, "这枚贴纸的字")
                },
                onRemoveSticker = { i ->
                    val d = days[key] ?: DayData()
                    if (i in d.st.indices) {
                        days[key] = d.copy(st = d.st.filterIndexed { j, _ -> j != i })
                        persist()
                    }
                }
            )
        }

        // ── 改字的输入面板（浮在卡片上面，靠上放，键盘弹起来也挡不住）──
        editTarget?.let { tg ->
            val cur = days[tg.dayKey]
            val initial = if (tg.idx < 0) (cur?.note ?: "") else (cur?.st?.getOrNull(tg.idx)?.t ?: "")
            val fr = remember(tg) { FocusRequester() }
            var txt by remember(tg) { mutableStateOf(initial) }
            LaunchedEffect(tg) {
                delay(120)
                runCatching { fr.requestFocus() }
            }
            Box(
                Modifier.fillMaxSize().background(Color(0x663B2C24))
                    .pointerInput(tg) { detectTapGestures { editTarget = null } }
            ) {
                Column(
                    Modifier.align(Alignment.TopCenter).padding(top = sd(92f))
                        .padding(horizontal = sd(26f)).widthIn(max = 420.dp).fillMaxWidth()
                        .shadow(sd(14f), RoundedCornerShape(sd(18f)))
                        .clip(RoundedCornerShape(sd(18f)))
                        .background(season.cell)
                        .pointerInput(Unit) { detectTapGestures { } }
                        .padding(sd(18f))
                ) {
                    Text(
                        tg.title, fontSize = sx(15f), fontFamily = serif,
                        fontWeight = FontWeight.SemiBold, color = season.ink
                    )
                    Spacer(Modifier.height(sd(10f)))
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = sd(96f), max = sd(220f))
                            .clip(RoundedCornerShape(sd(12f)))
                            .background(season.accentBg)
                            .border(sd(1f), season.cellLine, RoundedCornerShape(sd(12f)))
                            .verticalScroll(rememberScrollState())
                            .padding(sd(12f))
                    ) {
                        if (txt.isEmpty()) {
                            Text("写点什么…", fontSize = sx(14f), color = season.dim, lineHeight = sx(22f))
                        }
                        BasicTextField(
                            value = txt,
                            onValueChange = { txt = it },
                            textStyle = TextStyle(fontSize = sx(14f), color = season.ink, lineHeight = sx(22f)),
                            cursorBrush = SolidColor(season.sel),
                            modifier = Modifier.fillMaxWidth().heightIn(min = sd(72f)).focusRequester(fr)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = sd(14f)),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "取消", fontSize = sx(14f), color = season.dim,
                            modifier = Modifier.clip(RoundedCornerShape(sd(8f)))
                                .clickable { editTarget = null }
                                .padding(horizontal = sd(14f), vertical = sd(8f))
                        )
                        Spacer(Modifier.width(sd(6f)))
                        Box(
                            Modifier.clip(RoundedCornerShape(sd(10f))).background(season.sel)
                                .clickable { applyEdit(tg, txt); editTarget = null }
                                .padding(horizontal = sd(20f), vertical = sd(9f))
                        ) {
                            Text("保存", fontSize = sx(14f), color = season.onSel)
                        }
                    }
                }
            }
        }
    }
}

// ─────────────────────────── 数据 ───────────────────────────

/** 一枚贴在上面的贴纸：k = 圆章序号（STICKER_KINDS 下标），t = 它自己写的字（可空） */
private data class StickerOn(val k: Int, val t: String = "")

/** 某一天记的东西：note = 这一天的字，st = 贴在这天的贴纸（有序） */
private data class DayData(val note: String = "", val st: List<StickerOn> = emptyList())

/** 正在改哪段字：idx < 0 = 这一天的字；否则 = 这天第 idx 枚贴纸的字 */
private data class EditTarget(val dayKey: String, val idx: Int, val title: String)

/**
 * 读 calendar_days；是空串而旧 calendar_stickers（一天一枚："2027-1-1=3;…"）有货时迁移一次。
 * JSON 坏了就当没写，返回空表，也不覆盖原串。
 * 2027-01-02 起：首次读时把 CAL_PRESET_JAN2027（1 月课表）按天并进来，只灌一次（Prefs.calendarSeed）。
 */
private fun loadDays(prefs: Prefs): SnapshotStateMap<String, DayData> {
    val m = mutableStateMapOf<String, DayData>()
    val raw = prefs.calendarDays
    var parseOk = true
    if (raw.isNotBlank()) {
        try {
            val root = JSONObject(raw)
            val it0 = root.keys()
            while (it0.hasNext()) {
                val key = it0.next()
                val o = root.optJSONObject(key) ?: continue
                val note = o.optString("note", "")
                val arr = o.optJSONArray("st")
                val list = ArrayList<StickerOn>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val so = arr.optJSONObject(i) ?: continue
                        val k = so.optInt("k", -1)
                        if (k in STICKER_KINDS.indices) list.add(StickerOn(k, so.optString("t", "")))
                    }
                }
                if (note.isNotEmpty() || list.isNotEmpty()) m[key] = DayData(note, list)
            }
        } catch (_: Exception) {
            // 串坏了就空着显示，不覆盖原串（也别往上灌预置，免得把原串盖掉）
            parseOk = false
        }
    } else {
        val old = prefs.calendarStickers
        if (old.isNotBlank()) {
            old.split(';').forEach { part ->
                val a = part.split('=')
                if (a.size == 2) {
                    val v = a[1].toIntOrNull()
                    if (v != null && v in STICKER_KINDS.indices) {
                        m[a[0]] = DayData("", listOf(StickerOn(v)))
                    }
                }
            }
            if (m.isNotEmpty()) prefs.calendarDays = encodeDays(m)
        }
    }
    if (parseOk) seedCalendarPreset(prefs, m)
    return m
}

/**
 * 2027 年 1 月课表（推算版，2027-01-02 定）：
 *   小昼定的口径 —— 超级三倍 1/1–1/21；千两箱（地下城）从 1/7 起、到 1/21。
 *   带「预计」的：官方还没写死日期，照海报顺序＋往年节奏（7 天 / 21 天）推的，以官方公告为准。
 *   键 = 年-月(0起)-日；格式同一份 calendar_days。
 */
private const val CAL_PRESET_JAN2027 = """{
"2027-0-1":{"note":"秘宝之里进行中（到 1/7 5:00）。今天开：超级三倍经验、面影限锻。","st":[{"k":2,"t":"超级三倍经验 · 开始（到 1/21 10:00）"},{"k":14,"t":"面影限锻 · 开始（到 1/8 10:00）"}]},
"2027-0-5":{"note":"小寒 · 特别登录礼物·景趣","st":[{"k":6,"t":"小寒 · 登录领景趣"}]},
"2027-0-7":{"note":"秘宝之里 5:00 结束，千两箱（地下城）接上，到 1/21。","st":[{"k":1,"t":"秘宝之里 · 结束 5:00"},{"k":10,"t":"千两箱（地下城）· 开始（到 1/21）"}]},
"2027-0-8":{"note":"面影限锻 10:00 结束。","st":[{"k":14,"t":"面影限锻 · 结束 10:00"}]},
"2027-0-14":{"note":"异去 宝物碎片 掉率 2 倍（预计，到 1/21）。三倍、地下城进行中。","st":[{"k":12,"t":"异去 2 倍 · 预计开始（到 1/21）"}]},
"2027-0-20":{"note":"大寒 · 特别登录礼物·景趣","st":[{"k":6,"t":"大寒 · 登录领景趣"}]},
"2027-0-21":{"note":"超级三倍 10:00、千两箱（地下城）、异去 2 倍 结束。海联开场：战前合宿（预计到 1/28）· 新极化 治金丸（社区猜），经验 2 倍、修复 0 资源。","st":[{"k":2,"t":"超级三倍 · 结束 10:00"},{"k":10,"t":"千两箱（地下城）· 结束"},{"k":11,"t":"战前合宿 · 预计开始（到 1/28）"},{"k":13,"t":"新极化 治金丸 · 预计开放"}]},
"2027-0-28":{"note":"战前合宿结束 → 联队战 海边之阵＋新刀（社区猜 波平行安）开始，到 2/18。大庆直胤限锻 开始（预计到 2/4）。","st":[{"k":11,"t":"海边之阵 · 预计开始（到 2/18）"},{"k":14,"t":"大庆直胤限锻 · 预计开始（到 2/4）"}]},
"2027-1-4":{"note":"立春 · 特别登录礼物·景趣。大庆直胤限锻 预计 10:00 结束；海边之阵到 2/18。","st":[{"k":0,"t":"立春 · 登录领景趣"}]}
}"""

/**
 * 预置课表只灌一次：逐天看，用户那天已经有字或有贴纸 → 整天跳过不动；没有才放进预置那天。
 * 灌完记 calendar_seed = 1，之后用户改写 / 撕下都保留，再开不会补回来。
 * 2027-01-02 补丁（seed 2）：v1 的 1/21 漏了「千两箱（地下城）· 结束」那一枚，补上；已有同款不重复补。
 */
private fun seedCalendarPreset(prefs: Prefs, m: SnapshotStateMap<String, DayData>) {
    var seed = prefs.calendarSeed
    if (seed < 1) {
        var any = false
        try {
            val root = JSONObject(CAL_PRESET_JAN2027)
            val it0 = root.keys()
            while (it0.hasNext()) {
                val key = it0.next()
                if (m.containsKey(key)) continue
                val o = root.optJSONObject(key) ?: continue
                val note = o.optString("note", "")
                val arr = o.optJSONArray("st")
                val list = ArrayList<StickerOn>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val so = arr.optJSONObject(i) ?: continue
                        val k = so.optInt("k", -1)
                        if (k in STICKER_KINDS.indices) list.add(StickerOn(k, so.optString("t", "")))
                    }
                }
                if (note.isNotEmpty() || list.isNotEmpty()) {
                    m[key] = DayData(note, list)
                    any = true
                }
            }
        } catch (_: Exception) {
            // 预置串出问题就当没灌，不记 seed，下回再试
            return
        }
        if (any) prefs.calendarDays = encodeDays(m)
        prefs.calendarSeed = 1
        seed = 1
    }
    if (seed < 2) {
        val key = "2027-0-21"
        val cur = m[key] ?: DayData("", emptyList())
        val has = cur.st.any { it.k == 10 && it.t.contains("千两箱") }
        if (!has) {
            m[key] = cur.copy(st = cur.st + StickerOn(10, "千两箱（地下城）· 结束"))
            prefs.calendarDays = encodeDays(m)
        }
        prefs.calendarSeed = 2
    }
}

private fun encodeDays(m: Map<String, DayData>): String {
    val root = JSONObject()
    for ((k, d) in m) {
        if (d.note.isEmpty() && d.st.isEmpty()) continue
        val o = JSONObject()
        o.put("note", d.note)
        val arr = JSONArray()
        d.st.forEach { s ->
            val so = JSONObject()
            so.put("k", s.k)
            so.put("t", s.t)
            arr.put(so)
        }
        o.put("st", arr)
        root.put(k, o)
    }
    return root.toString()
}

// ─────────────────────────── 卡片 ───────────────────────────

/**
 * 点某一天从底部升起的卡片（B 稿）。点遮罩 / × 关。
 * 不是 Dialog：自己画遮罩＋底部对齐的一张圆角卡，好跟页面共用季节色与 s 缩放。
 */
@Composable
private fun DaySheet(
    dayKey: String,
    month0: Int, day: Int,
    termName: String?, isToday: Boolean,
    data: DayData,
    season: CalSeason,
    s: Float,
    maxCardH: Dp,
    serif: FontFamily,
    onDismiss: () -> Unit,
    onEditNote: () -> Unit,
    onEditSticker: (Int) -> Unit,
    onAddSticker: (Int) -> Unit,
    onRemoveSticker: (Int) -> Unit
) {
    fun sd(v: Float): Dp = (v * s).dp
    fun sx(v: Float): TextUnit = (v * s).sp
    var picking by remember(dayKey) { mutableStateOf(false) }
    val shape = RoundedCornerShape(topStart = sd(22f), topEnd = sd(22f))

    Box(Modifier.fillMaxSize()) {
        // 遮罩
        Box(
            Modifier.fillMaxSize().background(Color(0x5C3B2C24))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } }
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .widthIn(max = 520.dp)
                .heightIn(max = maxCardH)
                .shadow(sd(16f), shape)
                .clip(shape)
                .background(season.cell)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = sd(18f), end = sd(18f), top = sd(9f), bottom = sd(18f))
        ) {
            // 拖柄
            Box(
                Modifier.align(Alignment.CenterHorizontally).padding(bottom = sd(10f))
                    .size(width = sd(36f), height = sd(4f))
                    .clip(RoundedCornerShape(sd(2f)))
                    .background(Color(0xFFE3D3C6))
            )

            // 标题行：3月20日 春分            ×
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${month0 + 1}月${day}日", fontSize = sx(20f), fontFamily = serif,
                    fontWeight = FontWeight.Bold, color = season.ink, letterSpacing = sx(1f)
                )
                val t2 = termName ?: if (isToday) "今日" else null
                if (t2 != null) {
                    Text(
                        t2, fontSize = sx(12f), fontFamily = serif, color = season.gold,
                        letterSpacing = sx(1f),
                        modifier = Modifier.padding(start = sd(8f)).padding(top = sd(5f))
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "×", fontSize = sx(18f), color = season.dim,
                    modifier = Modifier.clip(RoundedCornerShape(sd(8f)))
                        .clickable { onDismiss() }
                        .padding(horizontal = sd(8f), vertical = sd(2f))
                )
            }

            Spacer(Modifier.height(sd(10f)))

            // 「这一天」块
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(sd(12f)))
                    .background(season.accentBg)
                    .border(sd(1f), season.sel.copy(alpha = 0.18f), RoundedCornerShape(sd(12f)))
                    .clickable { onEditNote() }
                    .padding(start = sd(11f), end = sd(11f), top = sd(9f), bottom = sd(10f))
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(
                        "这一天", fontSize = sx(10.5f), color = season.dim,
                        letterSpacing = sx(1f), modifier = Modifier.weight(1f)
                    )
                    Text("改写", fontSize = sx(11f), color = season.dim)
                }
                Text(
                    if (data.note.isEmpty()) "写点什么…" else data.note,
                    fontSize = sx(13f),
                    color = if (data.note.isEmpty()) season.dim else season.ink,
                    lineHeight = sx(21.5f),
                    modifier = Modifier.padding(top = sd(3f))
                )
            }

            // 节标题：这天贴了 N 枚 · 每枚写自己的字
            Row(
                Modifier.fillMaxWidth().padding(top = sd(13f), bottom = sd(7f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (data.st.isEmpty()) {
                    Text("这天还没贴贴纸", fontSize = sx(12.5f), color = season.dim, letterSpacing = sx(0.5f))
                } else {
                    Text(
                        "这天贴了 ${data.st.size} 枚",
                        fontSize = sx(12.5f), fontWeight = FontWeight.SemiBold, color = season.ink
                    )
                    Text(" · 每枚写自己的字", fontSize = sx(12f), color = season.dim)
                }
            }

            // 每枚一行：圆章 22 + 它写的字 + 改写 / 撕下
            data.st.forEachIndexed { idx, so ->
                val last = idx == data.st.lastIndex
                Row(
                    Modifier.fillMaxWidth()
                        .drawBehind {
                            if (!last) {
                                val y = size.height - 0.5f
                                drawLine(
                                    color = season.cellLine,
                                    start = Offset(0f, y), end = Offset(size.width, y),
                                    strokeWidth = 1f,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
                                )
                            }
                        }
                        .clickable { onEditSticker(idx) }
                        .padding(horizontal = sd(2f), vertical = sd(7f)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StickerBadge(
                        kind = STICKER_KINDS[so.k],
                        bg = season.stickerPal[so.k % season.stickerPal.size],
                        fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
                        size = sd(22f)
                    )
                    Text(
                        if (so.t.isEmpty()) "没写字" else so.t,
                        fontSize = sx(13f),
                        color = if (so.t.isEmpty()) season.dim else season.ink,
                        modifier = Modifier.weight(1f).padding(start = sd(9f), end = sd(8f))
                    )
                    Text("改写", fontSize = sx(11f), color = season.dim)
                    Spacer(Modifier.width(sd(10f)))
                    Text(
                        "撕下", fontSize = sx(11f), color = season.dim,
                        modifier = Modifier.clip(RoundedCornerShape(sd(6f)))
                            .clickable { onRemoveSticker(idx) }
                            .padding(horizontal = sd(3f), vertical = sd(2f))
                    )
                }
            }

            // 底部按钮
            Box(
                Modifier.padding(top = sd(12f)).fillMaxWidth().height(sd(42f))
                    .clip(RoundedCornerShape(sd(14f)))
                    .background(season.sel)
                    .clickable { picking = !picking },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (picking) "收起" else "＋ 给这天贴一枚",
                    fontSize = sx(13.5f), color = season.onSel, letterSpacing = sx(1f)
                )
            }

            // 15 枚选择区（两行 8／7）
            if (picking) {
                Spacer(Modifier.height(sd(10f)))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = sd(2f)),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    (0 until 8).forEach { k ->
                        PickChip(STICKER_KINDS[k], k, season, sd(34f)) {
                            picking = false
                            onAddSticker(k)
                        }
                    }
                }
                Spacer(Modifier.height(sd(9f)))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = sd(2f)),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    (8 until 15).forEach { k ->
                        PickChip(STICKER_KINDS[k], k, season, sd(34f)) {
                            picking = false
                            onAddSticker(k)
                        }
                    }
                }
            }
        }
    }
}

/** 卡里挑贴纸用的小圆章（点了就贴上去） */
@Composable
private fun PickChip(kind: StickerKind, idx: Int, season: CalSeason, size: Dp, onClick: () -> Unit) {
    StickerBadge(
        kind = kind,
        bg = season.stickerPal[idx % season.stickerPal.size],
        fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
        size = size,
        modifier = Modifier.clip(CircleShape).clickable { onClick() }
    )
}

// ─────────────────────────── 格子／托盘 ───────────────────────────

/** 屏幕坐标 pos 落在哪一天的格子里（只在当前显示的月份里找），没有就 null */
private fun stickerKeyAt(pos: Offset, year: Int, month0: Int, rects: Map<String, Rect>): String? {
    val prefix = "$year-$month0-"
    for ((k, r) in rects) {
        if (k.startsWith(prefix) && r.contains(pos)) return k
    }
    return null
}

@Composable
private fun TrayChip(
    kind: StickerKind, idx: Int, season: CalSeason, size: Dp,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit
) {
    val origin = remember { mutableStateOf(Offset.Zero) }
    StickerBadge(
        kind = kind,
        bg = season.stickerPal[idx % season.stickerPal.size],
        fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
        size = size,
        modifier = Modifier
            .onGloballyPositioned { origin.value = it.boundsInRoot().topLeft }
            .pointerInput(idx) {
                detectDragGestures(
                    onDragStart = { off -> onDragStart(origin.value + off) },
                    onDrag = { change, amt -> change.consume(); onDrag(amt) },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() }
                )
            }
    )
}

@Composable
private fun DayCell(
    modifier: Modifier,
    day: Int,
    col: Int,
    season: CalSeason,
    selected: Boolean,
    hovered: Boolean,
    term: SolarTerm?,
    shape: RoundedCornerShape,
    s: Float,
    serif: FontFamily,
    stickers: List<StickerOn>,
    stickerLifted: Boolean,
    onPick: () -> Unit,
    onBounds: (Rect) -> Unit,
    onStickerDragStart: (Int, Offset) -> Unit,
    onStickerDrag: (Offset) -> Unit,
    onStickerDragEnd: () -> Unit,
    onStickerDragCancel: () -> Unit
) {
    fun sd(v: Float): Dp = (v * s).dp
    fun sx(v: Float): TextUnit = (v * s).sp

    val bg = if (selected || hovered) season.accentBg else season.cell
    val line = if (selected || hovered) season.sel else season.cellLine
    val lineW = if (selected || hovered) sd(1.5f) else sd(1f)
    val multi = stickers.size >= 2

    Box(
        modifier
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .clip(shape)
            .background(bg)
            .border(lineW, line, shape)
            .clickable { onPick() }
    ) {
        // 贴纸先画，数字与节气名压在上面（选中格那枚红圆点不会被贴纸盖住）
        if (stickers.size == 1) {
            val so = stickers[0]
            val origin = remember { mutableStateOf(Offset.Zero) }
            StickerBadge(
                kind = STICKER_KINDS[so.k],
                bg = season.stickerPal[so.k % season.stickerPal.size],
                fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
                size = sd(24f),
                modifier = Modifier.align(Alignment.Center).offset(y = sd(2.5f))
                    // 被拿起来的时候只把原位置那枚藏成透明，节点留着——不然手势节点被移出组合，拖到一半就断了
                    .graphicsLayer { alpha = if (stickerLifted) 0f else 1f }
                    .onGloballyPositioned { origin.value = it.boundsInRoot().topLeft }
                    .pointerInput(so.k) {
                        detectDragGestures(
                            onDragStart = { off -> onStickerDragStart(so.k, origin.value + off) },
                            onDrag = { change, amt -> change.consume(); onStickerDrag(amt) },
                            onDragEnd = { onStickerDragEnd() },
                            onDragCancel = { onStickerDragCancel() }
                        )
                    }
            )
        } else if (multi) {
            // 多枚：12 的小圆章贴格底横排，最多画 3 枚（多的在卡里看）；节气日抬上去避让节气名
            Row(
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = sd(if (term != null) 16f else 6f)),
                horizontalArrangement = Arrangement.spacedBy(sd(1f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                stickers.take(3).forEach { so ->
                    StickerBadge(
                        kind = STICKER_KINDS[so.k],
                        bg = season.stickerPal[so.k % season.stickerPal.size],
                        fg = season.stickerFg, chipBg = season.chipBg, ring = season.chipLine,
                        size = sd(12f)
                    )
                }
            }
        }
        val numColor = when {
            col == 0 -> season.sun
            col == 6 -> season.sat
            else -> season.cellInk
        }
        if (selected) {
            Box(
                Modifier.align(Alignment.TopStart).padding(start = sd(5f), top = sd(4f))
                    .size(if (multi) sd(20f) else sd(23f))
                    .clip(CircleShape).background(season.sel),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "$day", fontSize = if (multi) sx(12f) else sx(13f), fontFamily = serif,
                    fontWeight = FontWeight.Bold, color = season.onSel
                )
            }
        } else {
            Text(
                "$day", fontSize = sx(13f), fontFamily = serif, color = numColor,
                modifier = Modifier.align(Alignment.TopStart).padding(start = sd(7f), top = sd(5f))
            )
        }
        if (term != null && stickers.isEmpty()) {
            TermIcon(
                kind = term.kind, iconSize = sd(21f),
                modifier = Modifier.align(Alignment.Center).offset(y = sd(if (selected) 4f else 1.8f))
            )
        }
        if (term != null) {
            Text(
                term.name, fontSize = sx(11f), fontFamily = serif, color = season.gold,
                letterSpacing = sx(1f), textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = sd(4f))
            )
        }
    }
}
