package com.cangtu.app.data

import android.content.Context
import android.util.Base64

/**
 * 139 云盘授权信息存储。Authorization 是账号登录票据（base64 的 pc:账号:token|...），
 * 保存在 App 私有 SharedPreferences 中。
 */
class Cloud139Store(context: Context) {

    data class Auth(
        val token: String,
        val account: String,
        val savedAt: Long,
        val expiresAt: Long,
    )

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): Auth? {
        val token = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        val account = prefs.getString(KEY_ACCOUNT, "").orEmpty()
        return Auth(
            token = token,
            account = account,
            savedAt = prefs.getLong(KEY_SAVED_AT, 0),
            expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0),
        )
    }

    fun save(token: String, account: String, expiresAt: Long) {
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_ACCOUNT, account)
            .putLong(KEY_SAVED_AT, System.currentTimeMillis())
            .putLong(KEY_EXPIRES_AT, expiresAt)
            .apply()
    }

    /** token 自动续期后更新保存的票据 */
    fun updateToken(token: String, expiresAt: Long) {
        val cur = load() ?: return
        save(token, cur.account, expiresAt)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS = "cloud_139"
        private const val KEY_TOKEN = "authorization"
        private const val KEY_ACCOUNT = "account"
        private const val KEY_SAVED_AT = "saved_at"
        private const val KEY_EXPIRES_AT = "expires_at"

        fun maskAccount(account: String): String =
            if (account.length >= 7) account.take(3) + "****" + account.takeLast(4) else account

        /**
         * 解析 token（base64 的 "pc:账号:token|...|过期毫秒"），返回 (账号, 过期毫秒)，过期时间未知为 0。
         * 与 AList 139 驱动 refreshToken() 中的解析方式一致。
         */
        fun parseToken(token: String): Pair<String, Long>? {
            val decoded = runCatching {
                String(Base64.decode(token.trim().removePrefix("Basic ").trim(), Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull() ?: return null
            val splits = decoded.split(":", limit = 3)
            if (splits.size < 3) return null
            val account = splits[1]
            val expire = splits[2].split("|").getOrNull(3)?.toLongOrNull() ?: 0L
            return account to expire
        }
    }
}
