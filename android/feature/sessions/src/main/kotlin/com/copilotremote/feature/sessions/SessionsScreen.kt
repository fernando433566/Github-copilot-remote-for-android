package com.copilotremote.feature.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.copilotremote.core.designsystem.R as DsR
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copilotremote.core.designsystem.CopilotColors
import com.copilotremote.core.model.ProjectFolder
import com.copilotremote.core.model.SessionSummary

@Composable
fun SessionsScreen(
    sessions: List<SessionSummary>,
    activeSessionId: String?,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenSession: (SessionSummary) -> Unit,
    onDeleteSession: (SessionSummary) -> Unit,
    onNewSession: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var sessionToDelete by remember { mutableStateOf<SessionSummary?>(null) }
    val filtered = remember(sessions, query) {
        if (query.isBlank()) sessions
        else sessions.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.cwd.contains(query, ignoreCase = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CopilotColors.Obsidian),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(DsR.string.sessions_title),
                    color = CopilotColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(DsR.string.action_refresh),
                        tint = CopilotColors.TextSecondary,
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(DsR.string.sessions_search_placeholder)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CopilotColors.AccentBlue,
                    unfocusedBorderColor = CopilotColors.BorderSubtle,
                    focusedContainerColor = CopilotColors.CardSurface,
                    unfocusedContainerColor = CopilotColors.CardSurface,
                    focusedTextColor = CopilotColors.TextPrimary,
                    unfocusedTextColor = CopilotColors.TextPrimary,
                ),
            )

            Spacer(Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            tint = CopilotColors.TextMuted,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = if (sessions.isEmpty()) {
                                stringResource(DsR.string.sessions_empty)
                            } else {
                                stringResource(DsR.string.sessions_no_matches)
                            },
                            color = CopilotColors.TextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 92.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = { it.id }) { session ->
                        val isActive = session.id == activeSessionId
                        val folderName = session.cwd.trimEnd('/').substringAfterLast('/').ifBlank { session.cwd }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenSession(session) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (isActive) CopilotColors.NavPillActive else CopilotColors.CardSurface,
                            border = BorderStroke(
                                1.dp,
                                if (isActive) CopilotColors.AccentBlue.copy(alpha = 0.6f) else CopilotColors.BorderSubtle,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = session.title,
                                        color = CopilotColors.TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { sessionToDelete = session },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(DsR.string.sessions_delete_title),
                                            tint = CopilotColors.TextMuted,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = CopilotColors.AccentBlue,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = folderName,
                                        color = CopilotColors.TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = session.updatedAt.take(16).replace("T", " "),
                                        color = CopilotColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = onNewSession,
            containerColor = CopilotColors.AccentBlue,
            contentColor = CopilotColors.Obsidian,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(DsR.string.sessions_new))
        }
    }

    if (sessionToDelete != null) {
        val target = sessionToDelete!!
        AlertDialog(
            onDismissRequest = { sessionToDelete = null },
            containerColor = CopilotColors.SurfaceDark,
            title = { Text(stringResource(DsR.string.sessions_delete_title), color = CopilotColors.TextPrimary) },
            text = {
                Text(
                    stringResource(DsR.string.sessions_delete_confirm, target.title),
                    color = CopilotColors.TextSecondary,
                    fontSize = 13.5.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteSession(target)
                        sessionToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CopilotColors.AccentRed,
                        contentColor = androidx.compose.ui.graphics.Color.White,
                    ),
                ) { Text(stringResource(DsR.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { sessionToDelete = null }) {
                    Text(stringResource(DsR.string.action_cancel), color = CopilotColors.TextSecondary)
                }
            },
        )
    }
}

@Composable
fun ProjectsScreen(
    projectsRoot: String,
    projects: List<ProjectFolder>,
    selectedPath: String?,
    onStartInProject: (ProjectFolder) -> Unit,
    onUpdateProjectsRoot: (String) -> Unit,
    onCreateProject: (String) -> Unit,
) {
    var showEditRootDialog by remember { mutableStateOf(false) }
    var showCreateProjectDialog by remember { mutableStateOf(false) }
    var rootDraft by remember(projectsRoot) { mutableStateOf(projectsRoot) }
    var newProjectName by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CopilotColors.Obsidian),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Text(
                text = stringResource(DsR.string.projects_title),
                color = CopilotColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            )

            // Configurable Projects Root card
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(16.dp),
                color = CopilotColors.CardSurface,
                border = BorderStroke(1.dp, CopilotColors.AccentBlue.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CreateNewFolder,
                        contentDescription = null,
                        tint = CopilotColors.AccentMint,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(DsR.string.projects_root_label),
                            color = CopilotColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = projectsRoot.ifBlank { stringResource(DsR.string.projects_root_unset) },
                            color = CopilotColors.TextPrimary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = {
                            rootDraft = projectsRoot
                            showEditRootDialog = true
                        },
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, tint = CopilotColors.AccentBlue, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text(stringResource(DsR.string.action_edit), color = CopilotColors.AccentBlue, fontSize = 13.sp)
                    }
                }
            }

            Text(
                text = stringResource(DsR.string.projects_hint),
                color = CopilotColors.TextSecondary,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )

            if (projects.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(DsR.string.projects_empty), color = CopilotColors.TextMuted)
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(projects, key = { it.path }) { folder ->
                        val selected = folder.path == selectedPath
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onStartInProject(folder) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) CopilotColors.NavPillActive else CopilotColors.CardSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) CopilotColors.AccentMint.copy(alpha = 0.6f) else CopilotColors.BorderSubtle,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = if (selected) CopilotColors.AccentMint else CopilotColors.AccentBlue,
                                    modifier = Modifier.size(24.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.name,
                                        color = CopilotColors.TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = folder.path,
                                        color = CopilotColors.TextMuted,
                                        fontSize = 11.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = {
                newProjectName = ""
                showCreateProjectDialog = true
            },
            containerColor = CopilotColors.ComposerGlowGreen,
            contentColor = androidx.compose.ui.graphics.Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp),
        ) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(DsR.string.projects_new_title))
        }
    }

    if (showEditRootDialog) {
        AlertDialog(
            onDismissRequest = { showEditRootDialog = false },
            containerColor = CopilotColors.SurfaceDark,
            title = { Text(stringResource(DsR.string.projects_root_label), color = CopilotColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(DsR.string.projects_edit_root_desc),
                        color = CopilotColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = rootDraft,
                        onValueChange = { rootDraft = it },
                        singleLine = true,
                        placeholder = { Text("/path/to/projects") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CopilotColors.AccentBlue,
                            unfocusedBorderColor = CopilotColors.BorderSubtle,
                            focusedTextColor = CopilotColors.TextPrimary,
                            unfocusedTextColor = CopilotColors.TextPrimary,
                        ),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (rootDraft.isNotBlank()) {
                            onUpdateProjectsRoot(rootDraft.trim())
                        }
                        showEditRootDialog = false
                    },
                    enabled = rootDraft.isNotBlank(),
                ) { Text(stringResource(DsR.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showEditRootDialog = false }) {
                    Text(stringResource(DsR.string.action_cancel), color = CopilotColors.TextSecondary)
                }
            },
        )
    }

    if (showCreateProjectDialog) {
        val previewPath = if (projectsRoot.isBlank()) {
            newProjectName.trim()
        } else {
            "${projectsRoot.trimEnd('/')}/${newProjectName.trim().ifBlank { "<name>" }}"
        }
        AlertDialog(
            onDismissRequest = { showCreateProjectDialog = false },
            containerColor = CopilotColors.SurfaceDark,
            title = { Text(stringResource(DsR.string.projects_new_title), color = CopilotColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(DsR.string.projects_new_desc),
                        color = CopilotColors.TextSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = newProjectName,
                        onValueChange = { newProjectName = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(DsR.string.projects_new_placeholder)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CopilotColors.ComposerGlowGreen,
                            unfocusedBorderColor = CopilotColors.BorderSubtle,
                            focusedTextColor = CopilotColors.TextPrimary,
                            unfocusedTextColor = CopilotColors.TextPrimary,
                        ),
                    )
                    Text(
                        text = previewPath,
                        color = CopilotColors.AccentMint,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newProjectName.isNotBlank()) {
                            onCreateProject(newProjectName.trim())
                        }
                        showCreateProjectDialog = false
                    },
                    enabled = newProjectName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CopilotColors.ComposerGlowGreen,
                        contentColor = androidx.compose.ui.graphics.Color.White,
                    ),
                ) { Text(stringResource(DsR.string.projects_create_and_open)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProjectDialog = false }) {
                    Text(stringResource(DsR.string.action_cancel), color = CopilotColors.TextSecondary)
                }
            },
        )
    }
}
