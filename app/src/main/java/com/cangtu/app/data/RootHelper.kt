package com.cangtu.app.data

import com.topjohnwu.superuser.Shell

/** libsu 封装：拿到 root 时优先用它把隐藏照片直接挪回原路径（任意目录、原文件名） */
object RootHelper {

    @Volatile
    private var cached: Boolean? = null

    /** 已探测到的结果；还没探测时为 null（不触发 su 请求） */
    fun peek(): Boolean? = cached

    /** 重新探测 root（清掉缓存；用户刚在 root 管理器里授权后用），需在后台线程调用 */
    fun probeFresh(): Boolean {
        cached = null
        return isRootAvailable()
    }

    /** 是否拿到 root。首次调用会触发 su 授权请求，需在后台线程调用 */
    fun isRootAvailable(): Boolean {
        cached?.let { return it }
        val ok = try {
            Shell.getShell().isRoot
        } catch (e: Throwable) {
            false
        }
        cached = ok
        return ok
    }

    /** 执行一条或多条 shell 命令，返回 (是否成功, 标准输出) */
    fun run(vararg commands: String): Pair<Boolean, String>? = try {
        val result = Shell.cmd(*commands).exec()
        result.isSuccess to result.out.joinToString("\n")
    } catch (e: Throwable) {
        null
    }

    /**
     * 新建一个独立的 root shell（批量恢复等多线程场景：每个线程一个 shell 才能真正并行执行）；
     * 用完必须 close。拿不到 root 时返回 null。
     */
    fun newRootShell(): Shell? = try {
        val shell = Shell.Builder.create()
            .setFlags(Shell.FLAG_MOUNT_MASTER)
            .build()
        if (shell.isRoot) shell else {
            runCatching { shell.close() }
            null
        }
    } catch (_: Throwable) {
        null
    }

    /** 在指定的 shell 上执行命令，返回 (是否成功, 标准输出) */
    fun runOn(shell: Shell, vararg commands: String): Pair<Boolean, String>? = try {
        // libsu 新建 shell 的 Job 必须显式用 to(out, err) 指定输出收集器，否则 exec() 不保存 stdout（返回空结果）
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = shell.newJob().add(*commands).to(out, err).exec()
        result.isSuccess to out.joinToString("\n")
    } catch (_: Throwable) {
        null
    }
}
