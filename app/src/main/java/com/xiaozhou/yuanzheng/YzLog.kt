package com.xiaozhou.yuanzheng

/**
 * YZ 排查日志的总闸（2026-12-17，对外发布包用）。
 *
 * 为什么不是只关 Log.d / Log.i：`AUTO 行N 读不出`、`CELL?`、`CHAR?`、`TIME?` 这些都走 Log.w，
 * 光关低级别挡不住（见 08_开发日志/注意_每次打包发布前必看.md 第三节）。
 *
 *   VERBOSE = true  → 内部验证包：排查日志照常打（格位基准 / 名字 行N / CELL? / AUTO …）
 *   VERBOSE = false → 对外发布包：整片关掉，只留 Log.e（报错）
 */
object YzLog {
    const val VERBOSE = false

    fun d(tag: String, msg: String) { if (VERBOSE) android.util.Log.d(tag, msg) }
    fun i(tag: String, msg: String) { if (VERBOSE) android.util.Log.i(tag, msg) }
    fun w(tag: String, msg: String) { if (VERBOSE) android.util.Log.w(tag, msg) }
    fun d(tag: String, msg: String, t: Throwable?) { if (VERBOSE) android.util.Log.d(tag, msg, t) }
    fun i(tag: String, msg: String, t: Throwable?) { if (VERBOSE) android.util.Log.i(tag, msg, t) }
    fun w(tag: String, msg: String, t: Throwable?) { if (VERBOSE) android.util.Log.w(tag, msg, t) }
}
