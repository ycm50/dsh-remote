package com.dsh.remote.data

import android.content.Context
import com.dsh.remote.net.ConnectionInfo

/** host / port / token / https 四个连接参数，外加图片加载偏好与发送方式。 */
class Prefs private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): ConnectionInfo = ConnectionInfo(
        host = prefs.getString(KEY_HOST, "") ?: "",
        port = prefs.getInt(KEY_PORT, DEFAULT_PORT),
        token = prefs.getString(KEY_TOKEN, "") ?: "",
        https = prefs.getBoolean(KEY_HTTPS, false),
    )

    fun save(info: ConnectionInfo) {
        prefs.edit()
            .putString(KEY_HOST, info.host)
            .putInt(KEY_PORT, info.port)
            .putString(KEY_TOKEN, info.token)
            .putBoolean(KEY_HTTPS, info.https)
            .apply()
    }

    fun clearToken() {
        prefs.edit().remove(KEY_TOKEN).apply()
    }

    /** 仅在 Wi-Fi 下自动加载消息图片（默认关）。 */
    fun wifiOnlyImages(): Boolean = prefs.getBoolean(KEY_WIFI_ONLY_IMAGES, false)

    fun setWifiOnlyImages(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY_IMAGES, enabled).apply()
    }

    /** 发送方式：queue（排队等待，默认）或 steer（插入当前回合）。 */
    fun sendMode(): String {
        val value = prefs.getString(KEY_SEND_MODE, SEND_MODE_QUEUE) ?: SEND_MODE_QUEUE
        return if (value == SEND_MODE_STEER) SEND_MODE_STEER else SEND_MODE_QUEUE
    }

    fun setSendMode(mode: String) {
        val normalized = if (mode == SEND_MODE_STEER) SEND_MODE_STEER else SEND_MODE_QUEUE
        prefs.edit().putString(KEY_SEND_MODE, normalized).apply()
    }

    companion object {
        private const val FILE = "dsh_remote_prefs"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val KEY_HTTPS = "https"
        private const val KEY_WIFI_ONLY_IMAGES = "wifiOnlyImages"
        private const val KEY_SEND_MODE = "sendMode"

        const val DEFAULT_PORT = 48765

        /** 发消息的 mode：排队等待当前回合结束。 */
        const val SEND_MODE_QUEUE = "queue"
        /** 发消息的 mode：插入式，立即插进当前回合。 */
        const val SEND_MODE_STEER = "steer"

        fun get(context: Context): Prefs = Prefs(context)
    }
}
