package com.cangtu.app.data

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.io.File

/**
 * Shizuku UserService：运行在 Shizuku 的特权进程（root 或 shell uid）。
 * 用最简 Binder 协议（等价于 AIDL 生成代码，避免 AIDL 生成源在 Kotlin 编译里不可见的问题）：
 *   transaction MOVE_BACK：入参 (hiddenPath, originalPath) → 返回最终落盘路径或 null。
 *   transaction TOUCH：入参 (path) → 父目录存在时创建空文件（用于写 .nomedia），返回是否成功。
 *   transaction MKDIRS：入参 (path) → 逐级创建目录，返回是否成功。
 *   transaction DELETE：入参 (path) → 删除单个文件，返回是否成功。
 *   transaction COPY：入参 (srcPath, dstPath) → 复制文件（自动建父目录，目标已存在则失败），返回是否成功。
 *   transaction EXISTS：入参 (path) → 判断文件是否存在，返回是否存在。
 * 方法体是纯 Kotlin File API，不涉及 shell 命令。
 */
class FileMoverService : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == TRANSACTION_MOVE_BACK) {
            data.enforceInterface(DESCRIPTOR)
            val hiddenPath = data.readString()
            val originalPath = data.readString()
            val result = moveBack(hiddenPath, originalPath)
            reply?.writeNoException()
            reply?.writeString(result)
            return true
        }
        if (code == TRANSACTION_TOUCH) {
            data.enforceInterface(DESCRIPTOR)
            val path = data.readString()
            val ok = touch(path)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            return true
        }
        if (code == TRANSACTION_MKDIRS) {
            data.enforceInterface(DESCRIPTOR)
            val path = data.readString()
            val ok = mkdirs(path)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            return true
        }
        if (code == TRANSACTION_DELETE) {
            data.enforceInterface(DESCRIPTOR)
            val path = data.readString()
            val ok = deleteFile(path)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            return true
        }
        if (code == TRANSACTION_COPY) {
            data.enforceInterface(DESCRIPTOR)
            val srcPath = data.readString()
            val dstPath = data.readString()
            val ok = copyFile(srcPath, dstPath)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            return true
        }
        if (code == TRANSACTION_EXISTS) {
            data.enforceInterface(DESCRIPTOR)
            val path = data.readString()
            val ok = exists(path)
            reply?.writeNoException()
            reply?.writeInt(if (ok) 1 else 0)
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun moveBack(hiddenPath: String?, originalPath: String?): String? {
        if (hiddenPath.isNullOrEmpty() || originalPath.isNullOrEmpty()) return null
        return try {
            val src = File(hiddenPath)
            if (!src.exists()) return null
            val orig = File(originalPath)
            val dir = orig.parentFile ?: return null
            if (!dir.exists() && !dir.mkdirs()) return null
            var dst = orig
            if (dst.exists()) {
                val name = orig.name
                val dot = name.lastIndexOf('.')
                val base = if (dot > 0) name.substring(0, dot) else name
                val ext = if (dot > 0) name.substring(dot) else ""
                var i = 1
                while (true) {
                    val candidate = File(dir, "$base ($i)$ext")
                    if (!candidate.exists()) {
                        dst = candidate
                        break
                    }
                    i++
                }
            }
            if (src.renameTo(dst)) dst.absolutePath else null
        } catch (e: Throwable) {
            null
        }
    }

    /** 创建空文件（不创建父目录）；文件已存在或创建成功返回 true */
    private fun touch(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return try {
            val f = File(path)
            if (f.exists()) {
                true
            } else {
                val parent = f.parentFile
                if (parent == null || !parent.isDirectory) false else f.createNewFile()
            }
        } catch (e: Throwable) {
            false
        }
    }

    /** 删除单个隐藏文件；文件存在且删除成功返回 true */
    private fun deleteFile(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return try {
            val f = File(path)
            f.exists() && f.delete()
        } catch (e: Throwable) {
            false
        }
    }

    /** 文件是否存在（用于区分"已不存在"和"没有删除权限"） */
    private fun exists(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return try {
            File(path).exists()
        } catch (e: Throwable) {
            false
        }
    }

    private fun mkdirs(path: String?): Boolean {
        if (path.isNullOrEmpty()) return false
        return try {
            val f = File(path)
            f.isDirectory || f.mkdirs()
        } catch (e: Throwable) {
            false
        }
    }

    /** 复制文件到 dstPath（自动创建父目录；目标已存在则失败），失败时清理半成品 */
    private fun copyFile(srcPath: String?, dstPath: String?): Boolean {
        if (srcPath.isNullOrEmpty() || dstPath.isNullOrEmpty()) return false
        return try {
            val src = File(srcPath)
            if (!src.isFile) return false
            val dst = File(dstPath)
            val dir = dst.parentFile ?: return false
            if (!dir.exists() && !dir.mkdirs()) return false
            if (dst.exists()) return false
            src.inputStream().use { input ->
                dst.outputStream().use { out -> input.copyTo(out) }
            }
            true
        } catch (e: Throwable) {
            runCatching { File(dstPath).delete() }
            false
        }
    }

    companion object {
        const val DESCRIPTOR = "com.cangtu.app.IFileMover"
        const val TRANSACTION_MOVE_BACK = IBinder.FIRST_CALL_TRANSACTION + 0
        const val TRANSACTION_TOUCH = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TRANSACTION_MKDIRS = IBinder.FIRST_CALL_TRANSACTION + 2
        const val TRANSACTION_DELETE = IBinder.FIRST_CALL_TRANSACTION + 3
        const val TRANSACTION_COPY = IBinder.FIRST_CALL_TRANSACTION + 4
        const val TRANSACTION_EXISTS = IBinder.FIRST_CALL_TRANSACTION + 5
    }
}

/** 客户端代理：通过 Binder.transact 调用 Shizuku 特权进程里的 [FileMoverService] */
class FileMoverProxy(private val remote: IBinder) {

    /** 在特权进程里逐级创建目录；成功返回 true */
    fun mkdirs(path: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(path)
            if (!remote.transact(FileMoverService.TRANSACTION_MKDIRS, data, reply, 0)) return false
            reply.readException()
            reply.readInt() != 0
        } catch (e: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 在特权进程里删除单个文件；成功返回 true */
    fun delete(path: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(path)
            if (!remote.transact(FileMoverService.TRANSACTION_DELETE, data, reply, 0)) return false
            reply.readException()
            reply.readInt() != 0
        } catch (e: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 在特权进程里判断文件是否存在 */
    fun exists(path: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(path)
            if (!remote.transact(FileMoverService.TRANSACTION_EXISTS, data, reply, 0)) return false
            reply.readException()
            reply.readInt() != 0
        } catch (e: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 在特权进程里创建空文件（父目录必须已存在）；成功返回 true */
    fun touch(path: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(path)
            if (!remote.transact(FileMoverService.TRANSACTION_TOUCH, data, reply, 0)) return false
            reply.readException()
            reply.readInt() != 0
        } catch (e: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 在特权进程里把 srcPath 复制到 dstPath（目标已存在则失败）；成功返回 true */
    fun copy(srcPath: String, dstPath: String): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(srcPath)
            data.writeString(dstPath)
            if (!remote.transact(FileMoverService.TRANSACTION_COPY, data, reply, 0)) return false
            reply.readException()
            reply.readInt() != 0
        } catch (e: Throwable) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 返回最终落盘路径；失败返回 null */
    fun moveBack(hiddenPath: String, originalPath: String): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(FileMoverService.DESCRIPTOR)
            data.writeString(hiddenPath)
            data.writeString(originalPath)
            if (!remote.transact(FileMoverService.TRANSACTION_MOVE_BACK, data, reply, 0)) return null
            reply.readException()
            reply.readString()
        } catch (e: Throwable) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
