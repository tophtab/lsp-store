package io.github.tophtab.lspstore.ui.screens.onboarding

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.ThemeSettings
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.Apps
import io.github.tophtab.lspstore.ui.design.Download
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.hasNotificationPermission
import io.github.tophtab.lspstore.ui.screens.settings.AppearanceSettingsRows
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.launch

private enum class OnboardingStep { WELCOME, APPEARANCE, PERMISSIONS }

@Composable
fun OnboardingScreen() {
    val settings = LocalAppContainer.current.settingsRepository
    val scope = rememberCoroutineScope()
    val theme by settings.themeSettings.collectAsStateWithLifecycle(initialValue = ThemeSettings())
    var currentIndex by rememberSaveable { mutableIntStateOf(0) }
    val steps = OnboardingStep.entries
    val isFirst = currentIndex == 0
    val isLast = currentIndex == steps.lastIndex
    val permissions = rememberOnboardingPermissions()

    fun finish() {
        scope.launch { settings.setOnboardingComplete(true) }
    }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding()
                .padding(horizontal = 20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KomiText(
                text = stringResource(R.string.app_name),
                role = KomiTextRole.Headline,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            StepIndicator(total = steps.size, currentIndex = currentIndex)
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 20.dp)) {
            when (steps[currentIndex]) {
                OnboardingStep.WELCOME -> {
                    WelcomeStep()
                }

                OnboardingStep.APPEARANCE -> {
                    AppearanceStep(
                        theme = theme,
                        onThemeModeChange = { scope.launch { settings.setThemeMode(it) } },
                        onPaletteChange = { palette ->
                            scope.launch {
                                settings.setThemePalette(palette)
                                if (theme.dynamicColor) settings.setDynamicColor(false)
                            }
                        },
                        onAmoledChange = { scope.launch { settings.setAmoled(it) } },
                        onDynamicColorChange = { scope.launch { settings.setDynamicColor(it) } },
                    )
                }

                OnboardingStep.PERMISSIONS -> {
                    PermissionsStep(permissions)
                }
            }
        }
        ActionRow(
            isFirst = isFirst,
            isLast = isLast,
            onBack = { if (!isFirst) currentIndex-- },
            onSkip = ::finish,
            onNext = { if (isLast) finish() else currentIndex++ },
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun StepIndicator(
    total: Int,
    currentIndex: Int,
) {
    val description = stringResource(R.string.a11y_onboarding_step, currentIndex + 1, total)
    Row(
        modifier =
            Modifier.clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(total) { index ->
            val active = index <= currentIndex
            Box(
                modifier =
                    Modifier
                        .size(width = if (index == currentIndex) 22.dp else 7.dp, height = 7.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                        ),
            )
        }
    }
}

@Composable
private fun WelcomeStep() {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_icon),
            contentDescription = null,
            modifier = Modifier.size(104.dp).clip(MaterialTheme.shapes.extraLarge),
        )
        Spacer(Modifier.height(24.dp))
        KomiText(
            text = stringResource(R.string.onboarding_welcome_title),
            role = KomiTextRole.Display,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        Spacer(Modifier.height(10.dp))
        KomiText(
            text = stringResource(R.string.onboarding_welcome_body),
            role = KomiTextRole.Body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AppearanceStep(
    theme: ThemeSettings,
    onThemeModeChange: (ThemeMode) -> Unit,
    onPaletteChange: (ThemePalette) -> Unit,
    onAmoledChange: (Boolean) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        KomiText(
            text = stringResource(R.string.onboarding_appearance_title),
            role = KomiTextRole.DisplaySmall,
            modifier = Modifier.semantics { heading() },
        )
        KomiText(
            text = stringResource(R.string.onboarding_appearance_subtitle),
            role = KomiTextRole.Body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        KomiSettingsGroup {
            AppearanceSettingsRows(
                themeMode = theme.mode,
                themePalette = theme.palette,
                amoled = theme.amoled,
                dynamicColor = theme.dynamicColor,
                onThemeModeChange = onThemeModeChange,
                onPaletteChange = onPaletteChange,
                onAmoledChange = onAmoledChange,
                onDynamicColorChange = onDynamicColorChange,
                showStarryDescription = false,
                endsGroup = true,
            )
        }
    }
}

@Composable
private fun PermissionsStep(permissions: OnboardingPermissions) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        KomiText(
            text = stringResource(R.string.onboarding_permissions_title),
            role = KomiTextRole.DisplaySmall,
            modifier = Modifier.semantics { heading() },
        )
        KomiText(
            text = stringResource(R.string.onboarding_permissions_subtitle),
            role = KomiTextRole.Body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        KomiSettingsGroup {
            PermissionRow(
                icon = Icons.Outlined.Notifications,
                title = stringResource(R.string.onboarding_notifications),
                description = stringResource(R.string.onboarding_notifications_desc),
                granted = permissions.notificationsGranted,
                onRequest = permissions.requestNotifications,
            )
            PermissionRow(
                icon = Icons.Outlined.Download,
                title = stringResource(R.string.onboarding_install),
                description = stringResource(R.string.onboarding_install_desc),
                granted = permissions.installSourcesGranted,
                onRequest = permissions.requestInstallSources,
            )
            PermissionRow(
                icon = Icons.Outlined.Apps,
                title = stringResource(R.string.onboarding_apps),
                description = stringResource(R.string.onboarding_apps_desc),
                granted = permissions.installedAppsGranted,
                onRequest = permissions.requestInstalledApps,
                last = true,
            )
        }
    }
}

@Composable
private fun PermissionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    onRequest: () -> Unit,
    last: Boolean = false,
) {
    KomiSettingsRow(
        title = title,
        subtitle = description,
        last = last,
        leading = {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }
        },
        trailing = {
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(4.dp))
                    KomiText(
                        text = stringResource(R.string.onboarding_granted),
                        role = KomiTextRole.Label,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                KomiButton(
                    onClick = onRequest,
                    label = stringResource(R.string.onboarding_allow),
                    variant = KomiButtonVariant.Outline,
                    size = KomiButtonSize.Small,
                )
            }
        },
    )
}

@Composable
private fun ActionRow(
    isFirst: Boolean,
    isLast: Boolean,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!isFirst) {
            KomiButton(
                onClick = onBack,
                label = stringResource(R.string.action_back),
                variant = KomiButtonVariant.Text,
                size = KomiButtonSize.Medium,
            )
        }
        Spacer(Modifier.weight(1f))
        if (!isLast) {
            KomiButton(
                onClick = onSkip,
                label = stringResource(R.string.onboarding_skip),
                variant = KomiButtonVariant.Text,
                size = KomiButtonSize.Medium,
            )
            Spacer(Modifier.width(6.dp))
        }
        KomiButton(
            onClick = onNext,
            label =
                stringResource(
                    if (isLast) R.string.onboarding_get_started else R.string.onboarding_next,
                ),
            size = KomiButtonSize.Medium,
        )
    }
}

private data class OnboardingPermissions(
    val notificationsGranted: Boolean,
    val installSourcesGranted: Boolean,
    val installedAppsGranted: Boolean,
    val requestNotifications: () -> Unit,
    val requestInstallSources: () -> Unit,
    val requestInstalledApps: () -> Unit,
)

@Composable
private fun rememberOnboardingPermissions(): OnboardingPermissions {
    val context = LocalContext.current
    var notifications by remember { mutableStateOf(context.hasNotificationPermission()) }
    var installSources by remember { mutableStateOf(readInstallSourcesGranted(context)) }
    var installedApps by remember { mutableStateOf(readInstalledAppsGranted(context)) }

    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val nowGranted = granted || context.hasNotificationPermission()
            notifications = nowGranted
            if (!nowGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                openPermissionSettingsIfUnavailable(context, Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    val installedAppsLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val nowGranted = granted || readInstalledAppsGranted(context)
            installedApps = nowGranted
            // Some Chinese ROMs suppress the dialog. Once the system will no
            // longer show it, send the user to the app's permission page.
            if (!nowGranted) {
                openPermissionSettingsIfUnavailable(context, GET_INSTALLED_APPS_PERMISSION)
            }
        }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    notifications = context.hasNotificationPermission()
                    installSources = readInstallSourcesGranted(context)
                    installedApps = readInstalledAppsGranted(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return OnboardingPermissions(
        notificationsGranted = notifications,
        installSourcesGranted = installSources,
        installedAppsGranted = installedApps,
        requestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                notifications = true
            }
        },
        requestInstallSources = {
            val intent =
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = "package:${context.packageName}".toUri()
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            runCatching { context.startActivity(intent) }
        },
        requestInstalledApps = {
            installedAppsLauncher.launch(GET_INSTALLED_APPS_PERMISSION)
        },
    )
}

private fun readInstallSourcesGranted(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

internal const val GET_INSTALLED_APPS_PERMISSION = "com.android.permission.GET_INSTALLED_APPS"

/**
 * Chinese ROMs require this runtime permission before [PackageManager]
 * returns the full installed-app list. Stock Android does not define it, so
 * an unknown permission means the list is already unrestricted.
 */
private fun readInstalledAppsGranted(context: Context): Boolean {
    val supported =
        runCatching {
            context.packageManager.getPermissionInfo(GET_INSTALLED_APPS_PERMISSION, 0)
        }.isSuccess
    if (!supported) return true
    return ContextCompat.checkSelfPermission(
        context,
        GET_INSTALLED_APPS_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED
}

internal fun permissionSettingsFallbackActions(
    permission: String,
    canAskAgain: Boolean,
): List<String> {
    if (canAskAgain) return emptyList()
    return if (permission == Manifest.permission.POST_NOTIFICATIONS) {
        listOf(
            Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        )
    } else {
        listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}

private fun openPermissionSettingsIfUnavailable(
    context: Context,
    permission: String,
) {
    val activity = context.findActivity() ?: return
    // A rationale means the system will still show the dialog; nothing to
    // send the user away for.
    val canAskAgain =
        runCatching {
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                permission,
            )
        }.getOrDefault(false)
    for (action in permissionSettingsFallbackActions(permission, canAskAgain)) {
        val intent =
            when (action) {
                Settings.ACTION_APP_NOTIFICATION_SETTINGS -> {
                    Intent(action).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }

                else -> {
                    Intent(action).apply {
                        data = "package:${context.packageName}".toUri()
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
            }
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
