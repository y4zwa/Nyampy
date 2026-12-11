package dev.yazwa.nyampy.ui.main

import androidx.activity.compose.LocalActivity
import dev.yazwa.nyampy.ui.components.ControllerActivity
import android.net.VpnService
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.flow.first
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import dev.yazwa.nyampy.R
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.yazwa.nyampy.core.TunnelState
import dev.yazwa.nyampy.core.TunnelStatus
import dev.yazwa.nyampy.ui.MainViewModel
import dev.yazwa.nyampy.ui.HomeUiState
import dev.yazwa.nyampy.ui.ServersUiState
import dev.yazwa.nyampy.ui.StatsUiState
import dev.yazwa.nyampy.ui.UpdateUiState
import dev.yazwa.nyampy.data.UiSettings
import dev.yazwa.nyampy.data.ServersSort
import dev.yazwa.nyampy.ui.components.InputMode
import dev.yazwa.nyampy.ui.components.controllerFocusBoundary
import dev.yazwa.nyampy.ui.components.LocalInputMode
import dev.yazwa.nyampy.ui.components.RefreshRateRequest
import dev.yazwa.nyampy.ui.components.SystemBarsIconsDark
import dev.yazwa.nyampy.ui.theme.LocalDarkTheme
import dev.yazwa.nyampy.ui.wallpapers.LocalBackdropDark
import dev.yazwa.nyampy.ui.wallpapers.LocalBarCanFade
import dev.yazwa.nyampy.ui.wallpapers.LocalBarCoverage
import dev.yazwa.nyampy.ui.wallpapers.LocalBarUnderlay
import dev.yazwa.nyampy.ui.wallpapers.LocalHasWallpaper
import dev.yazwa.nyampy.ui.wallpapers.LocalPageOnStage
import dev.yazwa.nyampy.ui.wallpapers.LocalSurfaceOpacity
import dev.yazwa.nyampy.ui.wallpapers.MAX_WALLPAPER_BLUR
import dev.yazwa.nyampy.ui.wallpapers.WallpaperBackdrop
import dev.yazwa.nyampy.ui.wallpapers.backdropTooDark
import dev.yazwa.nyampy.ui.wallpapers.offlineDesaturation
import dev.yazwa.nyampy.ui.wallpapers.rememberDecodedWallpaper
import dev.yazwa.nyampy.ui.wallpapers.scrimColor
import dev.yazwa.nyampy.ui.wallpapers.wallpaperZoomTarget

private data class ControllerFocusDestination(
    val tab: MainTab,
    val settings: Boolean,
    val category: SettingsCategory,
    val bar: Boolean,
)

private val LocalControllerPageReady = androidx.compose.runtime.compositionLocalOf<(Int, Boolean) -> Unit> { { _, _ -> } }
private val LocalControllerBarVisible = androidx.compose.runtime.compositionLocalOf { false }

/**
 * A page turn's beat: `Curves.easeOut` — Flutter's curve from Bettbox (the open parent of
 * MeowX), whose `kTabScrollDuration` is 300 ms. Pulled in to 240: at the original length the
 * turn read as a leisurely glide rather than a tap's answer, and the curve carries the whole
 * feel anyway.
 */
private const val PageTurnMillis = 240
private val PageTurnEasing = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/**
 * The page switch's own spatial motion: the same tween as [pageSettleSpec].
 *
 * The expressive scheme's default spatial spring overshoots by design — on a pressed
 * control that reads as life, but on a whole page sliding in the overshoot is a visible
 * bounce back that looks like the animation stalling.
 */
private val pageSlideSpec = tween<IntOffset>(
    durationMillis = PageTurnMillis,
    easing = PageTurnEasing,
)

/**
 * The strip's settle and the flying page's travel — the tab-turn of the app MeowX's pages
 * were taken from (Bettbox, `lib/pages/home.dart`: `kTabScrollDuration` with
 * `Curves.easeOut`).
 *
 * Not a spring on purpose: `Animatable` stops a spring at its visibility threshold (0.01
 * of a page — about ten pixels), so the last stretch of the travel used to land as a
 * separate little step after the animation looked finished.
 *
 * Not the emphasized decelerate the rest of the shell wears, either. That curve covers
 * about 98% of the distance by four fifths of its time and then crawls the last couple of
 * percent — on a whole page that is a visible stall a hand's width short of the slot, the
 * page appearing to stick and then nudge itself in. `easeOut` starts at full speed and
 * keeps moving until it lands: at four fifths of the time it is still three quarters of a
 * hundred pixels out and reaches the slot in motion.
 */
private val pageSettleSpec = tween<Float>(
    durationMillis = PageTurnMillis,
    easing = PageTurnEasing,
)

/**
 * The turn 1.0.25 played, kept for the "Old animations" setting: 340 ms on the emphasized
 * decelerate, with the strip carrying across every screen between the two.
 */
private val legacyPageSettleSpec = tween<Float>(
    durationMillis = 340,
    easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
)

/**
 * The wallpaper's look away from Home — the zoom and the blur — moving on the page's own
 * beat: the same curve, the same duration, so the ride and the backdrop arrive together
 * instead of chasing each other.
 *
 * Deliberately not the spatial spring the rest of the shell wears. On a full-screen blur
 * the spring's overshoot runs the radius past the target and pulls it back, and on screen
 * that reads as the picture pulsing under a page that had already stopped moving.
 */
private val wallpaperZoomSpec = tween<Float>(
    durationMillis = PageTurnMillis,
    easing = PageTurnEasing,
)
private val wallpaperBlurSpec = tween<Dp>(
    durationMillis = PageTurnMillis,
    easing = PageTurnEasing,
)

private val LocalControllerFocusExit = androidx.compose.runtime.compositionLocalOf<() -> Boolean> { { false } }

@Composable
internal fun <T> StateFlow<T>.collectOnStageAsState(): androidx.compose.runtime.State<T> {
    return if (LocalPageOnStage.current) collectAsStateWithLifecycle()
    else remember(this) { mutableStateOf(value) }
}

@Composable
fun MainShell(viewModel: MainViewModel) {
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var selectedCategory by rememberSaveable { mutableStateOf(SettingsCategory.INTERFACE) }

    val tunnelStatus by viewModel.tunnelStatus.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val selectedSubscription by viewModel.selectedSubscription.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val update by viewModel.update.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val activity = LocalActivity.current as? ControllerActivity
    val context = LocalContext.current
    val vpnPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.connect()
    }

    // The controller's reign over the shell: while the last input came from a gamepad or
    // a remote, the bar hides off the active screen (BACK summons it, a second BACK goes
    // home), focus stays confined to what's on stage, and the focused element wears its
    // ring. A finger on the glass hands the shell right back to touch.
    val controller = LocalInputMode.current == InputMode.CONTROLLER
    var barSummoned by remember { mutableStateOf(false) }
    LaunchedEffect(controller) {
        // Touch takes the bar back the moment it arrives.
        if (!controller) barSummoned = false
    }
    // The system's own navigation bar owns a strip along the bottom of the screen, and
    // on the couch devices — the Switch, the Quest — that strip is dead land for the
    // app: every touch meant for the floating bar (and the connect button beside it)
    // is eaten by the system's navigation first, the app seeing the press but never
    // the click. While the controller drives the shell, the system bar stands down —
    // the controller needs no on-screen buttons, BACK rides its own key — and the
    // strip hands its land back. A finger on the glass brings the bar up again, as it
    // brings everything else back.
    LaunchedEffect(controller) {
        val window = activity?.window ?: return@LaunchedEffect
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (controller) {
            insets.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            insets.show(WindowInsetsCompat.Type.navigationBars())
        }
    }
    // The bar's own visibility under the controller: Home keeps it (it is Home's look,
    // and DOWN from the connect button reaches it), a BACK-summon shows it over whatever
    // screen is on, and touch keeps it always.
    val atHome = selectedTab == MainTab.HOME && !settingsOpen
    val barVisible = !controller || atHome || barSummoned
    // Every change of the on-stage destination — and of the controller's own reign —
    // re-seats the controller's cursor: the bar keeps it whenever it stays on for the
    // change (Home, the gear's unfold, the fold back from settings, a BACK-summon, a
    // second BACK landing on Home), and a destination's own page takes it at its top
    // when its screen takes over. Never is the cursor left adrift on nothing: a stage
    // with no focus eats the first press on it — the press only plants the cursor,
    // and the same press lands again — which read as every tab needing two presses.
    // The mode's arrival plants the anchor the same way: the very first press a
    // gamepad makes finds the bar already focused. Touch is left alone: focus
    // follows the taps there, as it always has.
    //
    // One requester per the bar's two faces: the faces morph AnimatedContent-style —
    // the leaving copy composes on beside the arriving one, and a single requester
    // would ride both, landing the cursor on a pill that is on its way out (and taking
    // the cursor down with it at the morph's end). The face that is coming in always
    // holds its own, whatever the morph is doing — and on the classic bar, where the
    // requester had never landed at all, every summons used to throw.
    val tabFocusRequester = remember { FocusRequester() }
    val categoryFocusRequester = remember { FocusRequester() }
    val pageEntranceRequester = remember { FocusRequester() }
    val homeConnectRequester = remember { FocusRequester() }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val pageReady = remember { kotlinx.coroutines.flow.MutableStateFlow<Pair<Int, Boolean>?>(null) }
    val barReady = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    val reseating = remember { mutableStateOf(false) }
    val grantedFocus = remember { java.util.concurrent.atomic.AtomicReference<ControllerFocusDestination?>(null) }
    val focusDestination = remember(selectedTab, settingsOpen, selectedCategory, barVisible) {
        ControllerFocusDestination(selectedTab, settingsOpen, selectedCategory, barVisible)
    }
    fun grantFocus(requester: FocusRequester, destination: ControllerFocusDestination = focusDestination) {
        if (!controller || !windowFocused || grantedFocus.get() == destination) return
        reseating.value = true
        try {
            if (requester.requestFocus()) grantedFocus.set(destination)
        } finally { reseating.value = false }
    }
    LaunchedEffect(controller, windowFocused, selectedTab, settingsOpen, selectedCategory, barSummoned) {
        if (!controller) { grantedFocus.set(null); return@LaunchedEffect }
        if (!windowFocused) { grantedFocus.set(null); return@LaunchedEffect }
        if (barVisible) {
            barReady.first { it }
            grantFocus(if (settingsOpen) categoryFocusRequester else tabFocusRequester)
        } else {
            val target = if (settingsOpen) MainTab.entries.size + selectedCategory.ordinal else selectedTab.ordinal
            pageReady.first { it == (target to controller) }
            grantFocus(pageEntranceRequester)
        }
    }
    // The controller's back door: one BACK summons the bar over the screen on stage —
    // the strip's own touch-wise back (a page back, a settings fold back) stands aside —
    // and a second BACK lands on Home. On Home itself the door is shut: the system
    // keeps the back, as it does in touch mode.
    BackHandler(enabled = controller && !atHome) {
        if (barSummoned) {
            selectedTab = MainTab.HOME
            settingsOpen = false
            barSummoned = false
        } else {
            barSummoned = true
            grantFocus(if (settingsOpen) categoryFocusRequester else tabFocusRequester,
                ControllerFocusDestination(selectedTab, settingsOpen, selectedCategory, true))
        }
    }

    // The wide window's split: Home owns the left half of the screen — the bar floats
    // over it — and whatever the bar picked (servers, stats, a settings page) fills the
    // right one; picking Home leaves the right half to the wallpaper alone.
    val wide = isWideScreen()

    // The connect ask rides the VPN permission the same way whichever pane asks for it.
    val connectWithConsent: () -> Unit = {
        activity?.withLocalNetworkPermission {
            val consent = VpnService.prepare(context)
            if (consent != null) vpnPermission.launch(consent) else viewModel.connect()
        }
    }

    // The settings pages' shared scroll state, owned above either layout — the pager
    // strip's two modes and the two-pane split — so flipping between any of them keeps
    // the interface page's position.
    val interfaceScroll = rememberScrollState()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The wallpaper behind the whole app, the wallpaper screen's own recipe: Home wears
        // the gentle dim only, every other screen adds the stronger dim, the blur and the
        // zoom — animated between the two looks as the user moves around.
        val wallpaper = rememberDecodedWallpaper()
        // On a wide window Home's pick empties the right half — the wallpaper behind
        // everything gets Home's own gentle look then, the content look otherwise.
        val homeLook = selectedTab == MainTab.HOME && !settingsOpen
        val motion = MaterialTheme.motionScheme
        // The picture takes a moment to decode, so the app opens on the plain surface; its
        // arrival then plays as the switch back to Home does — a fade under a settle-down
        // from a touch past the cover — rather than a hard pop. Re-armed whenever the
        // picture is gone, so a re-pick replays it.
        var wallpaperArrived by remember { mutableStateOf(false) }
        LaunchedEffect(wallpaper != null) {
            if (wallpaper == null) wallpaperArrived = false else wallpaperArrived = true
        }
        // The animated looks below stay states, read only at layer and draw time inside the
        // backdrop: read here they would recompose the whole shell every animation frame.
        val arrival = animateFloatAsState(
            targetValue = if (wallpaperArrived) 1f else 0f,
            animationSpec = motion.defaultSpatialSpec(),
            label = "wallpaper arrival",
        )
        // The arrival's zoom reach: the same touch past the cover the away-from-Home zoom
        // rides out to.
        val arrivalReach = wallpaperZoomTarget(0f) - 1f
        val zoomed = !homeLook && settings.wallpaperPageZoom
        // The old animations ride the expressive springs again, as 1.0.25 did; the app's own
        // turn keeps the wallpaper on the page's beat. Typed through AnimationSpec: the two
        // branches are different spec kinds (tween vs spring).
        val zoomSpec: androidx.compose.animation.core.AnimationSpec<Float> =
            if (settings.legacyAnimations) motion.defaultSpatialSpec() else wallpaperZoomSpec
        val blurSpec: androidx.compose.animation.core.AnimationSpec<Dp> =
            if (settings.legacyAnimations) motion.defaultSpatialSpec() else wallpaperBlurSpec
        // The user's own pinch-zoom rides under the page zoom: the base look carries it
        // alone, the away-from-Home look multiplies it in.
        val scale = animateFloatAsState(
            targetValue = if (zoomed) {
                wallpaperZoomTarget(settings.wallpaperBlur) * settings.wallpaperUserScale
            } else {
                settings.wallpaperUserScale
            },
            animationSpec = zoomSpec,
            label = "wallpaper zoom",
        )
        val blur = animateDpAsState(
            targetValue = if (homeLook) 0.dp else MAX_WALLPAPER_BLUR * settings.wallpaperBlur,
            animationSpec = blurSpec,
            label = "wallpaper blur",
        )
        val scrim = scrimColor(settings.wallpaperDimTone)
        val scrimAlpha = animateFloatAsState(
            targetValue = if (homeLook) settings.wallpaperDim else settings.wallpaperDimScreens,
            animationSpec = motion.defaultEffectsSpec(),
            label = "wallpaper dim",
        )
        // The picture drains to grayscale while the VPN is down — the picture alone; the
        // theme over it keeps its colors.
        val desaturate = offlineDesaturation()

        // The same rules the wallpaper screen follows, provided once here for every screen
        // below: the menus' surfaces go see-through over the picture, and the bare text
        // recolors when the dimmed picture behind it is too dark.
        val surfaceOpacity = if (wallpaper != null) settings.surfaceOpacity else 1f
        val backdropDark = wallpaper != null && backdropTooDark(
            wallpaper.luminance,
            if (homeLook) settings.wallpaperDim else settings.wallpaperDimScreens,
            scrim,
        )
        // The system bars hang on whatever this shell draws behind them — the theme's own
        // surface without a picture, the dimmed picture over one — so their icons follow the
        // same darkness, not the system's dark mode.
        SystemBarsIconsDark(dark = LocalDarkTheme.current || backdropDark)
        // The screens report into this whether their content sits under the floating bar;
        // the bar reads it and turns opaque over whatever scrolls beneath it. The bar fades
        // with the setting only on Home: everywhere else it stays a step more opaque.
        val barCoverage = remember { mutableStateOf(false) }
        // The stricter report: content really reaching in under the bar, for its tone step.
        val barUnderlay = remember { mutableStateOf(false) }
        // Everything the floating bar floats over — the picture and the screens — is recorded
        // into this layer while the bar's frost is on: the screen shows the layer as is, and
        // the bar re-draws the slice of it behind itself, blurred, as its glass. Off, nothing
        // is recorded and the content draws straight through.
        val frost = settings.navigationBarBlur && !wide
        val behindBar = rememberGraphicsLayer()
        val barHidden = animateFloatAsState(
            targetValue = if (barVisible) 0f else 1f,
            animationSpec = motion.defaultSpatialSpec(),
            label = "bar hide",
        )
        val barFootprintPx = with(LocalDensity.current) {
            (FloatingBottomBarReservedHeight +
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()).roundToPx()
        }
        CompositionLocalProvider(
            dev.yazwa.nyampy.ui.components.LocalControllerHomeFocusAction provides if (wide) ({
                reseating.value = true
                try { homeConnectRequester.requestFocus(); Unit }
                finally { reseating.value = false }
            }) else null,
            LocalHomeMotionActive provides (atHome || wide),
            LocalHomeConnectFocusRequester provides homeConnectRequester,
            LocalHomePageFocusRequester provides pageEntranceRequester.takeIf { wide && !atHome },
            LocalHomeBarFocusRequester provides (if (settingsOpen) categoryFocusRequester else tabFocusRequester).takeIf { barVisible },
            LocalControllerPageReady provides { position, mode ->
                pageReady.value = position to mode
                val target = if (focusDestination.settings) MainTab.entries.size + focusDestination.category.ordinal
                    else focusDestination.tab.ordinal
                if (!focusDestination.bar && position == target && mode == controller) {
                    grantFocus(pageEntranceRequester)
                }
            },
            LocalControllerBarVisible provides barVisible,
            LocalControllerFocusExit provides { reseating.value },
            LocalSurfaceOpacity provides surfaceOpacity,
            LocalHasWallpaper provides (wallpaper != null),
            LocalBackdropDark provides backdropDark,
            LocalBarCoverage provides barCoverage,
            LocalBarUnderlay provides barUnderlay,
            LocalBarCanFade provides homeLook,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (frost) {
                            Modifier.drawWithContent {
                                behindBar.record { this@drawWithContent.drawContent() }
                                drawLayer(behindBar)
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
            wallpaper?.let { decoded ->
                WallpaperBackdrop(
                    wallpaper = decoded,
                    scale = { scale.value * (1f + arrivalReach * (1f - arrival.value)) },
                    blur = { blur.value },
                    scrim = scrim,
                    scrimAlpha = { scrimAlpha.value },
                    desaturate = { desaturate.value },
                    offsetX = { settings.wallpaperOffsetX },
                    offsetY = { settings.wallpaperOffsetY },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = arrival.value },
                )
            }

            if (wide) {
                TwoPaneShell(
                    selectedTab = selectedTab,
                    selectedCategory = selectedCategory,
                    settingsOpen = settingsOpen,
                    // The controller mode's half-dims and focus gates, flowing from the
                    // same facts the bar itself follows (see the bar below).
                    pageEntranceRequester = pageEntranceRequester,
                    interfaceScroll = interfaceScroll,
                    tunnelStatus = tunnelStatus,
                    subscriptions = subscriptions,
                    selectedSubscription = selectedSubscription,
                    servers = servers,
                    homeFlow = viewModel.home,
                    update = update,
                    statsFlow = viewModel.stats,
                    manualProfileCount = viewModel.manualProfileCount,
                    warpProfileCount = viewModel.warpProfileCount,
                    uiSettings = settings,
                    connection = viewModel.connection.collectAsStateWithLifecycle().value,
                    coreVersion = viewModel.coreVersion.collectAsStateWithLifecycle().value,
                    coreRunning = viewModel.coreRunning.collectAsStateWithLifecycle().value,
                    coreLogsFlow = viewModel.coreLogs,
                    onUiSettingsChange = viewModel::updateSettings,
                    onChangeConnection = viewModel::updateConnection,
                    onOpenServers = {
                        selectedTab = MainTab.SERVERS
                        settingsOpen = false
                    },
                    // The home screen's loss warning chip answers a tap with the graphs behind it.
                    onOpenStats = {
                        selectedTab = MainTab.STATS
                        settingsOpen = false
                    },
                    onUpdateChipTap = viewModel::onUpdateChipTap,
                    onHideUpdate = viewModel::hideUpdate,
                    onCheckForUpdate = viewModel::recheckUpdate,
                    onSelectPage = { position ->
                        if (position < MainTab.entries.size) {
                            selectedTab = MainTab.entries[position]
                            settingsOpen = false
                        } else {
                            selectedCategory = SettingsCategory.entries[position - MainTab.entries.size]
                            settingsOpen = true
                        }
                    },
                    onRefreshPing = viewModel::refreshPing,
                    onPingServers = viewModel::pingServers,
                    onCancelPing = viewModel::cancelPing,
                    onPingServer = viewModel::pingServer,
                    onUpdateSubscription = viewModel::updateSelectedSubscription,
                    onSelectSubscription = viewModel::selectSubscription,
                    onAddSubscription = { url, name, done ->
                        activity?.withLocalNetworkPermission {
                            viewModel.addSubscription(url, name, done)
                        }
                    },
                    // The generator registers its own network calls, so the local
                    // network permission is asked the same way a manual add is.
                    onGenerateWarp = { done ->
                        activity?.withLocalNetworkPermission {
                            viewModel.generateWarp(onDone = done)
                        }
                    },
                    onDeleteSubscription = viewModel::deleteSubscription,
                    onDeleteManualProfile = viewModel::deleteManualProfile,
                    onTogglePinned = viewModel::toggleProfilePinned,
                    onToggleSubscriptionPinned = viewModel::toggleSubscriptionPinned,
                    onToggleConcealed = viewModel::toggleProfileConcealed,
                    onToggleAutoUpdate = viewModel::setSubscriptionAutoUpdate,
                    onSelect = viewModel::selectProfile,
                    onSortServers = viewModel::setServersSort,
                    onConnect = connectWithConsent,
                    onDisconnect = viewModel::disconnect,
                )
            } else {
                MainPagerStrip(
                    selectedTab = selectedTab,
                    selectedCategory = selectedCategory,
                    settingsOpen = settingsOpen,
                    interfaceScroll = interfaceScroll,
                    pageEntranceRequester = pageEntranceRequester,
                    subscriptions = subscriptions,
                    selectedSubscription = selectedSubscription,
                    tunnelStatus = tunnelStatus,
                    servers = servers,
                    homeFlow = viewModel.home,
                    update = update,
                    // The flow itself, not its value: it ticks once a second, and the STATS page
                    // collects it in its own branch rather than recomposing the whole shell.
                    statsFlow = viewModel.stats,
                    // The standalone group's row count, the same way: only the SERVERS page
                    // ever reads it.
                    manualProfileCount = viewModel.manualProfileCount,
                    warpProfileCount = viewModel.warpProfileCount,
                    uiSettings = settings,
                    connection = viewModel.connection.collectAsStateWithLifecycle().value,
                    coreVersion = viewModel.coreVersion.collectAsStateWithLifecycle().value,
                    coreRunning = viewModel.coreRunning.collectAsStateWithLifecycle().value,
                    coreLogsFlow = viewModel.coreLogs,
                    onUiSettingsChange = viewModel::updateSettings,
                    onChangeConnection = viewModel::updateConnection,
                    onOpenServers = {
                        selectedTab = MainTab.SERVERS
                        settingsOpen = false
                    },
                    // The home screen's loss warning chip answers a tap with the graphs behind it.
                    onOpenStats = {
                        selectedTab = MainTab.STATS
                        settingsOpen = false
                    },
                    onUpdateChipTap = viewModel::onUpdateChipTap,
                    onHideUpdate = viewModel::hideUpdate,
                    onCheckForUpdate = viewModel::recheckUpdate,
                    // The swipe's landing: whatever page the finger carried the strip to, the
                    // shell's own selection follows — the two groups' door stays the bar's.
                    onSelectPage = { position ->
                        if (position < MainTab.entries.size) {
                            selectedTab = MainTab.entries[position]
                            settingsOpen = false
                        } else {
                            selectedCategory = SettingsCategory.entries[position - MainTab.entries.size]
                            settingsOpen = true
                        }
                    },
                    onRefreshPing = viewModel::refreshPing,
                    onPingServers = viewModel::pingServers,
                    onCancelPing = viewModel::cancelPing,
                    onPingServer = viewModel::pingServer,
                    onUpdateSubscription = viewModel::updateSelectedSubscription,
                    onSelectSubscription = viewModel::selectSubscription,
                    onAddSubscription = { url, name, done ->
                        activity?.withLocalNetworkPermission {
                            viewModel.addSubscription(url, name, done)
                        }
                    },
                    // The generator registers its own network calls, so the local
                    // network permission is asked the same way a manual add is.
                    onGenerateWarp = { done ->
                        activity?.withLocalNetworkPermission {
                            viewModel.generateWarp(onDone = done)
                        }
                    },
                    onDeleteSubscription = viewModel::deleteSubscription,
                    onDeleteManualProfile = viewModel::deleteManualProfile,
                    onTogglePinned = viewModel::toggleProfilePinned,
                    onToggleSubscriptionPinned = viewModel::toggleSubscriptionPinned,
                    onToggleConcealed = viewModel::toggleProfileConcealed,
                    onToggleAutoUpdate = viewModel::setSubscriptionAutoUpdate,
                    onSelect = viewModel::selectProfile,
                    onSortServers = viewModel::setServersSort,
                    onConnect = connectWithConsent,
                    onDisconnect = viewModel::disconnect,
                )
            }
            }

            if (wallpaper == null) {
                // The plain shell: content scrolls under the bars and fades out behind
                // these gradients. They stay out of the frost's recording — under the
                // glass the rows show through instead of the fade.
                val surface = MaterialTheme.colorScheme.surface
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(topScrimHeight())
                        .drawBehind {
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(surface.copy(alpha = 0.97f), surface.copy(alpha = 0f)),
                                ),
                            )
                        },
                )

                // Content scrolls under the floating bar and fades out behind it.
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(bottomScrimHeight())
                        .drawBehind {
                            drawRect(
                                Brush.verticalGradient(
                                    listOf(surface.copy(alpha = 0f), surface.copy(alpha = 0.97f)),
                                ),
                            )
                        },
                )
            }

            // The bar centers over Home — over the whole window on a narrow one, over
            // Home's own half in the split, never hugging the pane's left edge. Under
            // the controller it also leaves the stage while a screen works — the dims
            // and the flight were settled right above the layouts.
            val bar: @Composable BoxScope.() -> Unit = {
                // In the split the bar floats over Home's half whatever the right pane
                // shows: its paint keeps Home's own look — the thin gradient, never the
                // slab or the glass — and the items wear Home's colors with it.
                CompositionLocalProvider(LocalBarCanFade provides (homeLook || wide)) {
                FloatingBottomBar(
                    selectedTab = selectedTab,
                    onTabSelected = {
                        selectedTab = it
                        settingsOpen = false
                        // A destination picked from the bar hands the stage to its screen:
                        // the bar goes, the focus with it. Home keeps the bar — it is
                        // Home's own look.
                        if (controller) barSummoned = false
                    },
                    settingsOpen = settingsOpen,
                    // The gear always lands on the About page, not wherever the user left off.
                    onSettingsOpenChange = { open ->
                        settingsOpen = open
                        if (open) selectedCategory = SettingsCategory.ABOUT
                        // The gear and the back morph are the bar switching its own two
                        // faces — the bar stays for them whatever else it would do.
                        if (controller && open) barSummoned = true
                    },
                    selectedCategory = selectedCategory,
                    onCategorySelected = {
                        selectedCategory = it
                        if (controller) barSummoned = false
                    },
                    // Where BACK's summon lands: one requester per the bar's faces, so the
                    // cursor takes the pill that is coming in, never the fading copy.
                    tabFocusRequester = tabFocusRequester,
                    categoryFocusRequester = categoryFocusRequester,
                    // What the bar floats over, for its frost: the pills re-draw the slice of
                    // it that sits behind them.
                    backdrop = if (frost) behindBar else null,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // The bar's two walls, both inherited by everything it holds.
                        // The entry wall: a hidden bar is out of the walk entirely —
                        // canFocus drops whatever stands on it, and the wall stops any
                        // focus search from granting a landing on it in the first place
                        // (the candidate checks honor canFocus only so far — the walls
                        // are the boundary's own law, checked at the grant itself).
                        // The exit wall: while a screen works, the summoned bar is an
                        // island — a focus search crossing its edge from the inside
                        // stops dead in every direction, leaving being the picks' and
                        // BACK's job, not the dpad's drift sideways into whatever
                        // stands over. But the wall hears no direction, and a leaving
                        // means a leaving: the reseat's own pill → anchor crossing is
                        // an exit too, so the shell holds its door open for the moves
                        // it makes itself (the reseat pass above). On Home both walls
                        // stand down anyway: the bar keeps its two-way bond with the
                        // screen above it (DOWN from the connect button lands here,
                        // UP from here climbs back).
                        .onGloballyPositioned {
                            barReady.value = true
                            if (barVisible) grantFocus(if (settingsOpen) categoryFocusRequester else tabFocusRequester)
                        }
                        .onPreviewKeyEvent { event ->
                            if (controller && (atHome || wide) && event.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                                if (event.nativeKeyEvent.action == android.view.KeyEvent.ACTION_DOWN) {
                                    reseating.value = true
                                    try { homeConnectRequester.requestFocus() }
                                    finally { reseating.value = false }
                                }
                                true
                            } else false
                        }
                        .controllerFocusBoundary(
                            enabled = barVisible,
                            trap = controller && !atHome,
                            allowExit = { reseating.value },
                        )
                        .then(
                            if (wide) {
                                Modifier
                            } else {
                                // Narrow: the whole footprint slides below the window's edge.
                                Modifier.offset {
                                    IntOffset(0, (barFootprintPx * barHidden.value).roundToInt())
                                }
                            },
                        ),
                )
                }
            }
            if (wide) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        // The same available width the panes split: the bar centers over
                        // Home's own half of it — cutouts and all — not the raw window,
                        // so it stays true to the content it floats over.
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        .fillMaxWidth(0.5f),
                ) {
                    bar()
                }
            } else {
                bar()
            }
        }
    }
}

/** Height of the gradient that fades content out under the status bar. */
@Composable
private fun topScrimHeight() =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 8.dp

/** Height of the gradient that fades content out below the floating bar. */
@Composable
private fun bottomScrimHeight() =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
        FloatingBottomBarReservedHeight + 8.dp

/**
 * The screen at a destination position: main tabs at 0..2, settings categories after
 * them — shared by the pager strip's pages and the two-pane split's right pane, so the
 * two layouts compose the very same screens.
 */
@Composable
private fun ShellDestinationPage(
    position: Int,
    settingsOffset: Int,
    /** Whether Home's page is the one on screen; coming into view re-measures the ping. */
    homeVisible: Boolean,
    interfaceScroll: ScrollState,
    tunnelStatus: TunnelStatus,
    subscriptions: List<dev.yazwa.nyampy.db.SubscriptionEntity>,
    selectedSubscription: dev.yazwa.nyampy.db.SubscriptionEntity?,
    servers: ServersUiState,
    homeFlow: StateFlow<HomeUiState>,
    update: UpdateUiState,
    statsFlow: StateFlow<StatsUiState>,
    manualProfileCount: StateFlow<Int>,
    warpProfileCount: StateFlow<Int>,
    uiSettings: UiSettings,
    connection: dev.yazwa.nyampy.data.ConnectionSettings,
    coreVersion: String?,
    coreRunning: Boolean,
    coreLogsFlow: StateFlow<String?>,
    onUiSettingsChange: ((UiSettings) -> UiSettings) -> Unit,
    onChangeConnection: ((dev.yazwa.nyampy.data.ConnectionSettings) -> dev.yazwa.nyampy.data.ConnectionSettings) -> Unit,
    onOpenServers: () -> Unit,
    onOpenStats: () -> Unit,
    onUpdateChipTap: () -> Unit,
    onHideUpdate: () -> Unit,
    onCheckForUpdate: () -> Unit,
    onRefreshPing: (showPending: Boolean) -> Unit,
    onPingServers: () -> Unit,
    onCancelPing: () -> Unit,
    onPingServer: (String) -> Unit,
    onUpdateSubscription: () -> Unit,
    onSelectSubscription: (String) -> Unit,
    onAddSubscription: (url: String, name: String?, onDone: (String?) -> Unit) -> Unit,
    onGenerateWarp: (onDone: (String?) -> Unit) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onDeleteManualProfile: (String) -> Unit,
    onTogglePinned: (String, Boolean) -> Unit,
    onToggleSubscriptionPinned: (String, Boolean) -> Unit,
    onToggleConcealed: (String, Boolean) -> Unit,
    onToggleAutoUpdate: (String, Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onSortServers: (ServersSort) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    if (position < settingsOffset) {
        when (val tab = MainTab.entries[position]) {
            MainTab.HOME -> HomeScreen(
                status = tunnelStatus,
                home = homeFlow.collectOnStageAsState().value,
                update = update,
                visible = homeVisible,
                onRefreshPing = onRefreshPing,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onOpenServers = onOpenServers,
                onOpenStats = onOpenStats,
                onUpdateChipTap = onUpdateChipTap,
                onHideUpdate = onHideUpdate,
            )
            MainTab.SERVERS -> {
                // The week rides the stats flow but only its own list is wanted
                // here: the flow itself ticks once a second, while the week
                // changes only on a flush — so only the page recomposes then.
                val onStage = LocalPageOnStage.current
                val initialWeek = remember(statsFlow, onStage) { statsFlow.value.week }
                val weekFlow = remember(statsFlow, onStage) {
                    if (onStage) statsFlow.map { it.week }.distinctUntilChanged()
                    else kotlinx.coroutines.flow.flowOf(initialWeek)
                }
                val week by weekFlow
                    // Seeded with the flow's own current value: an empty-list placeholder
                    // would recompose the whole page a frame later, when the real week
                    // arrives — the page would compose twice on every open.
                    .collectAsStateWithLifecycle(initialValue = initialWeek)
                val manualCount by manualProfileCount.collectOnStageAsState()
                val warpCount by warpProfileCount.collectOnStageAsState()
                ServersScreen(
                    subscriptions = subscriptions,
                    selectedSubscription = selectedSubscription,
                    state = servers,
                    week = week,
                    manualCount = manualCount,
                    warpCount = warpCount,
                    flagStyle = uiSettings.flagStyle,
                    tunnelUp = tunnelStatus.state == TunnelState.UP,
                    onUpdate = onUpdateSubscription,
                    onPing = onPingServers,
                    onCancelPing = onCancelPing,
                    onPingServer = onPingServer,
                    onSelectSubscription = onSelectSubscription,
                    onAddSubscription = onAddSubscription,
                    onGenerateWarp = onGenerateWarp,
                    onDeleteSubscription = onDeleteSubscription,
                    onDeleteManualProfile = onDeleteManualProfile,
                    onTogglePinned = onTogglePinned,
                    onToggleSubscriptionPinned = onToggleSubscriptionPinned,
                    onToggleConcealed = onToggleConcealed,
                    onSelect = onSelect,
                    onSortServers = onSortServers,
                )
            }
            MainTab.STATS -> {
                // Collected in the branch, not the shell's top: the flow ticks once
                // a second and only ever recomposes this page.
                val stats by statsFlow.collectOnStageAsState()
                StatsScreen(
                    state = stats,
                    tunnelUp = tunnelStatus.state == TunnelState.UP,
                    coreLogsFlow = coreLogsFlow,
                )
            }
        }
    } else {
        when (val category = SettingsCategory.entries[position - settingsOffset]) {
            SettingsCategory.INTERFACE -> InterfaceScreen(
                settings = uiSettings,
                onChange = onUiSettingsChange,
                scrollState = interfaceScroll,
            )
            SettingsCategory.CONNECTION -> ConnectionScreen(
                connection = connection,
                subscriptions = subscriptions,
                flagStyle = uiSettings.flagStyle,
                settings = uiSettings,
                onChangeConnection = onChangeConnection,
                onChangeSettings = onUiSettingsChange,
                onToggleAutoUpdate = onToggleAutoUpdate,
            )
            SettingsCategory.ABOUT -> AboutScreen(
                coreVersion = coreVersion,
                coreRunning = coreRunning,
                update = update,
                onUpdateChipTap = onUpdateChipTap,
                onCheckForUpdate = onCheckForUpdate,
            )
        }
    }
}

/**
 * The wide window's layout: Home owns the left half of the screen — the bar floats over
 * it — and the right half runs the very pager strip the narrow window does: swipes,
 * flings and the predictive back included, over the same destinations, with Home's own
 * slot in the strip emptied out (the screen it names lives in the left pane). Picking
 * Home parks the right half on the wallpaper alone. The wallpaper and the shell's paint
 * stay whole-window behind both; only the pages split.
 */
@Composable
private fun TwoPaneShell(
    selectedTab: MainTab,
    selectedCategory: SettingsCategory,
    settingsOpen: Boolean,
    /** The on-stage page's own landing anchor (see MainShell's cursor re-seat). */
    pageEntranceRequester: FocusRequester,
    interfaceScroll: ScrollState,
    tunnelStatus: TunnelStatus,
    subscriptions: List<dev.yazwa.nyampy.db.SubscriptionEntity>,
    selectedSubscription: dev.yazwa.nyampy.db.SubscriptionEntity?,
    servers: ServersUiState,
    homeFlow: StateFlow<HomeUiState>,
    update: UpdateUiState,
    statsFlow: StateFlow<StatsUiState>,
    manualProfileCount: StateFlow<Int>,
    warpProfileCount: StateFlow<Int>,
    uiSettings: UiSettings,
    connection: dev.yazwa.nyampy.data.ConnectionSettings,
    coreVersion: String?,
    coreRunning: Boolean,
    coreLogsFlow: StateFlow<String?>,
    onUiSettingsChange: ((UiSettings) -> UiSettings) -> Unit,
    onChangeConnection: ((dev.yazwa.nyampy.data.ConnectionSettings) -> dev.yazwa.nyampy.data.ConnectionSettings) -> Unit,
    onOpenServers: () -> Unit,
    onOpenStats: () -> Unit,
    onUpdateChipTap: () -> Unit,
    onHideUpdate: () -> Unit,
    onCheckForUpdate: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onRefreshPing: (showPending: Boolean) -> Unit,
    onPingServers: () -> Unit,
    onCancelPing: () -> Unit,
    onPingServer: (String) -> Unit,
    onUpdateSubscription: () -> Unit,
    onSelectSubscription: (String) -> Unit,
    onAddSubscription: (url: String, name: String?, onDone: (String?) -> Unit) -> Unit,
    onGenerateWarp: (onDone: (String?) -> Unit) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onDeleteManualProfile: (String) -> Unit,
    onTogglePinned: (String, Boolean) -> Unit,
    onToggleSubscriptionPinned: (String, Boolean) -> Unit,
    onToggleConcealed: (String, Boolean) -> Unit,
    onToggleAutoUpdate: (String, Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onSortServers: (ServersSort) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxSize()
            // The panes split the width the cutouts leave available — never the raw
            // window — and the cutout insets consumed here read empty inside: the screens
            // pad themselves from the cutout too (see screenPadding), and a pane sitting
            // mid-window must not pad its inner edge for a cutout it never touches.
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
    ) {
        // Left: Home, always — exactly half the window.
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .controllerFocusBoundary(enabled = true),
        ) {
            // The bar floats over this pane, so its content keeps the full reservation.
            CompositionLocalProvider(LocalBarReservedHeight provides FloatingBottomBarReservedHeight) {
                HomeScreen(
                    status = tunnelStatus,
                    home = homeFlow.collectAsStateWithLifecycle().value,
                    update = update,
                    visible = true,
                    onRefreshPing = onRefreshPing,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                    onOpenServers = onOpenServers,
                    onOpenStats = onOpenStats,
                    onUpdateChipTap = onUpdateChipTap,
                    onHideUpdate = onHideUpdate,
                )
            }
        }
        // Right: the pager strip itself. No bar ever passes over this half — its pages
        // keep nothing reserved below, and their coverage reports fall into fresh states
        // here, so the bar over Home keeps reading Home's own story alone.
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer(),
        ) {
            CompositionLocalProvider(
                LocalBarReservedHeight provides 0.dp,
                LocalBarCoverage provides remember { mutableStateOf(false) },
                LocalBarUnderlay provides remember { mutableStateOf(false) },
            ) {
                MainPagerStrip(
                    selectedTab = selectedTab,
                    selectedCategory = selectedCategory,
                    settingsOpen = settingsOpen,
                    interfaceScroll = interfaceScroll,
                    pageEntranceRequester = pageEntranceRequester,
                    subscriptions = subscriptions,
                    selectedSubscription = selectedSubscription,
                    tunnelStatus = tunnelStatus,
                    servers = servers,
                    homeFlow = homeFlow,
                    update = update,
                    statsFlow = statsFlow,
                    manualProfileCount = manualProfileCount,
                    warpProfileCount = warpProfileCount,
                    uiSettings = uiSettings,
                    connection = connection,
                    coreVersion = coreVersion,
                    coreRunning = coreRunning,
                    coreLogsFlow = coreLogsFlow,
                    onUiSettingsChange = onUiSettingsChange,
                    onChangeConnection = onChangeConnection,
                    onOpenServers = onOpenServers,
                    onOpenStats = onOpenStats,
                    onUpdateChipTap = onUpdateChipTap,
                    onHideUpdate = onHideUpdate,
                    onCheckForUpdate = onCheckForUpdate,
                    onSelectPage = onSelectPage,
                    onRefreshPing = onRefreshPing,
                    onPingServers = onPingServers,
                    onCancelPing = onCancelPing,
                    onPingServer = onPingServer,
                    onUpdateSubscription = onUpdateSubscription,
                    onSelectSubscription = onSelectSubscription,
                    onAddSubscription = onAddSubscription,
                    onGenerateWarp = onGenerateWarp,
                    onDeleteSubscription = onDeleteSubscription,
                    onDeleteManualProfile = onDeleteManualProfile,
                    onTogglePinned = onTogglePinned,
                    onToggleSubscriptionPinned = onToggleSubscriptionPinned,
                    onToggleConcealed = onToggleConcealed,
                    onToggleAutoUpdate = onToggleAutoUpdate,
                    onSelect = onSelect,
                    onSortServers = onSortServers,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                    blankHome = true,
                )
            }
        }
    }
}

/**
 * Identity of a navigation target: a new object per navigation. AnimatedContent keys its
 * content slots by the target's identity, so a screen re-entered while its previous copy is
 * still animating out (fast A → B → A) is composed as fresh content and replays the full
 * slide-up + fade — instead of retargeting the old copy's transition, which only crossfades
 * it back in place and reads as the animation being skipped.
 */
private class PageTarget(val position: Int)

/**
 * How far the heavy page must travel before the release counts as a page turn — a
 * quarter of the way; less than that and it springs back home.
 */
private const val DirectSwipeCommitFraction = 0.25f

/**
 * Two paging modes over one destination set: main tabs at strip positions 0..3, settings
 * categories continuing to the right, matching their order in the bottom bar. The default
 * swaps pages directly with a slide-up fade, composing only the old and the new screen;
 * expressive transitions opt back into scrolling the whole strip.
 */
@Composable
private fun MainPagerStrip(
    selectedTab: MainTab,
    selectedCategory: SettingsCategory,
    settingsOpen: Boolean,
    /** The interface settings page's scroll, owned above the modes so flips keep it. */
    interfaceScroll: ScrollState,
    /**
     * The two-pane split: Home's slot stands empty — the screen it names owns the left
     * pane there, and picking it parks this strip's half on the wallpaper alone.
     */
    blankHome: Boolean = false,
    /**
     * The landing anchor the strip plants on the page holding the stage: the shell
     * re-seats the controller's cursor straight onto it between destinations.
     */
    pageEntranceRequester: FocusRequester,
    subscriptions: List<dev.yazwa.nyampy.db.SubscriptionEntity>,
    selectedSubscription: dev.yazwa.nyampy.db.SubscriptionEntity?,
    tunnelStatus: TunnelStatus,
    servers: ServersUiState,
    homeFlow: StateFlow<HomeUiState>,
    update: UpdateUiState,
    statsFlow: StateFlow<StatsUiState>,
    manualProfileCount: StateFlow<Int>,
    warpProfileCount: StateFlow<Int>,
    uiSettings: UiSettings,
    connection: dev.yazwa.nyampy.data.ConnectionSettings,
    coreVersion: String?,
    coreRunning: Boolean,
    coreLogsFlow: StateFlow<String?>,
    onUiSettingsChange: ((UiSettings) -> UiSettings) -> Unit,
    onChangeConnection: ((dev.yazwa.nyampy.data.ConnectionSettings) -> dev.yazwa.nyampy.data.ConnectionSettings) -> Unit,
    onOpenServers: () -> Unit,
    onOpenStats: () -> Unit,
    onUpdateChipTap: () -> Unit,
    onHideUpdate: () -> Unit,
    onCheckForUpdate: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onRefreshPing: (showPending: Boolean) -> Unit,
    onPingServers: () -> Unit,
    onCancelPing: () -> Unit,
    onPingServer: (String) -> Unit,
    onUpdateSubscription: () -> Unit,
    onSelectSubscription: (String) -> Unit,
    onAddSubscription: (url: String, name: String?, onDone: (String?) -> Unit) -> Unit,
    onGenerateWarp: (onDone: (String?) -> Unit) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onDeleteManualProfile: (String) -> Unit,
    onTogglePinned: (String, Boolean) -> Unit,
    onToggleSubscriptionPinned: (String, Boolean) -> Unit,
    onToggleConcealed: (String, Boolean) -> Unit,
    onToggleAutoUpdate: (String, Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onSortServers: (ServersSort) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val controller = LocalInputMode.current == InputMode.CONTROLLER
    val directTransitions = controller
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pageWidth = constraints.maxWidth.toFloat()
        val settingsOffset = MainTab.entries.size
        val targetPosition = if (settingsOpen) {
            settingsOffset + selectedCategory.ordinal
        } else {
            selectedTab.ordinal
        }
        // Owned above either pager mode (see MainShell), so flipping the transition
        // setting doesn't reset the settings page's scroll position.
        val motion = MaterialTheme.motionScheme
        val scope = rememberCoroutineScope()

        // The swipe's corridor: the two groups never mix. The strip travels the main tabs
        // while the settings are closed and the settings categories while they're open —
        // past STATS the finger finds no next page, and Home is the far wall on the other
        // side. The only doors between the groups stay the bar's own pills.
        val firstPage = if (settingsOpen) settingsOffset else 0
        val lastPage = if (settingsOpen) {
            settingsOffset + SettingsCategory.entries.lastIndex
        } else {
            settingsOffset - 1
        }

        // The turn: one sheet at a time. [turnFrom] is the page at rest in the pane,
        // [turnTo] the page arriving behind it, [turnDir] the way it travels (0 at rest) and
        // [turn] how far it has come, 0..1. A jump past the neighbor — Home to the settings,
        // four pages away — puts the destination straight into the neighbor's slot, so it
        // still slides exactly one sheet and nothing in between flickers past. That is the
        // tab turn of MeowX/Bettbox (a PageView whose neighbor is swapped for the target).
        var turnFrom by remember { mutableIntStateOf(targetPosition) }
        var turnTo by remember { mutableIntStateOf(targetPosition) }
        var turnDir by remember { mutableIntStateOf(0) }
        // A plain state, not an Animatable: the finger hands the sheet back to the animation
        // at the exact travel it let go of, and a suspend snap would leave one frame in
        // between with the sheet back at zero.
        var turn by remember { mutableFloatStateOf(0f) }
        var turnJob by remember { mutableStateOf<Job?>(null) }
        // The finger's own share of the turn while it drags — NaN when it doesn't, and the
        // pair follows the finger instead of the animation until the release hands it back.
        var dragFraction by remember { mutableFloatStateOf(Float.NaN) }
        // The finger's travel so far, in pages, signed, clamped to one: a swipe carries a
        // sheet, not the strip.
        var dragTravel by remember { mutableFloatStateOf(0f) }
        // The slot of the page a direct-mode swipe is carrying out, MIN when none: the
        // dragged page alone translates by the drag — every other page stands still.
        var draggedSlot by remember { mutableIntStateOf(Int.MIN_VALUE) }
        // The direct mode's own travel, in strip positions; it never rides the sheet pair.
        var dragPosition by remember { mutableFloatStateOf(Float.NaN) }
        // The running drag-following animation, if any: the fly-out after a committed
        // release or the spring home after a failed one. A fresh drag cancels it — the
        // finger takes the page over from wherever the animation has got it.
        var dragAnimJob by remember { mutableStateOf<Job?>(null) }

        /** The page standing in the pane right now, mid-turn or at rest. */
        fun restingPage(): Int =
            if (turnDir == 0) turnFrom
            else if ((if (dragFraction.isNaN()) turn else dragFraction) < 0.5f) turnFrom
            else turnTo

        // The destination as a state the turn's flow can watch: [targetPosition] is a plain
        // value computed here, and a flow over a captured value never ticks twice.
        val destinationNow = rememberUpdatedState(targetPosition)

        // Which turn the app plays: its own single sheet, or — with the "Old animations"
        // setting — 1.0.25's strip carrying across every screen on the old decelerate.
        val legacyTurn = uiSettings.legacyAnimations
        val turnSpec = if (legacyTurn) legacyPageSettleSpec else pageSettleSpec

        LaunchedEffect(directTransitions) {
            if (directTransitions) {
                // The direct mode swaps screens; there is no strip to keep in step.
                turnJob?.cancel()
                turnDir = 0
                turnFrom = targetPosition
                turnTo = targetPosition
                turn = 0f
                return@LaunchedEffect
            }
            // One sheet at a time, in order. A tap that lands while a sheet is riding takes
            // its place in line instead of swapping its page into the sheet already on the
            // way in — the swap made the destination appear where the other page had got to,
            // a jump with no turn of its own. The one exception is a tap back to the page the
            // turn left from: there the pair changes places and the travel carries on from
            // the very point it stood at, so the sheet heads back without a seam.
            //
            // The flow reads a state, not the local [targetPosition]: the local is a plain
            // value captured at composition, and a snapshotFlow over it would emit once and
            // never see another tap — the pages would stand still for good.
            snapshotFlow { destinationNow.value }.conflate().collect { target ->
                if (target == turnTo && turnDir != 0) return@collect
                if (target == turnFrom && turnDir == 0) return@collect
                if (turnDir != 0 && target == turnFrom) {
                    turnJob?.cancel()
                    val travelled = if (dragFraction.isNaN()) turn else dragFraction
                    dragFraction = Float.NaN
                    val leaving = turnTo
                    turnFrom = leaving
                    turnTo = target
                    turnDir = -turnDir
                    turn = 1f - travelled
                } else {
                    // The sheet in flight lands first, then the destination gets a turn of
                    // its own — from the pane's edge, the way every turn starts.
                    turnJob?.join()
                    if (target == turnFrom) return@collect
                    turnTo = target
                    turnDir = if (target > turnFrom) 1 else -1
                    turn = 0f
                }
                turnJob?.cancel()
                turnJob = launch {
                    animate(initialValue = turn, targetValue = 1f, animationSpec = turnSpec) { value, _ ->
                        turn = value
                    }
                    turnFrom = turnTo
                    turnDir = 0
                    turn = 0f
                }
            }
        }

        // The screen at a strip position: main tabs at 0..2, settings categories after them.
        // The on-stage flag rides a state rather than a plain capture: the direct mode's
        // outgoing page runs a stale content lambda through its fade, and a stale capture
        // would let it keep writing its report over the landing page's own.
        val targetPositionNow = rememberUpdatedState(targetPosition)
        @Composable
        fun destinationPage(position: Int, modeActive: Boolean) {
            // Only the page on stage reports the bar's coverage (see ReportBarCoverage):
            // the strip keeps the neighbors composed — the stats page ticks once a second,
            // the settings pages idle beside — and without the gate whichever recomposed
            // last would win the shared report, leaving the bar wearing the wrong page's
            // story across every switch.
            val onStage = modeActive && position == targetPositionNow.value
            val onPageReady = LocalControllerPageReady.current
            val homeFocus = dev.yazwa.nyampy.ui.components.LocalControllerHomeFocusAction.current
            CompositionLocalProvider(LocalPageOnStage provides onStage) {
                // And only the page on stage takes focus, either: the neighbors stay
                // composed for the strip's rides, translated just off the pane, and a
                // dpad's search would happily wander into them — into a screen that is
                // not on. canFocus drops whatever lingers there and cancels what the
                // candidate checks believe; the entry wall stops the grant itself at
                // the group's edge — a move off the stage simply fails, wherever it
                // was headed. The gate holds for touch as well: nothing hidden should
                // ever answer a focus traversal, whatever asks for it.
                Box(
                Modifier
                    .fillMaxSize()
                    .then(if (onStage) Modifier.focusRequester(pageEntranceRequester)
                            .onGloballyPositioned { onPageReady(position, directTransitions) } else Modifier)
                        .controllerFocusBoundary(
                            enabled = onStage && (LocalInputMode.current != InputMode.CONTROLLER ||
                                blankHome || !LocalControllerBarVisible.current || position == MainTab.HOME.ordinal && !settingsOpen),
                            trap = LocalInputMode.current == InputMode.CONTROLLER && position != MainTab.HOME.ordinal,
                            allowExit = LocalControllerFocusExit.current,
                            leftExit = if (blankHome) homeFocus else null,
                        ),
                ) {
                    if (blankHome && position == MainTab.HOME.ordinal) {
                        // The two-pane split's empty Home slot: the screen lives in the left
                        // pane, so this page leaves the wallpaper to speak for the half.
                    } else {
                        ShellDestinationPage(
                    position = position,
                    settingsOffset = settingsOffset,
                    homeVisible = selectedTab == MainTab.HOME && !settingsOpen,
                    interfaceScroll = interfaceScroll,
                    tunnelStatus = tunnelStatus,
                    subscriptions = subscriptions,
                    selectedSubscription = selectedSubscription,
                    servers = servers,
                    homeFlow = homeFlow,
                    update = update,
                    statsFlow = statsFlow,
                    manualProfileCount = manualProfileCount,
                    warpProfileCount = warpProfileCount,
                    uiSettings = uiSettings,
                    connection = connection,
                    coreVersion = coreVersion,
                    coreRunning = coreRunning,
                    coreLogsFlow = coreLogsFlow,
                    onUiSettingsChange = onUiSettingsChange,
                    onChangeConnection = onChangeConnection,
                    onOpenServers = onOpenServers,
                    onOpenStats = onOpenStats,
                    onUpdateChipTap = onUpdateChipTap,
                    onHideUpdate = onHideUpdate,
                    onCheckForUpdate = onCheckForUpdate,
                    onRefreshPing = onRefreshPing,
                    onPingServers = onPingServers,
                    onCancelPing = onCancelPing,
                    onPingServer = onPingServer,
                    onUpdateSubscription = onUpdateSubscription,
                    onSelectSubscription = onSelectSubscription,
                    onAddSubscription = onAddSubscription,
                    onGenerateWarp = onGenerateWarp,
                    onDeleteSubscription = onDeleteSubscription,
                    onDeleteManualProfile = onDeleteManualProfile,
                    onTogglePinned = onTogglePinned,
                    onToggleSubscriptionPinned = onToggleSubscriptionPinned,
                    onToggleConcealed = onToggleConcealed,
                    onToggleAutoUpdate = onToggleAutoUpdate,
                    onSelect = onSelect,
                    onSortServers = onSortServers,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                )
                    }
                }
            }
        }

        // The swipe over the pages: a horizontal draggable riding the whole strip.
        // Children that drag horizontally themselves — the accent row, the flags, the
        // sliders — claim the gesture first and this one stands down: the page turns only
        // where nothing closer wants the drag. The standard pager rule throughout: the
        // finger left drags the page left, the next one in from the right.
        // The mode and the corridor reach the delta handler through updated states, so a
        // flip of either hands the drag fresh bounds with no stale capture.
        val expressiveNow = rememberUpdatedState(!directTransitions)
        val firstPageNow = rememberUpdatedState(firstPage)
        val lastPageNow = rememberUpdatedState(lastPage)

        // The back's own landing: settings fold back to the tab that owned the stage
        // before them, a tab to Home — and Home with the settings closed has nothing
        // left to hand back to, so the system keeps that last back for its own exit
        // ride. This is the whole back stack the shell used to keep two handlers for,
        // now one door with a gesture of its own.
        // The controller steps aside from this door: its BACK summons the bar instead
        // (see MainShell), so this page-walking back stays a touch — and a predictive
        // gesture — affair.
        val backTarget = when {
            LocalInputMode.current == InputMode.CONTROLLER -> null
            settingsOpen -> selectedTab.ordinal
            selectedTab != MainTab.HOME -> 0
            else -> null
        }
        // The predictive back rides the same rails the swipe does: the gesture leads
        // the strip toward the landing the way the finger does — settings to their
        // tab, a tab to Home, always leftward, the same coordinate the swipe travels.
        // Carried all the way, the landing takes over with the same hand-back the
        // swipe's release plays; abandoned, the strip walks itself home the way a
        // failed swipe does.
        PredictiveBackHandler(enabled = backTarget != null) { progress ->
            val landing = backTarget ?: return@PredictiveBackHandler
            val expressive = expressiveNow.value
            if (expressive) {
                // The gesture takes the turn over exactly the way a drag does: whatever the
                // released sheet was still doing stops, the landing page becomes the sheet
                // coming in — one sheet, however far the pages are apart.
                turnJob?.cancel()
                dragAnimJob = null
                val from = restingPage()
                turnFrom = from
                turnTo = landing
                turnDir = if (landing > from) 1 else -1
                try {
                    progress.collect { event -> dragFraction = event.progress }
                } catch (e: CancellationException) {
                    // Abandoned: the sheet walks itself back where the finger left it.
                    val held = if (dragFraction.isNaN()) 0f else dragFraction
                    dragFraction = Float.NaN
                    turn = held
                    turnJob = scope.launch {
                        animate(initialValue = turn, targetValue = 0f, animationSpec = turnSpec) { value, _ -> turn = value }
                        turnDir = 0
                        turn = 0f
                    }
                    throw e
                }
                // Carried all the way: the landing takes over from under the finger.
                val held = if (dragFraction.isNaN()) 0f else dragFraction
                dragFraction = Float.NaN
                turn = held
                turnJob = scope.launch {
                    animate(initialValue = turn, targetValue = 1f, animationSpec = turnSpec) { value, _ -> turn = value }
                    turnFrom = turnTo
                    turnDir = 0
                    turn = 0f
                    onSelectPage(landing)
                }
                return@PredictiveBackHandler
            }
            // The direct mode: the page carries its own one-page reach — its heavy swipe
            // never previews the landing, and neither does the back's.
            dragAnimJob?.cancel()
            dragAnimJob = null
            draggedSlot = targetPosition
            val from = targetPosition.toFloat()
            try {
                progress.collect { event ->
                    dragPosition = from - event.progress
                }
                val hand = if (dragPosition.isNaN()) from else dragPosition
                val out = (draggedSlot - 1).toFloat()
                if (hand > out) {
                    dragAnimJob = scope.launch {
                        animate(
                            initialValue = hand,
                            targetValue = out,
                            animationSpec = pageSettleSpec,
                        ) { value, _ ->
                            dragPosition = value
                        }
                        // If the page's own disposal has already cleaned the states
                        // behind its fade, our writes since were invisible — drop
                        // them here too. Otherwise the fade's disposal still owns
                        // them.
                        if (draggedSlot == Int.MIN_VALUE) dragPosition = Float.NaN
                    }
                } else {
                    // The finger already carried the page fully out — nothing
                    // left to fly.
                    dragPosition = Float.NaN
                    draggedSlot = Int.MIN_VALUE
                }
                onSelectPage(landing)
            } catch (e: CancellationException) {
                // Abandoned: the page walks itself home the way a failed swipe does.
                if (dragPosition.isNaN()) {
                    // The gesture left before showing anything — nothing to walk home.
                    draggedSlot = Int.MIN_VALUE
                } else {
                    val hand = dragPosition
                    dragAnimJob = scope.launch {
                        animate(
                            initialValue = hand,
                            targetValue = targetPosition.toFloat(),
                            animationSpec = pageSettleSpec,
                        ) { value, _ ->
                            dragPosition = value
                        }
                        dragPosition = Float.NaN
                        draggedSlot = Int.MIN_VALUE
                    }
                }
                throw e
            }
        }
        val dragState = rememberDraggableState { delta ->
            if (expressiveNow.value) {
                // One sheet per swipe: the travel clamps at a page, and a wall of the
                // corridor simply doesn't give — the paper stops, it never overstretches.
                dragTravel = (dragTravel - delta / pageWidth).coerceIn(-1f, 1f)
                // A rightward travel (negative here, as in the old travel coordinate) is the
                // finger heading for the previous page — that sheet comes in from the left.
                val dir = when {
                    dragTravel < 0f -> -1
                    dragTravel > 0f -> 1
                    else -> 0
                }
                val next = turnFrom + dir
                if (dir != 0 && next !in firstPageNow.value..lastPageNow.value) {
                    dragTravel = 0f
                    dragFraction = 0f
                    turnDir = 0
                } else {
                    turnDir = dir
                    if (dir != 0) turnTo = next
                    dragFraction = abs(dragTravel)
                }
            } else {
                // A positive delta: the finger moves right, the strip travels toward the
                // previous page. The direct mode only feeds its settle here; the pages
                // themselves wait for the landing's own animation.
                dragPosition = (dragPosition - delta / pageWidth)
                    .coerceIn(firstPageNow.value.toFloat(), lastPageNow.value.toFloat())
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                // The strip's pages slide their own bounds — the neighbors ride out to
                // the sides — and whatever half of the window this strip serves, nothing
                // of it may draw into the other half. Clipped here, on the phone the
                // window edge does it for free.
                .clipToBounds()
                .draggable(
                    state = dragState,
                    orientation = Orientation.Horizontal,
                    onDragStarted = {
                        // Whatever the released page was still doing — flying out or
                        // springing home — stops here: the finger takes it over.
                        dragAnimJob?.cancel()
                        dragAnimJob = null
                        if (expressiveNow.value) {
                            // The sheet in the pane stands where the turn has got it: the
                            // finger takes over from the nearer of the pair.
                            turnJob?.cancel()
                            val page = restingPage()
                            turnFrom = page
                            turnTo = page
                            turnDir = 0
                            turn = 0f
                            dragTravel = 0f
                            dragFraction = 0f
                        } else {
                            when {
                                // Mid-return spring: the finger takes the page over from
                                // wherever it has got to.
                                draggedSlot == targetPosition && !dragPosition.isNaN() -> {}
                                else -> dragPosition = targetPosition.toFloat()
                            }
                            draggedSlot = targetPosition
                        }
                    },
                    onDragStopped = { velocity ->
                        // A quick flick outstrips any position: it carries a full page.
                        val fling = abs(velocity) > pageWidth * 0.8f
                        if (expressiveNow.value) {
                            val held = if (dragFraction.isNaN()) 0f else dragFraction
                            val flingLeft = velocity < -pageWidth * 0.8f
                            val flingRight = velocity > pageWidth * 0.8f
                            val landing = when {
                                // No travel yet: a flick alone still carries the sheet.
                                turnDir == 0 ->
                                    if (fling) {
                                        (turnFrom + if (flingLeft) 1 else -1)
                                            .coerceIn(firstPageNow.value, lastPageNow.value)
                                    } else {
                                        turnFrom
                                    }
                                (turnDir > 0 && flingLeft) || (turnDir < 0 && flingRight) ->
                                    turnTo.coerceIn(firstPageNow.value, lastPageNow.value)
                                (turnDir > 0 && flingRight) || (turnDir < 0 && flingLeft) -> turnFrom
                                held > DirectSwipeCommitFraction ->
                                    turnTo.coerceIn(firstPageNow.value, lastPageNow.value)
                                else -> turnFrom
                            }
                            dragFraction = Float.NaN
                            dragTravel = 0f
                            turn = held
                            dragAnimJob = scope.launch {
                                if (landing == turnFrom) {
                                    // Short of the commit: the sheet walks back.
                                    animate(initialValue = held, targetValue = 0f, animationSpec = turnSpec) { value, _ -> turn = value }
                                    turnDir = 0
                                    turn = 0f
                                } else {
                                    turnFrom = restingPage()
                                    turnTo = landing
                                    turnDir = if (landing > turnFrom) 1 else -1
                                    animate(initialValue = held, targetValue = 1f, animationSpec = turnSpec) { value, _ -> turn = value }
                                    turnFrom = turnTo
                                    turnDir = 0
                                    turn = 0f
                                    if (landing != targetPosition) onSelectPage(landing)
                                }
                            }
                        } else {
                            // The heavy page: flung or carried a quarter of the way, the
                            // landing takes over — the dragged page flies out the rest of
                            // the way on its own momentum while the landing rises with the
                            // standard slide (the dragged page's own dispose carries the
                            // drag states out behind it, see the direct branch). Not far
                            // enough, and the heavy page springs back home.
                            val offset = dragPosition - targetPosition
                            val step = when {
                                fling -> if (velocity < 0) 1 else -1
                                abs(offset) > DirectSwipeCommitFraction ->
                                    if (offset > 0) 1 else -1
                                else -> 0
                            }
                            val landing = (targetPosition + step)
                                .coerceIn(firstPageNow.value, lastPageNow.value)
                            if (landing != targetPosition) {
                                // The release is a throw: whatever distance the page has
                                // left, it covers on its own — the finger's momentum carries
                                // it fully out in the swipe's direction.
                                val from = dragPosition
                                val out = (
                                    draggedSlot + if (landing > targetPosition) 1 else -1
                                    ).toFloat()
                                dragAnimJob = scope.launch {
                                    animate(
                                        initialValue = from,
                                        targetValue = out,
                                        animationSpec = motion.defaultSpatialSpec(),
                                    ) { value, _ ->
                                        dragPosition = value
                                    }
                                    // If the page's own disposal has already cleaned the
                                    // states behind its fade, our writes since were
                                    // invisible — drop them here too. Otherwise the fade's
                                    // disposal still owns them.
                                    if (draggedSlot == Int.MIN_VALUE) dragPosition = Float.NaN
                                }
                                onSelectPage(landing)
                            } else {
                                val from = dragPosition
                                dragAnimJob = scope.launch {
                                    animate(
                                        initialValue = from,
                                        targetValue = targetPosition.toFloat(),
                                        animationSpec = motion.defaultSpatialSpec(),
                                    ) { value, _ ->
                                        dragPosition = value
                                    }
                                    dragPosition = Float.NaN
                                    draggedSlot = Int.MIN_VALUE
                                }
                            }
                        }
                    },
                ),
        ) {
            // The pager mode itself swaps with a quick crossfade: the outgoing mode stays
            // composed while it fades out, so a press in progress — the toggle's own bounce —
            // plays out on it instead of being cut off by the subtree swap.
            AnimatedContent(
                targetState = directTransitions,
                transitionSpec = {
                    fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                },
                label = "pager mode",
            ) { simple ->
                if (simple) {
                    // Simple transitions: a direct switch — only the old and the new screen
                    // are composed, the old fades out while the new slides up from below and
                    // fades in. No intermediate pages are rendered or scrolled past, which
                    // is what lags the weaker devices.
                    // Fresh identity per navigation: every switch gets the full slide, even
                    // when the previous one is still running (see PageTarget).
                    val target = remember(targetPosition) { PageTarget(targetPosition) }
                    AnimatedContent(
                        targetState = target,
                        contentKey = { if (controller) it.position else it },
                        transitionSpec = {
                            (fadeIn(if (controller) motion.fastEffectsSpec() else motion.defaultEffectsSpec()) +
                                slideInVertically(if (controller) motion.fastSpatialSpec() else pageSlideSpec) {
                                    if (controller) it / 12 else it / 3
                                }) togetherWith fadeOut(motion.fastEffectsSpec())
                        },
                        label = "direct page switch",
                    ) { page ->
                        // The switch plays out over a spring: ask the display for its high
                        // gear while it runs, so a dynamically-refreshed screen doesn't
                        // idle at 60. The heavy swipe's own travel rides a graphics layer
                        // the same invisible way — same request while the page is in hand.
                        RefreshRateRequest(active = transition.isRunning || !dragPosition.isNaN())
                        // The dragged page alone rides under the finger — the direct
                        // mode's heavy swipe: no next page pulls in; the current one
                        // simply follows the finger out, and on the release it flies the
                        // rest of the way out on its own momentum while the landing rises
                        // with the standard slide. The page's instance carries its own
                        // disposal: when its fade ends and it finally leaves, it takes the
                        // drag's states with it — unless a newer drag has already claimed
                        // them.
                        val slot = page.position
                        val draggedSlotNow = rememberUpdatedState(draggedSlot)
                        DisposableEffect(slot) {
                            onDispose {
                                if (draggedSlotNow.value == slot) {
                                    draggedSlot = Int.MIN_VALUE
                                    dragPosition = Float.NaN
                                }
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = if (
                                        slot == draggedSlotNow.value && !dragPosition.isNaN()
                                    ) {
                                        -(dragPosition - slot) * pageWidth
                                    } else {
                                        0f
                                    }
                                },
                        ) {
                            destinationPage(slot, simple == directTransitions)
                        }
                    }
                } else {
                    // The default — expressive transitions: one sheet at a time, the page
                    // leaving the pane and the page arriving behind it. A jump past the
                    // neighbor (Home to the settings, four pages away) puts the destination
                    // straight into the neighbor's slot, so it is still one sheet, and the
                    // pages in between never cross the glass. That is the tab turn of
                    // MeowX/Bettbox: a PageView whose neighbor is swapped for the target.
                    // With the "Old animations" setting the camera instead rides the whole
                    // distance on 1.0.25's decelerate, pages between and all.
                    val pageCount = settingsOffset + SettingsCategory.entries.size
                    // The pages that need a body: the sheet in the pane, the sheet arriving
                    // behind it, and the two the finger could drag in beside it. Everything
                    // else is a live screen — the stats page ticks, the settings pages murmur
                    // — and a body that keeps ticking off the pane draws through the whole
                    // window around the clock, for nobody. Disposing them keeps the idle
                    // screen idle; they come back when a turn or a swipe needs them. The old
                    // strip keeps 1.0.25's rule instead: a page lives while it is within a
                    // page of the camera, which is what the sweep needs and no more.
                    val composedPages = if (legacyTurn) {
                        val pagesAround by remember {
                            derivedStateOf {
                                val camera = turnFrom + (turnTo - turnFrom) *
                                    (if (dragFraction.isNaN()) turn else dragFraction)
                                val near = round(camera).toInt()
                                (0 until pageCount).filter { abs(it - near) <= 1 }.toSet()
                            }
                        }
                        pagesAround
                    } else buildSet {
                        add(turnFrom)
                        add(turnTo)
                        if (turnFrom - 1 >= 0) add(turnFrom - 1)
                        if (turnFrom + 1 < pageCount) add(turnFrom + 1)
                    }
                    // A page out of the turn keeps to its own side of the pane, far enough
                    // that it never draws into it.
                    fun parkedSlot(position: Int): Float = if (position < turnFrom) -2f else 2f
                    // A page's place, in page widths from the pane's left edge, this very
                    // frame: the pair rides, everything else stands two widths off the pane.
                    // Read inside each page's layer, so the travel is a layer update per
                    // frame and no recomposition at all. With the old strip the camera is
                    // the whole layout: every page sits at its own slot from it.
                    fun pageOffset(position: Int): Float {
                        val travelled = if (dragFraction.isNaN()) turn else dragFraction
                        if (legacyTurn) {
                            // 1.0.25's strip: the camera rides the whole distance, so every
                            // page between the two crosses the pane on the way.
                            return position - (turnFrom + (turnTo - turnFrom) * travelled)
                        }
                        val dir = turnDir
                        if (dir == 0) return if (position == turnFrom) 0f else parkedSlot(position)
                        return when (position) {
                            turnTo -> dir * (1f - travelled)
                            turnFrom -> -dir * travelled
                            else -> parkedSlot(position)
                        }
                    }
                    val turning = turnDir != 0 || !dragFraction.isNaN()
                    RefreshRateRequest(active = turning)
                    for (position in 0 until pageCount) {
                        if (position !in composedPages) continue
                        // Keyed so a page keeps its state while the ones around it warm.
                        key(position) {
                            Page(
                                offset = { pageOffset(position) },
                                pageWidth = pageWidth,
                            ) {
                                destinationPage(position, simple == directTransitions)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Page(
    /** The page's place, in page widths, read at draw time: the travel never recomposes. */
    offset: () -> Float,
    pageWidth: Float,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = offset() * pageWidth },
    ) {
        content()
    }
}
