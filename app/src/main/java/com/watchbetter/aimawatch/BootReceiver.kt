package com.watchbetter.aimawatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机自启 & 覆盖安装更新后自启：若感应开关已开启，自动拉起靠近感应前台服务 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val act = intent.action
        if (act != Intent.ACTION_BOOT_COMPLETED && act != Intent.ACTION_MY_PACKAGE_REPLACED) return
        ProximityService.ensureRunning(context)
    }
}
