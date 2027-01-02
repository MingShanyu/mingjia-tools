package com.xiaozhou.yuanzheng

import androidx.compose.ui.graphics.Color

/**
 * 2027-01-01：日历页的四套季节配色，色值逐项取自 12-28 的四季款原稿（G 春樱 / H 夏凉 / I 秋枫 / J 冬雪）。
 * 只给没赞助过的人用这四套；24 节气景趣配色是后面给赞助过的人开的另一套，不在这里。
 *
 * 字段与原稿 CSS 的对应：
 *   bg      整页底（原 --bg；v5 起整屏季节底，不再是白底＋卡片）
 *   cardLine 卡片描边        arrow 左右箭头       gold 小标 & 节气名
 *   ink     摘要文字         dim  年、星期、未选中胶囊文字
 *   cell / cellLine / cellInk  日期格（底 / 边 / 数字）
 *   blank / blankLine          空白天（.p）
 *   sun / sat                  周日 / 周六数字
 *   pillOn / onPill            季节胶囊选中（冬款是深蓝 #3C5A76，不是红色）
 *   sel / onSel                日期选中（冬款红 #B5342A）；accentBg 选中格底
 *   dot                        节气行中间的分隔点
 *   tray                       贴纸托盘底（--barbg）
 *   chipBg / chipLine          圆章白底 / 圆章描边（--chipbg / --chipline）
 *   stickerFg                  圆章里图案的颜色（--onaccent）
 *   stickerPal                 15 枚圆章轮转的 6 色（色取自四季款原色系）
 */
data class CalSeason(
    val key: String,
    val label: String,
    val kanji: String,
    val bg: Color,
    val cardLine: Color,
    val arrow: Color,
    val gold: Color,
    val ink: Color,
    val dim: Color,
    val cell: Color,
    val cellLine: Color,
    val cellInk: Color,
    val blank: Color,
    val blankLine: Color,
    val sun: Color,
    val sat: Color,
    val pillOn: Color,
    val onPill: Color,
    val sel: Color,
    val onSel: Color,
    val accentBg: Color,
    val dot: Color,
    val tray: Color,
    val chipBg: Color,
    val chipLine: Color,
    val stickerFg: Color,
    val stickerPal: List<Color>,
)

val CAL_SEASONS: List<CalSeason> = listOf(
    CalSeason(
        key = "spring", label = "春", kanji = "春",
        bg = Color(0xFFFDF8F3), cardLine = Color(0xFFECDFD2),
        arrow = Color(0xFFB5A39C), gold = Color(0xFFC29A3B),
        ink = Color(0xFF3C3238), dim = Color(0xFFA08886),
        cell = Color(0xFFFFFDF9), cellLine = Color(0xFFEADCCB), cellInk = Color(0xFF8C7A72),
        blank = Color(0xFFF7EFE5), blankLine = Color(0xFFF1E6D8),
        sun = Color(0xFFC9776E), sat = Color(0xFF6B9E75),
        pillOn = Color(0xFFC9776E), onPill = Color(0xFFFFF9F4),
        sel = Color(0xFFC9776E), onSel = Color(0xFFFFF9F4),
        accentBg = Color(0xFFFFF3EC), dot = Color(0xFFD9C9BE),
        tray = Color(0xFFF6EDE3), chipBg = Color(0xFFFFFDF8), chipLine = Color(0xFFEADCCB),
        stickerFg = Color(0xFFFFF9F4),
        stickerPal = listOf(
            Color(0xFFC9776E), Color(0xFF7FA96A), Color(0xFFA78BB5),
            Color(0xFF7FA9C4), Color(0xFFC9A24A), Color(0xFFD9A06F)
        )
    ),
    CalSeason(
        key = "summer", label = "夏", kanji = "夏",
        bg = Color(0xFFF4FAF7), cardLine = Color(0xFFD6E6DF),
        arrow = Color(0xFF93AEA8), gold = Color(0xFFC29A3B),
        ink = Color(0xFF2E4A47), dim = Color(0xFF7C9A94),
        cell = Color(0xFFFBFEFC), cellLine = Color(0xFFD3E4DD), cellInk = Color(0xFF7C9A94),
        blank = Color(0xFFEAF3EE), blankLine = Color(0xFFDFEDE6),
        sun = Color(0xFFD2695A), sat = Color(0xFF4F8AA8),
        pillOn = Color(0xFF2F8A85), onPill = Color(0xFFF7FDFB),
        sel = Color(0xFF2F8A85), onSel = Color(0xFFF7FDFB),
        accentBg = Color(0xFFEDF8F5), dot = Color(0xFFC9DCD5),
        tray = Color(0xFFE9F3EE), chipBg = Color(0xFFFBFEFC), chipLine = Color(0xFFD3E4DD),
        stickerFg = Color(0xFFF7FDFB),
        stickerPal = listOf(
            Color(0xFF2F8A85), Color(0xFF4F8AA8), Color(0xFF5D9E6E),
            Color(0xFF6C7FB8), Color(0xFFC9A24A), Color(0xFFD2695A)
        )
    ),
    CalSeason(
        key = "autumn", label = "秋", kanji = "秋",
        bg = Color(0xFFFBF3E7), cardLine = Color(0xFFEBD8BF),
        arrow = Color(0xFFB9A58E), gold = Color(0xFFC29A3B),
        ink = Color(0xFF4A3427), dim = Color(0xFF9C8874),
        cell = Color(0xFFFFFBF3), cellLine = Color(0xFFEAD9C0), cellInk = Color(0xFF9C8874),
        blank = Color(0xFFF4E9D8), blankLine = Color(0xFFEFE2D0),
        sun = Color(0xFFB5482E), sat = Color(0xFFA97B3F),
        pillOn = Color(0xFFC0552F), onPill = Color(0xFFFFF8F0),
        sel = Color(0xFFC0552F), onSel = Color(0xFFFFF8F0),
        accentBg = Color(0xFFFDF1E6), dot = Color(0xFFDCCBB4),
        tray = Color(0xFFF4E9D8), chipBg = Color(0xFFFFFBF3), chipLine = Color(0xFFEAD9C0),
        stickerFg = Color(0xFFFFF8F0),
        stickerPal = listOf(
            Color(0xFFC0552F), Color(0xFFA97B3F), Color(0xFFC29A3B),
            Color(0xFFB5482E), Color(0xFF7E8A4E), Color(0xFF7C8FA3)
        )
    ),
    CalSeason(
        key = "winter", label = "冬", kanji = "冬",
        bg = Color(0xFFF4F8FA), cardLine = Color(0xFFD7E2E9),
        arrow = Color(0xFF93A5B2), gold = Color(0xFFC29A3B),
        ink = Color(0xFF2C3A45), dim = Color(0xFF8497A4),
        cell = Color(0xFFFCFEFF), cellLine = Color(0xFFD6E1E8), cellInk = Color(0xFF8497A4),
        blank = Color(0xFFE9F0F4), blankLine = Color(0xFFE1EAF0),
        sun = Color(0xFFB5524C), sat = Color(0xFF4A7B9A),
        pillOn = Color(0xFF3C5A76), onPill = Color(0xFFF7FAFC),
        sel = Color(0xFFB5342A), onSel = Color(0xFFFFF7F0),
        accentBg = Color(0xFFFDF4F2), dot = Color(0xFFCAD9E2),
        tray = Color(0xFFE8EFF3), chipBg = Color(0xFFFCFEFF), chipLine = Color(0xFFD6E1E8),
        stickerFg = Color(0xFFF7FAFC),
        stickerPal = listOf(
            Color(0xFF3C5A76), Color(0xFF5E8AA8), Color(0xFF3F7A5E),
            Color(0xFFB5524C), Color(0xFF7E7FA8), Color(0xFFC29A3B)
        )
    ),
)

/** 按月份给默认季节：3–5 春、6–8 夏、9–11 秋、12–2 冬 */
fun seasonKeyForMonth(month0Based: Int): String = when (month0Based) {
    in 2..4 -> "spring"
    in 5..7 -> "summer"
    in 8..10 -> "autumn"
    else -> "winter"
}

fun calSeasonByKey(key: String): CalSeason =
    CAL_SEASONS.firstOrNull { it.key == key } ?: CAL_SEASONS[0]
