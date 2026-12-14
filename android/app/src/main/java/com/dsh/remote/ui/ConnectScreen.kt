package com.dsh.remote.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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

/** 连接页：host / port / token / https，连接前先 ping 再校验 token。 */
@Composable
fun ConnectScreen(app: RemoteApp) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val saved = remember { prefs.load() }

    var host by rememberSaveable { mutableStateOf(saved.host) }
    var portText by rememberSaveable { mutableStateOf(saved.port.toString()) }
    var token by rememberSaveable { mutableStateOf(saved.token) }
    var useHttps by rememberSaveable { mutableStateOf(saved.https) }
    var tokenVisible by rememberSaveable { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val error = localError ?: app.connectError

    val scanQr = rememberQrScanner { raw ->
        val scanned = QrConnect.parse(raw)
        if (scanned == null) {
            localError = "二维码无效：不是 DSH 遥控连接码"
        } else {
            host = scanned.host
            portText = scanned.port.toString()
            token = scanned.token
            useHttps = scanned.https
            localError = null
            app.clearConnectError()
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Text("DSH 遥控", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "连接到运行 DSH 的电脑，查看并控制所有会话。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scanQr("扫描二维码") }) {
                    Text("扫码填入")
                }
                Text(
                    "扫描设置页的二维码，自动填入地址与 Token",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = host,
                onValueChange = {
                    host = it
                    localError = null
                    app.clearConnectError()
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
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { input ->
                        portText = input.filter { it.isDigit() }.take(5)
                        localError = null
                    },
                    label = { Text("端口") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.width(140.dp),
                )
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("HTTPS", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = useHttps, onCheckedChange = { useHttps = it })
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = token,
                onValueChange = {
                    token = it
                    localError = null
                    app.clearConnectError()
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

            if (error != null) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = error,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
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
                        app.clearConnectError()
                        val info = ConnectionInfo(
                            host = hostValue,
                            port = portValue,
                            token = token.trim(),
                            https = useHttps,
                        )
                        prefs.save(info)
                        app.connect(info)
                    }
                },
                enabled = !app.connecting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                if (app.connecting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("连接中…")
                } else {
                    Text("连接")
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                "提示：手机与电脑需在同一局域网；服务端用 http 时请关闭 HTTPS 开关。",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "默认端口 48765，Token 由 DSH 插件生成。",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}