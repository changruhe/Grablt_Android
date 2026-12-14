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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.TextStyle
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
    var showChangelog by remember { mutableStateOf(false) }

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
        // 页面底部：版本号 + 更新日志入口
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 20.dp),
        ) {
            Text(
                "当前版本：V${versionName(context)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "更新日志",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable {
                    Haptics.light(view)
                    showChangelog = true
                },
            )
        }
    }

    if (showLogin) {
        LoginSheet(onDone = {
            showLogin = false
            isLoggedIn = LoginStore.cookies(context) != null
        })
    }

    if (showChangelog) {
        AlertDialog(
            onDismissRequest = { showChangelog = false },
            title = { Text("更新日志") },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    for (entry in changelogEntries) {
                        Text(
                            "V${entry.version}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                        for (note in entry.notes) {
                            Text(
                                "· $note",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    Haptics.light(view)
                    showChangelog = false
                }) { Text("关闭") }
            },
        )
    }
}

private data class ChangelogEntry(val version: String, val notes: List<String>)

/** 更新日志（新版本在前） */
private val changelogEntries = listOf(
    ChangelogEntry("1.1.4", listOf(
        "修复小红书 xhslink.com 短链接无法识别的问题",
    )),
    ChangelogEntry("1.1.3", listOf(
        "修复 HDR 笔记下载后相册不显示 HDR 效果",
        "HDR 强度调整为适中（3.5）",
    )),
    ChangelogEntry("1.1.2", listOf(
        "小红书实况照片兼容 OPPO 相册识别",
        "修复抖音图文链接无法解析作品 ID",
        "抖音图集支持 Live Photo 实况下载",
    )),
    ChangelogEntry("1.1.1", listOf(
        "登录页新增二维码截图提示",
        "修复 HDR 实况照片解析闪退",
        "实况照片封面改用笔记原图，更清晰",
    )),
    ChangelogEntry("1.1.0", listOf(
        "底部导航改为「取片 / 设置」，登录移入设置页",
        "修复结果卡封面图缺失",
        "修复小红书部分笔记请求被风控",
    )),
    ChangelogEntry("1.0.7", listOf(
        "小红书改用桌面版图源，图片无水印全分辨率",
        "全部按钮支持马达震动反馈",
    )),
    ChangelogEntry("1.0.6", listOf(
        "结果列表显示实际下载分辨率",
    )),
    ChangelogEntry("1.0.5", listOf(
        "修复小红书图片下载为 240×320 占位小图",
    )),
    ChangelogEntry("1.0.4", listOf(
        "新增快手视频 / 图片下载",
    )),
    ChangelogEntry("1.0.3", listOf(
        "支持微博短视频（fid 链接）解析",
    )),
    ChangelogEntry("1.0.2", listOf(
        "解析稳定性与兼容性修复",
    )),
    ChangelogEntry("1.0.1", listOf(
        "稳定性修复",
    )),
    ChangelogEntry("1.0.0", listOf(
        "首个版本：小红书 / 抖音 / 微博 视频与图片下载",
    )),
)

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
