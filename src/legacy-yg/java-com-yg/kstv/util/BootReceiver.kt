package com.yg.kstv.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yg.kstv.ui.MainActivity

/**
 * 开机自启。
 * 注意：Android 10+ 后台启动 Activity 受限，很多盒子也会拦；
 * 更稳的做法是在盒子系统里把本应用设为「开机启动」白名单。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}