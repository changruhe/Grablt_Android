package com.changruhe.grabit.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.changruhe.grabit.R
import com.changruhe.grabit.data.LoginStore

/// 登录 Tab 页面
@Composable
fun LoginScreen() {
    val context = LocalContext.current
    val view = LocalView.current
    var showLogin by remember { mutableStateOf(false) }
    var isLoggedIn by remember { mutableStateOf(LoginStore.cookies(context) != null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // 平台登录行：未登录显示品牌色按钮；已登录置灰 + 右侧注销（后续可在此下方追加抖音/快手）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    Haptics.medium(view)
                    showLogin = true
                },
                enabled = !isLoggedIn,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFFF2442),
                    contentColor = Color.White,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Icon(painterResource(R.drawable.ic_xhs_logo), contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isLoggedIn) "小红书已登录" else "登录小红书", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            if (isLoggedIn) {
                Text(
                    "注销",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable {
                        Haptics.light(view)
                        LoginStore.logout(context)
                        isLoggedIn = false
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "登录后下载图片时自动获取无水印原图",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showLogin) {
        LoginSheet(onDone = {
            showLogin = false
            isLoggedIn = LoginStore.cookies(context) != null
        })
    }
}

/// 登录弹窗：全屏 WebView，不遮挡二维码。登录成功 = 页面离开 /login
@Composable
fun LoginSheet(onDone: () -> Unit) {
    val context = LocalContext.current
    var handled by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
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
