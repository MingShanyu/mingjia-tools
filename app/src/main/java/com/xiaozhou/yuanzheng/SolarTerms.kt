package com.xiaozhou.yuanzheng

import kotlin.math.floor

/**
 * 2027-01-01：24 节气（寿星公式，21 世纪 2000–2099 适用）。
 * 每个公历月两个节气，正好一对。
 * 校验（2026）：惊蛰 3/5、春分 3/20、小暑 7/7、大暑 7/23、寒露 10/8、霜降 10/23、大雪 12/7、冬至 12/22
 * 与四季款原稿一致。
 */
enum class TermIcon { SPROUT, FLOWER, SUN, SUNFLOWER, WAVE, MAPLE, SNOW, PLUM }

data class SolarTerm(val name: String, val month: Int, val day: Int, val kind: TermIcon)

private val TERM_NAMES = listOf(
    "小寒", "大寒", "立春", "雨水", "惊蛰", "春分", "清明", "谷雨",
    "立夏", "小满", "芒种", "夏至", "小暑", "大暑", "立秋", "处暑",
    "白露", "秋分", "寒露", "霜降", "立冬", "小雪", "大雪", "冬至"
)

private val TERM_ICONS = listOf(
    TermIcon.SNOW, TermIcon.SNOW, TermIcon.PLUM, TermIcon.WAVE,
    TermIcon.SPROUT, TermIcon.FLOWER, TermIcon.FLOWER, TermIcon.WAVE,
    TermIcon.SUN, TermIcon.SUNFLOWER, TermIcon.SUNFLOWER, TermIcon.SUN,
    TermIcon.SUN, TermIcon.SUNFLOWER, TermIcon.MAPLE, TermIcon.MAPLE,
    TermIcon.WAVE, TermIcon.MAPLE, TermIcon.WAVE, TermIcon.MAPLE,
    TermIcon.SNOW, TermIcon.WAVE, TermIcon.SNOW, TermIcon.PLUM
)

/** 寿星公式里 24 个节气的 C 值（21 世纪） */
private val TERM_C = doubleArrayOf(
    5.4055, 20.12, 3.87, 18.73, 5.63, 20.646, 4.81, 20.1,
    5.52, 21.04, 5.678, 21.37, 7.108, 22.83, 7.5, 23.13,
    7.646, 23.042, 8.318, 23.438, 7.438, 22.36, 7.18, 21.94
)

fun solarTermsOfYear(year: Int): List<SolarTerm> {
    val yy = year % 100
    val leap = (yy - 1) / 4
    return TERM_NAMES.mapIndexed { i, name ->
        val day = floor(yy * 0.2422 + TERM_C[i]).toInt() - leap
        SolarTerm(name, i / 2 + 1, day, TERM_ICONS[i])
    }
}

/** 当月两个节气（month0 是 0-based，和 Calendar.MONTH 一致） */
fun termsInMonth(year: Int, month0: Int): List<SolarTerm> =
    solarTermsOfYear(year).filter { it.month == month0 + 1 }

val MONTH_CN = listOf(
    "一月", "二月", "三月", "四月", "五月", "六月",
    "七月", "八月", "九月", "十月", "十一月", "十二月"
)

private const val GAN = "甲乙丙丁戊己庚辛壬癸"
private const val ZHI = "子丑寅卯辰巳午未申酉戌亥"

/** 公历年 → 干支，例：2026 → 丙午，2027 → 丁未 */
fun ganzhiYear(year: Int): String =
    "${GAN[((year - 4) % 10 + 10) % 10]}${ZHI[((year - 4) % 12 + 12) % 12]}"
