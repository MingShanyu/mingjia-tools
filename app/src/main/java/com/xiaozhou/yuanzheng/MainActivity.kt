package com.xiaozhou.yuanzheng

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

// ─────────────────────────────────────────────────────────
// 颜色（和设计稿 v4 一致）
// ─────────────────────────────────────────────────────────
val BG      = Color(0xFFF5F3EF)
val CARD    = Color(0xFFFFFFFF)
val CARD_HI = Color(0xFFFFF3F2)
val STROKE  = Color(0xFFEDE9E2)
val TXT     = Color(0xFF22262E)
val DIM     = Color(0xFF7C8594)
val FAINT   = Color(0xFFA39D94)
val BLUE    = Color(0xFF2F5FD0)
val AMBER   = Color(0xFFC98A1E)
val RED     = Color(0xFFD93A3F)
val BARBG   = Color(0xFFE7E3DB)
val SEGBG   = Color(0xFFEAE6DE)
val BORDER  = Color(0xFFE0DBD2)

enum class SortMode(val label: String) { URGENT("最急优先"), BY_NO("部队号") }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Teams.init(this)
        Notifier.ensure(this)
        setContent { App() }
        // 自检：adb shell am start -n com.xiaozhou.yuanzheng/.MainActivity --ez selftest true
        // 把 assets/test_panels 里的样图过一遍**真代码**（不是另写一份复刻），
        // 结果只打日志。这样验的是装到手机上的那一份，而不是我电脑上跑的另一份。
        if (intent?.getBooleanExtra("selftest", false) == true) SelfTest.run(this)
    }
}

/**
 * 离线自检：拿 assets 里的真机截图跑一遍面板识别，把每行读出来的东西打日志。
 * 只是为了「不碰游戏也能验代码」，正式界面里没有入口。
 */
object SelfTest {
    fun run(ctx: android.content.Context) {
        Thread {
            val rd = Panels.of(ctx)
            YzLog.i("YZ", "SELFTEST begin ${rd.status()}")
            val names = runCatching { ctx.assets.list("test_panels") }.getOrNull() ?: emptyArray()
            if (names.isEmpty()) {
                YzLog.i("YZ", "SELFTEST 没有样图")
                return@Thread
            }
            for (n in names.sorted()) {
                val bmp = runCatching {
                    ctx.assets.open("test_panels/$n").use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp == null) { YzLog.i("YZ", "SELFTEST $n 读不出来"); continue }
                val rows = rd.read(bmp)
                if (rows == null) { YzLog.i("YZ", "SELFTEST $n → null（没认出面板）"); continue }
                val line = rows.joinToString(" | ") { r ->
                    val st = when {
                        r.sec != null -> "征${r.clock}"
                        r.idle -> "待机"
                        else -> "没读到"
                    }
                    "${r.no}队 $st ${r.code ?: r.area ?: "-"} n=${"%.2f".format(r.nameScore)}"
                }
                YzLog.i("YZ", "SELFTEST $n → $line")
            }
            YzLog.i("YZ", "SELFTEST end")
        }.start()
    }
}

// ─────────────────────────────────────────────────────────
// 入口
// ─────────────────────────────────────────────────────────
@Composable
fun App() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }

    var sortMode by remember { mutableStateOf(SortMode.URGENT) }
    var opened by remember { mutableStateOf<Team?>(null) }
    var settings by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var guideDoc by remember { mutableStateOf<Int?>(null) }
    // 1.0.12a：底部两页签（0 计时器 / 1 副官）＋ 副官里的子页（"self" 自学习 / "test" 测试读数）
    //          ＋ 全屏校准页（calNo=哪一队；calShot/calAt=从自学习/测试读数带过去的那一帧）
    var tab by remember { mutableStateOf(0) }
    // 1.0.12h：天守阁（名字可改，副官里的入口跟着变）＋ 它自己的设置页
    var tenshuName by remember { mutableStateOf(prefs.tenshuName) }
    var tenshuSettings by remember { mutableStateOf(false) }
    // 1.0.12i：副官也能改名；天守阁校准（校准列表 / 某一格的校准页）
    var adjName by remember { mutableStateOf(prefs.adjutantName) }
    var tenshuCalList by remember { mutableStateOf(false) }
    var tenshuCal by remember { mutableStateOf<Int?>(null) }
    // 1.0.12o：天守阁校准也带图（从自学习/测试读数/天守阁校准列表带过来）
    var tenshuCalShot by remember { mutableStateOf<Bitmap?>(null) }
    var tenshuCalAt by remember { mutableStateOf(0L) }
    // 1.0.12j：样本页（自学习 → 样本入口）
    var samplePage by remember { mutableStateOf(false) }
    var sub by remember { mutableStateOf<String?>(null) }
    var calNo by remember { mutableStateOf<Int?>(null) }
    var calShot by remember { mutableStateOf<Bitmap?>(null) }
    var calAt by remember { mutableStateOf(0L) }
    var monitoring by remember { mutableStateOf(prefs.monitoring) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    // ⛔ 「开始监控」绝不碰屏幕权限。
    // 12-11 曾在这里顺手拉起录屏授权，结果一按就弹「录制所有内容」、退了重进还在读，
    // 玩家会以为这软件在偷看。12-12 按他定的：开始监控只管监控，
    // 要看画面由玩家自己点悬浮窗上那颗「读取状况」。

    var overlayAsked by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    // 进程被杀后重开：界面还记着「监控中」，那后台就必须真的恢复，
    // 否则按钮说在监控、其实没有任何东西在跑 —— 比不响更坏。
    LaunchedEffect(Unit) {
        // 1.0.12k：天守阁监管开关的内存镜像 —— 进程被杀重开后按 prefs 同步一次
        Tenshu.monitoring = prefs.tenshuMonitoring
        // 1.0.12o：天守阁读数存盘 —— 重开把上次读到的 6 格读回来
        Tenshu.load(ctx)
        // 1.0.12o：远征监控或天守阁监管任一开着 → 后台按设置起回来（常驻服务 or 闹钟）
        //   悬浮按钮跟着回来；没权限就不代开，玩家自己关掉过就算了
        if (prefs.monitoring || prefs.tenshuMonitoring) Tenshu.syncBackground(ctx)
    }

    // 从「悬浮窗权限」那个系统页面回来：给了就立刻把按钮放出来，不用他再点一次开始监控
    LaunchedEffect(overlayAsked) {
        if (!overlayAsked) return@LaunchedEffect
        repeat(40) {
            delay(500)
            if (FloatingService.canOverlay(ctx)) {
                if (monitoring) FloatingService.show(ctx)
                overlayAsked = false
                return@LaunchedEffect
            }
        }
        overlayAsked = false
    }

    BackHandler(enabled = settings || opened != null || guide || calNo != null || sub != null || tab != 0 || tenshuSettings || tenshuCalList || tenshuCal != null || samplePage) {
        when {
            samplePage -> samplePage = false
            settings -> settings = false
            guide && guideDoc != null -> guideDoc = null
            guide -> guide = false
            calNo != null -> { calNo = null; calShot = null; calAt = 0L }
            sub != null -> sub = null
            opened != null -> opened = null
            tenshuCal != null -> { tenshuCal = null; tenshuCalShot = null; tenshuCalAt = 0L }
            tenshuCalList -> tenshuCalList = false
            tenshuSettings -> tenshuSettings = false
            else -> tab = 0
        }
    }

    // Android 13 起通知要单独申请；更早的版本装上就有
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun needPerm(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED

    fun startStop() {
        if (monitoring) {
            prefs.monitoring = false
            monitoring = false
            if (prefs.tenshuMonitoring) {
                // 1.0.12o：天守阁监管还开着 → 只收远征这一侧，天守阁后台继续（按 useService 重排）
                Tenshu.syncBackground(ctx)
            } else {
                if (prefs.useService) MonitorService.stop(ctx) else Alarms.cancelAll(ctx)
                Notifier.cancelAll(ctx)
                // 停监控就把画面读取一起停掉 —— 不然关了监控还在录屏，这是隐私问题
                CaptureService.stop(ctx)
                FloatingService.hide(ctx)
            }
        } else {
            if (needPerm()) permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            // 先把另一种方式的残留清掉：否则会出现「服务在跑 + 闹钟也在跑」，
            // 两条路各响一次，用户收到重复提醒（12-07 实测踩到）
            // ⚠️ 1.0.12o：先把 monitoring 记为 true 再排（Alarms.scheduleAll 按它决定排不排远征）
            prefs.monitoring = true
            monitoring = true
            if (prefs.useService) {
                Alarms.cancelAll(ctx)
                MonitorService.start(ctx)
            } else {
                MonitorService.stop(ctx)
                Notifier.cancelAll(ctx)
                Alarms.scheduleAll(ctx)
                // 精确闹钟没开：闹钟照样排上了，但系统会往后拖。
                // 不在这儿说一声，他会以为「准点」，然后在收货的时候发现晚了。
                if (Alarms.needsExactSetting(ctx)) {
                    android.widget.Toast.makeText(
                        ctx,
                        "精确闹钟没开，到点可能晚几分钟。设置页里可以开。",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
            // 监控起来了 → 把「读取状况」那颗按钮放出来。
            // 没权限就带他自己去开；开了回来会自动放出来（见上面那个 LaunchedEffect）。
            // ⛔ 这里绝不请求录屏 —— 录屏只在他点那颗按钮时才要。
            if (FloatingService.canOverlay(ctx)) {
                FloatingService.show(ctx)
            } else {
                overlayAsked = true
                FloatingService.requestOverlay(ctx)
            }
        }
    }

    val cur = opened
    when {
        settings -> SettingsScreen(
            prefs = prefs,
            monitoring = monitoring,
            onToggleMonitor = { startStop() },
            onBack = { settings = false }
        )

        // 攻略：目录页 → 文章页；文章里的《链接》直接换篇。返回键先回目录，再回主页
        guide -> {
            val d = guideDoc
            if (d != null) {
                GuideDocScreen(
                    docIndex = d,
                    onBack = { guideDoc = null },
                    onOpen = { guideDoc = it }
                )
            } else {
                GuideScreen(
                    onBack = { guide = false },
                    onOpen = { guideDoc = it }
                )
            }
        }

        // 1.0.12j：样本页（从自学习标题旁进）
        samplePage -> SampleScreen(onBack = { samplePage = false })

        // 1.0.12a：全屏校准页（详情页「校准」、副官「校准」、自学习/测试读数都能进来）
        calNo != null -> CalibrateScreen(
            no = calNo!!,
            shot = calShot,
            shotAt = calAt,
            onBack = { calNo = null; calShot = null; calAt = 0L }
        )

        // 1.0.12h：天守阁自己的设置页（名字 · 三类提醒开关 · 提前提醒）
        tenshuSettings -> TenshuSettingsScreen(
            prefs = prefs,
            name = tenshuName,
            onRename = { v ->
                prefs.tenshuName = v
                tenshuName = prefs.tenshuName
            },
            onBack = { tenshuSettings = false }
        )

        // 1.0.12i：天守阁校准 —— 某一格的校准页 / 校准列表（从副官进来；1.0.12o 起带图）
        tenshuCal != null -> TenshuCalibrateScreen(
            slot = tenshuCal!!,
            shot = tenshuCalShot,
            shotAt = tenshuCalAt,
            onBack = { tenshuCal = null; tenshuCalShot = null; tenshuCalAt = 0L }
        )

        tenshuCalList -> TenshuCalListScreen(
            name = tenshuName,
            now = now,
            onPick = { s, b, at ->
                tenshuCalShot = b
                tenshuCalAt = at
                tenshuCal = s
            },
            onBack = { tenshuCalList = false }
        )

        // 1.0.12a：副官里的自学习（全部读不出时用）
        sub == "self" -> SelfLearnScreen(
            onBack = { sub = null },
            onFill = { no, bmp, at -> calShot = bmp; calAt = at; calNo = no },
            onSamples = { samplePage = true },
            onFillTsh = { slot, bmp, at ->
                tenshuCalShot = bmp
                tenshuCalAt = at
                tenshuCal = slot
            }
        )

        // 1.0.12a：测试读数（选一张状况页截图试读）
        sub == "test" -> TestReadScreen(
            onBack = { sub = null },
            onCalibrate = { no, bmp, at -> calShot = bmp; calAt = at; calNo = no },
            onCalibrateTsh = { slot, bmp, at ->
                tenshuCalShot = bmp
                tenshuCalAt = at
                tenshuCal = slot
            }
        )

        // 详情页不能拿点进来那一刻的快照 —— 校准、识别写库之后都得看到新值。
        // 所以每次重组都按部队号回 Teams.list 里重新取一遍。
        cur != null -> DetailScreen(
            Teams.list.firstOrNull { it.no == cur.no } ?: cur, now, monitoring,
            onCalibrate = { calShot = null; calAt = 0L; calNo = it }
        ) { opened = null }

        // 1.0.12h：天守阁页（日课监管：内番 / 锻冶所 / 修复工场）
        tab == 1 -> TenshuScreen(
            name = tenshuName,
            now = now,
            prefs = prefs,
            tab = tab,
            onTab = { tab = it },
            onSettings = { tenshuSettings = true },
            onCalibrate = {
                tenshuCalShot = null
                tenshuCalAt = 0L
                tenshuCal = it
            },
            adjName = adjName
        )

        // 2027-01-01：底栏「鸣山雨」与「副官」之间插入的「日历」页（最简月历）
        tab == 2 -> CalendarScreen(tab, { tab = it }, tenshuName, adjName)

        // 1.0.12a：副官页（工具都在这儿）
        tab == 3 -> AdjutantScreen(
            tab = tab,
            onTab = { tab = it },
            onSelf = { sub = "self" },
            onTest = { sub = "test" },
            onCalibrate = { calShot = null; calAt = 0L; calNo = it },
            onGuide = { guide = true },
            onSponsor = { guideDoc = GuideDocs.indexOfFirst { it.file == "快速赞助通道.md" }; guide = true },
            onSettings = { settings = true },
            tenshuName = tenshuName,
            onTenshuSettings = { tenshuSettings = true },
            adjName = adjName,
            onAdjRename = { v ->
                prefs.adjutantName = v
                adjName = prefs.adjutantName
            },
            onTenshuCal = { tenshuCalList = true }
        )

        else -> HomeScreen(
            sortMode = sortMode,
            onSort = { sortMode = it },
            now = now,
            monitoring = monitoring,
            onOpen = { opened = it },
            onSettings = { settings = true },
            onGuide = { guide = true },
            onToggleMonitor = { startStop() },
            tab = tab,
            onTab = { tab = it },
            tenshuName = tenshuName,
            adjName = adjName
        )
    }
}

// ─────────────────────────────────────────────────────────
// 列表页
// ─────────────────────────────────────────────────────────
@Composable
fun HomeScreen(
    sortMode: SortMode,
    onSort: (SortMode) -> Unit,
    now: Long,
    monitoring: Boolean,
    onOpen: (Team) -> Unit,
    onSettings: () -> Unit,
    onGuide: () -> Unit,
    onToggleMonitor: () -> Unit,
    tab: Int = 0,
    onTab: (Int) -> Unit = {},
    tenshuName: String = "天守阁",
    adjName: String = "副官",
) {
    val sorted = remember(sortMode, now) {
        when (sortMode) {
            SortMode.URGENT ->
                Teams.list.sortedBy { if (!it.arranged) Long.MAX_VALUE else (it.dueAt - now).coerceAtLeast(0) }
            SortMode.BY_NO -> Teams.list.sortedBy { it.no }
        }
    }
    val inField = Teams.list.count { it.arranged }
    var askClearAll by remember { mutableStateOf(false) }
    val ctx2 = LocalContext.current
    val ver = remember {
        runCatching {
            ctx2.packageManager.getPackageInfo(ctx2.packageName, 0).versionName
        }.getOrNull() ?: ""
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp

        Column(
            Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)
        ) {
            Spacer(Modifier.height(if (compact) 24.dp else 32.dp))

            Row(verticalAlignment = Alignment.Bottom) {
                Text("鸣家工具屋", fontSize = (if (compact) 24 else 28).sp,
                    fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.width(10.dp))
                Text("$inField 队在途", fontSize = 12.sp, color = DIM,
                    modifier = Modifier.padding(bottom = 7.dp))
                // 1.0.12v（UI）：进设置才能找到「读取状况」太绕 —— 页头「N 队在途」旁边直接放一个入口
                Spacer(Modifier.width(10.dp))
                val readingNow = RecogState.running
                Box(
                    Modifier.padding(bottom = 4.dp)
                        .background(
                            if (readingNow) Color(0xFFFDF1F1) else Color(0xFFF1F5FF),
                            RoundedCornerShape(12.dp)
                        )
                        .border(
                            1.dp,
                            if (readingNow) RED.copy(alpha = 0.55f) else BLUE.copy(alpha = 0.45f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { readStatusEntryClick(ctx2) }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (readingNow) "停止读取" else "读取状况",
                        fontSize = 11.sp,
                        color = if (readingNow) RED else BLUE
                    )
                }
                Spacer(Modifier.weight(1f))
                Text("攻略", fontSize = 13.sp, color = BLUE,
                    modifier = Modifier
                        .clickable { onGuide() }
                        .padding(horizontal = 8.dp, vertical = 6.dp))
                Text("设置", fontSize = 13.sp, color = BLUE,
                    modifier = Modifier
                        .clickable { onSettings() }
                        .padding(horizontal = 8.dp, vertical = 6.dp))
            }

            Spacer(Modifier.height(if (compact) 8.dp else 11.dp))

            // 没服务器 → 推不了更新。版本号和「新版在哪」必须写在打开就看到的地方。
            // 不是装饰：识别模板是跟着 APK 走的，用户不知道自己旧了，就会一直停在旧版。
            Text("v$ver · 新版只在「鸣山雨」发布，具体见攻略9", fontSize = 11.sp, color = BLUE)
            Text("没服务器，推不了更新通知", fontSize = 11.sp, color = FAINT)

            Spacer(Modifier.height(if (compact) 10.dp else 13.dp))

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SortSwitch(sortMode, compact, onSort)
                Spacer(Modifier.weight(1f))
                // 1.0.14a（12-26 玩家要的）：一键清空计时器（只清本丸五队）；没数据时隐藏
                val hasTeamsData = Teams.list.any { it.arranged || it.place != "未安排" }
                if (hasTeamsData) {
                    Text("清空", fontSize = 13.sp, color = RED,
                        modifier = Modifier
                            .clickable { askClearAll = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp))
                }
            }

            Spacer(Modifier.height(14.dp))

            Column(
                Modifier.weight(1f).clipToBounds().verticalScroll(rememberScrollState())
            ) {
                sorted.forEach { t ->
                    TeamRow(t, now, compact) { onOpen(t) }
                    Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
                }
                Spacer(Modifier.height(6.dp))
            }

            Text(
                if (monitoring) "监控中 · 到点会响" else "没在监控 · 数字只是在走",
                fontSize = 11.sp, color = if (monitoring) BLUE else FAINT
            )
            Spacer(Modifier.height(8.dp))

            // 1.0.11a：到点铃声响着的时候，主页也给一个显眼的「停止铃声」
            if (Sounder.playing) {
                Button(
                    onClick = { Sounder.stop(ctx2) },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(23.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AMBER)
                ) {
                    Text("正在响铃 · 点此停止", fontSize = 15.sp, color = Color.White)
                }
                Spacer(Modifier.height(8.dp))
            }

            Button(
                onClick = onToggleMonitor,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (monitoring) RED else BLUE
                )
            ) {
                Text(if (monitoring) "停止监控" else "开始监控",
                    fontSize = 17.sp, color = Color.White)
            }

            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
            BottomTabBar(tab, onTab, tenshuName, adjName)
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
        }
    }

    // 1.0.14a（12-26 玩家要的）：清空计时器 —— 先问一次，不能一点就没了
    if (askClearAll) {
        AlertDialog(
            onDismissRequest = { askClearAll = false },
            containerColor = CARD,
            title = {
                Text("清空计时器？", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT)
            },
            text = {
                Text("五队全部回到「未安排」：计时和记录都清掉。清空后照旧监控，重读能再读回来。天守阁读数不受影响。",
                    fontSize = 13.sp, color = DIM)
            },
            confirmButton = {
                TextButton(onClick = {
                    Teams.clearAll()
                    val panel = Panels.of(ctx2)
                    for (no in 1..5) {
                        panel.clearPending(no)
                        Notifier.cancel(ctx2, 200 + no)
                        Notifier.cancel(ctx2, 300 + no)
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

/**
 * 1.0.12a：底部两页签 ——「计时器」｜「副官」。
 * 1.0.12h：加上「天守阁」（名字可改，页签文字跟它走）——「计时器」｜「天守阁」｜「副官」。
 * 2027-01-01：在「鸣山雨」与「副官」之间插入「日历」——「计时器」｜「鸣山雨」｜「日历」｜「副官」。
 * 副官页上有「还没读全」提示时，副官那个键点一个小红点（读不全时提醒去填）。
 */
@Composable
fun BottomTabBar(tab: Int, onTab: (Int) -> Unit, tenshuName: String = "天守阁", adjName: String = "副官") {
    val warn = needTeachNotice() || (RecogState.running && !RecogState.allDone)
    val tabs = listOf("计时器", tenshuName, "日历", adjName)
    Row(
        Modifier.fillMaxWidth().height(52.dp)
            .background(CARD, RoundedCornerShape(16.dp))
            .border(1.dp, STROKE, RoundedCornerShape(16.dp))
            .padding(4.dp)
    ) {
        tabs.forEachIndexed { i, label ->
            val on = tab == i
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .background(if (on) Color(0xFFEAF0FF) else Color.Transparent,
                        RoundedCornerShape(12.dp))
                    .clickable { onTab(i) },
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label, fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) BLUE else DIM
                    )
                    if (i == 3 && warn) {
                        Spacer(Modifier.width(5.dp))
                        Box(Modifier.width(7.dp).height(7.dp)
                            .background(RED, RoundedCornerShape(4.dp)))
                    }
                }
            }
        }
    }
}

@Composable
fun SortSwitch(mode: SortMode, compact: Boolean, onSort: (SortMode) -> Unit) {
    val h = if (compact) 34.dp else 36.dp
    Row(
        Modifier.height(h).background(SEGBG, RoundedCornerShape(h / 2)).padding(3.dp)
    ) {
        SortMode.entries.forEach { m ->
            val on = m == mode
            Box(
                Modifier
                    .height(h - 6.dp)
                    .background(if (on) Color.White else Color.Transparent,
                        RoundedCornerShape((h - 6.dp) / 2))
                    .clickable { onSort(m) }
                    .padding(horizontal = if (compact) 14.dp else 18.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(m.label, fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                    color = if (on) TXT else DIM)
            }
        }
    }
}

@Composable
fun TeamRow(t: Team, now: Long, compact: Boolean, onClick: () -> Unit) {
    val remain = remainOf(t, now)
    val idle = t.isIdle
    val empty = !t.arranged && !idle
    val quiet = empty || idle
    val done = t.arranged && remain == 0
    val near = t.arranged && remain in 1..300
    val barColor = when { done -> RED; near -> AMBER; else -> BLUE }
    val pct = progressOf(t, now)

    val bg = when { done -> CARD_HI; quiet -> BG; else -> CARD }
    val border = if (quiet) BorderStroke(1.dp, BORDER) else null

    Column(
        Modifier
            .fillMaxWidth()
            .then(if (border != null) Modifier.border(border, RoundedCornerShape(14.dp)) else Modifier)
            .background(bg, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = if (compact) 14.dp else 17.dp,
                     vertical = if (compact) 12.dp else 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(teamName(t.no), fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(2.dp))
                Text(t.place, fontSize = (if (compact) 18 else 20).sp,
                    fontWeight = FontWeight.Bold, color = if (quiet) FAINT else TXT)

                // 1.0.8c：地名下面补一行「四-四 · 战国的记忆」（编号靠表查，不靠读画面）
                val sub = listOfNotNull(
                    yzSerial(t.code).takeIf { t.code.isNotBlank() },
                    t.chapter.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (!empty && sub.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(sub, fontSize = 11.sp, color = DIM)
                }

                if (empty) {
                    Spacer(Modifier.height(2.dp))
                    Text("点一下选目的地", fontSize = 11.sp, color = FAINT)
                } else if (idle) {
                    Spacer(Modifier.height(2.dp))
                    Text("在家歇着 · 没出门", fontSize = 11.sp, color = FAINT)
                } else {
                    Spacer(Modifier.height(if (sub.isNotBlank()) 8.dp else 10.dp))
                    Box(
                        Modifier.fillMaxWidth(0.72f).height(5.dp)
                            .background(BARBG, RoundedCornerShape(3.dp))
                    ) {
                        if (pct > 0f) {
                            Box(
                                Modifier.fillMaxWidth(pct).height(5.dp)
                                    .background(barColor, RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(horizontalAlignment = Alignment.End) {
                if (empty) {
                    Text("＋", fontSize = 24.sp, color = FAINT)
                } else if (idle) {
                    Text("待机", fontSize = 12.sp, color = FAINT)
                } else {
                    Text(fmtClock(remain), fontSize = (if (compact) 22 else 25).sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (done) RED else TXT)
                    Spacer(Modifier.height(2.dp))
                    if (done) {
                        Text("已结束 · 可收", fontSize = 11.sp, color = RED)
                    } else {
                        Text("${etaOf(t.dueAt)} 收", fontSize = 11.sp, color = DIM)
                        Text(if (near) "即将到点" else "在途", fontSize = 11.sp, color = DIM)
                    }
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────
// 详情页
// ─────────────────────────────────────────────────────────
@Composable
fun DetailScreen(t: Team, now: Long, monitoring: Boolean, onCalibrate: (Int) -> Unit, onBack: () -> Unit) {
    val remain = remainOf(t, now)
    val idle = t.isIdle
    val done = t.arranged && remain == 0
    val pct = progressOf(t, now)
    var showYz by remember { mutableStateOf(false) }
    var showClear by remember { mutableStateOf(false) }
    // 只为了「手动指定远征」时把那一行的图存成模板。模板很小，加载一次就够。
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }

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
                Text(teamName(t.no), fontSize = 14.sp, color = DIM)
            }

            Spacer(Modifier.height(6.dp))
            Text(t.place, fontSize = (if (compact) 28 else 32).sp,
                fontWeight = FontWeight.Bold, color = TXT)
            Spacer(Modifier.height(4.dp))
            if (!idle) {
                val sub = listOfNotNull(
                    yzSerial(t.code).takeIf { t.code.isNotBlank() },
                    t.chapter.takeIf { it.isNotBlank() },
                    if (t.minutes > 0) "单程 ${t.minutes} 分钟" else "单程未知"
                ).joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp, color = DIM)
            }

            Spacer(Modifier.height(16.dp))

            if (idle) {
                // 1.0.12f：待机不是「剩余 00:00:00」——它根本没出门，不跑倒计时
                Column(
                    Modifier.fillMaxWidth()
                        .background(CARD, RoundedCornerShape(16.dp))
                        .padding(16.dp)
                ) {
                    Text("在家待机", fontSize = (if (compact) 24 else 28).sp,
                        fontWeight = FontWeight.Bold, color = DIM)
                    Spacer(Modifier.height(4.dp))
                    Text("这一队没有在远征：不用等倒计时，也不会响提醒。",
                        fontSize = 12.sp, color = FAINT)
                }
            } else {
                Column(
                    Modifier.fillMaxWidth()
                        .background(if (done) CARD_HI else CARD, RoundedCornerShape(16.dp))
                        .padding(16.dp)
                ) {
                    Row {
                        Column(Modifier.weight(1f)) {
                            Text("剩余", fontSize = 11.sp, color = DIM)
                            Spacer(Modifier.height(3.dp))
                            Text(fmtClock(remain), fontSize = (if (compact) 34 else 38).sp,
                                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                                color = if (done) RED else TXT)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("到点", fontSize = 11.sp, color = DIM)
                            Spacer(Modifier.height(3.dp))
                            Text(if (done) "现在可收" else "${etaOf(t.dueAt)} 收",
                                fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                color = if (done) RED else DIM)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(6.dp)
                        .background(BARBG, RoundedCornerShape(3.dp))) {
                        Box(Modifier.fillMaxWidth(pct).height(6.dp)
                            .background(if (done) RED else BLUE, RoundedCornerShape(3.dp)))
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Spacer(Modifier.height(6.dp))
            if (!idle) {
                Row(
                    Modifier.fillMaxWidth().clickable { showYz = true }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        when {
                            t.code.isNotBlank() -> "目的地：${t.place}"
                            t.arranged -> "没认出这队在哪？点一下告诉我"
                            else -> "这队去哪？"
                        },
                        fontSize = 12.sp, color = FAINT, modifier = Modifier.weight(1f)
                    )
                    Text(
                        if (t.code.isNotBlank()) "改" else "指定",
                        fontSize = 13.sp, color = BLUE, fontWeight = FontWeight.Medium
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth().clickable { onCalibrate(t.no) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    when {
                        t.arranged -> "时间对不上？手动校准一下"
                        idle -> "这队其实出门了？手动校准一下"
                        else -> "这一队还没安排远征"
                    },
                    fontSize = 12.sp, color = FAINT, modifier = Modifier.weight(1f)
                )
                Text("校准", fontSize = 13.sp, color = BLUE, fontWeight = FontWeight.Medium)
            }

            if (t.arranged) {
                // 1.0.11a：读错 / 想重新读 —— 清除这一队
                Row(
                    Modifier.fillMaxWidth().clickable { showClear = true }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("这一队读错了、想重新读？", fontSize = 12.sp, color = FAINT,
                        modifier = Modifier.weight(1f))
                    Text("清除这一队", fontSize = 13.sp, color = RED, fontWeight = FontWeight.Medium)
                }
            }

            if (!idle) {
                Spacer(Modifier.height(14.dp))
                Text("收获", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(8.dp))
                TableHead("成功", "大成功")

                if (t.res.isEmpty()) {
                    TableRow("—", "—", "—", false)
                } else {
                    t.res.forEach { r -> TableRow(r.name, "${r.ok}", "${r.big}", true) }
                }

                Spacer(Modifier.height(14.dp))
                Text("大成功时才会掉", fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("委托符", fontSize = 14.sp, color = TXT, modifier = Modifier.weight(1f))
                    Text(if (t.f > 0) "× ${t.f}" else "本图不掉",
                        fontSize = 13.sp, color = if (t.f > 0) RED else FAINT)
                }

                Spacer(Modifier.height(20.dp))
                Text("经验", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(8.dp))
                TableHead("成功", "大成功")
                TableRow("审神者", "${t.exp.first}", "${t.exp.first * 2}", true)
                TableRow("刀剑（每把）", "${t.exp.second}", "${t.exp.second}", false)

                Spacer(Modifier.height(14.dp))
                Text("数值取自远征查询小工具 data.js（资源为大成功值）", fontSize = 11.sp, color = FAINT)
                Text("成功值 = 大成功 ÷ 1.5 取整；审神者经验 ×2、刀剑经验不变", fontSize = 11.sp, color = FAINT)
            }

            Spacer(Modifier.height(20.dp))
            val ctx = LocalContext.current
            Button(
                onClick = {
                    // 1.0.11a：统一走 GameJump（不再 CLEAR_TOP 重建游戏）
                    GameJump.open(ctx)
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BLUE)
            ) {
                Text("去收远征", fontSize = 17.sp, color = Color.White)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showYz) {
        // 20 条全在这儿。点对了，这一行的图会被存成模板 —— 下次自动认得出，
        // 所以「补字库」这件事不用他去凑五队、不用截图发我，正常玩就长了。
        // 按编号排（A1/B1/C2…），groupBy 出来的就是 A→B→C→D→E 这个自然顺序。
        // 直接按区域名排会变成字典序（第一、第三、第二），中文数字排不了。
        val groups = remember { YZ_TABLE.values.sortedBy { it.c }.groupBy { it.m } }
        AlertDialog(
            onDismissRequest = { showYz = false },
            containerColor = CARD,
            title = {
                Text("这队在哪条远征？", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT)
            },
            text = {
                Column(
                    Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())
                ) {
                    Text("点对了，下次就自动认得，不用再问。", fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(10.dp))
                    for ((m, items) in groups) {
                        Text(m, fontSize = 11.sp, color = FAINT)
                        Spacer(Modifier.height(2.dp))
                        for (y in items.sortedBy { it.c }) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        Teams.assignYz(t.no, y.c, System.currentTimeMillis())
                                        panel.pendingPatch(t.no)?.let { p ->
                                            panel.saveNameTpl(y.c, p)
                                            panel.clearPending(t.no)
                                        }
                                        showYz = false
                                    }
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 12-16：跟主页／详情页统一，名字左边挂「四-三」小灰字（查表换算，不从画面读）
                                Text(yzSerial(y.c), fontSize = 11.sp, color = DIM,
                                    modifier = Modifier.width(38.dp))
                                Text(y.n, fontSize = 14.sp, color = TXT,
                                    modifier = Modifier.weight(1f))
                                Text("${y.d} 分", fontSize = 11.sp, color = DIM)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showYz = false }) { Text("算了", color = DIM) }
            }
        )
    }

    if (showClear) {
        AlertDialog(
            onDismissRequest = { showClear = false },
            containerColor = CARD,
            title = {
                Text("清除${teamName(t.no)}？", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT)
            },
            text = {
                Text("清除后这一队变回「未安排」，倒计时和地点都不再显示。下次点「读取状况」会重新读出来。",
                    fontSize = 13.sp, color = DIM)
            },
            confirmButton = {
                TextButton(onClick = {
                    Teams.clearTeam(t.no)
                    panel.clearPending(t.no)
                    Notifier.cancel(ctx, 200 + t.no)
                    Notifier.cancel(ctx, 300 + t.no)
                    showClear = false
                }) { Text("清除", color = RED, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { showClear = false }) { Text("算了", color = DIM) }
            }
        )
    }

}

/** 时 / 分各一列：上下箭头拨数，拨到头绕回去 */
@Composable
fun StepCol(label: String, v: Int, lo: Int, hi: Int, onChange: (Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 11.sp, color = FAINT)
        Text("▲", fontSize = 15.sp, color = BLUE,
            modifier = Modifier.clickable { onChange(if (v >= hi) lo else v + 1) }
                .padding(horizontal = 18.dp, vertical = 4.dp))
        Text("%02d".format(v), fontSize = 22.sp, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold, color = TXT)
        Text("▼", fontSize = 15.sp, color = BLUE,
            modifier = Modifier.clickable { onChange(if (v <= lo) hi else v - 1) }
                .padding(horizontal = 18.dp, vertical = 4.dp))
    }
}

@Composable
fun TableHead(left: String, right: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Spacer(Modifier.weight(1f))
        Text(left, fontSize = 11.sp, color = DIM, modifier = Modifier.width(78.dp), textAlign = TextAlign.End)
        Text(right, fontSize = 11.sp, color = DIM, modifier = Modifier.width(88.dp), textAlign = TextAlign.End)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(STROKE))
    Spacer(Modifier.height(2.dp))
}

@Composable
fun TableRow(name: String, ok: String, big: String, highlight: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, fontSize = 15.sp, color = TXT, modifier = Modifier.weight(1f))
        Text(ok, fontSize = 15.sp, color = TXT, modifier = Modifier.width(78.dp), textAlign = TextAlign.End)
        Text(big, fontSize = 15.sp, color = if (highlight) RED else TXT,
            modifier = Modifier.width(88.dp), textAlign = TextAlign.End)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(STROKE))
}

// ─────────────────────────────────────────────────────────
// 1.0.12a：副官页 ＋ 自学习 / 测试读数 / 校准页
// ─────────────────────────────────────────────────────────

/** 哪几队还没有结论（没读到过待机、也没读到过「时间＋具体地名」） */
fun teamsMissing(): List<Int> = (1..5).filter { !Teams.concluded(it) }

/** 副官页亮「读不全」提醒：读过至少一轮，且还有队没结论 */
fun needTeachNotice(): Boolean = RecogState.panelAt > 0 && teamsMissing().isNotEmpty()

/** 一行识别结果的文字（自学习 / 测试读数 共用） */
fun rowStatusText(r: PanelReader.Row): String = when {
    !r.running && r.idle -> "在家待机"
    r.clock != null && r.code != null -> "${r.clock} · ${YZ_TABLE[r.code]?.n ?: r.code}"
    r.clock != null -> "${r.clock} · 地名没认出"
    else -> "没读出"
}

@Composable
fun ShotImage(bmp: Bitmap, maxH: Dp = 190.dp) {
    Image(
        bitmap = bmp.asImageBitmap(),
        contentDescription = "读到的那一帧",
        modifier = Modifier.fillMaxWidth().heightIn(max = maxH).clipToBounds(),
        contentScale = ContentScale.Fit
    )
}

@Composable
fun AdjTool(title: String, sub: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.background(CARD, RoundedCornerShape(12.dp))
            .border(1.dp, STROKE, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TXT)
        Spacer(Modifier.height(2.dp))
        Text(sub, fontSize = 10.sp, color = DIM)
    }
}

/** 副官页：自学习、测试读数、校准、权限、攻略、设置 */
@Composable
fun AdjutantScreen(
    tab: Int,
    onTab: (Int) -> Unit,
    onSelf: () -> Unit,
    onTest: () -> Unit,
    onCalibrate: (Int) -> Unit,
    onGuide: () -> Unit,
    onSponsor: () -> Unit = {},
    onSettings: () -> Unit,
    tenshuName: String = "天守阁",
    onTenshuSettings: () -> Unit = {},
    adjName: String = "副官",
    onAdjRename: (String) -> Unit = {},
    onTenshuCal: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var showPerm by remember { mutableStateOf(false) }
    // 1.0.12i：副官改名
    var showRename by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(adjName) }
    val missing = teamsMissing()
    val notice = needTeachNotice()
    val ver = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side: Dp = if (compact) 16.dp else 22.dp
        Column(Modifier.fillMaxHeight().widthIn(max = 520.dp).padding(horizontal = side)) {
            Spacer(Modifier.height(if (compact) 24.dp else 32.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(adjName, fontSize = (if (compact) 24 else 28).sp,
                    fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.width(8.dp))
                Text("改名", fontSize = 12.sp, color = BLUE,
                    modifier = Modifier
                        .clickable { draft = adjName; showRename = true }
                        .padding(horizontal = 6.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(3.dp))
            Text("工具都在这儿 · 读不出、校准、权限", fontSize = 12.sp, color = DIM)
            Spacer(Modifier.height(12.dp))

            // 1.0.13：副官页下面那片空白右下角放一颗「赞助我们」→ 12-28 改：放大，点开攻略《快速赞助通道》
            Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                if (notice) {
                    Column(
                        Modifier.fillMaxWidth()
                            .background(CARD_HI, RoundedCornerShape(14.dp))
                            .border(1.dp, RED, RoundedCornerShape(14.dp))
                            .clickable { onSelf() }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text(
                            if (missing.size >= 5) "五队都还没读出 · 去教它认字"
                            else "第 ${missing.joinToString("、")} 队还没读出 · 去填一下",
                            fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RED
                        )
                        Spacer(Modifier.height(2.dp))
                        Text("对着截图把没读出的那队填上，填一次它就学会", fontSize = 11.sp, color = DIM)
                    }
                    Spacer(Modifier.height(10.dp))
                }

                Column(
                    Modifier.fillMaxWidth()
                        .background(Color(0xFFEAF0FF), RoundedCornerShape(14.dp))
                        .clickable { onSelf() }
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自学习 · 教它认字", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = BLUE)
                        Spacer(Modifier.weight(1f))
                        Text("开始 ›", fontSize = 13.sp, color = BLUE)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("全部读不出时用：五张图轮着留一队在家，对着截图填一次就学会",
                        fontSize = 11.sp, color = DIM)
                }
                Spacer(Modifier.height(10.dp))

                Column(
                    Modifier.fillMaxWidth()
                        .background(CARD, RoundedCornerShape(14.dp))
                        .border(1.dp, STROKE, RoundedCornerShape(14.dp))
                        .clickable { onTest() }
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("测试读数 · 校准", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TXT)
                        Spacer(Modifier.weight(1f))
                        Text("去试试 ›", fontSize = 13.sp, color = BLUE)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("选一张「状况」页截图试读，哪队没读出就点它校准", fontSize = 11.sp, color = DIM)
                }
                Spacer(Modifier.height(12.dp))

                Text("哪一队要校准？", fontSize = 12.sp, color = DIM)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    for (n in 1..5) {
                        Box(
                            Modifier.weight(1f).padding(end = if (n < 5) 6.dp else 0.dp)
                                .background(CARD, RoundedCornerShape(10.dp))
                                .border(1.dp, STROKE, RoundedCornerShape(10.dp))
                                .clickable { onCalibrate(n) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(teamName(n), fontSize = 12.sp, color = TXT)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                Row(Modifier.fillMaxWidth()) {
                    AdjTool("权限自查", "浮窗·通知", Modifier.weight(1f)) { showPerm = true }
                    Spacer(Modifier.width(8.dp))
                    AdjTool("攻略", "使用教程", Modifier.weight(1f)) { onGuide() }
                    Spacer(Modifier.width(8.dp))
                    AdjTool("远征设置", "铃声·模式", Modifier.weight(1f)) { onSettings() }
                }
                Spacer(Modifier.height(8.dp))
                // 1.0.12h：天守阁自己的设置页入口 —— 文字跟着名字走（改名后这里是「新名字 设置」）
                AdjTool("$tenshuName 设置", "名字·三类提醒·提前提醒", Modifier.fillMaxWidth()) {
                    onTenshuSettings()
                }
                Spacer(Modifier.height(8.dp))
                // 1.0.12i：天守阁校准入口（6 个位置 · 时间 / 空闲）
                AdjTool("$tenshuName 校准", "6 个位置 · 时间 / 空闲", Modifier.fillMaxWidth()) {
                    onTenshuCal()
                }
                Spacer(Modifier.height(12.dp))
                Text("关于 · 鸣家工具屋 v$ver", fontSize = 11.sp, color = FAINT)
                Spacer(Modifier.height(12.dp))
            }
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 6.dp)
                    .background(CARD, RoundedCornerShape(14.dp))
                    .border(1.dp, BLUE, RoundedCornerShape(14.dp))
                    .clickable { onSponsor() }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("赞助我们", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = BLUE)
            }
            }

            BottomTabBar(tab, onTab, tenshuName, adjName)
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
        }
    }

    // 1.0.12i：副官改名弹窗（最多 8 字；留空回落「副官」）
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            containerColor = CARD,
            title = { Text("给副官起个名字", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT) },
            text = {
                Column {
                    Text("最多 8 个字；留空就还是「副官」。页签和这页标题一起跟着改。",
                        fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { if (it.length <= 8) draft = it },
                        singleLine = true,
                        placeholder = { Text("副官") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = draft.trim().ifBlank { "副官" }
                    onAdjRename(v)
                    showRename = false
                    android.widget.Toast.makeText(ctx, "改好了：$v", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("改好了", color = BLUE) }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("不改了", color = DIM) }
            }
        )
    }

    if (showPerm) {
        val ov = FloatingService.canOverlay(ctx)
        val notif = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        AlertDialog(
            onDismissRequest = { showPerm = false },
            containerColor = CARD,
            title = { Text("权限自查", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TXT) },
            text = {
                Column {
                    Text("悬浮窗：${if (ov) "已开" else "没开（开始监控时会带你去开）"}",
                        fontSize = 13.sp, color = if (ov) TXT else RED)
                    Spacer(Modifier.height(6.dp))
                    Text("通知：${if (notif) "已允许" else "没允许（到点提醒发不出来）"}",
                        fontSize = 13.sp, color = if (notif) TXT else RED)
                    Spacer(Modifier.height(6.dp))
                    Text("录屏：不用常开 —— 每次点悬浮窗「读取状况」，系统会问一次，正常。",
                        fontSize = 13.sp, color = DIM)
                }
            },
            confirmButton = {
                TextButton(onClick = { showPerm = false }) { Text("知道了", color = BLUE) }
            }
        )
    }
}

/** 校准页：最上面摆那一帧截图，时/分/秒 照图拨，地点从列表点选 */
@Composable
fun CalibrateScreen(no: Int, shot: Bitmap?, shotAt: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }
    val t = Teams.list.firstOrNull { it.no == no }
    val bmp = remember(shot) {
        shot ?: runCatching {
            RecogState.shotPath.takeIf { it.isNotBlank() }?.let { BitmapFactory.decodeFile(it) }
        }.getOrNull()
    }
    val at = if (shotAt > 0) shotAt else RecogState.shotAt
    val remain = if (t != null) remainOf(t, System.currentTimeMillis()).coerceAtLeast(0) else 0
    var hh by remember { mutableStateOf((remain / 3600).coerceIn(0, 23)) }
    var mm by remember { mutableStateOf(((remain % 3600) / 60).coerceIn(0, 59)) }
    var ss by remember { mutableStateOf((remain % 60).coerceIn(0, 59)) }
    var code by remember { mutableStateOf(t?.code ?: "") }
    // 1.0.12f（12-21 玩家报的 bug）：待机那队没有时间可填，原来只能填 00:00:00 → 变成假倒计时。
    // 这里给一个「在家待机」选项；默认状态跟这一队现有数据一致（本来就是待机就勾上）。
    var idle by remember { mutableStateOf(t != null && !t.arranged && t.place == "在家 · 待机") }
    // 1.0.12j：这次校准刚存的样本（非空 → 弹框；填错了能清掉这次、留本页重填）
    var savedNow by remember { mutableStateOf<List<String>?>(null) }
    val groups = remember { YZ_TABLE.values.sortedBy { it.c }.groupBy { it.m } }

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
                Text("校准 · ${teamName(no)}", fontSize = 14.sp, color = DIM)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("对着截图把这一队的时间和地点选对（是待机就点「在家待机」）",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(4.dp))
                Text("时间照截图上一模一样地拨（时:分:秒）；地点点选。存完这一队立刻写对，下次就认得。",
                    fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(10.dp))
                if (bmp != null) {
                    ShotImage(bmp)
                    Spacer(Modifier.height(4.dp))
                    Text("上面就是刚才读到的那一帧（App 自己存的）", fontSize = 10.sp, color = FAINT)
                } else {
                    Text("这次没有截图 —— 直接照游戏里那一队显示的时间填。", fontSize = 11.sp, color = FAINT)
                }
                Spacer(Modifier.height(12.dp))
                // 1.0.12f：待机选项（玩家报的：待机队没有时间，原来只能填 00:00:00）
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (idle) Color(0xFFEAF0FF) else CARD, RoundedCornerShape(12.dp))
                        .border(1.dp, if (idle) BLUE else STROKE, RoundedCornerShape(12.dp))
                        .clickable { idle = !idle }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("这一队在家待机", fontSize = 14.sp,
                            fontWeight = if (idle) FontWeight.Bold else FontWeight.Normal,
                            color = if (idle) BLUE else TXT)
                        Text("不在远征 · 没有倒计时", fontSize = 11.sp, color = DIM)
                    }
                    if (idle) Text("已选", fontSize = 11.sp, color = BLUE)
                }
                Spacer(Modifier.height(10.dp))
                if (idle) {
                    Text("存完这一队显示「在家 · 待机」，不再倒计时，也不响提醒。", fontSize = 11.sp, color = DIM)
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
                Text("地点（没认出就点对的；认得就不用动）", fontSize = 12.sp, color = DIM)
                Spacer(Modifier.height(4.dp))
                for ((m, items) in groups) {
                    Text(m, fontSize = 11.sp, color = FAINT)
                    for (y in items.sortedBy { it.c }) {
                        val sel = code == y.c
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (sel) Color(0xFFEAF0FF) else Color.Transparent,
                                    RoundedCornerShape(8.dp))
                                .clickable { code = y.c }
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(yzSerial(y.c), fontSize = 11.sp, color = DIM,
                                modifier = Modifier.width(38.dp))
                            Text(y.n, fontSize = 14.sp, color = if (sel) BLUE else TXT,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f))
                            if (sel) Text("已选 ", fontSize = 11.sp, color = BLUE)
                            Text("${y.d} 分", fontSize = 11.sp, color = DIM)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Spacer(Modifier.height(10.dp))
                }
            }
            Button(
                onClick = {
                    if (idle) {
                        Teams.setIdleTeam(no)
                        YzLog.d("YZ", "CAL 行$no 待机")
                        onBack()
                    } else {
                        val clock = "%02d%02d%02d".format(hh, mm, ss)
                        val codeArg = code.ifBlank { null }
                        Teams.calibrateTeam(no, hh, mm, ss, at, codeArg)
                        val saved = if (bmp != null) runCatching {
                            panel.learnFromShot(bmp, no, clock, codeArg)
                        }.getOrDefault(emptyList()) else emptyList()
                        YzLog.d("YZ", "CAL 行$no $clock code=${codeArg ?: "-"} 学样本=${saved.size} shotAt=$at")
                        if (saved.isEmpty()) onBack() else savedNow = saved
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BLUE)
            ) { Text(if (idle) "存为待机" else "照这个校准", fontSize = 16.sp, color = Color.White) }
            Spacer(Modifier.height(12.dp))
        }
        // 1.0.12j：这次样本已存 → 提示；填错了能清掉这次、留本页重填
        savedNow?.let { list ->
            val dn = list.count { it.startsWith("digit_rows/") }
            val nn = list.count { it.startsWith("name_rows/") }
            AlertDialog(
                onDismissRequest = {},
                title = { Text("这次样本已存好", fontSize = 16.sp, color = TXT) },
                text = {
                    Column {
                        Text("共 ${list.size} 条" +
                            (if (dn > 0) " · 数字 $dn 条" else "") +
                            (if (nn > 0) " · 地名 $nn 条" else ""),
                            fontSize = 13.sp, color = TXT)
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
                        YzLog.d("YZ", "CAL 行$no 清掉这次样本 $n 条")
                        savedNow = null
                    }) {
                        Text("清掉这次、重填", fontSize = 14.sp, color = RED)
                    }
                }
            )
        }
    }
}

/** 自学习页：五张图轮着留一队在家；对着截图逐队填（没读出的点它进去填） */
@Composable
fun SelfLearnScreen(
    onBack: () -> Unit,
    onFill: (Int, Bitmap, Long) -> Unit,
    onSamples: () -> Unit = {},
    onFillTsh: (Int, Bitmap, Long) -> Unit = { _, _, _ -> },
) {
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }
    // 1.0.12o：同一张状况页截图，右栏（天守阁日课）也一起试读
    val tshReader = remember { TenshuReader(ctx) }
    var step by remember { mutableStateOf(0) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var rows by remember { mutableStateOf<List<PanelReader.Row>?>(null) }
    var tCells by remember { mutableStateOf<List<TenshuReader.Cell>?>(null) }
    var at by remember { mutableStateOf(0L) }
    var tried by remember { mutableStateOf(false) }

    fun setShot(b: Bitmap, whenAt: Long) {
        bmp = b
        at = whenAt
        rows = runCatching { panel.read(b) }.getOrNull()
        tCells = runCatching { tshReader.read(b) }.getOrNull()
        tried = true
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val b = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (b != null) setShot(b, System.currentTimeMillis())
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
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(Modifier.weight(1f).clickable { onBack() }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("‹", fontSize = 26.sp, color = TXT, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Text("自学习 · 教它认字", fontSize = 14.sp, color = DIM)
                }
                // 1.0.12j：样本入口（看 / 删本机学到的样本）
                TextButton(onClick = { onSamples() }) {
                    Text("样本 · 已学 ${panel.localSampleList().size} 条", fontSize = 12.sp, color = BLUE)
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("第 ${step + 1} 张 / 共 5 张", fontSize = 18.sp,
                    fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(4.dp))
                Text("只留${teamName(step + 1)}在家待机，其余四队派出去。\n" +
                    "进游戏「状况」页以后：从相册选这一帧（或点「用刚才读到的那帧」）。",
                    fontSize = 12.sp, color = DIM)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { pick.launch("image/*") },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BLUE)
                    ) { Text("从相册选一张", fontSize = 13.sp, color = Color.White) }
                    Spacer(Modifier.width(10.dp))
                    TextButton(onClick = {
                        val p = RecogState.shotPath
                        val sh = if (p.isNotBlank()) runCatching { BitmapFactory.decodeFile(p) }.getOrNull() else null
                        if (sh != null) setShot(sh, if (RecogState.shotAt > 0) RecogState.shotAt else System.currentTimeMillis())
                    }) { Text("用刚才读到的那帧", fontSize = 12.sp, color = BLUE) }
                }
                Spacer(Modifier.height(10.dp))
                if (bmp != null) {
                    ShotImage(bmp!!)
                    Spacer(Modifier.height(8.dp))
                    if (rows == null) {
                        Text("这张图认不上面板（不是「状况」页？）", fontSize = 12.sp, color = RED)
                    } else {
                        rows!!.forEach { r ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(teamName(r.no), fontSize = 12.sp, color = DIM,
                                    modifier = Modifier.width(56.dp))
                                Text(rowStatusText(r), fontSize = 13.sp, color = TXT)
                            }
                        }
                    }
                    // 1.0.12o：右栏（内番 / 锻刀 / 修复）也一起读
                    Spacer(Modifier.height(8.dp))
                    Text("右栏 · 内番 / 锻刀 / 修复（点一格带这张图去校准）",
                        fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(4.dp))
                    if (tCells == null) {
                        Text("右栏没认出来（锚点没对上 / 不是「状况」页）",
                            fontSize = 12.sp, color = RED)
                    } else {
                        tCells!!.forEach { c ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { bmp?.let { onFillTsh(c.slot, it, at) } }
                                    .padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(Tenshu.SLOT_NAMES[c.slot], fontSize = 12.sp, color = DIM,
                                    modifier = Modifier.width(76.dp))
                                Text(tshCellText(c), fontSize = 13.sp, color = TXT)
                                Spacer(Modifier.weight(1f))
                                Text("校准 ›", fontSize = 11.sp, color = BLUE)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("哪一队没读出？点它进去填（对着这张截图）", fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        for (n in 1..5) {
                            Box(
                                Modifier.weight(1f).padding(end = if (n < 5) 6.dp else 0.dp)
                                    .background(CARD, RoundedCornerShape(10.dp))
                                    .border(1.dp, STROKE, RoundedCornerShape(10.dp))
                                    .clickable { bmp?.let { onFill(n, it, at) } }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) { Text(teamName(n), fontSize = 12.sp, color = TXT) }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (step > 0) {
                    TextButton(onClick = { step--; bmp = null; rows = null; tCells = null; tried = false }) {
                        Text("‹ 上一张", fontSize = 13.sp, color = DIM)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (step < 4) {
                    Button(
                        onClick = { step++; bmp = null; rows = null; tCells = null; tried = false },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BLUE)
                    ) { Text("下一张：只留${teamName(step + 2)}在家 ›", fontSize = 13.sp, color = Color.White) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/** 1.0.12j：样本页 —— 看 / 删本机学到的数字与地名样本（内置模板不在内） */
@Composable
fun SampleScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }
    var list by remember { mutableStateOf(panel.localSampleList()) }
    var msg by remember { mutableStateOf("") }
    var askTitle by remember { mutableStateOf<String?>(null) }
    var askDesc by remember { mutableStateOf("") }
    var askRels by remember { mutableStateOf<List<String>>(emptyList()) }
    val thumbs = remember(list) {
        list.associate { s ->
            s.rel to runCatching {
                BitmapFactory.decodeFile(java.io.File(ctx.filesDir, "${s.dir}/${s.name}").absolutePath)
            }.getOrNull()
        }
    }

    fun del(rels: List<String>) {
        val n = panel.deleteSamples(rels)
        list = panel.localSampleList()
        msg = "已删 $n 条"
    }
    fun ask(title: String, desc: String, rels: List<String>) {
        askTitle = title; askDesc = desc; askRels = rels
    }
    fun label(s: PanelReader.SampleFile): String =
        if (s.auto) "自动" else if (s.early) "早期" else "手动"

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
                Text("样本 · 本机学的 ${list.size} 条", fontSize = 14.sp, color = DIM)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("这些都是这台手机自己学的。哪条看着不对就删掉它——删完立刻重读，不会再拿它比对。",
                    fontSize = 12.sp, color = DIM)
                if (msg.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(msg, fontSize = 12.sp, color = BLUE)
                }
                Spacer(Modifier.height(8.dp))
                if (list.isEmpty()) {
                    Text("本机还没有学的样本。", fontSize = 13.sp, color = FAINT)
                } else {
                    // ---- 数字样本 0–9 ----
                    Text("数字样本", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TXT)
                    Spacer(Modifier.height(2.dp))
                    Text("数字 0–9 远征与天守阁共用一套；自动的每个数字最多 4 张，手动教的不占名额。",
                        fontSize = 10.sp, color = FAINT)
                    Spacer(Modifier.height(6.dp))
                    val grp = list.filter { it.dir == "digit_rows" }.groupBy { it.key }.toSortedMap()
                    if (grp.isEmpty()) Text("没有数字样本", fontSize = 12.sp, color = FAINT)
                    for ((k, items) in grp) {
                        Column(
                            Modifier.fillMaxWidth().padding(bottom = 8.dp)
                                .background(CARD, RoundedCornerShape(12.dp))
                                .border(1.dp, STROKE, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("数字 $k · ${items.size} 张", fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold, color = TXT)
                                Spacer(Modifier.weight(1f))
                                Text("清空这个数字", fontSize = 11.sp, color = RED,
                                    modifier = Modifier.clickable {
                                        ask("清空数字 $k 的样本？",
                                            "这会删掉这个数字的 ${items.size} 条本机样本；内置模板不动。",
                                            items.map { it.rel })
                                    }.padding(vertical = 4.dp, horizontal = 4.dp))
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                for (s in items) {
                                    val b = thumbs[s.rel]
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.padding(end = 10.dp)
                                    ) {
                                        if (b != null) {
                                            Image(bitmap = b.asImageBitmap(), contentDescription = "样本",
                                                modifier = Modifier.size(34.dp), contentScale = ContentScale.Fit)
                                        } else {
                                            Spacer(Modifier.size(34.dp))
                                        }
                                        Text(label(s), fontSize = 9.sp, color = DIM)
                                        Text("删这条", fontSize = 11.sp, color = RED,
                                            modifier = Modifier.clickable {
                                                ask("删掉这条样本？",
                                                    "数字 $k 的 1 条（${label(s)}）。删后不会再拿它比对。",
                                                    listOf(s.rel))
                                            }.padding(2.dp))
                                    }
                                }
                            }
                        }
                    }
                    // ---- 地名样本 ----
                    Spacer(Modifier.height(6.dp))
                    Text("地名样本", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TXT)
                    Spacer(Modifier.height(2.dp))
                    Text("按远征编号各存一条；自动的每个编号最多 1 张。", fontSize = 10.sp, color = FAINT)
                    Spacer(Modifier.height(6.dp))
                    val names = list.filter { it.dir == "name_rows" }
                    if (names.isEmpty()) Text("没有地名样本", fontSize = 12.sp, color = FAINT)
                    for (s in names) {
                        val b = thumbs[s.rel]
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp)
                                .background(CARD, RoundedCornerShape(10.dp))
                                .border(1.dp, STROKE, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (b != null) {
                                Image(bitmap = b.asImageBitmap(), contentDescription = "地名样本",
                                    modifier = Modifier.width(96.dp).height(22.dp),
                                    contentScale = ContentScale.Fit)
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${s.key} · ${YZ_TABLE[s.key]?.n ?: "未知名"}",
                                    fontSize = 12.sp, color = TXT)
                                Text(label(s), fontSize = 10.sp, color = DIM)
                            }
                            Text("删这条", fontSize = 11.sp, color = RED,
                                modifier = Modifier.clickable {
                                    ask("删掉这条地名样本？",
                                        "${s.key}（${label(s)}）这一条。删后这一行不再拿它比对。",
                                        listOf(s.rel))
                                }.padding(4.dp))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            // ---- 底部：清自动 / 清全部 ----
            val autos = list.filter { it.auto }
            if (autos.isNotEmpty()) {
                Text("清空全部自动样本（${autos.size} 条）", fontSize = 13.sp, color = RED,
                    modifier = Modifier.fillMaxWidth().clickable {
                        ask("清空全部自动样本？",
                            "只删自动学的（数字 _a ＋ 地名 _auto），手动教的不动。共 ${autos.size} 条。",
                            autos.map { it.rel })
                    }.padding(vertical = 10.dp))
            }
            Text("清空全部本机样本（${list.size} 条）", fontSize = 13.sp, color = RED,
                modifier = Modifier.fillMaxWidth().clickable {
                    if (list.isNotEmpty()) {
                        ask("清空全部本机样本？",
                            "本机学的 ${list.size} 条全删；App 内置模板不会动。清完要重新校准来学。",
                            list.map { it.rel })
                    }
                }.padding(vertical = 10.dp))
            Spacer(Modifier.height(10.dp))
        }
        askTitle?.let { t ->
            AlertDialog(
                onDismissRequest = { askTitle = null },
                title = { Text(t, fontSize = 16.sp, color = TXT) },
                text = { Text(askDesc, fontSize = 13.sp, color = DIM) },
                confirmButton = {
                    TextButton(onClick = {
                        askTitle = null
                        del(askRels)
                    }) { Text("删", fontSize = 14.sp, color = RED) }
                },
                dismissButton = {
                    TextButton(onClick = { askTitle = null }) {
                        Text("算了", fontSize = 14.sp, color = DIM)
                    }
                }
            )
        }
    }
}

/** 测试读数页：选一张状况页截图试读，列出五队结果；没读出的点它去校准 */
@Composable
fun TestReadScreen(
    onBack: () -> Unit,
    onCalibrate: (Int, Bitmap, Long) -> Unit,
    onCalibrateTsh: (Int, Bitmap, Long) -> Unit = { _, _, _ -> },
) {
    val ctx = LocalContext.current
    val panel = remember { Panels.of(ctx) }
    // 1.0.12o：右栏（天守阁日课）也一起试读
    val tshReader = remember { TenshuReader(ctx) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var rows by remember { mutableStateOf<List<PanelReader.Row>?>(null) }
    var tCells by remember { mutableStateOf<List<TenshuReader.Cell>?>(null) }
    var at by remember { mutableStateOf(0L) }
    var tried by remember { mutableStateOf(false) }

    fun setShot(b: Bitmap, whenAt: Long) {
        bmp = b
        at = whenAt
        rows = runCatching { panel.read(b) }.getOrNull()
        tCells = runCatching { tshReader.read(b) }.getOrNull()
        tried = true
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val b = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (b != null) setShot(b, System.currentTimeMillis())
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
                Text("测试读数", fontSize = 14.sp, color = DIM)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("选一张「状况」页截图，试试这次读得怎么样",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TXT)
                Spacer(Modifier.height(4.dp))
                Text("哪一队没读出就点它后面的「校准」，对着截图填一次以后就认得。",
                    fontSize = 11.sp, color = DIM)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { pick.launch("image/*") },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BLUE)
                    ) { Text("从相册选一张", fontSize = 13.sp, color = Color.White) }
                    Spacer(Modifier.width(10.dp))
                    TextButton(onClick = {
                        val p = RecogState.shotPath
                        val sh = if (p.isNotBlank()) runCatching { BitmapFactory.decodeFile(p) }.getOrNull() else null
                        if (sh != null) setShot(sh, if (RecogState.shotAt > 0) RecogState.shotAt else System.currentTimeMillis())
                    }) { Text("用最近那一帧", fontSize = 12.sp, color = BLUE) }
                }
                Spacer(Modifier.height(10.dp))
                if (tried && bmp != null) {
                    ShotImage(bmp!!)
                    Spacer(Modifier.height(8.dp))
                    if (rows == null) {
                        Text("这张图认不上面板（不是「状况」页，或方向/分辨率不对）",
                            fontSize = 12.sp, color = RED)
                    } else {
                        rows!!.forEach { r ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(teamName(r.no), fontSize = 12.sp, color = DIM,
                                    modifier = Modifier.width(56.dp))
                                Text(rowStatusText(r), fontSize = 13.sp, color = TXT,
                                    modifier = Modifier.weight(1f))
                                TextButton(onClick = { bmp?.let { onCalibrate(r.no, it, at) } }) {
                                    Text("校准", fontSize = 13.sp, color = BLUE)
                                }
                            }
                        }
                    }
                    // 1.0.12o：右栏（内番 / 锻刀 / 修复）也一起试读
                    Spacer(Modifier.height(6.dp))
                    Text("右栏 · 内番 / 锻刀 / 修复（天守阁）", fontSize = 12.sp, color = DIM)
                    Spacer(Modifier.height(4.dp))
                    if (tCells == null) {
                        Text("右栏没认出来（锚点没对上 / 不是「状况」页）",
                            fontSize = 12.sp, color = RED)
                    } else {
                        tCells!!.forEach { c ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(Tenshu.SLOT_NAMES[c.slot], fontSize = 12.sp, color = DIM,
                                    modifier = Modifier.width(76.dp))
                                Text(tshCellText(c), fontSize = 13.sp, color = TXT,
                                    modifier = Modifier.weight(1f))
                                TextButton(onClick = { bmp?.let { onCalibrateTsh(c.slot, it, at) } }) {
                                    Text("校准", fontSize = 13.sp, color = BLUE)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
