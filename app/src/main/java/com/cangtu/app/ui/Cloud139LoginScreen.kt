package com.cangtu.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private const val LOGIN_URL = "https://yun.139.com/w/"
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/**
 * 注入网页的抓取脚本：拦截 fetch / XMLHttpRequest 里的 Authorization 请求头存到 localStorage，
 * 同时把已存的 Authorization 和 cookie 返回给 App（App 轮询读取）。
 */
private const val CAPTURE_JS = """
(() => {
  try {
    const KEY = '__cangtu_139_auth';
    const save = (v) => {
      if (!v) return;
      const s = String(v).trim();
      if (!s) return;
      try { localStorage.setItem(KEY, s); } catch (_) {}
    };
    if (!window.__cangtu139Hook) {
      const of = window.fetch;
      if (typeof of === 'function') {
        window.fetch = function(input, init) {
          try {
            const h = init && init.headers;
            if (h) {
              if (typeof h.get === 'function') {
                const a = h.get('Authorization') || h.get('authorization');
                if (a) save(a);
              } else if (Array.isArray(h)) {
                for (const p of h) {
                  if (p && String(p[0]).toLowerCase() === 'authorization') save(p[1]);
                }
              } else {
                const a = h.Authorization || h.authorization;
                if (a) save(a);
              }
            }
          } catch (_) {}
          return of.apply(this, arguments);
        };
      }
      const osh = XMLHttpRequest.prototype.setRequestHeader;
      XMLHttpRequest.prototype.setRequestHeader = function(n, v) {
        try { if (String(n).toLowerCase() === 'authorization') save(v); } catch (_) {}
        return osh.apply(this, arguments);
      };
      window.__cangtu139Hook = true;
    }
    let auth = '';
    try { auth = localStorage.getItem(KEY) || ''; } catch (_) {}
    return JSON.stringify({ auth: auth, cookie: document.cookie || '', url: location.href });
  } catch (e) {
    return JSON.stringify({ err: String(e) });
  }
})()
"""


/** 网页版按 1024px 桌面宽度排版，在手机上把登录卡片居中并收窄到屏幕内 */
private const val FIT_JS = """
(() => {
  try {
    const ID = 'cangtu-login-fit';
    if (!document.getElementById(ID)) {
      const st = document.createElement('style');
      st.id = ID;
      st.textContent = 'html,body{overflow-x:hidden!important;min-width:0!important;width:100%!important}' +
        '.body_main,.login-base{width:100%!important;min-width:0!important;max-width:100%!important}' +
        '.login-box-position{left:50%!important;right:auto!important;transform:translateX(-50%)!important;margin-left:0!important}';
      (document.head || document.documentElement).appendChild(st);
    }
    const el = document.querySelector('.login-box-position');
    if (el) {
      const r = el.getBoundingClientRect();
      if (r.left < 0 || r.right > innerWidth + 1) {
        el.style.setProperty('left', '50%', 'important');
        el.style.setProperty('right', 'auto', 'important');
        el.style.setProperty('transform', 'translateX(-50%)', 'important');
        el.style.setProperty('margin-left', '0', 'important');
      }
    }
    return 'fit';
  } catch (e) { return ''; }
})()
"""

/**
 * 139 云盘登录页（全屏 WebView）：用户在网页里登录后，抓取 Authorization 并校验，
 * 成功后回调 [onConnected]（由 ViewModel 保存授权）。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Cloud139LoginDialog(
    vm: AlbumViewModel,
    onConnected: (message: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf("请在下方登录 139 云盘；登录后进入任意文件夹，藏图会自动获取授权") }
    var validating by remember { mutableStateOf(false) }
    var lastTried by remember { mutableStateOf<String?>(null) }
    val intercepted = remember { AtomicReference<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    fun tryCandidate(raw: String?) {
        val token = normalizeAuthToken(raw) ?: return
        if (validating || token == lastTried) return
        validating = true
        lastTried = token
        status = "已获取登录信息，正在验证…"
        Log.i("CangTu", "139 登录：捕获到授权信息（长度 ${token.length}），开始校验")
        vm.connectCloud139(token) { ok, msg ->
            validating = false
            if (ok) {
                Log.i("CangTu", "139 登录：校验成功 $msg")
                onConnected(msg)
            } else {
                Log.w("CangTu", "139 登录：校验失败 $msg")
                status = "尚未登录成功：请在网页里完成登录（登录后进入任意文件夹）"
            }
        }
    }

    BackHandler(onBack = onDismiss)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "登录 139 云盘",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭")
                    }
                }
                HorizontalDivider()
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            // 用 PC 浏览器 UA 加载网页版：手机版落地页会跳 mcloud:// 唤起 App，WebView 无法处理
                            settings.userAgentString = DESKTOP_UA
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    view?.evaluateJavascript(CAPTURE_JS, null)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    view?.evaluateJavascript(CAPTURE_JS, null)
                                    view?.evaluateJavascript(FIT_JS, null)
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): WebResourceResponse? {
                                    // 兜底：从发往 139 域名的请求头里直接拿 Authorization
                                    try {
                                        val url = request?.url?.toString() ?: return null
                                        if (url.contains("139.com") || url.contains("10086.cn")) {
                                            for ((k, v) in request.requestHeaders) {
                                                if (k.equals("Authorization", ignoreCase = true) && !v.isNullOrBlank()) {
                                                    intercepted.set(v)
                                                }
                                            }
                                        }
                                    } catch (_: Exception) {
                                    }
                                    return null
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
                                    if (message != null && message.message().startsWith("CANGTU")) {
                                        Log.i("CangTu", "139 网页: " + message.message())
                                    }
                                    return true
                                }
                            }
                            loadUrl(LOGIN_URL)
                            webView = this
                        }
                    },
                    onRelease = { wv ->
                        webView = null
                        wv.stopLoading()
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv.destroy()
                    },
                )
            }
        }
    }

    // 轮询抓取授权：JS 钩子（localStorage）+ shouldInterceptRequest + CookieManager
    LaunchedEffect(Unit) {
        while (isActive) {
            try {
                intercepted.getAndSet(null)?.let { tryCandidate(it) }
                val wv = webView
                if (wv != null) {
                    evaluateAsync(wv, FIT_JS)
                    val raw = evaluateAsync(wv, CAPTURE_JS)
                    val (auth, cookie) = parseJsResult(raw)
                    tryCandidate(auth)
                    cookie?.let { parseCookieAuth(it)?.let { c -> tryCandidate(c) } }
                }
                val cookieUrls = listOf(
                    "https://yun.139.com",
                    "https://m.yun.139.com",
                    "https://.yun.139.com",
                    "https://.139.com",
                )
                for (u in cookieUrls) {
                    val cookies = runCatching { CookieManager.getInstance().getCookie(u) }.getOrNull()
                    if (!cookies.isNullOrBlank()) parseCookieAuth(cookies)?.let { c -> tryCandidate(c) }
                }
            } catch (e: Exception) {
                Log.w("CangTu", "139 登录轮询异常", e)
            }
            delay(800)
        }
    }

}

private suspend fun evaluateAsync(webView: WebView, script: String): String? =
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            try {
                webView.evaluateJavascript(script) { value ->
                    if (cont.isActive) cont.resume(value)
                }
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

/** 解析 JS 返回的 JSON 字符串（evaluateJavascript 会把字符串再 JSON 编码一层） */
private fun parseJsResult(raw: String?): Pair<String?, String?> {
    if (raw.isNullOrBlank() || raw == "null") return null to null
    val once = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
    val jsonStr = when (once) {
        is String -> once
        is JSONObject -> once.toString()
        else -> return null to null
    }
    val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return null to null
    return obj.optString("auth").takeIf { it.isNotBlank() } to obj.optString("cookie").takeIf { it.isNotBlank() }
}

/** 从 Cookie 串里找 authorization=... */
private fun parseCookieAuth(cookies: String): String? {
    val m = Regex("(?:^|;\\s*)authorization=([^;]+)", RegexOption.IGNORE_CASE).find(cookies) ?: return null
    return normalizeAuthToken(m.groupValues[1])
}

/**
 * 把各种写法（"Basic xxxx"、URL 编码的 cookie 值、纯 base64、原始 "pc:账号:token..."）
 * 统一成 139 云盘接口需要的 base64 token（不带 "Basic " 前缀）。不是有效票据返回 null。
 */
private fun normalizeAuthToken(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val variants = ArrayList<String>(2)
    val trimmed = raw.trim()
    variants += trimmed
    runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrNull()?.let { if (it != trimmed) variants += it }
    for (v0 in variants) {
        var v = v0.trim().trim('"')
        if (v.startsWith("Basic ", ignoreCase = true)) v = v.substring(6).trim()
        if (v.startsWith("pc:")) {
            return Base64.encodeToString(v.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
        val padded = v + "=".repeat((4 - v.length % 4) % 4)
        val decoded = runCatching {
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()
        if (decoded != null && decoded.startsWith("pc:") && decoded.split(":").size >= 3) return v
    }
    return null
}
