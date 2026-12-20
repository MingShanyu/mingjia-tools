package com.xiaozhou.yuanzheng

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 借一间「空屋子」去要录屏授权。
 *
 * 为什么要有它：悬浮窗是 Service，Service 弹不出系统的录屏授权框；
 * 只有 Activity 能。所以点悬浮窗的「读取状况」→ 起这个页 → 系统框弹出 →
 * 玩家点「共享屏幕」→ 起 CaptureService → 这一页立刻消失。
 *
 * ⚠️ 2026-12-13 晚：
 *    Android 14（API 34）起，系统那个框**多了「共享一个应用 / 共享整个屏幕」这个选择**，
 *    而且默认选中的往往就是工具自己。真按默认点下去，MediaProjection 只镜像
 *    「鸣家工具屋」这一个 App —— 切回游戏，截到的还是工具自己，识别永远报「尺寸不对」。
 *    所以先给他一张说明页，让他改成「共享整个屏幕」再点。
 *    这一页是给新玩家保命的，不是装饰。
 *
 *    定位别看错：这不是「MuMu 的问题」，也不是「安卓 15 的问题」。
 *    玩家里那台跑 Android 17 的荣耀、以及之后任何系统，只要 ≥14 都会弹同一个框
 *    （官方文档：app screen sharing 是 API 34 引入的，用 MediaProjection 就自动带上）。
 *    所以文案里不写版本号、不写「中间那个」——按文字定位，一套通吃。
 */
class AuthActivity : ComponentActivity() {

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            CaptureService.start(this, r.resultCode, r.data!!)
            RecogState.line = "正在读取…"
            RecogState.detail = "看到状况那一页就停下，点悬浮窗自己能停"
        } else {
            RecogState.line = "没给授权，这次不读"
            RecogState.detail = ""
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }   // 转屏重建，别重复弹
        setContentView(
            hintView(),
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun go() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        runCatching { launcher.launch(mpm.createScreenCaptureIntent()) }
            .onFailure { finish() }
    }

    private fun hintView(): View {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // ⚠️ 2026-12-14 10:50 —— 小屏横屏下这一页装不下，玩家被卡死在说明页。
        //    症状（MIX 2s 实机）：横过来只有 393dp 高，而这一页排下来 450dp 以上，
        //    底部「知道了，去授权」被挤出屏幕；页面原本不能滚动，玩家无处可点，
        //    于是永远进不了系统录屏授权框。平板能过是因为它高 —— 所以这个坑一直没露头。
        //
        //    改法：文字区包进 ScrollView（装不下能滚），按钮单独钉在底部（永远看得见）。
        //    两件事要分开做：文字该滚就滚，按钮绝不能跟着滚出去。
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F6F5F1"))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(12))
        }

        box.addView(TextView(this).apply {
            text = "下一步，请选「共享整个屏幕」"
            textSize = 21f
            setTextColor(Color.parseColor("#1B1B1B"))
            setTypeface(typeface, Typeface.BOLD)
        })

        box.addView(TextView(this).apply {
            text = "系统马上会弹一个框，问你要共享什么。\n" +
                "框里默认写的是「共享一个应用」——别用这个。\n" +
                "选它只录工具自己，一切回游戏就什么都看不到。"
            textSize = 14f
            setTextColor(Color.parseColor("#5A5A5A"))
            setLineSpacing(dp(6).toFloat(), 1f)
            setPadding(0, dp(14), 0, 0)
        })

        box.addView(TextView(this).apply {
            // ⚠️ 2026-12-13 晚 21:50：原来写「点中间那个下拉框」—— 按**位置**写，
            //    在 MuMu 上准，换台机器就不准。荣耀 / 小米 / 华为那个框的布局、
            //    按钮位置、甚至措辞都不一样（玩家那台 Android 17 的荣耀也弹同一个框，
            //    但「中间」在哪跟这里不是一回事）。
            //    改成按**文字**定位：哪个牌子、哪个版本，那行字都写着「共享一个应用」。
            text = "① 找到写着「共享一个应用」的那一行，点它\n" +
                "② 在展开的列表里选「共享整个屏幕」\n" +
                "③ 再点「共享屏幕」那个按钮"
            textSize = 16f
            setTextColor(Color.parseColor("#1B1B1B"))
            setLineSpacing(dp(8).toFloat(), 1f)
            setPadding(0, dp(22), 0, 0)
        })

        // 老手机上根本没有「共享一个应用」这一行（那是 Android 14 才加的）。
        // 不写这句，Android 13 及以下的玩家会照着一路找到瞎。
        box.addView(TextView(this).apply {
            text = "看不到「共享一个应用」这一行？\n" +
                "说明你的是安卓 13 或更低，那个框里没有可选的东西，直接点「开始」就好。"
            textSize = 13f
            setTextColor(Color.parseColor("#7A6A4F"))
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(18), 0, 0)
        })

        box.addView(TextView(this).apply {
            text = "选对了，工具才看得见游戏画面。\n只共享工具自己的话，读出来永远是「画面尺寸不对」。"
            textSize = 13f
            setTextColor(Color.parseColor("#8A8A8A"))
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(18), 0, 0)
        })

        scroll.addView(
            box,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(scroll)

        // 按钮条：钉在底部，不跟着文字滚。屏幕再矮也点得到。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F6F5F1"))
            setPadding(dp(24), dp(8), dp(24), dp(20))
        }

        bar.addView(TextView(this).apply {
            text = "知道了，去授权"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#2F6BFF"))
            setPadding(0, dp(15), 0, dp(15))
            setOnClickListener { go() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        root.addView(bar)

        return root
    }
}
