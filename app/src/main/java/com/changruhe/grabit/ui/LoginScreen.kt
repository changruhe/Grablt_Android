package com.changruhe.grabit.ui

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.changruhe.grabit.data.LoginPlatformConfig
import com.changruhe.grabit.data.LoginStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LoginScreen() {
    var activeConfig by remember { mutableStateOf<LoginPlatformConfig?>(null) }
    val loggedIn = LoginStore.loggedIn

    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text(
            "登录小红书后可获取无水印原图",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        for (config in LoginPlatformConfig.all) {
            val isLoggedIn = config.platform in loggedIn
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { activeConfig = config },
                    enabled = !isLoggedIn,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(config.brandColorHex),
                        contentColor = Color.White,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(if (isLoggedIn) "已登录" else "登录${config.platform.label}")
                }
                if (isLoggedIn) {
                    Spacer(Modifier.width(10.dp))
                    IconButton(onClick = { LoginStore.logout(config.platform) }) {
                        Icon(Icons.Outlined.Cancel, contentDescription = "注销", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    activeConfig?.let { config ->
        LoginWebDialog(config = config, onDone = { activeConfig = null })
    }
}

@Composable
private fun LoginWebDialog(config: LoginPlatformConfig, onDone: () -> Unit) {
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize()) {
            Text(
                "登录${config.platform.label} · 建议切换短信验证码登录；登录成功自动返回",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
            Box(Modifier.fillMaxSize()) {
                LoginWebView(config = config, onDetected = { header ->
                    LoginStore.save(config.platform, header)
                    onDone()
                })
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebView(config: LoginPlatformConfig, onDetected: (String) -> Unit) {
    val cm = CookieManager.getInstance()
    cm.setAcceptCookie(true)

    val context = LocalContext.current
    val wv = remember(config) { createLoginWebView(context, config) }

    DisposableEffect(config) {
        val scope = CoroutineScope(Dispatchers.Main)
        val job = scope.launch {
            var lastSession: String? = null
            var detected = false
            while (!detected) {
                delay(1500)
                val header = runCatching { cm.getCookie(config.siteURL) }.getOrNull() ?: ""
                val session = Regex("web_session=([^;]+)").find(header)?.groupValues?.get(1)
                if (session != null && session != lastSession) {
                    lastSession = session
                    // web_session 出现/变化不代表真登录（访客态也会种），请求桌面版页面验证
                    val verified = withContext(kotlinx.coroutines.Dispatchers.IO) {
                        verifyLogin(header)
                    }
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

private fun createLoginWebView(context: Context, config: LoginPlatformConfig): WebView {
    return WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false
        }
        loadUrl(config.loginURL)
    }
}

/** 用当前 Cookie 请求桌面版首页：未登录会 302 到 /login */
private fun verifyLogin(cookieHeader: String): Boolean {
    return try {
        val client = okhttp3.OkHttpClient.Builder()
            .followRedirects(true)
            .build()
        val request = okhttp3.Request.Builder()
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
