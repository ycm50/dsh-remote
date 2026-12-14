package com.dsh.remote.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.remote.data.AttachmentKind
import com.dsh.remote.data.DeliverableFile
import com.dsh.remote.data.Message
import com.dsh.remote.data.MessageImage
import com.dsh.remote.data.PendingAttachment
import com.dsh.remote.data.RemoteApp

/**
 * 聊天页：历史 + SSE 增量 + 流式气泡 + 发送 / 停止。
 * 消息流按桌面端样式：用户右对齐气泡、助手左对齐平铺 markdown、工具调用行内折叠、按轮次分隔。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: RemoteApp) {
    val session = app.currentSession
    if (session == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("没有打开的会话")
        }
        return
    }

    BackHandler { app.closeSession() }

    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var draft by rememberSaveable(session.id) { mutableStateOf("") }
    var lastCount by remember { mutableStateOf(0) }

    val notice = app.notice
    LaunchedEffect(notice) {
        val message = app.takeNotice() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
    }

    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) app.addAttachment(context, uri, AttachmentKind.IMAGE)
    }
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) app.addAttachment(context, uri)
    }

    val chatItems = remember(app.messages, session.running) {
        buildChatItems(app.messages, session.running)
    }
    val streamingText = app.streamingText
    val itemCount = chatItems.size + (if (streamingText != null) 1 else 0)
    // 交付文件区块固定排在消息流末尾；没有文件时不占位。
    val hasDeliverables = app.deliverables.isNotEmpty()
    val totalCount = itemCount + (if (hasDeliverables) 1 else 0)
    val streamTick = (streamingText?.length ?: 0) / 120
    LaunchedEffect(totalCount, streamTick) {
        if (totalCount > 0) {
            val target = totalCount - 1
            if (totalCount - lastCount > 2) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
            lastCount = totalCount
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    TextButton(onClick = { app.closeSession() }) {
                        Text("返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = session.displayTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                session.running -> "运行中"
                                !app.eventsOnline -> "离线，正在重连…"
                                else -> "空闲"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                session.running -> RunningGreen
                                !app.eventsOnline -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { app.refreshDeliverables(force = true) }) {
                        Text("刷新")
                    }
                    if (session.running) {
                        TextButton(onClick = { app.stop() }) {
                            Text("停止", color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            if (!app.eventsOnline) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        text = "实时连接已断开，正在重连…",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when {
                    chatItems.isEmpty() && app.messagesLoading -> {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }

                    chatItems.isEmpty() && streamingText == null && !hasDeliverables -> {
                        Text(
                            text = "还没有消息，发一条试试。",
                            modifier = Modifier.align(Alignment.Center),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(chatItems, key = { it.key }) { entry ->
                                ChatItemView(entry, app, session.id)
                            }
                            if (streamingText != null) {
                                item(key = "streaming") {
                                    StreamingView(streamingText ?: "")
                                }
                            }
                            if (hasDeliverables) {
                                item(key = "deliverables") {
                                    DeliverablesSection(app)
                                }
                            }
                        }
                    }
                }
            }

            InputBar(
                draft = draft,
                attachments = app.pendingAttachments,
                attachmentBusy = app.attachmentBusy,
                onDraftChange = { draft = it },
                onAddImage = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onAddFile = { filePicker.launch(arrayOf("*/*")) },
                onRemoveAttachment = { app.removeAttachment(it) },
                onSend = { text ->
                    draft = ""
                    app.send(text)
                },
            )
        }
    }
}

@Composable
private fun ChatItemView(item: ChatItem, app: RemoteApp, sessionId: String) {
    when (item) {
        is ChatItem.TurnHeader -> TurnHeaderView(item)
        is ChatItem.UserMessageItem -> UserMessageView(item.message, app, sessionId)
        is ChatItem.AssistantMessageItem -> AssistantMessageView(item.message)
        is ChatItem.ToolGroupItem -> ToolGroupView(item, app, sessionId)
        is ChatItem.NoticeItem -> NoticeView(item.message)
        is ChatItem.ToolOutputItem -> ToolOutputItemView(item.message, app, sessionId)
    }
}

@Composable
private fun TurnHeaderView(item: ChatItem.TurnHeader) {
    val label = if (item.ongoing) {
        "第 " + item.turn.toString() + " 轮 · 进行中"
    } else {
        "第 " + item.turn.toString() + " 轮 · 用时 " + formatDuration(item.durationMs)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun UserMessageView(message: Message, app: RemoteApp, sessionId: String) {
    // 系统注入消息同样可以带图片（document_render 等），一并渲染。
    val showImages = message.images.isNotEmpty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = if (showImages) 420.dp else 320.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (message.synthetic) {
                    Text(
                        text = "系统注入",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                if (showImages) {
                    // 图片显示在文本上方，[图片] 占位文本照旧保留。
                    MessageImagesView(
                        images = message.images,
                        sessionId = sessionId,
                        app = app,
                    )
                    if (message.text.isNotBlank()) Spacer(Modifier.height(6.dp))
                }
                if (message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (message.local) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "发送中…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
        val time = clockTime(message.time)
        if (time.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = time,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 气泡内的图片缩略图：一行最多两张，超出换行；每张最大 200dp，按服务端给的尺寸等比缩放。
 * 点击任意一张弹全屏黑底大图。
 */
@Composable
private fun MessageImagesView(images: List<MessageImage>, sessionId: String, app: RemoteApp) {
    var viewer by remember { mutableStateOf<ImageBitmap?>(null) }
    val gap = 6.dp
    BoxWithConstraints {
        val cell = minOf(200.dp, (maxWidth - gap) / 2)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in images.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (image in row) {
                        MessageImageView(
                            image = image,
                            sessionId = sessionId,
                            app = app,
                            maxCell = cell,
                            onOpen = { bitmap -> viewer = bitmap },
                        )
                    }
                }
            }
        }
    }
    val shown = viewer
    if (shown != null) {
        FullScreenImage(bitmap = shown, onDismiss = { viewer = null })
    }
}

/** 单张缩略图：加载中显示 60dp 占位 + spinner；失败显示「重试」；成功后按比例显示。 */
@Composable
private fun MessageImageView(
    image: MessageImage,
    sessionId: String,
    app: RemoteApp,
    maxCell: Dp,
    onOpen: (ImageBitmap) -> Unit,
) {
    val bitmap = app.imageFor(sessionId, image)
    val error = app.imageError(sessionId, image)
    val loading = app.imageLoading(sessionId, image)
    // 开了「仅 Wi-Fi」且当前不是 Wi-Fi 时不自动拉图，只显示可点的占位。
    val autoAllowed = app.canAutoLoadImages()
    val retry = { app.ensureImage(sessionId, image) }

    LaunchedEffect(sessionId, image.id, autoAllowed) {
        if (autoAllowed && app.imageFor(sessionId, image) == null) retry()
    }

    val shape = RoundedCornerShape(8.dp)
    when {
        bitmap != null -> {
            val size = imageCellSize(image, maxCell)
            Image(
                bitmap = bitmap,
                contentDescription = image.name.ifBlank { "图片" },
                modifier = Modifier
                    .size(size.first, size.second)
                    .clip(shape)
                    .clickable { onOpen(bitmap) },
                contentScale = ContentScale.Crop,
            )
        }

        error != null -> {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable { retry() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "重试",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        else -> {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable(enabled = !autoAllowed) { retry() },
                contentAlignment = Alignment.Center,
            ) {
                if (autoAllowed || loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(
                        text = "点开",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 点开大图：黑底全屏，点任意处关闭。 */
@Composable
private fun FullScreenImage(bitmap: ImageBitmap, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = bitmap,
                contentDescription = "图片预览",
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/**
 * 缩略图尺寸：按 width/height 等比缩到 maxCell 以内（不放大）；
 * 服务端没给尺寸时退回正方形占位。
 */
private fun imageCellSize(image: MessageImage, maxCell: Dp): Pair<Dp, Dp> {
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0) {
        val side = minOf(maxCell, 140.dp)
        return side to side
    }
    val scale = minOf(maxCell.value / width.toFloat(), maxCell.value / height.toFloat(), 1f)
    return (width * scale).dp to (height * scale).dp
}

@Composable
private fun AssistantMessageView(message: Message) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        if (message.reasoning.isNotBlank()) {
            ReasoningSection(message.reasoning)
            Spacer(Modifier.height(6.dp))
        }
        if (message.text.isNotBlank()) {
            MarkdownText(
                markdown = message.text,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (message.interrupted) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "已中止",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ReasoningSection(reasoning: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = if (expanded) "▾ 思考" else "▸ 思考",
            modifier = Modifier.clickable { expanded = !expanded },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = reasoning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 60,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 一组工具调用：组头（运行命令 ×3）+ 组内每行，组与组之间额外留 8dp。 */
@Composable
private fun ToolGroupView(group: ChatItem.ToolGroupItem, app: RemoteApp, sessionId: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Text(
            text = if (group.runs.size > 1) {
                group.label + " ×" + group.runs.size.toString()
            } else {
                group.label
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        for (run in group.runs) {
            ToolCallBlock(run, app, sessionId)
        }
    }
}

/**
 * 单条工具调用：标题 + 灰色小字工具名 + subtitle（没有就退回参数首行预览）。
 * 点击展开完整参数；输出沿用「输出 N 字 · 点击展开」。
 */
@Composable
private fun ToolCallBlock(run: ToolRun, app: RemoteApp, sessionId: String) {
    var argumentsExpanded by remember(run.call.id) { mutableStateOf(false) }
    var outputExpanded by remember(run.call.id) { mutableStateOf(false) }
    val arguments = run.call.arguments.trim()
    val subtitle = run.call.displaySubtitle.ifEmpty { previewArguments(arguments, 70) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, top = 3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { argumentsExpanded = !argumentsExpanded },
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = "⏺",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = run.call.displayTitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (run.call.title.isNotBlank() && run.call.name.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = run.call.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (argumentsExpanded) 4 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (argumentsExpanded) "▾" else "▸",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (argumentsExpanded) {
            if (arguments.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = arguments,
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "（无参数）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val result = run.result
        if (result != null) {
            val resultText = result.text.trim()
            val resultColor = if (result.isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
            if (result.images.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                MessageImagesView(images = result.images, sessionId = sessionId, app = app)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = when {
                    outputExpanded && resultText.isNotEmpty() -> "收起输出"
                    resultText.isEmpty() -> "输出为空"
                    else -> "输出 " + resultText.length.toString() + " 字 · 点击展开"
                },
                modifier = Modifier.clickable(enabled = resultText.isNotEmpty()) {
                    outputExpanded = !outputExpanded
                },
                style = MaterialTheme.typography.labelSmall,
                color = resultColor,
            )
            if (outputExpanded && resultText.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = clipText(resultText),
                        modifier = Modifier.padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = resultColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolOutputItemView(message: Message, app: RemoteApp, sessionId: String) {
    var expanded by remember { mutableStateOf(false) }
    val text = message.text.trim()
    val color = if (message.isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        Text(
            text = "⏺ " + (message.toolTitle?.takeIf { it.isNotBlank() } ?: message.toolName ?: "tool") + (if (expanded) " · 收起输出" else " · 展开输出 (" + text.length.toString() + " 字)"),
            modifier = Modifier.clickable { expanded = !expanded },
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
        if (message.images.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            MessageImagesView(images = message.images, sessionId = sessionId, app = app)
        }
        if (expanded && text.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = clipText(text),
                    modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = color,
                )
            }
        }
    }
}

@Composable
private fun NoticeView(message: Message) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Text(
                text = message.text,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StreamingView(text: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "正在生成…",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (text.isEmpty()) "…" else text + "▍",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun InputBar(
    draft: String,
    attachments: List<PendingAttachment>,
    attachmentBusy: Boolean,
    onDraftChange: (String) -> Unit,
    onAddImage: () -> Unit,
    onAddFile: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSend: (String) -> Unit,
) {
    val canSend = draft.isNotBlank() || attachments.isNotEmpty()
    Surface(tonalElevation = 3.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            if (attachments.isNotEmpty() || attachmentBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (attachment in attachments) {
                        AttachmentChip(
                            attachment = attachment,
                            onRemove = { onRemoveAttachment(attachment.id) },
                        )
                    }
                    if (attachmentBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "读取中…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Box {
                    var menuOpen by remember { mutableStateOf(false) }
                    TextButton(
                        onClick = { menuOpen = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    ) {
                        Text("＋", style = MaterialTheme.typography.titleLarge)
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("图片") },
                            onClick = {
                                menuOpen = false
                                onAddImage()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("文件") },
                            onClick = {
                                menuOpen = false
                                onAddFile()
                            },
                        )
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("输入消息…") },
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) onSend(draft) },
                    ),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { if (canSend) onSend(draft) },
                    enabled = canSend,
                    modifier = Modifier.height(56.dp),
                ) {
                    Text("发送")
                }
            }
        }
    }
}

/** 输入框上方的附件 chip：文件名 + 大小 + × 删除。 */
@Composable
private fun AttachmentChip(attachment: PendingAttachment, onRemove: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = attachment.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = attachment.displaySize,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "×",
                modifier = Modifier
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 消息流末尾的「交付文件」区块：标题 + 卡片列表。 */
@Composable
private fun DeliverablesSection(app: RemoteApp) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "交付文件",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = app.deliverables.size.toString() + " 个",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (app.deliverablesLoading) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        for (file in app.deliverables) {
            DeliverableCard(
                file = file,
                downloading = app.isDeliverableDownloading(file.path),
                opening = app.isDeliverableOpening(file.path),
                onDownload = { app.downloadDeliverable(context, file) },
                onOpen = { app.openDeliverable(context, file) },
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 单张交付文件卡片：类型徽标 + 两行文字 + 下载 / 打开；exists=false 时置灰并禁用按钮。 */
@Composable
private fun DeliverableCard(
    file: DeliverableFile,
    downloading: Boolean,
    opening: Boolean,
    onDownload: () -> Unit,
    onOpen: () -> Unit,
) {
    val enabled = file.exists
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                .alpha(if (enabled) 1f else 0.45f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileTypeBadge(label = file.badge)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = file.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onDownload, enabled = enabled && !downloading) {
                if (downloading) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text("下载", style = MaterialTheme.typography.labelMedium)
                }
            }
            TextButton(onClick = onOpen, enabled = enabled && !opening && !downloading) {
                if (opening) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Text("打开", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** 文件类型徽标：40dp 圆角方块 + 扩展名文字，按类型着色（PDF 红底）。 */
@Composable
private fun FileTypeBadge(label: String) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(badgeColor(label)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
        )
    }
}

private fun badgeColor(label: String): Color = when (label) {
    "PDF" -> Color(0xFFC62828)
    "DOC", "DOCX", "RTF", "TXT", "MD" -> Color(0xFF1565C0)
    "XLS", "XLSX", "CSV" -> Color(0xFF2E7D32)
    "PPT", "PPTX" -> Color(0xFFEF6C00)
    "PNG", "JPG", "JPEG", "WEBP", "GIF", "BMP", "HEIC", "SVG" -> Color(0xFF6A1B9A)
    "ZIP", "RAR", "7Z", "GZ", "TAR" -> Color(0xFF5D4037)
    else -> Color(0xFF546E7A)
}
