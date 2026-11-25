package com.changruhe.grabit.ui

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChatBubble
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import com.changruhe.grabit.GrabViewModel
import com.changruhe.grabit.data.ExtractionResult
import com.changruhe.grabit.data.ItemState
import com.changruhe.grabit.data.MediaItem
import com.changruhe.grabit.data.MediaKind
import com.changruhe.grabit.data.Platform

@Composable
fun HomeScreen(vm: GrabViewModel) {
    val focusManager = LocalFocusManager.current
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current
    val colorScheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 16.dp, bottom = 40.dp),
    ) {
        Header()
        Spacer(Modifier.height(20.dp))

        OutlinedTextField(
            value = vm.text,
            onValueChange = { vm.text = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("粘贴小红书 / 抖音 / 微博 / 快手的分享文案或链接…") },
            minLines = 3,
            maxLines = 6,
            shape = RoundedCornerShape(22.dp),
        )
        Spacer(Modifier.height(14.dp))

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = {
                Haptics.light(view)
                vm.text = ""
                vm.clearResults()
                vm.cache.clear()
            }) {
                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("清空")
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    Haptics.medium(view)
                    focusManager.clearFocus()
                    if (vm.text.isBlank()) {
                        clipboard.getText()?.text?.let { vm.text = it }
                    }
                    vm.extractAndSave()
                },
                enabled = !vm.isExtracting,
            ) {
                if (vm.isExtracting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colorScheme.onPrimary)
                } else {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text("粘贴并识别")
            }
        }

        // 登录入口
        LoginRow()
        vm.statusMessage?.let { status ->
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                if (vm.isExtracting) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = Color(0xFF34C759), modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(status, style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
            }
        }

        for (result in vm.results) {
            Spacer(Modifier.height(16.dp))
            ResultCard(result = result, vm = vm)
        }

        if (vm.results.isEmpty() && !vm.isExtracting) {
            Spacer(Modifier.height(16.dp))
            HintCard()
        }
    }

    vm.errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { vm.errorMessage = null },
            confirmButton = { TextButton(onClick = { vm.errorMessage = null }) { Text("好") } },
            title = { Text("提示") },
            text = { Text(message) },
        )
    }
}

@Composable
private fun Header() {
    val colorScheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.CloudDownload, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text("取片", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = colorScheme.onBackground)
        Text("小红书 · 抖音 · 微博 · 快手 一键保存", style = MaterialTheme.typography.bodyMedium, color = colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HintCard() {
    val colorScheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("怎么用", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "1. 在小红书、抖音、微博或快手里点「分享 → 复制链接」\n2. 回到这里点「粘贴并识别」\n3. 视频、图片、Live Photo 会自动存入相册",
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun platformColor(platform: Platform): Color = when (platform) {
    Platform.XHS -> XhsRed.copy(alpha = 0.18f)
    Platform.DOUYIN -> DouyinCyan.copy(alpha = 0.22f)
    Platform.WEIBO -> WeiboRed.copy(alpha = 0.16f)
    Platform.KUAISHOU -> KuaishouOrange.copy(alpha = 0.18f)
}

@Composable
private fun Chip(text: String, container: Color) {
    Surface(color = container, shape = RoundedCornerShape(50)) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun RemoteImage(url: String?, modifier: Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = url) {
        value = url?.let { ImageLoader.load(it)?.asImageBitmap() }
    }
    Box(modifier = modifier.clip(RoundedCornerShape(14.dp)).background(colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bitmap = bmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Image, contentDescription = null, tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun ResultCard(result: ExtractionResult, vm: GrabViewModel) {
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val view = LocalView.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                RemoteImage(url = result.coverUrl, modifier = Modifier.size(64.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        result.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip(result.platform.label, platformColor(result.platform))
                        Chip(result.kindSummary, colorScheme.surfaceContainerHighest)
                    }
                    result.author?.takeIf { it.isNotEmpty() }?.let {
                        Spacer(Modifier.height(2.dp))
                        Text("@$it", style = MaterialTheme.typography.labelMedium, color = colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = {
                    Haptics.light(view)
                    vm.removeResult(result.id)
                }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除", tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }

            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                result.items.forEachIndexed { index, item ->
                    MediaRow(index = index, total = result.items.size, item = item, onRetry = { vm.retry(result.id, item.id) })
                }
            }

            if (result.isComplete) {
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                    Haptics.light(view)
                    openGallery(context)
                }) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("打开相册")
                    }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = {
                        Haptics.light(view)
                        openWeChat(context)
                    }) {
                        Icon(Icons.Outlined.ChatBubble, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("打开微信")
                    }
                }
            }
        }
    }
}

@Composable
private fun kindIcon(kind: MediaKind) = when (kind) {
    MediaKind.VIDEO -> Icons.Outlined.Movie
    MediaKind.IMAGE -> Icons.Outlined.Image
    MediaKind.LIVE -> Icons.Outlined.MotionPhotosOn
}

@Composable
private fun MediaRow(index: Int, total: Int, item: MediaItem, onRetry: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val view = LocalView.current
    val label = if (total > 1) "${item.kind.label} ${index + 1}" else item.kind.label
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colorScheme.surfaceContainerHighest.copy(alpha = 0.6f))
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(kindIcon(item.kind), contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            val w = item.width
            val h = item.height
            if (w != null && h != null) {
                Spacer(Modifier.width(6.dp))
                Text("$w×$h", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            when (val state = item.state) {
                is ItemState.Saved -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = Color(0xFF34C759), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("已存入相册", style = MaterialTheme.typography.labelMedium, color = Color(0xFF34C759))
                }
                is ItemState.Failed -> FilledTonalButton(onClick = {
                    Haptics.light(view)
                    onRetry()
                }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
                    Text("重试", style = MaterialTheme.typography.labelMedium)
                }
                else -> {}
            }
        }
        when (val state = item.state) {
            is ItemState.Waiting -> {
                Spacer(Modifier.height(4.dp))
                Text("排队中…", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
            }
            is ItemState.Downloading -> {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { state.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(2.dp))
                Text("下载中 ${(state.progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
            }
            is ItemState.Saving -> {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("存入相册…", style = MaterialTheme.typography.labelSmall, color = colorScheme.onSurfaceVariant)
                }
            }
            is ItemState.Failed -> {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(state.message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            is ItemState.Saved -> {}
        }
    }
}

private fun openGallery(context: android.content.Context) {
    val intents = listOf(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY),
        Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI),
    )
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
    Toast.makeText(context, "未找到相册应用", Toast.LENGTH_SHORT).show()
}

private fun openWeChat(context: android.content.Context) {
    val intent = context.packageManager.getLaunchIntentForPackage("com.tencent.mm")
    if (intent != null) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } else {
        Toast.makeText(context, "未安装微信", Toast.LENGTH_SHORT).show()
    }
}
