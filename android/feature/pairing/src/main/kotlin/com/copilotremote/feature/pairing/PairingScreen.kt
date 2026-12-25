package com.copilotremote.feature.pairing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import com.copilotremote.core.designsystem.R as DsR
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copilotremote.core.designsystem.CopilotColors
import com.copilotremote.core.designsystem.StatusDot
import com.copilotremote.core.network.ConnectionState
import com.copilotremote.core.network.GatewayApiClient
import com.copilotremote.core.security.DeviceIdentity
import com.copilotremote.core.security.GatewayConfigStore
import kotlinx.coroutines.launch

@Composable
fun PairingScreen(
    mascot: ImageBitmap?,
    identity: DeviceIdentity,
    configStore: GatewayConfigStore,
    apiClient: GatewayApiClient,
    connectionState: ConnectionState,
    isSettingsMode: Boolean,
    projectsRoot: String = "",
    onUpdateProjectsRoot: (String) -> Unit = {},
    onPaired: () -> Unit,
    onReconnect: () -> Unit,
) {
    val initialCfg = remember { configStore.load() }
    var baseUrl by remember { mutableStateOf(initialCfg.baseUrl) }
    var pairingCode by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(initialCfg.deviceName) }
    var projectsRootInput by remember(projectsRoot) { mutableStateOf(projectsRoot) }
    var loading by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0C1220), CopilotColors.Obsidian, CopilotColors.Obsidian),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (mascot != null) {
                    Image(
                        bitmap = mascot,
                        contentDescription = "Copilot Remote",
                        modifier = Modifier.size(64.dp),
                        filterQuality = FilterQuality.None,
                    )
                }
                Text(
                    text = if (isSettingsMode) {
                        stringResource(DsR.string.pairing_title_settings)
                    } else {
                        stringResource(DsR.string.pairing_title_setup)
                    },
                    color = CopilotColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(DsR.string.pairing_subtitle),
                    color = CopilotColors.TextSecondary,
                    fontSize = 13.5.sp,
                )
            }

            // Hardware identity card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = CopilotColors.CardSurface,
                border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = CopilotColors.AccentMint,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = identity.securityLevel,
                            color = CopilotColors.AccentMint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSettingsMode) {
                            val (dotColor, label) = when (connectionState) {
                                ConnectionState.CONNECTED -> CopilotColors.AccentMint to stringResource(DsR.string.status_connected)
                                ConnectionState.CONNECTING, ConnectionState.AUTHENTICATING -> CopilotColors.AccentAmber to stringResource(DsR.string.status_connecting)
                                ConnectionState.UNAUTHORIZED -> CopilotColors.AccentRed to stringResource(DsR.string.status_denied)
                                ConnectionState.DISCONNECTED -> CopilotColors.TextMuted to stringResource(DsR.string.status_disconnected)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusDot(dotColor, pulsing = connectionState == ConnectionState.CONNECTING)
                                Text(label, color = dotColor, fontSize = 12.sp)
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(DsR.string.label_device_id), color = CopilotColors.TextMuted, fontSize = 11.sp)
                            Text(
                                text = identity.deviceId,
                                color = CopilotColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                            )
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(identity.deviceId)) }) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(DsR.string.action_copy),
                                tint = CopilotColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(DsR.string.label_fingerprint), color = CopilotColors.TextMuted, fontSize = 11.sp)
                            Text(
                                text = identity.fingerprintSha256.take(32) + "…",
                                color = CopilotColors.TextSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                            )
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(identity.fingerprintSha256)) }) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(DsR.string.action_copy),
                                tint = CopilotColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            // SSH command hint card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = CopilotColors.CodeBg,
                border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.ssh_pair_hint),
                        color = CopilotColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                    Text(
                        text = "ssh user@your-server 'copilot-gateway pair'",
                        color = CopilotColors.AccentBlue,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                }
            }

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CopilotColors.ComposerGlowGreen,
                unfocusedBorderColor = CopilotColors.BorderSubtle,
                focusedContainerColor = CopilotColors.CardSurface,
                unfocusedContainerColor = CopilotColors.CardSurface,
                focusedTextColor = CopilotColors.TextPrimary,
                unfocusedTextColor = CopilotColors.TextPrimary,
            )

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text(stringResource(DsR.string.label_tunnel_url)) },
                placeholder = { Text("https://copilot.example.com") },
                leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
            )

            OutlinedTextField(
                value = pairingCode,
                onValueChange = { pairingCode = it.uppercase() },
                label = {
                    Text(
                        if (isSettingsMode) {
                            stringResource(DsR.string.label_pairing_code_optional)
                        } else {
                            stringResource(DsR.string.label_pairing_code)
                        },
                    )
                },
                placeholder = { Text("XXXX-XXXX-XXXX-XXXX") },
                leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
            )

            OutlinedTextField(
                value = deviceName,
                onValueChange = { deviceName = it },
                label = { Text(stringResource(DsR.string.label_device_name)) },
                leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors,
            )

            if (statusMsg != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isError) CopilotColors.AccentRed.copy(alpha = 0.14f) else CopilotColors.AccentMint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, if (isError) CopilotColors.AccentRed else CopilotColors.AccentMint),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusMsg!!,
                        color = if (isError) CopilotColors.AccentRed else CopilotColors.AccentMint,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            val msgPairedOk = stringResource(DsR.string.msg_paired_ok)
            val msgUrlUpdated = stringResource(DsR.string.msg_url_updated)
            val msgEnterCode = stringResource(DsR.string.msg_enter_pairing_code)
            val msgPairError = stringResource(DsR.string.msg_pairing_error)
            val msgSavingRoot = stringResource(DsR.string.msg_saving_projects_root)

            Button(
                onClick = {
                    scope.launch {
                        loading = true
                        statusMsg = null
                        isError = false
                        try {
                            if (pairingCode.isNotBlank()) {
                                apiClient.pair(baseUrl, pairingCode, deviceName)
                                apiClient.authenticate()
                                statusMsg = msgPairedOk
                                pairingCode = ""
                                onPaired()
                            } else if (isSettingsMode && baseUrl.isNotBlank()) {
                                configStore.updateBaseUrl(baseUrl)
                                apiClient.authenticate()
                                statusMsg = msgUrlUpdated
                                onReconnect()
                            } else {
                                isError = true
                                statusMsg = msgEnterCode
                            }
                        } catch (e: Exception) {
                            isError = true
                            statusMsg = e.message ?: msgPairError
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = !loading && baseUrl.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CopilotColors.ComposerGlowGreen,
                    contentColor = Color.White,
                ),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = if (isSettingsMode && pairingCode.isBlank()) {
                            stringResource(DsR.string.btn_save_reconnect)
                        } else {
                            stringResource(DsR.string.btn_link_device)
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (isSettingsMode) {
                OutlinedTextField(
                    value = projectsRootInput,
                    onValueChange = { projectsRootInput = it },
                    label = { Text(stringResource(DsR.string.label_projects_root_server)) },
                    placeholder = { Text("/path/to/projects") },
                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                )
                OutlinedButton(
                    onClick = {
                        if (projectsRootInput.isNotBlank()) {
                            onUpdateProjectsRoot(projectsRootInput.trim())
                            isError = false
                            statusMsg = msgSavingRoot
                        }
                    },
                    enabled = projectsRootInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CopilotColors.AccentBlue.copy(alpha = 0.6f)),
                ) {
                    Text(stringResource(DsR.string.btn_save_projects_root), color = CopilotColors.AccentBlue)
                }
                OutlinedButton(
                    onClick = { onReconnect() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
                ) {
                    Text(stringResource(DsR.string.btn_test_ws), color = CopilotColors.TextPrimary)
                }
            }
        }
    }
}

@Composable
fun ProjectsRootOnboardingScreen(
    mascot: ImageBitmap?,
    currentRoot: String,
    suggestedFolders: List<com.copilotremote.core.model.ProjectFolder>,
    onConfirmRoot: (String) -> Unit,
) {
    var rootInput by remember(currentRoot) { mutableStateOf(currentRoot) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0C1220), CopilotColors.Obsidian, CopilotColors.Obsidian),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (mascot != null) {
                    Image(
                        bitmap = mascot,
                        contentDescription = "Copilot Remote",
                        modifier = Modifier.size(56.dp),
                        filterQuality = FilterQuality.None,
                    )
                }
                Text(
                    text = stringResource(DsR.string.onboarding_projects_title),
                    color = CopilotColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(DsR.string.onboarding_projects_subtitle),
                    color = CopilotColors.TextSecondary,
                    fontSize = 13.5.sp,
                )
            }

            OutlinedTextField(
                value = rootInput,
                onValueChange = { rootInput = it },
                label = { Text(stringResource(DsR.string.label_default_projects_root)) },
                placeholder = { Text("/path/to/projects") },
                leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CopilotColors.ComposerGlowGreen,
                    unfocusedBorderColor = CopilotColors.BorderSubtle,
                    focusedContainerColor = CopilotColors.CardSurface,
                    unfocusedContainerColor = CopilotColors.CardSurface,
                    focusedTextColor = CopilotColors.TextPrimary,
                    unfocusedTextColor = CopilotColors.TextPrimary,
                ),
            )

            if (suggestedFolders.isNotEmpty()) {
                Text(
                    text = stringResource(DsR.string.label_detected_folders),
                    color = CopilotColors.TextSecondary,
                    fontSize = 12.5.sp,
                )
                val candidates = remember(suggestedFolders) {
                    suggestedFolders
                        .map { folder ->
                            val parentDir = folder.path.trimEnd('/').substringBeforeLast('/', folder.path)
                            if (parentDir.isNotBlank() && parentDir != folder.path) parentDir else folder.path
                        }
                        .distinct()
                        .take(8)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    candidates.forEach { candidate ->
                        val selected = rootInput.trimEnd('/') == candidate.trimEnd('/')
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { rootInput = candidate },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) CopilotColors.NavPillActive else CopilotColors.CardSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) CopilotColors.AccentMint else CopilotColors.BorderSubtle,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = if (selected) CopilotColors.AccentMint else CopilotColors.AccentBlue,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = candidate,
                                    color = CopilotColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = CopilotColors.AccentMint,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Button(
                onClick = { onConfirmRoot(rootInput.trim()) },
                enabled = rootInput.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CopilotColors.ComposerGlowGreen,
                    contentColor = Color.White,
                ),
            ) {
                Text(stringResource(DsR.string.btn_save_and_start), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
