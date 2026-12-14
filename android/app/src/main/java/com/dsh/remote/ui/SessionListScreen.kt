package com.dsh.remote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.remote.data.RemoteApp
import com.dsh.remote.data.Session
import com.dsh.remote.data.SessionGroup

/**
 * 会话列表：按工作区分组（参考桌面端侧栏），右上角可切到「已归档」视图。
 * 会话行长按弹出归档 / 取消归档菜单。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionListScreen(app: RemoteApp, onExit: () -> Unit) {
    val archivedMode = app.showArchived
    BackHandler {
        if (archivedMode) {
            app.switchArchived(false)
        } else {
            onExit()
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val notice = app.notice
    LaunchedEffect(notice) {
        val message = app.takeNotice() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
    }

    val groups = app.sessionGroups()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (archivedMode) {
                        TextButton(onClick = { app.switchArchived(false) }) {
                            Text("返回")
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = if (archivedMode) "已归档" else "工作区",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        val subtitle = when {
                            !app.eventsOnline -> "实时连接已断开，正在重连…"
                            archivedMode -> "共 " + app.archivedSessions.size.toString() + " 个会话"
                            app.serverVersion.isNotBlank() -> app.serverName + " v" + app.serverVersion
                            else -> ""
                        }
                        if (subtitle.isNotEmpty()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (app.eventsOnline) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    TextButton(
                        onClick = { app.refreshList() },
                        enabled = !app.sessionsLoading && !app.archivedLoading,
                    ) {
                        Text("刷新")
                    }
                    if (!archivedMode) {
                        TextButton(onClick = { app.switchArchived(true) }) {
                            Text("已归档")
                        }
                        TextButton(onClick = { app.disconnect() }) {
                            Text("断开")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (!archivedMode && app.workspaces.isEmpty()) {
                ExtendedFloatingActionButton(
                    text = { Text("新建会话") },
                    icon = { Text("＋", style = MaterialTheme.typography.titleMedium) },
                    onClick = { app.createSession() },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (archivedMode) {
                ArchivedList(app)
            } else {
                WorkspaceList(app, groups)
            }
        }
    }
}

@Composable
private fun WorkspaceList(app: RemoteApp, groups: List<SessionGroup>) {
    if (app.workspacesLoading && app.workspaces.isEmpty() && app.sessions.isEmpty()) {
        Box(Modifier.fillMaxSize()) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        for (group in groups) {
            item(key = "workspace-" + group.key) {
                WorkspaceHeader(
                    group = group,
                    onCreate = { app.createSession(group.workspaceId) },
                )
            }
            items(group.sessions, key = { it.id }) { session ->
                SessionRow(
                    session = session,
                    archivedMode = false,
                    onClick = { app.openSession(session) },
                    onToggleArchive = { app.archiveSession(session.id) },
                )
            }
        }
        if (app.sessions.isEmpty()) {
            item(key = "empty-hint") {
                EmptyHint(
                    text = if (app.workspaces.isEmpty()) {
                        "还没有工作区或会话。"
                    } else {
                        "还没有会话，点工作区右侧的 ＋ 新建。"
                    },
                )
            }
        }
        item(key = "bottom-space") { Spacer(Modifier.height(96.dp)) }
    }
}

@Composable
private fun ArchivedList(app: RemoteApp) {
    when {
        app.archivedSessions.isEmpty() && app.archivedLoading -> {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }

        app.archivedSessions.isEmpty() -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyHint(text = "没有已归档的会话。")
            }
        }

        else -> {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(app.archivedSessions, key = { it.id }) { session ->
                    SessionRow(
                        session = session,
                        archivedMode = true,
                        onClick = { app.openSession(session) },
                        onToggleArchive = { app.unarchiveSession(session.id) },
                    )
                }
                item(key = "bottom-space") { Spacer(Modifier.height(96.dp)) }
            }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WorkspaceHeader(group: SessionGroup, onCreate: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp, top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FolderGlyph(
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = group.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (group.subtitle.isNotBlank()) {
                Text(
                    text = group.subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TextButton(
            onClick = onCreate,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text("＋", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** 文件夹图标：用 Path 画，避免依赖图标库。 */
@Composable
private fun FolderGlyph(modifier: Modifier = Modifier, tint: Color) {
    Canvas(modifier) {
        val width = size.width
        val height = size.height
        val path = Path()
        path.moveTo(width * 0.06f, height * 0.30f)
        path.lineTo(width * 0.40f, height * 0.30f)
        path.lineTo(width * 0.50f, height * 0.44f)
        path.lineTo(width * 0.94f, height * 0.44f)
        path.lineTo(width * 0.94f, height * 0.80f)
        path.lineTo(width * 0.06f, height * 0.80f)
        path.close()
        drawPath(path, color = tint)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    session: Session,
    archivedMode: Boolean,
    onClick: () -> Unit,
    onToggleArchive: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                )
                .padding(start = 36.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(
                        color = if (session.running) {
                            RunningGreen
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                        shape = CircleShape,
                    ),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text = session.displayTitle,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = relativeTime(session.updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            DropdownMenuItem(
                text = { Text(if (archivedMode) "取消归档" else "归档") },
                onClick = {
                    menuOpen = false
                    onToggleArchive()
                },
            )
        }
    }
}