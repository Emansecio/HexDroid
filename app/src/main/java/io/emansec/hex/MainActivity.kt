package io.emansec.hex

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.emansec.hex.service.HexVoiceService
import io.emansec.hex.service.PermissionHelper
import io.emansec.hex.service.TextInjector
import io.emansec.hex.ui.bubble.HexRuneMark
import io.emansec.hex.ui.bubble.HexRuneVisualMode
import io.emansec.hex.ui.components.QuietStatusBadge
import io.emansec.hex.ui.screens.BubbleStudioScreen
import io.emansec.hex.ui.screens.EnginesScreen
import io.emansec.hex.ui.screens.HomeSetupScreen
import io.emansec.hex.ui.screens.VaultScreen
import io.emansec.hex.ui.theme.HexPalette
import io.emansec.hex.ui.theme.HexTheme
import kotlinx.coroutines.launch

private enum class HexTab(
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("Início", Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    VAULT("Histórico", Icons.Rounded.History, Icons.Outlined.History),
    ENGINES("Idiomas", Icons.Rounded.Waves, Icons.Outlined.Waves),
    STUDIO("Bolha", Icons.Rounded.Tune, Icons.Outlined.Tune)
}

class MainActivity : ComponentActivity() {
    private var selectedTabOrdinal: Int = 0
    private var isUiParked: Boolean = false
    private var parkUiJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedTabOrdinal = savedInstanceState?.getInt(KEY_ACTIVE_TAB, 0) ?: 0
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(HexPalette.CanvasVoid.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(HexPalette.CanvasVoid.toArgb())
        )
        mountComposeUi()
    }

    override fun onStart() {
        super.onStart()
        parkUiJob?.cancel()
        parkUiJob = null
        if (isUiParked) {
            mountComposeUi()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing || isChangingConfigurations) return
        parkUiJob?.cancel()
        parkUiJob = lifecycleScope.launch {
            // Release MainActivity's Compose SlotTable + Material3 tree after 15 s in background
            // so the always-on dictation process stays ultra-lean while preserving the Recents task.
            delay(15_000L)
            if (!isFinishing && !isChangingConfigurations && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                parkComposeUiForStandby()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB, selectedTabOrdinal)
    }

    private fun mountComposeUi() {
        isUiParked = false
        val initialTab = HexTab.entries.getOrElse(selectedTabOrdinal) { HexTab.HOME }
        setContent {
            HexTheme {
                HexMainRoot(
                    initialTab = initialTab,
                    onTabSelected = { selectedTabOrdinal = it.ordinal }
                )
            }
        }
    }

    private fun parkComposeUiForStandby() {
        if (isUiParked) return
        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        if (contentRoot != null) {
            for (i in 0 until contentRoot.childCount) {
                (contentRoot.getChildAt(i) as? ComposeView)?.disposeComposition()
            }
        }
        setContentView(View(this))
        isUiParked = true
        HexApplication.instance.asrEngine.purgeNativeHeapIfIdle()
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "hex_active_tab"
    }
}

@Composable
private fun HexMainRoot(
    initialTab: HexTab,
    onTabSelected: (HexTab) -> Unit
) {
    val context = LocalContext.current
    val app = remember { HexApplication.instance }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var permissions by remember { mutableStateOf(PermissionHelper.inspect(context)) }
    var activeTab by remember { mutableStateOf(initialTab) }
    var downloadingPackId by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    // Single lifecycle observer replaces duplicate Activity.onResume + DisposableEffect calls
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissions = PermissionHelper.inspect(context)
                HexVoiceService.startIfPermitted(context)
                app.overlayController.syncAttachment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissions = PermissionHelper.inspect(context)
        if (permissions.microphoneGranted) {
            HexVoiceService.startIfPermitted(context)
            app.overlayController.syncAttachment()
        }
    }

    Scaffold(
        containerColor = HexPalette.CanvasVoid,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 88.dp)
            )
        },
        topBar = {
            HexTopBar(accessibilityEnabled = permissions.accessibilityEnabled)
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(110))
                },
                label = "tab_content"
            ) { tab ->
                when (tab) {
                    HexTab.HOME -> {
                        val settings by app.preferences.settings.collectAsState()
                        val engineState by app.asrEngine.engineState.collectAsState()
                        val bubbleAttached by app.overlayController.isAttached.collectAsState()
                        HomeSetupScreen(
                            permissions = permissions,
                            settings = settings,
                            engineState = engineState,
                            bubbleAttached = bubbleAttached,
                            onToggleBubble = { enabled ->
                                app.preferences.update { it.copy(bubbleEnabled = enabled) }
                                if (enabled) {
                                    HexVoiceService.startIfPermitted(context)
                                    app.overlayController.syncAttachment()
                                } else {
                                    app.overlayController.detach()
                                }
                            },
                            onChangeLanguage = { lang ->
                                app.preferences.update { it.copy(languageMode = lang) }
                            },
                            onRequestMic = {
                                val reqs = buildList {
                                    add(Manifest.permission.RECORD_AUDIO)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                micPermLauncher.launch(reqs)
                            },
                            onOpenOverlaySettings = {
                                runCatching { context.startActivity(PermissionHelper.overlaySettingsIntent(context)) }
                            },
                            onOpenAccessibilitySettings = {
                                runCatching { context.startActivity(PermissionHelper.accessibilitySettingsIntent()) }
                            },
                            onOpenAppDetails = {
                                runCatching { context.startActivity(PermissionHelper.appDetailsIntent(context)) }
                            },
                            onRequestBatteryExemption = {
                                runCatching { context.startActivity(PermissionHelper.batteryExemptionIntent(context)) }
                            }
                        )
                    }

                    HexTab.VAULT -> {
                        val vaultEntries by app.vault.entries.collectAsState()
                        val lexiconSnap by app.lexicon.snapshot.collectAsState()
                        val savedTerms = remember(lexiconSnap.saved) {
                            lexiconSnap.saved.mapTo(HashSet()) { it.term }
                        }
                        VaultScreen(
                            entries = vaultEntries,
                            savedTerms = savedTerms,
                            onCopyEntry = { entry ->
                                TextInjector.copyToClipboard(context, entry.text, markSensitive = false)
                                app.feedback.onSavedToClipboard(
                                    app.preferences.settings.value.hapticStrength,
                                    playSound = false
                                )
                            },
                            onDeleteEntry = { entry ->
                                app.vault.delete(entry.id)
                                scope.launch {
                                    val res = snackbarHostState.showSnackbar(
                                        message = "Transcrição removida",
                                        actionLabel = "Desfazer",
                                        duration = SnackbarDuration.Short
                                    )
                                    if (res == SnackbarResult.ActionPerformed) {
                                        app.vault.undoLastDelete()
                                    }
                                }
                            },
                            onSaveVocabInput = { raw ->
                                val saved = app.lexicon.addFromUserInput(raw)
                                if (saved != null) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            message = "Salvo no vocabulário: ${saved.term}",
                                            duration = SnackbarDuration.Short
                                        )
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                        )
                    }

                    HexTab.ENGINES -> {
                        val settings by app.preferences.settings.collectAsState()
                        val engineState by app.asrEngine.engineState.collectAsState()
                        val installedPacks by app.modelManager.installedPacks.collectAsState()
                        val lexiconSnap by app.lexicon.snapshot.collectAsState()
                        EnginesScreen(
                            catalog = app.modelManager.catalog,
                            installedPackIds = installedPacks,
                            activePackId = settings.activePackId,
                            engineState = engineState,
                            downloadingPackId = downloadingPackId,
                            downloadProgress = downloadProgress,
                            settings = settings,
                            lexicon = lexiconSnap,
                            onSelectPack = { pack ->
                                scope.launch {
                                    if (pack.id !in installedPacks) {
                                        downloadingPackId = pack.id
                                        downloadProgress = 0.04f
                                        val dl = app.modelManager.downloadExtraPack(pack.id) { p ->
                                            downloadProgress = p
                                        }
                                        downloadingPackId = null
                                        if (dl.isFailure) {
                                            snackbarHostState.showSnackbar(
                                                "Falha no download: ${dl.exceptionOrNull()?.message ?: "verifique a rede"}"
                                            )
                                            return@launch
                                        }
                                    }
                                    app.preferences.update {
                                        val defaultLang = pack.defaultCandidates.substringBefore(',')
                                        it.copy(
                                            activePackId = pack.id,
                                            languageMode = if (pack.id == "en-es-it-pt") "AUTO" else defaultLang
                                        )
                                    }
                                    app.asrEngine.prepareOnDiskForStandby(pack.id)
                                }
                            },
                            onToggleLivePreview = { v ->
                                app.preferences.update { it.copy(liveStreamingPreview = v) }
                            },
                            onToggleFillerCleanup = { v ->
                                app.preferences.update { it.copy(fillerCleanup = v) }
                            },
                            onToggleAutoLearn = { v ->
                                app.preferences.update { it.copy(autoLearnVocabulary = v) }
                            },
                            onAddVocabInput = { raw ->
                                app.lexicon.addFromUserInput(raw) != null
                            },
                            onRemoveSavedVocab = { id ->
                                app.lexicon.removeSaved(id)
                            },
                            onPromoteLearnedWord = { key ->
                                app.lexicon.promoteLearned(key)
                            },
                            onDismissLearnedWord = { key ->
                                app.lexicon.dismissLearned(key)
                            },
                            onPromoteAutoCorrection = { ruleId ->
                                app.lexicon.promoteAutoCorrection(ruleId)
                            },
                            onDismissAutoCorrection = { ruleId ->
                                app.lexicon.dismissAutoCorrection(ruleId)
                            }
                        )
                    }

                    HexTab.STUDIO -> {
                        val settings by app.preferences.settings.collectAsState()
                        BubbleStudioScreen(
                            settings = settings,
                            feedback = app.feedback,
                            onUpdateSettings = { transform -> app.preferences.update(transform) }
                        )
                    }
                }
            }

            // Smooth bottom scrim keeps scrolled cards clear of the floating dock and system nav bar
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.36f to HexPalette.CanvasVoid.copy(alpha = 0.90f),
                                1.0f to HexPalette.CanvasVoid
                            )
                        )
                    )
                    .navigationBarsPadding()
                    .padding(top = 18.dp, bottom = 10.dp, start = 16.dp, end = 16.dp)
            ) {
                FloatingBottomDock(
                    activeTab = activeTab,
                    onSelectTab = {
                        activeTab = it
                        onTabSelected(it)
                    }
                )
            }
        }
    }
}

@Composable
private fun HexTopBar(accessibilityEnabled: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .background(HexPalette.CanvasVoid)
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HexRuneMark(mode = HexRuneVisualMode.IDLE, size = 22.dp)
            Spacer(Modifier.width(9.dp))
            Text(
                text = "Hex",
                style = MaterialTheme.typography.titleLarge,
                color = HexPalette.InkPrimary
            )
        }

        QuietStatusBadge(
            label = if (accessibilityEnabled) "Auto-paste" else "Ctrl+V",
            tint = if (accessibilityEnabled) HexPalette.EmeraldInjected else HexPalette.AmberClipboard,
            background = if (accessibilityEnabled) HexPalette.EmeraldWash else HexPalette.AmberWash,
            showDot = true
        )
    }
}

@Composable
private fun FloatingBottomDock(
    activeTab: HexTab,
    onSelectTab: (HexTab) -> Unit,
    modifier: Modifier = Modifier
) {
    // Exact concentric geometry: outer 26.dp - 5.dp uniform padding = inner 21.dp
    val outerShape = RoundedCornerShape(26.dp)
    val innerShape = RoundedCornerShape(21.dp)

    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(HexPalette.GlassObsidianDeep)
            .border(0.5.dp, HexPalette.Hairline, outerShape)
            .padding(5.dp)
    ) {
        for (i in HexTab.entries.indices) {
            val tab = HexTab.entries[i]
            val selected = tab == activeTab
            val bg by animateColorAsState(
                targetValue = if (selected) HexPalette.Surface2 else Color.Transparent,
                animationSpec = tween(150),
                label = "dock_bg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) HexPalette.InkPrimary else HexPalette.InkSubtle,
                animationSpec = tween(150),
                label = "dock_fg"
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(innerShape)
                    .background(bg)
                    .clickable { onSelectTab(tab) }
                    .padding(vertical = 6.dp, horizontal = 4.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = tab.title,
                        tint = if (selected) HexPalette.InkPrimary else fg,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = tab.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = fg,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
