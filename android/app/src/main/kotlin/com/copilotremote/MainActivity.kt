package com.copilotremote

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.copilotremote.core.designsystem.R as DsR
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.copilotremote.core.designsystem.CopilotColors
import com.copilotremote.core.designsystem.CopilotRemoteTheme
import com.copilotremote.feature.chat.ChatScreen
import com.copilotremote.feature.pairing.PairingScreen
import com.copilotremote.feature.pairing.ProjectsRootOnboardingScreen
import com.copilotremote.feature.sessions.ProjectsScreen
import com.copilotremote.feature.sessions.SessionsScreen

private object Routes {
    const val PAIRING = "pairing"
    const val ONBOARDING_PROJECTS_ROOT = "onboarding_projects_root"
    const val SESSIONS = "sessions"
    const val PROJECTS = "projects"
    const val CHAT = "chat"
    const val SETTINGS = "settings"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CopilotRemoteTheme {
                CopilotRemoteApp()
            }
        }
    }
}

@Composable
private fun CopilotRemoteApp(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val mascot = remember {
        runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.copilot_mascot)?.asImageBitmap()
        }.getOrNull()
    }

    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val initialCfg = remember { vm.configStore.load() }
    val startDestination = remember {
        when {
            !initialCfg.isPaired -> Routes.PAIRING
            !initialCfg.projectsRootConfigured -> Routes.ONBOARDING_PROJECTS_ROOT
            else -> Routes.CHAT
        }
    }

    // Reconnect immediately whenever the app returns to foreground
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (vm.configStore.load().isPaired) {
                    vm.wsClient.connect()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val isRefreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val chatState by vm.chatState.collectAsStateWithLifecycle()

    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showBottomBar =
        currentRoute != Routes.PAIRING &&
            currentRoute != Routes.ONBOARDING_PROJECTS_ROOT &&
            !isImeVisible

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(CopilotColors.Obsidian)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        containerColor = CopilotColors.Obsidian,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    containerColor = CopilotColors.NavBarSurface,
                    tonalElevation = 0.dp,
                ) {
                    val itemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = CopilotColors.TextPrimary,
                        selectedTextColor = CopilotColors.TextPrimary,
                        unselectedIconColor = CopilotColors.TextMuted,
                        unselectedTextColor = CopilotColors.TextMuted,
                        indicatorColor = CopilotColors.NavPillActive,
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.SESSIONS,
                        onClick = { navController.navigate(Routes.SESSIONS) { launchSingleTop = true } },
                        icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                        label = { Text(stringResource(DsR.string.nav_sessions), fontSize = 11.sp) },
                        colors = itemColors,
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.PROJECTS,
                        onClick = { navController.navigate(Routes.PROJECTS) { launchSingleTop = true } },
                        icon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                        label = { Text(stringResource(DsR.string.nav_projects), fontSize = 11.sp) },
                        colors = itemColors,
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.CHAT,
                        onClick = { navController.navigate(Routes.CHAT) { launchSingleTop = true } },
                        icon = {
                            if (mascot != null) {
                                Image(
                                    bitmap = mascot,
                                    contentDescription = stringResource(DsR.string.nav_copilot),
                                    modifier = Modifier.size(22.dp),
                                    filterQuality = FilterQuality.None,
                                )
                            } else {
                                Icon(Icons.Rounded.History, contentDescription = null)
                            }
                        },
                        label = { Text(stringResource(DsR.string.nav_copilot), fontSize = 11.sp) },
                        colors = itemColors,
                    )
                    NavigationBarItem(
                        selected = currentRoute == Routes.SETTINGS,
                        onClick = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                        icon = { Icon(Icons.Rounded.Security, contentDescription = null) },
                        label = { Text(stringResource(DsR.string.nav_security), fontSize = 11.sp) },
                        colors = itemColors,
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color.Transparent),
        ) {
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                composable(Routes.PAIRING) {
                    PairingScreen(
                        mascot = mascot,
                        identity = vm.identity,
                        configStore = vm.configStore,
                        apiClient = vm.apiClient,
                        connectionState = chatState.connectionState,
                        isSettingsMode = false,
                        onPaired = {
                            vm.connectAndBootstrap()
                            val nextRoute = if (vm.configStore.load().projectsRootConfigured) {
                                Routes.CHAT
                            } else {
                                Routes.ONBOARDING_PROJECTS_ROOT
                            }
                            navController.navigate(nextRoute) {
                                popUpTo(Routes.PAIRING) { inclusive = true }
                            }
                        },
                        onReconnect = { vm.connectAndBootstrap() },
                    )
                }
                composable(Routes.ONBOARDING_PROJECTS_ROOT) {
                    ProjectsRootOnboardingScreen(
                        mascot = mascot,
                        currentRoot = chatState.projectsRoot,
                        suggestedFolders = chatState.projects,
                        onConfirmRoot = { chosenRoot ->
                            vm.updateProjectsRoot(chosenRoot) {
                                navController.navigate(Routes.CHAT) {
                                    popUpTo(Routes.ONBOARDING_PROJECTS_ROOT) { inclusive = true }
                                }
                            }
                        },
                    )
                }
                composable(Routes.SESSIONS) {
                    SessionsScreen(
                        sessions = sessions,
                        activeSessionId = chatState.sessionId,
                        isRefreshing = isRefreshing,
                        onRefresh = { vm.refreshBootstrap() },
                        onOpenSession = { sess ->
                            vm.openSession(sess)
                            navController.navigate(Routes.CHAT) { launchSingleTop = true }
                        },
                        onDeleteSession = { sess -> vm.deleteSession(sess) },
                        onNewSession = {
                            vm.startNewSession()
                            navController.navigate(Routes.CHAT) { launchSingleTop = true }
                        },
                    )
                }
                composable(Routes.PROJECTS) {
                    ProjectsScreen(
                        projectsRoot = chatState.projectsRoot,
                        projects = chatState.projects,
                        selectedPath = chatState.selectedCwd,
                        onStartInProject = { folder ->
                            vm.startNewSession(folder.path)
                            navController.navigate(Routes.CHAT) { launchSingleTop = true }
                        },
                        onUpdateProjectsRoot = { newRoot -> vm.updateProjectsRoot(newRoot) },
                        onCreateProject = { name ->
                            vm.createProjectAndStartSession(name) {
                                navController.navigate(Routes.CHAT) { launchSingleTop = true }
                            }
                        },
                    )
                }
                composable(Routes.CHAT) {
                    ChatScreen(
                        mascot = mascot,
                        state = chatState,
                        onBackToSessions = { navController.navigate(Routes.SESSIONS) { launchSingleTop = true } },
                        onOpenSettings = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                        onSendPrompt = { text, atts -> vm.sendPrompt(text, atts) },
                        onSteerPrompt = { text -> vm.steerPrompt(text) },
                        onCancelTurn = { vm.cancelTurn() },
                        onSelectAccount = { login -> vm.selectAccount(login) },
                        onSelectProject = { folder -> vm.selectProject(folder) },
                        onCreateProject = { name -> vm.createProjectAndStartSession(name) },
                        onSetConfigOption = { id, value -> vm.setConfigOption(id, value) },
                        onPermissionDecision = { reqId, optId, ok -> vm.respondPermission(reqId, optId, ok) },
                        onElicitationRespond = { reqId, action, ans -> vm.respondElicitation(reqId, action, ans) },
                        onDismissBanner = { vm.dismissBanner() },
                    )
                }
                composable(Routes.SETTINGS) {
                    PairingScreen(
                        mascot = mascot,
                        identity = vm.identity,
                        configStore = vm.configStore,
                        apiClient = vm.apiClient,
                        connectionState = chatState.connectionState,
                        isSettingsMode = true,
                        projectsRoot = chatState.projectsRoot,
                        onUpdateProjectsRoot = { newRoot -> vm.updateProjectsRoot(newRoot) },
                        onPaired = { vm.connectAndBootstrap() },
                        onReconnect = { vm.connectAndBootstrap() },
                    )
                }
            }
        }
    }
}
