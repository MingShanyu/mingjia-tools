package com.xiaozhou.yuanzheng

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 常驻监控（用户选的 A 方案）。每秒看一次，到点发通知。
 * 代价是状态栏必须挂一条，这是 Android 8 以后前台服务的规矩。
 */
class MonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val fired = HashSet<String>()
    private lateinit var prefs: Prefs

    /**
     * 常驻条的上一次内容。文本没变就不重新 startForeground ——
     * v0.3 每秒刷一次，四分钟就把 MIUI 的 post_frequency 顶到两千多条、98% 标成 muted。
     * 现在文本只到「分钟」，一分钟最多变一次。
     */
    private var lastText: String? = null
    private var lastAlert = false

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Notifier.ensure(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastText = null
        lastAlert = false
        startForeground(Notifier.ID_ONGOING, Notifier.buildOngoing(this, "正在读表…"))
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        val lead = prefs.leadMinutes

        // 只留当前这批远征的标记。不带 dueAt 的旧 key 全清掉 —— 否则跑久了
        // fired 会一直堆，且清不干净旧编号的残留（这正是上面那个 bug 的来源）。
        val alive = Teams.list.filter { it.arranged }
            .flatMap { listOf("due-${it.no}-${it.dueAt}", "soon-${it.no}-${it.dueAt}") }
            .toSet()
        fired.retainAll(alive)

        // 到点 30 分钟内算「待收」，优先让常驻条显示它 —— 常驻条不会被折叠
        val pending = Teams.list
            .filter { it.arranged && it.dueAt <= now && now - it.dueAt < 30 * 60_000L }
            .minByOrNull { it.dueAt }

        // 常驻那条：有待收的显示待收，否则显示最近一队
        val next = Teams.list.filter { it.arranged && it.dueAt > now }.minByOrNull { it.dueAt }
        val text: String
        val alert: Boolean
        if (pending != null) {
            text = "${teamName(pending.no)} · ${pending.place}"
            alert = true
        } else if (next == null) {
            text = "没有在途的远征"
            alert = false
        } else {
            text = "${teamName(next.no)} · ${next.place} · ${etaOf(next.dueAt)} 收"
            alert = false
        }
        if (text != lastText || alert != lastAlert) {
            startForeground(Notifier.ID_ONGOING, Notifier.buildOngoing(this, text, alert))
            lastText = text
            lastAlert = alert
        }

        Teams.list.filter { it.arranged }.forEach { t ->
            val remain = t.dueAt - now
            // ⚠️ 2026-12-13 23:10 修的根因：原来 key 只带队伍编号（"due-1" / "soon-1"）。
            //    同一队第二次派远征时，fired 里那条记录还在 → add() 返回 false →
            //    **整趟远征一次都不提醒**。日志实证：
            //      23:02:08  soon t1 first=false remain=264652
            //    remain 还有 4 分 24 秒、明明在提醒窗口里，却被判定「已发过」。
            //    所以 key 必须带上这一趟的到点时刻：dueAt 变了就是新的一趟。
            val keyDue = "due-${t.no}-${t.dueAt}"
            val keySoon = "soon-${t.no}-${t.dueAt}"

            // 只要过期就响，会变成：手机放一夜、早上点开监控，五个队全过期 → 连响五次（12-10 实测）。
            // 只响「刚错过」的那 20 分钟。更久的用户早就自己收了，再响只是噪音。
            val lateBy = now - t.dueAt
            if (remain <= 0 && lateBy <= 20 * 60_000L && fired.add(keyDue)) {
                Notifier.cancel(this, 300 + t.no)   // 撤掉「还有 N 分钟」，别堆在通知栏里
                Notifier.notifyDue(this, t, prefs.mode, prefs.tone)
            }
            if (lead > 0 && remain in 1..(lead * 60_000L)) {
                val first = fired.add(keySoon)
                YzLog.d("YZ", "soon t${t.no} first=$first remain=$remain")
                if (first) {
                    try {
                        Notifier.notifySoon(this, t, lead, prefs.mode, prefs.tone)
                        YzLog.d("YZ", "notifySoon ok t${t.no} id=${300 + t.no}")
                    } catch (e: Throwable) {
                        android.util.Log.e("YZ", "notifySoon FAIL t${t.no}", e)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        stopForeground(true)   // 不撤的话 MIUI 会把那条「监控中」留在通知栏里，点开还是死的
        super.onDestroy()
    }

    companion object {
        fun start(ctx: Context) {
            val i = Intent(ctx, MonitorService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        }
    }
}
