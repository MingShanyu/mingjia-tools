package com.xiaozhou.yuanzheng

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * 通知渠道。
 *
 * ⚠️ 这里最要命的一条：**渠道的声音和振动节奏，创建之后都改不了**。
 *   所以「换提示音」这件事只能换渠道 ID —— 见 rebuild()。
 *   踩过两次：v0.4 换声音、v0.7 换振动，都是靠换 ID 才生效。
 *
 * v0.9（12-08）：
 *   「到点怎么叫你」从三选一改成两个独立开关，渠道跟着变成四格：
 *     响+震 → yz_due_<音色>_v
 *     只响   → yz_due_<音色>_q   ← 这次新补的一格，以前没有
 *     只震   → yz_alert_vibrate
 *     都关   → yz_alert_silent
 */
object Notifier {

    const val CH_VIBRATE = "yz_alert_vibrate"
    const val CH_SILENT = "yz_alert_silent"
    /**
     * 要响的那一档。
     *
     * ⚠️ 2026-12-13 晚改了它的含义：这条渠道**自己是静音的**（setSound(null)），
     *    声音改由 Sounder 这个 MediaPlayer 播。原来交给渠道播，在 MuMu 上
     *    配置全对、就是不响（详见 Sounder 的注释）。
     *    渠道留着是为了「横幅 + 点进去」这半件事，响不响不归它管了。
     */
    const val CH_LOUD = "yz_alert_loud"
    const val CH_ONGOING = "yz_ongoing"

    const val ID_ONGOING = 1

    /** 震 0.7 → 停 0.15 → 震 0.7 → 停 0.15 → 震 0.9（系统实测只执行前两段） */
    val VIB = longArrayOf(0, 700, 150, 700, 150, 900)

    /**
     * 音源地址。给 Sounder 用 —— 现在声音是 App 自己播的，不是渠道播的。
     *
     * 自定义铃声：指向音乐库里那条。文件被删了（或那条 URI 已经失效）就退回
     * 内置的三连嘀嘀嘀，别让「选了自定义」变成一个「设置看着有、实际哑掉」的状态。
     */
    fun soundUri(ctx: Context, toneKey: String): Uri? =
        soundUriFor(ctx, toneKey, Prefs(ctx).customUri)

    /** 1.0.12o：按指定「自定义铃声地址」取音源 —— 天守阁自己的铃声用（不读远征那份） */
    fun soundUriFor(ctx: Context, toneKey: String, customUri: String): Uri? {
        if (toneKey == "custom") {
            if (customUri.isNotBlank()) return Uri.parse(customUri)
            return Uri.parse("android.resource://${ctx.packageName}/${Prefs.TONES[0].res}")
        }
        return Uri.parse("android.resource://${ctx.packageName}/${Prefs.toneByKey(toneKey).res}")
    }

    private fun alarmAttrs() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    fun ensure(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return

        nm.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "监控状态", NotificationManager.IMPORTANCE_LOW).apply {
                description = "常驻显示哪一队、几点收，不响"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SILENT, "到点提醒（静音）", NotificationManager.IMPORTANCE_LOW).apply {
                enableVibration(false)
                setSound(null, null)
                setShowBadge(true)
            }
        )
        // 要响的那一档：弹横幅、能点，但**自己不发声**。
        // 声音由 Sounder 那个 MediaPlayer 播（原因见 Sounder 注释）。
        nm.createNotificationChannel(
            NotificationChannel(CH_LOUD, "到点提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "弹横幅，点一下直接进游戏。声音由工具自己播"
                setSound(null, null)
                enableVibration(false)
            }
        )
        // 清掉走过的弯路：
        //   · yz_due_* / yz_tone_* 是「渠道替我们播声音」时代的产物，现在声音自己播，
        //     留着只会在系统设置里出现一堆同名「到点提醒」，玩家改了也不影响实际声音 ——
        //     这种「看着能调、实际没用」的开关比没有更害人。
        //   · CH_VIBRATE 是「渠道管振动」时代的产物，同样理由删掉。
        nm.notificationChannels
            .filter {
                it.id.startsWith("yz_due_") || it.id.startsWith("yz_tone_") || it.id == CH_VIBRATE
            }
            .forEach { runCatching { nm.deleteNotificationChannel(it.id) } }
    }

    /**
     * 换提示音。
     *
     * ⚠️ 2026-12-13 晚之后这个函数几乎是空的：声音改由 App 自己播（Sounder），
     *    渠道不再承载音色，换音色只要下一次播的时候取新的 URI 就行，
     *    没有「渠道声音锁死」这回事了。
     *    留着是因为设置页切音色时会调它 —— 顺手 ensure 一遍，保证渠道在。
     */
    fun rebuild(ctx: Context) {
        ensure(ctx)
    }

    /**
     * 渠道 → 用哪一条。要响走 CH_LOUD（静音渠道）+ Sounder 自己播，不要响走 CH_SILENT。
     *
     * **震动不归渠道管，声音现在也不归**：
     *   v0.9 实测两次，带振动设置的渠道一次不震（dumpsys 全对、就是不震）；
     *   12-13 晚 MuMu 再实测一次，带声音设置的渠道一次不响（mSound 非空、
     *   importance=4、闹钟音量 7/7、勿扰关，就是不响）。
     *   两件事同一个结论：**别指望渠道，自己来。**
     */
    private fun channelOf(ctx: Context, mode: Int, tone: String): String =
        if (mode and 1 != 0) CH_LOUD else CH_SILENT

    /**
     * 后台自己震。「只震」这一格必须走这里，不能靠通知渠道。
     * 用 USAGE_ALARM，和响铃同一档，锁屏、游戏中也照样震。
     */
    private fun buzz(ctx: Context) {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
        else
            @Suppress("DEPRECATION") ctx.getSystemService(android.os.Vibrator::class.java)
        if (v == null || !v.hasVibrator()) return
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            android.os.VibrationEffect.createWaveform(VIB, -1)
        else
            @Suppress("DEPRECATION") null
        runCatching {
            if (effect != null) v.vibrate(effect, alarmAttrs())
            else @Suppress("DEPRECATION") v.vibrate(VIB, -1)
        }
        YzLog.d("YZ", "buzz 自己震 ${VIB.contentToString()}")
    }

    private fun openApp(ctx: Context, code: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            ctx, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 点一下直接进游戏；游戏没装才退回本 App。
     *  ⚠️ 1.0.11a（12-19 玩家反馈）：**不要再加 FLAG_ACTIVITY_CLEAR_TOP**。
     *     加了它，游戏在后台还活着时会把游戏主界面清栈重建 —— 玩家看到的是"把游戏重启了一遍"。
     *     现在就是桌面图标那一套（getLaunchIntentForPackage 自带的 NEW_TASK | RESET_TASK_IF_NEEDED）：
     *     任务还在 → 直接带回前台、停在原界面；没开 → 正常启动。
     */
    private fun openGame(ctx: Context, code: Int): PendingIntent {
        val launch = GameJump.intent(ctx)
        val i = launch ?: Intent(ctx, MainActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            ctx, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 「停止铃声」→ 广播给 RingStopReceiver（顺带把这一条通知撤掉） */
    private fun stopRing(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, RingStopReceiver::class.java)
            .setAction(RingStopReceiver.ACTION_STOP)
            .putExtra("id", id)
        return PendingIntent.getBroadcast(
            ctx, 8000 + id, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * 常驻那条。alert = true 表示「有队伍到点了」——
     * 这条永远置顶、不会被 MIUI 折叠，所以到点的信息要搭在它身上，
     * 光靠单独的到点通知会被折叠到看不见。
     */
    fun buildOngoing(ctx: Context, text: String, alert: Boolean = false, title: String? = null): Notification {
        val b = NotificationCompat.Builder(ctx, CH_ONGOING)
            .setSmallIcon(R.drawable.ic_notify)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (alert) {
            b.setContentTitle(title ?: "远征到点 · 去收")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openGame(ctx, 400))
        } else {
            b.setContentTitle(title ?: "远征监控中")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openApp(ctx, 100))
        }
        return b.build()
    }

    // ── 1.0.12o：天守阁到点提醒 ─────────────────────────────
    // 通知 ID 跟远征分开：到点 500+槽号、提前 600+槽号（远征是 200+队号 / 300+队号）。

    /** 天守阁到点标题；slot 见 Tenshu.SLOT_NAMES */
    private fun tshDueTitle(slot: Int): String = when (slot) {
        0 -> "内番好了 · 去收"
        in 1..4 -> "${Tenshu.SLOT_NAMES[slot]} · 锻刀好了"
        else -> "${Tenshu.SLOT_NAMES[slot]} · 修好了"
    }

    fun notifyTshDue(ctx: Context, slot: Int, mode: Int, tone: String, customUri: String) {
        val id = 500 + slot
        val stop = stopRing(ctx, id)
        val b = NotificationCompat.Builder(ctx, channelOf(ctx, mode, tone))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tshDueTitle(slot))
            .setContentText("${Tenshu.SLOT_NAMES[slot]} · 现在可收")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openGame(ctx, id))
            .addAction(R.drawable.ic_notify, "停止铃声", stop)
            .setDeleteIntent(stop)
        if (mode and 2 != 0) buzz(ctx)
        if (mode and 1 != 0) Sounder.play(ctx, tone, reps = 3, customUri = customUri)
        YzLog.d("YZ", "tsh due slot=$slot mode=$mode tone=$tone")
        ctx.getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    fun notifyTshSoon(ctx: Context, slot: Int, mins: Int, mode: Int, tone: String, customUri: String) {
        val id = 600 + slot
        val b = NotificationCompat.Builder(ctx, channelOf(ctx, mode, tone))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("${Tenshu.SLOT_NAMES[slot]} 还有 $mins 分钟")
            .setContentText("手头的事收个尾")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, id))
        if (mode and 2 != 0) buzz(ctx)
        if (mode and 1 != 0) Sounder.play(ctx, tone, reps = 1, customUri = customUri)
        YzLog.d("YZ", "tsh soon slot=$slot mins=$mins mode=$mode tone=$tone")
        ctx.getSystemService(NotificationManager::class.java).notify(id, b.build())
    }

    fun notifyDue(ctx: Context, t: Team, mode: Int, tone: String) {
        val stop = stopRing(ctx, 200 + t.no)
        val b = NotificationCompat.Builder(ctx, channelOf(ctx, mode, tone))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("${teamName(t.no)} 远征结束")
            .setContentText("${t.place} · 现在可收")
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText(if (t.code.isNotBlank())
                    "${t.place}（${yzSerial(t.code)}）到点了。点这里直接进游戏收队。"
                else
                    "${t.place}到点了。点这里直接进游戏收队。"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openGame(ctx, 200 + t.no))
            // 1.0.11a：一声响着的时候可以掐掉 —— 通知上的按钮，或直接把这条划掉
            .addAction(R.drawable.ic_notify, "停止铃声", stop)
            .setDeleteIntent(stop)
        if (mode and 2 != 0) buzz(ctx)
        // 声音自己播，3 遍 —— 隔着一层模拟器、戴着耳机、游戏还在放 BGM，
        // 一遍通知音很容易整条错过。
        if (mode and 1 != 0) Sounder.play(ctx, tone, reps = 3)
        YzLog.d("YZ", "due mode=$mode tone=$tone 渠道=${channelOf(ctx, mode, tone)}")
        ctx.getSystemService(NotificationManager::class.java).notify(200 + t.no, b.build())
    }

    fun notifySoon(ctx: Context, t: Team, mins: Int, mode: Int, tone: String) {
        val b = NotificationCompat.Builder(ctx, channelOf(ctx, mode, tone))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("${teamName(t.no)} 还有 $mins 分钟")
            .setContentText("${t.place} · 手头的事收个尾")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, 300 + t.no))
        if (mode and 2 != 0) buzz(ctx)
        // 提前提醒只播一遍：这时候人还在忙，一声够了，连播三遍是骚扰
        if (mode and 1 != 0) Sounder.play(ctx, tone, reps = 1)
        YzLog.d("YZ", "soon mode=$mode tone=$tone")
        ctx.getSystemService(NotificationManager::class.java).notify(300 + t.no, b.build())
    }

    /**
     * 试听「到点那一声」。
     *
     * ⚠️ 2026-12-13 晚改了：原来这个函数是故意走**通知渠道**播的，用来证明
     *    「渠道到底会不会响」。现在渠道不发声了，声音由 Sounder 播 ——
     *    所以这一下验证的就变成「App 自己播，你听不听得见」。
     *    两件事都重要，只是现在只剩后一件归我们管。
     */
    fun testSound(ctx: Context, mode: Int, tone: String) {
        ensure(ctx)
        val b = NotificationCompat.Builder(ctx, channelOf(ctx, mode or 1, tone))
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("铃声试听")
            .setContentText("到点就是这个声音")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
        if (mode and 2 != 0) buzz(ctx)
        Sounder.play(ctx, tone, reps = 1)
        ctx.getSystemService(NotificationManager::class.java).notify(900, b.build())
        YzLog.d("YZ", "testSound tone=$tone uri=${soundUri(ctx, tone)}")
    }

    fun cancel(ctx: Context, id: Int) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    /** 停止监控时全清：常驻、各队的到点与提前提醒 */
    fun cancelAll(ctx: Context) {
        // 停止监控时把那声还在播的也掐掉 —— 否则点了「停止」它还在响，
        // 玩家会以为没停掉。
        Sounder.stop()
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.cancelAll()
    }
}
