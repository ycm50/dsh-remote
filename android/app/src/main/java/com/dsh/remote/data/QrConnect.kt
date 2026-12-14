package com.dsh.remote.data

import android.net.Uri
import com.dsh.remote.net.ConnectionInfo

/**
 * 解析 DSH 遥控二维码里的连接信息。
 * 支持两种格式：
 * - `dshremote://connect?host=H&port=P&token=T&https=0|1`
 * - `http(s)://H[:P]/?token=T`（插件设置页 / 控制台二维码使用的就是这种）
 */
object QrConnect {
    const val DEFAULT_PORT = 48765

    fun parse(raw: String): ConnectionInfo? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("dshremote://", ignoreCase = true)) {
            val uri = Uri.parse(text)
            val host = uri.getQueryParameter("host")?.trim().orEmpty()
            if (host.isEmpty()) return null
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: DEFAULT_PORT
            if (port !in 1..65535) return null
            val token = uri.getQueryParameter("token").orEmpty().trim()
            val https = uri.getQueryParameter("https").let { it == "1" || it.equals("true", ignoreCase = true) }
            return ConnectionInfo(host = host, port = port, token = token, https = https)
        }
        val uri = Uri.parse(text)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return null
        val https = scheme == "https"
        val port = if (uri.port in 1..65535) uri.port else if (https) 443 else 80
        var token = uri.getQueryParameter("token")?.trim().orEmpty()
        if (token.isEmpty()) {
            val fragment = uri.fragment.orEmpty()
            token = when {
                fragment.startsWith("token=") -> fragment.removePrefix("token=")
                else -> fragment
            }.trim()
        }
        return ConnectionInfo(host = host, port = port, token = token, https = https)
    }
}
