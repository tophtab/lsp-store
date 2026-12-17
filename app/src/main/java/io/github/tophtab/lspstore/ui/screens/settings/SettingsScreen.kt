package io.github.tophtab.lspstore.ui.screens.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.rootContentWindowInsets

@Composable
fun SettingsScreen(
    onOpenAbout: () -> Unit,
    onOpenMirrors: () -> Unit,
    onOpenWebDav: () -> Unit,
    onOpenAiSettings: () -> Unit,
    reselectTick: Int = 0,
) {
    val container = LocalAppContainer.current
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    var translationExpanded by rememberSaveable { mutableStateOf(false) }
    var hideIconConfirm by rememberSaveable { mutableStateOf(false) }
    var customIntervalOpen by rememberSaveable { mutableStateOf(false) }
    var customIntervalInput by rememberSaveable { mutableStateOf("") }
    var customIntervalInvalid by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // Resolved in composition: LocalContext.getString would keep a stale value
    // across a configuration change (LocalContextGetResourceValueCall).
    val notificationsNeeded = stringResource(R.string.settings_notifications_needed)

    // Turning the check on is useful with or without notifications; only the
    // announcement depends on the permission, so a denial is reported and the
    // setting stays on.
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, notificationsNeeded, Toast.LENGTH_SHORT).show()
        }
    }
    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openCustomInterval(initialHours: Int = state.checkIntervalHours) {
        customIntervalInput = initialHours.toString()
        customIntervalInvalid = false
        customIntervalOpen = true
    }

    fun submitCustomInterval() {
        val hours = UpdateScheduler.parseIntervalHours(customIntervalInput)
        if (hours == null) {
            customIntervalInvalid = true
            return
        }
        customIntervalOpen = false
        viewModel.setCheckIntervalHours(hours)
    }

    // Both directions go through the document picker: the user decides where a
    // backup lives, and no storage permission is needed either way.
    val backupExport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> if (uri != null) viewModel.exportLibrary(uri) }
    val backupImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.readLibraryBackup(uri) }
    // The system folder picker returns a document tree; the ViewModel persists
    // its grant, so exports keep working after a restart.
    val downloadLocationPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) viewModel.setDownloadLocation(uri) }

    ToastMessageEffect(
        message = state.message,
        onConsumed = viewModel::clearMessage,
    )

    LaunchedEffect(reselectTick) {
        if (reselectTick > 0) scrollState.animateScrollTo(0)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = rootContentWindowInsets(),
    ) { innerPadding ->
        // The scroll container spans the whole page so a drag in the empty
        // margin either side of the 640dp column still scrolls; only the
        // content itself is width-capped and centered.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AppearanceSettingsGroup(
                    state = state,
                    onThemeModeChange = viewModel::setThemeMode,
                    onPaletteChange = viewModel::setThemePalette,
                    onAmoledChange = viewModel::setAmoled,
                    onDynamicColorChange = viewModel::setDynamicColor,
                    onHideIconChange = { checked ->
                        if (checked) hideIconConfirm = true
                        else viewModel.setHideLauncherIcon(false)
                    },
                )
                DownloadsAndInstallSettingsGroup(
                    state = state,
                    onPickLocation = {
                        runCatching {
                            downloadLocationPicker.launch(state.downloadLocation.takeIf { it.isNotBlank() }?.toUri())
                        }.onFailure {
                            viewModel.showMessage(R.string.settings_download_location_failed)
                        }
                    },
                    onResetLocation = viewModel::resetDownloadLocation,
                    onMaxDownloadsChange = viewModel::setMaxConcurrentDownloads,
                    onRetentionChange = viewModel::setDownloadRetentionWeeks,
                    onRootInstallChange = viewModel::setRootInstall,
                )
                UpdateSettingsGroup(
                    state = state,
                    onModeChange = { mode ->
                        if (mode != UpdateMode.OFF) requestNotificationPermission()
                        viewModel.setUpdateMode(mode)
                    },
                    onIntervalChange = viewModel::setCheckIntervalHours,
                    onCustomInterval = ::openCustomInterval,
                    onWifiOnlyChange = viewModel::setWifiOnly,
                )
                TranslationAndAiSettingsGroup(
                    settings = state.translation,
                    expanded = translationExpanded,
                    onToggle = { translationExpanded = !translationExpanded },
                    onUpdate = viewModel::updateTranslation,
                    onOpenAiSettings = onOpenAiSettings,
                )
                ExploreSettingsGroup(
                    exploreMode = state.exploreMode,
                    exploreCooldownDays = state.exploreCooldownDays,
                    onExploreModeChange = viewModel::setExploreMode,
                    onExploreCooldownDaysChange = viewModel::setExploreCooldownDays,
                    onResetExploreSeen = viewModel::resetExploreSeen,
                )
                StorageAndBackupSettingsGroup(
                    state = state,
                    onClearDownloads = viewModel::clearDownloadedApks,
                    onClearIndexCache = viewModel::clearIndexCache,
                    onExport = {
                        runCatching { backupExport.launch(viewModel.backupFileName()) }
                            .onFailure { viewModel.showMessage(R.string.backup_export_failed) }
                    },
                    onImport = {
                        runCatching {
                            backupImport.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        }.onFailure {
                            viewModel.showMessage(R.string.backup_import_failed)
                        }
                    },
                    onOpenWebDav = onOpenWebDav,
                )
                AdvancedSettingsGroup(
                    onOpenMirrors = onOpenMirrors,
                    onOpenAbout = onOpenAbout,
                )
            }
        }
    }

    if (customIntervalOpen) {
        CustomIntervalDialog(
            input = customIntervalInput,
            invalid = customIntervalInvalid,
            onInputChange = { value ->
                customIntervalInput = value.filter(Char::isDigit).take(3)
                customIntervalInvalid = false
            },
            onConfirm = ::submitCustomInterval,
            onDismiss = { customIntervalOpen = false },
        )
    }

    state.pendingImport?.let { backup ->
        LibraryImportDialog(backup, viewModel::applyImport, viewModel::dismissImport)
    }

    if (hideIconConfirm) {
        HideLauncherIconDialog(
            onConfirm = {
                hideIconConfirm = false
                viewModel.setHideLauncherIcon(true)
            },
            onDismiss = { hideIconConfirm = false },
        )
    }
}
