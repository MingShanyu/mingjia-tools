package com.xiaozhou.yuanzheng

import android.content.Context
import android.content.Intent

/**
 * 跳到游戏（刀剑乱舞）。
 *
 * 1.0.11a（12-19 玩家反馈）：点通知跳转时，游戏明明还在跑，却被清栈重建了一次。
 * 原因是我们给启动 Intent 加了 FLAG_ACTIVITY_CLEAR_TOP：它会把游戏主界面清掉重来。
 *
 * 现在只加 NEW_TASK，其余保留 getLaunchIntentForPackage 自带的 flag
 * —— 跟玩家点桌面图标完全一样：游戏任务还在 → 直接带回前台、停在原界面；没开 → 正常启动。
 */
object GameJump {

    fun intent(ctx: Context): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(GAME_PKG)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** 1.0.12p：返回有没有真跳出去（没装游戏 / 起不来 → false，悬浮窗好给一句提示） */
    fun open(ctx: Context): Boolean {
        val i = intent(ctx) ?: return false
        return runCatching { ctx.startActivity(i); true }.getOrDefault(false)
    }
}
