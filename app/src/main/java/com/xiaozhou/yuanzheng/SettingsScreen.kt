package com.xiaozhou.yuanzheng

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页。三样都是他亲口要的：
 *   提醒方式 A（常驻监控）／ B（系统闹钟）都留，用户自己选
 *   提前几分钟可调，像闹钟一样
 *   响铃方式可调
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: Prefs,
    monitoring: Boolean,
    onToggleMonitor: () -> Unit,
    onBack: () -> Unit,
) {
    var useService by remember { mutableStateOf(prefs.useService) }
    var lead by remember { mutableIntStateOf(prefs.leadMinutes) }
    var soundOn by remember { mutableStateOf(prefs.soundOn) }
    var vibrateOn by remember { mutableStateOf(prefs.vibrateOn) }
    var tone by remember { mutableStateOf(prefs.tone) }
    var customName by remember { mutableStateOf(prefs.customName) }

    val ctx = LocalContext.current
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player?.release() } }

    // 选一首自己的音频当铃声：复制进音乐库，拿到系统读得动的地址，再建新渠道
    val pickSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = SoundImport.displayName(ctx, uri)
            val newUri = SoundImport.import(ctx, uri, name)
            if (newUri == null) {
                android.widget.Toast
                    .makeText(ctx, "这个文件没能拷进来，换一个试试", android.widget.Toast.LENGTH_SHORT)
                    .show()
            } else {
                SoundImport.deleteOld(ctx, prefs.customUri)
                prefs.customUri = newUri.toString()
                prefs.customName = name
                prefs.tone = "custom"
                customName = name
                tone = "custom"
                Notifier.rebuild(ctx)
                runCatching {
                    player?.release()
                    player = MediaPlayer.create(ctx, newUri)?.apply { start() }
                }
            }
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(BG).systemBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compact = maxWidth < 372.dp
        val side = if (compact) 16.dp else 22.dp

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
                Text("返回", fontSize = 14.sp, color = DIM)
            }

            Spacer(Modifier.height(6.dp))
            Text("设置", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = TXT)

            // ── 提醒方式 ──
            Spacer(Modifier.height(22.dp))
            SectionTitle("提醒方式")
            Spacer(Modifier.height(8.dp))

            ModeCard(
                title = "常驻监控",
                desc = "状态栏一直挂一条，能看还剩多久。靠后台活着，清掉就断；代价是多一条通知。",
                on = useService,
                onClick = { useService = true; prefs.useService = true }
            )
            Spacer(Modifier.height(8.dp))
            ModeCard(
                title = "系统闹钟",
                desc = "不占通知栏，但要挂在后台。被清理掉就不响 —— 记得在最近任务里锁住它。",
                on = !useService,
                onClick = { useService = false; prefs.useService = false }
            )
            // 选了「系统闹钟」才提这一项：没开的话到点会晚，得让他自己知道
            if (!useService) ExactAlarmNotice()

            // ── 提前提醒 ──
            Spacer(Modifier.height(22.dp))
            SectionTitle("提前提醒")
            Spacer(Modifier.height(4.dp))
            Text("到点前多久先响一次，好收手头的事。", fontSize = 12.sp, color = DIM)
            Spacer(Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Prefs.LEAD_OPTIONS.forEach { m ->
                    Chip(
                        text = if (m == 0) "不提醒" else "$m 分",
                        on = lead == m,
                        compact = compact
                    ) {
                        lead = m
                        prefs.leadMinutes = m
                    }
                }
            }

            // ── 到点怎么叫你：响铃、震动各管自己 ──
            Spacer(Modifier.height(22.dp))
            SectionTitle("到点怎么叫你")
            Spacer(Modifier.height(4.dp))
            Text("两个分开的开关，四个组合都行。", fontSize = 12.sp, color = DIM)
            Spacer(Modifier.height(10.dp))

            ToggleRow("响铃", if (soundOn) "到点响一声" else "不响", soundOn) {
                soundOn = it
                prefs.soundOn = it
            }
            Spacer(Modifier.height(8.dp))
            ToggleRow("震动", if (vibrateOn) "跟着一起震" else "不震", vibrateOn) {
                vibrateOn = it
                prefs.vibrateOn = it
            }

            // ── 提示音 ──
            Spacer(Modifier.height(18.dp))
            Text("提示音", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TXT)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Prefs.TONES.forEach { t ->
                    Chip(text = t.label, on = tone == t.key, compact = compact) {
                        tone = t.key
                        prefs.tone = t.key
                        // 渠道的声音是锁死的，换音色只能换渠道 ID
                        Notifier.rebuild(ctx)
                        runCatching {
                            player?.release()
                            player = MediaPlayer.create(ctx, t.res)?.apply { start() }
                        }
                    }
                }
                // 从文件里选一首自己的（v0.9.6）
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
            Text("点一下先试听。换完音色，下一次提醒才用新的。", fontSize = 11.sp, color = FAINT)
            Spacer(Modifier.height(8.dp))
            Text(
                "▶ 响一次试试",
                fontSize = 12.sp,
                color = BLUE,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.clickable {
                    Notifier.testSound(ctx, prefs.mode, prefs.tone)
                }
            )
            if (SoundImport.supported()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    "「自定义」会复制一份到手机音乐库（Music/鸣家工具屋），别在那儿删它 —— 删了会退回三嘀。" +
                        "放进去之后，系统闹钟里也能选到它。",
                    fontSize = 11.sp, color = FAINT
                )
            }

            // ── 读取状况（识别） ──
            Spacer(Modifier.height(24.dp))
            SectionTitle("读取状况")
            Spacer(Modifier.height(8.dp))

            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                while (true) { kotlinx.coroutines.delay(600); tick++ }
            }
            val line = remember(tick) { RecogState.line }
            val detail = remember(tick) { RecogState.detail }
            val running = remember(tick) { RecogState.running }
            val gameLine = remember(tick) { RecogState.gameLine }
            val gameDetail = remember(tick) { RecogState.gameDetail }
            val gameAt = remember(tick) { RecogState.gameAt }

            Text(
                "游戏里点开「状况」，再点它，它读左边那五条队 —— 哪几队在远征、各剩多久，" +
                    "读到一个就写进主页的到点时刻，不用你自己填。" +
                    "开了「${prefs.tenshuName}」页顶的「开始监管」，读的时候右栏的内番、锻刀、修复也一起读。" +
                    "下面这颗按钮只是把「读取状况」放到屏幕上，它自己不会读。" +
                    "读不读、什么时候读，你在游戏里自己点。",
                fontSize = 11.sp, color = FAINT, lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))

            // 做成一颗看得出来的按钮：之前这里是一行蓝字，跟他上面的小标题长得一样，
            // 截图里像「读取状况」写了两次（12-12 小昼看到）。
            Box(
                Modifier.fillMaxWidth().height(44.dp)
                    .background(
                        if (running) Color(0xFFFDF1F1) else Color(0xFFF1F5FF),
                        RoundedCornerShape(22.dp)
                    )
                    .border(
                        1.dp,
                        if (running) RED.copy(alpha = 0.55f) else BLUE.copy(alpha = 0.45f),
                        RoundedCornerShape(22.dp)
                    )
                    .clickable { readStatusEntryClick(ctx) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (running) "停止读取" else "把「读取状况」放到屏幕上",
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    color = if (running) RED else BLUE
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                when {
                    running -> "正在读。读完在悬浮按钮上点一下，或在这儿点「停止读取」。"
                    FloatingService.canOverlay(ctx) ->
                        "屏幕边上那颗「读取状况」就是它 —— 进游戏、点开状况、点它。读完再点一下停，或点 × 收起来。"
                    else ->
                        "第一次要先给「显示在其他应用上层」的权限（这一步系统不让我们代开），给一次就长期有效，重启手机也还在。"
                },
                fontSize = 10.sp, color = FAINT, lineHeight = 15.sp
            )
            if (gameLine.isNotBlank() || line != "还没开始") {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .background(Color(0xFFFBF9F5), RoundedCornerShape(10.dp))
                        .border(1.dp, BORDER, RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Column {
                        if (gameLine.isNotBlank()) {
                            Text(
                                "最近一次在游戏里看到的",
                                fontSize = 10.sp, color = FAINT
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(gameLine, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TXT)
                            if (gameDetail.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(gameDetail, fontSize = 12.sp, color = DIM, lineHeight = 17.sp)
                            }
                            if (gameAt > 0) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                                        .format(java.util.Date(gameAt)),
                                    fontSize = 10.sp, color = FAINT
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text("此刻这一帧", fontSize = 10.sp, color = FAINT)
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(line, fontSize = 12.sp, color = if (running) TXT else DIM)
                        if (detail.isNotBlank() && detail != gameDetail) {
                            Spacer(Modifier.height(2.dp))
                            Text(detail, fontSize = 11.sp, color = DIM, lineHeight = 16.sp)
                        }
                    }
                }
            }

            // ── 它读到的那一帧 ──
            // 这一个是给玩家看的证据，不是装饰：他自己看见截的是「状况」那一页，
            // 比我们说一百句「只读远征、不看别的」都管用（12-12 小昼定的）。
            val shotPath = remember(tick) { RecogState.shotPath }
            ShotCard("它读到的那一帧（点一下放大）", shotPath)

            // ── 2026-12-30：没认出来时实际截到的那一帧 ──
            // 原来 last_fail.jpg 注释写着「只给排查，不进界面」，玩家报「读不全」时
            // 我们看不见它到底截到了什么。现在直接摆出来：一张检查页截图就能定案，
            // 不用开 VERBOSE、不向玩家要任何日志（小昼点头）。
            val failPath = remember(tick) { RecogState.failPath }
            val failReason = remember(tick) { RecogState.failReason }
            if (failPath.isNotBlank()) {
                ShotCard("这一帧它截到了什么 · 没认出来（点一下放大）", failPath, failReason)
                Spacer(Modifier.height(4.dp))
                Text(
                    "把设置页这一张截给我们，就能看出它卡在哪一关 —— 不用日志。",
                    fontSize = 10.sp, color = FAINT
                )
            }

            // ── 说明 ──
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.fillMaxWidth()
                    .background(Color(0xFFFBF9F5), RoundedCornerShape(12.dp))
                    .border(1.dp, BORDER, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Column {
                    Text("说明", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = TXT)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "只有你点它的时候，它才看画面。你不点，它一帧都不看；" +
                            "点 × 收起来之后，也不看。\n\n" +
                            "去哪、单程多久、什么时候到点、能拿多少资源，全从「状况」那五条行里读，" +
                            "不用你自己填。认不出是哪张图就先只填区域；连区域都认不出，那一格不写 —— " +
                            "宁可不填，也不填错。读出名字之后还会拿单程时长当尺子：" +
                            "剩余时间比单程还长，说明读飞了，这一帧直接丢掉。" +
                            "有远征没认出来，进那一队详情页点「指定」选一次 —— " +
                            "下次它就自己认得了，不用重装。",
                        fontSize = 11.sp, color = DIM, lineHeight = 17.sp
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = onToggleMonitor,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (monitoring) RED else BLUE
                )
            ) {
                Text(
                    if (monitoring) "停止监控" else "开始监控",
                    fontSize = 17.sp, color = Color.White
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TXT)
}

/**
 * 「精确闹钟」没开时的提示条（12-13 加）。
 *
 * 这一项 Android 12 起是特殊权限：不给弹框、代码也申请不了，只能他自己去系统设置里拨。
 * 所以我们只做两件事 —— 把「不准」这件事说明白，然后把他送到那一页。不代开，也不假装开好了。
 * 他从系统设置回来之后这条要自己消失，否则等于在骗他「还没开」。
 */
@Composable
internal fun ExactAlarmNotice() {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(!Alarms.needsExactSetting(ctx)) }

    if (!ok) {
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(1500)
                ok = !Alarms.needsExactSetting(ctx)
            }
        }

        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.fillMaxWidth()
                .background(Color(0xFFFDF1F1), RoundedCornerShape(14.dp))
                .border(1.dp, RED.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("精确闹钟还没开", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = RED)
                Spacer(Modifier.weight(1f))
                Text("到点会晚", fontSize = 11.sp, color = RED.copy(alpha = 0.8f))
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "「系统闹钟」这个模式要它才准。安卓 12 起这是单独一项，App 弹不出框，" +
                    "只能你自己去拨一下。不开也能响，但系统会往后拖 —— 可能几分钟，也可能十几分钟。",
                fontSize = 11.sp, color = DIM, lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.height(38.dp)
                    .background(RED, RoundedCornerShape(19.dp))
                    .clickable { Alarms.openExactSetting(ctx) }
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "去开这一项", fontSize = 13.sp,
                    color = Color.White, fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
internal fun ModeCard(title: String, desc: String, on: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (on) Color(0xFFF3F6FF) else CARD, RoundedCornerShape(14.dp))
            .border(
                if (on) 2.dp else 1.dp,
                if (on) BLUE else BORDER,
                RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                color = if (on) BLUE else TXT)
            Spacer(Modifier.weight(1f))
            if (on) Text("已选", fontSize = 11.sp, color = BLUE)
        }
        Spacer(Modifier.height(5.dp))
        Text(desc, fontSize = 11.sp, color = DIM, lineHeight = 17.sp)
    }
}

@Composable
internal fun Chip(text: String, on: Boolean, compact: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(36.dp)
            .background(if (on) BLUE else CARD, RoundedCornerShape(18.dp))
            .border(1.dp, if (on) BLUE else BORDER, RoundedCornerShape(18.dp))
            .clickable { onClick() }
            .padding(horizontal = if (compact) 11.dp else 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 13.sp, color = if (on) Color.White else DIM)
    }
}

/** 检查页里的一张实截帧：点一下放大。读到的那一帧、没认出来的那一帧共用。 */
@Composable
private fun ShotCard(label: String, path: String, note: String = "") {
    if (path.isNotBlank()) {
        val f = remember(path) { java.io.File(path) }
        if (f.exists()) {
            var zoom by remember { mutableStateOf(false) }
            val bmp = remember(path, f.lastModified()) {
                runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
            }
            if (bmp != null) {
                Spacer(Modifier.height(14.dp))
                Text(label, fontSize = 10.sp, color = FAINT)
                if (note.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(note, fontSize = 11.sp, color = DIM, lineHeight = 16.sp)
                }
                Spacer(Modifier.height(5.dp))
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = label,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .border(1.dp, BORDER, RoundedCornerShape(10.dp))
                        .clickable { zoom = true }
                )
                if (zoom) {
                    androidx.compose.ui.window.Dialog(onDismissRequest = { zoom = false }) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { zoom = false }
                        )
                    }
                }
            }
        }
    }
}

/** 一行带开关的设置。整行都能点，不用瞄准那个小球。 */
@Composable
private fun ToggleRow(title: String, desc: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(CARD, RoundedCornerShape(14.dp))
            .border(1.dp, if (on) BLUE.copy(alpha = 0.35f) else BORDER, RoundedCornerShape(14.dp))
            .clickable { onChange(!on) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TXT)
            Spacer(Modifier.height(2.dp))
            Text(desc, fontSize = 11.sp, color = DIM)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.width(46.dp).height(26.dp)
                .background(if (on) BLUE else Color(0xFFD9D3C8), RoundedCornerShape(13.dp)),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                Modifier.padding(horizontal = 3.dp).width(20.dp).height(20.dp)
                    .background(Color.White, RoundedCornerShape(10.dp))
            )
        }
    }
}
