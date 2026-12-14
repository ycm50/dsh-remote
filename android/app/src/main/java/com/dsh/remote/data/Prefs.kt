package com.dsh.remote.data

import android.content.Context
import com.dsh.remote.net.ConnectionInfo

/** host / port / token / https 四个连接参数，外加图片加载偏好。 */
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

    companion object {
        private const val FILE = "dsh_remote_prefs"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val KEY_HTTPS = "https"
        private const val KEY_WIFI_ONLY_IMAGES = "wifiOnlyImages"

        const val DEFAULT_PORT = 48765

        fun get(context: Context): Prefs = Prefs(context)
    }
}
