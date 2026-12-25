package com.copilotremote.feature.chat

import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.copilotremote.core.designsystem.R as DsR
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copilotremote.core.designsystem.CopilotColors
import com.copilotremote.core.designsystem.ElicitationFormCard
import com.copilotremote.core.designsystem.MarkdownText
import com.copilotremote.core.designsystem.PermissionDialogCard
import com.copilotremote.core.designsystem.SelectorPill
import com.copilotremote.core.designsystem.StatusDot
import com.copilotremote.core.designsystem.ToolCallCard
import com.copilotremote.core.model.AccountInfo
import com.copilotremote.core.model.ChatMessage
import com.copilotremote.core.model.ConfigOption
import com.copilotremote.core.model.PendingElicitation
import com.copilotremote.core.model.PendingPermission
import com.copilotremote.core.model.ProjectFolder
import com.copilotremote.core.model.PromptAttachment
import com.copilotremote.core.model.SlashCommand
import com.copilotremote.core.network.ConnectionState
import java.util.Calendar

private enum class ActiveSheet { NONE, ACCOUNT, PROJECT, MODE, MODEL, PERMISSIONS }

data class ChatScreenState(
    val sessionId: String? = null,
    val sessionTitle: String = "",
    val projectsRoot: String = "",
    val selectedCwd: String = "",
    val activeAccount: String = "",
    val accounts: List<AccountInfo> = emptyList(),
    val projects: List<ProjectFolder> = emptyList(),
    val configOptions: List<ConfigOption> = emptyList(),
    val availableCommands: List<SlashCommand> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val pendingPermission: PendingPermission? = null,
    val pendingElicitation: PendingElicitation? = null,
    val isAgentRunning: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val bannerError: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    mascot: ImageBitmap?,
    state: ChatScreenState,
    onBackToSessions: () -> Unit,
    onOpenSettings: () -> Unit,
    onSendPrompt: (text: String, attachments: List<PromptAttachment>) -> Unit,
    onSteerPrompt: (text: String) -> Unit,
    onCancelTurn: () -> Unit,
    onSelectAccount: (login: String) -> Unit,
    onSelectProject: (folder: ProjectFolder) -> Unit,
    onCreateProject: (name: String) -> Unit,
    onSetConfigOption: (configId: String, value: String) -> Unit,
    onPermissionDecision: (requestId: String, optionId: String?, approved: Boolean) -> Unit,
    onElicitationRespond: (requestId: String, action: String, answer: String?) -> Unit,
    onDismissBanner: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var isFocused by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }
    val pendingAttachments = remember { mutableStateListOf<PromptAttachment>() }
    val listState = rememberLazyListState()
    val context = LocalContext.current

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "image/png"
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.size <= 6 * 1024 * 1024) {
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    pendingAttachments.add(PromptAttachment(mimeType = mime, dataB64 = b64, name = "Imagen"))
                }
            }
        }
    }

    val modeOpt = state.configOptions.firstOrNull { it.id == "mode" || it.category == "mode" }
    val modelOpt = state.configOptions.firstOrNull { it.id == "model" || it.category == "model" }
    val permOpt = state.configOptions.firstOrNull { it.id == "allow_all" || it.category == "permissions" }

    val modeLabel = modeOpt?.options?.firstOrNull { it.value == modeOpt.currentValue }?.name
        ?: "Agent"
    val modelLabel = modelOpt?.options?.firstOrNull { it.value == modelOpt.currentValue }?.name
        ?: "Auto"
    val defaultProjectLabel = stringResource(DsR.string.chat_pill_project)
    val defaultAccountLabel = stringResource(DsR.string.chat_pill_account)
    val projectLabel = state.selectedCwd.trimEnd('/').substringAfterLast('/').ifBlank { defaultProjectLabel }
    val accountLabel = state.activeAccount.ifBlank { defaultAccountLabel }
    val resolvedSessionTitle = state.sessionTitle.ifBlank { stringResource(DsR.string.sessions_new) }

    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.content?.length) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF0A0F1A),
                        CopilotColors.Obsidian,
                        Color(0xFF0B1420),
                    ),
                ),
            ),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar matching Screenshot_20261225-113635.png
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBackToSessions) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.nav_sessions),
                        tint = CopilotColors.TextPrimary,
                    )
                }
                Text(
                    text = resolvedSessionTitle,
                    color = CopilotColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val dotColor = when {
                    state.isAgentRunning -> CopilotColors.AccentAmber
                    state.connectionState == ConnectionState.CONNECTED -> CopilotColors.AccentMint
                    state.connectionState == ConnectionState.UNAUTHORIZED -> CopilotColors.AccentRed
                    else -> CopilotColors.TextMuted
                }
                StatusDot(
                    color = dotColor,
                    pulsing = state.isAgentRunning || state.connectionState == ConnectionState.CONNECTING,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = stringResource(DsR.string.nav_security),
                        tint = CopilotColors.TextSecondary,
                    )
                }
            }

            // Optional error banner
            AnimatedVisibility(visible = !state.bannerError.isNullOrBlank()) {
                Surface(
                    color = CopilotColors.AccentRed.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, CopilotColors.AccentRed.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = state.bannerError.orEmpty(),
                            color = CopilotColors.AccentRed,
                            fontSize = 12.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissBanner, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = null, tint = CopilotColors.AccentRed, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Main area: Hero empty state OR active conversation timeline
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.messages.isEmpty() && state.pendingPermission == null && state.pendingElicitation == null) {
                    HeroEmptyState(mascot = mascot, activeAccount = state.activeAccount)
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.messages, key = { it.id }) { msg ->
                            ChatBubble(msg)
                        }
                        if (state.pendingPermission != null) {
                            item(key = state.pendingPermission.requestId) {
                                PermissionDialogCard(
                                    request = state.pendingPermission,
                                    onDecision = { optId, approved ->
                                        onPermissionDecision(state.pendingPermission.requestId, optId, approved)
                                    },
                                )
                            }
                        }
                        if (state.pendingElicitation != null) {
                            item(key = state.pendingElicitation.requestId) {
                                ElicitationFormCard(
                                    request = state.pendingElicitation,
                                    onRespond = { action, answer ->
                                        onElicitationRespond(state.pendingElicitation.requestId, action, answer)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Floating slash-command palette when typing `/`
            val builtinSlashCommands = listOf(
                SlashCommand("compact", stringResource(DsR.string.cmd_compact_desc)),
                SlashCommand("clear", stringResource(DsR.string.cmd_clear_desc)),
                SlashCommand("plan", stringResource(DsR.string.cmd_plan_desc)),
                SlashCommand("autopilot", stringResource(DsR.string.cmd_autopilot_desc)),
                SlashCommand("agent", stringResource(DsR.string.cmd_agent_desc)),
                SlashCommand("account", stringResource(DsR.string.cmd_account_desc), stringResource(DsR.string.cmd_account_hint)),
                SlashCommand("help", stringResource(DsR.string.cmd_help_desc)),
            )
            val slashSuggestions = remember(input, state.availableCommands, builtinSlashCommands) {
                if (!input.startsWith("/")) {
                    emptyList()
                } else {
                    val merged = (state.availableCommands + builtinSlashCommands).distinctBy { it.name.lowercase() }
                    val q = input.removePrefix("/").substringBefore(" ").lowercase()
                    merged.filter { q.isEmpty() || it.name.lowercase().startsWith(q) }.take(6)
                }
            }
            AnimatedVisibility(visible = slashSuggestions.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = CopilotColors.SurfaceDark,
                    border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
                ) {
                    Column {
                        slashSuggestions.forEach { cmd ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        input = if (cmd.hint != null) "/${cmd.name} " else "/${cmd.name}"
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "/${cmd.name}",
                                    color = CopilotColors.AccentMint,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = cmd.description.ifBlank { cmd.hint.orEmpty() },
                                    color = CopilotColors.TextSecondary,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            // Floating selector pills above composer (Mode, Project, Multi-Account!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectorPill(
                    label = modeLabel,
                    icon = Icons.Rounded.RocketLaunch,
                    accentColor = if (modeLabel.contains("Autopilot", true)) CopilotColors.AccentMint else CopilotColors.AccentBlue,
                    onClick = { activeSheet = ActiveSheet.MODE },
                )
                SelectorPill(
                    label = projectLabel,
                    icon = Icons.Rounded.Folder,
                    accentColor = CopilotColors.AccentViolet,
                    onClick = { activeSheet = ActiveSheet.PROJECT },
                )
                SelectorPill(
                    label = accountLabel,
                    icon = Icons.Rounded.AccountCircle,
                    accentColor = CopilotColors.AccentMint,
                    onClick = { activeSheet = ActiveSheet.ACCOUNT },
                )
            }

            // Pending image attachment chips
            AnimatedVisibility(visible = pendingAttachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pendingAttachments.forEachIndexed { idx, att ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = CopilotColors.PillSurface,
                            border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(att.name ?: stringResource(DsR.string.chat_attachment_default), color = CopilotColors.TextPrimary, fontSize = 12.sp)
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(DsR.string.action_close),
                                    tint = CopilotColors.TextMuted,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { pendingAttachments.removeAt(idx) },
                                )
                            }
                        }
                    }
                }
            }

            // Composer card with glowing emerald/blue border (matching Screenshot_20261225-113635.png)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(24.dp),
                color = CopilotColors.CardSurface,
                border = BorderStroke(
                    width = if (isFocused || state.isAgentRunning) 1.4.dp else 1.dp,
                    brush = Brush.horizontalGradient(
                        colors = if (isFocused || state.isAgentRunning) {
                            listOf(CopilotColors.ComposerGlowGreen, Color(0xFF1E7E5A), CopilotColors.ComposerGlowGreen)
                        } else {
                            listOf(CopilotColors.BorderSubtle, Color(0xFF2D3A4E))
                        },
                    ),
                ),
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                    ) {
                        if (input.isEmpty()) {
                            Text(
                                text = if (state.isAgentRunning) {
                                    stringResource(DsR.string.chat_input_steer_placeholder)
                                } else {
                                    stringResource(DsR.string.chat_input_placeholder)
                                },
                                color = CopilotColors.TextMuted,
                                fontSize = 15.5.sp,
                            )
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            textStyle = TextStyle(
                                color = CopilotColors.TextPrimary,
                                fontSize = 15.5.sp,
                                lineHeight = 22.sp,
                            ),
                            cursorBrush = SolidColor(CopilotColors.AccentMint),
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isFocused = it.isFocused },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            onClick = { imagePicker.launch("image/*") },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(DsR.string.chat_attach_image),
                                tint = CopilotColors.TextSecondary,
                            )
                        }

                        SelectorPill(
                            label = modelLabel,
                            icon = Icons.Rounded.AutoAwesome,
                            accentColor = CopilotColors.AccentViolet,
                            onClick = { activeSheet = ActiveSheet.MODEL },
                        )

                        IconButton(
                            onClick = { activeSheet = ActiveSheet.PERMISSIONS },
                            modifier = Modifier.size(34.dp),
                        ) {
                            val permColor = when (permOpt?.currentValue) {
                                "on" -> CopilotColors.AccentMint
                                "off" -> CopilotColors.AccentAmber
                                else -> CopilotColors.TextSecondary
                            }
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = stringResource(DsR.string.chat_permissions),
                                tint = permColor,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        Spacer(Modifier.weight(1f))

                        // Send / Steer / Stop button
                        val canSend = input.isNotBlank() || pendingAttachments.isNotEmpty()
                        if (state.isAgentRunning && input.isBlank()) {
                            Surface(
                                onClick = onCancelTurn,
                                shape = CircleShape,
                                color = CopilotColors.AccentRed.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, CopilotColors.AccentRed),
                                modifier = Modifier.size(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = stringResource(DsR.string.chat_stop),
                                        tint = CopilotColors.AccentRed,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        } else {
                            val bg = when {
                                state.isAgentRunning && canSend -> CopilotColors.AccentAmber
                                canSend -> CopilotColors.AccentBlue
                                else -> CopilotColors.PillSurfacePressed
                            }
                            Surface(
                                onClick = {
                                    if (canSend) {
                                        val text = input.trim()
                                        val atts = pendingAttachments.toList()
                                        input = ""
                                        pendingAttachments.clear()
                                        if (state.isAgentRunning) {
                                            onSteerPrompt(text)
                                        } else {
                                            onSendPrompt(text, atts)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                color = bg,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (state.isAgentRunning) Icons.Rounded.Bolt else Icons.Rounded.ArrowUpward,
                                        contentDescription = if (state.isAgentRunning) {
                                            stringResource(DsR.string.chat_steer)
                                        } else {
                                            stringResource(DsR.string.chat_send)
                                        },
                                        tint = if (canSend) CopilotColors.Obsidian else CopilotColors.TextMuted,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom sheets for selectors
    if (activeSheet != ActiveSheet.NONE) {
        ModalBottomSheet(
            onDismissRequest = { activeSheet = ActiveSheet.NONE },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = CopilotColors.SurfaceDark,
            contentColor = CopilotColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
            ) {
                when (activeSheet) {
                    ActiveSheet.ACCOUNT -> {
                        SheetTitle(stringResource(DsR.string.chat_sheet_account))
                        state.accounts.forEach { acc ->
                            val selected = acc.login == state.activeAccount
                            ListItem(
                                headlineContent = { Text(acc.login, color = CopilotColors.TextPrimary, fontWeight = FontWeight.Medium) },
                                supportingContent = { Text(acc.host, color = CopilotColors.TextMuted, fontSize = 12.sp) },
                                leadingContent = {
                                    Icon(
                                        Icons.Rounded.AccountCircle,
                                        contentDescription = null,
                                        tint = if (selected) CopilotColors.AccentMint else CopilotColors.TextSecondary,
                                    )
                                },
                                trailingContent = {
                                    if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = CopilotColors.AccentMint)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    onSelectAccount(acc.login)
                                    activeSheet = ActiveSheet.NONE
                                },
                            )
                        }
                    }
                    ActiveSheet.PROJECT -> {
                        val rootFallback = stringResource(DsR.string.chat_sheet_root_fallback)
                        val rootFolderLabel = state.projectsRoot.trimEnd('/').substringAfterLast('/').ifBlank { rootFallback }
                        SheetTitle(stringResource(DsR.string.chat_sheet_project))
                        ListItem(
                            headlineContent = {
                                Text(
                                    stringResource(DsR.string.chat_sheet_new_project_in, rootFolderLabel),
                                    color = CopilotColors.AccentMint,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            },
                            supportingContent = {
                                if (state.projectsRoot.isNotBlank()) {
                                    Text(
                                        state.projectsRoot,
                                        color = CopilotColors.TextMuted,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            leadingContent = {
                                Icon(
                                    Icons.Rounded.CreateNewFolder,
                                    contentDescription = null,
                                    tint = CopilotColors.AccentMint,
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                activeSheet = ActiveSheet.NONE
                                newProjectName = ""
                                showNewProjectDialog = true
                            },
                        )
                        state.projects.forEach { folder ->
                            val selected = folder.path == state.selectedCwd
                            ListItem(
                                headlineContent = { Text(folder.name, color = CopilotColors.TextPrimary) },
                                supportingContent = { Text(folder.path, color = CopilotColors.TextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = {
                                    Icon(
                                        Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = if (selected) CopilotColors.AccentViolet else CopilotColors.TextSecondary,
                                    )
                                },
                                trailingContent = {
                                    if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = CopilotColors.AccentViolet)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    onSelectProject(folder)
                                    activeSheet = ActiveSheet.NONE
                                },
                            )
                        }
                    }
                    ActiveSheet.MODE -> {
                        SheetTitle(stringResource(DsR.string.chat_sheet_mode))
                        val choices = modeOpt?.options.orEmpty()
                        choices.forEach { c ->
                            val selected = c.value == modeOpt?.currentValue
                            ListItem(
                                headlineContent = { Text(c.name, color = CopilotColors.TextPrimary) },
                                supportingContent = { if (!c.description.isNullOrBlank()) Text(c.description!!, color = CopilotColors.TextMuted, fontSize = 12.sp) },
                                trailingContent = {
                                    if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = CopilotColors.AccentMint)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    onSetConfigOption(modeOpt?.id ?: "mode", c.value)
                                    activeSheet = ActiveSheet.NONE
                                },
                            )
                        }
                        if (choices.isEmpty()) {
                            Text(
                                text = stringResource(DsR.string.chat_sheet_mode_empty),
                                color = CopilotColors.TextMuted,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    }
                    ActiveSheet.MODEL -> {
                        SheetTitle(stringResource(DsR.string.chat_sheet_model))
                        val choices = modelOpt?.options.orEmpty()
                        choices.forEach { c ->
                            val selected = c.value == modelOpt?.currentValue
                            ListItem(
                                headlineContent = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(c.name, color = CopilotColors.TextPrimary)
                                        if (!c.usage.isNullOrBlank()) {
                                            Text(c.usage!!, color = CopilotColors.AccentBlue, fontSize = 11.sp)
                                        }
                                    }
                                },
                                supportingContent = { if (!c.description.isNullOrBlank()) Text(c.description!!, color = CopilotColors.TextMuted, fontSize = 12.sp) },
                                trailingContent = {
                                    if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = CopilotColors.AccentViolet)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    onSetConfigOption(modelOpt?.id ?: "model", c.value)
                                    activeSheet = ActiveSheet.NONE
                                },
                            )
                        }
                        if (choices.isEmpty()) {
                            Text(
                                text = stringResource(DsR.string.chat_sheet_model_empty),
                                color = CopilotColors.TextMuted,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    }
                    ActiveSheet.PERMISSIONS -> {
                        SheetTitle(stringResource(DsR.string.chat_sheet_permissions))
                        val choices = permOpt?.options.orEmpty()
                        choices.forEach { c ->
                            val selected = c.value == permOpt?.currentValue
                            ListItem(
                                headlineContent = { Text(c.name, color = CopilotColors.TextPrimary) },
                                supportingContent = { if (!c.description.isNullOrBlank()) Text(c.description!!, color = CopilotColors.TextMuted, fontSize = 12.sp) },
                                trailingContent = {
                                    if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = CopilotColors.AccentMint)
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable {
                                    onSetConfigOption(permOpt?.id ?: "allow_all", c.value)
                                    activeSheet = ActiveSheet.NONE
                                },
                            )
                        }
                        if (choices.isEmpty()) {
                            Text(
                                text = stringResource(DsR.string.chat_sheet_permissions_empty),
                                color = CopilotColors.TextMuted,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    }
                    ActiveSheet.NONE -> {}
                }
            }
        }
    }

    if (showNewProjectDialog) {
        val previewPath = if (state.projectsRoot.isBlank()) {
            newProjectName.trim()
        } else {
            "${state.projectsRoot.trimEnd('/')}/${newProjectName.trim().ifBlank { "<name>" }}"
        }
        AlertDialog(
            onDismissRequest = { showNewProjectDialog = false },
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
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newProjectName.isNotBlank()) {
                            onCreateProject(newProjectName.trim())
                        }
                        showNewProjectDialog = false
                    },
                    enabled = newProjectName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CopilotColors.ComposerGlowGreen,
                        contentColor = Color.White,
                    ),
                ) { Text(stringResource(DsR.string.projects_create_and_open)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewProjectDialog = false }) {
                    Text(stringResource(DsR.string.action_cancel), color = CopilotColors.TextSecondary)
                }
            },
        )
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(
        text = text,
        color = CopilotColors.TextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

@Composable
private fun HeroEmptyState(mascot: ImageBitmap?, activeAccount: String) {
    val morning = stringResource(DsR.string.greeting_morning)
    val afternoon = stringResource(DsR.string.greeting_afternoon)
    val evening = stringResource(DsR.string.greeting_evening)
    val greeting = remember(activeAccount, morning, afternoon, evening) {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val base = when {
            hour in 6..12 -> morning
            hour in 13..20 -> afternoon
            else -> evening
        }
        if (activeAccount.isNotBlank()) "$base, $activeAccount" else base
    }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            if (mascot != null) {
                Image(
                    bitmap = mascot,
                    contentDescription = "Copilot",
                    modifier = Modifier.size(64.dp),
                    filterQuality = FilterQuality.None,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = greeting,
                color = CopilotColors.TextPrimary,
                fontSize = 25.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(DsR.string.chat_hero_subtitle),
                color = CopilotColors.TextSecondary,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessage) {
    val isUser = message.role == "user"
    var thoughtExpanded by remember(message.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!isUser && !message.thought.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF131823),
                border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { thoughtExpanded = !thoughtExpanded },
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(DsR.string.chat_reasoning),
                            color = CopilotColors.TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (thoughtExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = CopilotColors.TextMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    AnimatedVisibility(visible = thoughtExpanded) {
                        Text(
                            text = message.thought!!,
                            color = CopilotColors.TextSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }

        if (message.toolCalls.isNotEmpty()) {
            message.toolCalls.forEach { tc ->
                ToolCallCard(tc)
            }
        }

        if (message.content.isNotBlank()) {
            if (isUser) {
                Surface(
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    color = CopilotColors.UserBubble,
                    border = BorderStroke(1.dp, CopilotColors.AccentBlue.copy(alpha = 0.25f)),
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    Text(
                        text = message.content,
                        color = CopilotColors.TextPrimary,
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            } else {
                MarkdownText(
                    content = message.content,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                )
            }
        }
    }
}
