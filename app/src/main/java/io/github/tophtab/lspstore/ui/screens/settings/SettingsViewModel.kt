package io.github.tophtab.lspstore.ui.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.device.LauncherIcon
import io.github.tophtab.lspstore.data.install.DownloadCleanupScheduler
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.ShizukuStatus
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

data class SettingsUiState(
    val installMode: InstallMode = InstallMode.SYSTEM,
    val shizukuStatus: ShizukuStatus? = null,
    val rootAvailable: Boolean? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val themePalette: ThemePalette = ThemePalette.TEAL,
    val amoled: Boolean = true,
    val dynamicColor: Boolean = false,
    val translation: TranslationSettings = TranslationSettings(),
    val maxConcurrentDownloads: Int = DownloadSlots.DEFAULT_LIMIT,
    val downloadRetentionWeeks: Int = DownloadRetention.DEFAULT_WEEKS,
    val updateMode: UpdateMode = UpdateMode.OFF,
    val checkIntervalHours: Int = UpdateScheduler.DEFAULT_INTERVAL_HOURS,
    val wifiOnly: Boolean = false,
    val hideLauncherIcon: Boolean = false,
    val exploreMode: ExploreMode = ExploreMode.OFF,
    val exploreCooldownDays: Int = ExploreCooldown.DEFAULT_DAYS,
    /** Document tree URI of the chosen download folder; blank means default. */
    val downloadLocation: String = "",
    /** Readable path of [downloadLocation], null while the default is used. */
    val downloadLocationLabel: String? = null,
    val downloadMirror: String = "",
    val customDownloadMirror: String = "",
    val downloadsSize: Long = 0,
    val indexCacheSize: Long = 0,
    /** Parsed import waiting for the user to pick merge or replace. */
    val pendingImport: LibraryBackup? = null,
    val message: String? = null,
    val webDavStoredServerUrl: String = "",
)

class SettingsViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val settingsRepository = container.settingsRepository
    private val moduleRepository = container.moduleRepository
    private val libraryRepository = container.libraryRepository
    private val exploreRepository = container.exploreRepository
    private val libraryBackupStore = container.libraryBackupStore
    private val installer = container.installer
    private val appContext = container.appContext

    /** Count of local translation writes still queued, so DataStore emissions do not overwrite active edits. */
    private var pendingTranslationWrites = 0

    private val _state = MutableStateFlow(SettingsUiState())
    val state = _state.asStateFlow()
    private val settingsWriter = ImmediateSettingsWriter(viewModelScope)

    init {
        viewModelScope.launch {
            val cacheSize = withContext(Dispatchers.IO) { moduleRepository.cacheSizeBytes() }
            _state.update { it.copy(indexCacheSize = cacheSize) }
        }
        viewModelScope.launch {
            container.downloadManager.storageRevision.collectLatest {
                val size = container.downloadManager.downloadedBytes()
                _state.update { it.copy(downloadsSize = size) }
            }
        }
        viewModelScope.launch {
            settingsRepository.themeSettings.collect { theme ->
                _state.update {
                    it.copy(
                        themeMode = theme.mode,
                        themePalette = theme.palette,
                        amoled = theme.amoled,
                        dynamicColor = theme.dynamicColor,
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(
                settingsRepository.installMode,
                settingsRepository.maxConcurrentDownloads,
                settingsRepository.downloadRetentionWeeks,
                settingsRepository.updateMode,
                settingsRepository.checkIntervalHours,
            ) { installMode, maxDl, retention, mode, interval ->
                installMode to { s: SettingsUiState ->
                    s.copy(
                        installMode = installMode,
                        maxConcurrentDownloads = maxDl,
                        downloadRetentionWeeks = retention,
                        updateMode = mode,
                        checkIntervalHours = interval,
                    )
                }
            }.collect { (installMode, apply) ->
                val previousMode = _state.value.installMode
                _state.update(apply)
                if (installMode == InstallMode.SHIZUKU && (previousMode != InstallMode.SHIZUKU || _state.value.shizukuStatus == null)) {
                    refreshShizukuStatus()
                }
            }
        }
        viewModelScope.launch {
            combine(
                settingsRepository.wifiOnly,
                settingsRepository.hideLauncherIcon,
                settingsRepository.exploreMode,
                settingsRepository.exploreCooldownDays,
                settingsRepository.webDavSettings,
            ) { wifiOnly, hideIcon, exploreMode, cooldownDays, webDav ->
                { s: SettingsUiState ->
                    s.copy(
                        wifiOnly = wifiOnly,
                        hideLauncherIcon = hideIcon,
                        exploreMode = exploreMode,
                        exploreCooldownDays = cooldownDays,
                        webDavStoredServerUrl = webDav.serverUrl,
                    )
                }
            }.collect { apply -> _state.update(apply) }
        }
        viewModelScope.launch {
            settingsRepository.translationSettings.collect { stored ->
                if (pendingTranslationWrites > 0) return@collect
                _state.update { current ->
                    if (stored == current.translation.trimmed()) current else current.copy(translation = stored)
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.downloadLocation.collect { uri ->
                val changed = _state.value.downloadLocation != uri
                _state.update { it.copy(downloadLocation = uri) }
                if (!changed) return@collect
                val label = if (uri.isBlank()) null else container.apkExportStore.locationLabel()
                container.cleanupExpiredDownloads()
                val size = container.downloadManager.downloadedBytes()
                _state.update { it.copy(downloadLocationLabel = label, downloadsSize = size) }
            }
        }
        viewModelScope.launch {
            combine(
                settingsRepository.downloadMirror,
                settingsRepository.customDownloadMirror,
            ) { id, custom -> id to custom }.collect { (id, custom) ->
                _state.update { it.copy(downloadMirror = id, customDownloadMirror = custom) }
            }
        }
    }

    fun updateTranslation(transform: (TranslationSettings) -> TranslationSettings) {
        val updated = transform(_state.value.translation)
        if (updated == _state.value.translation) return
        _state.update { it.copy(translation = updated) }
        val stored = updated.trimmed()
        pendingTranslationWrites++
        settingsWriter.save(
            current = settingsRepository.translationSettings,
            value = stored,
            onDone = { pendingTranslationWrites = (pendingTranslationWrites - 1).coerceAtLeast(0) },
            write = settingsRepository::setTranslationSettings,
        )
    }

    private fun TranslationSettings.trimmed(): TranslationSettings =
        copy(
            deeplKey = deeplKey.trim(),
            libreUrl = libreUrl.trim(),
            libreKey = libreKey.trim(),
            microsoftKey = microsoftKey.trim(),
            microsoftRegion = microsoftRegion.trim(),
        )

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setThemePalette(palette: ThemePalette) {
        viewModelScope.launch {
            settingsRepository.setThemePalette(palette)
            settingsRepository.setDynamicColor(false)
        }
    }

    fun setAmoled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAmoled(enabled) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    fun setExploreMode(mode: ExploreMode) {
        viewModelScope.launch { settingsRepository.setExploreMode(mode) }
    }

    fun setExploreCooldownDays(days: Int) {
        viewModelScope.launch { settingsRepository.setExploreCooldownDays(ExploreCooldown.normalize(days)) }
    }

    fun resetExploreSeen() {
        viewModelScope.launch {
            exploreRepository.clearSeen()
            showMessage(R.string.explore_reset_done)
        }
    }

    fun setMaxConcurrentDownloads(count: Int) {
        viewModelScope.launch {
            settingsRepository.setMaxConcurrentDownloads(count.coerceIn(1, DownloadSlots.MAX_LIMIT))
        }
    }

    fun setDownloadRetentionWeeks(weeks: Int) {
        val retention = DownloadRetention.normalize(weeks)
        settingsWriter.save(settingsRepository.downloadRetentionWeeks, retention) {
            settingsRepository.setDownloadRetentionWeeks(retention)
            DownloadCleanupScheduler.sync(appContext, retention)
            container.cleanupExpiredDownloads()
            val size = container.downloadManager.downloadedBytes()
            _state.update { it.copy(downloadsSize = size) }
        }
    }

    fun refreshShizukuStatus() {
        if (_state.value.installMode != InstallMode.SHIZUKU) return
        viewModelScope.launch {
            val status = withContext(Dispatchers.IO) { installer.shizukuStatus() }
            _state.update { current ->
                if (current.installMode == InstallMode.SHIZUKU) current.copy(shizukuStatus = status) else current
            }
        }
    }

    fun setInstallMode(mode: InstallMode) {
        settingsWriter.save(
            settingsRepository.installMode,
            mode,
            lockKey = ROOT_AND_UPDATE_MODE_LOCK,
            force = mode == InstallMode.SHIZUKU,
        ) {
            when (mode) {
                InstallMode.ROOT -> {
                    val available = installer.isRootAvailable()
                    _state.update { it.copy(rootAvailable = available) }
                    if (!available) {
                        showMessage(R.string.settings_root_unavailable_msg)
                        return@save
                    }
                }

                InstallMode.SHIZUKU -> {
                    val status = installer.shizukuStatus()
                    if (status == ShizukuStatus.NOT_RUNNING) {
                        _state.update { it.copy(shizukuStatus = status) }
                        showMessage(R.string.settings_shizuku_not_running_msg)
                        return@save
                    }
                    if (status == ShizukuStatus.PERMISSION_REQUIRED) {
                        val granted = installer.requestShizukuPermission()
                        val updated = if (granted) ShizukuStatus.AVAILABLE else ShizukuStatus.PERMISSION_REQUIRED
                        _state.update { it.copy(shizukuStatus = updated) }
                        if (!granted) {
                            showMessage(R.string.settings_shizuku_denied_msg)
                            return@save
                        }
                    } else {
                        _state.update { it.copy(shizukuStatus = status) }
                    }
                }

                InstallMode.SYSTEM -> {}
            }
            val previousInstallMode = settingsRepository.installMode.first()
            if (previousInstallMode == mode) return@save
            val previousUpdateMode = if (mode.isPrivileged) null else settingsRepository.updateMode.first()
            settingsRepository.setInstallMode(mode)
            if (previousInstallMode == InstallMode.SHIZUKU && mode != InstallMode.SHIZUKU) {
                installer.closeShizukuSession()
            }
            if (previousUpdateMode == UpdateMode.AUTO_ROOT) {
                settingsRepository.setUpdateMode(UpdateMode.NOTIFY)
            }
        }
    }

    fun setUpdateMode(mode: UpdateMode) {
        settingsWriter.save(settingsRepository.updateMode, mode, lockKey = ROOT_AND_UPDATE_MODE_LOCK) {
            val previous = settingsRepository.updateMode.first()
            if (mode == UpdateMode.AUTO_ROOT && !settingsRepository.installMode.first().isPrivileged) {
                showMessage(R.string.settings_auto_update_needs_root)
                return@save
            }
            settingsRepository.setUpdateMode(mode)
            if (previous == UpdateMode.OFF || mode == UpdateMode.OFF) {
                syncUpdateSchedule(mode, settingsRepository.checkIntervalHours.first(), settingsRepository.wifiOnly.first())
            }
            if (mode != UpdateMode.OFF && container.autostartReminder.shouldRemind()) {
                showMessage(R.string.settings_update_mode_needs_autostart)
            }
        }
    }

    fun setCheckIntervalHours(hours: Int) {
        val interval = hours.coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        settingsWriter.save(settingsRepository.checkIntervalHours, interval) {
            settingsRepository.setCheckIntervalHours(interval)
            resyncActiveUpdateSchedule(intervalHours = interval)
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        settingsWriter.save(settingsRepository.wifiOnly, enabled) {
            settingsRepository.setWifiOnly(enabled)
            resyncActiveUpdateSchedule(wifiOnly = enabled)
        }
    }

    private suspend fun resyncActiveUpdateSchedule(
        intervalHours: Int? = null,
        wifiOnly: Boolean? = null,
    ) {
        val mode = settingsRepository.updateMode.first()
        if (mode != UpdateMode.OFF) {
            syncUpdateSchedule(
                mode = mode,
                intervalHours = intervalHours ?: settingsRepository.checkIntervalHours.first(),
                wifiOnly = wifiOnly ?: settingsRepository.wifiOnly.first(),
            )
        }
    }

    private suspend fun syncUpdateSchedule(
        mode: UpdateMode,
        intervalHours: Int,
        wifiOnly: Boolean,
    ) = UpdateScheduler.sync(appContext, mode, intervalHours, wifiOnly, reset = true)

    fun setHideLauncherIcon(hidden: Boolean) {
        settingsWriter.save(settingsRepository.hideLauncherIcon, hidden) {
            if (runCatchingCancellable { LauncherIcon.setHidden(appContext, hidden) }.isFailure) return@save
            settingsRepository.setHideLauncherIcon(hidden)
            _state.update {
                it.copy(
                    hideLauncherIcon = hidden,
                    message = if (hidden) appContext.getString(R.string.settings_hide_icon_hidden) else null,
                )
            }
        }
    }

    fun clearIndexCache() {
        viewModelScope.launch {
            moduleRepository.clearCache()
            val cacheSize = withContext(Dispatchers.IO) { moduleRepository.cacheSizeBytes() }
            _state.update {
                it.copy(
                    indexCacheSize = cacheSize,
                    message = appContext.getString(R.string.settings_index_cleared),
                )
            }
        }
    }

    fun clearDownloadedApks() {
        viewModelScope.launch {
            container.downloadManager.clearAll()
            val size = container.downloadManager.downloadedBytes()
            _state.update {
                it.copy(
                    downloadsSize = size,
                    message = appContext.getString(R.string.settings_apks_cleared),
                )
            }
        }
    }

    fun backupFileName(): String = "lsp-store-backup-${LocalDate.now()}.json"

    fun exportLibrary(uri: Uri) {
        viewModelScope.launch {
            runCatchingCancellable { libraryBackupStore.write(uri, libraryRepository.snapshot()) }
                .onSuccess { showMessage(R.string.backup_export_done) }
                .onFailure { showMessage(R.string.backup_export_failed) }
        }
    }

    fun setDownloadLocation(uri: Uri) {
        val value = uri.toString()
        settingsWriter.save(settingsRepository.downloadLocation, value) {
            val previous = settingsRepository.downloadLocation.first()
            val granted =
                runCatchingCancellable {
                    withContext(Dispatchers.IO) {
                        appContext.contentResolver.takePersistableUriPermission(uri, GRANT_FLAGS)
                    }
                }.isSuccess
            if (!granted) {
                showMessage(R.string.settings_download_location_failed)
                return@save
            }
            settingsRepository.setDownloadLocation(value)
            releaseGrant(previous)
        }
    }

    fun resetDownloadLocation() {
        settingsWriter.save(settingsRepository.downloadLocation, "") {
            val previous = settingsRepository.downloadLocation.first()
            settingsRepository.setDownloadLocation("")
            releaseGrant(previous)
            showMessage(R.string.settings_download_location_reset)
        }
    }

    fun readLibraryBackup(uri: Uri) {
        viewModelScope.launch {
            runCatchingCancellable { libraryBackupStore.read(uri) }
                .onSuccess { backup -> _state.update { it.copy(pendingImport = backup) } }
                .onFailure { error ->
                    val messageRes =
                        if (
                            error is LibraryBackupException &&
                            error.problem == LibraryBackupException.Problem.UNSUPPORTED_VERSION
                        ) {
                            R.string.backup_import_unsupported
                        } else {
                            R.string.backup_import_invalid
                        }
                    showMessage(messageRes)
                }
        }
    }

    fun applyImport(mode: LibraryRestoreMode) {
        val backup = _state.value.pendingImport ?: return
        _state.update { it.copy(pendingImport = null) }
        viewModelScope.launch {
            runCatchingCancellable { libraryRepository.restore(backup, mode) }
                .onSuccess { showMessage(R.string.backup_import_done) }
                .onFailure { showMessage(R.string.backup_import_failed) }
        }
    }

    fun dismissImport() {
        _state.update { it.copy(pendingImport = null) }
    }

    private suspend fun releaseGrant(treeUri: String) {
        if (treeUri.isBlank()) return
        runCatchingCancellable {
            withContext(Dispatchers.IO) {
                appContext.contentResolver.releasePersistableUriPermission(treeUri.toUri(), GRANT_FLAGS)
            }
        }
    }

    fun showMessage(
        @StringRes messageRes: Int,
    ) {
        _state.update { it.copy(message = appContext.getString(messageRes)) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    companion object {
        private const val GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val ROOT_AND_UPDATE_MODE_LOCK = Any()
    }
}
