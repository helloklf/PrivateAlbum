package com.cangtu.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/** 检查并请求「后台运行白名单」（忽略电池优化），避免云备份/下载在锁屏或切后台时被系统中断 */
object BackgroundWhitelist {
    fun isIgnoringBattery(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return try {
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Exception) {
            true
        }
    }

    /** 打开系统的「允许忽略电池优化」弹窗；失败则退回电池优化列表。返回是否成功打开 */
    @SuppressLint("BatteryLife")
    fun request(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        if (runCatching { context.startActivity(direct) }.isSuccess) return true
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        return runCatching { context.startActivity(list) }.isSuccess
    }
}
