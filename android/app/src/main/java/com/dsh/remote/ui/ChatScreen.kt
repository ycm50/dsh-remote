package com.dsh.remote.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.remote.data.AttachmentKind
import com.dsh.remote.data.Message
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
    val streamTick = (streamingText?.length ?: 0) / 120
    LaunchedEffect(itemCount, streamTick) {
        if (itemCount > 0) {
            val target = itemCount - 1
            if (itemCount - lastCount > 2) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
            lastCount = itemCount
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

                    chatItems.isEmpty() && streamingText == null -> {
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
                                ChatItemView(entry)
                            }
                            if (streamingText != null) {
                                item(key = "streaming") {
                                    StreamingView(streamingText ?: "")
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
private fun ChatItemView(item: ChatItem) {
    when (item) {
        is ChatItem.TurnHeader -> TurnHeaderView(item)
        is ChatItem.UserMessageItem -> UserMessageView(item.message)
        is ChatItem.AssistantMessageItem -> AssistantMessageView(item.message, item.tools)
        is ChatItem.NoticeItem -> NoticeView(item.message)
        is ChatItem.ToolOutputItem -> ToolOutputItemView(item.message)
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
private fun UserMessageView(message: Message) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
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
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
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

@Composable
private fun AssistantMessageView(message: Message, tools: List<ToolRun>) {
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
        if (tools.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            for (run in tools) {
                ToolCallBlock(run)
            }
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

@Composable
private fun ToolCallBlock(run: ToolRun) {
    var argumentsExpanded by remember { mutableStateOf(false) }
    var outputExpanded by remember { mutableStateOf(false) }
    val arguments = run.call.arguments.trim()
    val preview = previewArguments(arguments)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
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
            Text(
                text = run.call.name.ifBlank { "tool" },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!argumentsExpanded && preview.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = preview,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
private fun ToolOutputItemView(message: Message) {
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
            text = "⏺ " + (message.toolName ?: "tool") + (if (expanded) " · 收起输出" else " · 展开输出 (" + text.length.toString() + " 字)"),
            modifier = Modifier.clickable { expanded = !expanded },
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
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
