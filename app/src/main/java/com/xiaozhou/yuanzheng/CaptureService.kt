package com.xiaozhou.yuanzheng

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

/** 识别结果的最新一帧，界面直接读它（不做回调链路，越简单越不容易断） */
object RecogState {
    @Volatile var running = false
    @Volatile var line = "还没开始"
    @Volatile var detail = ""
    @Volatile var frames = 0
    @Volatile var lastMs = 0L

    /** 最后一次在「游戏画面」上认出的结果 —— 切回 App 后当前帧是 App 自己，
     *  会被判 unknown，所以要把游戏里那一帧单独留住，否则你什么都看不到 */
    @Volatile var gameLine = ""
    @Volatile var gameDetail = ""
    @Volatile var gameAt = 0L

    /** 最近一次从「状况」面板读到的五条队（01 是待机，否则带时间） */
    @Volatile var panelLine = ""
    @Volatile var panelAt = 0L
    @Volatile var panelWrote = false

    /** 最近一张「读到状况那一刻」的截图，路径 + 时间。
     *  用途只有一个：让玩家自己在设置页看见「它只读了这一块」——
     *  自己不解释，给证据（12-12 小昼定的）。 */
    @Volatile var shotPath = ""
    @Volatile var shotAt = 0L

    /** 2026-12-30：没认出来那一帧的实截画面与原因，给检查页显示。
     *  不开 VERBOSE、不向玩家要日志，一张检查页截图就能看见它到底截到了什么。 */
    @Volatile var failPath = ""
    @Volatile var failAt = 0L
    @Volatile var failReason = ""

    /** 1.0.8b：本轮「有结论」的队数（待机，或时间＋地名都认出）＋ 本轮是否读全过（读全过灯就不熄） */
    @Volatile var doneCount = 0
    @Volatile var allDone = false
    /** 1.0.8e：「五队都有结论」且本轮真的写盘成功过 —— 亮「已读全」必须等它，灯亮＝数据已经在库里 */
    @Volatile var committed = false

    /** 1.0.12v：本轮是「读全」后由服务自己收工（不是玩家点停）—— 浮窗据此挂「已读全」再缩回 */
    @Volatile var autoDone = false

    /** 1.0.12k：天守阁右栏最近一帧读数（「内番 22:46:10 | 锻一 00:11:43 | …」；锚点不对写「锚点没对上」） */
    @Volatile var tenshuLine = ""
}

/**
 * 取帧服务：MediaProjection（系统录屏授权）→ ImageReader → 每 500ms 一帧 → Recognizer。
 *
 * 这是 Android 10 上唯一能读游戏画面的路：
 * 游戏是 cocos 自绘，无障碍读不到任何文字；takeScreenshot 要 Android 11。
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var recognizer: Recognizer? = null
    private var panel: PanelReader? = null
    /** 1.0.12k：天守阁右栏读图（跟远征左栏分开，各自独立） */
    private var tenshu: TenshuReader? = null

    // 待指定样本的「内容指纹」。面板每帧都会读，认不出的行每帧都带着同一张图，
    // 不比对就每帧往闪存写 15KB —— 加这一层，内容没变就一个字节都不写。
    private val pendingHash = HashMap<Int, Int>()
    private var lastFrameAt = 0L
    private var lastFailAt = 0L
    private var screenW = 0
    private var screenH = 0

    /** 这块 MediaProjection 是否已经用掉了「建一路画面」的那一次机会。
     *  ⚠️ Android 14 / API 34 起，一块投影只允许 createVirtualDisplay **一次**，
     *     第二次直接失败（SecurityException 或 null）。转屏之后再也建不起来 ——
     *     这就是 12-13 在 Android 15 上转屏崩掉/黑屏的根。
     *  ⇒ 34+ 上转屏不再重建，直接收工，让他再点一次「读取状况」（= 新授权 = 新投影）。 */
    private var displayBuilt = false

    /** 已经主动收工。收工之后姗姗来迟的帧一律丢掉，
     *  否则它会把「转过屏了」那句话又盖回成「状况面板」。 */
    @Volatile private var closed = false

    /** 1.0.12s：这一帧已经读全、正在收工 —— onFrame 立刻不再接帧，
     *  不等 ticker 那 500ms（半秒里下一帧起来，读歪就把 panelLine 盖成「1队 读不全」） */
    @Volatile private var finishing = false

    /** 1.0.14d：当前投影的回调引用 —— 重入停旧投影时必须先 unregisterCallback，
     *  否则 old.stop() 会回调旧 onStop → stopSelf()，把新起的这一次服务一起带走。 */
    private var projCallback: MediaProjection.Callback? = null

    /** 1.0.14e：兜底停。浮窗那边的 30 秒总超时照旧先喊；这一道多等 5 秒（35 秒），
     *  只在浮窗自己没了的时候才轮得到它收工 —— 别让录屏服务一个人跑到天荒地老。
     *  挂主线程 Handler：不跟读画面那条线程抢，帧卡住时它照样能跑。 */
    private val watchdog = Handler(Looper.getMainLooper())
    private val watchStop = Runnable {
        if (!RecogState.running) return@Runnable
        closed = true
        RecogState.running = false
        Tenshu.reading = false
        RecogState.autoDone = false
        RecogState.line = "读取超时 · 已停止"
        RecogState.detail = "超过半分钟还没读全，已经停了。可再点一次「读取状况」"
        YzLog.d("YZ", "watchdog: 35 秒未读完，服务自停")
        stopSelf()
    }

    /** 1.0.12t：本轮读到过结论的队（同轮多帧互补用）。
     *  原来 doneCount 拿 Teams.concluded（盘上旧结论）凑满 → 这帧读不出也被当读全、立即收工不重读
     *  （12-24 14:07 2160×1080 夜色实测：1/4 队没读出，doneCount 仍 = 5、只抓 1 帧就停）。
     *  改成只看「本轮读到过」：onStartCommand 清零，每帧 nowDone 置位。 */
    private val roundSeen = BooleanArray(6)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (code == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        // 1.0.14d：上一次还没收工又来了一次 start（反复点读取 / 授权重入）→
        //   先把旧投影彻底停掉。不这样的话旧录屏会话会一直活着，系统那条投屏提示也一直撤不掉。
        stopOldProjection()

        createChannel()
        // 1.0.12r：进程重启后把天守阁开关/读数从盘上补回来 —— 原来只在主界面同步一次，
        // 进程被拉起（崩溃 / 被杀 / 被划掉）而没开过主界面时，内存里 monitoring 是 false，
        // 天守阁会静默不读、连一行日志都不打。
        Tenshu.monitoring = Prefs(this).tenshuMonitoring
        Tenshu.load(this)
        Tenshu.beginRound()
        // Android 14 要求先 startForeground，再 getMediaProjection
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                ID, notification("正在识别画面…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(ID, notification("正在识别画面…"))
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)

        val wm = getSystemService(WindowManager::class.java)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        // ⚠️ 2026-12-13 晚（MuMu / Android 15 实测）：刀剑乱舞固定横屏，
        //    而工具自己是竖屏。如果按「当前方向」建通道（900×1600），
        //    切进游戏后就是「竖屏通道里塞横屏画面」，识别永远报 size 不符。
        //    所以一律按「宽 = 长边、高 = 短边」建，切进游戏画面自然正。
        screenW = maxOf(dm.widthPixels, dm.heightPixels)
        screenH = minOf(dm.widthPixels, dm.heightPixels)

        thread = HandlerThread("yz-cap").also { it.start() }
        handler = Handler(thread!!.looper)
        recognizer = Recognizer(this)
        panel = Panels.of(this)
        tenshu = TenshuReader(this)
        // 新一轮读取：让第一张「真读到」的帧能立刻覆盖上一轮留下的旧证据图
        RecogState.shotAt = 0L
        RecogState.doneCount = 0
        RecogState.allDone = false
        RecogState.committed = false
        RecogState.autoDone = false
        closed = false
        displayBuilt = false
        finishing = false
        roundSeen.fill(false)
        // 1.0.14h：新一轮开始，上一轮没确认完的 pending 一律作废（时间基准对不上）
        Teams.beginRound()

        // ⚠️ 2026-12-13 晚：Android 15（API 35，MuMu 上实测）要求
        //    **先 registerCallback 再 createVirtualDisplay**，顺序反了会直接抛
        //    IllegalStateException: Must register a callback before starting capture。
        //    平板（鸿蒙 / API 33 以下）不校验这条，所以在平板上一直没暴露。
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                RecogState.running = false
                Tenshu.reading = false
                // 我们自己收工时也会走到这儿（onDestroy 里 stop 投影）——
                // 别把「转过屏了，再点一次」盖成「授权已断开」
                if (!closed) RecogState.line = "授权已断开（系统收回了录屏）"
                stopSelf()
            }
        }
        projCallback = cb
        projection?.registerCallback(cb, handler)

        buildDisplay()
        // 第一次就没建起来：话已经写在 RecogState 里了，别再往下把它盖成「等待画面…」
        if (closed) return START_NOT_STICKY

        // 游戏是横屏、App 是竖屏：切前台会转屏，VirtualDisplay 必须跟着重建，
        // 否则帧被拉伸，识别直接判 size 不符（这是最容易踩的一脚）。
        // ⚠️ 但 Android 14（API 34）起这条路走不通了：一块投影只许建一次，
        //    转屏再建必失败。所以 34+ 上转屏 = 收工（见 buildDisplay）。
        val dm2 = getSystemService(DisplayManager::class.java)
        dm2.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                handler?.post { if (RecogState.running) buildDisplay() }
            }
        }, handler)

        RecogState.running = true
        Tenshu.reading = Tenshu.monitoring
        RecogState.line = "等待画面…"
        RecogState.detail = "屏幕 ${screenW}×${screenH}"
        // 1.0.14e：兜底计时 —— 重入时重排（旧的先撤），只留一个
        watchdog.removeCallbacks(watchStop)
        watchdog.postDelayed(watchStop, WATCHDOG_MS)
        return START_NOT_STICKY
    }

    /** 按当前屏幕尺寸建取帧链路。旋转时会再进来一次 —— 34+ 上这一次就是「收工」。 */
    private fun buildDisplay() {
        val wm = getSystemService(WindowManager::class.java)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val nw = maxOf(dm.widthPixels, dm.heightPixels)
        val nh = minOf(dm.widthPixels, dm.heightPixels)

        // 尺寸没变就别重建：创建 VirtualDisplay 本身会触发 onDisplayChanged，
        // 不挡的话会自己触发自己，一秒重建几十次（09:17 实测踩到）
        if (reader != null && nw == screenW && nh == screenH) return

        // Android 14+：这一块投影的「建一次」已经用掉了，转屏之后再建必失败。
        // 与其让他看着画面冻住、还以为在跑，不如明说：这次结束了，再点一次。
        if (Build.VERSION.SDK_INT >= 34 && displayBuilt) {
            stopWith(
                "转过屏了，这次读完了",
                "安卓 14 起，一次录屏授权只够建一路画面，转过屏就取不到了。点一下「读取状况」重新来一次就行。"
            )
            return
        }

        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { vd?.release() }
        runCatching { reader?.close() }
        vd = null
        reader = null
        screenW = nw
        screenH = nh

        val r = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ ir -> onFrame(ir) }, handler)

        // reader 必须先挂上再建虚拟屏：建的动作本身会触发 onDisplayChanged，
        // 而「尺寸没变就不重建」那条挡板正是靠 reader != null 生效的。
        // 反过来写（建完再赋值）在 34 以下会真的建出第二路画面。
        reader = r

        // 建不起来别再让它把异常抛穿（原来这里裸调用，转屏时直接把进程带走）
        val d = try {
            projection?.createVirtualDisplay(
                "yz-cap", screenW, screenH, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, handler
            )
        } catch (t: Throwable) {
            android.util.Log.e("YZ", "createVirtualDisplay fail ${screenW}x${screenH}", t)
            null
        }

        if (d == null) {
            reader = null
            runCatching { r.close() }
            stopWith(
                "这次没建起画面通道",
                "点一下「读取状况」再来一次；还不行就先在游戏里点开「状况」页再点它。"
            )
            return
        }

        vd = d
        displayBuilt = true
        YzLog.d("YZ", "display built ${screenW}x${screenH}")
    }

    /** 1.0.14d：重入时先停旧投影。
     *  顺序：先 unregisterCallback（否则 old.stop() 会回调旧 onStop → stopSelf()，把新的一次也带走）→
     *        放掉旧 reader / VirtualDisplay → old.stop() → 旧 HandlerThread 收掉 → 字段归零。 */
    private fun stopOldProjection() {
        val old = projection ?: return
        val cb = projCallback
        projCallback = null
        runCatching { if (cb != null) old.unregisterCallback(cb) }
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { vd?.release() }
        runCatching { reader?.close() }
        runCatching { old.stop() }
        runCatching { thread?.quitSafely() }
        reader = null
        vd = null
        projection = null
        thread = null
        handler = null
        displayBuilt = false
        YzLog.d("YZ", "重入：旧投影已停")
    }

    /** 主动收工：把话说清楚再停，别让他对着一个冻住的画面猜。 */
    private fun stopWith(line: String, detail: String) {
        closed = true
        RecogState.running = false
        Tenshu.reading = false
        RecogState.line = line
        RecogState.detail = detail
        stopSelf()
    }

    private fun onFrame(r: ImageReader) {
        if (closed || finishing) return
        val image = r.acquireLatestImage() ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < 700) return       // 倒计时一秒才变一次，700ms 足够
            lastFrameAt = now

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenW

            val bmpW = screenW + rowPadding / pixelStride
            val bmp = Bitmap.createBitmap(bmpW, screenH, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buffer)
            val cropped = if (bmpW != screenW)
                Bitmap.createBitmap(bmp, 0, 0, screenW, screenH) else bmp

            try {
                // 面板优先：左侧五条红标签一出现，就直接读五队时间。
                // 这是「只看这一张图」那条路 —— 不用翻 5 个区域、4 张卡。
                val rows = panel?.read(cropped)
                RecogState.failReason = panel?.lastFailReason.orEmpty()
                if (rows == null) {
                    // 诊断（12-13 晚加）：面板读不出来时，先看这一帧到底是什么。
                    // 红像素 = 游戏左侧那五条红标签；均亮 = 是不是黑屏。
                    run {
                        val w = cropped.width
                        val h = cropped.height
                        val px = IntArray(w * h)
                        cropped.getPixels(px, 0, w, 0, 0, w, h)
                        var red = 0
                        var sum = 0L
                        var n = 0
                        var i = 0
                        while (i < px.size) {
                            val c = px[i]
                            val r = (c shr 16) and 0xFF
                            val g2 = (c shr 8) and 0xFF
                            val b = c and 0xFF
                            if (r > 110 && r - g2 > 55 && r - b > 55) red++
                            sum += (r + g2 + b) / 3
                            n++
                            i += 7
                        }
                        YzLog.d("YZ", "NULL帧 ${w}x$h 红像素≈${red * 7} 均亮${sum / n}")
                    }
                }
                if (rows != null) {
                    // 名字没认出来的行：把那一行的图留在本地。
                    // 详情页让用户点一次「这队去哪」，点完它就变成模板 ——
                    // 字库自己长，不用他刻意凑五队、也不用截图发我。
                    for (r in rows) {
                        val p = r.namePatch
                        if (p != null) {
                            val h = p.contentHashCode()
                            if (pendingHash[r.no] != h) {
                                if (panel?.savePending(r.no, p) == true) pendingHash[r.no] = h
                            }
                        } else if (r.code != null && pendingHash.remove(r.no) != null) {
                            panel?.clearPending(r.no)
                        }
                    }
                    val wrote = Teams.applyPanel(rows, now)
                    // 真机验证用：只在真正写盘的那一刻打一行「五队最后变成了什么」。
                    // 界面是给人看的，这行是给数据对账用的 —— 剩几分钟、去哪、什么编号，一眼对得上就是对的。
                    if (wrote) YzLog.d("YZ", "APPLY " + Teams.list.joinToString(" | ") {
                        if (it.dueAt <= 0) "T${it.no}=未派出"
                        else "T${it.no}=${it.place}[${it.code}] 剩${((it.dueAt - now) / 60000L).coerceAtLeast(0L)}m"
                    })
                    RecogState.panelLine = rows.joinToString("  ") {
                        if (it.running) "%d队 %s %s".format(
                            it.no,
                            it.code?.let { c -> yzSerial(c) } ?: (it.area?.let { a -> "${a}的记忆?" } ?: "··"),
                            it.clock ?: "读不全"
                        )
                        else "%d队 待机".format(it.no)
                    }
                    RecogState.panelAt = now
                    // 1.0.8b：读全 = 五队每队都有结论（待机，或 时间＋地名都认出来）
                    // 1.0.12a 多帧互补（小昼定）：这一帧有结论的队，或之前读出过（本轮）的队，都算。
                    // 第一轮读到 4/5、第二轮把剩下那队读出来（同时有别的队这帧没读出）—— 靠上一帧的记录补上 → 5/5。
                    // 1.0.12t：只认「本轮读到过」（roundSeen），不再拿 Teams.concluded 的盘上旧结论凑满 ——
                    //   否则这一帧读不出的队也被旧值算成有结论 → doneCount=5 → 立即收工、不重读
                    //   （12-24 14:07 2160×1080 夜色实测：1 队整行读不出、4 队末位读不出，仍当读全、只抓 1 帧）。
                    RecogState.doneCount = (1..5).count { no ->
                        val r = rows.firstOrNull { it.no == no }
                        val nowDone = r != null && (
                            (r.running && r.clock != null && r.code != null) || (!r.running && r.idle)
                            )
                        if (nowDone) roundSeen[no] = true
                        roundSeen[no]
                    }
                    if (RecogState.doneCount >= 5) RecogState.allDone = true
                    // 1.0.8e：写盘成功的那一帧，五队也都有结论了 → 才允许亮「已读全」
                    // 1.0.8g：盘上本来就是对的（没写盘，也没有等第二帧的 pending）也算确认 ——
                    //        重新点「读取状况」时数据已在盘上，wrote 永远 false，灯会卡在「读取中…」
                    if (RecogState.doneCount >= 5 && !Teams.hasPending) RecogState.committed = true
                    // 1.0.14h（12-27 清空 → 重读实测）：上面那行去掉 `wrote ||` —— 一帧里
                    //   2 队 00:00:00 当场写盘（wrote=true）就收工，4、5 队挂在 pendingDue 的
                    //   两帧确认根本没机会跑，盘里一直是 -2。现在：五队有结论 且 没有待确认
                    //   的队，才亮「已读全」；有 pending 就继续读下一帧把它们确认掉。
                    RecogState.panelWrote = wrote
                    // 认出来了就把上一帧的失败画面收起，检查页只摆当前有效的证据
                    RecogState.failReason = ""
                    RecogState.failPath = ""
                    RecogState.line = "状况面板"
                    RecogState.detail = RecogState.panelLine
                    RecogState.gameLine = "状况面板"
                    RecogState.gameDetail = RecogState.panelLine
                    RecogState.gameAt = now

                    // 留一张「刚读到的那一帧」。5 秒最多存一张，别拿闪存当垃圾桶。
                    // 这张图是给玩家看的证据：他自己一看就知道我们只读了状况这一块。
                    if (now - RecogState.shotAt > 5000) {
                        runCatching {
                            val f = shotFile()
                            java.io.FileOutputStream(f).use {
                                cropped.compress(Bitmap.CompressFormat.JPEG, 85, it)
                            }
                            RecogState.shotPath = f.absolutePath
                            RecogState.shotAt = now
                        }
                    }
                    YzLog.d(
                        "YZ", "panel " + rows.joinToString("/") {
                            "${it.no}:${it.code ?: it.area ?: (if (it.running) "?" else "-")}:" +
                                "${it.clock ?: if (it.running) "?" else "-"}"
                        } + " wrote=$wrote"
                    )
                    // 1.0.12k：同一帧、同一块 cropped 顺手读右栏（天守阁）。开了「开始监管」才读；
                    //   左栏认到了（rows != null）才走这里，右栏认不出来只记日志、不写任何数。
                    if (Tenshu.monitoring) {
                        val tr = tenshu?.read(cropped)
                        if (tr != null) {
                            Tenshu.applyFrame(tr, now)
                            val tl = tr.joinToString(" | ") { c ->
                                val nm = when (c.slot) {
                                    Tenshu.NAIBAN -> "内番"
                                    1 -> "锻一"
                                    2 -> "锻二"
                                    3 -> "锻三"
                                    Tenshu.SHUUFU_FIRST -> "修一"
                                    Tenshu.SHUUFU_FIRST + 1 -> "修二"
                                    else -> "?${c.slot}"
                                }
                                val v = when (c.state) {
                                    Tenshu.ST_RUN -> c.text
                                    Tenshu.ST_IDLE -> c.text
                                    Tenshu.ST_DONE -> "完成"
                                    Tenshu.ST_CHECK -> "要核对"
                                    else -> "—"
                                }
                                "$nm $v"
                            }
                            RecogState.tenshuLine = tl
                            YzLog.d("YZ", "TSH $tl")
                        } else {
                            RecogState.tenshuLine = "锚点没对上"
                            YzLog.d("YZ", "TSH null")
                        }
                    }
                } else {
                    val res = recognizer?.recognize(cropped)
                    if (res != null) {
                        RecogState.frames++
                        RecogState.lastMs = res.ms
                        RecogState.line = when (res.page) {
                            "size_${Recognizer.W}x${Recognizer.H}" -> "画面尺寸不对：$screenW×$screenH"
                            else -> res.page
                        }
                        // ⚠️ 1.0.8f（2026-12-17）：这里原来报的是 bmp.width（未裁掉 rowStride 对齐的
                        //    整块缓冲宽）。平板 2000×1200 实测 bmp=2304×1200 → 界面写「截到的是 2304×1200」，
                        //    存盘的 last_fail.jpg 也是带右边 304px 空白的 2304×1200（就是那张「2304×1200 黑帧」）。
                        //    真尺寸只认 cropped（=屏幕尺寸）。
                        // ⚠️ 2026-12-30（小昼点头）：原来对 size_ 一律套「不是横屏游戏画面」，
                        //    明明是横屏、只是找不到五条红带也说成竖屏，骗人。改成分情况实报：
                        //    竖屏 → PanelReader 报竖屏；红带没找到 → 报没找到五条红带；
                        //    尺寸不符 → 补上实际尺寸与内置 2160×1080 不符；并指向下面的实截帧。
                        RecogState.detail = if (res.page.startsWith("size_")) {
                            val why = RecogState.failReason.ifBlank {
                                "画面尺寸 ${cropped.width}×${cropped.height} 与内置 2160×1080 不符"
                            }
                            val sizeNote = if (why.contains("内置 2160×1080")) ""
                            else "；这一帧 ${cropped.width}×${cropped.height} 与内置 2160×1080 不符"
                            "$why$sizeNote —— 下方「这一帧它截到了什么」就是它实际看到的画面"
                        } else describe(res)

                        // 只留「游戏里的页」，unknown / 尺寸不符 不算
                        val okPage = !res.page.startsWith("unknown") && !res.page.startsWith("size_")
                        if (okPage) {
                            RecogState.gameLine = res.page
                            RecogState.gameDetail = describe(res)
                            RecogState.gameAt = now
                        }

                        // ⚠️ 2026-12-15 修：这张「读到的那一帧」只留给真认到的画面。
                        //    之前这里连 size_ / unknown 也存 —— 授权刚点完、AuthActivity 还
                        //    没关的那 0.4 秒被抓成 last_shot.jpg；5 秒节流又让后面真正的游戏帧
                        //    来不及盖掉它，设置页就摆着一张「共享整个屏幕」引导页，看着像假读数。
                        //    没认出来的帧改存 last_fail.jpg；2026-12-30 起也进检查页，
                        //    让玩家一张截图就让我们看见它到底截到了什么（不开 VERBOSE、不要日志）。
                        if (okPage && now - RecogState.shotAt > 3000) {
                            runCatching {
                                val f = shotFile()
                                java.io.FileOutputStream(f).use {
                                    cropped.compress(Bitmap.CompressFormat.JPEG, 80, it)
                                }
                                RecogState.shotPath = f.absolutePath
                                RecogState.shotAt = now
                            }
                        } else if (!okPage && now - lastFailAt > 3000) {
                            lastFailAt = now
                            runCatching {
                                val f = java.io.File(shotFile().parentFile, "last_fail.jpg")
                                java.io.FileOutputStream(f).use {
                                    cropped.compress(Bitmap.CompressFormat.JPEG, 80, it)
                                }
                                RecogState.failPath = f.absolutePath
                                RecogState.failAt = now
                            }
                        }

                        YzLog.d(
                            "YZ", "recog ${screenW}x${screenH} page=${res.page} " +
                                "score=${"%.2f".format(res.score)} ${res.ms}ms | ${RecogState.detail}"
                        )
                    }
                }
            } finally {
                cropped.recycle()
                if (cropped !== bmp) bmp.recycle()
            }
            // 1.0.12s：这一帧刚写完就读全了 → 当场收工，不再等 ticker 的 500ms（判据跟 ticker 的自动停一样）
            if (RecogState.allDone && RecogState.committed &&
                (!Tenshu.monitoring || Tenshu.roundAll())) {
                // 1.0.12v：标一下「这轮是读全自己收工的」，浮窗据此挂「已读全」
                RecogState.autoDone = true
                finishing = true
                stopSelf()
            }
        } catch (t: Throwable) {
            android.util.Log.e("YZ", "frame fail", t)
        } finally {
            image.close()
        }
    }

    private fun describe(res: Recognizer.Result): String {
        val sb = StringBuilder()
        if (res.region != null) sb.append(res.region).append("  ")
        if (res.cards.isNotEmpty()) {
            res.cards.forEach { c ->
                sb.append("卡${c.no}:")
                sb.append(if (c.marching) "征" else "空")
                sb.append(c.text ?: "--:--:--").append("  ")
            }
        } else {
            sb.append("页面分 ${"%.2f".format(res.score)}")
        }
        return sb.toString().trim()
    }


    /**
     * 证据图存哪。
     *
     * ⚠️ 2026-12-13 晚：原来存 filesDir（App 私有），release 包 `run-as` 进不去，
     *    adb 也拉不出来 —— 想拿真机那一帧量一量「MediaProjection 的画面到底糊在哪」
     *    只能干看日志。改存外部私有目录（/sdcard/Android/data/包名/files/），
     *    adb shell 读得到，玩家侧仍然不可见。
     */
    private fun shotFile(): java.io.File {
        val d = getExternalFilesDir(null) ?: filesDir
        return java.io.File(d, "last_shot.jpg")
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "画面识别", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(text: String) =
        androidx.core.app.NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("鸣家工具屋 · 读取中")
            .setContentText(text)
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        closed = true
        // 1.0.14e：服务没了就把兜底计时撤掉，别让它对着下一轮误响
        watchdog.removeCallbacks(watchStop)
        RecogState.running = false
        Tenshu.reading = false
        // 1.0.12r：reader / vd 必须回到 yz-cap 线程排队关 ——
        // 主线程直接关会和 onFrame 里正在跑的 copyPixelsFromBuffer 撞车（12-24 09:58 的 SIGSEGV）。
        val h = handler
        val t = thread
        val release = Runnable {
            runCatching { reader?.setOnImageAvailableListener(null, null) }
            runCatching { vd?.release() }
            runCatching { reader?.close() }
            runCatching { projection?.stop() }
            t?.quitSafely()
        }
        if (h != null && t != null && t.isAlive) {
            if (!h.post(release)) release.run()
        } else {
            release.run()
        }
        super.onDestroy()
    }

    companion object {
        private const val ID = 8801
        private const val CH = "yz_capture"
        /** 1.0.14e：兜底停（比浮窗的 30 秒总超时晚 5 秒，浮窗活着时轮不到它） */
        private const val WATCHDOG_MS = 35000L

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java)
                .putExtra("code", code)
                .putExtra("data", data)
            androidx.core.content.ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CaptureService::class.java))
        }
    }
}
