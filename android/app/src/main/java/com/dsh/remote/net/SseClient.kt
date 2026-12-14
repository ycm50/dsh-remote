package com.dsh.remote.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * GET /api/events 的 SSE 客户端。
 *
 * 背景线程读取 text/event-stream，逐帧回调 (event, data)；断线后按 1s / 2s / 5s / 10s
 * 退避重连（上限 10s）。所有回调都切到主线程执行。关闭后实例不可复用。
 */
class SseClient(
    private val info: ConnectionInfo,
    private val mainScope: CoroutineScope,
) {

    interface Listener {
        /** 连接建立。reconnected=true 表示这是断线后的重连（调用方应重拉数据）。 */
        fun onOpen(reconnected: Boolean)

        /** 收到一帧，data 是原始 JSON 文本（可能为空字符串）。 */
        fun onEvent(event: String, data: String)

        /** 连接断开，reason 是给人看的原因。 */
        fun onDisconnected(reason: String)

        /** 即将在 delayMs 毫秒后发起第 attempt 次重连尝试。 */
        fun onReconnecting(attempt: Int, delayMs: Long)
    }

    var listener: Listener? = null

    private val parentJob = SupervisorJob()
    private val ioScope = CoroutineScope(parentJob + Dispatchers.IO)
    private var loopJob: Job? = null

    @Volatile
    private var closed = false

    @Volatile
    private var connection: HttpURLConnection? = null

    private var everConnected = false

    fun start() {
        if (closed || loopJob != null) return
        loopJob = ioScope.launch { runLoop() }
    }

    fun close() {
        closed = true
        val current = connection
        connection = null
        if (current != null) {
            try {
                current.disconnect()
            } catch (e: Exception) {
                // 关闭时的异常无需上报
            }
        }
        loopJob?.cancel()
        loopJob = null
        parentJob.cancel()
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (!closed) {
            var opened = false
            try {
                opened = openAndRead()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) dispatchDisconnect(friendlyReason(e))
            }
            if (closed) break
            if (opened) attempt = 0
            attempt += 1
            val waitMs = backoffMs(attempt)
            dispatch { listener?.onReconnecting(attempt, waitMs) }
            try {
                delay(waitMs)
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    /** 建立一次连接并读到流结束；正常读到 EOF 返回 true。 */
    private suspend fun openAndRead(): Boolean {
        val url = try {
            URL(info.baseUrl + "/api/events")
        } catch (e: IOException) {
            throw IOException("事件流地址不合法")
        }
        val conn = url.openConnection() as HttpURLConnection
        connection = conn
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("Cache-Control", "no-cache")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (info.token.isNotEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + info.token)
            }
            val code = conn.responseCode
            if (code == 401 || code == 403) throw SseAuthException()
            if (code !in 200..299) throw IOException("事件流被拒绝：HTTP " + code.toString())
            val reconnected = everConnected
            everConnected = true
            dispatch { listener?.onOpen(reconnected) }
            val reader = conn.inputStream.bufferedReader(Charsets.UTF_8)
            try {
                readFrames(reader)
            } finally {
                try {
                    reader.close()
                } catch (e: IOException) {
                    // 忽略关闭异常
                }
            }
            dispatchDisconnect("事件流已断开")
            return true
        } finally {
            if (connection === conn) connection = null
            try {
                conn.disconnect()
            } catch (e: Exception) {
                // 忽略
            }
        }
    }

    /** 逐行解析 event: / data: 帧，空行表示一帧结束。 */
    private fun readFrames(reader: BufferedReader) {
        var eventName: String? = null
        val data = StringBuilder()
        var hasData = false
        while (!closed) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) {
                if (hasData) {
                    val name = eventName ?: "message"
                    val payload = data.toString()
                    dispatch { listener?.onEvent(name, payload) }
                }
                eventName = null
                data.setLength(0)
                hasData = false
                continue
            }
            if (line.startsWith(":")) continue
            val separator = line.indexOf(":")
            val field: String
            val value: String
            if (separator < 0) {
                field = line
                value = ""
            } else {
                field = line.substring(0, separator)
                var rest = line.substring(separator + 1)
                if (rest.startsWith(" ")) rest = rest.substring(1)
                value = rest
            }
            when (field) {
                "event" -> eventName = value
                "data" -> {
                    if (hasData) data.append(LINE_FEED)
                    data.append(value)
                    hasData = true
                }
                else -> {
                    // id / retry / 未知字段忽略
                }
            }
        }
    }

    private fun dispatch(block: () -> Unit) {
        if (closed) return
        mainScope.launch { if (!closed) block() }
    }

    private fun dispatchDisconnect(reason: String) {
        dispatch { listener?.onDisconnected(reason) }
    }

    private fun friendlyReason(error: Exception): String = when (error) {
        is SseAuthException -> "Token 无效，实时连接被拒绝"
        is UnknownHostException -> "无法解析服务器地址"
        is ConnectException -> "无法连接实时事件流"
        is SocketTimeoutException -> "实时事件流超时"
        else -> error.message ?: error.javaClass.simpleName
    }

    private fun backoffMs(attempt: Int): Long = when (attempt) {
        1 -> 1000L
        2 -> 2000L
        3 -> 5000L
        else -> 10000L
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10000
        private const val READ_TIMEOUT_MS = 60000
        private const val USER_AGENT = "DshRemote/1.0 (Android); SSE 1"
        private const val LINE_FEED = "\n"
    }
}

private class SseAuthException : IOException("unauthorized")
