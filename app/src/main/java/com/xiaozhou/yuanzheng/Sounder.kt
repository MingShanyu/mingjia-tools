package com.xiaozhou.yuanzheng

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper

/**
 * 到点那一声，App 自己播 —— 不交给系统通知渠道。
 *
 * 为什么（2026-12-13 晚 MuMu 实测）：
 *   渠道里 mSound=android.resource://.../2131296259、mImportance=4、
 *   闹钟音量 7/7、勿扰关闭、通知也照常弹出来了 —— 就是不响。
 *   同一台机器上游戏的声音完全正常，设备音量也没有一处是静音。
 *   也就是说：**不是没有音频输出，是「system_server 替 App 播通知音」这条路断了。**
 *   后来发了一条系统自己的通知（channel=shell_cmd，音源 Pixie Dust）也不响，
 *   基本坐实：这台模拟器里通知音整条链路是哑的。
 *
 *   振动这条路早就因为同样的理由拿回来了（见 Notifier.buzz —— 渠道设了振动、
 *   dumpsys 全对、就是不震）。声音现在也一样：自己播，响不响自己说了算，
 *   不靠系统赏脸。好处是手机、模拟器行为一致，玩家遇到「没声音」我也能
 *   一次定位到「是音频输出还是我播失败」。
 *
 * 代价（要认）：
 *   1. 不再受「通知渠道」设置页控制 —— 玩家在系统设置里关那个渠道的声音，
 *      关不掉这一声。所以他要是真想静音，得用工具里的「只震不响」。
 *   2. App 进程得活着才能播。我们是前台服务，写通知和播声音是同一刻，
 *      那一刻进程必然在，所以这条在实战里不成立。
 */
object Sounder {

    private val ui = Handler(Looper.getMainLooper())
    private var mp: MediaPlayer? = null
    private var afr: AudioFocusRequest? = null
    private var appCtx: Context? = null

    /** 正在响（给界面显示「停止铃声」用）。播完/停掉都会落回 false */
    @Volatile var playing: Boolean = false
        private set

    /**
     * 播到点提示音。
     *
     * @param reps 连续播几遍。到点提醒默认 3 遍 —— 通知音原本只响一下，
     *             隔着一层模拟器、戴着耳机、游戏还有 BGM，一下就过去了。
     *             提前 N 分钟的提醒只播 1 遍，不要吵。
     */
    fun play(ctx: Context, toneKey: String, reps: Int = 3, customUri: String? = null) {
        stop(ctx)
        appCtx = ctx.applicationContext
        val uri = if (customUri != null) Notifier.soundUriFor(ctx, toneKey, customUri)
        else Notifier.soundUri(ctx, toneKey)
        if (uri == null) {
            YzLog.w("YZ", "自己播：音源为空 tone=$toneKey")
            return
        }
        val attrs = AudioAttributes.Builder()
            // ⚠️ 2026-12-13 23:12 第三改：通知档 → **媒体档**。
            //
            //    时间线（都在 1.0.7j 上）：
            //      · 试听（工具在前台）：响 ✔
            //      · 试听后立刻切进游戏：还听得见 ✔
            //      · 自动提醒（游戏在前台、BGM 正在放）：听不见 ✘
            //
            //    焦点拿到了（MediaFocusControl: req=3 GRANTED），
            //    但焦点只是「请求」，游戏可以不理它。MuMu 这一层转发，
            //    通知那一路和游戏 BGM 是两股独立的流，我们抢不过。
            //
            //    媒体档不同：它和游戏 BGM **同一条流**，由系统混音器直接叠加，
            //    不需要谁让路。媒体音量在这台机器上是 100（满）。
            //    ⇒ 只要游戏有声音，这条流就是通的，我们必然也通。
            //
            //    代价：手机开静音模式时媒体流也不响（原来通知流一样不响，
            //    所以这里没有变差）。真要「静音也响」，得用闹钟档 ——
            //    但闹钟档在 MuMu 上实测不出声，不能选。
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        // ⚠️ 2026-12-13 22:32 第三修：抢音频焦点。
        //    换回通知档后试听响了，到点还是不响 —— 因为到点时游戏在前台放 BGM，
        //    我们没申请焦点，那三声被整个盖住（日志：8.0 秒播满、114214 帧全部送出）。
        //    系统替我们播的时候会顺手申请，改成自己播就把这一层丢了。
        //    抢不到也照播，总比一声不吭强。
        if (!takeFocus(ctx, attrs)) {
            YzLog.w("YZ", "自己播：没拿到音频焦点，照播但可能被别的应用盖住")
        }
        runCatching {
            val p = MediaPlayer()
            p.setAudioAttributes(attrs)
            p.setDataSource(ctx, uri)
            var left = reps.coerceAtLeast(1)
            p.setOnCompletionListener {
                left--
                log(ctx, "第${reps - left}遍播完 剩$left")
                if (left > 0) {
                    // 两遍之间留 400ms 空档：连着播会糊成一长声，
                    // 分开更像闹钟，也更容易从 BGM 里分辨出来。
                    ui.postDelayed({
                        if (mp === p) runCatching { p.seekTo(0); p.start() }
                            .onFailure { log(ctx, "第${reps - left + 1}遍起播失败 ${it.message}") }
                    }, 400L)
                } else {
                    // 回调里不能直接 release 自己，挪到下一轮消息队列
                    ui.post { stop(ctx) }
                }
            }
            p.setOnErrorListener { _, what, extra ->
                log(ctx, "自己播出错 what=$what extra=$extra uri=$uri")
                ui.post { stop(ctx) }
                true
            }
            p.prepare()
            val dur = runCatching { p.duration }.getOrDefault(-1)
            p.start()
            mp = p
            playing = true
            // 「播了多久」是这套诊断的关键：时长对得上说明播放器在走、问题在出声那一端；
            // 时长为 0 或秒退说明根本没播起来。下次别再靠猜。
            log(ctx, "自己播 reps=$reps 音源时长=${dur}ms uri=$uri")
        }.onFailure {
            log(ctx, "自己播失败 uri=$uri ${it.message}")
            stop(ctx)
        }
    }

    /**
     * 同时写 logcat 和文件。
     *
     * 为什么非落文件：今晚这个「到点不响」追了两轮，全卡在一件事上 ——
     * 识别日志每秒刷几十行，logcat 环形缓冲把到点那一刻的记录冲掉了，
     * 想知道「到底播没播」只能靠推。存成文件就再也不会被冲掉，
     * 下次你把手机连电脑（或者让玩家发我）一条 grep 就定位。
     */
    private fun log(ctx: Context, s: String) {
        YzLog.d("YZ", s)
        runCatching {
            val d = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val f = java.io.File(d, "sound.log")
            if (f.exists() && f.length() > 64 * 1024) f.delete()
            val t = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                .format(java.util.Date())
            f.appendText("$t $s\n")
        }
    }

    /**
     * 申请「短暂占用、允许对方压低」的焦点。
     *
     * 用 MAY_DUCK 不用 GAIN：GAIN 会把游戏**暂停**，玩家正看战斗动画时很恼人。
     * DUCK 只把对方音量压下来，播完自动恢复 —— 8 秒钟的事。
     */
    private fun takeFocus(ctx: Context, attrs: AudioAttributes): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)   // 被压低时自己继续播，不要停
            .setOnAudioFocusChangeListener { }
            .build()
        afr = r
        val ok = am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        YzLog.d("YZ", "申请音频焦点 ${if (ok) "拿到" else "被拒"}")
        return ok
    }

    private fun dropFocus() {
        val c = appCtx ?: return
        val r = afr ?: return
        afr = null
        runCatching {
            c.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(r)
            YzLog.d("YZ", "交还音频焦点")
        }
    }

    fun stop(ctx: Context? = null) {
        // 1.0.11a：stop 可能在还没拿到 mp 时被点（比如刚起播），playing 也一起落下
        playing = false
        // 把「两遍之间 400ms 的空档」也取消掉：不然 stop 之后那条 postDelayed 还会再响一下
        ui.removeCallbacksAndMessages(null)
        dropFocus()
        val p = mp ?: return
        mp = null
        runCatching { if (p.isPlaying) p.stop() }
        runCatching { p.release() }
        if (ctx != null) log(ctx, "停止播放")
    }
}
