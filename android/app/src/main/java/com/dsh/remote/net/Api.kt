package com.dsh.remote.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.dsh.remote.data.DeliverableFile
import com.dsh.remote.data.Message
import com.dsh.remote.data.MessageImage
import com.dsh.remote.data.MessagesPage
import com.dsh.remote.data.PendingAttachment
import com.dsh.remote.data.Session
import com.dsh.remote.data.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException

/** 连接参数，baseUrl 由 host / port / https 拼出。 */
data class ConnectionInfo(
    val host: String = "",
    val port: Int = 48765,
    val token: String = "",
    val https: Boolean = false,
) {
    val baseUrl: String
        get() {
            val raw = host.trim()
            if (raw.isEmpty() || port !in 1..65535) return ""
            val hostPart = if (raw.contains(":") && !raw.startsWith("[")) "[" + raw + "]" else raw
            val scheme = if (https) "https://" else "http://"
            return scheme + hostPart + ":" + port.toString()
        }
}

/**
 * 统一的接口异常。
 * code 为 HTTP 状态码，0 表示网络层失败（没拿到响应）。
 */
class ApiException(
    val code: Int,
    override val message: String,
    val kind: Kind = Kind.OTHER,
) : Exception(message) {

    enum class Kind {
        /** DNS / 连接被拒 / 超时等，属于网络不通。 */
        NETWORK,
        /** 401 / 403，token 无效。 */
        UNAUTHORIZED,
        /** 404，资源不存在。 */
        NOT_FOUND,
        /** 其它错误。 */
        OTHER,
    }
}

/** GET /api/ping 的返回（无需鉴权）。 */
data class PingInfo(
    val name: String = "",
    val protocol: Int = 1,
    val version: String = "",
    val authRequired: Boolean = true,
    val time: Long = 0L,
)

/** GET /api/info 的返回（需要鉴权）。 */
data class ServerInfo(
    val name: String = "",
    val protocol: Int = 1,
    val version: String = "",
    val host: String = "",
    val port: Int = 0,
)

/**
 * DSH 远程控制 REST 客户端。
 * 所有请求都在 Dispatchers.IO 上执行，统一带 Authorization: Bearer <token>。
 */
class Api(val info: ConnectionInfo) {

    suspend fun ping(): PingInfo {
        val json = request(method = "GET", path = "/api/ping", auth = false)
        return PingInfo(
            name = json.optString("name"),
            protocol = json.optInt("protocol", 1),
            version = json.optString("version"),
            authRequired = json.optBoolean("authRequired", true),
            time = json.optLong("time", 0L),
        )
    }

    suspend fun info(): ServerInfo {
        val json = request(method = "GET", path = "/api/info")
        return ServerInfo(
            name = json.optString("name"),
            protocol = json.optInt("protocol", 1),
            version = json.optString("version"),
            host = json.optString("host"),
            port = json.optInt("port", 0),
        )
    }

    /**
     * archived=false 时服务端默认只返回未归档会话；archived=true 返回全部（含 archived 标记）。
     * all=true 时同时包含未归入工作区的会话（清理失效缓存时需要全量 id）。
     */
    suspend fun sessions(archived: Boolean = false, all: Boolean = false): List<Session> {
        val params = ArrayList<String>(2)
        if (archived) params.add("archived=1")
        if (all) params.add("all=1")
        val path = if (params.isEmpty()) "/api/sessions" else "/api/sessions?" + params.joinToString("&")
        return Session.fromRoot(request(method = "GET", path = path))
    }

    /** GET /api/workspaces，服务端按 registry 顺序返回。 */
    suspend fun workspaces(): List<Workspace> =
        Workspace.fromRoot(request(method = "GET", path = "/api/workspaces"))

    suspend fun session(id: String): Session {
        val json = request(method = "GET", path = "/api/sessions/" + segment(id))
        return Session.fromJson(json.optJSONObject("session") ?: JSONObject())
    }

    suspend fun messages(id: String, limit: Int = 60, before: Long? = null): MessagesPage {
        val path = StringBuilder()
            .append("/api/sessions/")
            .append(segment(id))
            .append("/messages?limit=")
            .append(limit.toString())
        if (before != null && before > 0L) {
            path.append("&before=").append(before.toString())
        }
        val json = request(method = "GET", path = path.toString())
        val array = json.optJSONArray("messages")
        val list = ArrayList<Message>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                list.add(Message.fromJson(item))
            }
        }
        list.sortBy { it.seq }
        return MessagesPage(
            messages = list,
            hasMore = json.optBoolean("hasMore", false),
            cursor = json.optLong("cursor", 0L),
        )
    }

    /** GET /api/sessions/{id}/session-file：原始 DSH 会话文件（session.v4.jsonl.zstd 字节）。 */
    suspend fun sessionFile(id: String): ByteArray =
        rawRequest("/api/sessions/" + segment(id) + "/session-file")

    /**
     * GET /api/sessions/{id}/session-events?after=seq：缓存缺失的原始 DSH 事件，
     * 返回 {events:[...], cursor, hasMore}。用于点进会话时的增量同步。
     */
    suspend fun sessionEvents(id: String, after: Long, limit: Int = 2000): JSONObject {
        val path = "/api/sessions/" + segment(id) + "/session-events?after=" + after.toString() +
            "&limit=" + limit.toString()
        return request(method = "GET", path = path)
    }

    /**
     * 发送消息。text 可为空，只要 images / files 之一非空即可。
     * base64 字符串直接放进 JSONObject，由 org.json 负责转义（base64 本身只含 A-Za-z0-9+/=）。
     */
    suspend fun sendMessage(
        id: String,
        text: String,
        mode: String = "queue",
        images: List<PendingAttachment> = emptyList(),
        files: List<PendingAttachment> = emptyList(),
    ) {
        val body = JSONObject().put("text", text)
        if (mode.isNotEmpty()) body.put("mode", mode)
        if (images.isNotEmpty()) {
            val array = JSONArray()
            for (item in images) {
                array.put(
                    JSONObject()
                        .put("name", item.name)
                        .put("mediaType", item.mediaType)
                        .put("data", item.base64)
                )
            }
            body.put("images", array)
        }
        if (files.isNotEmpty()) {
            val array = JSONArray()
            for (item in files) {
                array.put(
                    JSONObject()
                        .put("name", item.name)
                        .put("data", item.base64)
                )
            }
            body.put("files", array)
        }
        request(method = "POST", path = "/api/sessions/" + segment(id) + "/messages", body = body)
    }

    suspend fun cancel(id: String) {
        request(method = "POST", path = "/api/sessions/" + segment(id) + "/cancel")
    }

    suspend fun rename(id: String, title: String) {
        val body = JSONObject().put("title", title)
        request(method = "POST", path = "/api/sessions/" + segment(id) + "/rename", body = body)
    }

    suspend fun createSession(
        workspaceId: String? = null,
        cwd: String? = null,
        agentPreset: String? = null,
    ): Session {
        val body = JSONObject()
        if (!workspaceId.isNullOrBlank()) body.put("workspaceId", workspaceId)
        if (!cwd.isNullOrBlank()) body.put("cwd", cwd)
        if (!agentPreset.isNullOrBlank()) body.put("agentPreset", agentPreset)
        val json = request(method = "POST", path = "/api/sessions", body = body)
        return Session.fromJson(json.optJSONObject("session") ?: JSONObject())
    }

    suspend fun archiveSession(id: String, stopActivity: Boolean = true) {
        val body = JSONObject().put("stopActivity", stopActivity)
        request(method = "POST", path = "/api/sessions/" + segment(id) + "/archive", body = body)
    }

    suspend fun unarchiveSession(id: String) {
        request(method = "POST", path = "/api/sessions/" + segment(id) + "/unarchive")
    }

    /**
     * GET /api/sessions/{id}/deliverables：该会话 present 过的交付文件，
     * 服务端按 path 去重并倒序（最新的在前）。
     */
    suspend fun deliverables(id: String): List<DeliverableFile> {
        val json = request(method = "GET", path = "/api/sessions/" + segment(id) + "/deliverables")
        return DeliverableFile.fromArray(json.optJSONArray("files"))
    }

    /**
     * GET /api/sessions/{id}/file?path=…：取交付文件原始字节（二进制，不走 JSON）。
     * 不属于该会话交付文件的路径服务端返回 403，文件已被移动返回 404。
     */
    suspend fun deliverableBytes(id: String, filePath: String): ByteArray {
        if (filePath.isEmpty()) throw ApiException(-1, "文件路径为空", ApiException.Kind.OTHER)
        val path = "/api/sessions/" + segment(id) + "/file?path=" + segment(filePath)
        return rawRequest(path)
    }

    /**
     * POST /api/sessions/{id}/image，只取回图片字节（调用方负责解码与按需落盘）。
     * 服务端返回 {mediaType, data}，data 为 base64；data 为空、base64 非法都抛 ApiException。
     */
    suspend fun imageBytes(id: String, ref: MessageImage): ByteArray = withContext(Dispatchers.IO) {
        if (ref.id.isEmpty()) throw ApiException(-1, "图片引用为空", ApiException.Kind.OTHER)
        val body = JSONObject()
            .put("id", ref.id)
            .put("mediaType", ref.requestMediaType)
            .put("bytes", ref.bytes)
            .put("width", ref.width)
            .put("height", ref.height)
        if (ref.name.isNotEmpty()) body.put("name", ref.name)
        val json = request(method = "POST", path = "/api/sessions/" + segment(id) + "/image", body = body)
        val data = json.optString("data")
        if (data.isEmpty()) throw ApiException(-1, "服务器没有返回图片数据", ApiException.Kind.OTHER)
        val bytes = try {
            Base64.decode(data, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw ApiException(-1, "图片数据不是合法的 base64", ApiException.Kind.OTHER)
        }
        if (bytes.isEmpty()) throw ApiException(-1, "图片数据为空", ApiException.Kind.OTHER)
        bytes
    }

    /** 取回并解码成 Bitmap；失败抛 ApiException。 */
    suspend fun image(id: String, ref: MessageImage): Bitmap {
        val bytes = imageBytes(id, ref)
        return decodeImageBytes(bytes)
            ?: throw ApiException(-1, "图片格式无法识别", ApiException.Kind.OTHER)
    }

    /** SSE 事件流地址；鉴权用 Authorization 头，不把 token 拼进 query。 */
    fun eventsUrl(): String = if (info.baseUrl.isEmpty()) "" else info.baseUrl + "/api/events"


    private suspend fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = true,
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = body?.toString()?.toByteArray(Charsets.UTF_8)
        val url = try {
            URL(info.baseUrl + path)
        } catch (e: IOException) {
            throw ApiException(0, "地址不合法：" + info.baseUrl, ApiException.Kind.NETWORK)
        }
        val conn = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw networkFailure(e)
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (auth) conn.setRequestProperty("Authorization", "Bearer " + info.token)
            if (payload != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw errorFor(code, text)
            parseObject(text)
        } catch (e: IOException) {
            throw networkFailure(e)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 下载二进制内容：只接受 2xx，错误体按 JSON 解析成中文提示；
     * 结果超过 MAX_DOWNLOAD_BYTES 直接中止，避免一次把内存吃满。
     */
    private suspend fun rawRequest(path: String): ByteArray = withContext(Dispatchers.IO) {
        val url = try {
            URL(info.baseUrl + path)
        } catch (e: IOException) {
            throw ApiException(0, "地址不合法：" + info.baseUrl, ApiException.Kind.NETWORK)
        }
        val conn = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw networkFailure(e)
        }
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Authorization", "Bearer " + info.token)
            val code = conn.responseCode
            if (code !in 200..299) {
                val text = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                throw errorFor(code, text)
            }
            val declared = conn.contentLengthLong
            if (declared > MAX_DOWNLOAD_BYTES) {
                throw ApiException(-1, "文件太大（" + declared.toString() + " 字节），无法下载", ApiException.Kind.OTHER)
            }
            val initial = if (declared in 1L..MAX_DOWNLOAD_BYTES) declared.toInt() else 32 * 1024
            val output = ByteArrayOutputStream(initial)
            conn.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read.toLong()
                    if (total > MAX_DOWNLOAD_BYTES) {
                        throw ApiException(-1, "文件超过下载上限", ApiException.Kind.OTHER)
                    }
                    output.write(buffer, 0, read)
                }
            }
            val bytes = output.toByteArray()
            if (bytes.isEmpty()) throw ApiException(-1, "服务器返回了空文件", ApiException.Kind.OTHER)
            bytes
        } catch (e: IOException) {
            throw networkFailure(e)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorFor(code: Int, text: String): ApiException {
        val parsed = try {
            if (text.isBlank()) null else JSONObject(text)
        } catch (e: JSONException) {
            null
        }
        val errorObject = parsed?.optJSONObject("error")
        val serverMessage = errorObject?.optString("message", "")
            ?.takeIf { it.isNotBlank() }
            ?: parsed?.optString("message", "")?.takeIf { it.isNotBlank() }
        val message = serverMessage ?: defaultMessage(code)
        val kind = when (code) {
            401, 403 -> ApiException.Kind.UNAUTHORIZED
            404 -> ApiException.Kind.NOT_FOUND
            else -> ApiException.Kind.OTHER
        }
        return ApiException(code, message, kind)
    }

    private fun defaultMessage(code: Int): String = when (code) {
        401 -> "未授权：token 无效或已失效"
        403 -> "没有访问权限"
        404 -> "接口不存在"
        413 -> "附件太大，服务端拒绝接收（HTTP 413）"
        500 -> "服务器内部错误"
        else -> "请求失败（HTTP " + code.toString() + "）"
    }

    private fun parseObject(text: String): JSONObject {
        if (text.isBlank()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw ApiException(-1, "服务器返回了无法解析的数据", ApiException.Kind.OTHER)
        }
    }

    private fun networkFailure(error: IOException): ApiException {
        val detail = when (error) {
            is UnknownHostException -> "无法解析主机地址"
            is ConnectException -> "连接被拒绝，请确认服务已启动且端口正确"
            is SocketTimeoutException -> "连接超时，请检查网络或服务状态"
            is NoRouteToHostException -> "网络不可达"
            else -> error.message ?: error.javaClass.simpleName
        }
        return ApiException(
            code = 0,
            message = detail + "（" + info.host + ":" + info.port.toString() + "）",
            kind = ApiException.Kind.NETWORK,
        )
    }

    private fun segment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8000
        private const val READ_TIMEOUT_MS = 20000
        /** 单次下载上限（128MB）：手机端全部读进内存后再落盘，超过直接拒绝。 */
        private const val MAX_DOWNLOAD_BYTES = 128L * 1024L * 1024L
        private const val USER_AGENT = "DshRemote/1.0 (Android); API 1"
    }
}

/**
 * 把图片字节解码成 Bitmap；最长边超过 maxDimension 时按 2 的幂降采样，
 * 避免一张手机原图（4000×3000，ARGB_8888 约 48MB）直接把进程打爆。
 * 返回 null 表示不是可识别的图片；调用方应放在 IO 线程上执行。
 */
internal fun decodeImageBytes(bytes: ByteArray, maxDimension: Int = 2048): Bitmap? {
    if (bytes.isEmpty() || maxDimension <= 0) return null
    val bounds = BitmapFactory.Options()
    bounds.inJustDecodeBounds = true
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (
        bounds.outWidth / (sample * 2) >= maxDimension ||
        bounds.outHeight / (sample * 2) >= maxDimension
    ) {
        sample *= 2
    }
    val options = BitmapFactory.Options()
    options.inSampleSize = sample
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    return try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    } catch (e: OutOfMemoryError) {
        null
    }
}
