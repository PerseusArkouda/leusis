package dev.leusis.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.leusis.app.BuildConfig
import dev.leusis.app.core.ActiveCallGuard
import dev.leusis.app.core.AgentCallLauncher
import dev.leusis.app.core.AgentCallRouter
import dev.leusis.app.core.AgentProfile
import dev.leusis.app.core.AppUpdater
import dev.leusis.app.core.CallLaunchResult
import dev.leusis.app.core.CallRoute
import dev.leusis.app.core.CallScheme
import dev.leusis.app.core.LeusisState
import dev.leusis.app.core.LiveCallBus
import dev.leusis.app.core.LiveCallPhase
import dev.leusis.app.core.MemoryStore
import dev.leusis.app.core.ParsedCallUri
import dev.leusis.app.core.ProfileClientType
import dev.leusis.app.core.ScheduledTaskStore
import dev.leusis.app.core.SessionStore
import dev.leusis.app.core.TailscaleMonitor
import dev.leusis.app.core.TailscaleStatus
import dev.leusis.app.core.UpdatePhase
import dev.leusis.app.core.VoiceTaskStore
import dev.leusis.app.core.WatcherStatus
import dev.leusis.app.service.LeusisForegroundService
import dev.leusis.app.voice.GeminiLiveCallManager
import kotlinx.coroutines.launch

private enum class LeusisTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    PROFILES("Profiles", Icons.Rounded.Hub),
    MEMORY("Memory", Icons.Rounded.Psychology),
    LOGS("Logs", Icons.Rounded.Terminal)
}

private fun quickChipColor(type: ProfileClientType): Color = when (type) {
    ProfileClientType.ANTIGRAVITY -> LeusisColors.AccentCyan
    ProfileClientType.CODEX -> LeusisColors.AccentEmerald
    ProfileClientType.CLAUDE_CODE -> LeusisColors.AccentAmber
    ProfileClientType.CURSOR -> Color(0xFFA78BFA)
    ProfileClientType.GENERIC_HTTP -> LeusisColors.AccentSky
}

@Composable
fun LeusisDashboard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val running by LeusisState.serverRunning.collectAsState()
    val a11y by LeusisState.accessibilityConnected.collectAsState()
    val orbState by LeusisState.orbState.collectAsState()
    val isPaused by LeusisState.isPaused.collectAsState()
    val orbVisible by LeusisState.orbVisible.collectAsState()
    val tailscaleOnly by LeusisState.tailscaleOnly.collectAsState()
    val keepAwake by LeusisState.keepAwake.collectAsState()
    val keepScreenOn by LeusisState.keepScreenOn.collectAsState()
    val yoloMode by LeusisState.yoloMode.collectAsState()
    val profiles by LeusisState.profiles.collectAsState()
    val activeProfileId by LeusisState.activeProfileId.collectAsState()
    val onboardingCompleted by LeusisState.onboardingCompleted.collectAsState()
    val geminiKeyConfigured by LeusisState.geminiKeyConfigured.collectAsState()
    val liveCallState by LiveCallBus.state.collectAsState()
    val externalPhoneCallActive by ActiveCallGuard.isPhoneCallActive.collectAsState()
    val playbooks by MemoryStore.playbooks.collectAsState()
    val sessions by SessionStore.sessions.collectAsState()
    val tasks by VoiceTaskStore.tasks.collectAsState()
    val watcherState by VoiceTaskStore.watcherState.collectAsState()
    val tailscaleState by TailscaleMonitor.state.collectAsState()
    val scheduledTasks by ScheduledTaskStore.tasks.collectAsState()
    val logs by LeusisState.logs.collectAsState()
    val updateState by AppUpdater.state.collectAsState()
    var pendingCallAfterMic by remember { mutableStateOf(false) }
    var dismissedUpdateTag by rememberSaveable { mutableStateOf<String?>(null) }
    var showReleaseNotesDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        AppUpdater.cleanupStaleApks(context)
        AppUpdater.checkForUpdates(context, manual = false)
    }

    var selectedTab by rememberSaveable { mutableStateOf(LeusisTab.HOME) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showGuides by remember { mutableStateOf(false) }
    var forceOnboarding by rememberSaveable { mutableStateOf(false) }
    var token by remember { mutableStateOf(LeusisState.authToken) }
    var showRotateDialog by remember { mutableStateOf(false) }
    var ips by remember(running) { mutableStateOf(LeusisState.getDeviceIps()) }

    var micGranted by remember { mutableStateOf(isPermissionGranted(context, Manifest.permission.RECORD_AUDIO)) }
    var contactsGranted by remember { mutableStateOf(isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) }
    var phoneStateGranted by remember { mutableStateOf(isPermissionGranted(context, Manifest.permission.READ_PHONE_STATE)) }
    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
        )
    }
    var sipHandlerAvailable by remember { mutableStateOf(AgentCallLauncher.isSipHandlerAvailable(context)) }

    val showOnboarding = !onboardingCompleted || forceOnboarding

    BackHandler(enabled = showSettings && !showOnboarding) { showSettings = false }
    BackHandler(enabled = forceOnboarding && onboardingCompleted) { forceOnboarding = false }

    DisposableEffect(context, keepScreenOn) {
        val window = (context as? Activity)?.window
        if (keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ips = LeusisState.getDeviceIps()
                micGranted = isPermissionGranted(context, Manifest.permission.RECORD_AUDIO)
                contactsGranted = isPermissionGranted(context, Manifest.permission.READ_CONTACTS)
                phoneStateGranted = isPermissionGranted(context, Manifest.permission.READ_PHONE_STATE)
                notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
                sipHandlerAvailable = AgentCallLauncher.isSipHandlerAvailable(context)
                val uState = AppUpdater.state.value
                if (uState.phase == UpdatePhase.READY_TO_INSTALL &&
                    uState.needsInstallPermission &&
                    context.packageManager.canRequestPackageInstalls()
                ) {
                    AppUpdater.installDownloadedApk(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun showToast(message: String) {
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        LeusisState.log(if (granted) "Mic permission granted" else "Mic permission denied")
        if (granted && pendingCallAfterMic) {
            pendingCallAfterMic = false
            GeminiLiveCallManager.ensureInitialized(context)
            LiveCallBus.controller?.startOutgoingCall()?.onFailure { err ->
                showToast(err.message ?: "Call failed")
            }
        } else {
            pendingCallAfterMic = false
        }
    }

    var contactsRationaleBeforeRequest by remember { mutableStateOf(false) }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        contactsGranted = granted
        LeusisState.log(if (granted) "Contacts permission granted" else "Contacts permission denied")
        if (!granted) {
            val activity = context.findActivity()
            val canAskAgain = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.READ_CONTACTS
                )
            if (!canAskAgain && !contactsRationaleBeforeRequest) {
                LeusisState.log("Contacts permission permanently denied — opening Android App Settings")
                openAppSettings(context)
            }
        }
    }

    fun requestContactsPermission() {
        if (isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) {
            contactsGranted = true
            return
        }
        if (isPermissionPermanentlyDenied(context, Manifest.permission.READ_CONTACTS)) {
            LeusisState.log("Contacts permission permanently denied — opening Android App Settings")
            openAppSettings(context)
            return
        }
        val activity = context.findActivity()
        contactsRationaleBeforeRequest = activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.READ_CONTACTS
            )
        markPermissionRequested(context, Manifest.permission.READ_CONTACTS)
        contactsLauncher.launch(Manifest.permission.READ_CONTACTS)
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
        LeusisState.log(if (granted) "Notifications permission granted" else "Notifications permission denied")
    }

    val phoneStateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        phoneStateGranted = granted
        LeusisState.log(if (granted) "Phone state permission granted" else "Phone state permission denied")
        if (granted) {
            ActiveCallGuard.refreshMonitoring(context)
        }
    }

    if (showGuides) {
        QuickGuidesDialog(
            onDismiss = { showGuides = false },
            onRerunOnboarding = {
                showGuides = false
                showSettings = false
                forceOnboarding = true
            },
            onShowMessage = ::showToast
        )
    }

    val availableUpdate = updateState.available
    if (showReleaseNotesDialog && availableUpdate != null) {
        AlertDialog(
            onDismissRequest = { showReleaseNotesDialog = false },
            containerColor = LeusisColors.SurfaceCard,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = availableUpdate.title,
                        fontWeight = FontWeight.SemiBold,
                        color = LeusisColors.TextPrimary
                    )
                    Text(
                        text = "${availableUpdate.tagName} · ${AppUpdater.formatBytes(availableUpdate.apkSizeBytes)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = LeusisColors.AccentCyan
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = availableUpdate.releaseNotes.ifBlank { "No release notes provided." },
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = LeusisColors.TextSecondary
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReleaseNotesDialog = false
                        if (updateState.phase == UpdatePhase.READY_TO_INSTALL) {
                            AppUpdater.installDownloadedApk(context)
                        } else {
                            AppUpdater.downloadAndInstall(context)
                        }
                    },
                    enabled = updateState.phase != UpdatePhase.DOWNLOADING,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentCyan,
                        contentColor = Color(0xFF042029)
                    )
                ) {
                    Text(
                        text = if (updateState.phase == UpdatePhase.READY_TO_INSTALL) "Install APK" else "Download & Install",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showReleaseNotesDialog = false }) {
                    Text("Close", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    if (showRotateDialog) {
        var customToken by remember { mutableStateOf("") }
        var tokenError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showRotateDialog = false },
            containerColor = LeusisColors.SurfaceCard,
            title = { Text("Manage MCP Token", color = LeusisColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Rotating generates a new random Bearer token for all incoming MCP clients (Antigravity, Codex, Claude, Cursor, Custom HTTP). Or set a custom token (min 16 chars) to match an existing server.",
                        color = LeusisColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 17.sp
                    )
                    OutlinedTextField(
                        value = customToken,
                        onValueChange = {
                            customToken = it
                            tokenError = null
                        },
                        label = { Text("Custom Token (optional)", fontSize = 11.5.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = LeusisColors.TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (tokenError != null) {
                        Text(tokenError!!, fontSize = 11.sp, color = LeusisColors.LogError)
                    }
                    OutlinedButton(
                        onClick = {
                            val res = LeusisState.setCustomToken(context, customToken)
                            res.fold(
                                onSuccess = { saved ->
                                    token = saved
                                    showRotateDialog = false
                                    showToast("Custom Bearer token saved")
                                },
                                onFailure = { err ->
                                    tokenError = err.message ?: "Invalid token"
                                }
                            )
                        },
                        enabled = customToken.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.45f))
                    ) {
                        Text("Save Custom Token", color = LeusisColors.AccentCyan, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRotateDialog = false
                        token = LeusisState.regenerateToken(context)
                        showToast("Bearer token rotated")
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LeusisColors.AccentAmber,
                        contentColor = Color(0xFF1F1300)
                    )
                ) {
                    Text("Rotate Random", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRotateDialog = false }) {
                    Text("Cancel", color = LeusisColors.TextSecondary)
                }
            }
        )
    }

    val statusColor = when {
        isPaused -> LeusisColors.AccentRed
        running -> LeusisColors.AccentEmerald
        else -> LeusisColors.TextMuted
    }
    val statusLabel = when {
        isPaused -> "PAUSED"
        running -> "RUNNING"
        else -> "STOPPED"
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        containerColor = LeusisColors.BgDeep,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!showSettings && !showOnboarding) {
                Column {
                    HorizontalDivider(color = LeusisColors.BorderSubtle)
                    NavigationBar(
                        containerColor = LeusisColors.SurfaceCard,
                        tonalElevation = 0.dp
                    ) {
                        LeusisTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    if (tab == LeusisTab.MEMORY && playbooks.isNotEmpty()) {
                                        BadgedBox(
                                            badge = {
                                                Badge(
                                                    containerColor = LeusisColors.AccentCyan,
                                                    contentColor = Color(0xFF042029)
                                                ) {
                                                    Text("${playbooks.size}", fontSize = 10.sp)
                                                }
                                            }
                                        ) {
                                            Icon(tab.icon, contentDescription = tab.label)
                                        }
                                    } else {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                },
                                label = { Text(tab.label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = LeusisColors.AccentCyan,
                                    selectedTextColor = LeusisColors.AccentCyan,
                                    indicatorColor = LeusisColors.AccentCyan.copy(alpha = 0.14f),
                                    unselectedIconColor = LeusisColors.TextMuted,
                                    unselectedTextColor = LeusisColors.TextMuted
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (showOnboarding) {
                OnboardingScreen(
                    a11y = a11y,
                    micGranted = micGranted,
                    contactsGranted = contactsGranted,
                    notifGranted = notifGranted,
                    ips = ips,
                    tailscaleOnly = tailscaleOnly,
                    keepAwake = keepAwake,
                    profiles = profiles,
                    activeProfileId = activeProfileId,
                    token = token,
                    onRefreshIps = {
                        ips = LeusisState.getDeviceIps()
                        showToast("Endpoints refreshed")
                    },
                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onRequestContacts = { requestContactsPermission() },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onSelectProfile = { profile ->
                        LeusisState.selectProfile(context, profile.id)
                    },
                    onShowMessage = ::showToast,
                    onFinish = {
                        LeusisState.setOnboardingCompleted(context, true)
                        forceOnboarding = false
                        selectedTab = LeusisTab.HOME
                        if (!running) {
                            LeusisState.setServerWantedRunning(context, true)
                            try {
                                context.startForegroundService(Intent(context, LeusisForegroundService::class.java))
                            } catch (e: Exception) {
                                LeusisState.log("Start error: ${e.message}")
                            }
                        }
                    }
                )
            } else if (showSettings) {
                SettingsScreen(
                    a11y = a11y,
                    orbVisible = orbVisible,
                    orbState = orbState,
                    isPaused = isPaused,
                    micGranted = micGranted,
                    contactsGranted = contactsGranted,
                    phoneStateGranted = phoneStateGranted,
                    notifGranted = notifGranted,
                    tailscaleOnly = tailscaleOnly,
                    keepAwake = keepAwake,
                    keepScreenOn = keepScreenOn,
                    yoloMode = yoloMode,
                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onRequestContacts = { requestContactsPermission() },
                    onRequestPhoneState = { phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenGuides = { showGuides = true },
                    onRerunOnboarding = {
                        showSettings = false
                        forceOnboarding = true
                    },
                    onBack = { showSettings = false }
                )
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Shared compact top bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(statusColor)
                                    .border(2.dp, statusColor.copy(alpha = 0.35f), CircleShape)
                            )
                            Spacer(modifier = Modifier.width(9.dp))
                            Text(
                                text = "Leusis",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = LeusisColors.TextPrimary
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Surface(
                                color = LeusisColors.SurfaceCard,
                                shape = RoundedCornerShape(7.dp),
                                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                            ) {
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME}",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                    color = LeusisColors.TextSecondary
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (externalPhoneCallActive) {
                                Surface(
                                    color = LeusisColors.AccentAmber.copy(alpha = 0.18f),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, LeusisColors.AccentAmber.copy(alpha = 0.55f))
                                ) {
                                    Text(
                                        text = "IN CALL",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                        color = LeusisColors.AccentAmber
                                    )
                                }
                            }
                            if (yoloMode) {
                                Surface(
                                    color = LeusisColors.AccentRed.copy(alpha = 0.18f),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, LeusisColors.AccentRed.copy(alpha = 0.55f))
                                ) {
                                    Text(
                                        text = "YOLO",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                        color = LeusisColors.AccentRed
                                    )
                                }
                            }
                            if (running && tailscaleState.status == TailscaleStatus.OFFLINE) {
                                Surface(
                                    color = LeusisColors.AccentRed.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, LeusisColors.AccentRed.copy(alpha = 0.5f))
                                ) {
                                    Text(
                                        text = "TS OFF",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.4.sp,
                                        color = LeusisColors.AccentRed
                                    )
                                }
                            }
                            if (running && watcherState.status != WatcherStatus.NEVER_CONNECTED) {
                                val isOnline = watcherState.status == WatcherStatus.ONLINE
                                val pcColor = if (isOnline) LeusisColors.AccentCyan else LeusisColors.AccentAmber
                                Surface(
                                    color = pcColor.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(1.dp, pcColor.copy(alpha = 0.45f))
                                ) {
                                    Text(
                                        text = if (isOnline) "PC ON" else "PC OFF",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.4.sp,
                                        color = pcColor
                                    )
                                }
                            }
                            Surface(
                                color = statusColor.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = statusLabel,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp,
                                    color = statusColor
                                )
                            }
                            IconButton(
                                onClick = {
                                    val paused = LeusisState.togglePause()
                                    showToast(if (paused) "Emergency pause enabled" else "Resumed")
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPaused) Icons.Rounded.PlayCircle else Icons.Rounded.PauseCircle,
                                    contentDescription = if (isPaused) "Resume" else "Emergency Pause",
                                    tint = if (isPaused) LeusisColors.AccentEmerald else LeusisColors.TextSecondary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = { showGuides = true },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                                    contentDescription = "Quick Guides",
                                    tint = LeusisColors.TextSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = { showSettings = true },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = LeusisColors.TextSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // Update available banner (Home tab)
                    if (selectedTab == LeusisTab.HOME &&
                        availableUpdate != null &&
                        availableUpdate.tagName != dismissedUpdateTag &&
                        updateState.phase in setOf(
                            UpdatePhase.AVAILABLE,
                            UpdatePhase.DOWNLOADING,
                            UpdatePhase.READY_TO_INSTALL
                        )
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = LeusisColors.AccentCyan.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, LeusisColors.AccentCyan.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SystemUpdate,
                                            contentDescription = null,
                                            tint = LeusisColors.AccentCyan,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column {
                                            Text(
                                                text = "Update ${availableUpdate.tagName} available",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = LeusisColors.TextPrimary
                                            )
                                            Text(
                                                text = when (updateState.phase) {
                                                    UpdatePhase.DOWNLOADING -> "Downloading ${updateState.downloadProgress}% (${AppUpdater.formatBytes(updateState.downloadedBytes)} / ${AppUpdater.formatBytes(updateState.totalBytes)})"
                                                    UpdatePhase.READY_TO_INSTALL -> if (updateState.needsInstallPermission) "Allow installs from Leusis to finish" else "Ready to install — tap Install"
                                                    else -> "Size: ${AppUpdater.formatBytes(availableUpdate.apkSizeBytes)}"
                                                },
                                                fontSize = 11.sp,
                                                color = LeusisColors.TextSecondary
                                            )
                                        }
                                    }
                                    if (updateState.phase != UpdatePhase.DOWNLOADING) {
                                        IconButton(
                                            onClick = { dismissedUpdateTag = availableUpdate.tagName },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Dismiss",
                                                tint = LeusisColors.TextMuted,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                                if (updateState.phase == UpdatePhase.DOWNLOADING) {
                                    LinearProgressIndicator(
                                        progress = { (updateState.downloadProgress / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = LeusisColors.AccentCyan,
                                        trackColor = LeusisColors.SurfaceInner
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(
                                            onClick = { showReleaseNotesDialog = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("What's new", fontSize = 12.sp, color = LeusisColors.AccentCyan)
                                        }
                                        Button(
                                            onClick = {
                                                if (updateState.phase == UpdatePhase.READY_TO_INSTALL) {
                                                    AppUpdater.installDownloadedApk(context)
                                                } else {
                                                    AppUpdater.downloadAndInstall(context)
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = LeusisColors.AccentCyan,
                                                contentColor = Color(0xFF042029)
                                            )
                                        ) {
                                            Text(
                                                text = if (updateState.phase == UpdatePhase.READY_TO_INSTALL) "Install" else "Update",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Active tab content
                    when (selectedTab) {
                        LeusisTab.HOME -> HomeTabContent(
                            running = running,
                            ips = ips,
                            token = token,
                            a11y = a11y,
                            orbVisible = orbVisible,
                            isPaused = isPaused,
                            micGranted = micGranted,
                            contactsGranted = contactsGranted,
                            notifGranted = notifGranted,
                            profiles = profiles,
                            activeProfileId = activeProfileId,
                            sipHandlerAvailable = sipHandlerAvailable,
                            geminiKeyConfigured = geminiKeyConfigured,
                            pendingTaskCount = tasks.count { it.status == "pending" || it.status == "in_progress" },
                            onStartLiveCall = {
                                if (!micGranted) {
                                    pendingCallAfterMic = true
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                } else {
                                    GeminiLiveCallManager.ensureInitialized(context)
                                    LiveCallBus.controller?.startOutgoingCall()?.onFailure { err ->
                                        showToast(err.message ?: "Could not start Live Call")
                                    }
                                }
                            },
                            onRefreshIps = {
                                ips = LeusisState.getDeviceIps()
                                showToast("Endpoints refreshed")
                            },
                            onToggleServer = {
                                val intent = Intent(context, LeusisForegroundService::class.java)
                                if (running) {
                                    LeusisState.setServerWantedRunning(context, false)
                                    context.stopService(intent)
                                } else {
                                    LeusisState.setServerWantedRunning(context, true)
                                    context.startForegroundService(intent)
                                }
                            },
                            onRotateToken = { showRotateDialog = true },
                            onSelectProfile = { profile ->
                                LeusisState.selectProfile(context, profile.id)
                                showToast("Active profile: ${profile.name}")
                            },
                            onManageProfiles = { selectedTab = LeusisTab.PROFILES },
                            onOpenSettings = { showSettings = true },
                            onRequestNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                            onOpenA11ySettings = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onShowMessage = ::showToast
                        )

                        LeusisTab.PROFILES -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                                AgentProfilesCard(
                                    profiles = profiles,
                                    activeProfileId = activeProfileId,
                                    primaryEndpointUrl = "http://$primaryIp:${LeusisState.port}/mcp",
                                    token = token,
                                    onOpenGuide = { showGuides = true },
                                    onShowMessage = ::showToast
                                )
                            }
                        }

                        LeusisTab.MEMORY -> LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                MemoryCard(
                                    playbooks = playbooks,
                                    onShowMessage = ::showToast
                                )
                            }
                        }

                        LeusisTab.LOGS -> LogsTab(
                            logs = logs,
                            sessions = sessions,
                            tasks = tasks,
                            scheduledTasks = scheduledTasks,
                            onShowMessage = ::showToast
                        )
                    }
                }
            }

        }
        }

        if (liveCallState.phase != LiveCallPhase.IDLE) {
            LiveCallScreen(snapshot = liveCallState)
        }
    }
}

@Composable
private fun HomeTabContent(
    running: Boolean,
    ips: List<Pair<String, String>>,
    token: String,
    a11y: Boolean,
    orbVisible: Boolean,
    isPaused: Boolean,
    micGranted: Boolean,
    contactsGranted: Boolean,
    notifGranted: Boolean,
    profiles: List<AgentProfile>,
    activeProfileId: String,
    sipHandlerAvailable: Boolean,
    geminiKeyConfigured: Boolean,
    pendingTaskCount: Int,
    onStartLiveCall: () -> Unit,
    onRefreshIps: () -> Unit,
    onToggleServer: () -> Unit,
    onRotateToken: () -> Unit,
    onSelectProfile: (AgentProfile) -> Unit,
    onManageProfiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenA11ySettings: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    var missingSipClient by remember { mutableStateOf<ParsedCallUri?>(null) }
    val serverBorderColor by animateColorAsState(
        targetValue = if (running) LeusisColors.AccentEmerald.copy(alpha = 0.42f) else LeusisColors.BorderSubtle,
        label = "serverBorder"
    )

    missingSipClient?.let { missing ->
        NoSipClientDialog(
            parsed = missing,
            onDismiss = { missingSipClient = null },
            onShowMessage = onShowMessage
        )
    }

    val activeProfile = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()
    val callRoute = activeProfile?.let {
        AgentCallRouter.resolve(it.callUri, geminiKeyConfigured)
    } ?: CallRoute.None

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Hero MCP Server Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = LeusisColors.SurfaceCard,
                border = BorderStroke(1.dp, serverBorderColor)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onToggleServer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(13.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (running) Color(0xFF45121B) else LeusisColors.AccentCyan,
                            contentColor = if (running) LeusisColors.LogError else Color(0xFF042029)
                        ),
                        border = if (running) BorderStroke(1.dp, LeusisColors.AccentRed.copy(alpha = 0.45f)) else null
                    ) {
                        Icon(
                            imageVector = if (running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (running) "Stop MCP Server" else "Start MCP Server",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SectionLabel("ENDPOINTS")
                        IconButton(onClick = onRefreshIps, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh IPs",
                                tint = LeusisColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    if (ips.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(11.dp),
                            color = LeusisColors.SurfaceInner,
                            border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                        ) {
                            Text(
                                text = "No active IPv4 interface found",
                                modifier = Modifier.padding(12.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = LeusisColors.TextMuted
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ips.forEach { (label, ip) ->
                                val url = "http://$ip:${LeusisState.port}/mcp"
                                val displayUrl = "$ip:${LeusisState.port}/mcp"
                                val isTailscale = label == "Tailscale"
                                val shortLabel = if (isTailscale) "TS" else label
                                val badgeColor = if (isTailscale) LeusisColors.AccentCyan else LeusisColors.AccentSky
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(11.dp),
                                    color = LeusisColors.SurfaceInner,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isTailscale) LeusisColors.BorderActive else LeusisColors.BorderSubtle
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 9.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Surface(
                                            color = badgeColor.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(5.dp)
                                        ) {
                                            Text(
                                                text = shortLabel,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = badgeColor
                                            )
                                        }
                                        Text(
                                            text = displayUrl,
                                            modifier = Modifier.weight(1f),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = LeusisColors.TextPrimary
                                        )
                                        IconButton(
                                            onClick = {
                                                copyEndpointAndToken(context, url, token)
                                                LeusisState.log("Copied $label endpoint & token")
                                                onShowMessage("Copied $label endpoint & token")
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.ContentCopy,
                                                contentDescription = "Copy $label endpoint",
                                                tint = LeusisColors.TextSecondary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Masked Bearer token row
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(11.dp),
                        color = LeusisColors.SurfaceInner,
                        border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VpnKey,
                                contentDescription = null,
                                tint = LeusisColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "••••${token.takeLast(4)}",
                                modifier = Modifier.weight(1f),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                maxLines = 1,
                                color = LeusisColors.TextSecondary
                            )
                            TextButton(
                                onClick = {
                                    val primaryIp = ips.firstOrNull()?.second ?: "127.0.0.1"
                                    copyEndpointAndToken(context, "http://$primaryIp:${LeusisState.port}/mcp", token)
                                    LeusisState.log("Copied primary endpoint & token")
                                    onShowMessage("Copied endpoint & token")
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Copy", fontSize = 12.sp, color = LeusisColors.AccentCyan)
                            }
                            OutlinedButton(
                                onClick = onRotateToken,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(32.dp),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
                            ) {
                                Text("Rotate", fontSize = 12.sp, color = LeusisColors.TextPrimary)
                            }
                        }
                    }
                }
            }
        }

        // 2. Prominent Central Hero Call CTA (per-profile SIP/TEL Call URI or BYOK Gemini Live)
        if (activeProfile != null && (callRoute is CallRoute.ExternalUri || callRoute is CallRoute.GeminiLive)) {
            item {
                val useLive = callRoute is CallRoute.GeminiLive
                val parsedCall = (callRoute as? CallRoute.ExternalUri)?.parsed
                val isSip = parsedCall?.scheme == CallScheme.SIP
                val needsSipApp = isSip && !sipHandlerAvailable
                val ctaColor = when {
                    useLive -> LeusisColors.AccentEmerald
                    needsSipApp -> LeusisColors.AccentAmber
                    isSip -> LeusisColors.AccentEmerald
                    else -> LeusisColors.AccentCyan
                }
                val ctaInk = Color(0xFF042029)
                val subtitle = when {
                    useLive && pendingTaskCount > 0 -> "Gemini Live • $pendingTaskCount pending task(s)"
                    useLive -> "In-app Gemini Live • hands-free"
                    else -> parsedCall?.displayTarget.orEmpty()
                }
                val badgeText = when {
                    useLive -> "LIVE"
                    needsSipApp -> "Install SIP"
                    else -> parsedCall?.scheme?.badge.orEmpty()
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            if (useLive) {
                                onStartLiveCall()
                            } else if (parsedCall != null) {
                                when (val res = AgentCallLauncher.launchCall(context, parsedCall.normalizedUri)) {
                                    is CallLaunchResult.Launched -> Unit
                                    is CallLaunchResult.NoSipClient -> missingSipClient = res.parsed
                                    is CallLaunchResult.Error -> onShowMessage(res.message)
                                }
                            }
                        },
                    shape = RoundedCornerShape(20.dp),
                    color = ctaColor,
                    shadowElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(ctaInk.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Call,
                                contentDescription = "Call ${activeProfile.name}",
                                tint = ctaInk,
                                modifier = Modifier.size(23.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Call ${activeProfile.name}",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = ctaInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                fontFamily = if (useLive) FontFamily.Default else FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = ctaInk.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            color = ctaInk.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(7.dp)
                        ) {
                            Text(
                                text = badgeText,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ctaInk
                            )
                        }
                    }
                }
            }
        }

        // 3. Active Profile Quick-Switch Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = LeusisColors.SurfaceCard,
                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SectionLabel("ACTIVE PROFILE")
                        TextButton(
                            onClick = onManageProfiles,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(24.dp)
                        ) {
                            Text("Manage →", fontSize = 11.5.sp, color = LeusisColors.AccentCyan)
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(profiles, key = { it.id }) { profile ->
                            val selected = profile.id == activeProfileId
                            val dotColor = quickChipColor(profile.clientType)
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable { if (!selected) onSelectProfile(profile) },
                                shape = RoundedCornerShape(50),
                                color = if (selected) LeusisColors.AccentCyan.copy(alpha = 0.16f) else LeusisColors.SurfaceInner,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) LeusisColors.AccentCyan.copy(alpha = 0.65f) else LeusisColors.BorderSubtle
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = profile.name,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) LeusisColors.TextPrimary else LeusisColors.TextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Compact System Health Strip
        item {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClick = onOpenSettings),
                shape = RoundedCornerShape(18.dp),
                color = LeusisColors.SurfaceCard,
                border = BorderStroke(1.dp, LeusisColors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SectionLabel("SYSTEM STATUS")
                        Text("Settings →", fontSize = 11.5.sp, color = LeusisColors.TextMuted)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompactStatusPill(
                            modifier = Modifier.weight(0.9f),
                            label = "A11y",
                            active = a11y,
                            onClick = { if (!a11y) onOpenA11ySettings() else onOpenSettings() }
                        )
                        CompactStatusPill(
                            modifier = Modifier.weight(0.8f),
                            label = "Orb",
                            active = orbVisible && !isPaused,
                            alertColor = if (isPaused) LeusisColors.AccentRed else null,
                            onClick = onOpenSettings
                        )
                        CompactStatusPill(
                            modifier = Modifier.weight(0.8f),
                            label = "Mic",
                            active = micGranted,
                            onClick = onOpenSettings
                        )
                        CompactStatusPill(
                            modifier = Modifier.weight(1.3f),
                            label = "Contacts",
                            active = contactsGranted,
                            onClick = onOpenSettings
                        )
                    }
                    if (!notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onRequestNotifications),
                            shape = RoundedCornerShape(10.dp),
                            color = LeusisColors.AccentAmber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, LeusisColors.AccentAmber.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = LeusisColors.AccentAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Enable Notifications",
                                    fontSize = 11.5.sp,
                                    color = LeusisColors.AccentAmber,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactStatusPill(
    modifier: Modifier = Modifier,
    label: String,
    active: Boolean,
    alertColor: Color? = null,
    onClick: () -> Unit
) {
    val color = alertColor ?: if (active) LeusisColors.AccentEmerald else LeusisColors.AccentAmber
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = LeusisColors.SurfaceInner,
        border = BorderStroke(
            1.dp,
            if (active && alertColor == null) LeusisColors.BorderSubtle else color.copy(alpha = 0.45f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = LeusisColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
