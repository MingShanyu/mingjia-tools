package com.xiaozhou.yuanzheng

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 悬浮窗：屏幕上的一颗「读取状况」按钮。
 *
 * 设计原则（12-12 小昼定的）：
 *  - **权限全在玩家手上** —— 这颗按钮自己不读屏；按它才去要录屏授权，读到就停。
 *  - 点 × 立刻消失，监控照跑（数字已经在手里了，不需要它活着）。
 *  - 不做圆球，做成「读取状况」按键的样式 —— 跟设置页那个入口长得一样，
 *    玩家一看就知道是同一个东西。
 *  - 可拖动：横屏游戏里它得能挪开，不然会挡住按钮。
 */
class FloatingService : Service() {

    private var wm: WindowManager? = null
    private var root: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var closeView: TextView? = null
    private var miniView: TextView? = null
    private var mini = false
    private var wasRunning = false
    private var miniTask: Runnable? = null
    private val ui = Handler(Looper.getMainLooper())

    /** 每 500ms 把按钮文字跟真实状态对齐 —— 不许出现「说在读、其实没读」 */
    private val ticker = object : Runnable {
        override fun run() {
            val reading = RecogState.running
            label?.text = when {
                // 1.0.11a：铃声响着 → 悬浮窗也能一键掐掉（人在游戏里，通知栏不一定顺手）
                Sounder.playing -> "铃声在响 · 点此停止"
                reading && RecogState.allDone && RecogState.committed -> "已读全 · 点此停止"
                reading && RecogState.doneCount > 0 && !RecogState.allDone ->
                    "还没读全 ${RecogState.doneCount}/5 · 点此停止"
                reading -> "读取中…点此停止"
                else -> "读取状况"
            }
            miniView?.text = if (Sounder.playing) "铃" else "读"
            // 1.0.11a：读全了自动停 —— 停下后「读取状况」再挂约 5 秒，缩成小圆点
            if (reading && RecogState.allDone && RecogState.committed) {
                CaptureService.stop(this@FloatingService)
            }
            if (reading) {
                wasRunning = true
                cancelMini()
            } else if (wasRunning) {
                wasRunning = false
                scheduleMini()
            }
            ui.postDelayed(this, 500)
        }
    }

    /** 读完后约 5 秒缩成小圆点（这 5 秒里玩家又点了读取 → reading=true 会取消） */
    private fun scheduleMini() {
        cancelMini()
        val r = Runnable { if (!RecogState.running && !mini) setMini(true) }
        miniTask = r
        ui.postDelayed(r, 5000)
    }

    private fun cancelMini() {
        miniTask?.let { ui.removeCallbacks(it) }
        miniTask = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(ID, notification())
        showBall()
        ui.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    // ── 悬浮窗本体 ────────────────────────────────────────

    private fun showBall() {
        if (root != null) return
        if (!canOverlay(this)) { stopSelf(); return }

        wm = getSystemService(WindowManager::class.java) ?: run { stopSelf(); return }

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        // 按键样式：圆角深色底 + 白字，跟「读取状况」那个入口一个气质
        val bg = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor("#E6202124"))
            setStroke(dp(1), Color.parseColor("#59FFFFFF"))
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(16), dp(10), dp(6), dp(10))
        }

        // 子 View 一律不自己接点击 —— 点击和拖动由下面的 row 统一判断，
        // 否则子 View 先把 DOWN 吃掉，拖动永远收不到（12-12 实测：按着拖不动）。
        val title = TextView(this).apply {
            text = "读取状况"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 0, dp(10), 0)
        }
        label = title

        val close = TextView(this).apply {
            text = "×"
            setTextColor(Color.parseColor("#B3FFFFFF"))
            textSize = 18f
            setPadding(dp(8), 0, dp(8), 0)
        }
        closeView = close

        // 1.0.11a：缩小后的小圆点。点一下变回原大小（不触发读取）。
        val miniDot = TextView(this).apply {
            text = "读"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            visibility = View.GONE
        }
        miniView = miniDot

        row.addView(miniDot)
        row.addView(title)
        row.addView(close)
        root = row

        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            // ⚠️ FLAG_NOT_TOUCH_MODAL 不能少：少了它，这颗按钮会把**整块屏幕**的点击都吃掉，
            //    点在它以外的地方（App 里的「设置」、游戏里的按钮）全都没反应。
            //    12-12 实测：点「设置」三次不进页面，一查就是它。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            // 默认贴在右上角（12-12 小昼定的：横屏游戏里左边全是队伍时间，右边是按钮区）
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(88)
        }

        runCatching { wm?.addView(row, lp) }.onFailure { stopSelf() }

        // 点击与拖动用同一个手势判断：没移动才算点击，移动了就是拖。
        // 贴在右上角（gravity=END）时，x 是「离右边多远」—— 往右拖 x 要减。
        row.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var dragging = false
            private var downAt = 0L

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val p = lp ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startX = p.x; startY = p.y
                        dragging = false
                        downAt = System.currentTimeMillis()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - downX).toInt()
                        val dy = (e.rawY - downY).toInt()
                        if (!dragging && dx * dx + dy * dy > dp(10) * dp(10)) dragging = true
                        if (dragging) {
                            p.x = (startX - dx).coerceAtLeast(0)
                            p.y = (startY + dy).coerceAtLeast(0)
                            runCatching { wm?.updateViewLayout(v, p) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragging && System.currentTimeMillis() - downAt < 700) {
                            if (mini) setMini(false)
                            else if (e.x >= (closeView?.left ?: Int.MAX_VALUE)) closeTapped()
                            else onReadTapped()
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    /** 1.0.11a：展开 ↔ 缩小（小圆点） */
    private fun setMini(on: Boolean) {
        val r = root ?: return
        val t = label ?: return
        val c = closeView ?: return
        val m = miniView ?: return
        if (mini == on) return
        mini = on
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        if (on) {
            t.visibility = View.GONE
            c.visibility = View.GONE
            m.visibility = View.VISIBLE
            r.setPadding(0, 0, 0, 0)
            r.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6202124"))
                setStroke(dp(1), Color.parseColor("#59FFFFFF"))
            }
        } else {
            t.visibility = View.VISIBLE
            c.visibility = View.VISIBLE
            m.visibility = View.GONE
            r.setPadding(dp(16), dp(10), dp(6), dp(10))
            r.background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#E6202124"))
                setStroke(dp(1), Color.parseColor("#59FFFFFF"))
            }
        }
        r.requestLayout()
        YzLog.d("YZ", "浮窗 ${if (on) "缩小" else "展开"}")
    }

    /** 点「读取状况」：不在读就去要授权；在读就停 —— 什么时候读，永远由玩家决定 */
    private fun onReadTapped() {
        // 1.0.11a：响铃中，先掐铃声（这一下不触发读取）
        if (Sounder.playing) {
            Sounder.stop(this)
            return
        }
        if (RecogState.running) stopReading() else askAuth()
    }

    /** × ：正在读就连读取一起停；读完了再点 × 才只收按钮，监控照跑 */
    private fun closeTapped() {
        if (RecogState.running) stopReading()
        stopSelf()
    }

    private fun stopReading() {
        CaptureService.stop(this)
        // 只把「此刻」标成已停止，上一次的结果（页面分、那张截图）留着 ——
        // 12-12 他说的：「不能只有已停止，没有数字展示」。
        RecogState.line = "已停止"
    }

    private fun askAuth() {
        // 悬浮窗是 Service，弹不出系统授权框，得借一个透明 Activity 去要。
        // 那个 Activity 在独立 task 里，所以底下还是游戏画面，不会把 App 拉到前面。
        runCatching {
            startActivity(
                Intent(this, AuthActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        }
    }

    // ── 通知（前台服务必须有，也正好是回 App 的入口）────────────────

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "悬浮按钮", NotificationManager.IMPORTANCE_MIN)
        )
    }

    private fun notification() =
        androidx.core.app.NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("鸣家工具屋 · 悬浮按钮在屏幕上")
            .setContentText("点「读取状况」才读画面；点 × 它就消失，监控照常")
            .setOngoing(true)
            .setContentIntent(
                android.app.PendingIntent.getActivity(
                    this, 1,
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        miniTask = null
        runCatching { root?.let { wm?.removeView(it) } }
        root = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 8802
        private const val CH = "yz_float"
        private const val ACTION_HIDE = "com.xiaozhou.yuanzheng.HIDE_FLOAT"

        /** 悬浮窗权限授一次长期有效（重启手机也在），只有卸载/手动关才没 */
        fun canOverlay(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        /** 没权限 → 跳系统那个页面让他自己开。App 不代开，也不假装开好了。 */
        fun requestOverlay(ctx: Context) {
            runCatching {
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + ctx.packageName)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun show(ctx: Context) {
            if (!canOverlay(ctx)) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx, Intent(ctx, FloatingService::class.java)
                )
            }
        }

        fun hide(ctx: Context) {
            runCatching {
                ctx.startService(
                    Intent(ctx, FloatingService::class.java).setAction(ACTION_HIDE)
                )
            }
        }

        @Volatile
        var alive = false
    }
}
