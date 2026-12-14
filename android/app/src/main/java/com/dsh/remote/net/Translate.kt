package com.dsh.remote.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 中译（自动识别源语言）翻译器：支持 Bing（Edge 免费接口）与 Google（translate.googleapis.com）。
 * 失败一律返回 null，由调用方保留原文，不弹错误、不阻塞 UI。
 */
object Translator {
    private const val TIMEOUT_MS = 15000
    private const val MAX_CHARS = 3000

    /** 含英文字母才需要翻译；纯中文/符号直接跳过。 */
    fun needsTranslation(text: String): Boolean =
        text.any { it in 'A'..'Z' || it in 'a'..'z' }

    suspend fun translate(provider: String, text: String): String? = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || !needsTranslation(trimmed)) return@withContext null
        val clipped = if (trimmed.length > MAX_CHARS) trimmed.substring(0, MAX_CHARS) else trimmed
        try {
            val result = when (provider) {
                PrefsTranslate.BING -> translateBing(clipped)
                PrefsTranslate.GOOGLE -> translateGoogle(clipped)
                else -> null
            }
            result?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun translateGoogle(text: String): String? {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=" + encoded
        val body = request("GET", url, null, null) ?: return null
        val root = JSONArray(body)
        val segments = root.optJSONArray(0) ?: return null
        val out = StringBuilder()
        for (i in 0 until segments.length()) {
            val segment = segments.optJSONArray(i) ?: continue
            val piece = segment.optString(0, "")
            if (piece.isNotEmpty()) out.append(piece)
        }
        return out.toString()
    }

    /**
     * Bing / Edge 翻译。
     * 旧的 edge.microsoft.com/translate/auth + api-edge.cognitive.microsofttranslator.com 流程
     * 在 2026-07 已被微软移除（auth 端点 404）；改用免鉴权的 Edge 网页翻译端点：
     * POST https://edge.microsoft.com/translate/translatetext?from=&to=zh-Hans&isEnterpriseClient=false
     * 请求体是裸 JSON 字符串数组 ["text"]，返回 [{"translations":[{"text":"译文"}]}]。
     */
    private fun translateBing(text: String): String? {
        val url = "https://edge.microsoft.com/translate/translatetext?from=&to=zh-Hans&isEnterpriseClient=false"
        val payload = JSONArray().put(text).toString()
        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
        val result = request("POST", url, payload, headers) ?: return null
        val array = JSONArray(result)
        val translations = array.optJSONObject(0)?.optJSONArray("translations") ?: return null
        return decodeEntities(translations.optJSONObject(0)?.optString("text", "").orEmpty())
    }

    /** Edge 端点会输出 HTML 实体（如 &quot;），还原成普通字符。 */
    private fun decodeEntities(text: String): String {
        if (!text.contains('&')) return text
        return text
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    private fun request(method: String, urlText: String, body: String?, headers: Map<String, String>?): String? {
        val connection = (URL(urlText).openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) DshRemote/1.0")
            headers?.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Length", body.toByteArray(Charsets.UTF_8).size.toString())
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
            }
            val code = connection.responseCode
            if (code !in 200..299) return null
            val stream = connection.inputStream ?: return null
            return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}

/** 翻译引擎字符串常量（与 Prefs 保持一致，避免跨包循环依赖）。 */
internal object PrefsTranslate {
    const val BING = "bing"
    const val GOOGLE = "google"
}
