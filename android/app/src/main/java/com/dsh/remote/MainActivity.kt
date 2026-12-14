package com.dsh.remote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.dsh.remote.data.RemoteApp
import com.dsh.remote.ui.ChatScreen
import com.dsh.remote.ui.ConnectScreen
import com.dsh.remote.ui.DshRemoteTheme
import com.dsh.remote.ui.SessionListScreen
import com.dsh.remote.ui.SettingsScreen

/**
 * 唯一 Activity。不用 Navigation 库：靠 RemoteApp 的 showSettings / connected / currentSession 状态切换页面。
 * 设置页优先（断开或重连期间仍留在设置页）；聊天页返回 -> 关闭当前会话；列表页返回 -> finish 退出应用。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 图片磁盘缓存（tmp/graphs）与「仅 Wi-Fi」判断需要应用上下文。
        RemoteApp.bind(applicationContext)
        setContent {
            DshRemoteTheme {
                val connected = RemoteApp.connected
                val current = RemoteApp.currentSession
                when {
                    RemoteApp.showSettings -> SettingsScreen(
                        app = RemoteApp,
                        onClose = { RemoteApp.closeSettings() },
                    )

                    !connected -> ConnectScreen(RemoteApp)
                    current == null -> SessionListScreen(RemoteApp, onExit = { finish() })
                    else -> ChatScreen(RemoteApp)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到前台时重新读取偏好（发送方式 / 仅 Wi-Fi 图片），确保不会因进程重启被重置。
        RemoteApp.bind(applicationContext)
    }

    override fun onDestroy() {
        if (isFinishing) RemoteApp.disconnect()
        super.onDestroy()
    }
}