package com.cangtu.app.data

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shizuku 封装：Shizuku 服务在跑且已授权时，可以用它的 UserService 进程（root 或 shell 权限）
 * 执行 [FileMoverService] 里的纯 Kotlin 文件操作，把隐藏照片恢复到任意原路径。
 */
object ShizukuHelper {

    private const val REQUEST_CODE = 0x5348

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Shizuku 服务是否在运行（binder 可用） */
    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        false
    }

    /** 是否已获得 Shizuku 授权 */
    fun hasPermission(): Boolean = try {
        isBinderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    /** 可以直接用 Shizuku 做特权文件操作 */
    fun canUse(): Boolean = hasPermission()

    /** 请求 Shizuku 授权（需主线程、有前台 Activity，Shizuku 会弹授权框） */
    fun requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (_: Throwable) {
        }
    }

    /**
     * 绑定 UserService，在特权进程里执行 [work]（阻塞，需在后台线程调用）。
     * 绑定或调用失败返回 null；否则返回 work 的结果。
     */
    fun <T> runWithMover(timeoutMs: Long = 5000, work: (FileMoverProxy) -> T?): T? {
        if (!canUse()) return null
        val ctx = appContext ?: return null
        val debuggable = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val versionCode = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
        } catch (e: Throwable) {
            1
        }
        val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, FileMoverService::class.java.name))
            .daemon(false)
            .processNameSuffix("file_mover")
            .debuggable(debuggable)
            .version(versionCode)
        val latch = CountDownLatch(1)
        var binder: IBinder? = null
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binder = service
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
            }
        }
        return try {
            Shizuku.bindUserService(args, conn)
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS) || binder == null) {
                runCatching { Shizuku.unbindUserService(args, conn, true) }
                return null
            }
            val mover = FileMoverProxy(binder!!)
            val result = work(mover)
            runCatching { Shizuku.unbindUserService(args, conn, true) }
            result
        } catch (e: Throwable) {
            runCatching { Shizuku.unbindUserService(args, conn, true) }
            null
        }
    }
}
