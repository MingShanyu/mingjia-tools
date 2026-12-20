package com.xiaozhou.yuanzheng

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 到点铃声的「停止」：通知上的「停止铃声」按钮、或直接把通知划掉，都会走到这里。
 *
 * 1.0.11a（12-19 小昼）：到点那一声要能主动掐掉 —— 原来只能等三遍自己播完，
 * 玩家已经拿着手机了还得听它叫完。
 */
class RingStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Sounder.stop(context)
        // 响的是哪一条（200 + 队号）就顺手把它从通知栏撤掉
        val id = intent?.getIntExtra("id", -1) ?: -1
        if (id > 0) Notifier.cancel(context, id)
        YzLog.d("YZ", "铃声手动停止 id=$id")
    }

    companion object {
        const val ACTION_STOP = "com.xiaozhou.yuanzheng.STOP_RING"
    }
}
