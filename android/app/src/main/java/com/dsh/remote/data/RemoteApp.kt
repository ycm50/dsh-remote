package com.dsh.remote.data

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import com.dsh.remote.net.Api
import com.dsh.remote.net.ApiException
import com.dsh.remote.net.ConnectionInfo
import com.dsh.remote.net.SseClient
import com.dsh.remote.net.Translator
import com.dsh.remote.net.decodeImageBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val UNGROUPED_KEY = "__ungrouped__"

/** 单个附件上限：超过直接拒绝，避免 base64 把内存打爆。 */
private const val MAX_ATTACHMENT_BYTES = 20 * 1024 * 1024

/** 一次最多附带的文件数。 */
private const val MAX_ATTACHMENTS = 8

/** 图片缓存上限：超过后按加载顺序淘汰最早的，避免长会话把内存吃满。 */
private const val MAX_CACHED_IMAGES = 40

/** 交付文件刷新节流间隔：SSE 每条 message 帧都可能触发，最多 1 秒打一次接口。 */
private const val DELIVERABLE_REFRESH_MS = 1000L

/** 回合结束后补刷的延迟：服务端对 deliverables 有 5 秒缓存，立刻刷可能还是旧列表。 */
private const val DELIVERABLE_SETTLE_MS = 5500L

/** 一次性提示（Snackbar 用），id 保证同文本重复出现也能再次弹出。 */
data class UiNotice(
    val id: Long,
    val message: String,
)

/** 当前打开会话的缓存状态（仅在主线程读写）。 */
private class OpenSessionCache(
    val sessionId: String,
    val workspacePath: String,
    val token: Int,
) {
    var lastSeq: Long = 0L
    /** 缓存文件已存在且成功解析。 */
    var ready: Boolean = false
    /** 首次下载或增量同步进行中，收到的 SSE 原始事件先缓冲。 */
    var syncing: Boolean = true
}

/**
 * 全局单例状态持有者：连接信息、工作区、会话列表（含归档）、当前会话与消息、流式文本。
 * 页面只读这里的状态并调用这里的方法，不做任何网络细节。
 */
object RemoteApp {

    /** 所有协程都跑在主线程；网络请求内部各自切到 Dispatchers.IO。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var api: Api? = null
    private var sse: SseClient? = null
    @Volatile
    private var openSessionId: String? = null
    private var streamingAttempt: String? = null
    private var noticeSeq = 0L
    private var shownNoticeId = 0L
    private var messageLoadToken = 0
    private var openCache: OpenSessionCache? = null
    private val cachePendingEvents = ArrayList<JSONObject>()
    private val cacheSeqBySession = ConcurrentHashMap<String, Long>()
    /** 所有缓存文件读写串行化，保证增量追加与后续读取的顺序。 */
    private val cacheExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dsh-session-cache").apply { isDaemon = true }
    }

    // ---------- 连接 ----------

    var connection by mutableStateOf<ConnectionInfo?>(null)
        private set
    var connected by mutableStateOf(false)
        private set
    var connecting by mutableStateOf(false)
        private set
    var connectError by mutableStateOf<String?>(null)
        private set
    var serverName by mutableStateOf("")
        private set
    var serverVersion by mutableStateOf("")
        private set

    // ---------- 设置页 ----------

    /** 是否显示全屏设置页（从会话列表右上角进入）。 */
    var showSettings by mutableStateOf(false)
        private set

    /** 发送方式：queue（排队等待）或 steer（插入当前回合），与 Prefs 的 sendMode 同步。 */
    var sendMode by mutableStateOf(Prefs.SEND_MODE_QUEUE)
        private set

    /** 翻译引擎：off / bing / google，与 Prefs 的 translateProvider 同步。 */
    var translateProvider by mutableStateOf(Prefs.TRANSLATE_OFF)
        private set

    /** 翻译缓存：原文 -> 译文（只在内存中，切换引擎时清空）。 */
    var translations by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    private val translationInFlight = HashSet<String>()

    /** 翻译磁盘缓存（filesDir/tmp/translate）的统计。 */
    var translationCacheBytes by mutableStateOf(0L)
        private set
    var translationCacheCount by mutableStateOf(0)
        private set

    /** 会话缓存（filesDir/tmp/sessions）的统计与清理状态。 */
    var sessionCacheBytes by mutableStateOf(0L)
        private set
    var sessionCacheCount by mutableStateOf(0)
        private set
    var sessionCacheClearing by mutableStateOf(false)
        private set

    // ---------- 工作区 ----------

    var workspaces by mutableStateOf<List<Workspace>>(emptyList())
        private set
    var workspacesLoading by mutableStateOf(false)
        private set

    // ---------- 会话列表 ----------

    /** 未归档会话，SSE 的 sessions / session 帧维护。 */
    var sessions by mutableStateOf<List<Session>>(emptyList())
        private set
    var sessionsLoading by mutableStateOf(false)
        private set
    var creatingSession by mutableStateOf(false)
        private set

    /** 是否处于「已归档」视图。 */
    var showArchived by mutableStateOf(false)
        private set
    /** 已归档会话，进入已归档视图时拉取，归档 / 取消归档后就地维护。 */
    var archivedSessions by mutableStateOf<List<Session>>(emptyList())
        private set
    var archivedLoading by mutableStateOf(false)
        private set

    // ---------- 当前会话 ----------

    var currentSession by mutableStateOf<Session?>(null)
        private set
    var messages by mutableStateOf<List<Message>>(emptyList())
        private set
    var messagesLoading by mutableStateOf(false)
        private set

    /** 更早的历史是否已经全部加载（跳转到第一轮时按需加载）。 */
    var historyComplete by mutableStateOf(false)
        private set
    var historyLoading by mutableStateOf(false)
        private set

    var streamingText by mutableStateOf<String?>(null)
        private set
    var eventsOnline by mutableStateOf(false)
        private set
    var notice by mutableStateOf<UiNotice?>(null)
        private set

    // ---------- 待发送附件 ----------

    /** 已读入内存、等待随下一条消息发送的附件。 */
    var pendingAttachments by mutableStateOf<List<PendingAttachment>>(emptyList())
        private set
    /** 正在读取所选文件（读盘在 IO 线程，期间禁用再次添加）。 */
    var attachmentBusy by mutableStateOf(false)
        private set

    // ---------- 交付文件 ----------

    /** 当前会话的交付文件（服务端已按 path 去重、倒序）。 */
    var deliverables by mutableStateOf<List<DeliverableFile>>(emptyList())
        private set
    var deliverablesLoading by mutableStateOf(false)
        private set
    /** 正在「下载」的文件 path，卡片上显示进度圈。 */
    private val deliverableDownloads = mutableStateMapOf<String, Boolean>()
    /** 正在为「打开」准备缓存的文件 path，卡片上显示进度圈。 */
    private val deliverableOpens = mutableStateMapOf<String, Boolean>()
    private var deliverableLoadToken = 0
    private var deliverableRefreshJob: Job? = null
    private var deliverableSettleJob: Job? = null
    private var lastDeliverableFetch = 0L

    // ---------- 消息图片 ----------

    /** 图片缓存：key = sessionId + ':' + image.id；null 表示还没成功加载。 */
    private val images = mutableStateMapOf<String, ImageBitmap?>()
    /** 正在请求中的图片，UI 用它显示占位 spinner。 */
    private val imageLoadingKeys = mutableStateMapOf<String, Boolean>()
    /** 最近一次加载失败的原因，UI 显示「点击重试」。 */
    private val imageErrors = mutableStateMapOf<String, String>()
    /** 去重：同一张图同时只发一个请求。 */
    private val imageInFlight = HashSet<String>()
    /** 缓存淘汰顺序（先进先出）。 */
    private val imageOrder = ArrayDeque<String>()
    /** 断开连接时自增，用来丢弃上一轮连接的迟到响应。 */
    private var imageGeneration = 0
    /** 应用上下文：磁盘缓存与「仅 Wi-Fi」判断需要，MainActivity 启动时绑定。 */
    private var appContext: Context? = null
    /** 磁盘图片缓存占用（设置页显示）。 */
    var imageCacheBytes by mutableStateOf(0L)
        private set
    var imageCacheCount by mutableStateOf(0)
        private set
    /** 仅在 Wi-Fi 下自动加载图片；与 Prefs.wifiOnlyImages 同步。 */
    var wifiOnlyImages by mutableStateOf(false)
        private set

    // ---------- 分组 ----------

    /**
     * 按 workspaces 顺序分组：每个工作区一个分组（无会话也保留，便于在其中新建），
     * 不属于任何已知工作区的会话归入最后一个「未分组」。
     */
    fun sessionGroups(): List<SessionGroup> {
        val known = HashSet<String>(workspaces.size)
        for (workspace in workspaces) known.add(workspace.id)
        val buckets = HashMap<String, MutableList<Session>>()
        val ungrouped = ArrayList<Session>()
        for (session in sessions) {
            val workspaceId = session.workspaceId
            if (!session.archived && workspaceId != null && known.contains(workspaceId)) {
                val bucket = buckets.getOrPut(workspaceId) { ArrayList() }
                bucket.add(session)
            } else if (!session.archived) {
                ungrouped.add(session)
            }
        }
        val result = ArrayList<SessionGroup>(workspaces.size + 1)
        for (workspace in workspaces) {
            result.add(
                SessionGroup(
                    key = workspace.id,
                    title = workspace.displayTitle,
                    subtitle = workspace.path.trim(),
                    workspaceId = workspace.id,
                    sessions = buckets[workspace.id] ?: emptyList(),
                )
            )
        }
        if (ungrouped.isNotEmpty()) {
            result.add(
                SessionGroup(
                    key = UNGROUPED_KEY,
                    title = "未分组",
                    subtitle = "",
                    workspaceId = null,
                    sessions = ungrouped,
                )
            )
        }
        return result
    }

    // ---------- 连接动作 ----------

    /** 先 /api/ping 探活，再 /api/info 验证 token，成功后建立 SSE 并拉列表。 */
    fun connect(info: ConnectionInfo) {
        if (connecting) return
        connecting = true
        connectError = null
        scope.launch {
            val candidate = Api(info)
            try {
                candidate.ping()
                val server = candidate.info()
                api = candidate
                connection = info
                serverName = server.name.ifBlank { "DSH" }
                serverVersion = server.version
                connected = true
                connecting = false
                connectError = null
                startEvents(info)
                refreshSessions()
                refreshWorkspaces()
            } catch (e: ApiException) {
                connecting = false
                connectError = when (e.kind) {
                    ApiException.Kind.NETWORK -> "网络不通：" + e.message
                    ApiException.Kind.UNAUTHORIZED -> "Token 无效或已失效，请检查后重试"
                    else -> "连接失败：" + e.message
                }
            } catch (e: Exception) {
                connecting = false
                connectError = "连接失败：" + (e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun clearConnectError() {
        connectError = null
    }

    /**
     * 绑定应用上下文并从 SharedPreferences 重新读入偏好（图片 / 发送方式）。
     * 每次回到前台都可以调用：发送方式不会因为重启、更新或更换连接而被重置为队列，
     * 只有用户在设置页切换或清除应用数据才会改变。
     */
    fun bind(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = Prefs.get(app)
        wifiOnlyImages = prefs.wifiOnlyImages()
        sendMode = prefs.sendMode()
        val provider = prefs.translateProvider()
        if (provider != translateProvider) {
            translateProvider = provider
            translations = emptyMap()
            preloadTranslations()
        }
        refreshImageCacheStats()
        refreshTranslationCacheStats()
        refreshSessionCacheStats()
    }

    /** 设置页「保存并重连」：先断开旧连接（清空列表 / 会话 / 图片内存缓存），再用新参数连接。 */
    fun reconnect(info: ConnectionInfo) {
        disconnect()
        connect(info)
    }

    fun openSettings() {
        showSettings = true
        refreshImageCacheStats()
        refreshTranslationCacheStats()
        refreshSessionCacheStats()
    }

    fun closeSettings() {
        showSettings = false
    }

    fun disconnect() {
        sse?.close()
        sse = null
        eventsOnline = false
        api = null
        connection = null
        connected = false
        connecting = false
        connectError = null
        serverName = ""
        serverVersion = ""
        workspaces = emptyList()
        workspacesLoading = false
        sessions = emptyList()
        sessionsLoading = false
        creatingSession = false
        showArchived = false
        archivedSessions = emptyList()
        archivedLoading = false
        currentSession = null
        openSessionId = null
        openCache = null
        cachePendingEvents.clear()
        messages = emptyList()
        messagesLoading = false
        historyComplete = false
        historyLoading = false
        streamingText = null
        streamingAttempt = null
        pendingAttachments = emptyList()
        attachmentBusy = false
        clearDeliverables()
        clearImages()
        clearNotice()
        shownNoticeId = noticeSeq
        messageLoadToken += 1
    }

    // ---------- 列表动作 ----------

    fun refreshSessions() {
        val client = api ?: return
        if (sessionsLoading) return
        sessionsLoading = true
        scope.launch {
            try {
                applySessionsSnapshot(client.sessions())
            } catch (e: ApiException) {
                notifyError("刷新会话失败：" + e.message)
            } finally {
                sessionsLoading = false
            }
        }
    }

    fun refreshWorkspaces() {
        val client = api ?: return
        if (workspacesLoading) return
        workspacesLoading = true
        scope.launch {
            try {
                workspaces = client.workspaces()
            } catch (e: ApiException) {
                notifyError("加载工作区失败：" + e.message)
            } finally {
                workspacesLoading = false
            }
        }
    }

    /** 刷新当前列表：普通视图刷新会话与工作区，归档视图刷新归档列表。 */
    fun refreshList() {
        if (showArchived) {
            loadArchived()
        } else {
            refreshSessions()
            refreshWorkspaces()
        }
    }

    /** 切换「已归档」视图；进入时拉取归档列表。 */
    fun switchArchived(enabled: Boolean) {
        if (showArchived == enabled) return
        showArchived = enabled
        if (enabled) {
            loadArchived()
        } else {
            archivedSessions = emptyList()
            archivedLoading = false
        }
    }

    fun archiveSession(id: String) {
        val client = api ?: return
        if (id.isEmpty()) return
        scope.launch {
            try {
                client.archiveSession(id)
                val removed = sessions.firstOrNull { it.id == id }
                sessions = sessions.filterNot { it.id == id }
                if (removed != null) {
                    val marked = removed.copy(archived = true)
                    archivedSessions = (archivedSessions.filterNot { it.id == id } + marked)
                        .sortedByDescending { it.updatedAt }
                }
                if (openSessionId == id) closeSession()
            } catch (e: ApiException) {
                notifyError("归档失败：" + e.message)
            }
        }
    }

    fun unarchiveSession(id: String) {
        val client = api ?: return
        if (id.isEmpty()) return
        scope.launch {
            try {
                client.unarchiveSession(id)
                val restored = archivedSessions.firstOrNull { it.id == id }
                archivedSessions = archivedSessions.filterNot { it.id == id }
                if (restored != null) upsertSession(restored.copy(archived = false))
                refreshSessions()
            } catch (e: ApiException) {
                notifyError("取消归档失败：" + e.message)
            }
        }
    }

    fun createSession(workspaceId: String? = null) {
        val client = api ?: return
        if (creatingSession) return
        creatingSession = true
        scope.launch {
            try {
                val session = client.createSession(workspaceId = workspaceId)
                upsertSession(session)
                openSession(session)
                if (!workspaceId.isNullOrBlank()) refreshWorkspaces()
            } catch (e: ApiException) {
                notifyError("新建会话失败：" + e.message)
            } finally {
                creatingSession = false
            }
        }
    }

    // ---------- 当前会话动作 ----------

    fun openSession(session: Session) {
        openSessionId = session.id
        currentSession = session
        messages = emptyList()
        historyComplete = false
        historyLoading = false
        streamingText = null
        streamingAttempt = null
        clearAttachments()
        clearDeliverables()
        messageLoadToken += 1
        val token = messageLoadToken
        messagesLoading = true
        val cache = OpenSessionCache(session.id, workspacePathOf(session), token)
        openCache = cache
        cachePendingEvents.clear()
        loadCachedOrDownload(session, cache, token)
        loadDeliverables(session.id)
    }

    fun closeSession() {
        openSessionId = null
        currentSession = null
        openCache = null
        cachePendingEvents.clear()
        messages = emptyList()
        messagesLoading = false
        historyComplete = false
        historyLoading = false
        streamingText = null
        streamingAttempt = null
        clearAttachments()
        clearDeliverables()
        messageLoadToken += 1
        refreshSessions()
    }

    /**
     * 发送文本 + 待发送附件。text 可为空，只要附件非空即可发送；
     * 成功后清空本次带上的附件，失败则保留附件以便重试。
     */
    fun send(text: String) {
        val client = api ?: return
        val sessionId = openSessionId ?: return
        val body = text.trim()
        val attachments = pendingAttachments
        if (body.isEmpty() && attachments.isEmpty()) return
        val echo = Message.localEcho(buildEchoText(body, attachments))
        messages = messages + echo
        scope.launch {
            try {
                client.sendMessage(
                    id = sessionId,
                    text = body,
                    mode = appContext?.let { Prefs.get(it).sendMode() } ?: sendMode,
                    images = attachments.filter { it.kind == AttachmentKind.IMAGE },
                    files = attachments.filter { it.kind == AttachmentKind.FILE },
                )
                if (attachments.isNotEmpty()) {
                    val sentIds = attachments.map { it.id }.toSet()
                    pendingAttachments = pendingAttachments.filterNot { sentIds.contains(it.id) }
                }
            } catch (e: ApiException) {
                messages = messages.filterNot { it.key == echo.key }
                notifyError("发送失败：" + e.message)
            }
        }
    }

    /** 本地回显文本：与服务端占位约定一致（图片 [图片]、文件 [文件]）。 */
    private fun buildEchoText(text: String, attachments: List<PendingAttachment>): String {
        if (attachments.isEmpty()) return text
        val parts = ArrayList<String>(attachments.size + 1)
        if (text.isNotEmpty()) parts.add(text)
        for (attachment in attachments) {
            parts.add(if (attachment.kind == AttachmentKind.IMAGE) "[图片]" else "[文件]")
        }
        return parts.joinToString("\n")
    }

    fun stop() {
        val client = api ?: return
        val sessionId = openSessionId ?: return
        scope.launch {
            try {
                client.cancel(sessionId)
            } catch (e: ApiException) {
                notifyError("停止失败：" + e.message)
            }
        }
    }

    // ---------- 附件 ----------

    /**
     * 读取并暂存一个附件。读盘在 IO 线程完成：
     * 超过 20MB、空文件、无法打开、provider 拒绝访问都会通过 notifyError 给中文提示。
     * hint 供图片选择器使用：provider 只返回 image/… 或没有类型时按 image/jpeg 兜底。
     */
    fun addAttachment(context: Context, uri: Uri, hint: AttachmentKind? = null) {
        if (attachmentBusy) return
        if (pendingAttachments.size >= MAX_ATTACHMENTS) {
            notifyError("一次最多附带 " + MAX_ATTACHMENTS.toString() + " 个文件")
            return
        }
        attachmentBusy = true
        val appContext = context.applicationContext
        scope.launch {
            try {
                val attachment = withContext(Dispatchers.IO) { readAttachment(appContext, uri, hint) }
                pendingAttachments = pendingAttachments + attachment
            } catch (e: AttachmentException) {
                notifyError(e.message)
            } catch (e: Exception) {
                notifyError("读取文件失败：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                attachmentBusy = false
            }
        }
    }

    fun removeAttachment(id: String) {
        pendingAttachments = pendingAttachments.filterNot { it.id == id }
    }

    fun clearAttachments() {
        pendingAttachments = emptyList()
    }

    // ---------- 消息图片 ----------

    private fun imageKey(sessionId: String, ref: MessageImage): String =
        sessionId + ":" + ref.id

    /** 已缓存的图片；null 表示还没加载成功（见 ensureImage / imageLoading / imageError）。 */
    fun imageFor(sessionId: String, ref: MessageImage): ImageBitmap? {
        if (sessionId.isEmpty() || ref.id.isEmpty()) return null
        return images[imageKey(sessionId, ref)]
    }

    fun imageLoading(sessionId: String, ref: MessageImage): Boolean {
        if (sessionId.isEmpty() || ref.id.isEmpty()) return false
        return imageLoadingKeys[imageKey(sessionId, ref)] == true
    }

    fun imageError(sessionId: String, ref: MessageImage): String? {
        if (sessionId.isEmpty() || ref.id.isEmpty()) return null
        return imageErrors[imageKey(sessionId, ref)]
    }

    /**
     * 首次显示时触发加载，顺序为内存 → 磁盘（tmp/graphs）→ 网络；
     * 请求中不重复发起，失败后再次调用即重试。磁盘与网络字节都在 IO 线程解码。
     */
    fun ensureImage(sessionId: String, ref: MessageImage) {
        if (sessionId.isEmpty() || ref.id.isEmpty()) return
        val client = api ?: return
        val key = imageKey(sessionId, ref)
        if (images[key] != null) return
        if (!imageInFlight.add(key)) return
        imageErrors.remove(key)
        imageLoadingKeys[key] = true
        val generation = imageGeneration
        val context = appContext
        scope.launch {
            try {
                // 1) 磁盘缓存命中：解码后回填内存
                if (context != null) {
                    val cached = withContext(Dispatchers.IO) { ImageCache.read(context, ref) }
                    if (cached != null) {
                        val cachedBitmap = withContext(Dispatchers.IO) { decodeImageBytes(cached) }
                        if (cachedBitmap != null) {
                            if (generation == imageGeneration) {
                                images[key] = cachedBitmap.asImageBitmap()
                                rememberImage(key)
                            }
                            return@launch
                        }
                    }
                }
                // 2) 网络：取字节 → 静默落盘 → 解码
                val bytes = client.imageBytes(sessionId, ref)
                if (context != null) {
                    withContext(Dispatchers.IO) { ImageCache.write(context, ref, bytes) }
                }
                val bitmap = withContext(Dispatchers.IO) { decodeImageBytes(bytes) }
                if (bitmap == null) {
                    throw ApiException(-1, "图片格式无法识别", ApiException.Kind.OTHER)
                }
                if (generation == imageGeneration) {
                    images[key] = bitmap.asImageBitmap()
                    rememberImage(key)
                }
                if (context != null) refreshImageCacheStats()
            } catch (e: ApiException) {
                if (generation == imageGeneration) imageErrors[key] = e.message
            } catch (e: Exception) {
                if (generation == imageGeneration) {
                    imageErrors[key] = e.message ?: "图片加载失败"
                }
            } finally {
                imageInFlight.remove(key)
                if (generation == imageGeneration) imageLoadingKeys.remove(key)
            }
        }
    }

    /** 记录加载顺序并淘汰最早的图片；正在请求中的跳过，避免刚淘汰又立刻重下。 */
    private fun rememberImage(key: String) {
        if (!imageOrder.contains(key)) imageOrder.addLast(key)
        while (imageOrder.size > MAX_CACHED_IMAGES) {
            val oldest = imageOrder.removeFirst()
            if (imageInFlight.contains(oldest)) {
                imageOrder.addLast(oldest)
                break
            }
            images.remove(oldest)
            imageErrors.remove(oldest)
        }
    }

    private fun clearImages() {
        imageGeneration += 1
        images.clear()
        imageLoadingKeys.clear()
        imageErrors.clear()
        imageInFlight.clear()
        imageOrder.clear()
    }

    /** 重新统计磁盘图片缓存（遍历 tmp/graphs），在 IO 线程执行。 */
    fun refreshImageCacheStats() {
        val context = appContext ?: return
        scope.launch {
            val stats = withContext(Dispatchers.IO) { ImageCache.stats(context) }
            imageCacheBytes = stats.first
            imageCacheCount = stats.second
        }
    }

    /** 清空内存缓存与磁盘 tmp/graphs，并刷新统计。 */
    fun clearImageCache() {
        clearImages()
        val context = appContext
        if (context == null) {
            imageCacheBytes = 0L
            imageCacheCount = 0
            return
        }
        scope.launch {
            val removed = withContext(Dispatchers.IO) { ImageCache.clear(context) }
            val stats = withContext(Dispatchers.IO) { ImageCache.stats(context) }
            imageCacheBytes = stats.first
            imageCacheCount = stats.second
            notifyError("已清空图片缓存（删除 " + removed.toString() + " 个文件）")
        }
    }

    /** 「仅在 Wi-Fi 下加载图片」开关：写 Prefs 并立即生效。 */
    fun updateWifiOnlyImages(enabled: Boolean) {
        wifiOnlyImages = enabled
        val context = appContext ?: return
        Prefs.get(context).setWifiOnlyImages(enabled)
    }

    /** 是否允许自动加载图片；被「仅 Wi-Fi」挡住时缩略图显示占位，点一下仍可手动加载。 */
    fun canAutoLoadImages(): Boolean {
        if (!wifiOnlyImages) return true
        return isOnWifi()
    }

    private fun isOnWifi(): Boolean {
        val context = appContext ?: return true
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (manager == null) {
                true
            } else {
                val network = manager.activeNetwork
                if (network == null) {
                    false
                } else {
                    val capabilities = manager.getNetworkCapabilities(network)
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ?: false
                }
            }
        } catch (e: SecurityException) {
            // 没有 ACCESS_NETWORK_STATE 时按「可以加载」处理，宁可多下也不误拦
            true
        } catch (e: Exception) {
            true
        }
    }

    // ---------- 交付文件 ----------

    /** 卡片上的下载进度圈状态。 */
    fun isDeliverableDownloading(path: String): Boolean =
        path.isNotEmpty() && deliverableDownloads[path] == true

    /** 卡片上的「打开」准备状态（正在下载缓存）。 */
    fun isDeliverableOpening(path: String): Boolean =
        path.isNotEmpty() && deliverableOpens[path] == true

    /**
     * 刷新当前会话的交付文件。force=false 时按 DELIVERABLE_REFRESH_MS 节流：
     * 距上次请求不足 1 秒就延迟到差额时间再发一次，且同时只挂一个待发任务。
     */
    fun refreshDeliverables(force: Boolean = false) {
        val sessionId = openSessionId ?: return
        if (api == null) return
        val elapsed = System.currentTimeMillis() - lastDeliverableFetch
        if (force || elapsed >= DELIVERABLE_REFRESH_MS) {
            deliverableRefreshJob?.cancel()
            deliverableRefreshJob = null
            loadDeliverables(sessionId)
            return
        }
        if (deliverableRefreshJob?.isActive == true) return
        val wait = (DELIVERABLE_REFRESH_MS - elapsed).coerceAtLeast(1L)
        deliverableRefreshJob = scope.launch {
            delay(wait)
            deliverableRefreshJob = null
            val id = openSessionId ?: return@launch
            loadDeliverables(id)
        }
    }

    /** 「下载」：取文件字节写入系统下载目录；完成后 Snackbar 给出位置。 */
    fun downloadDeliverable(context: Context, file: DeliverableFile) {
        if (file.path.isEmpty() || !file.exists) return
        if (deliverableDownloads[file.path] == true) return
        val client = api ?: return
        val sessionId = openSessionId ?: return
        val app = context.applicationContext
        val mediaType = resolveMediaType(file)
        deliverableDownloads[file.path] = true
        scope.launch {
            try {
                val bytes = client.deliverableBytes(sessionId, file.path)
                val saved = withContext(Dispatchers.IO) {
                    DeliverableStore.saveToDownloads(app, file.displayName, mediaType, bytes)
                }
                val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    "已保存：" + saved.location + "/" + saved.name
                } else {
                    "已保存：" + saved.location
                }
                notifyError(message)
            } catch (e: ApiException) {
                notifyError("下载失败：" + e.message)
            } catch (e: Exception) {
                notifyError("下载失败：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                deliverableDownloads.remove(file.path)
            }
        }
    }

    /**
     * 「打开」：先确保字节已缓存到 getExternalFilesDir("deliverables")，
     * 再用 FileProvider 授权 + ACTION_VIEW + createChooser 交给其它应用。
     */
    fun openDeliverable(context: Context, file: DeliverableFile) {
        if (file.path.isEmpty() || !file.exists) return
        if (deliverableOpens[file.path] == true) return
        val client = api ?: return
        val sessionId = openSessionId ?: return
        val app = context.applicationContext
        val mediaType = resolveMediaType(file)
        deliverableOpens[file.path] = true
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    DeliverableStore.cacheTarget(app, file.displayName, file.size)
                } ?: throw IOException("无法创建交付文件缓存目录")
                val cached = if (target.hit) {
                    target.file
                } else {
                    val bytes = client.deliverableBytes(sessionId, file.path)
                    withContext(Dispatchers.IO) {
                        val dir = target.file.parentFile
                        if (dir != null && !dir.isDirectory) dir.mkdirs()
                        target.file.writeBytes(bytes)
                        target.file
                    }
                }
                launchViewer(context, cached, mediaType)
            } catch (e: ApiException) {
                notifyError("打开失败：" + e.message)
            } catch (e: Exception) {
                notifyError("打开失败：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                deliverableOpens.remove(file.path)
            }
        }
    }

    /** FileProvider 授权 + 系统选择器打开；没有可用应用时给中文提示。 */
    private fun launchViewer(context: Context, file: File, mediaType: String) {
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mediaType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            val chooser = Intent.createChooser(intent, "打开 " + file.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            notifyError("没有可以打开该文件的应用")
        } catch (e: IllegalArgumentException) {
            notifyError("打开失败：文件不在可共享的目录内")
        } catch (e: Exception) {
            notifyError("打开失败：" + (e.message ?: e.javaClass.simpleName))
        }
    }

    /**
     * 服务端 mediaType 缺失或只给 octet-stream 时按扩展名兜底，仍然猜不到就用通配类型。
     * 去掉 "text/plain; charset=utf-8" 这类参数：带参数的 type 会让部分应用匹配不到。
     */
    private fun resolveMediaType(file: DeliverableFile): String {
        val given = file.mediaType.trim().lowercase(Locale.US).substringBefore(';').trim()
        if (given.contains("/") && given != "application/octet-stream") return given
        return guessMediaType(file.displayName) ?: "*/*"
    }

    /** 拉取交付文件；token 保证迟到的旧会话响应不会覆盖新会话。 */
    private fun loadDeliverables(sessionId: String) {
        val client = api ?: return
        deliverableLoadToken += 1
        val token = deliverableLoadToken
        lastDeliverableFetch = System.currentTimeMillis()
        deliverablesLoading = true
        scope.launch {
            try {
                val files = client.deliverables(sessionId)
                if (token == deliverableLoadToken && openSessionId == sessionId) {
                    deliverables = files
                }
            } catch (e: ApiException) {
                if (token == deliverableLoadToken) notifyError("加载交付文件失败：" + e.message)
            } finally {
                if (token == deliverableLoadToken) deliverablesLoading = false
            }
        }
    }

    /**
     * 回合结束后 5.5 秒补刷一次：服务端 deliverables 有 5 秒缓存，
     * 回合刚结束就刷可能拿到的还是 present 之前的列表。
     */
    private fun scheduleDeliverableSettleRefresh() {
        val sessionId = openSessionId ?: return
        if (api == null) return
        deliverableSettleJob?.cancel()
        deliverableSettleJob = scope.launch {
            delay(DELIVERABLE_SETTLE_MS)
            deliverableSettleJob = null
            if (openSessionId == sessionId) loadDeliverables(sessionId)
        }
    }

    private fun clearDeliverables() {
        deliverableLoadToken += 1
        deliverableRefreshJob?.cancel()
        deliverableRefreshJob = null
        deliverableSettleJob?.cancel()
        deliverableSettleJob = null
        lastDeliverableFetch = 0L
        deliverables = emptyList()
        deliverablesLoading = false
        deliverableDownloads.clear()
        deliverableOpens.clear()
    }

    /** 设置页「发送方式」：立即写 Prefs，下一条消息生效。 */
    fun updateSendMode(mode: String) {
        val normalized = if (mode == Prefs.SEND_MODE_STEER) Prefs.SEND_MODE_STEER else Prefs.SEND_MODE_QUEUE
        sendMode = normalized
        appContext?.let { Prefs.get(it).setSendMode(normalized) }
    }

    // ---------- SSE ----------

    private fun startEvents(info: ConnectionInfo) {
        sse?.close()
        val client = SseClient(info, scope)
        client.listener = object : SseClient.Listener {
            override fun onOpen(reconnected: Boolean) {
                eventsOnline = true
                if (reconnected) {
                    refreshSessions()
                    refreshWorkspaces()
                    val session = currentSession
                    if (session != null) {
                        resyncCurrentSession(session)
                        loadDeliverables(session.id)
                    }
                    if (showArchived) loadArchived()
                }
            }

            override fun onEvent(event: String, data: String) {
                handleEvent(event, data)
            }

            override fun onDisconnected(reason: String) {
                eventsOnline = false
            }

            override fun onReconnecting(attempt: Int, delayMs: Long) {
                eventsOnline = false
            }
        }
        sse = client
        client.start()
    }

    private fun handleEvent(event: String, data: String) {
        val json = try {
            JSONObject(data)
        } catch (e: JSONException) {
            return
        }
        when (event) {
            "hello" -> eventsOnline = true
            "sessions" -> applySessionsSnapshot(Session.fromRoot(json))
            "session" -> {
                val item = json.optJSONObject("session")
                if (item != null) applySessionUpsert(Session.fromJson(item))
            }
            "removed" -> {
                val id = json.optString("id")
                if (id.isNotEmpty()) {
                    sessions = sessions.filterNot { it.id == id }
                    archivedSessions = archivedSessions.filterNot { it.id == id }
                    if (openSessionId == id) closeSession()
                }
            }
            "status" -> {
                val id = json.optString("sessionId")
                if (id.isEmpty()) return
                val running = json.optBoolean("running", false)
                updateSession(id) { it.copy(running = running) }
                if (!running && openSessionId == id) {
                    clearStreaming()
                    scheduleDeliverableSettleRefresh()
                }
            }
            "title" -> {
                val id = json.optString("sessionId")
                val title = json.optString("title")
                if (id.isEmpty()) return
                updateSession(id) { it.copy(title = title) }
            }
            "message" -> {
                val id = json.optString("sessionId")
                val item = json.optJSONObject("message")
                if (item != null) {
                    val message = Message.fromJson(item)
                    if (openSessionId == id) appendMessage(message)
                    if (openSessionId == id) refreshDeliverables()
                    touchSession(id, message)
                }
            }
            "session-event" -> {
                val id = json.optString("sessionId")
                val event = json.optJSONObject("event")
                if (id.isNotEmpty() && event != null) onSessionEvent(id, event)
            }
            "delta" -> handleDelta(json)
            "delta-end" -> {
                val id = json.optString("sessionId")
                val attempt = json.optString("attemptId")
                if (openSessionId == id) {
                    if (streamingAttempt == null || streamingAttempt == attempt) clearStreaming()
                }
            }
            "error" -> {
                val text = json.optString("message")
                if (text.isNotBlank()) notifyError(text)
            }
        }
    }

    /** SSE 的 sessions 全量快照：覆盖未归档列表，并同步已加载的归档列表。 */
    private fun applySessionsSnapshot(list: List<Session>) {
        val incoming = list.sortedByDescending { it.updatedAt }
        sessions = incoming.filter { !it.archived }
        if (archivedSessions.isNotEmpty()) {
            val incomingIds = HashSet<String>(incoming.size)
            for (session in incoming) incomingIds.add(session.id)
            val kept = archivedSessions.filter { !incomingIds.contains(it.id) }
            val freshened = incoming.filter { it.archived }
            archivedSessions = (freshened + kept)
                .distinctBy { it.id }
                .sortedByDescending { it.updatedAt }
        }
        syncCurrentSession()
    }

    /** 单条 session upsert：archived 的进归档列表，其余进主列表。 */
    private fun applySessionUpsert(session: Session) {
        if (session.id.isEmpty()) return
        if (session.archived) {
            sessions = sessions.filterNot { it.id == session.id }
            archivedSessions = (archivedSessions.filterNot { it.id == session.id } + session)
                .sortedByDescending { it.updatedAt }
        } else {
            archivedSessions = archivedSessions.filterNot { it.id == session.id }
            upsertSession(session)
        }
        syncCurrentSession()
    }

    private fun handleDelta(json: JSONObject) {
        val id = json.optString("sessionId")
        if (openSessionId == null || openSessionId != id) return
        val attempt = json.optString("attemptId")
        val text = json.optString("text")
        if (streamingAttempt != attempt) {
            streamingAttempt = attempt
            streamingText = text
        } else {
            streamingText = (streamingText ?: "") + text
        }
        val current = currentSession
        if (current != null && !current.running) currentSession = current.copy(running = true)
    }

    private fun appendMessage(message: Message) {
        if (messages.any { it.key == message.key }) return
        val list = messages.toMutableList()
        if (message.role == "user") {
            // 优先按文本精确匹配；带附件时本地占位文本可能与服务端不完全一致，退化为移除最早的本地回显
            var echoIndex = list.indexOfFirst { it.local && it.text == message.text }
            if (echoIndex < 0) echoIndex = list.indexOfFirst { it.local }
            if (echoIndex >= 0) list.removeAt(echoIndex)
        }
        list.add(message)
        messages = list
        if (message.isAssistant) clearStreaming()
    }

    private fun touchSession(id: String, message: Message) {
        if (id.isEmpty()) return
        val stamp = if (message.time > 0L) message.time else System.currentTimeMillis()
        updateSession(id) { it.copy(updatedAt = maxOf(it.updatedAt, stamp)) }
        sessions = sessions.sortedByDescending { it.updatedAt }
        archivedSessions = archivedSessions.sortedByDescending { it.updatedAt }
    }

    private fun clearStreaming() {
        streamingAttempt = null
        streamingText = null
    }

    private fun updateSession(id: String, transform: (Session) -> Session) {
        if (id.isEmpty()) return
        sessions = sessions.map { if (it.id == id) transform(it) else it }
        archivedSessions = archivedSessions.map { if (it.id == id) transform(it) else it }
        val current = currentSession
        if (current != null && current.id == id) currentSession = transform(current)
    }

    // ---------- 附件读取 ----------

    private fun readAttachment(context: Context, uri: Uri, hint: AttachmentKind?): PendingAttachment {
        val resolver = context.contentResolver
        val meta = queryNameAndSize(resolver, uri)
        val rawName = meta.first?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "附件"
        val name = rawName.trim()
        if (meta.second > MAX_ATTACHMENT_BYTES) {
            throw AttachmentException("“" + name + "”超过 20MB 上限（" + formatBytes(meta.second) + "）")
        }
        val rawType = resolver.getType(uri)?.trim()?.lowercase(Locale.US)
        val concreteType = if (
            rawType != null && rawType.contains("/") && !rawType.endsWith("/*") && rawType != "application/octet-stream"
        ) {
            rawType
        } else {
            null
        }
        val guessed = guessMediaType(name)
        val mediaType = when {
            concreteType != null -> concreteType
            guessed != null -> guessed
            hint == AttachmentKind.IMAGE -> "image/jpeg"
            else -> "application/octet-stream"
        }
        val stream = resolver.openInputStream(uri)
            ?: throw AttachmentException("无法打开“" + name + "”")
        val bytes = stream.use { readWithLimit(it, MAX_ATTACHMENT_BYTES, name) }
        if (bytes.isEmpty()) throw AttachmentException("“" + name + "”是空文件")
        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return PendingAttachment(
            name = name,
            mediaType = mediaType,
            base64 = base64,
            kind = if (mediaType.startsWith("image/")) AttachmentKind.IMAGE else AttachmentKind.FILE,
            sizeBytes = bytes.size.toLong(),
        )
    }

    /** 从 OpenableColumns 读显示名与大小；provider 不支持时安静回退。 */
    private fun queryNameAndSize(resolver: ContentResolver, uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        } catch (e: Exception) {
            // 某些 provider 不支持查询，保持 null / -1，回退到 uri 推断
        }
        return name to size
    }

    /** 边读边计数，超过上限立刻中止，避免先吃掉几十 MB 内存。 */
    private fun readWithLimit(stream: InputStream, limit: Int, name: String): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw AttachmentException("“" + name + "”超过 20MB 上限")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> bytes.toString() + " B"
        bytes < 1024L * 1024L -> (bytes / 1024L).toString() + " KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** 按扩展名猜 mediaType；猜不到返回 null。 */
    private fun guessMediaType(name: String): String? {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (extension.isEmpty()) return null
        return when (extension) {
            "png" -> "image/png"
            "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "heic", "heif" -> "image/heic"
            "avif" -> "image/avif"
            "svg" -> "image/svg+xml"
            "pdf" -> "application/pdf"
            "txt", "md", "log", "text", "xml", "yaml", "yml", "ini", "conf" -> "text/plain"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "html", "htm" -> "text/html"
            "zip" -> "application/zip"
            "gz", "tgz" -> "application/gzip"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "kt", "kts", "java", "js", "ts", "py", "c", "cpp", "h", "hpp", "rs", "go", "sh", "ps1", "css" -> "text/plain"
            else -> null
        }
    }

    // ---------- 内部工具 ----------

    private fun loadArchived() {
        val client = api ?: return
        if (archivedLoading) return
        archivedLoading = true
        scope.launch {
            try {
                archivedSessions = client.sessions(archived = true)
                    .filter { it.archived }
                    .sortedByDescending { it.updatedAt }
            } catch (e: ApiException) {
                notifyError("加载归档失败：" + e.message)
            } finally {
                archivedLoading = false
            }
        }
    }

    private fun workspacePathOf(session: Session): String {
        val workspaceId = session.workspaceId
        if (!workspaceId.isNullOrBlank()) {
            val path = workspaces.firstOrNull { it.id == workspaceId }?.path?.trim().orEmpty()
            if (path.isNotEmpty()) return path
        }
        return session.cwd.trim()
    }

    private fun <T> cacheCall(block: () -> T): T = cacheExecutor.submit(Callable { block() }).get()

    /**
     * 点进会话时的入口：
     * - 有缓存：先用缓存完整显示，再按缓存的 lastSeq 增量拉取缺失事件；
     * - 无缓存：从 DSH 下载原始 session.v4.jsonl.zstd 落到 tmp/sessions（仅此时下载），再显示；
     * - 下载/解析失败：回退到全量 messages 接口（至少保证页面完整）。
     */
    private fun loadCachedOrDownload(session: Session, cache: OpenSessionCache, token: Int) {
        val client = api
        val app = appContext
        var handedOff = false
        scope.launch {
            try {
                var cached: ParsedSession? = null
                var downloaded = false
                if (app != null) {
                    cached = try {
                        withContext(Dispatchers.IO) {
                            cacheCall { SessionStore.read(app, cache.workspacePath, session.id, SessionEvents.DEFAULT_TEXT_LIMIT) }
                        }
                    } catch (e: Exception) {
                        null
                    }
                }
                if (cached == null && app != null && client != null) {
                    try {
                        val bytes = client.sessionFile(session.id)
                        val parsed = withContext(Dispatchers.IO) { SessionEvents.parseZstd(bytes) }
                        if (parsed != null) {
                            val written = withContext(Dispatchers.IO) {
                                cacheCall { SessionStore.writeFile(app, cache.workspacePath, session.id, bytes) }
                            }
                            if (written) {
                                cached = parsed
                                downloaded = true
                            }
                        }
                    } catch (e: ApiException) {
                        // 无会话文件 / 旧服务端：回退到 messages 接口
                    }
                }
                if (token != messageLoadToken || openSessionId != session.id || openCache !== cache) return@launch
                if (cached != null) {
                    cache.ready = true
                    cache.lastSeq = cached.lastSeq
                    cacheSeqBySession[session.id] = cache.lastSeq
                    applyCachedMessages(cached.messages)
                    if (downloaded) {
                        finishCacheSync(cache, token, emptyList())
                    } else {
                        syncCacheDelta(client, cache, token)
                    }
                } else {
                    cache.ready = false
                    cache.syncing = false
                    handedOff = true
                    loadMessagesFallback(session.id, token)
                }
            } finally {
                if (!handedOff && token == messageLoadToken && openSessionId == session.id) messagesLoading = false
            }
        }
    }

    private suspend fun syncCacheDelta(client: Api?, cache: OpenSessionCache, token: Int) {
        if (client == null) {
            finishCacheSync(cache, token, emptyList())
            return
        }
        val fetched = ArrayList<JSONObject>()
        try {
            var cursor = cache.lastSeq
            var rounds = 0
            while (rounds < 200) {
                rounds += 1
                val json = client.sessionEvents(cache.sessionId, cursor, 2000)
                val array = json.optJSONArray("events") ?: break
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let { fetched.add(it) }
                }
                val next = json.optLong("cursor", cursor)
                if (!json.optBoolean("hasMore", false) || next <= cursor) break
                cursor = next
            }
        } catch (e: ApiException) {
            if (token == messageLoadToken && openSessionId == cache.sessionId) {
                notifyError("同步会话失败：" + e.message)
            }
        }
        if (token != messageLoadToken || openSessionId != cache.sessionId || openCache !== cache) return
        finishCacheSync(cache, token, fetched)
    }

    private fun finishCacheSync(cache: OpenSessionCache, token: Int, fetched: List<JSONObject>) {
        if (token != messageLoadToken || openSessionId != cache.sessionId || openCache !== cache) return
        val merged = HashMap<Long, JSONObject>()
        for (event in fetched) {
            val seq = SessionEvents.eventSeq(event)
            if (seq > cache.lastSeq) merged[seq] = event
        }
        for (event in cachePendingEvents) {
            val seq = SessionEvents.eventSeq(event)
            if (seq > cache.lastSeq) merged[seq] = event
        }
        cachePendingEvents.clear()
        cache.syncing = false
        if (merged.isEmpty()) {
            cacheSeqBySession[cache.sessionId] = cache.lastSeq
            return
        }
        val ordered = merged.keys.sorted().map { merged.getValue(it) }
        val maxSeq = ordered.maxOf { SessionEvents.eventSeq(it) }
        if (maxSeq > cache.lastSeq) cache.lastSeq = maxSeq
        cacheSeqBySession[cache.sessionId] = cache.lastSeq
        val app = appContext
        if (app != null && cache.ready) {
            val lines = ordered.map { it.toString() }
            val workspacePath = cache.workspacePath
            val sessionId = cache.sessionId
            cacheExecutor.execute { SessionStore.appendEvents(app, workspacePath, sessionId, lines) }
        }
        mergeParsedMessages(SessionEvents.messagesFromEvents(ordered))
    }

    /** 原始会话事件：当前打开的会话由缓存同步状态决定缓冲或立即追加。 */
    private fun onSessionEvent(sessionId: String, event: JSONObject) {
        val seq = SessionEvents.eventSeq(event)
        if (seq <= 0L) return
        if (openSessionId == sessionId) {
            appendLiveRawEvent(sessionId, event)
            return
        }
        appendBackgroundRawEvent(sessionId, event, seq)
    }

    /** SSE 实时事件：缓存就绪时按序增量追加进会话文件。 */
    private fun appendLiveRawEvent(sessionId: String, event: JSONObject) {
        val cache = openCache ?: return
        if (cache.sessionId != sessionId) return
        if (cache.syncing) {
            cachePendingEvents.add(event)
            return
        }
        if (!cache.ready) return
        val seq = SessionEvents.eventSeq(event)
        if (seq <= 0L || seq <= cache.lastSeq) return
        val app = appContext ?: return
        cache.lastSeq = seq
        cacheSeqBySession[sessionId] = seq
        val line = event.toString()
        val workspacePath = cache.workspacePath
        cacheExecutor.execute { SessionStore.appendEvents(app, workspacePath, sessionId, listOf(line)) }
    }

    /**
     * 其他已缓存会话收到新事件时也增量追加（只在缓存文件已存在时写，不提前下载）。
     * 若该会话此刻正好被点开，跳过任务，交给打开后的增量同步补齐，避免重复写入。
     */
    private fun appendBackgroundRawEvent(sessionId: String, event: JSONObject, seq: Long) {
        val app = appContext ?: return
        val known = cacheSeqBySession[sessionId]
        if (known != null && seq <= known) return
        val session = sessions.firstOrNull { it.id == sessionId }
            ?: archivedSessions.firstOrNull { it.id == sessionId } ?: return
        val workspacePath = workspacePathOf(session)
        val line = event.toString()
        cacheExecutor.execute {
            if (openSessionId == sessionId) return@execute
            val file = SessionStore.cacheFile(app, workspacePath, sessionId)
            if (!file.isFile) return@execute
            var last = cacheSeqBySession[sessionId]
            if (last == null) {
                val parsed = SessionStore.read(app, workspacePath, sessionId, SessionEvents.DEFAULT_TEXT_LIMIT)
                last = parsed?.lastSeq ?: return@execute
                cacheSeqBySession[sessionId] = last
            }
            if (seq <= last) return@execute
            if (SessionStore.appendEvents(app, workspacePath, sessionId, listOf(line))) {
                cacheSeqBySession[sessionId] = seq
            }
        }
    }

    private fun applyCachedMessages(cachedMessages: List<Message>) {
        val known = cachedMessages.mapTo(HashSet()) { it.key }
        val extras = messages.filter { it.local || !known.contains(it.key) }
        messages = normalizeMessages(cachedMessages + extras)
        historyComplete = true
        preloadTranslations()
    }

    private fun mergeParsedMessages(parsed: List<Message>) {
        val known = messages.mapTo(HashSet()) { it.key }
        val additions = parsed.filter { !known.contains(it.key) }
        if (additions.isEmpty()) return
        messages = normalizeMessages(messages + additions)
    }

    private fun normalizeMessages(list: List<Message>): List<Message> {
        val nonLocal = list.filterNot { it.local }.sortedWith(
            compareBy<Message> { if (it.seq > 0L) 0 else 1 }.thenBy { it.seq },
        )
        val local = list.filter { it.local }
        return (nonLocal + local).distinctBy { it.key }
    }

    private fun resyncCurrentSession(session: Session) {
        val client = api ?: return
        val cache = openCache
        if (cache != null && cache.sessionId == session.id && cache.ready) {
            if (cache.syncing) return
            cache.syncing = true
            cachePendingEvents.clear()
            val token = messageLoadToken
            scope.launch {
                try {
                    syncCacheDelta(client, cache, token)
                } finally {
                    if (token == messageLoadToken && openSessionId == session.id) messagesLoading = false
                }
            }
        } else if (!messagesLoading) {
            openSession(session)
        }
    }

    /** 没有缓存文件可用的兜底：分页拉取全部历史消息（每次点进会话都全量同步）。 */
    private fun loadMessagesFallback(sessionId: String, token: Int) {
        val client = api ?: return
        messagesLoading = true
        scope.launch {
            try {
                val collected = ArrayList<Message>()
                var before: Long? = null
                var complete = false
                var pages = 0
                while (pages < 200) {
                    pages += 1
                    val page = client.messages(sessionId, 200, before)
                    if (page.messages.isEmpty()) {
                        complete = true
                        break
                    }
                    collected.addAll(0, page.messages)
                    if (!page.hasMore) {
                        complete = true
                        break
                    }
                    val oldest = page.messages.firstOrNull { it.seq > 0L }?.seq
                    if (oldest == null || (before != null && oldest >= before)) {
                        complete = true
                        break
                    }
                    before = oldest
                }
                if (token == messageLoadToken && openSessionId == sessionId) {
                    val fetchedKeys = collected.mapTo(HashSet()) { it.key }
                    val maxSeq = collected.maxOfOrNull { it.seq } ?: 0L
                    val extras = messages.filter { message ->
                        message.local || (message.seq > maxSeq && !fetchedKeys.contains(message.key))
                    }
                    messages = normalizeMessages(collected + extras)
                    historyComplete = complete
                    streamingText = null
                    streamingAttempt = null
                    preloadTranslations()
                }
            } catch (e: ApiException) {
                if (token == messageLoadToken) notifyError("加载消息失败：" + e.message)
            } finally {
                if (token == messageLoadToken) messagesLoading = false
            }
        }
    }

    private fun upsertSession(session: Session) {
        if (session.id.isEmpty()) return
        val exists = sessions.any { it.id == session.id }
        val list = if (exists) {
            sessions.map { if (it.id == session.id) session else it }
        } else {
            sessions + session
        }
        sessions = list.sortedByDescending { it.updatedAt }
        val current = currentSession
        if (current != null && current.id == session.id) currentSession = session
    }

    /** 用列表里的最新状态覆盖当前会话（running / title / updatedAt / archived）。 */
    private fun syncCurrentSession() {
        val id = openSessionId ?: return
        val fresh = sessions.firstOrNull { it.id == id }
            ?: archivedSessions.firstOrNull { it.id == id }
            ?: return
        currentSession = fresh
    }

    // ---------- 更早历史（首轮跳转按需加载） ----------

    /**
     * 拉取当前会话更早的全部历史并前插到 messages。
     * 聊天页只预加载最近 60 条，点「1 首轮」或更早的 -N 时需要先把旧轮次补回来。
     */
    fun loadAllHistory() {
        val client = api ?: return
        val sessionId = openSessionId ?: return
        if (historyLoading || historyComplete) return
        historyLoading = true
        scope.launch {
            try {
                var before = messages.firstOrNull { it.seq > 0L }?.seq
                val collected = ArrayList<Message>()
                var rounds = 0
                while (before != null && before > 0L && rounds < 30) {
                    rounds += 1
                    val page = client.messages(sessionId, 200, before)
                    if (page.messages.isEmpty()) {
                        historyComplete = true
                        break
                    }
                    val oldest = page.messages.firstOrNull { it.seq > 0L }?.seq
                    collected.addAll(0, page.messages)
                    if (!page.hasMore || oldest == null || oldest >= before) {
                        historyComplete = true
                        break
                    }
                    before = oldest
                }
                if (openSessionId == sessionId && collected.isNotEmpty()) {
                    val known = messages.map { it.key }.toSet()
                    messages = collected.filter { !known.contains(it.key) } + messages
                    preloadTranslations()
                }
            } catch (e: ApiException) {
                notifyError("加载更早历史失败：" + e.message)
            } finally {
                historyLoading = false
            }
        }
    }

    // ---------- 翻译（runcode 标题 / 思考内容） ----------

    /** 已缓存的译文；null 表示未翻译、正在翻译或翻译失败。 */
    fun translationFor(text: String): String? = translations[text]

    /** 请求翻译一段文本：同一文本只请求一次，失败静默保留原文。 */
    fun requestTranslation(text: String) {
        val provider = translateProvider
        if (provider == Prefs.TRANSLATE_OFF) return
        val trimmed = text.trim()
        if (trimmed.isEmpty() || !Translator.needsTranslation(trimmed)) return
        if (translations.containsKey(trimmed) || translationInFlight.contains(trimmed)) return
        // 优先复用磁盘缓存（filesDir/tmp/translate），命中就不发网络请求。
        val app = appContext
        if (app != null) {
            val cached = TranslationStore.read(app, provider, trimmed)
            if (cached != null) {
                translations = translations + (trimmed to cached)
                return
            }
        }
        if (!translationInFlight.add(trimmed)) return
        scope.launch {
            try {
                val result = Translator.translate(provider, trimmed)
                if (result != null && provider == translateProvider) {
                    translations = translations + (trimmed to result)
                    app?.let { TranslationStore.write(it, provider, trimmed, result) }
                }
            } finally {
                translationInFlight.remove(trimmed)
            }
        }
    }

    /** 把当前会话消息里「思考」与 run_code 标题的磁盘译文读回内存（不访问网络）。 */
    private fun preloadTranslations() {
        val app = appContext ?: return
        val provider = translateProvider
        if (provider == Prefs.TRANSLATE_OFF) return
        val snapshot = messages
        if (snapshot.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val loaded = HashMap<String, String>()
            for (message in snapshot) {
                val reasoning = message.reasoning.trim()
                if (reasoning.isNotEmpty() && Translator.needsTranslation(reasoning)) {
                    TranslationStore.read(app, provider, reasoning)?.let { loaded[reasoning] = it }
                }
                for (call in message.toolCalls) {
                    if (call.name == "run_code" && call.displaySubtitle.isNotBlank()) {
                        val text = call.displaySubtitle.trim()
                        if (Translator.needsTranslation(text)) {
                            TranslationStore.read(app, provider, text)?.let { loaded[text] = it }
                        }
                    }
                }
            }
            if (loaded.isEmpty()) return@launch
            withContext(Dispatchers.Main) {
                if (provider != translateProvider) return@withContext
                val merged = LinkedHashMap(translations)
                for ((key, value) in loaded) {
                    if (!merged.containsKey(key)) merged[key] = value
                }
                translations = merged
            }
        }
    }

    /** 重新统计 tmp/sessions 下的会话数/占用（IO 线程）。 */
    fun refreshSessionCacheStats() {
        val app = appContext ?: return
        scope.launch {
            val stats = withContext(Dispatchers.IO) { SessionStore.stats(app) }
            sessionCacheCount = stats.first
            sessionCacheBytes = stats.second
        }
    }

    /**
     * 设置页「清除服务端不存在的会话文件」：
     * 先向服务端拉取全部会话（含归档、未分组），再删除缓存里对应 id 已不存在的会话目录。
     * 拉取失败时不做任何删除。
     */
    fun clearMissingSessionCaches() {
        val app = appContext ?: return
        val client = api
        if (client == null) {
            notifyError("未连接，无法获取服务端会话列表")
            return
        }
        if (sessionCacheClearing) return
        sessionCacheClearing = true
        scope.launch {
            try {
                val ids = client.sessions(archived = true, all = true).mapTo(HashSet()) { it.id }
                val cleaned = withContext(Dispatchers.IO) {
                    cacheCall { SessionStore.deleteOrphans(app, ids) }
                }
                val iterator = cacheSeqBySession.keys.iterator()
                while (iterator.hasNext()) {
                    if (!ids.contains(iterator.next())) iterator.remove()
                }
                val open = openCache
                if (open != null && !ids.contains(open.sessionId)) open.ready = false
                refreshSessionCacheStats()
                notifyError(
                    "已清除 " + cleaned.sessions.toString() + " 个服务端不存在的会话缓存（" +
                        formatBytes(cleaned.bytes) + "）",
                )
            } catch (e: ApiException) {
                notifyError("清除会话缓存失败：" + e.message)
            } catch (e: Exception) {
                notifyError("清除会话缓存失败：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                sessionCacheClearing = false
            }
        }
    }

    fun refreshTranslationCacheStats() {
        val app = appContext ?: return
        val (count, bytes) = TranslationStore.stats(app)
        translationCacheCount = count
        translationCacheBytes = bytes
    }

    /** 清空 filesDir/tmp/translate 下的译文文件，并清掉内存里的译文。 */
    fun clearTranslationCache() {
        val app = appContext ?: return
        TranslationStore.clear(app)
        translations = emptyMap()
        refreshTranslationCacheStats()
        notifyError("翻译缓存已清空")
    }

    /** 设置页「翻译引擎」：立即写 Prefs 并清空旧译文缓存。 */
    fun updateTranslateProvider(provider: String) {
        val normalized = when (provider) {
            Prefs.TRANSLATE_BING, Prefs.TRANSLATE_GOOGLE -> provider
            else -> Prefs.TRANSLATE_OFF
        }
        if (normalized == translateProvider) return
        translateProvider = normalized
        translations = emptyMap()
        translationInFlight.clear()
        appContext?.let { Prefs.get(it).setTranslateProvider(normalized) }
    }

    fun notifyError(message: String) {
        noticeSeq += 1
        notice = UiNotice(noticeSeq, message)
    }

    /**
     * 取出尚未展示过的最新提示并标记为已展示（同一条只弹一次）。
     * 不在这里清空 notice，避免 effect 因状态变化被重启而取消正在显示的 Snackbar。
     */
    fun takeNotice(): String? {
        val item = notice ?: return null
        if (item.id <= shownNoticeId) return null
        shownNoticeId = item.id
        return item.message
    }

    /** 丢弃当前提示（断开连接时用）。 */
    fun clearNotice() {
        notice = null
    }
}

/** 附件读取失败；message 已经是可直接展示的中文提示。 */
private class AttachmentException(override val message: String) : Exception(message)
