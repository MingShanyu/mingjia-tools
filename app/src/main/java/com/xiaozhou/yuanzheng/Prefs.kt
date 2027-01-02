package com.xiaozhou.yuanzheng

import android.content.Context

/**
 * 用户设置。存在 SharedPreferences，改完立刻生效。
 *
 * v0.9（12-08 他要的）：「到点怎么叫你」从三选一拆成两个独立开关 ——
 *   响铃 [开/关]、震动 [开/关]，各自管自己，能凑出四格。
 *   旧版只存了一个 sound(int)：0 静音 / 1 只震 / 2 响+震。
 *   这里保留旧值做一次性迁移 —— 不然装上新版会悄悄变回默认值。
 */
class Prefs(ctx: Context) {

    private val sp = ctx.applicationContext.getSharedPreferences("yz", Context.MODE_PRIVATE)

    /** 提醒方式：true = 常驻监控（前台服务）；false = 系统闹钟（通知栏干净） */
    var useService: Boolean
        get() = sp.getBoolean("use_service", true)
        set(v) = sp.edit().putBoolean("use_service", v).apply()

    /** 提前提醒分钟数，0 = 不提醒 */
    var leadMinutes: Int
        get() = sp.getInt("lead", 5)
        set(v) = sp.edit().putInt("lead", v).apply()

    // ── 响铃方式：两个开关各管一件 ──

    private val migrated: Unit by lazy {
        if (!sp.contains("sound_on") && sp.contains("sound")) {
            val old = sp.getInt("sound", 2)
            sp.edit()
                .putBoolean("sound_on", old == 2)
                .putBoolean("vibrate_on", old != 0)
                .apply()
        }
    }

    /** 响铃 */
    var soundOn: Boolean
        get() { migrated; return sp.getBoolean("sound_on", true) }
        set(v) = sp.edit().putBoolean("sound_on", v).apply()

    /** 震动 */
    var vibrateOn: Boolean
        get() { migrated; return sp.getBoolean("vibrate_on", true) }
        set(v) = sp.edit().putBoolean("vibrate_on", v).apply()

    /** 两个开关拼出的四格，给通知层用：bit0 = 响，bit1 = 震 */
    val mode: Int
        get() = (if (soundOn) 1 else 0) or (if (vibrateOn) 2 else 0)

    /** 提示音：beep（三连嘀嘀嘀，默认） / chirp / soft / melody / trill / custom（自己选的） */
    var tone: String
        get() = sp.getString("tone", "beep") ?: "beep"
        set(v) = sp.edit().putString("tone", v).apply()

    // ── 自定义铃声（v0.9.6）──
    // 选中的音频会被复制进手机音乐库（Music/鸣家工具屋），这里只存那个地址和显示名。
    // 地址是 content:// 的，system_server 播渠道声音时读得动；App 私有文件的 file:// 读不动。

    /** 音乐库里那条铃声的地址，空 = 还没选过 */
    var customUri: String
        get() = sp.getString("custom_uri", "") ?: ""
        set(v) = sp.edit().putString("custom_uri", v).apply()

    /** 选的时候叫什么，显示在设置页上 */
    var customName: String
        get() = sp.getString("custom_name", "") ?: ""
        set(v) = sp.edit().putString("custom_name", v).apply()

    /** 攻略字号档位：0 小 / 1 标准 / 2 大 / 3 更大 / 4 最大（12-17 小昼要的 − Aa ＋） */
    var guideFontStep: Int
        get() = sp.getInt("guide_font_step", 1).coerceIn(0, 4)
        set(v) = sp.edit().putInt("guide_font_step", v.coerceIn(0, 4)).apply()

    // ── 2027-01-01：日历页配色（春/夏/秋/冬 四套基础配色；没存过 = 按当前月份自动定）──
    var calendarSeason: String
        get() = sp.getString("calendar_season", "") ?: ""
        set(v) = sp.edit().putString("calendar_season", v).apply()

    // ── 2027-01-01：贴在日期上的贴纸（"2027-1-1=3;2027-1-5=7"，键是 年-月(0起)-日，值是圆章序号）──
    // 2027-01-02 起不再写这个键：只当旧数据迁移的来路读一次，新的都进下面的 calendarDays
    var calendarStickers: String
        get() = sp.getString("calendar_stickers", "") ?: ""
        set(v) = sp.edit().putString("calendar_stickers", v).apply()

    // ── 2027-01-02：「这一天」的字、那天的贴纸和每枚自己的字（JSON 串）──
    // {"2027-2-20":{"note":"下午去看了奶奶…","st":[{"k":2,"t":"晒太阳"},{"k":0,"t":"三月初三"}]}}
    // 键仍是 年-月(0起)-日；st 有序、可多枚、t 是这枚自己写的字（可空）
    var calendarDays: String
        get() = sp.getString("calendar_days", "") ?: ""
        set(v) = sp.edit().putString("calendar_days", v).apply()

    // ── 2027-01-02：预置课表灌过没有（0/缺省 = 还没灌；1 = 灌过 2027 年 1 月课表）──
    // 只灌一次：之后用户改写 / 撕下都保留，再开不补回来
    var calendarSeed: Int
        get() = sp.getInt("calendar_seed", 0)
        set(v) = sp.edit().putInt("calendar_seed", v).apply()

    /** 监控是否开着（重启 App 时用来恢复界面状态） */
    var monitoring: Boolean
        get() = sp.getBoolean("monitoring", false)
        set(v) = sp.edit().putBoolean("monitoring", v).apply()

    // ── 1.0.12h：天守阁（日课监管）──
    // 名字可以改；副官里的设置入口、页面标题都跟着这个名字走。默认「天守阁」。
    var tenshuName: String
        get() = sp.getString("tenshu_name", "")?.trim()?.ifBlank { "天守阁" } ?: "天守阁"
        set(v) = sp.edit().putString("tenshu_name", v.trim().ifBlank { "天守阁" }).apply()

    /** 内番到点提醒（关 = 页面照样显示倒计时，只是不响不弹） */
    var tenshuNotifyNaiban: Boolean
        get() = sp.getBoolean("tenshu_notify_naiban", true)
        set(v) = sp.edit().putBoolean("tenshu_notify_naiban", v).apply()

    /** 锻刀到点提醒 */
    var tenshuNotifyTanji: Boolean
        get() = sp.getBoolean("tenshu_notify_tanji", true)
        set(v) = sp.edit().putBoolean("tenshu_notify_tanji", v).apply()

    /** 修复到点提醒 */
    var tenshuNotifyShuufu: Boolean
        get() = sp.getBoolean("tenshu_notify_shuufu", true)
        set(v) = sp.edit().putBoolean("tenshu_notify_shuufu", v).apply()

    /** 天守阁自己的提前提醒分钟数（0 = 不提前，到点才响） */
    var tenshuLead: Int
        get() = sp.getInt("tenshu_lead", 0)
        set(v) = sp.edit().putInt("tenshu_lead", v.coerceAtLeast(0)).apply()

    // ── 1.0.12o：天守阁自己的提示音（只有音色＋自定义铃声是天守阁独立的一份；
    //    提醒方式、响铃/震动、提前多久跟远征共用）──
    var tenshuTone: String
        get() = sp.getString("tenshu_tone", "beep") ?: "beep"
        set(v) = sp.edit().putString("tenshu_tone", v).apply()

    /** 天守阁自定义铃声的地址（音乐库里那一条；不动远征那份） */
    var tenshuCustomUri: String
        get() = sp.getString("tenshu_custom_uri", "") ?: ""
        set(v) = sp.edit().putString("tenshu_custom_uri", v).apply()

    var tenshuCustomName: String
        get() = sp.getString("tenshu_custom_name", "") ?: ""
        set(v) = sp.edit().putString("tenshu_custom_name", v).apply()

    // ── 1.0.12i：副官改名 ＋ 天守阁自己的「开始监管」开关 ──

    /** 副官页的名字（副官也能改名；默认「副官」，最多 8 字，留空回落「副官」） */
    var adjutantName: String
        get() = sp.getString("adjutant_name", "")?.trim()?.ifBlank { "副官" } ?: "副官"
        set(v) = sp.edit().putString("adjutant_name", v.trim().ifBlank { "副官" }).apply()

    /** 天守阁的「开始监管」开关（跟远征的「开始监控」各管各的；默认关） */
    var tenshuMonitoring: Boolean
        get() = sp.getBoolean("tenshu_monitoring", false)
        set(v) = sp.edit().putBoolean("tenshu_monitoring", v).apply()

    companion object {
        val LEAD_OPTIONS = listOf(0, 3, 5, 10, 15, 30)

        /**
         * 音色表。第一项是 v0.5 那个三连「嘀嘀嘀」，也是默认值 ——
         * 后面四个是我合成的鸟鸣，2026-12-08 你说都不好听，留着不删、只把默认换回来。
         * 全都是打包在 App 里的 wav，不碰系统铃声
         * （这台 MIUI 的系统闹钟铃声文件本身是坏的，见 Notifier 顶上那段注释）。
         */
        val TONES = listOf(
            Tone("beep", "三连嘀嘀嘀", R.raw.yz_alert),
            Tone("chirp", "三声啾", R.raw.yz_tone_chirp),
            Tone("soft", "柔和咕咕", R.raw.yz_tone_soft),
            Tone("melody", "啾哩啾", R.raw.yz_tone_melody),
            Tone("trill", "颤音", R.raw.yz_tone_trill),
        )

        fun toneByKey(key: String): Tone = TONES.firstOrNull { it.key == key } ?: TONES[0]
    }
}

/** 一个提示音：key 会进通知渠道 ID —— 渠道声音创建后改不了，只能换 ID */
data class Tone(val key: String, val label: String, val res: Int)
