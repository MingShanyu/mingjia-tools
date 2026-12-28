package com.xiaozhou.yuanzheng

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 系统闹钟模式（他说的 B）。不用常驻通知，到点由系统叫醒。
 * 好处：通知栏干净，不常驻一条。
 * 代价：Android 12 起要「精确闹钟」权限。
 * ⚠️ 2026-12-08 实测（你这台 MIUI）：手动清理后台后，这条闹钟会被系统一并撤掉，到点不响。
 *    ⇒ 这个模式**必须让 App 活在后台**：最近任务里锁住卡片 + 自启动 + 省电无限制。
 *    原先写的「App 被杀也照响」是错的，当天已改掉。
 */
object Alarms {

    private fun pi(ctx: Context, teamNo: Int, lead: Boolean): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra("team", teamNo)
            putExtra("lead", lead)
        }
        val code = teamNo * 2 + if (lead) 1 else 0
        return PendingIntent.getBroadcast(
            ctx, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 1.0.12o：天守阁槽位的闹钟（requestCode 100+槽*2+提前，跟远征 1..10 分开） */
    private fun tshPi(ctx: Context, slot: Int, lead: Boolean, due: Long): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra("tsh", slot)
            putExtra("tshDue", due)
            putExtra("lead", lead)
        }
        val code = 100 + slot * 2 + if (lead) 1 else 0
        return PendingIntent.getBroadcast(
            ctx, code, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        // 远征监控开着才排远征的（只开天守阁监管时不能把远征的旧数据也排上）
        if (p.monitoring) {
            Teams.list.filter { it.arranged }.forEach { t ->
                setExact(am, t.dueAt, pi(ctx, t.no, false))
                if (p.leadMinutes > 0) {
                    setExact(am, t.dueAt - p.leadMinutes * 60_000L, pi(ctx, t.no, true))
                }
            }
        }
        // 1.0.12o：天守阁到点（只排在跑的、且这个槽的提醒开关开着）
        if (p.tenshuMonitoring) {
            for (i in Tenshu.VALID_SLOTS) {
                if (!Tenshu.isNotifyOn(p, i)) continue
                if (Tenshu.statusOf(i) != Tenshu.ST_RUN) continue
                val due = Tenshu.dueAt[i]
                if (due <= now) continue
                setExact(am, due, tshPi(ctx, i, false, due))
                if (p.tenshuLead > 0) {
                    val leadAt = due - p.tenshuLead * 60_000L
                    if (leadAt > now) setExact(am, leadAt, tshPi(ctx, i, true, due))
                }
            }
        }
    }

    /** 逐条 try：没给精确闹钟权限时降级成非精确，别整个崩掉 */
    private fun setExact(am: AlarmManager, at: Long, pi: PendingIntent) {
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        // 1.0.14a：按 1..5 无条件撤 —— 一键清空之后 Teams 里已经没有 arranged 的队了，
        // 还按「现在 arranged 的队」遍历就会漏掉之前那 5 队挂着的闹钟。
        for (no in 1..5) {
            am.cancel(pi(ctx, no, false))
            am.cancel(pi(ctx, no, true))
        }
        // 1.0.12o：天守阁的也一起撤（槽 0..8 都撤，不管现在开没开）
        for (i in 0..8) {
            am.cancel(tshPi(ctx, i, false, 0L))
            am.cancel(tshPi(ctx, i, true, 0L))
        }
    }

    /** 1.0.14a：一键清空之后重排 —— 先撤旧闹钟，再按现在的数据和开关重排 */
    fun rebuild(ctx: Context) {
        cancelAll(ctx)
        val p = Prefs(ctx)
        if (!p.useService && (p.monitoring || p.tenshuMonitoring)) scheduleAll(ctx)
    }

    // ── 精确闹钟：Android 12 起的特殊权限 ────────────────────
    // 它不给弹框、不给代码申请，只能由用户自己在系统设置里拨。
    // 没开也能响（上面降级成 am.set），但系统会往后拖 —— 可能是几分钟，也可能十几分钟。
    // 所以 App 能做的是两件：说清楚「不准」这件事，和把他送到那一页。

    /** 这个系统版本上，精确闹钟是不是要用户单独开的一项。 */
    fun needsExactSetting(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 && !canExact(ctx)

    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return true
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /** 跳系统那一页。App 不代开、也不假装开好了。
     *  有些定制系统（MIUI 等）没有这个页面 → 退回「应用详情」，里面也能找到。 */
    fun openExactSetting(ctx: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        val pkg = Uri.parse("package:" + ctx.packageName)
        val ok = runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
        if (ok) return
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Teams.init(ctx)
        Notifier.ensure(ctx)
        val p = Prefs(ctx)
        val lead = intent.getBooleanExtra("lead", false)

        // 1.0.12o：天守阁的闹钟
        val tshSlot = intent.getIntExtra("tsh", -1)
        if (tshSlot >= 0) {
            Tenshu.load(ctx)
            if (!p.tenshuMonitoring) return
            if (!Tenshu.isNotifyOn(p, tshSlot)) return
            // 槽已经不在跑（收到 / 空闲 / 校准过了）→ 不响
            if (Tenshu.statusOf(tshSlot) != Tenshu.ST_RUN) return
            val due = intent.getLongExtra("tshDue", 0L)
            val cur = Tenshu.dueAt[tshSlot]
            // 同一次派发（倒计时会有一两秒漂移）；换了新一趟的情况已被 FLAG_UPDATE_CURRENT 替换掉
            if (due > 0L && kotlin.math.abs(cur - due) > 5000L) return
            if (lead) Notifier.notifyTshSoon(ctx, tshSlot, p.tenshuLead, p.mode, p.tenshuTone, p.tenshuCustomUri)
            else {
                Tenshu.markDone(tshSlot)
                Notifier.notifyTshDue(ctx, tshSlot, p.mode, p.tenshuTone, p.tenshuCustomUri)
            }
            return
        }

        val no = intent.getIntExtra("team", -1)
        val t = Teams.list.firstOrNull { it.no == no } ?: return

        if (lead) Notifier.notifySoon(ctx, t, p.leadMinutes, p.mode, p.tone)
        else Notifier.notifyDue(ctx, t, p.mode, p.tone)
    }
}
