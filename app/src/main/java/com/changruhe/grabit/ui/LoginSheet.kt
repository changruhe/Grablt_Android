package com.changruhe.grabit.ui

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.changruhe.grabit.data.LoginStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/// 登录弹窗：WebView 全屏，不遮挡二维码
@Composable
fun LoginSheet(onDone: () -> Unit) {
    val ctx = LocalContext.current
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LoginWebView(onDetected = { header ->
            LoginStore.save(ctx, header)
            onDone()
        })
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebView(onDetected: (String) -> Unit) {
    val context = LocalContext.current
    val cm = CookieManager.getInstance()
    cm.setAcceptCookie(true)
    val scope = remember { CoroutineScope(Dispatchers.Main) }
    var detected by remember { mutableStateOf(false) }

    val wv = remember { createLoginWebView(context) }

    DisposableEffect(Unit) {
        val job = scope.launch {
            var lastSession: String? = null
            while (!detected) {
                delay(1500)
                val header = runCatching { cm.getCookie("https://www.xiaohongshu.com/") }.getOrNull() ?: ""
                val session = Regex("web_session=([^;]+)").find(header)?.groupValues?.get(1)
                if (session != null && session != lastSession) {
                    lastSession = session
                    val verified = withContext(Dispatchers.IO) { verifyLogin(header) }
                    if (verified) {
                        detected = true
                        onDetected(header)
                    }
                }
            }
        }
        onDispose {
            job.cancel()
            wv.stopLoading()
            wv.destroy()
        }
    }

    AndroidView(factory = { wv }, modifier = Modifier.fillMaxSize())
}

private fun createLoginWebView(context: Context): WebView {
    return WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false
        }
        loadUrl("https://www.xiaohongshu.com/login")
    }
}

private fun verifyLogin(cookieHeader: String): Boolean {
    return try {
        val client = OkHttpClient.Builder().followRedirects(true).build()
        val request = Request.Builder()
            .url("https://www.xiaohongshu.com/explore")
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Cookie", cookieHeader)
            .build()
        client.newCall(request).execute().use { resp ->
            !resp.request.url.toString().contains("/login")
        }
    } catch (_: Exception) {
        false
    }
}

/// 首页登录入口：未登录显示登录按钮，已登录显示状态+注销
@Composable
fun LoginRow() {
    val context = LocalContext.current
    var showLogin by remember { mutableStateOf(false) }
    var isLoggedIn by remember { mutableStateOf(LoginStore.cookies(context) != null) }

    Row(
        modifier = Modifier.padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isLoggedIn) {
            Text(
                "小红书已登录",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                "注销",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.clickable {
                    LoginStore.logout(context)
                    isLoggedIn = false
                },
            )
        } else {
            Text(
                "登录小红书获取无水印原图",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { showLogin = true },
            )
        }
    }

    if (showLogin) {
        LoginSheet(onDone = {
            showLogin = false
            isLoggedIn = LoginStore.cookies(context) != null
        })
    }
}
