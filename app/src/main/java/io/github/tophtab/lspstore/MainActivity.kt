package io.github.tophtab.lspstore

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationItemColors
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.github.tophtab.lspstore.data.install.DownloadStatus
import io.github.tophtab.lspstore.data.update.UpdateNotifier
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ModuleIgnoreGestureHost
import io.github.tophtab.lspstore.ui.design.KomiNavIcon
import io.github.tophtab.lspstore.ui.design.KomiNavItem
import io.github.tophtab.lspstore.ui.design.KomiNavigationRail
import io.github.tophtab.lspstore.ui.navigation.NavPlacement
import io.github.tophtab.lspstore.ui.navigation.Routes
import io.github.tophtab.lspstore.ui.navigation.navPlacement
import io.github.tophtab.lspstore.ui.navigation.selectedTopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.tabSwitchPopTarget
import io.github.tophtab.lspstore.ui.navigation.topLevelRoutes
import io.github.tophtab.lspstore.ui.screens.about.AboutScreen
import io.github.tophtab.lspstore.ui.screens.author.AuthorScreen
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailScreen
import io.github.tophtab.lspstore.ui.screens.explore.ExploreScreen
import io.github.tophtab.lspstore.ui.screens.home.HomeScreen
import io.github.tophtab.lspstore.ui.screens.installed.InstalledScreen
import io.github.tophtab.lspstore.ui.screens.library.FavouritesScreen
import io.github.tophtab.lspstore.ui.screens.library.IgnoredModulesScreen
import io.github.tophtab.lspstore.ui.screens.library.InstallHistoryScreen
import io.github.tophtab.lspstore.ui.screens.library.SkippedUpdatesScreen
import io.github.tophtab.lspstore.ui.screens.licenses.LicensesScreen
import io.github.tophtab.lspstore.ui.screens.mirrors.MirrorPickerScreen
import io.github.tophtab.lspstore.ui.screens.onboarding.OnboardingScreen
import io.github.tophtab.lspstore.ui.screens.settings.SettingsScreen
import io.github.tophtab.lspstore.ui.theme.LspStoreTheme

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
        val container = (application as LspStoreApp).container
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
                    initialState = InitialAppState(
                        mode = repo.themeMode.first(),
                        palette = repo.themePalette.first(),
                        amoled = repo.amoled.first(),
                        dynamicColor = repo.dynamicColor.first(),
                        onboardingComplete = repo.onboardingComplete.first(),
                    )
                }
            } finally {
                themeReady = true
            }
        }
        if (savedInstanceState == null && consumeOpenInstalled(intent)) {
            openInstalledRequests.value++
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
        container.installer.foregroundState.setResumed(true)
        // A delegated install hands the screen to another app. Returning here
        // means that installer closed: release its slot (a cancelled dialog
        // sends no broadcast) and settle what actually landed.
        lifecycleScope.launch { container.reconcileAfterInstallerReturn(returningTasks) }
    }

    override fun onPause() {
        (application as LspStoreApp).container.installer.foregroundState.setResumed(false)
        super.onPause()
    }
}

private data class InitialAppState(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val palette: ThemePalette = ThemePalette.TEAL,
    val amoled: Boolean = true,
    val dynamicColor: Boolean = false,
    val onboardingComplete: Boolean? = null,
)

@Composable
private fun AppTheme(
    container: AppContainer,
    initial: InitialAppState,
    content: @Composable () -> Unit,
) {
    val mode by container.settingsRepository.themeMode
        .collectAsStateWithLifecycle(initialValue = initial.mode)
    val palette by container.settingsRepository.themePalette
        .collectAsStateWithLifecycle(initialValue = initial.palette)
    val amoled by container.settingsRepository.amoled
        .collectAsStateWithLifecycle(initialValue = initial.amoled)
    val dynamicColor by container.settingsRepository.dynamicColor
        .collectAsStateWithLifecycle(initialValue = initial.dynamicColor)
    val dynamicActive = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val starry = !dynamicActive && palette == ThemePalette.STARRY
    // The starry palette is dark on its own: while active, the app is dark.
    val darkTheme = starry || when (mode) {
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
        palette = palette,
        darkTheme = darkTheme,
        dynamicColor = dynamicColor,
        amoled = amoled,
    ) {
        if (starry) {
            Box(Modifier.fillMaxSize()) {
                io.github.tophtab.lspstore.ui.theme.StarryBackdrop()
                content()
            }
        } else {
            content()
        }
    }
}

private val navItemByRoute = mapOf(
    Routes.INSTALLED to KomiNavItem(
        route = Routes.INSTALLED,
        labelRes = R.string.nav_installed,
        selectedIcon = Icons.Filled.Apps,
        unselectedIcon = Icons.Outlined.Apps,
    ),
    Routes.HOME to KomiNavItem(
        route = Routes.HOME,
        labelRes = R.string.nav_repository,
        selectedIcon = Icons.Filled.Storefront,
        unselectedIcon = Icons.Outlined.Storefront,
    ),
    Routes.EXPLORE to KomiNavItem(
        route = Routes.EXPLORE,
        labelRes = R.string.explore_title,
        selectedIcon = Icons.Filled.Explore,
        unselectedIcon = Icons.Outlined.Explore,
    ),
    Routes.SETTINGS to KomiNavItem(
        route = Routes.SETTINGS,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
    ),
)

private fun topLevelNavItems(exploreMode: ExploreMode): List<KomiNavItem> =
    topLevelRoutes(exploreMode).mapNotNull(navItemByRoute::get)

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
    val currentRoute = backStackEntry?.destination?.route
    var reselectRoute by remember { mutableStateOf<String?>(null) }
    var reselectTick by remember { mutableIntStateOf(0) }
    var lastRootRoute by rememberSaveable { mutableStateOf<String?>(null) }

    // Drop a pending reselect signal once the tab changes, so returning to the
    // screen later does not trigger an unexpected scroll/refresh. Keep the last
    // root tab around so a detail page can still highlight the section it came
    // from while the rail stays on screen.
    LaunchedEffect(currentRoute, rootRoutes) {
        if (currentRoute != reselectRoute) reselectRoute = null
        if (currentRoute in rootRoutes) {
            lastRootRoute = currentRoute
        } else if (lastRootRoute != null && lastRootRoute !in rootRoutes) {
            lastRootRoute = Routes.INSTALLED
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
                Toast.makeText(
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
    val adaptiveInfo = currentWindowAdaptiveInfo()
    val placement = navPlacement(
        widthDp = adaptiveInfo.windowSizeClass.minWidthDp,
        heightDp = adaptiveInfo.windowSizeClass.minHeightDp,
        tabletop = adaptiveInfo.windowPosture.isTabletop,
    )

    val selectedRootRoute = selectedTopLevelRoute(currentRoute, lastRootRoute, rootRoutes)

    fun onNavigate(route: String, allowReselect: Boolean = true) {
        if (currentRoute == route) {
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
            tabSwitchPopTarget(currentRoute, lastRootRoute, rootRoutes)?.let { root ->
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
    var handledInstalledRequests by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(installedRequests) {
        if (installedRequests > handledInstalledRequests) {
            handledInstalledRequests = installedRequests
            onNavigate(Routes.INSTALLED, allowReselect = false)
        }
    }

    val updateCount by container.availableUpdateCount.collectAsStateWithLifecycle()
    val badgeCounts = remember(updateCount) {
        if (updateCount > 0) mapOf(Routes.INSTALLED to updateCount) else emptyMap()
    }

    // Material 3 tonal indicator pill keeps bottom navigation soft and balanced
    // while primary buttons and FABs hold visual emphasis.
    val navigationItemColors = NavigationItemColors(
        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        selectedIndicatorColor = MaterialTheme.colorScheme.primaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        disabledIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    val isRail = placement == NavPlacement.Rail
    val navigationSuiteType = if (placement == NavPlacement.CompactBar) {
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
                badgeCounts = badgeCounts,
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        AppNavHost(
            navController = navController,
            rootRoutes = rootRoutes,
            reselectRoute = reselectRoute,
            reselectTick = reselectTick,
            modifier = Modifier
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
                val pageBody = remember {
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
                                            badgeCount = badgeCounts[item.route] ?: 0,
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
    rootRoutes: Set<String>,
    reselectRoute: String?,
    reselectTick: Int,
    modifier: Modifier = Modifier,
    rootPage: @Composable (String, @Composable () -> Unit) -> Unit = { _, content -> content() },
) {
    val navSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
    val slideSpec = tween<androidx.compose.ui.unit.IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)

    NavHost(
        navController = navController,
        startDestination = Routes.INSTALLED,
        modifier = modifier,
        // Root tab switches stay instant (zero bottom-bar jump), while pushing
        // or popping secondary screens uses a crisp subtle slide + fade.
        enterTransition = {
            if (initialState.destination.route in rootRoutes && targetState.destination.route in rootRoutes) {
                EnterTransition.None
            } else {
                fadeIn(navSpec) + slideInHorizontally(slideSpec) { it / 12 }
            }
        },
        exitTransition = {
            if (initialState.destination.route in rootRoutes && targetState.destination.route in rootRoutes) {
                ExitTransition.None
            } else {
                fadeOut(tween(150))
            }
        },
        popEnterTransition = {
            if (initialState.destination.route in rootRoutes && targetState.destination.route in rootRoutes) {
                EnterTransition.None
            } else {
                fadeIn(navSpec)
            }
        },
        popExitTransition = {
            if (initialState.destination.route in rootRoutes && targetState.destination.route in rootRoutes) {
                ExitTransition.None
            } else {
                fadeOut(tween(160)) + slideOutHorizontally(slideSpec) { it / 12 }
            }
        },
        sizeTransform = null,
    ) {
        composable(Routes.HOME) {
            rootPage(Routes.HOME) {
                HomeScreen(
                    onOpenModule = { navController.navigate(Routes.detail(it)) },
                    onOpenFavourites = { navController.navigate(Routes.FAVOURITES) },
                    onOpenIgnoredModules = { navController.navigate(Routes.IGNORED_MODULES) },
                    reselectTick = if (reselectRoute == Routes.HOME) reselectTick else 0,
                )
            }
        }
        composable(Routes.EXPLORE) {
            rootPage(Routes.EXPLORE) {
                ExploreScreen(
                    onOpenModule = { navController.navigate(Routes.detail(it)) },
                    onOpenFavourites = { navController.navigate(Routes.FAVOURITES) },
                    onOpenIgnoredModules = { navController.navigate(Routes.IGNORED_MODULES) },
                    reselectTick = if (reselectRoute == Routes.EXPLORE) reselectTick else 0,
                )
            }
        }
        composable(Routes.INSTALLED) {
            rootPage(Routes.INSTALLED) {
                InstalledScreen(
                    onOpenModule = { navController.navigate(Routes.detail(it)) },
                    onOpenHistory = { navController.navigate(Routes.HISTORY) },
                    onOpenSkipped = { navController.navigate(Routes.SKIPPED) },
                    reselectTick = if (reselectRoute == Routes.INSTALLED) reselectTick else 0,
                )
            }
        }
        composable(Routes.SETTINGS) {
            rootPage(Routes.SETTINGS) {
                SettingsScreen(
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenMirrors = { navController.navigate(Routes.MIRRORS) },
                    onOpenWebDav = { navController.navigate(Routes.WEBDAV) },
                    onOpenAiSettings = { navController.navigate(Routes.AI_SETTINGS) },
                    reselectTick = if (reselectRoute == Routes.SETTINGS) reselectTick else 0,
                )
            }
        }
        composable(Routes.AI_SETTINGS) {
            io.github.tophtab.lspstore.ui.screens.diagnose.AiSettingsScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.WEBDAV) {
            io.github.tophtab.lspstore.ui.screens.settings.WebDavSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.MIRRORS) {
            MirrorPickerScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.LICENSES) {
            LicensesScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.FAVOURITES) {
            FavouritesScreen(
                onBack = { navController.popBackStack() },
                onOpenModule = { navController.navigate(Routes.detail(it)) },
            )
        }
        composable(Routes.HISTORY) {
            InstallHistoryScreen(
                onBack = { navController.popBackStack() },
                onOpenModule = { navController.navigate(Routes.detail(it)) },
            )
        }
        composable(Routes.SKIPPED) {
            SkippedUpdatesScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.IGNORED_MODULES) {
            IgnoredModulesScreen(
                onBack = { navController.popBackStack() },
                onOpenModule = { navController.navigate(Routes.detail(it)) },
            )
        }
        composable(Routes.ABOUT) {
            AboutScreen(
                onBack = { navController.popBackStack() },
                onOpenLicenses = { navController.navigate(Routes.LICENSES) },
            )
        }
        composable(
            route = Routes.DETAIL,
            arguments = listOf(navArgument(Routes.DETAIL_ARG) { type = NavType.StringType }),
        ) { entry ->
            val packageName = entry.arguments?.getString(Routes.DETAIL_ARG).orEmpty()
            ModuleDetailScreen(
                packageName = packageName,
                onBack = { navController.popBackStack() },
                onOpenAuthor = { navController.navigate(Routes.author(it)) },
            )
        }
        composable(
            route = Routes.AUTHOR,
            arguments = listOf(navArgument(Routes.AUTHOR_ARG) { type = NavType.StringType }),
        ) { entry ->
            val author = entry.arguments?.getString(Routes.AUTHOR_ARG).orEmpty()
            AuthorScreen(
                author = author,
                onBack = { navController.popBackStack() },
                onOpenModule = { navController.navigate(Routes.detail(it)) },
            )
        }
    }
}

@Composable
private fun RequestNotificationPermissionOnDownload() {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val tasks by container.downloadManager.tasks.collectAsStateWithLifecycle()
    val downloading = tasks.values.any { it.status == DownloadStatus.RUNNING }
    var asked by rememberSaveable { mutableStateOf(false) }
    // The prompt used to open on every launch, before the user asked for
    // anything. The permission only gates the DownloadService progress
    // notification, so ask the first time there is a download to show.
    LaunchedEffect(downloading) {
        if (!downloading || asked) return@LaunchedEffect
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
        asked = true
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
