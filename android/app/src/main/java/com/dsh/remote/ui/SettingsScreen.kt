package com.dsh.remote.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.dsh.remote.data.Prefs
import com.dsh.remote.data.QrConnect
import com.dsh.remote.data.RemoteApp
import com.dsh.remote.net.ConnectionInfo
import java.util.Locale

/**
 * 全屏设置页：连接参数 / 图片缓存 / 关于，从会话列表右上角「设置」进入。
 * 保存并重连会写 Prefs 后 disconnect + connect，断开或重连期间页面保持不变。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: RemoteApp, onClose: () -> Unit) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val saved = remember { prefs.load() }

    var host by rememberSaveable { mutableStateOf(saved.host) }
    var portText by rememberSaveable { mutableStateOf(saved.port.toString()) }
    var token by rememberSaveable { mutableStateOf(saved.token) }
    var useHttps by rememberSaveable { mutableStateOf(saved.https) }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var scanNotice by remember { mutableStateOf<String?>(null) }

    val scanQr = rememberQrScanner { raw ->
        val scanned = QrConnect.parse(raw)
        if (scanned == null) {
            scanNotice = null
            localError = "二维码无效：不是 DSH 遥控连接码"
        } else {
            host = scanned.host
            portText = scanned.port.toString()
            token = scanned.token
            useHttps = scanned.https
            localError = null
            scanNotice = "已识别二维码：" + scanned.host + ":" + scanned.port.toString() + "，点「保存并重连」生效"
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val notice = app.notice
    LaunchedEffect(notice) {
        val message = app.takeNotice() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
    }
    LaunchedEffect(Unit) {
        app.refreshImageCacheStats()
        app.refreshTranslationCacheStats()
        app.refreshSessionCacheStats()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    TextButton(onClick = onClose) {
                        Text("返回")
                    }
                },
                title = { Text("设置", style = MaterialTheme.typography.titleLarge) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("连接")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { scanQr("扫描二维码") }) {
                    Text("扫码填入")
                }
            }
            val scannedText = scanNotice
            if (scannedText != null) {
                Text(
                    text = scannedText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            OutlinedTextField(
                value = host,
                onValueChange = {
                    host = it
                    localError = null
                },
                label = { Text("主机 / IP") },
                placeholder = { Text("192.168.1.10") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { input -> portText = input.filter { it.isDigit() }.take(5) },
                    label = { Text("端口") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.width(130.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("HTTPS", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = useHttps, onCheckedChange = { useHttps = it })
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = token,
                onValueChange = {
                    token = it
                    localError = null
                },
                label = { Text("访问 Token") },
                singleLine = true,
                visualTransformation = if (tokenVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                trailingIcon = {
                    TextButton(onClick = { tokenVisible = !tokenVisible }) {
                        Text(
                            text = if (tokenVisible) "隐藏" else "显示",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            InfoRow("当前状态", connectionStatus(app))
            InfoRow("控制地址", app.connection?.baseUrl?.takeIf { it.isNotBlank() } ?: "（未连接）")

            val errorText = localError
            if (errorText != null) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = errorText,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        val portValue = portText.trim().toIntOrNull()
                        val hostValue = host.trim()
                        val problem = when {
                            hostValue.isEmpty() -> "请填写主机地址或 IP"
                            portValue == null || portValue !in 1..65535 -> "端口需为 1-65535 之间的数字"
                            else -> null
                        }
                        if (problem != null) {
                            localError = problem
                        } else if (portValue != null) {
                            localError = null
                            val info = ConnectionInfo(
                                host = hostValue,
                                port = portValue,
                                token = token.trim(),
                                https = useHttps,
                            )
                            prefs.save(info)
                            app.reconnect(info)
                        }
                    },
                    enabled = !app.connecting,
                ) {
                    if (app.connecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("连接中…")
                    } else {
                        Text("保存并重连")
                    }
                }
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = { app.disconnect() },
                    enabled = app.connected || app.connecting,
                ) {
                    Text("断开")
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))

            SectionTitle("发送方式")
            SendModeOption(
                title = "队列等待（queue）",
                selected = app.sendMode == Prefs.SEND_MODE_QUEUE,
                onSelect = { app.updateSendMode(Prefs.SEND_MODE_QUEUE) },
            )
            SendModeOption(
                title = "插入式（steer）",
                selected = app.sendMode == Prefs.SEND_MODE_STEER,
                onSelect = { app.updateSendMode(Prefs.SEND_MODE_STEER) },
            )
            Text(
                text = "排队：等当前回合结束后再处理；插入：立即插入当前回合",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 14.dp))

            SectionTitle("翻译")
            SendModeOption(
                title = "关闭",
                selected = app.translateProvider == Prefs.TRANSLATE_OFF,
                onSelect = { app.updateTranslateProvider(Prefs.TRANSLATE_OFF) },
            )
            SendModeOption(
                title = "Bing 翻译",
                selected = app.translateProvider == Prefs.TRANSLATE_BING,
                onSelect = { app.updateTranslateProvider(Prefs.TRANSLATE_BING) },
            )
            SendModeOption(
                title = "Google 翻译",
                selected = app.translateProvider == Prefs.TRANSLATE_GOOGLE,
                onSelect = { app.updateTranslateProvider(Prefs.TRANSLATE_GOOGLE) },
            )
            Text(
                text = "开启后自动把 run_code 的标题（description）和「思考」内容翻译成中文；需要手机能访问所选翻译服务，按引擎分别缓存，切换引擎会重新翻译。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
            Spacer(Modifier.height(4.dp))
            InfoRow(
                label = "翻译缓存",
                value = formatCacheSize(app.translationCacheBytes) + " · " + app.translationCacheCount.toString() + " 条",
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { app.clearTranslationCache() }) {
                    Text("清空翻译缓存")
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "内部存储 tmp/translate，已有译文优先复用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))

            SectionTitle("图片")
            InfoRow(
                label = "缓存占用",
                value = formatCacheSize(app.imageCacheBytes) + " · " + app.imageCacheCount.toString() + " 张",
            )
            InfoRow("缓存位置", "应用内部存储 tmp/graphs")
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { app.clearImageCache() }) {
                    Text("清空图片缓存")
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "删除磁盘文件并清空内存缓存",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("仅在 Wi-Fi 下加载图片", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "开启后在移动网络下只显示占位，点一下缩略图仍可手动加载。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = app.wifiOnlyImages,
                    onCheckedChange = { app.updateWifiOnlyImages(it) },
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))

            SectionTitle("会话缓存")
            InfoRow(
                label = "缓存占用",
                value = formatCacheSize(app.sessionCacheBytes) + " · " + app.sessionCacheCount.toString() + " 个会话",
            )
            InfoRow("缓存位置", "应用内部存储 tmp/sessions")
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = { app.clearMissingSessionCaches() },
                enabled = !app.sessionCacheClearing,
            ) {
                Text(if (app.sessionCacheClearing) "正在清理…" else "清除服务端不存在的会话文件")
            }
            Text(
                text = "按服务端当前会话列表（含归档、未分组）清理；拉取列表失败时不会删除任何文件。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 14.dp))

            SectionTitle("关于")
            val versionName = remember { appVersion(context) }
            InfoRow("应用版本", versionName)
            InfoRow("桥梁地址", "由 DSH 插件在电脑上启动的 HTTP 服务，默认端口 48765；手机与电脑需在同一局域网。")
            InfoRow("GitHub", "https://github.com/ycm50/dsh-remote")
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
}

/** 「发送方式」单选行：点整行即切换，切换后立刻写 Prefs。 */
@Composable
private fun SendModeOption(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(4.dp))
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 76.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 连接状态一句话：连接中 / 已连接（服务端版本）/ 未连接（原因）。 */
private fun connectionStatus(app: RemoteApp): String {
    if (app.connecting) return "连接中…"
    if (!app.connected) {
        val error = app.connectError
        return if (error.isNullOrBlank()) "未连接" else "未连接：" + error
    }
    val version = app.serverVersion.trim()
    return if (version.isEmpty()) {
        "已连接"
    } else {
        "已连接 · " + app.serverName + " v" + version
    }
}

private fun formatCacheSize(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> bytes.toString() + " B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Suppress("DEPRECATION")
private fun appVersion(context: Context): String = try {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    info.versionName ?: "未知"
} catch (e: Exception) {
    "未知"
}
