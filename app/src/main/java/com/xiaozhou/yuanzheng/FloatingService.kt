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
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 悬浮窗：屏幕上的一颗「读取状况」按钮。
 *
 * 设计原则（12-12 小昼定的）：
 *  - **权限全在玩家手上** —— 这颗按钮自己不读屏；按它才去要录屏授权，读到就停。
 *  - 点 × 立刻消失，监控照跑（数字已经在手里了，不需要它活着）。
 *  - 不做圆球，做成「读取状况」按键的样式 —— 跟设置页那个入口长得一样，
 *    玩家一看就知道是同一个东西。
 *  - 可拖动：横屏游戏里它得能挪开，不然会挡住按钮。
 *
 * 1.0.12p（12-23 小昼定的形状）：
 *  - 头部一行 = 「▼」｜「读取状况」｜「×」；点「▼」在下方展开功能面板（现在是「去游戏」，
 *    以后加功能就往面板里加）。收起时变回「▼」→ 展开后是「▲」。
 *  - 点「读取状况」在响铃时仍是停铃（[onReadTapped] 第一句判断）。
 *  - 缩回小圆点改成「空闲 5 秒」：在读不计；读完 / 点开圆点 / 收起面板起算 5 秒；
 *    面板开着不计；浮窗刚出来还没动过时不计（等人按）。
 */
class FloatingService : Service() {

    private var wm: WindowManager? = null
    /** 最外层竖排容器 = 头部一行 [bar] + 下方功能面板 [panel] */
    private var root: LinearLayout? = null
    /** 头部一行：▼ / 读取状况 / ×（mini 时只露小圆点） */
    private var bar: LinearLayout? = null
    /** 头部最左的展开/收起箭头 ▼（展开后 ▲） */
    private var expandView: TextView? = null
    /** 下方功能面板（竖排条目，默认 GONE） */
    private var panel: LinearLayout? = null
    private var label: TextView? = null
    private var closeView: TextView? = null
    private var miniView: TextView? = null
    private var mini = false
    /** 1.0.14c：读取中缩成小点（26dp·呼吸）—— 不消失、不挡字；点它展开，展开后再点读取处才停 */
    private var readDot = false
    private var dotPulse: android.animation.ObjectAnimator? = null
    /** 1.0.14c：这一轮开始读取的时刻（uptimeMillis）；0 = 没在读 */
    private var readStartedAt = 0L
    private var wasRunning = false
    /** 空闲起算时刻（uptimeMillis）；0 = 不计时（在读 / 面板开着 / 还没动过 / 已缩小） */
    private var idleSince = 0L
    /** 1.0.12r：天守阁「这一轮没读全」开始的时刻（uptimeMillis）；0 = 没卡住
     *  卡住后最多再抓 TS_STUCK_MS 毫秒就收工（一格老是「要核对」不许无限烧电） */
    private var tsStuckSince = 0L
    /** 1.0.12v：天守阁卡住超时收工后，浮窗挂一句「哪格没读到 · 可再点一次」；缩回 / 下次读取清掉 */
    private var timeoutNote: String? = null
    /** 1.0.12v：读全停机后，浮窗先挂一句「已读全」再缩回小圆点（之前 stop 后立刻被刷回「读取状况」，话只闪了不到半秒） */
    private var doneNote: String? = null
    private val ui = Handler(Looper.getMainLooper())
    /** 1.0.12l：悬浮窗上的驻地名字跟着「改名」走（不再写死「天守阁」） */
    private val prefs by lazy { Prefs(this) }

    /** 每 500ms 把按钮文字跟真实状态对齐 —— 不许出现「说在读、其实没读」 */
    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val reading = RecogState.running
            val justStarted = reading && !wasRunning
            val yzDone = RecogState.allDone && RecogState.committed
            // 1.0.12r：天守阁看「本轮」有没有读全（盘上旧结论不算）——
            // 否则上一轮读全过，这一轮一格读成「要核对」也会被当成读全，第一帧就收工、不再重试
            val tsDone = !Tenshu.monitoring || Tenshu.roundAll()
            // 1.0.12v：新一轮开始 → 清掉上一轮留下的读全/没读到提示
            // 1.0.14c：开始读 → 记下起读时刻，并缩成能看见的小点（不挡字也不消失）
            if (justStarted) {
                doneNote = null
                timeoutNote = null
                tsStuckSince = 0L
                readStartedAt = now
                if (!readDot) setReadDot(true)
            }
            // 1.0.12v：读全那一刻 CaptureService 当场自己收工（12s 的加速，不走下面 ticker 分支）→
            // 从「在读」变「没读」且是它自己读全收的，就在浮窗挂「已读全」；缩成圆点也弹开停 5 秒
            if (!reading && wasRunning && RecogState.autoDone) {
                doneNote = "已读全"
                if (mini) setMini(false)
            }
            label?.text = when {
                // 1.0.11a：铃声响着 → 悬浮窗也能一键掐掉（人在游戏里，通知栏不一定顺手）
                Sounder.playing -> "铃声在响 · 点此停止"
                // 1.0.12k：两样都读全才「已读全」；远征全了、天守阁还没全 → 单独说还差几格
                reading && yzDone && tsDone -> "已读全 · 点此停止"
                reading && yzDone && !tsDone ->
                    "${prefs.tenshuName}还没读全 ${Tenshu.roundCount()}/${Tenshu.VALID_COUNT} · 点此停止"
                reading && RecogState.doneCount > 0 && !RecogState.allDone ->
                    "还没读全 ${RecogState.doneCount}/5 · 点此停止"
                reading -> "读取中…点此停止"
                doneNote != null -> doneNote!!
                timeoutNote != null -> timeoutNote!!
                else -> "读取状况"
            }
            miniView?.text = if (Sounder.playing) "铃" else "读"
            // 1.0.11a：读全了自动停 —— 停下后「已读全」挂约 5 秒，缩成小圆点
            // 1.0.12k：开了天守阁监管时，要远征 + 天守阁都读全才自动停
            if (reading && yzDone && tsDone) {
                doneNote = "已读全"
                // 1.0.12v：读的时候浮窗已经缩成小圆点（授权点了 5 秒以上）→ 读全这刻弹开，
                // 让「已读全」停 5 秒再缩回，不再直接没声没息变回小圆点
                if (mini) setMini(false)
                CaptureService.stop(this@FloatingService)
            }
            // 1.0.12r：天守阁这轮有格读不出（要核对）→ 多抓一会儿重试，最多 TS_STUCK_MS 就收工
            if (reading && yzDone && !tsDone) {
                val t = SystemClock.uptimeMillis()
                if (tsStuckSince == 0L) tsStuckSince = t
                else if (t - tsStuckSince >= TS_STUCK_MS) {
                    tsStuckSince = 0L
                    // 1.0.12v：收工这一刻把「哪格没读到」留在浮窗上，让人知道要再点一次（不再默默变回「读取状况」）
                    val miss = Tenshu.roundMissingNames()
                    timeoutNote = if (miss.isEmpty()) "有格没读到 · 可再点一次"
                    else "${miss.joinToString("、")}没读到 · 可再点一次"
                    // 1.0.12v：缩成小圆点也弹开给你看这一句（不弹＝看不到）
                    if (mini) setMini(false)
                    CaptureService.stop(this@FloatingService)
                }
            } else {
                tsStuckSince = 0L
            }
            // 1.0.14c：整轮总超时兜底（30 秒）—— 一直读不全就收工，弹回来说明，别无限烧电
            if (reading && readStartedAt != 0L && now - readStartedAt >= READ_TOTAL_MS) {
                readStartedAt = 0L
                tsStuckSince = 0L
                timeoutNote = "没读完 · 可再点一次"
                if (mini) setMini(false)
                CaptureService.stop(this@FloatingService)
            }
            // 1.0.12p：空闲 5 秒才缩（原来只在「读完」那一下排一次计时，点开圆点后不再缩）
            val panelOpen = panel?.visibility == View.VISIBLE
            if (reading) {
                wasRunning = true
                idleSince = 0L
            } else {
                readStartedAt = 0L
                if (wasRunning) {
                    wasRunning = false
                    idleSince = now
                    // 1.0.14c：读取停了（读全 / 超时 / 手停）→ 把点展开，显示结果
                    if (readDot) setMini(false)
                }
                if (idleSince != 0L && !mini && !panelOpen &&
                    SystemClock.uptimeMillis() - idleSince >= IDLE_MINI_MS
                ) {
                    setMini(true)
                }
            }
            ui.postDelayed(this, 500)
        }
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
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        bar = row

        // ⚠️ 头部这一行的子 View 一律不自己接点击 —— 点击和拖动由下面的 row 统一判断，
        //    否则子 View 先把 DOWN 吃掉，拖动永远收不到（12-12 实测：按着拖不动）。
        //    1.0.12p：改按各按钮自己的范围判（× 照旧按右边界、▼ 按自身范围、其余是读取）。

        // 1.0.12p：展开/收起下方功能面板（▼ ↔ ▲）
        val expand = TextView(this).apply {
            text = "▼"
            setTextColor(Color.parseColor("#CCFFFFFF"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(8), dp(9), dp(8))
        }
        expandView = expand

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

        row.addView(miniDot)
        row.addView(expand)
        row.addView(title)
        row.addView(close)

        // 1.0.12p：下方功能面板。现在只有「去游戏」，以后加功能往这里加条目。
        val panelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#E6202124"))
                setStroke(dp(1), Color.parseColor("#59FFFFFF"))
            }
            setPadding(dp(6), dp(4), dp(6), dp(4))
            visibility = View.GONE
        }
        panel = panelBox
        panelBox.addView(
            TextView(this).apply {
                text = "去游戏"
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(dp(10), dp(9), dp(10), dp(9))
                setOnClickListener { goGame() }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(row)
        col.addView(
            panelBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        )
        root = col

        val lp = WindowManager.LayoutParams(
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

        runCatching { wm?.addView(col, lp) }.onFailure { stopSelf() }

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
                            // 1.0.12q 修复拖动崩溃：updateViewLayout 的 view 必须是「窗口根」= root（那一列），
                            // 不能传 onTouch 的 v（头部那一行，是列的孩子）——传了会把窗口牌贴到孩子身上，
                            // 下一帧重排就 ClassCastException。12p 加外壳时漏改了这一处。
                            runCatching { wm?.updateViewLayout(root ?: v, p) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragging && System.currentTimeMillis() - downAt < 700) {
                            when {
                                mini -> setMini(false)
                                // × 区：照旧，右边界往外一整段都算
                                e.x >= (closeView?.left ?: Int.MAX_VALUE) -> closeTapped()
                                // 1.0.12p：▼ 只在它自己的范围里；其余（读取状况文字等）照旧读取
                                inExpand(e.x, e.y) -> togglePanel()
                                else -> onReadTapped()
                            }
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    /** 1.0.12p：点是否落在 ▼ 上（bar 内坐标） */
    private fun inExpand(x: Float, y: Float): Boolean {
        val v = expandView ?: return false
        return x >= v.left && x <= v.right && y >= v.top && y <= v.bottom
    }

    /** 1.0.12p：展开 / 收起下方功能面板（开着不计 5 秒缩；收起后重新计） */
    private fun togglePanel() {
        val p = panel ?: return
        val ex = expandView ?: return
        val open = p.visibility != View.VISIBLE
        p.visibility = if (open) View.VISIBLE else View.GONE
        ex.text = if (open) "▲" else "▼"
        idleSince = if (open) 0L else SystemClock.uptimeMillis()
        root?.requestLayout()
        YzLog.d("YZ", "浮窗面板 ${if (open) "展开" else "收起"}")
    }

    private fun closePanel() {
        val p = panel ?: return
        if (p.visibility != View.VISIBLE) return
        p.visibility = View.GONE
        expandView?.text = "▼"
        idleSince = SystemClock.uptimeMillis()
        root?.requestLayout()
    }

    /** 1.0.12p：去游戏（跟点通知跳转同一套：游戏还在就带回原界面，不清栈） */
    private fun goGame() {
        val ok = GameJump.open(this)
        if (!ok) Toast.makeText(this, "没找到刀剑乱舞", Toast.LENGTH_SHORT).show()
        closePanel()
    }

    /** 1.0.11a：展开 ↔ 缩小（小圆点） */
    private fun setMini(on: Boolean) {
        val r = bar ?: return
        val t = label ?: return
        val c = closeView ?: return
        val m = miniView ?: return
        val ex = expandView ?: return
        val p = panel ?: return
        if (mini == on) return
        mini = on
        stopDotPulse(m)
        readDot = false
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        if (on) {
            timeoutNote = null
            doneNote = null
            p.visibility = View.GONE
            ex.text = "▼"
            ex.visibility = View.GONE
            t.visibility = View.GONE
            c.visibility = View.GONE
            m.visibility = View.VISIBLE
            m.text = "读"
            m.textSize = 14f
            m.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            r.setPadding(0, 0, 0, 0)
            r.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6202124"))
                setStroke(dp(1), Color.parseColor("#59FFFFFF"))
            }
            idleSince = 0L
        } else {
            ex.visibility = View.VISIBLE
            t.visibility = View.VISIBLE
            c.visibility = View.VISIBLE
            m.visibility = View.GONE
            m.text = "读"
            m.textSize = 14f
            m.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            p.visibility = View.GONE
            r.setPadding(dp(4), dp(6), dp(4), dp(6))
            r.background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#E6202124"))
                setStroke(dp(1), Color.parseColor("#59FFFFFF"))
            }
            // 1.0.12p：点开圆点展开后重新起算 5 秒（放下不管就再缩回去）
            idleSince = SystemClock.uptimeMillis()
        }
        r.requestLayout()
        YzLog.d("YZ", "浮窗 ${if (on) "缩小" else "展开"}")
    }

    /** 1.0.14c：读取中缩成小点 —— 26dp、呼吸圈；点它展开（读取继续），再点读取处才停 */
    private fun setReadDot(on: Boolean) {
        val r = bar ?: return
        val m = miniView ?: return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        if (readDot == on) return
        if (!on) {
            stopDotPulse(m)
            readDot = false
            if (mini) { // 还是点态 → 退回空闲圆点样式
                m.text = "读"
                m.textSize = 14f
                m.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                r.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#E6202124"))
                    setStroke(dp(1), Color.parseColor("#59FFFFFF"))
                }
                r.requestLayout()
            }
            return
        }
        if (!mini) setMini(true)
        readDot = true
        m.text = "读"
        m.textSize = 10f
        m.layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        r.setPadding(0, 0, 0, 0)
        r.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#F2202124"))
            setStroke(dp(2), Color.parseColor("#FFFFFFFF"))
        }
        idleSince = 0L
        m.alpha = 1f
        dotPulse = android.animation.ObjectAnimator.ofFloat(m, View.ALPHA, 1f, 0.35f).apply {
            duration = 650L
            repeatCount = android.animation.ObjectAnimator.INFINITE
            repeatMode = android.animation.ObjectAnimator.REVERSE
            start()
        }
        r.requestLayout()
        YzLog.d("YZ", "浮窗 读取点")
    }

    private fun stopDotPulse(m: TextView) {
        dotPulse?.cancel()
        dotPulse = null
        m.alpha = 1f
    }

    /** 点「读取状况」：不在读就去要授权；在读就停 —— 什么时候读，永远由玩家决定 */
    private fun onReadTapped() {
        // 1.0.11a：响铃中，先掐铃声（这一下不触发读取）
        if (Sounder.playing) {
            Sounder.stop(this)
            return
        }
        closePanel()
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
        dotPulse?.cancel()
        dotPulse = null
        runCatching { root?.let { wm?.removeView(it) } }
        root = null
        bar = null
        panel = null
        expandView = null
        mini = false
        readDot = false
        wasRunning = false
        readStartedAt = 0L
        tsStuckSince = 0L
        super.onDestroy()
    }

    companion object {
        private const val ID = 8802
        private const val CH = "yz_float"
        private const val ACTION_HIDE = "com.xiaozhou.yuanzheng.HIDE_FLOAT"
        /** 1.0.12p：空闲多久缩成小圆点（跟 12o 的读完 5 秒一致） */
        private const val IDLE_MINI_MS = 5000L
        /** 1.0.12r：天守阁有格「要核对」时，最多再抓这么久（约 11 帧）就收工 */
        private const val TS_STUCK_MS = 8000L
        /** 1.0.14c：整轮读取总超时（30 秒）—— 一直读不完就自动停，别无限烧电 */
        private const val READ_TOTAL_MS = 30000L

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

/** 1.0.12v（UI）：主页 / 天守阁页 / 设置页共用的「读取状况」入口动作 ——
 *  在读 → 停；有悬浮窗权限 → 把「读取状况」那颗按钮放出来；没权限 → 带去系统页开。 */
fun readStatusEntryClick(ctx: Context) {
    if (RecogState.running) CaptureService.stop(ctx)
    else if (FloatingService.canOverlay(ctx)) FloatingService.show(ctx)
    else FloatingService.requestOverlay(ctx)
}
