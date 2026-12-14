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

/**
 * 唯一 Activity。不用 Navigation 库：靠 RemoteApp 的 connected / currentSession 状态切换页面。
 * 聊天页返回 -> 关闭当前会话；列表页返回 -> finish 退出应用。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DshRemoteTheme {
                val connected = RemoteApp.connected
                val current = RemoteApp.currentSession
                when {
                    !connected -> ConnectScreen(RemoteApp)
                    current == null -> SessionListScreen(RemoteApp, onExit = { finish() })
                    else -> ChatScreen(RemoteApp)
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) RemoteApp.disconnect()
        super.onDestroy()
    }
}
