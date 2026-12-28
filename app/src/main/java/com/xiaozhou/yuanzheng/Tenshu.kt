package com.xiaozhou.yuanzheng

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalContext

/**
 * 1.0.12h：天守阁 —— 日课监管（内番 / 锻冶所 / 修复工场）。
 * 1.0.12i：九格定稿（6 格能用，3 格「暂时没有数据」）＋ 每格五态 ＋ 已读计数 ＋ 校准。
 *
 * 只用「时间」：读「状况」面板右栏每行的 (hh:mm:ss)，不认刀名。
 * 和远征各自独立：远征读左栏，天守阁读右栏。
 * 读图（TenshuReader）、存盘与到点提醒后面接进来。
 */
object Tenshu {

    /** 9 个槽：0 = 内番；1..4 = 锻冶所一~四；5..8 = 修复工场一~四 */
    const val NAIBAN = 0
    const val TANJI_FIRST = 1
    const val TANJI_LAST = 4
    const val SHUUFU_FIRST = 5
    const val SHUUFU_LAST = 8

    val SLOT_NAMES = listOf(
        "内番",
        "锻冶所一", "锻冶所二", "锻冶所三", "锻冶所四",
        "修复工场一", "修复工场二", "修复工场三", "修复工场四"
    )

    /**
     * 1.0.12i：本丸资源只够 6 格 —— 锻冶所四(4)、修复工场三(7)、修复工场四(8)
     * 固定写「暂时没有数据」：不识别、不进校准、不算已读、不进已读分母。
     */
    val NO_DATA_SLOTS = setOf(4, 7, 8)
    val VALID_SLOTS = (0..8).filter { it !in NO_DATA_SLOTS }
    val VALID_COUNT = VALID_SLOTS.size // 6

    // 每格六态
    const val ST_NONE = 0     // 还没读
    const val ST_RUN = 1      // 在跑
    const val ST_IDLE = 2     // 空闲
    const val ST_CHECK = 3    // 要核对（有墨迹但没读成）—— 不算已读
    const val ST_NO_DATA = 4  // 暂时没有数据（占位）
    const val ST_DONE = 5     // 1.0.12o：已完成（待收）—— 锻刀读到「完成」、或到点还没收

    val state = IntArray(9) { if (it in NO_DATA_SLOTS) ST_NO_DATA else ST_NONE }

    /** 每个槽的到点绝对时刻（毫秒）；0 = 不在跑 */
    val dueAt = LongArray(9)

    /** 最近一次读数的时刻；0 = 还没读过 */
    @Volatile
    var readAt: Long = 0L

    /** 1.0.12o：存盘用 —— App 启动/闹钟唤醒时 set，之后 save 往这里写 */
    @Volatile
    private var appCtx: android.content.Context? = null

    /** 读取中（TenshuReader 接上后用） */
    @Volatile
    var reading: Boolean = false

    /**
     * 1.0.12k：「开始监管」开关的内存镜像 —— CaptureService 每帧只看这个（不读 prefs）。
     * 跟 prefs.tenshuMonitoring 同步：开关切换时写、App 启动时按 prefs 同步一次。
     */
    @Volatile
    var monitoring: Boolean = false

    /**
     * 1.0.12k：把一帧右栏读数写进来（多帧互补，不覆盖已有结论）：
     *   RUN   → dueAt = now + 剩余，state = 在跑
     *   IDLE  → dueAt = 0，state = 空闲
     *   CHECK → 只在原来还没读（ST_NONE）时写「要核对」；不覆盖已有结论
     *   NONE  → 不动
     */

    /** 1.0.12r：本次读取（一轮）里各格有没有读到过结论 —— 盘上旧读数不算。
     *  原来「读全」看的是全局盘上状态：上一轮已经读全过 → 这一轮有一格读成「要核对」时，
     *  那一格状态还是旧的在跑，「读全」直接成立 → 采集一轮就收工，再也没重试。 */
    private val roundSeen = BooleanArray(9)

    /** 新一轮读取开始（CaptureService 每次启动调）：清本轮已读记录 */
    fun beginRound() {
        synchronized(this) { for (i in roundSeen.indices) roundSeen[i] = false }
    }

    /** 本轮读到过结论的格数（在跑 / 空闲 / 已完成） */
    fun roundCount(): Int = synchronized(this) { VALID_SLOTS.count { roundSeen[it] } }

    /** 本轮六格都读到过结论 → 才算这次读全 */
    fun roundAll(): Boolean = synchronized(this) { VALID_SLOTS.all { roundSeen[it] } }

    /** 1.0.12v：本轮没读到的格名（超时收工时浮窗用来提示「哪一格没读到」） */
    fun roundMissingNames(): List<String> = synchronized(this) {
        VALID_SLOTS.filter { !roundSeen[it] }.map { SLOT_NAMES[it] }
    }

    /**
     * 1.0.14a（12-26 玩家要的）：一键清空天守阁读数 —— 六格回到「还没读」、「上次读数」归零。
     * 只清这一页：计时器不受影响。清掉就是为了重读，监管照旧不用停；
     * 清完把天守阁的到点闹钟一起撤（rebuild 里按现在数据重排）。
     */
    fun clearAll() {
        synchronized(this) {
            for (i in 0..8) {
                if (isNoData(i)) { state[i] = ST_NO_DATA; dueAt[i] = 0L; roundSeen[i] = false; continue }
                state[i] = ST_NONE
                dueAt[i] = 0L
                roundSeen[i] = false
            }
        }
        readAt = 0L
        save()
        appCtx?.let { Alarms.rebuild(it) }
    }

    /**
     * 1.0.14b（12-26 小昼要的）：天守阁校准页「清除这一格」——只清这一格。
     * 别的格、计时器、「开始监管」开关都不动；清掉就是为了重读，清完照常监管。
     * 六格全回到「还没读」时「上次读数」才一起归零；还有别的格留着读数就保持原样。
     */
    fun clearSlot(i: Int) {
        if (i !in 0..8 || isNoData(i)) return
        synchronized(this) {
            state[i] = ST_NONE
            dueAt[i] = 0L
            roundSeen[i] = false
        }
        if (VALID_SLOTS.none { it != i && statusOf(it) != ST_NONE }) readAt = 0L
        save()
        appCtx?.let { Alarms.rebuild(it) }
    }

    fun applyFrame(cells: List<TenshuReader.Cell>, now: Long) {
        var any = false
        var changed = false
        for (c in cells) {
            val i = c.slot
            if (i !in 0..8 || isNoData(i)) continue
            when (c.state) {
                ST_RUN -> {
                    if (c.remainSec > 0) {
                        val nd = now + c.remainSec * 1000L
                        if (state[i] != ST_RUN || dueAt[i] <= 0L || kotlin.math.abs(dueAt[i] - nd) > 1200L) changed = true
                        dueAt[i] = nd
                        state[i] = ST_RUN
                        synchronized(this) { roundSeen[i] = true }
                        any = true
                    }
                }
                ST_IDLE -> {
                    if (state[i] != ST_IDLE || dueAt[i] != 0L) changed = true
                    dueAt[i] = 0L
                    state[i] = ST_IDLE
                    synchronized(this) { roundSeen[i] = true }
                    any = true
                }
                ST_DONE -> {
                    // 1.0.12o：读到「完成」→ 已完成（待收）；收掉/重新派之前一直停在这儿
                    if (state[i] != ST_DONE || dueAt[i] != 0L) changed = true
                    dueAt[i] = 0L
                    state[i] = ST_DONE
                    synchronized(this) { roundSeen[i] = true }
                    any = true
                }
                ST_CHECK -> {
                    if (state[i] == ST_NONE && dueAt[i] <= 0L) {
                        state[i] = ST_CHECK
                        any = true
                        changed = true
                    }
                }
            }
        }
        if (any) readAt = now
        if (changed) {
            save()
            syncAlarms()
        }
    }

    // ── 1.0.12o：读数存盘（App 重启/被清理后读数还在）────────────────

    /** 从盘上读回 6 格状态与到点时刻（App 启动、闹钟唤醒时调） */
    fun load(ctx: android.content.Context) {
        appCtx = ctx.applicationContext
        val sp = ctx.applicationContext.getSharedPreferences("yz", android.content.Context.MODE_PRIVATE)
        val sts = (sp.getString("tenshu_state", "") ?: "").split(",")
        val dus = (sp.getString("tenshu_due", "") ?: "").split(",")
        for (i in 0..8) {
            if (isNoData(i)) { state[i] = ST_NO_DATA; dueAt[i] = 0L; continue }
            val s = sts.getOrNull(i)?.toIntOrNull() ?: ST_NONE
            state[i] = if (s == ST_NO_DATA) ST_NONE else s
            dueAt[i] = dus.getOrNull(i)?.toLongOrNull() ?: 0L
        }
        readAt = sp.getLong("tenshu_read_at", 0L)
    }

    /** 把 6 格状态/到点时刻写盘（失败不影响内存） */
    fun save() {
        val c = appCtx ?: return
        runCatching {
            c.getSharedPreferences("yz", android.content.Context.MODE_PRIVATE).edit()
                .putString("tenshu_state", state.joinToString(","))
                .putString("tenshu_due", dueAt.joinToString(","))
                .putLong("tenshu_read_at", readAt)
                .apply()
        }
    }

    /** 闹钟模式下状态一变就重排（常驻模式由 MonitorService 每秒看） */
    private fun syncAlarms() {
        val c = appCtx ?: return
        val p = Prefs(c)
        if (!p.useService && p.tenshuMonitoring) Alarms.scheduleAll(c)
    }

    /**
     * 1.0.12o：后台怎么跑 —— 远征「开始监控」或天守阁「开始监管」任一开着，
     * 就按 prefs.useService 起常驻服务或排闹钟；只开监管、监控没开时天守阁提醒也照跑。
     */
    fun syncBackground(ctx: android.content.Context) {
        val p = Prefs(ctx)
        val wants = p.monitoring || p.tenshuMonitoring
        if (!wants) {
            if (p.useService) MonitorService.stop(ctx) else Alarms.cancelAll(ctx)
            return
        }
        if (p.useService) {
            Alarms.cancelAll(ctx)
            MonitorService.start(ctx)
        } else {
            MonitorService.stop(ctx)
            Alarms.scheduleAll(ctx)
        }
        if (FloatingService.canOverlay(ctx)) FloatingService.show(ctx)
    }

    /** 这个槽的「到点提醒」开没开：内番 / 锻刀（1–4 一个总开关）/ 修复 */
    fun isNotifyOn(p: Prefs, i: Int): Boolean = when (i) {
        NAIBAN -> p.tenshuNotifyNaiban
        in TANJI_FIRST..TANJI_LAST -> p.tenshuNotifyTanji
        else -> p.tenshuNotifyShuufu
    }

    /** 最近一个还在跑的槽（常驻条文案用）；没有 → null */
    fun nextRun(now: Long): Pair<Int, Long>? {
        var bi = -1
        var bd = Long.MAX_VALUE
        for (i in VALID_SLOTS) {
            val d = dueAt[i]
            if (statusOf(i) == ST_RUN && d > now && d < bd) { bi = i; bd = d }
        }
        return if (bi < 0) null else bi to bd
    }

    fun isNoData(i: Int): Boolean = i in NO_DATA_SLOTS

    fun statusOf(i: Int): Int = when {
        isNoData(i) -> ST_NO_DATA
        dueAt[i] > 0L -> ST_RUN
        else -> state[i]
    }

    /** 有结论（在跑 / 空闲 / 已完成）才算已读；要核对 / 还没读不算 */
    fun isRead(i: Int): Boolean {
        val s = statusOf(i)
        return s == ST_RUN || s == ST_IDLE || s == ST_DONE
    }

    fun readCount(): Int = VALID_SLOTS.count { isRead(it) }

    fun allRead(): Boolean = readCount() == VALID_COUNT

    /** 校准：这一格空闲 */
    fun markIdle(i: Int) {
        if (isNoData(i)) return
        dueAt[i] = 0L
        state[i] = ST_IDLE
        readAt = System.currentTimeMillis()
        save()
        syncAlarms()
    }

    /** 校准：这一格在跑（remainMs = 还剩多少毫秒，从 at 起算） */
    fun markDue(i: Int, remainMs: Long, at: Long) {
        if (isNoData(i)) return
        if (remainMs <= 0L) { markIdle(i); return }
        dueAt[i] = at + remainMs
        state[i] = ST_RUN
        readAt = at
        save()
        syncAlarms()
    }

    /** 1.0.12o：到点（提醒响过）→ 已完成（待收）；一直不收就停在这儿，不再重复响 */
    fun markDone(i: Int) {
        if (isNoData(i)) return
        dueAt[i] = 0L
        state[i] = ST_DONE
        save()
        syncAlarms()
    }

    /** 剩余毫秒：> 0 在跑；<= 0 空闲（或已到点） */
    fun remainOf(i: Int, now: Long): Long {
        val d = dueAt[i]
        return if (d <= 0L) 0L else (d - now).coerceAtLeast(0L)
    }
}

/** 一格的状态文案（天守阁页 / 校准列表 共用） */
fun tenshuStatusText(i: Int, now: Long): String = when (Tenshu.statusOf(i)) {
    Tenshu.ST_RUN -> {
        val r = Tenshu.remainOf(i, now)
        if (r <= 0L) "已完成（待收）" else fmtClock((r / 1000L).toInt())
    }
    Tenshu.ST_IDLE -> "空闲"
    Tenshu.ST_DONE -> "已完成（待收）"
    Tenshu.ST_CHECK -> "要核对"
    Tenshu.ST_NO_DATA -> "暂时没有数据"
    else -> "还没读"
}

/** 一格的状态颜色 */
fun tenshuStatusColor(i: Int): Color = when (Tenshu.statusOf(i)) {
    Tenshu.ST_RUN -> TXT
    Tenshu.ST_IDLE -> FAINT
    Tenshu.ST_DONE -> BLUE
    Tenshu.ST_CHECK -> AMBER
    else -> FAINT
}

/** 1.0.12o：读图得到的 Cell → 文案（自学习/测试读数页右栏用） */
fun tshCellText(c: TenshuReader.Cell): String = when (c.state) {
    Tenshu.ST_RUN -> if (c.remainSec <= 0) "已完成（待收）" else c.text
    Tenshu.ST_DONE -> "已完成（待收）"
    Tenshu.ST_IDLE -> "空闲"
    Tenshu.ST_CHECK -> "要核对"
    else -> "还没读"
}

/** 天守阁页面：三块（内番 / 锻冶所 / 修复工场），各带一个提醒开关；页顶「开始监管」 */
@Composable
fun TenshuScreen(
    name: String,
    now: Long,
    prefs: Prefs,
    tab: Int,
    onTab: (Int) -> Unit,
    onSettings: () -> Unit,
    onCalibrate: (Int) -> Unit = {},
    adjName: String = "副官",
) {
    var onNaiban by remember { mutableStateOf(prefs.tenshuNotifyNaiban) }
    var onTanji by remember { mutableStateOf(prefs.tenshuNotifyTanji) }
    var onShuufu by remember { mutableStateOf(prefs.tenshuNotifyShuufu) }
    // 1.0.12i：「开始监管」独立开关（跟远征的「开始监控」各管各的）
    var watching by remember { mutableStateOf(prefs.tenshuMonitoring) }
    var askClearAll by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp

        Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)) {
            Spacer(Modifier.height(if (compact) 24.dp else 32.dp))

            val hasTshData = Tenshu.VALID_SLOTS.any { Tenshu.statusOf(it) != Tenshu.ST_NONE } || Tenshu.readAt > 0L
            Row(verticalAlignment = Alignment.Bottom) {
                Text(name, fontSize = (if (compact) 24 else 28).sp,
                    fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.weight(1f))
                // 1.0.14a（12-26 玩家要的）：一键清空天守阁读数（只清这一页）
                if (hasTshData) {
                    Text("清空", fontSize = 13.sp, color = RED,
                        modifier = Modifier
                            .clickable { askClearAll = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp))
                }
                Text("设置", fontSize = 13.sp, color = BLUE,
                    modifier = Modifier
                        .clickable { onSettings() }
                        .padding(horizontal = 8.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(3.dp))
            Text("日课监管 · 只读时间，读的是状况面板右栏", fontSize = 12.sp, color = DIM)
            Spacer(Modifier.height(if (compact) 10.dp else 13.dp))

            // 1.0.12i：页顶「开始监管」开关
            Row(
                Modifier.fillMaxWidth()
                    .background(if (watching) Color(0xFFEAF0FF) else CARD, RoundedCornerShape(14.dp))
                    .border(1.dp, if (watching) BLUE else STROKE, RoundedCornerShape(14.dp))
                    .padding(horizontal = if (compact) 14.dp else 17.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("开始监管", fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        color = if (watching) BLUE else TXT)
                    Text("只管日课 · 跟远征的「开始监控」各管各的", fontSize = 11.sp, color = DIM)
                }
                Switch(
                    checked = watching,
                    onCheckedChange = {
                        watching = it
                        prefs.tenshuMonitoring = it
                        Tenshu.monitoring = it
                        // 1.0.12o：只开监管、远征监控没开时，天守阁提醒也起后台（常驻/闹钟按设置）
                        Tenshu.syncBackground(ctx)
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = BLUE)
                )
            }
            Spacer(Modifier.height(10.dp))

            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                TenshuGroup(
                    title = "内番",
                    sub = "1 个位置 · 一个总倒计时",
                    notify = onNaiban,
                    onNotify = { onNaiban = it; prefs.tenshuNotifyNaiban = it },
                    compact = compact
                ) {
                    TenshuSlotRow(Tenshu.NAIBAN, now, compact, onCalibrate)
                }
                Spacer(Modifier.height(10.dp))

                TenshuGroup(
                    title = "锻冶所",
                    sub = "3 个位置 · 第 4 位暂时没有数据",
                    notify = onTanji,
                    onNotify = { onTanji = it; prefs.tenshuNotifyTanji = it },
                    compact = compact
                ) {
                    for (i in Tenshu.TANJI_FIRST..Tenshu.TANJI_LAST) {
                        TenshuSlotRow(i, now, compact, onCalibrate)
                    }
                }
                Spacer(Modifier.height(10.dp))

                TenshuGroup(
                    title = "修复工场",
                    sub = "2 个位置 · 后两位暂时没有数据",
                    notify = onShuufu,
                    onNotify = { onShuufu = it; prefs.tenshuNotifyShuufu = it },
                    compact = compact
                ) {
                    for (i in Tenshu.SHUUFU_FIRST..Tenshu.SHUUFU_LAST) {
                        TenshuSlotRow(i, now, compact, onCalibrate)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("在游戏里打开「状况」面板，点悬浮窗的「读取状况」就一起读了。",
                    fontSize = 11.sp, color = FAINT)
                Text("点某一格可以直接校准它。", fontSize = 11.sp, color = FAINT)
                // 1.0.12v（UI）：下面这大片空着 —— 直接放一个「读取状况」入口，不用再进设置找
                Spacer(Modifier.height(12.dp))
                val readingNow = RecogState.running
                Box(
                    Modifier.fillMaxWidth().height(44.dp)
                        .background(
                            if (readingNow) Color(0xFFFDF1F1) else Color(0xFFF1F5FF),
                            RoundedCornerShape(22.dp)
                        )
                        .border(
                            1.dp,
                            if (readingNow) RED.copy(alpha = 0.55f) else BLUE.copy(alpha = 0.45f),
                            RoundedCornerShape(22.dp)
                        )
                        .clickable { readStatusEntryClick(ctx) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (readingNow) "停止读取" else "把「读取状况」放到屏幕上",
                        fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        color = if (readingNow) RED else BLUE
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        readingNow -> "正在读。读完在悬浮按钮上点一下，或在这儿点「停止读取」。"
                        FloatingService.canOverlay(ctx) ->
                            "屏幕边上那颗「读取状况」就出来了 —— 进游戏、点开状况、点它。"
                        else ->
                            "第一次要先给「显示在其他应用上层」的权限（这一步系统不让我们代开），给一次就长期有效。"
                    },
                    fontSize = 10.sp, color = FAINT, lineHeight = 15.sp
                )
                Spacer(Modifier.height(6.dp))
            }

            // 1.0.12i：读数状态行 —— 跟远征计时器同一套语气
            val cnt = Tenshu.readCount()
            val ago = if (Tenshu.readAt > 0L)
                " · 上次读数 ${fmtClock(((now - Tenshu.readAt).coerceAtLeast(0L) / 1000L).toInt())} 前"
            else ""
            val line = when {
                Tenshu.reading -> "正在读取… 已读 $cnt/${Tenshu.VALID_COUNT}"
                cnt == 0 -> "还没读数 · 读一次之后这里开始走"
                Tenshu.allRead() -> "已读全 $cnt/${Tenshu.VALID_COUNT}$ago"
                else -> "还没读全 $cnt/${Tenshu.VALID_COUNT}$ago"
            }
            Text(
                line,
                fontSize = 11.sp,
                color = when {
                    cnt == 0 -> FAINT
                    Tenshu.allRead() -> BLUE
                    else -> AMBER
                }
            )
            Spacer(Modifier.height(8.dp))
            BottomTabBar(tab, onTab, name, adjName)
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
        }
    }

    // 1.0.14a（12-26 玩家要的）：清空天守阁读数 —— 先问一次，不能一点就没了
    if (askClearAll) {
        AlertDialog(
            onDismissRequest = { askClearAll = false },
            containerColor = CARD,
            title = {
                Text("清空天守阁读数？", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT)
            },
            text = {
                Text("内番、锻冶所、修复工场的读数都会清回「还没读」，「上次读数」也一起清掉。计时器不受影响；清空后照旧监管，重读能再读回来。",
                    fontSize = 13.sp, color = DIM)
            },
            confirmButton = {
                TextButton(onClick = {
                    Tenshu.clearAll()
                    for (i in 0..8) {
                        Notifier.cancel(ctx, 500 + i)
                        Notifier.cancel(ctx, 600 + i)
                    }
                    askClearAll = false
                }) { Text("清空", color = RED, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { askClearAll = false }) { Text("算了", color = DIM) }
            }
        )
    }
}

/** 一类（内番 / 锻冶所 / 修复工场）一张卡：抬头 + 提醒开关 + 若干行 */
@Composable
private fun TenshuGroup(
    title: String,
    sub: String,
    notify: Boolean,
    onNotify: (Boolean) -> Unit,
    compact: Boolean,
    rows: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(CARD, RoundedCornerShape(14.dp))
            .border(1.dp, STROKE, RoundedCornerShape(14.dp))
            .padding(horizontal = if (compact) 14.dp else 17.dp,
                     vertical = if (compact) 10.dp else 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TXT)
                Text(sub, fontSize = 11.sp, color = DIM)
            }
            Text(if (notify) "到点提醒" else "不提醒", fontSize = 11.sp,
                color = if (notify) BLUE else FAINT)
            Spacer(Modifier.width(6.dp))
            Switch(
                checked = notify,
                onCheckedChange = onNotify,
                colors = SwitchDefaults.colors(checkedTrackColor = BLUE)
            )
        }
        Spacer(Modifier.height(4.dp))
        rows()
    }
}

/** 一个槽位一行：名字 + 状态（倒计时 / 空闲 / 要核对 / 还没读 / 暂时没有数据）；能用的格点一下去校准 */
@Composable
private fun TenshuSlotRow(i: Int, now: Long, compact: Boolean, onCalibrate: (Int) -> Unit = {}) {
    val noData = Tenshu.isNoData(i)
    val st = Tenshu.statusOf(i)
    Row(
        Modifier.fillMaxWidth()
            .then(if (noData) Modifier else Modifier.clickable { onCalibrate(i) })
            .padding(vertical = if (compact) 5.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(Tenshu.SLOT_NAMES[i], fontSize = 13.sp, color = if (noData) FAINT else TXT)
        Spacer(Modifier.weight(1f))
        when (st) {
            Tenshu.ST_RUN -> {
                val r = Tenshu.remainOf(i, now)
                if (r <= 0L) Text("已完成（待收）", fontSize = 12.sp, color = BLUE)
                else Text(
                    fmtClock((r / 1000L).toInt()),
                    fontSize = (if (compact) 16 else 17).sp,
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, color = TXT
                )
            }
            Tenshu.ST_IDLE -> Text("空闲", fontSize = 12.sp, color = FAINT)
            Tenshu.ST_DONE -> Text("已完成（待收）", fontSize = 12.sp, color = BLUE)
            Tenshu.ST_CHECK -> Text("要核对", fontSize = 12.sp, color = AMBER)
            Tenshu.ST_NO_DATA -> Text("暂时没有数据", fontSize = 11.sp, color = FAINT)
            else -> Text("还没读", fontSize = 12.sp, color = FAINT)
        }
        if (!noData) Text(" ›", fontSize = 12.sp, color = FAINT)
    }
}

/**
 * 1.0.12i：天守阁校准列表 —— 6 个能用位置，点一格进去校准。
 * 1.0.12o：可从相册选一张状况页截图先试读右栏六格，点不对的格带图进去校准。
 * 从副官页「{天守阁名} 校准」进来。
 */
@Composable
fun TenshuCalListScreen(
    name: String,
    now: Long,
    onPick: (Int, Bitmap?, Long) -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val tsh = remember { TenshuReader(ctx) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var at by remember { mutableStateOf(0L) }
    var tCells by remember { mutableStateOf<List<TenshuReader.Cell>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val b = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (b != null) {
                bmp = b
                at = System.currentTimeMillis()
                tCells = runCatching { tsh.read(b) }.getOrNull()
            }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp
        Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.clickable { onBack() }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("$name 校准", fontSize = 14.sp, color = DIM)
            }
            Spacer(Modifier.height(4.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("$name 校准", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(4.dp))
                Text("点哪一格就校准哪一格（时间 / 空闲）。暂时没有数据的 3 个位置不在这里。",
                    fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { pick.launch("image/*") },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BLUE)
                    ) { Text("从相册选一张", fontSize = 13.sp, color = Color.White) }
                    Spacer(Modifier.width(10.dp))
                    Text("选状况页截图先试读，点不对的格带图进去校准",
                        fontSize = 10.sp, color = FAINT)
                }
                if (bmp != null) {
                    Spacer(Modifier.height(8.dp))
                    ShotImage(bmp!!)
                }
                Spacer(Modifier.height(10.dp))

                Column(
                    Modifier.fillMaxWidth()
                        .background(CARD, RoundedCornerShape(14.dp))
                        .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    Tenshu.VALID_SLOTS.forEach { i ->
                        val cell = tCells?.firstOrNull { it.slot == i }
                        val txt = if (cell != null) tshCellText(cell) else tenshuStatusText(i, now)
                        val col = if (cell != null) {
                            when (cell.state) {
                                Tenshu.ST_RUN -> TXT
                                Tenshu.ST_IDLE -> FAINT
                                Tenshu.ST_DONE -> BLUE
                                Tenshu.ST_CHECK -> AMBER
                                else -> FAINT
                            }
                        } else tenshuStatusColor(i)
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onPick(i, bmp, at) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(Tenshu.SLOT_NAMES[i], fontSize = 14.sp, color = TXT,
                                modifier = Modifier.weight(1f))
                            Text(txt, fontSize = 13.sp, color = col,
                                fontFamily = if (cell?.state == Tenshu.ST_RUN ||
                                    (cell == null && Tenshu.statusOf(i) == Tenshu.ST_RUN)) FontFamily.Monospace
                                else FontFamily.Default)
                            Text(" ›", fontSize = 13.sp, color = BLUE)
                        }
                        if (i != Tenshu.VALID_SLOTS.last())
                            Box(Modifier.fillMaxWidth().height(1.dp).background(STROKE))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("暂时没有数据：${Tenshu.NO_DATA_SLOTS.sorted().joinToString("、") { Tenshu.SLOT_NAMES[it] }}",
                    fontSize = 11.sp, color = FAINT)
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

/**
 * 1.0.12i：天守阁校准页（照远征的 CalibrateScreen）。
 * 拨时/分/秒，或者点「这一格空闲」；保存后立刻写状态，并计入已读。
 * 1.0.12o：同远征校准页一样带截图；填对保存后把这格 6 个数字学进字库（手动样本 `_m`）。
 */
@Composable
fun TenshuCalibrateScreen(slot: Int, shot: Bitmap?, shotAt: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }
    val reader = remember { TenshuReader(ctx) }
    val now0 = System.currentTimeMillis()
    val remainSec0 = (Tenshu.remainOf(slot, now0) / 1000L).toInt()
    var hh by remember(slot) { mutableStateOf((remainSec0 / 3600).coerceIn(0, 23)) }
    var mm by remember(slot) { mutableStateOf(((remainSec0 % 3600) / 60).coerceIn(0, 59)) }
    var ss by remember(slot) { mutableStateOf((remainSec0 % 60).coerceIn(0, 59)) }
    var idle by remember(slot) { mutableStateOf(Tenshu.statusOf(slot) == Tenshu.ST_IDLE) }
    // 1.0.12o：带过来的那一帧（没有就退回最近读到的那一帧），跟远征校准页同一套
    val bmp = remember(shot) {
        shot ?: runCatching {
            RecogState.shotPath.takeIf { it.isNotBlank() }?.let { BitmapFactory.decodeFile(it) }
        }.getOrNull()
    }
    val at = if (shotAt > 0) shotAt else RecogState.shotAt
    // 1.0.12o：这次校准刚存的样本（非空 → 弹框；填错了能清掉这次、留本页重填）
    var savedNow by remember { mutableStateOf<List<String>?>(null) }
    // 1.0.14b：清除这一格（先弹一次确认）
    var askClear by remember { mutableStateOf(false) }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp
        Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.clickable { onBack() }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text("校准 · ${Tenshu.SLOT_NAMES[slot]}", fontSize = 14.sp, color = DIM)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("把这一格的时间拨对（没在跑就点「这一格空闲」）",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(4.dp))
                Text("时间照游戏里这一格显示的一模一样地拨（时:分:秒）；存完这一格立刻写对，并计入已读。",
                    fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(10.dp))
                Text("现在是：${tenshuStatusText(slot, now0)}", fontSize = 12.sp,
                    color = tenshuStatusColor(slot))
                Spacer(Modifier.height(8.dp))
                if (bmp != null) {
                    ShotImage(bmp)
                    Spacer(Modifier.height(4.dp))
                    Text("上面就是这一帧（填对保存时把这格的数字学进字库）", fontSize = 10.sp, color = FAINT)
                } else {
                    Text("这次没有截图 —— 直接照游戏里那一格显示的时间填。", fontSize = 11.sp, color = FAINT)
                }
                Spacer(Modifier.height(12.dp))

                // 「这一格空闲」开关（对应远征的「在家待机」）
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (idle) Color(0xFFEAF0FF) else CARD, RoundedCornerShape(12.dp))
                        .border(1.dp, if (idle) BLUE else STROKE, RoundedCornerShape(12.dp))
                        .clickable { idle = !idle }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("这一格空闲", fontSize = 14.sp,
                            fontWeight = if (idle) FontWeight.Bold else FontWeight.Normal,
                            color = if (idle) BLUE else TXT)
                        Text("没在跑 · 没有倒计时", fontSize = 11.sp, color = DIM)
                    }
                    if (idle) Text("已选", fontSize = 11.sp, color = BLUE)
                }
                Spacer(Modifier.height(10.dp))

                if (idle) {
                    Text("存完这一格显示「空闲」，不排提醒。", fontSize = 11.sp, color = DIM)
                    Spacer(Modifier.height(10.dp))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StepCol("时", hh, 0, 23) { hh = it }
                        Spacer(Modifier.width(6.dp))
                        StepCol("分", mm, 0, 59) { mm = it }
                        Spacer(Modifier.width(6.dp))
                        StepCol("秒", ss, 0, 59) { ss = it }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                // 1.0.14b（12-26 小昼要的）：清除这一格 —— 跟计时器详情页「清除这一队」同一行样式
                val hasSlotData = !Tenshu.isNoData(slot) && Tenshu.statusOf(slot) != Tenshu.ST_NONE
                if (hasSlotData) {
                    Row(
                        Modifier.fillMaxWidth().clickable { askClear = true }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("这一格读错了、想重新读？", fontSize = 12.sp, color = FAINT,
                            modifier = Modifier.weight(1f))
                        Text("清除这一格", fontSize = 13.sp, color = RED, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Button(
                onClick = {
                    if (idle) {
                        Tenshu.markIdle(slot)
                        YzLog.d("YZ", "TSH CAL ${Tenshu.SLOT_NAMES[slot]} 空闲")
                        Toast.makeText(ctx, "存好了", Toast.LENGTH_SHORT).show()
                        onBack()
                    } else {
                        val sec = hh * 3600 + mm * 60 + ss
                        val clock = "%02d%02d%02d".format(hh, mm, ss)
                        Tenshu.markDue(slot, sec * 1000L, System.currentTimeMillis())
                        val saved = if (bmp != null) runCatching {
                            reader.learnFromShot(bmp, slot, clock)
                        }.getOrDefault(emptyList()) else emptyList()
                        YzLog.d("YZ", "TSH CAL ${Tenshu.SLOT_NAMES[slot]} $clock 学样本=${saved.size} shotAt=$at")
                        if (saved.isEmpty()) {
                            Toast.makeText(ctx, "存好了", Toast.LENGTH_SHORT).show()
                            onBack()
                        } else savedNow = saved
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BLUE)
            ) { Text(if (idle) "存为这一格空闲" else "照这个校准", fontSize = 16.sp, color = Color.White) }
            Spacer(Modifier.height(12.dp))
        }
    }
    // 1.0.12o：这次样本已存 → 提示；填错了能清掉这次、留本页重填
    savedNow?.let { list ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("这次样本已存好", fontSize = 16.sp, color = TXT) },
            text = {
                Column {
                    Text("共 ${list.size} 条 · 数字 ${list.size} 条", fontSize = 13.sp, color = TXT)
                    Spacer(Modifier.height(6.dp))
                    Text("要是填错了，现在就能把这次存的清掉，留在这一页重填。",
                        fontSize = 12.sp, color = DIM)
                }
            },
            confirmButton = {
                TextButton(onClick = { savedNow = null; onBack() }) {
                    Text("好了", fontSize = 14.sp, color = BLUE)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    val n = panel.deleteSamples(list)
                    YzLog.d("YZ", "TSH CAL ${Tenshu.SLOT_NAMES[slot]} 清掉这次样本 $n 条")
                    savedNow = null
                }) {
                    Text("清掉这次、重填", fontSize = 14.sp, color = RED)
                }
            }
        )
    }
    // 1.0.14b：清除这一格 —— 只清这一格，别的格和计时器都不动；清完回天守阁页
    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            containerColor = CARD,
            title = {
                Text("清除「${Tenshu.SLOT_NAMES[slot]}」这一格？",
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT)
            },
            text = {
                Text("清除后这一格变回「还没读」，倒计时和状态都不再显示；别的格和计时器不受影响。下次读一次会重新读出来。",
                    fontSize = 13.sp, color = DIM)
            },
            confirmButton = {
                TextButton(onClick = {
                    Tenshu.clearSlot(slot)
                    Notifier.cancel(ctx, 500 + slot)
                    Notifier.cancel(ctx, 600 + slot)
                    YzLog.d("YZ", "TSH CLEAR ONE ${Tenshu.SLOT_NAMES[slot]}")
                    askClear = false
                    onBack()
                }) { Text("清除", color = RED, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { askClear = false }) { Text("算了", color = DIM) }
            }
        )
    }
}

/**
 * 天守阁自己的设置页（独立于远征的设置）。
 * 1.0.12o：照远征设置页补齐 ——
 *   名字、提示音（含自定义铃声）是天守阁自己的一份；
 *   提醒方式、响铃/震动、提前多久跟远征共用同一套设置。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TenshuSettingsScreen(
    prefs: Prefs,
    name: String,
    onRename: (String) -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    var showRename by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(name) }
    var onNaiban by remember { mutableStateOf(prefs.tenshuNotifyNaiban) }
    var onTanji by remember { mutableStateOf(prefs.tenshuNotifyTanji) }
    var onShuufu by remember { mutableStateOf(prefs.tenshuNotifyShuufu) }
    var lead by remember { mutableStateOf(prefs.tenshuLead) }
    var useService by remember { mutableStateOf(prefs.useService) }
    var soundOn by remember { mutableStateOf(prefs.soundOn) }
    var vibrateOn by remember { mutableStateOf(prefs.vibrateOn) }
    var tone by remember { mutableStateOf(prefs.tenshuTone) }
    var customName by remember { mutableStateOf(prefs.tenshuCustomName) }

    // 闹钟模式下改了会影响的项 → 重排
    fun rearm() {
        if (!prefs.useService && prefs.tenshuMonitoring) Alarms.scheduleAll(ctx)
    }

    // 天守阁自己的自定义铃声：复制进音乐库时单独命名（不动远征那份）
    val pickSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val nm = SoundImport.displayName(ctx, uri)
            val newUri = SoundImport.import(ctx, uri, nm, prefix = "${name}铃声")
            if (newUri == null) {
                Toast.makeText(ctx, "这个文件没能拷进来，换一个试试", Toast.LENGTH_SHORT).show()
            } else {
                SoundImport.deleteOld(ctx, prefs.tenshuCustomUri)
                prefs.tenshuCustomUri = newUri.toString()
                prefs.tenshuCustomName = nm
                prefs.tenshuTone = "custom"
                customName = nm
                tone = "custom"
                Sounder.play(ctx, "custom", reps = 1, customUri = prefs.tenshuCustomUri)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(BG).systemBarsPadding()
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.TopCenter
        ) {
            val compact = maxWidth < 372.dp
            val side: Dp = if (compact) 16.dp else 22.dp
            Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)) {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.clickable { onBack() }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Text("$name 设置", fontSize = 14.sp, color = DIM)
                }
                Spacer(Modifier.height(4.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text("$name 设置", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TXT)
                    Spacer(Modifier.height(4.dp))
                    Text("只读状况面板右栏的时间（内番 / 锻刀 / 修复）；和远征各自独立。",
                        fontSize = 11.sp, color = DIM)
                    Spacer(Modifier.height(14.dp))

                    TsSectionTitle("名字")
                    Column(
                        Modifier.fillMaxWidth()
                            .background(CARD, RoundedCornerShape(14.dp))
                            .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                            .clickable { draft = name; showRename = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("这一页叫什么", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TXT)
                                Spacer(Modifier.height(2.dp))
                                Text("现在叫「$name」· 副官里的设置入口和这里都跟着改名",
                                    fontSize = 11.sp, color = DIM)
                            }
                            Text("改名 ›", fontSize = 13.sp, color = BLUE)
                        }
                    }
                    Spacer(Modifier.height(14.dp))

                    TsSectionTitle("提醒（到点响不响）")
                    Column(
                        Modifier.fillMaxWidth()
                            .background(CARD, RoundedCornerShape(14.dp))
                            .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        TsToggleRow("内番好了提醒", "关掉只是不响，页面照样看得到倒计时",
                            onNaiban) { onNaiban = it; prefs.tenshuNotifyNaiban = it; rearm() }
                        TsToggleRow("锻刀好了提醒", "四炉共用一个开关",
                            onTanji) { onTanji = it; prefs.tenshuNotifyTanji = it; rearm() }
                        TsToggleRow("修复好了提醒", "修刀有时只要两分钟，不想被叫就关掉",
                            onShuufu) { onShuufu = it; prefs.tenshuNotifyShuufu = it; rearm() }
                    }
                    Spacer(Modifier.height(14.dp))

                    TsSectionTitle("提前多久提醒")
                    Row(Modifier.fillMaxWidth()) {
                        Prefs.LEAD_OPTIONS.forEach { m ->
                            val on = m == lead
                            Box(
                                Modifier.weight(1f)
                                    .padding(end = if (m == Prefs.LEAD_OPTIONS.last()) 0.dp else 6.dp)
                                    .background(if (on) BLUE else CARD, RoundedCornerShape(10.dp))
                                    .border(1.dp, if (on) BLUE else STROKE, RoundedCornerShape(10.dp))
                                    .clickable { lead = m; prefs.tenshuLead = m; rearm() }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (m == 0) "不提前" else "${m}分", fontSize = 12.sp,
                                    color = if (on) Color.White else TXT)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("默认到点才响；提前只影响响铃时间，页面倒计时一直准。",
                        fontSize = 11.sp, color = FAINT)
                    Spacer(Modifier.height(18.dp))

                    // ── 1.0.12o：提醒方式（跟远征共用同一套）──
                    TsSectionTitle("提醒方式（跟远征共用）")
                    ModeCard(
                        title = "常驻监控",
                        desc = "状态栏一直挂一条，能看还剩多久。靠后台活着，清掉就断；代价是多一条通知。",
                        on = useService,
                        onClick = { useService = true; prefs.useService = true; Tenshu.syncBackground(ctx) }
                    )
                    Spacer(Modifier.height(8.dp))
                    ModeCard(
                        title = "系统闹钟",
                        desc = "不占通知栏，但要挂在后台。被清理掉就不响 —— 记得在最近任务里锁住它。",
                        on = !useService,
                        onClick = { useService = false; prefs.useService = false; Tenshu.syncBackground(ctx) }
                    )
                    if (!useService) ExactAlarmNotice()
                    Spacer(Modifier.height(18.dp))

                    // ── 到点怎么叫你：响铃/震动（跟远征共用）──
                    TsSectionTitle("到点怎么叫你（跟远征共用）")
                    Column(
                        Modifier.fillMaxWidth()
                            .background(CARD, RoundedCornerShape(14.dp))
                            .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        TsToggleRow("响铃", if (soundOn) "到点响一声" else "不响",
                            soundOn) { soundOn = it; prefs.soundOn = it }
                        TsToggleRow("震动", if (vibrateOn) "跟着一起震" else "不震",
                            vibrateOn) { vibrateOn = it; prefs.vibrateOn = it }
                    }
                    Spacer(Modifier.height(14.dp))

                    // ── 提示音：天守阁独立一份（不改远征的）──
                    TsSectionTitle("提示音（$name 自己的）")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Prefs.TONES.forEach { t ->
                            Chip(text = t.label, on = tone == t.key, compact = compact) {
                                tone = t.key
                                prefs.tenshuTone = t.key
                                Sounder.play(ctx, t.key, reps = 1, customUri = prefs.tenshuCustomUri)
                            }
                        }
                        if (SoundImport.supported()) {
                            Chip(
                                text = if (tone == "custom" && customName.isNotBlank())
                                    "自定义·" + customName.take(6) else "自定义",
                                on = tone == "custom",
                                compact = compact
                            ) {
                                pickSound.launch(arrayOf("audio/*"))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("点一下先试听。这是 $name 自己的音色，不动远征的。",
                        fontSize = 11.sp, color = FAINT)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "▶ 响一次试试",
                        fontSize = 12.sp,
                        color = BLUE,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable {
                            Sounder.play(ctx, prefs.tenshuTone, reps = 1, customUri = prefs.tenshuCustomUri)
                        }
                    )
                    if (SoundImport.supported()) {
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "「自定义」会复制一份到手机音乐库（Music/鸣家工具屋），别在那儿删它 —— 删了会退回三嘀。",
                            fontSize = 11.sp, color = FAINT
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                }
            }
        }
    }

    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            containerColor = CARD,
            title = { Text("给它起个名字", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT) },
            text = {
                Column {
                    Text("最多 8 个字；留空就还是「天守阁」。", fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { if (it.length <= 8) draft = it },
                        singleLine = true,
                        placeholder = { Text("天守阁") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = draft.trim().ifBlank { "天守阁" }
                    onRename(v)
                    showRename = false
                    Toast.makeText(ctx, "改好了：$v", Toast.LENGTH_SHORT).show()
                }) { Text("改好了", color = BLUE) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("不改了", color = DIM) }
            }
        )
    }
}

@Composable
private fun TsSectionTitle(t: String) {
    Text(t, fontSize = 12.sp, color = DIM,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
}

@Composable
private fun TsToggleRow(
    title: String,
    desc: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TXT)
            Spacer(Modifier.height(2.dp))
            Text(desc, fontSize = 11.sp, color = DIM)
        }
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = BLUE)
        )
    }
}
