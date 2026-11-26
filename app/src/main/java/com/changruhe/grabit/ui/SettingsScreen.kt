package com.changruhe.grabit.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.changruhe.grabit.R
import com.changruhe.grabit.data.LoginStore

/// 设置 Tab：登录管理分区（原生设置列表样式，后续可追加抖音/快手）
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val view = LocalView.current
    var isLoggedIn by remember { mutableStateOf(LoginStore.cookies(context) != null) }
    var showLogin by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 16.dp, bottom = 40.dp),
        ) {
        Text("设置", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(18.dp))

        Text(
            "登录管理",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ListItem(
                headlineContent = {
                    Text(
                        if (isLoggedIn) "注销" else "小红书登录",
                        color = if (isLoggedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                },
                leadingContent = {
                    Icon(
                        painterResource(R.drawable.ic_xhs_logo),
                        contentDescription = null,
                        tint = XhsRed,
                        modifier = Modifier.size(22.dp),
                    )
                },
                trailingContent = {
                    if (!isLoggedIn) {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        Haptics.medium(view)
                        if (isLoggedIn) {
                            LoginStore.logout(context)
                            isLoggedIn = false
                        } else {
                            showLogin = true
                        }
                    },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "登录后下载图片时自动获取无水印图片",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        }
        // 页面底部版本号 tips
        Text(
            "当前版本：V${versionName(context)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 20.dp),
        )
    }

    if (showLogin) {
        LoginSheet(onDone = {
            showLogin = false
            isLoggedIn = LoginStore.cookies(context) != null
        })
    }
}

private fun versionName(context: android.content.Context): String =
    try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

/// 登录弹窗：全屏 WebView，不遮挡二维码。登录成功 = 页面离开 /login
@Composable
fun LoginSheet(onDone: () -> Unit) {
    val context = LocalContext.current
    var handled by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    createLoginWebView(ctx) { header ->
                        if (!handled) {
                            handled = true
                            LoginStore.save(context, header)
                            onDone()
                        }
                    }
                },
            )
            // 顶部小悬浮提示：不挡中部二维码，也不拦截点击（无 clickable 不消费触摸）
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.95f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 44.dp),
            ) {
                Text(
                    "请截图登录二维码，在小红书APP中扫码登录",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createLoginWebView(ctx: android.content.Context, onDetected: (String) -> Unit): WebView {
    return WebView(ctx).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = false

            override fun onPageFinished(view: WebView, url: String) {
                if (url.contains("xiaohongshu.com") && !url.contains("/login")) {
                    val header = CookieManager.getInstance().getCookie("https://www.xiaohongshu.com/") ?: ""
                    if (header.contains("web_session=")) {
                        onDetected(header)
                    }
                }
            }
        }
        loadUrl("https://www.xiaohongshu.com/login")
    }
}
