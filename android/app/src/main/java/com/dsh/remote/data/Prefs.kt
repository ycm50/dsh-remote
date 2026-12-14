package com.dsh.remote.data

import android.content.Context
import com.dsh.remote.net.ConnectionInfo

/** host / port / token / https 四个连接参数的 SharedPreferences 封装。 */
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

    companion object {
        private const val FILE = "dsh_remote_prefs"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val KEY_HTTPS = "https"

        const val DEFAULT_PORT = 48765

        fun get(context: Context): Prefs = Prefs(context)
    }
}
