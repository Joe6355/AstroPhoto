package com.joe6355.astrophoto

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.OrbitDestination
import com.joe6355.astrophoto.ui.OrbitAppLayout
import com.joe6355.astrophoto.ads.AstroAdProcess
import com.joe6355.astrophoto.ads.AstroAdsController
import com.joe6355.astrophoto.ads.HomeNativeAdCard
import com.joe6355.astrophoto.ads.StartupAdPolicy
import com.joe6355.astrophoto.ads.rememberNativeAdCard
import com.joe6355.astrophoto.processing.jpeg.v2.diagnostics.ProcessingFailureSummary
import com.joe6355.astrophoto.processing.jpeg.v2.diagnostics.PreviousProcessingFailureDetector
import com.joe6355.astrophoto.processing.jpeg.v2.diagnostics.PreviousRunClassification
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var openObservations by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_OBSERVING_PLAN) openObservations = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openObservations = savedInstanceState == null && intent.action == OPEN_OBSERVING_PLAN
        enableEdgeToEdge()
        val previousProcessingFailure = PreviousProcessingFailureDetector(this).detect()
        val interruptedProcessing = ProcessingRecoveryStore(this).pendingInterrupted()
            .filterNot { it.sessionFolder == previousProcessingFailure?.sessionFolder }
        val coldStart = AstroAdProcess.session.claimColdStart(savedInstanceState != null)
        val settings = CameraSettingsStore(this)
        val whatsNewPending = settings.hasPendingWhatsNew()
        val advertising = AstroAdsController(this,
            startupEligible = coldStart && intent.action == Intent.ACTION_MAIN &&
                intent.hasCategory(Intent.CATEGORY_LAUNCHER) && hasCameraPermission() &&
                settings.isOnboardingSeen() && !whatsNewPending && previousProcessingFailure == null &&
                interruptedProcessing.isEmpty())
        setContent {
            AstroPhotoTheme(darkTheme = true, dynamicColor = false) {
                AstroPhotoApp(
                    whatsNewPending = whatsNewPending,
                    openObservations = openObservations,
                    onObservationsHandled = { openObservations = false },
                    initialProcessingFailure = previousProcessingFailure,
                    initialInterruptedProcessing = interruptedProcessing,
                    advertising = advertising
                )
            }
        }
    }
}

@Composable
private fun AstroPhotoApp(
    whatsNewPending: Boolean,
    openObservations: Boolean,
    onObservationsHandled: () -> Unit,
    initialProcessingFailure: ProcessingFailureSummary? = null,
    initialInterruptedProcessing: List<InterruptedSessionProcessing> = emptyList(),
    advertising: AstroAdsController? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val appSettingsStore = remember { CameraSettingsStore(context.applicationContext) }
    var appSettings by remember { mutableStateOf(appSettingsStore.load()) }
    var showSplash by remember { mutableStateOf(true) }
    var processingFailure by remember { mutableStateOf(initialProcessingFailure) }
    var interruptedProcessing by remember { mutableStateOf(initialInterruptedProcessing) }

    // Restore future reminders when the app is opened again after a force stop.
    LaunchedEffect(Unit) { SkyReminders.refresh(context.applicationContext) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        advertising?.startStartup()
        delay(StartupAdPolicy.SPLASH_MILLIS)
        advertising?.finishStartup()
        showSplash = false
    }

    val splashVisible = showSplash || advertising?.appOpenShowing == true
    val lightBars = !splashVisible && appSettings.themeMode == AppThemeMode.LIGHT.name
    val window = context.findComponentActivity()?.window
    LaunchedEffect(window, lightBars) {
        if (window != null) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            bars.isAppearanceLightStatusBars = lightBars
            bars.isAppearanceLightNavigationBars = lightBars
        }
    }
    if (splashVisible) {
        StarSplashScreen(appSettings.transitionsEnabled)
        return
    }

    val recoveryScope = rememberCoroutineScope()
    var openingRecoveredSession by remember { mutableStateOf(false) }
    var recoveryOpenError by remember { mutableStateOf<String?>(null) }
    var advertisingEnabled by remember { mutableStateOf(appSettingsStore.advertisingEnabled()) }
    var showOnboarding by remember {
        mutableStateOf(!appSettingsStore.isOnboardingSeen())
    }
    var pendingHighlights by rememberSaveable { mutableStateOf(whatsNewPending) }
    val navigation = remember { AppNavigationController() }
    val screenState = rememberSaveableStateHolder()
    val plannerPlaces = remember(context) { PlannerPlaceStore(context) }
    var plannerFromReminder by remember { mutableStateOf(false) }
    // This screen leaves composition while a session is open; its scroll position must not.
    val sessionsListState = rememberLazyListState()
    val currentScreen by navigation.currentScreen
    var showExitDialog by navigation.showExitDialog
    var helpReturnScreen by remember { mutableStateOf(AppScreen.Diagnostics) }
    var helpInitialTopic by remember { mutableStateOf<HelpTopic?>(null) }
    var settingsReturnScreen by remember { mutableStateOf(AppScreen.Diagnostics) }
    var aboutReturnScreen by remember { mutableStateOf(AppScreen.Diagnostics) }
    var selfCheckReturnScreen by remember { mutableStateOf(AppScreen.Diagnostics) }
    var selectedSession by remember { mutableStateOf<SessionSummary?>(null) }
    var pendingSessionAction by remember { mutableStateOf<SessionManagementAction?>(null) }
    var recentSession by remember { mutableStateOf<SessionSummary?>(null) }
    var cameraNavigationEnabled by remember { mutableStateOf(true) }
    val seriesState by SeriesCaptureCoordinator.state.collectAsState()
    val processingStates by SessionProcessingCoordinator.states.collectAsState()
    // Only the busy flag affects navigation. Progress updates belong to the active screen.
    val busy by remember { derivedStateOf { seriesState?.running == true || processingStates.values.any { it.running } } }
    LaunchedEffect(openObservations) {
        if (openObservations) {
            // A notification must never take the user out of capture, processing or an open editor.
            if (!busy && !showOnboarding && !showExitDialog && processingFailure == null &&
                interruptedProcessing.isEmpty() && currentScreen in listOf(
                    AppScreen.Diagnostics, AppScreen.Settings, AppScreen.Sessions)) {
                plannerFromReminder = true
                navigation.navigateTo(AppScreen.NightPlanner)
            }
            onObservationsHandled()
        }
    }
    val sessionsVisible = currentScreen == AppScreen.Sessions ||
        (currentScreen == AppScreen.SessionDetails && selectedSession == null)
    val showWhatsNew = pendingHighlights && currentScreen == AppScreen.Diagnostics &&
        !showOnboarding && !showExitDialog && processingFailure == null && interruptedProcessing.isEmpty() &&
        !busy
    val nativeAllowed = advertisingEnabled &&
        (currentScreen == AppScreen.Diagnostics || sessionsVisible) && !showOnboarding && !showWhatsNew && !showExitDialog &&
        processingFailure == null && interruptedProcessing.isEmpty() && !busy
    LaunchedEffect(nativeAllowed, sessionsVisible) {
        advertising?.setNativeAllowed(nativeAllowed, forSessions = sessionsVisible)
    }
    val nativeAdView = rememberNativeAdCard(advertising?.nativeAd)
    val sessionsAdView = rememberNativeAdCard(advertising?.sessionsAd, compact = true)
    val sessionsAdContent: (@Composable (androidx.compose.ui.unit.Dp) -> Unit)? =
        if (nativeAllowed && sessionsVisible && sessionsAdView != null) {
            { height -> HomeNativeAdCard(sessionsAdView, sessionHeight = height) }
        } else null
    LaunchedEffect(currentScreen) {
        if (currentScreen == AppScreen.Diagnostics) {
            recentSession = try {
                SessionBrowserRepository(context.applicationContext).loadSessions().firstOrNull()
            } catch (_: SecurityException) {
                null
            }
        }
    }
    var sessionManagerMessage by remember { mutableStateOf<String?>(null) }
    var cameraPermissionGranted by remember {
        mutableStateOf(context.hasCameraPermission())
    }
    var cameraPermissionBlocked by remember { mutableStateOf(false) }
    // A cold notification launch needs neither camera access nor a permission dialog over the plan.
    var initialCameraPromptHandled by rememberSaveable { mutableStateOf(openObservations) }
    val activity = context.findComponentActivity()
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        cameraPermissionGranted = granted
        cameraPermissionBlocked = !granted &&
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    }

    DisposableEffect(activity, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                cameraPermissionGranted = context.hasCameraPermission()
                if (cameraPermissionGranted) cameraPermissionBlocked = false
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    fun requestCameraPermission() {
        if (cameraPermissionBlocked) {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                )
            )
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun navigateTo(screen: AppScreen) {
        navigation.navigateTo(screen)
    }

    fun navigateBack() {
        if (currentScreen == AppScreen.Help) {
            helpInitialTopic = null
        }
        navigation.navigateBack()
    }

    fun navigateToSessionsAfterDelete() {
        navigation.navigateToSessionsAfterDelete()
    }

    fun openRecoveredSession(folder: String, acknowledge: () -> Unit) {
        if (openingRecoveredSession) return
        openingRecoveredSession = true
        recoveryOpenError = null
        recoveryScope.launch {
            try {
                val restored = SessionBrowserRepository(context.applicationContext).loadSessions()
                    .firstOrNull { it.folderName == folder }
                if (restored == null) {
                    recoveryOpenError = "Сессия сейчас недоступна. Проверьте доступ к фотографиям."
                } else {
                    selectedSession = restored
                    pendingSessionAction = null
                    navigation.navigateTopLevel(AppScreen.Sessions)
                    navigateTo(AppScreen.SessionDetails)
                    acknowledge()
                }
            } catch (_: SecurityException) {
                recoveryOpenError = "Разрешите приложению доступ к фотографиям и повторите попытку."
            } finally {
                openingRecoveredSession = false
            }
        }
    }

    BackHandler(enabled = showExitDialog) {
        showExitDialog = false
    }

    BackHandler(
        enabled = (currentScreen != AppScreen.Camera || !cameraPermissionGranted) &&
            !showOnboarding &&
            !showWhatsNew &&
            !showExitDialog
    ) {
        navigateBack()
    }

    LaunchedEffect(cameraPermissionGranted, showWhatsNew, openObservations, currentScreen) {
        if (!cameraPermissionGranted && !initialCameraPromptHandled && !showWhatsNew &&
            !openObservations && currentScreen == AppScreen.Diagnostics) {
            initialCameraPromptHandled = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    AstroPhotoTheme(
        darkTheme = appSettings.themeMode != AppThemeMode.LIGHT.name,
        dynamicColor = false,
        veryDark = appSettings.themeMode == AppThemeMode.VERY_DARK.name,
        redNight = appSettings.themeMode == AppThemeMode.RED_NIGHT.name,
        transitionsEnabled = appSettings.transitionsEnabled
    ) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        OrbitAppLayout(
            screen = currentScreen,
            selected = when (currentScreen) {
                AppScreen.Diagnostics -> OrbitDestination.HOME
                AppScreen.Camera -> OrbitDestination.CAMERA
                AppScreen.Sessions, AppScreen.SessionDetails -> OrbitDestination.SESSIONS
                else -> null
            },
            navigationEnabled = currentScreen != AppScreen.Camera || cameraNavigationEnabled,
            fullWidth = currentScreen == AppScreen.Camera,
            onSelected = { destination ->
                navigation.navigateTopLevel(when (destination) {
                    OrbitDestination.HOME -> AppScreen.Diagnostics
                    OrbitDestination.CAMERA -> AppScreen.Camera
                    OrbitDestination.SESSIONS -> AppScreen.Sessions
                })
            }
        ) {
        val screenAvailableWithoutCamera = currentScreen == AppScreen.Diagnostics ||
            currentScreen == AppScreen.Sessions || currentScreen == AppScreen.SessionDetails ||
            currentScreen == AppScreen.DiagnosticsDetails ||
            currentScreen == AppScreen.About ||
            currentScreen == AppScreen.Settings ||
            currentScreen == AppScreen.Help ||
            currentScreen == AppScreen.Privacy ||
            currentScreen == AppScreen.SelfCheck || currentScreen == AppScreen.NightPlanner
        if (cameraPermissionGranted || screenAvailableWithoutCamera) {
            when (currentScreen) {
                AppScreen.Diagnostics -> {
                    AstroHomeScreen(
                        onOpenCamera = { navigateTo(AppScreen.Camera) },
                        onOpenPlanner = {
                            plannerFromReminder = false
                            navigateTo(AppScreen.NightPlanner)
                        },
                        onOpenSessions = { navigateTo(AppScreen.Sessions) },
                        onOpenSettings = {
                            appSettings = appSettingsStore.load()
                            settingsReturnScreen = AppScreen.Diagnostics
                            navigateTo(AppScreen.Settings)
                        },
                        recentSession = recentSession,
                        onOpenRecentSession = {
                            recentSession?.let { session ->
                                selectedSession = session
                                navigateTo(AppScreen.SessionDetails)
                            }
                        },
                        nativeAdContent = if (nativeAllowed && nativeAdView != null) {
                            { HomeNativeAdCard(nativeAdView) }
                        } else null
                    )
                }
                AppScreen.DiagnosticsDetails -> CameraDiagnosticsScreen(
                    onBack = { navigateBack() }
                )
                AppScreen.NightPlanner -> screenState.SaveableStateProvider("night-planner") {
                    NightPlannerScreen(
                        store = plannerPlaces,
                        fromReminder = plannerFromReminder,
                        cameraPermission = cameraPermissionGranted,
                        requestCamera = ::requestCameraPermission,
                        onBack = { navigateBack() },
                        onOpenCamera = navigation::openGuidedCamera
                    )
                }
                AppScreen.Camera -> CameraScreen(
                    onBackToDiagnostics = { navigateBack() },
                    onNavigationAvailabilityChanged = { cameraNavigationEnabled = it },
                    onOpenSessions = { navigation.navigateTopLevel(AppScreen.Sessions) },
                    skyGuide = navigation.cameraGuide,
                    showSkyMarker = navigation.showCameraGuide,
                    onHideSkyMarker = navigation::hideCameraGuide,
                    onOpenHelp = { topic ->
                        helpReturnScreen = AppScreen.Camera
                        helpInitialTopic = topic
                        navigateTo(AppScreen.Help)
                    }
                )
                AppScreen.Sessions -> screenState.SaveableStateProvider("sessions") {
                    SessionsScreen(
                        listState = sessionsListState,
                        nativeAdContent = sessionsAdContent,
                        onBack = { navigateBack() },
                        statusMessage = sessionManagerMessage,
                        onManageSession = { session, action ->
                            sessionManagerMessage = null
                            selectedSession = session
                            pendingSessionAction = action
                            navigateTo(AppScreen.SessionDetails)
                        },
                        onOpenDetails = { session ->
                            sessionManagerMessage = null
                            pendingSessionAction = null
                            selectedSession = session
                            navigateTo(AppScreen.SessionDetails)
                        }
                    )
                }
                AppScreen.SessionDetails -> selectedSession?.let { session ->
                    SessionDetailsScreen(
                        session = session,
                        initialManagementAction = pendingSessionAction,
                        onManagementActionHandled = { pendingSessionAction = null },
                        onBack = { navigateBack() },
                        onActivated = {},
                        onRenamed = { renamed ->
                            selectedSession = renamed
                        },
                        onDeleted = { message ->
                            sessionManagerMessage = message
                            selectedSession = null
                            navigateToSessionsAfterDelete()
                        },
                        onOpenHelp = { topic ->
                            helpReturnScreen = AppScreen.SessionDetails
                            helpInitialTopic = topic
                            navigateTo(AppScreen.Help)
                        },
                        onPrepareResultAd = { advertising?.prepareResultAd() },
                        onShowResultAd = { source ->
                            if (currentScreen == AppScreen.SessionDetails && !showExitDialog &&
                                processingFailure == null && interruptedProcessing.isEmpty()
                            ) {
                                advertising?.showResultAdIfReady(source)
                            }
                        }
                    )
                } ?: run {
                    SessionsScreen(
                        listState = sessionsListState,
                        nativeAdContent = sessionsAdContent,
                        onBack = { navigateBack() },
                        statusMessage = sessionManagerMessage,
                        onManageSession = { session, action ->
                            sessionManagerMessage = null
                            selectedSession = session
                            pendingSessionAction = action
                            navigateTo(AppScreen.SessionDetails)
                        },
                        onOpenDetails = { session ->
                            pendingSessionAction = null
                            selectedSession = session
                            navigateTo(AppScreen.SessionDetails)
                        }
                    )
                }
                AppScreen.Settings -> AppSettingsScreen(
                    settings = appSettings,
                    onSettingsChanged = { updated ->
                        appSettings = updated
                        appSettingsStore.saveAppSettings(updated)
                    },
                    onReset = {
                        appSettings = appSettingsStore.reset()
                    },
                    onOpenHelp = {
                        helpReturnScreen = AppScreen.Settings
                        helpInitialTopic = null
                        navigateTo(AppScreen.Help)
                    },
                    onShowOnboarding = {
                        showOnboarding = true
                    },
                    onOpenAbout = {
                        aboutReturnScreen = AppScreen.Settings
                        navigateTo(AppScreen.About)
                    },
                    onOpenSelfCheck = {
                        selfCheckReturnScreen = AppScreen.Settings
                        navigateTo(AppScreen.SelfCheck)
                    },
                    onOpenDiagnostics = {
                        navigateTo(AppScreen.DiagnosticsDetails)
                    },
                    onOpenPrivacy = { navigateTo(AppScreen.Privacy) },
                    advertisingEnabled = advertisingEnabled,
                    onAdvertisingEnabledChanged = { enabled ->
                        val saved = appSettingsStore.saveAdvertisingEnabled(enabled)
                        if (saved) {
                            advertisingEnabled = enabled
                            advertising?.updateAdvertisingEnabled(enabled)
                        }
                        saved
                    },
                    onBack = { navigateBack() }
                )
                AppScreen.Help -> HelpScreen(
                    initialTopic = helpInitialTopic,
                    onBack = {
                        navigateBack()
                    }
                )
                AppScreen.About -> AboutScreen(
                    cameraPermissionGranted = cameraPermissionGranted,
                    onRequestCameraPermission = {
                        requestCameraPermission()
                    },
                    onOpenHelp = {
                        helpReturnScreen = AppScreen.About
                        helpInitialTopic = null
                        navigateTo(AppScreen.Help)
                    },
                    onOpenSettings = {
                        appSettings = appSettingsStore.load()
                        settingsReturnScreen = AppScreen.About
                        navigateTo(AppScreen.Settings)
                    },
                    onOpenSelfCheck = {
                        selfCheckReturnScreen = AppScreen.About
                        navigateTo(AppScreen.SelfCheck)
                    },
                    onOpenPrivacy = { navigateTo(AppScreen.Privacy) },
                    onBack = { navigateBack() }
                )
                AppScreen.Privacy -> PrivacyPolicyScreen(onBack = { navigateBack() })
                AppScreen.SelfCheck -> SelfCheckScreen(
                    cameraPermissionGranted = cameraPermissionGranted,
                    onRequestCameraPermission = {
                        requestCameraPermission()
                    },
                    onBack = { navigateBack() }
                )
            }
        } else {
            PermissionScreen(
                permissionBlocked = cameraPermissionBlocked,
                onRequestPermission = {
                    requestCameraPermission()
                },
                onOpenAbout = {
                    aboutReturnScreen = AppScreen.Diagnostics
                    navigateTo(AppScreen.About)
                }
            )
        }
        }
    }
    if (showOnboarding) {
        OnboardingDialog(
            onFinished = {
                appSettingsStore.setOnboardingSeen(true)
                showOnboarding = false
            }
        )
    }
    if (showWhatsNew) {
        LaunchedEffect(Unit) { appSettingsStore.markWhatsNewSeen() }
        WhatsNewSheet(onDismiss = { pendingHighlights = false })
    }
    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выйти из AstroPhoto?") },
            text = { Text("Нажмите «Выйти», чтобы закрыть приложение, или «Отмена», чтобы остаться.") },
            confirmButton = {
                AstroPrimaryButton(
                    onClick = {
                        showExitDialog = false
                        activity?.finish()
                    }
                ) {
                    Text("Выйти")
                }
            },
            dismissButton = {
                AstroTextButton(onClick = { showExitDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }
    processingFailure?.let { failure ->
        fun dismissFailure() {
            PreviousProcessingFailureDetector(context.applicationContext).dismiss(failure)
            ProcessingRecoveryStore(context.applicationContext).markFinished(failure.sessionFolder)
            processingFailure = null
            recoveryOpenError = null
        }
        AlertDialog(
            onDismissRequest = {
                if (!openingRecoveredSession) dismissFailure()
            },
            modifier = Modifier.testTag("processing-recovery-dialog"),
            title = {
                Text(
                    if (failure.classification ==
                        PreviousRunClassification.PROCESSING_COMPLETED_UI_FAILURE
                    ) {
                        "JPEG-результат сохранён"
                    } else {
                        "JPEG-обработка была остановлена"
                    }
                )
            },
            text = {
                Text(failure.message + "\nСовместимые сохранённые этапы будут использованы при повторном запуске." +
                    recoveryOpenError?.let { "\n$it" }.orEmpty())
            },
            confirmButton = {
                AstroTextButton(
                    enabled = !openingRecoveredSession,
                    onClick = { openRecoveredSession(failure.sessionFolder, ::dismissFailure) }
                ) {
                    Text("Открыть сессию")
                }
            },
            dismissButton = {
                AstroTextButton(enabled = !openingRecoveredSession, onClick = { dismissFailure() }) {
                    Text("Понятно")
                }
            }
        )
    }
    if (processingFailure == null) interruptedProcessing.firstOrNull()?.let { interrupted ->
        fun dismissInterrupted() {
            ProcessingRecoveryStore(context.applicationContext).markFinished(interrupted.sessionFolder)
            interruptedProcessing = interruptedProcessing.drop(1)
            recoveryOpenError = null
        }
        AlertDialog(
            onDismissRequest = { if (!openingRecoveredSession) dismissInterrupted() },
            modifier = Modifier.testTag("processing-recovery-dialog"),
            title = { Text("Обработка была прервана") },
            text = {
                Text(
                    "${interrupted.label} в сессии «${interrupted.sessionFolder}» не завершена. " +
                        "Исходные кадры сохранены: откройте сессию и запустите обработку снова. " +
                        "Совместимые сохранённые этапы будут использованы повторно." +
                        recoveryOpenError?.let { "\n$it" }.orEmpty()
                )
            },
            confirmButton = {
                AstroTextButton(enabled = !openingRecoveredSession,
                    onClick = { openRecoveredSession(interrupted.sessionFolder, ::dismissInterrupted) }) {
                    Text("Открыть сессию")
                }
            },
            dismissButton = {
                AstroTextButton(enabled = !openingRecoveredSession, onClick = { dismissInterrupted() }) {
                    Text("Понятно")
                }
            }
        )
    }
    }
}

@Composable
private fun StarSplashScreen(animated: Boolean) {
    val glow = if (animated) rememberInfiniteTransition(label = "stars").animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "starGlow"
    ) else null
    val stars = remember {
        listOf(
            0.08f to 0.12f, 0.2f to 0.28f, 0.35f to 0.09f, 0.52f to 0.21f,
            0.7f to 0.1f, 0.88f to 0.26f, 0.12f to 0.55f, 0.3f to 0.72f,
            0.47f to 0.48f, 0.65f to 0.65f, 0.82f to 0.52f, 0.93f to 0.78f,
            0.16f to 0.9f, 0.55f to 0.87f, 0.76f to 0.92f
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val intensity = glow?.value ?: 0.8f
            stars.forEachIndexed { index, star ->
                val starAlpha = if (index % 2 == 0) intensity else 1f - intensity * 0.35f
                drawCircle(
                    color = Color.White.copy(alpha = starAlpha.coerceIn(0.25f, 0.9f)),
                    radius = if (index % 3 == 0) 3.2f else 2f,
                    center = Offset(size.width * star.first, size.height * star.second)
                )
            }
        }
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AstroPhotoLogo(
                modifier = Modifier
                    .size(92.dp)
                    .padding(bottom = 10.dp)
            )
            Text(
                text = "AstroPhoto",
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Ручная ночная камера",
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                color = AstroColors.TextSecondary
            )
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(top = 22.dp)
                    .size(24.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

@Composable
private fun PermissionScreen(
    onRequestPermission: () -> Unit,
    onOpenAbout: () -> Unit,
    permissionBlocked: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "AstroPhoto",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Доступ к камере",
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = if (permissionBlocked) {
                "Разрешите доступ к камере в настройках приложения, затем вернитесь в AstroPhoto."
            } else {
                "Разрешите доступ к камере, чтобы видеть изображение и делать снимки."
            },
            modifier = Modifier.padding(top = 32.dp, bottom = 20.dp),
            style = MaterialTheme.typography.bodyLarge
        )
        AstroPrimaryButton(onClick = onRequestPermission) {
            Text(if (permissionBlocked) "Открыть настройки" else "Разрешить камеру")
        }
        AstroTextButton(
            onClick = onOpenAbout,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text("О приложении")
        }
    }
}

@Composable
private fun CameraDiagnosticsScreen(
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var state by remember { mutableStateOf<DiagnosticsState>(DiagnosticsState.Loading) }

    LaunchedEffect(Unit) {
        state = withContext(Dispatchers.Default) {
            readCameraDiagnostics(context.applicationContext).fold(
                onSuccess = { DiagnosticsState.Ready(it) },
                onFailure = {
                    DiagnosticsState.Error(
                        it.message ?: "Не удалось прочитать характеристики камеры"
                    )
                }
            )
        }
    }

    when (val currentState = state) {
        DiagnosticsState.Loading -> LoadingScreen()
        is DiagnosticsState.Error -> ErrorScreen(currentState.message)
        is DiagnosticsState.Ready -> DiagnosticsList(
            info = currentState.info,
            onBack = onBack
        )
    }
}

@Composable
private fun LoadingScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator()
        Text(
            text = "Читаем характеристики камеры…",
            modifier = Modifier.padding(top = 16.dp)
        )
    }
}

@Composable
private fun ErrorScreen(message: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Не удалось выполнить диагностику",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.error
        )
        Text(
            text = message,
            modifier = Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

@Composable
private fun DiagnosticsList(
    info: CameraDiagnosticInfo,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var copyStatus by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = 24.dp,
            end = 16.dp,
            bottom = 36.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            com.joe6355.astrophoto.ui.AstroTopBar(
                title = "Диагностика камеры",
                onBack = onBack
            )
        }

        info.warning?.let { warning ->
            item {
                WarningCard(warning)
            }
        }

        items(info.rows) { row ->
            DiagnosticCard(row)
        }
        item {
            AstroPrimaryButton(
                onClick = {
                    val text = buildString {
                        appendLine("AstroPhoto diagnostics")
                        info.warning?.let { appendLine("Warning: $it") }
                        info.rows.forEach { appendLine("${it.name}: ${it.value}") }
                    }
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(
                        ClipData.newPlainText("AstroPhoto diagnostics", text)
                    )
                    copyStatus = if (clipboard == null) {
                        "Буфер обмена недоступен"
                    } else {
                        "Диагностика скопирована"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Скопировать диагностику")
            }
            copyStatus?.let {
                Text(
                    text = it,
                    modifier = Modifier.padding(top = 6.dp),
                    color = if (it.endsWith("скопирована")) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }
        }
    }
}

private sealed interface DiagnosticsState {
    data object Loading : DiagnosticsState
    data class Ready(val info: CameraDiagnosticInfo) : DiagnosticsState
    data class Error(val message: String) : DiagnosticsState
}

@Preview(showBackground = true)
@Composable
private fun PermissionScreenPreview() {
    AstroPhotoTheme(darkTheme = true, dynamicColor = false) {
        Surface(
            color = AstroColors.Background,
            contentColor = AstroColors.TextPrimary
        ) {
            PermissionScreen(
                onRequestPermission = {},
                onOpenAbout = {}
            )
        }
    }
}
