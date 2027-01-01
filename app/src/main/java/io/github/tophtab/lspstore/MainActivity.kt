package io.github.tophtab.lspstore

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationItemColors
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.github.tophtab.lspstore.data.install.DownloadStatus
import io.github.tophtab.lspstore.data.update.UpdateNotifier
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.ThemeSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ModuleIgnoreGestureHost
import io.github.tophtab.lspstore.ui.design.Apps
import io.github.tophtab.lspstore.ui.design.Explore
import io.github.tophtab.lspstore.ui.design.KomiNavIcon
import io.github.tophtab.lspstore.ui.design.KomiNavItem
import io.github.tophtab.lspstore.ui.design.KomiNavigationRail
import io.github.tophtab.lspstore.ui.design.Storefront
import io.github.tophtab.lspstore.ui.hasNotificationPermission
import io.github.tophtab.lspstore.ui.navigation.NavPlacement
import io.github.tophtab.lspstore.ui.navigation.Route
import io.github.tophtab.lspstore.ui.navigation.TopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.navPlacement
import io.github.tophtab.lspstore.ui.navigation.selectedTopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.tabSwitchPopTarget
import io.github.tophtab.lspstore.ui.navigation.topLevelRoutes
import io.github.tophtab.lspstore.ui.screens.about.AboutScreen
import io.github.tophtab.lspstore.ui.screens.author.AuthorScreen
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailScreen
import io.github.tophtab.lspstore.ui.screens.diagnose.AiSettingsScreen
import io.github.tophtab.lspstore.ui.screens.explore.ExploreScreen
import io.github.tophtab.lspstore.ui.screens.home.HomeScreen
import io.github.tophtab.lspstore.ui.screens.installed.InstalledScreen
import io.github.tophtab.lspstore.ui.screens.library.FavouritesScreen
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModulesScreen
import io.github.tophtab.lspstore.ui.screens.library.InstallHistoryScreen
import io.github.tophtab.lspstore.ui.screens.library.SkippedUpdatesScreen
import io.github.tophtab.lspstore.ui.screens.licenses.LicensesScreen
import io.github.tophtab.lspstore.ui.screens.mirrors.DownloadAccelerationScreen
import io.github.tophtab.lspstore.ui.screens.mirrors.MirrorPickerScreen
import io.github.tophtab.lspstore.ui.screens.onboarding.OnboardingScreen
import io.github.tophtab.lspstore.ui.screens.settings.SettingsScreen
import io.github.tophtab.lspstore.ui.screens.settings.WebDavSettingsScreen
import io.github.tophtab.lspstore.ui.theme.LspStoreTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /**
     * Bumped whenever an update notification is tapped. The activity is
     * `singleTop`, so a tap on a running app arrives through [onNewIntent]; a
     * cold start arrives through [onCreate]. Both paths only need a signal, and
     * the navigation host owns the route.
     */
    private val openInstalledRequests = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as LspStoreApp
        val container = app.container
        app.triggerForegroundWebDavSync()
        // Keep the splash up until the stored theme and onboarding state have been read.
        // Passing the snapshot as initial values avoids drawing a first frame with defaults
        // (e.g. flashing light when the app itself is set to dark).
        var initialState by mutableStateOf(InitialAppState())
        var themeReady by mutableStateOf(false)
        splashScreen.setKeepOnScreenCondition { !themeReady }
        lifecycleScope.launch {
            try {
                // A failed read must not leave the splash on screen forever; fall
                // back to the Compose defaults.
                runCatchingCancellable {
                    val repo = container.settingsRepository
                    initialState =
                        InitialAppState(
                            theme = repo.themeSettings.first(),
                            onboardingComplete = repo.onboardingComplete.first(),
                        )
                }
            } finally {
                themeReady = true
            }
        }
        if (savedInstanceState == null) {
            // Pre-warm disk caches alongside the splash DataStore read so the first screen paints immediately.
            lifecycleScope.launch(Dispatchers.IO) {
                launch { runCatchingCancellable { container.moduleRepository.getCachedIndex() } }
                launch { runCatchingCancellable { container.installedRepository.getCachedInstalledModules() } }
            }
            if (consumeOpenInstalled(intent)) {
                openInstalledRequests.value++
            }
        }
        setContent {
            if (themeReady) {
                AppTheme(container, initialState) {
                    CompositionLocalProvider(LocalAppContainer provides container) {
                        ModuleIgnoreGestureHost {
                            AppRoot(
                                openInstalled = openInstalledRequests,
                                initialOnboardingComplete = initialState.onboardingComplete,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (consumeOpenInstalled(intent)) {
            openInstalledRequests.value++
        }
    }

    /**
     * Reads and clears the notification extra. One tap means one navigation: the
     * same intent is redelivered to `onCreate` after a configuration change, and
     * a second read would pull the user out of whatever page they were on.
     */
    private fun consumeOpenInstalled(intent: Intent?): Boolean {
        val requested = intent?.getBooleanExtra(UpdateNotifier.EXTRA_OPEN_INSTALLED, false) == true
        if (requested) intent.removeExtra(UpdateNotifier.EXTRA_OPEN_INSTALLED)
        return requested
    }

    override fun onResume() {
        super.onResume()
        val container = (application as LspStoreApp).container
        val returningTasks = container.installTaskRegistry.pendingIds()
        container.installForegroundState.setResumed(true)
        // A delegated install hands the screen to another app. Returning here
        // means that installer closed: release its slot (a cancelled dialog
        // sends no broadcast) and settle what actually landed.
        lifecycleScope.launch { container.reconcileAfterInstallerReturn(returningTasks) }
    }

    override fun onPause() {
        (application as LspStoreApp)
            .container.installForegroundState
            .setResumed(false)
        super.onPause()
    }
}

private data class InitialAppState(
    val theme: ThemeSettings = ThemeSettings(),
    val onboardingComplete: Boolean? = null,
)

@Composable
private fun AppTheme(
    container: AppContainer,
    initial: InitialAppState,
    content: @Composable () -> Unit,
) {
    val theme by container.settingsRepository.themeSettings
        .collectAsStateWithLifecycle(initialValue = initial.theme)
    val dynamicActive = theme.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val starry = !dynamicActive && theme.palette == ThemePalette.STARRY
    val darkTheme =
        starry ||
            when (theme.mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !darkTheme
        controller.isAppearanceLightNavigationBars = !darkTheme
    }
    LspStoreTheme(
        palette = theme.palette,
        darkTheme = darkTheme,
        dynamicColor = theme.dynamicColor,
        amoled = theme.amoled,
    ) {
        if (starry) {
            Box(Modifier.fillMaxSize()) {
                io.github.tophtab.lspstore.ui.theme
                    .StarryBackdrop()
                content()
            }
        } else {
            content()
        }
    }
}

internal val TopLevelRouteSaver: Saver<TopLevelRoute?, String> =
    Saver(
        save = { route ->
            when (route) {
                Route.Installed -> "installed"
                Route.Home -> "home"
                Route.Explore -> "explore"
                Route.Settings -> "settings"
                null -> null
            }
        },
        restore = { saved ->
            when (saved) {
                "installed" -> Route.Installed
                "home" -> Route.Home
                "explore" -> Route.Explore
                "settings" -> Route.Settings
                else -> null
            }
        },
    )

private fun NavDestination?.toTopLevelRoute(): TopLevelRoute? =
    when {
        this == null -> null
        hasRoute<Route.Installed>() -> Route.Installed
        hasRoute<Route.Home>() -> Route.Home
        hasRoute<Route.Explore>() -> Route.Explore
        hasRoute<Route.Settings>() -> Route.Settings
        else -> null
    }

private val navItemByRoute: Map<TopLevelRoute, KomiNavItem> =
    mapOf(
        Route.Installed to
            KomiNavItem(
                route = Route.Installed,
                labelRes = R.string.nav_installed,
                selectedIcon = Icons.Filled.Apps,
                unselectedIcon = Icons.Outlined.Apps,
            ),
        Route.Home to
            KomiNavItem(
                route = Route.Home,
                labelRes = R.string.nav_repository,
                selectedIcon = Icons.Filled.Storefront,
                unselectedIcon = Icons.Outlined.Storefront,
            ),
        Route.Explore to
            KomiNavItem(
                route = Route.Explore,
                labelRes = R.string.explore_title,
                selectedIcon = Icons.Filled.Explore,
                unselectedIcon = Icons.Outlined.Explore,
            ),
        Route.Settings to
            KomiNavItem(
                route = Route.Settings,
                labelRes = R.string.nav_settings,
                selectedIcon = Icons.Filled.Settings,
                unselectedIcon = Icons.Outlined.Settings,
            ),
    )

private fun topLevelNavItems(exploreMode: ExploreMode): List<KomiNavItem> = topLevelRoutes(exploreMode).mapNotNull(navItemByRoute::get)

@Composable
private fun AppRoot(
    openInstalled: StateFlow<Int>,
    initialOnboardingComplete: Boolean?,
) {
    val container = LocalAppContainer.current
    val onboardingComplete by container.settingsRepository.onboardingComplete
        .collectAsStateWithLifecycle<Boolean?>(initialValue = initialOnboardingComplete)
    when (onboardingComplete) {
        null -> Box(Modifier.fillMaxSize())
        false -> OnboardingScreen()
        true -> MainContent(openInstalled = openInstalled)
    }
}

@Composable
private fun MainContent(openInstalled: StateFlow<Int>) {
    val container = LocalAppContainer.current
    val exploreMode by container.settingsRepository.exploreMode
        .collectAsStateWithLifecycle(initialValue = ExploreMode.OFF)
    val navItems = remember(exploreMode) { topLevelNavItems(exploreMode) }
    val rootRoutes = remember(navItems) { navItems.map { it.route }.toSet() }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val currentTopLevelRoute = currentDestination.toTopLevelRoute()
    var reselectRoute by remember { mutableStateOf<TopLevelRoute?>(null) }
    var reselectTick by remember { mutableIntStateOf(0) }
    var lastRootRoute by rememberSaveable(stateSaver = TopLevelRouteSaver) { mutableStateOf<TopLevelRoute?>(null) }

    // Drop a pending reselect signal once the tab changes, so returning to the
    // screen later does not trigger an unexpected scroll/refresh. Keep the last
    // root tab around so a detail page can still highlight the section it came
    // from while the rail stays on screen.
    LaunchedEffect(currentTopLevelRoute, rootRoutes) {
        if (currentTopLevelRoute != reselectRoute) reselectRoute = null
        if (currentTopLevelRoute != null && currentTopLevelRoute in rootRoutes) {
            lastRootRoute = currentTopLevelRoute
        } else if (lastRootRoute != null && lastRootRoute !in rootRoutes) {
            lastRootRoute = Route.Installed
        }
    }

    RequestNotificationPermissionOnDownload()

    val toastContext = LocalContext.current
    val installFinishedText = stringResource(R.string.detail_install_finished)
    LaunchedEffect(container) {
        container.moduleInstallCoordinator.messages.collect { message ->
            Toast.makeText(toastContext, message, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(container) {
        container.installer.installedPackages.collect {
            if (!container.batchInstallRunning.value) {
                Toast
                    .makeText(
                        toastContext,
                        installFinishedText,
                        Toast.LENGTH_SHORT,
                    ).show()
            }
        }
    }

    // Ask the Material adaptive library which container the window calls for,
    // then choose explicitly. The rail is our own composable so the destinations
    // can be spread evenly down the full height; the suite's rail only supports
    // top, center and bottom alignment.
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val containerDpSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerDpSize
    val placement =
        navPlacement(
            widthDp = containerDpSize.width.value.toInt(),
            heightDp = containerDpSize.height.value.toInt(),
            tabletop = adaptiveInfo.windowPosture.isTabletop,
        )

    val selectedRootRoute = selectedTopLevelRoute(currentTopLevelRoute, lastRootRoute, rootRoutes)

    fun onNavigate(
        route: TopLevelRoute,
        allowReselect: Boolean = true,
    ) {
        if (currentTopLevelRoute == route) {
            if (allowReselect) {
                // Re-selecting the current tab scrolls back to the top (and
                // refreshes on Home/Installed).
                reselectRoute = route
                reselectTick++
            }
        } else {
            reselectRoute = null
            // A tab switch saves the whole stack above the start destination
            // (`saveState`) and restores all of it (`restoreState`), so a
            // detail/author/library page that is open right now would come
            // back with its section. Drop those pages first, unsaved, so the
            // tab lands on its root list.
            tabSwitchPopTarget(
                currentTopLevelRoute = currentTopLevelRoute,
                hasCurrentDestination = currentDestination != null,
                lastRootRoute = lastRootRoute,
                roots = rootRoutes,
            )?.let { root ->
                navController.popBackStack(root, inclusive = false)
            }
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    // An update notification opens the Installed tab. Consume each tap once
    // without triggering a tab reselect if Installed is already active.
    val installedRequests by openInstalled.collectAsStateWithLifecycle()
    var handledInstalledRequests by remember(openInstalled) { mutableIntStateOf(0) }
    LaunchedEffect(installedRequests) {
        if (installedRequests > handledInstalledRequests) {
            handledInstalledRequests = installedRequests
            onNavigate(Route.Installed, allowReselect = false)
        }
    }

    // Material 3 tonal indicator pill keeps bottom navigation soft and balanced
    // while primary buttons and FABs hold visual emphasis.
    val navigationItemColors =
        NavigationItemColors(
            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTextColorTopIconPosition = MaterialTheme.colorScheme.onSurface,
            selectedTextColorStartIconPosition = MaterialTheme.colorScheme.onSurface,
            selectedIndicatorColor = MaterialTheme.colorScheme.primaryContainer,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
            disabledIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )

    val isRail = placement == NavPlacement.Rail
    val navigationSuiteType =
        if (placement == NavPlacement.CompactBar) {
            NavigationSuiteType.ShortNavigationBarCompact
        } else {
            NavigationSuiteType.ShortNavigationBarMedium
        }

    // Keep a single AppNavHost call site across Rail/Bar breakpoints so resizing
    // or folding a window preserves the navigation stack and screen state.
    Row(Modifier.fillMaxSize()) {
        if (isRail) {
            // The rail is the app's permanent navigation container on wide windows.
            // It paints surfaceContainerLow against the pages' background, with a
            // hairline seam, so it reads as its own column even behind a top bar.
            KomiNavigationRail(
                items = navItems,
                selectedRoute = selectedRootRoute,
                onSelect = { onNavigate(it) },
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        AppNavHost(
            navController = navController,
            rootRoutes = rootRoutes,
            reselectRoute = reselectRoute,
            reselectTick = reselectTick,
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (isRail) {
                            // The rail already pads for the start inset.
                            Modifier.consumeWindowInsets(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Start),
                            )
                        } else {
                            Modifier
                        },
                    ),
            rootPage = { route, content ->
                val pageBody =
                    remember {
                        movableContentOf<@Composable () -> Unit> { it() }
                    }
                if (isRail) {
                    pageBody(content)
                } else {
                    // The bar and root page enter together, so saved list anchors
                    // are measured with their final viewport on the first layout.
                    NavigationSuiteScaffold(
                        navigationSuiteType = navigationSuiteType,
                        navigationItems = {
                            navItems.forEach { item ->
                                val selected = item.route == route
                                NavigationSuiteItem(
                                    selected = selected,
                                    onClick = { onNavigate(item.route) },
                                    icon = {
                                        KomiNavIcon(
                                            item = item,
                                            selected = selected,
                                        )
                                    },
                                    label = { Text(text = stringResource(item.labelRes), maxLines = 1) },
                                    colors = navigationItemColors,
                                )
                            }
                        },
                    ) {
                        // The suite places the page above the bar but reports only
                        // the system bar inset as consumed, not the bar's own
                        // height. The keyboard covers the bar too, so a page that
                        // pads for the keyboard would stop one bar height short of
                        // it. Recalculating from the page's real bounds accounts
                        // for everything that is already below the page.
                        Box(Modifier.fillMaxSize().recalculateWindowInsets()) { pageBody(content) }
                    }
                }
            },
        )
    }
}

@Composable
private fun AppNavHost(
    navController: NavHostController,
    rootRoutes: Set<TopLevelRoute>,
    reselectRoute: TopLevelRoute?,
    reselectTick: Int,
    modifier: Modifier = Modifier,
    rootPage: @Composable (TopLevelRoute, @Composable () -> Unit) -> Unit = { _, content -> content() },
) {
    val navSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
    val slideSpec = tween<androidx.compose.ui.unit.IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)

    fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabSwitch() =
        initialState.destination.toTopLevelRoute() in rootRoutes &&
            targetState.destination.toTopLevelRoute() in rootRoutes
    val popBack: () -> Unit = { navController.popBackStack() }
    val openDetail: (String) -> Unit = { navController.navigate(Route.Detail(it)) }

    fun tickFor(route: TopLevelRoute) = if (reselectRoute == route) reselectTick else 0

    NavHost(
        navController = navController,
        startDestination = Route.Installed,
        modifier = modifier,
        enterTransition = {
            if (isTabSwitch()) EnterTransition.None else fadeIn(navSpec) + slideInHorizontally(slideSpec) { it / 12 }
        },
        exitTransition = {
            if (isTabSwitch()) ExitTransition.None else fadeOut(tween(150))
        },
        popEnterTransition = {
            if (isTabSwitch()) EnterTransition.None else fadeIn(navSpec)
        },
        popExitTransition = {
            if (isTabSwitch()) ExitTransition.None else fadeOut(tween(160)) + slideOutHorizontally(slideSpec) { it / 12 }
        },
        sizeTransform = null,
    ) {
        composable<Route.Home> {
            rootPage(Route.Home) {
                HomeScreen(
                    onOpenModule = openDetail,
                    onOpenFavourites = { navController.navigate(Route.Favourites) },
                    onOpenIgnoredModules = { navController.navigate(Route.IgnoredModules) },
                    reselectTick = tickFor(Route.Home),
                )
            }
        }
        composable<Route.Explore> {
            rootPage(Route.Explore) {
                ExploreScreen(
                    onOpenModule = openDetail,
                    onOpenFavourites = { navController.navigate(Route.Favourites) },
                    onOpenIgnoredModules = { navController.navigate(Route.IgnoredModules) },
                    reselectTick = tickFor(Route.Explore),
                )
            }
        }
        composable<Route.Installed> {
            rootPage(Route.Installed) {
                InstalledScreen(
                    onOpenModule = openDetail,
                    onOpenHistory = { navController.navigate(Route.History) },
                    onOpenSkipped = { navController.navigate(Route.Skipped) },
                    reselectTick = tickFor(Route.Installed),
                )
            }
        }
        composable<Route.Settings> {
            rootPage(Route.Settings) {
                SettingsScreen(
                    onOpenAbout = { navController.navigate(Route.About) },
                    onOpenMirrors = { navController.navigate(Route.Mirrors) },
                    onOpenDownloadMirrors = { navController.navigate(Route.DownloadMirrors) },
                    onOpenWebDav = { navController.navigate(Route.WebDav) },
                    onOpenAiSettings = { navController.navigate(Route.AiSettings) },
                    reselectTick = tickFor(Route.Settings),
                )
            }
        }
        composable<Route.AiSettings> { AiSettingsScreen(onBack = popBack) }
        composable<Route.WebDav> { WebDavSettingsScreen(onBack = popBack) }
        composable<Route.Mirrors> { MirrorPickerScreen(onBack = popBack) }
        composable<Route.DownloadMirrors> { DownloadAccelerationScreen(onBack = popBack) }
        composable<Route.Licenses> { LicensesScreen(onBack = popBack) }
        composable<Route.Favourites> { FavouritesScreen(onBack = popBack, onOpenModule = openDetail) }
        composable<Route.History> { InstallHistoryScreen(onBack = popBack, onOpenModule = openDetail) }
        composable<Route.Skipped> { SkippedUpdatesScreen(onBack = popBack) }
        composable<Route.IgnoredModules> { IgnoredModulesScreen(onBack = popBack, onOpenModule = openDetail) }
        composable<Route.About> {
            AboutScreen(onBack = popBack, onOpenLicenses = { navController.navigate(Route.Licenses) })
        }
        composable<Route.Detail> { entry ->
            ModuleDetailScreen(
                packageName = entry.toRoute<Route.Detail>().packageName,
                onBack = popBack,
                onOpenAuthor = { navController.navigate(Route.Author(it)) },
            )
        }
        composable<Route.Author> { entry ->
            AuthorScreen(
                author = entry.toRoute<Route.Author>().author,
                onBack = popBack,
                onOpenModule = openDetail,
            )
        }
    }
}

@Composable
private fun RequestNotificationPermissionOnDownload() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    if (asked || context.hasNotificationPermission()) return
    val container = LocalAppContainer.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(container) {
        container.downloadManager.tasks.first { tasks ->
            tasks.values.any { it.status == DownloadStatus.RUNNING }
        }
        asked = true
        if (!context.hasNotificationPermission()) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
