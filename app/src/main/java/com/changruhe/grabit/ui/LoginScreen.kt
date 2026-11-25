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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.changruhe.grabit.data.LoginStore
import kotlinx.coroutines.delay

/// 登录 Tab 页面
@Composable
fun LoginScreen() {
    val context = LocalContext.current
    var showLogin by remember { mutableStateOf(false) }
    var isLoggedIn by remember { mutableStateOf(LoginStore.cookies(context) != null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (isLoggedIn) {
            Text("✓", fontSize = 48.sp, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text("小红书已登录", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text("下载图片时自动获取无水印原图", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            Text(
                "注销",
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable {
                    LoginStore.logout(context)
                    isLoggedIn = false
                },
            )
        } else {
            Button(
                onClick = { showLogin = true },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFF2442),
                    contentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text("登录小红书", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "登录后下载图片时自动获取无水印原图",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

/// 登录弹窗：全屏 WebView，不遮挡二维码
@Composable
fun LoginSheet(onDone: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LoginWebView(onDetected = { header ->
            LoginStore.save(context, header)
            onDone()
        })
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebView(onDetected: (String) -> Unit) {
    val cm = CookieManager.getInstance()
    cm.setAcceptCookie(true)

    val wv = remember { createLoginWebView(onDetected) }

    DisposableEffect(Unit) {
        onDispose {
            wv.stopLoading()
            wv.destroy()
        }
    }

    AndroidView(factory = { wv }, modifier = Modifier.fillMaxSize())
}

private fun createLoginWebView(onDetected: (String) -> Unit): WebView {
    val cm = CookieManager.getInstance()
    return WebView(android.app.Application()).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

            /// 登录成功后页面会离开 /login，此时采集 Cookie（最可靠，不会误判访客态）
            override fun onPageFinished(view: WebView, url: String) {
                if (url.contains("xiaohongshu.com") && !url.contains("/login")) {
                    val header = cm.getCookie("https://www.xiaohongshu.com/") ?: ""
                    if (header.contains("web_session=")) {
                        onDetected(header)
                    }
                }
            }
        }
        loadUrl("https://www.xiaohongshu.com/login")
    }
}
