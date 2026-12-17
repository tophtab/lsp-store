package io.github.tophtab.lspstore.ui.screens.settings

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.device.LauncherIcon
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.DownloadCleanupScheduler
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.data.webdav.WebDavConflictChoice
import io.github.tophtab.lspstore.data.webdav.WebDavProblem
import io.github.tophtab.lspstore.data.webdav.WebDavSyncOutcome
import io.github.tophtab.lspstore.data.webdav.WebDavSyncResult
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import java.time.LocalDate

data class SettingsUiState(
    val rootInstall: Boolean = false,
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
    val downloadsSize: Long = 0,
    val indexCacheSize: Long = 0,
    /** Parsed import waiting for the user to pick merge or replace. */
    val pendingImport: LibraryBackup? = null,
    val message: String? = null,
    // WebDAV: staged connection fields next to the values actually stored.
    val webDavServerUrl: String = "",
    val webDavUsername: String = "",
    val webDavPassword: String = "",
    val webDavStoredServerUrl: String = "",
    val webDavStoredUsername: String = "",
    val webDavPasswordSaved: Boolean = false,
    val webDavAutoSync: Boolean = true,
    val webDavIntervalHours: Int = WebDavSettings.DEFAULT_INTERVAL_HOURS,
    val webDavConfigured: Boolean = false,
    val webDavRunning: Boolean = false,
    val webDavLastSuccessAt: Long = 0L,
    val webDavLastError: String = "",
    val webDavConflict: Boolean = false,
) {
    /** A staged connection change must be saved before Sync now can start. */
    val webDavDirty: Boolean
        get() = webDavServerUrl.trim() != webDavStoredServerUrl.trim() ||
            webDavUsername.trim() != webDavStoredUsername.trim() ||
            webDavPassword.isNotBlank()
}

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val settingsRepository = container.settingsRepository
    private val moduleRepository = container.moduleRepository
    private val libraryRepository = container.libraryRepository
    private val exploreRepository = container.exploreRepository
    private val libraryBackupStore = container.libraryBackupStore
    private val installer = container.installer
    private val appContext = container.appContext

    /** True once the user has changed a translation field, so the load cannot overwrite it. */
    private var translationEdited = false

    /** True once the user has typed a WebDAV field, so the flow cannot overwrite it. */
    private var webDavEdited = false

    private val _state = MutableStateFlow(
        SettingsUiState(indexCacheSize = moduleRepository.cacheSizeBytes()),
    )
    val state = _state.asStateFlow()
    private val settingsWriter = ImmediateSettingsWriter(viewModelScope)

    init {
        viewModelScope.launch {
            // Re-query whenever download storage changes (startup cleanup, installs, clears).
            container.downloadManager.storageRevision.collectLatest {
                val size = installer.downloadsSizeBytes()
                _state.update { it.copy(downloadsSize = size) }
            }
        }
        viewModelScope.launch {
            settingsRepository.rootInstall.collect { enabled -> _state.update { it.copy(rootInstall = enabled) } }
        }
        viewModelScope.launch {
            settingsRepository.themeMode.collect { mode -> _state.update { it.copy(themeMode = mode) } }
        }
        viewModelScope.launch {
            settingsRepository.themePalette.collect { palette -> _state.update { it.copy(themePalette = palette) } }
        }
        viewModelScope.launch {
            settingsRepository.amoled.collect { enabled -> _state.update { it.copy(amoled = enabled) } }
        }
        viewModelScope.launch {
            settingsRepository.dynamicColor.collect { enabled -> _state.update { it.copy(dynamicColor = enabled) } }
        }
        viewModelScope.launch {
            // The translation fields are edited in place, so this is the only
            // time the stored settings are read into the UI state.
            val stored = settingsRepository.translationSettings.first()
            _state.update { if (translationEdited) it else it.copy(translation = stored) }
        }
        viewModelScope.launch {
            settingsRepository.maxConcurrentDownloads.collect { value ->
                _state.update { it.copy(maxConcurrentDownloads = value) }
            }
        }
        viewModelScope.launch {
            settingsRepository.updateMode.collect { mode ->
                _state.update { it.copy(updateMode = mode) }
            }
        }
        viewModelScope.launch {
            settingsRepository.downloadRetentionWeeks.collect { weeks ->
                _state.update { it.copy(downloadRetentionWeeks = weeks) }
            }
        }
        viewModelScope.launch {
            settingsRepository.checkIntervalHours.collect { hours ->
                _state.update { it.copy(checkIntervalHours = hours) }
            }
        }
        viewModelScope.launch {
            settingsRepository.wifiOnly.collect { enabled ->
                _state.update { it.copy(wifiOnly = enabled) }
            }
        }
        viewModelScope.launch {
            settingsRepository.hideLauncherIcon.collect { hidden ->
                _state.update { it.copy(hideLauncherIcon = hidden) }
            }
        }
        viewModelScope.launch {
            settingsRepository.exploreMode.collect { mode ->
                _state.update { it.copy(exploreMode = mode) }
            }
        }
        viewModelScope.launch {
            settingsRepository.exploreCooldownDays.collect { days ->
                _state.update { it.copy(exploreCooldownDays = days) }
            }
        }
        viewModelScope.launch {
            settingsRepository.downloadLocation.collect { uri ->
                val changed = _state.value.downloadLocation != uri
                _state.update { it.copy(downloadLocation = uri) }
                if (!changed) return@collect
                // The tree label needs a provider query, so it stays off the
                // main thread and only runs when the setting actually changed.
                val label = if (uri.isBlank()) null else container.apkExportStore.locationLabel()
                container.cleanupExpiredDownloads()
                val size = installer.downloadsSizeBytes()
                _state.update {
                    it.copy(downloadLocationLabel = label, downloadsSize = size)
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.webDavSettings.collect { settings ->
                _state.update { current ->
                    current.copy(
                        // A staged edit survives the flow; stored values always follow it.
                        webDavServerUrl = if (webDavEdited) current.webDavServerUrl else settings.serverUrl,
                        webDavUsername = if (webDavEdited) current.webDavUsername else settings.username,
                        webDavStoredServerUrl = settings.serverUrl,
                        webDavStoredUsername = settings.username,
                        webDavPasswordSaved = settings.hasPassword,
                        webDavAutoSync = settings.autoSync,
                        webDavIntervalHours = settings.intervalHours,
                        webDavConfigured = settings.isConfigured,
                    )
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.webDavSyncState.collect { sync ->
                _state.update {
                    it.copy(
                        webDavLastSuccessAt = sync.lastSuccessAt,
                        webDavLastError = sync.lastError,
                        webDavConflict = sync.conflictPending,
                    )
                }
            }
        }
    }

    /**
     * Applies one translation change and persists it at once. There is no Save
     * button: every tap and keystroke is the stored value.
     */
    fun updateTranslation(transform: (TranslationSettings) -> TranslationSettings) {
        val updated = transform(_state.value.translation)
        if (updated == _state.value.translation) return
        translationEdited = true
        _state.update { it.copy(translation = updated) }
        val stored = updated.copy(
            deeplKey = updated.deeplKey.trim(), libreUrl = updated.libreUrl.trim(), libreKey = updated.libreKey.trim(),
            microsoftKey = updated.microsoftKey.trim(), microsoftRegion = updated.microsoftRegion.trim(),
        )
        settingsWriter.save(settingsRepository.translationSettings, stored, settingsRepository::setTranslationSettings)
    }

    fun setThemeMode(mode: ThemeMode) {
        settingsWriter.save(settingsRepository.themeMode, mode, settingsRepository::setThemeMode)
    }

    fun setThemePalette(palette: ThemePalette) {
        settingsWriter.save(settingsRepository.themePalette, palette, settingsRepository::setThemePalette)
        settingsWriter.save(settingsRepository.dynamicColor, false, settingsRepository::setDynamicColor)
    }

    fun updateWebDavServerUrl(value: String) {
        webDavEdited = true
        _state.update { it.copy(webDavServerUrl = value) }
    }

    fun updateWebDavUsername(value: String) {
        webDavEdited = true
        _state.update { it.copy(webDavUsername = value) }
    }

    fun updateWebDavPassword(value: String) {
        webDavEdited = true
        _state.update { it.copy(webDavPassword = value) }
    }

    /**
     * Saves the staged connection through the coordinator. The coordinator
     * validates the URL, encrypts a new password and decides whether the
     * endpoint identity changed, so the anchor clears only when it should.
     */
    fun saveWebDavConnection() {
        val current = _state.value
        if (current.webDavRunning) return
        _state.update { it.copy(webDavRunning = true) }
        viewModelScope.launch {
            try {
                val problem = container.webDavSyncCoordinator.configure(
                    serverUrl = current.webDavServerUrl,
                    username = current.webDavUsername,
                    password = current.webDavPassword,
                )
                if (problem == null) {
                    webDavEdited = false
                    _state.update {
                        it.copy(
                            webDavPassword = "",
                            message = appContext.getString(R.string.settings_webdav_saved),
                        )
                    }
                    syncWebDavScheduleFromStorage(reset = true)
                } else {
                    _state.update {
                        it.copy(message = appContext.getString(problem.messageRes()))
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = appContext.getString(WebDavProblem.SERVER.messageRes()))
                }
            } finally {
                _state.update { it.copy(webDavRunning = false) }
            }
        }
    }

    fun setWebDavAutoSync(enabled: Boolean) {
        settingsWriter.save(settingsRepository.webDavAutoSync, enabled) {
            settingsRepository.setWebDavAutoSync(enabled)
            syncWebDavScheduleFromStorage(reset = true)
        }
    }

    fun setWebDavIntervalHours(hours: Int) {
        val interval = hours.coerceIn(
            WebDavSettings.MIN_INTERVAL_HOURS,
            WebDavSettings.MAX_INTERVAL_HOURS,
        )
        settingsWriter.save(settingsRepository.webDavIntervalHours, interval) {
            settingsRepository.setWebDavIntervalHours(interval)
            syncWebDavScheduleFromStorage(reset = true)
        }
    }

    /**
     * Manual sync ignores the automatic-sync switch but still waits for a saved
     * connection: a dirty form is not a configuration the coordinator can use.
     */
    fun syncWebDavNow() {
        val current = _state.value
        if (current.webDavRunning || !current.webDavConfigured || current.webDavDirty) return
        _state.update { it.copy(webDavRunning = true) }
        viewModelScope.launch {
            try {
                val result = container.webDavSyncCoordinator.sync()
                _state.update {
                    it.copy(message = appContext.getString(result.messageRes()))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = appContext.getString(WebDavProblem.SERVER.messageRes()))
                }
            } finally {
                _state.update { it.copy(webDavRunning = false) }
            }
        }
    }

    fun resolveWebDavConflict(choice: WebDavConflictChoice) {
        if (_state.value.webDavRunning) return
        _state.update { it.copy(webDavRunning = true) }
        viewModelScope.launch {
            try {
                val result = container.webDavSyncCoordinator.resolveConflict(choice)
                _state.update {
                    it.copy(message = appContext.getString(result.messageRes()))
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = appContext.getString(WebDavProblem.SERVER.messageRes()))
                }
            } finally {
                _state.update { it.copy(webDavRunning = false) }
            }
        }
    }

    private suspend fun syncWebDavScheduleFromStorage(reset: Boolean) {
        val stored = settingsRepository.webDavSettings.first()
        WebDavSyncScheduler.sync(
            context = appContext,
            enabled = stored.autoSync && stored.isConfigured,
            intervalHours = stored.intervalHours,
            reset = reset,
        )
    }

    fun setAmoled(enabled: Boolean) {
        settingsWriter.save(settingsRepository.amoled, enabled, settingsRepository::setAmoled)
    }

    fun setDynamicColor(enabled: Boolean) {
        settingsWriter.save(settingsRepository.dynamicColor, enabled, settingsRepository::setDynamicColor)
    }

    fun setExploreMode(mode: ExploreMode) {
        settingsWriter.save(settingsRepository.exploreMode, mode, settingsRepository::setExploreMode)
    }

    fun setExploreCooldownDays(days: Int) {
        val normalized = ExploreCooldown.normalize(days)
        settingsWriter.save(
            settingsRepository.exploreCooldownDays,
            normalized,
            settingsRepository::setExploreCooldownDays,
        )
    }

    fun resetExploreSeen() {
        viewModelScope.launch {
            exploreRepository.clearSeen()
            _state.update { it.copy(message = appContext.getString(R.string.explore_reset_done)) }
        }
    }

    fun setMaxConcurrentDownloads(count: Int) {
        settingsWriter.save(settingsRepository.maxConcurrentDownloads, count.coerceIn(1, DownloadSlots.MAX_LIMIT), settingsRepository::setMaxConcurrentDownloads)
    }

    fun setDownloadRetentionWeeks(weeks: Int) {
        val retention = DownloadRetention.normalize(weeks)
        settingsWriter.save(settingsRepository.downloadRetentionWeeks, retention) {
            settingsRepository.setDownloadRetentionWeeks(retention)
            DownloadCleanupScheduler.sync(appContext, retention)
            container.cleanupExpiredDownloads()
            val size = installer.downloadsSizeBytes()
            _state.update { it.copy(downloadsSize = size) }
        }
    }

    fun setRootInstall(enabled: Boolean) {
        settingsWriter.save(settingsRepository.rootInstall, enabled, lockKey = ROOT_AND_UPDATE_MODE_LOCK) {
            if (enabled) {
                val available = installer.isRootAvailable()
                _state.update { it.copy(rootAvailable = available) }
                if (!available) {
                    _state.update { it.copy(message = appContext.getString(R.string.settings_root_unavailable_msg)) }
                    return@save
                }
            }
            // Losing root cannot keep silent auto-install on. The mode is read
            // before the write, so the flow emission that maps the new root flag
            // cannot hide the stored auto flag; the periodic cycle stays
            // registered either way.
            val previousMode = if (enabled) null else settingsRepository.updateMode.first()
            settingsRepository.setRootInstall(enabled)
            if (previousMode == UpdateMode.AUTO_ROOT) {
                settingsRepository.setUpdateMode(UpdateMode.NOTIFY)
            }
        }
    }

    fun setUpdateMode(mode: UpdateMode) {
        settingsWriter.save(settingsRepository.updateMode, mode, lockKey = ROOT_AND_UPDATE_MODE_LOCK) {
            val previous = settingsRepository.updateMode.first()
            if (mode == UpdateMode.AUTO_ROOT && !settingsRepository.rootInstall.first()) {
                _state.update {
                    it.copy(message = appContext.getString(R.string.settings_auto_update_needs_root))
                }
                return@save
            }
            settingsRepository.setUpdateMode(mode)
            // Leaving off starts the cycle and entering off cancels it.
            // Switching between the two enabled modes only changes what the
            // worker does, so the running cycle keeps its next run.
            if (previous == UpdateMode.OFF || mode == UpdateMode.OFF) {
                syncUpdateSchedule(
                    mode = mode,
                    intervalHours = settingsRepository.checkIntervalHours.first(),
                    wifiOnly = settingsRepository.wifiOnly.first(),
                )
            }
            // Autostart is a vendor switch (MIUI/HyperOS, vivo, OPPO, …) with
            // no common API and no common settings page. A root write only
            // covered one vendor and could silently disagree with its UI, so
            // every enabled mode on such a ROM tells the user to flip it
            // themselves; AOSP/Pixel has no switch and stays quiet.
            if (mode != UpdateMode.OFF && container.autostartReminder.shouldRemind()) {
                _state.update {
                    it.copy(message = appContext.getString(R.string.settings_update_mode_needs_autostart))
                }
            }
        }
    }

    fun setCheckIntervalHours(hours: Int) {
        val interval = hours.coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        settingsWriter.save(settingsRepository.checkIntervalHours, interval) {
            settingsRepository.setCheckIntervalHours(interval)
            val mode = settingsRepository.updateMode.first()
            if (mode != UpdateMode.OFF) {
                syncUpdateSchedule(
                    mode = mode,
                    intervalHours = interval,
                    wifiOnly = settingsRepository.wifiOnly.first(),
                )
            }
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        settingsWriter.save(settingsRepository.wifiOnly, enabled) {
            settingsRepository.setWifiOnly(enabled)
            val mode = settingsRepository.updateMode.first()
            if (mode != UpdateMode.OFF) {
                syncUpdateSchedule(
                    mode = mode,
                    intervalHours = settingsRepository.checkIntervalHours.first(),
                    wifiOnly = enabled,
                )
            }
        }
    }

    private fun syncUpdateSchedule(
        mode: UpdateMode,
        intervalHours: Int,
        wifiOnly: Boolean,
    ) = UpdateScheduler.sync(
        context = appContext,
        mode = mode,
        intervalHours = intervalHours,
        wifiOnly = wifiOnly,
        reset = true,
    )

    /**
     * Hides or restores the desktop entry. The setting is persisted only after
     * the component state changed, so the two cannot disagree after a restart.
     */
    fun setHideLauncherIcon(hidden: Boolean) {
        settingsWriter.save(settingsRepository.hideLauncherIcon, hidden) {
            val applied = runCatching { LauncherIcon.setHidden(appContext, hidden) }.isSuccess
            if (!applied) return@save
            settingsRepository.setHideLauncherIcon(hidden)
            _state.update {
                it.copy(
                    hideLauncherIcon = hidden,
                    message = if (hidden) {
                        appContext.getString(R.string.settings_hide_icon_hidden)
                    } else {
                        null
                    },
                )
            }
        }
    }

    fun clearIndexCache() {
        viewModelScope.launch {
            moduleRepository.clearCache()
            _state.update {
                it.copy(
                    indexCacheSize = moduleRepository.cacheSizeBytes(),
                    message = appContext.getString(R.string.settings_index_cleared),
                )
            }
        }
    }

    fun clearDownloadedApks() {
        viewModelScope.launch {
            installer.clearDownloads()
            val size = installer.downloadsSizeBytes()
            _state.update {
                it.copy(
                    downloadsSize = size,
                    message = appContext.getString(R.string.settings_apks_cleared),
                )
            }
        }
    }

    /** Default name offered to the document picker for a new export. */
    fun backupFileName(): String = "lsp-store-backup-${LocalDate.now()}.json"

    fun exportLibrary(uri: Uri) {
        viewModelScope.launch {
            runCatchingCancellable {
                libraryBackupStore.write(uri, libraryRepository.snapshot())
            }.onSuccess {
                _state.update { it.copy(message = appContext.getString(R.string.backup_export_done)) }
            }.onFailure {
                _state.update { it.copy(message = appContext.getString(R.string.backup_export_failed)) }
            }
        }
    }

    /**
     * Persists the folder picked in the system folder picker. The grant has to
     * be persistable, otherwise the setting would stop working after a restart;
     * a provider that refuses is reported instead of stored.
     */
    fun setDownloadLocation(uri: Uri) {
        val value = uri.toString()
        settingsWriter.save(settingsRepository.downloadLocation, value) {
            val previous = settingsRepository.downloadLocation.first()
            val granted = runCatching {
                appContext.contentResolver.takePersistableUriPermission(uri, GRANT_FLAGS)
            }.isSuccess
            if (!granted) {
                _state.update {
                    it.copy(message = appContext.getString(R.string.settings_download_location_failed))
                }
                return@save
            }
            settingsRepository.setDownloadLocation(value)
            releaseGrant(previous)
        }
    }

    /** Returns to `Download/LSP_Store` and drops the old folder's grant. */
    fun resetDownloadLocation() {
        settingsWriter.save(settingsRepository.downloadLocation, "") {
            val previous = settingsRepository.downloadLocation.first()
            settingsRepository.setDownloadLocation("")
            releaseGrant(previous)
            _state.update {
                it.copy(message = appContext.getString(R.string.settings_download_location_reset))
            }
        }
    }

    /** Parses the picked file; the user still chooses merge or replace. */
    fun readLibraryBackup(uri: Uri) {
        viewModelScope.launch {
            runCatchingCancellable { libraryBackupStore.read(uri) }
                .onSuccess { backup -> _state.update { it.copy(pendingImport = backup) } }
                .onFailure { error ->
                    val message = if (
                        error is LibraryBackupException &&
                        error.problem == LibraryBackupException.Problem.UNSUPPORTED_VERSION
                    ) {
                        R.string.backup_import_unsupported
                    } else {
                        R.string.backup_import_invalid
                    }
                    _state.update { it.copy(message = appContext.getString(message)) }
                }
        }
    }

    fun applyImport(mode: LibraryRestoreMode) {
        val backup = _state.value.pendingImport ?: return
        _state.update { it.copy(pendingImport = null) }
        viewModelScope.launch {
            runCatchingCancellable { libraryRepository.restore(backup, mode) }
                .onSuccess {
                    _state.update { it.copy(message = appContext.getString(R.string.backup_import_done)) }
                }
                .onFailure {
                    _state.update { it.copy(message = appContext.getString(R.string.backup_import_failed)) }
                }
        }
    }

    fun dismissImport() {
        _state.update { it.copy(pendingImport = null) }
    }

    private fun releaseGrant(treeUri: String) {
        if (treeUri.isBlank()) return
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                treeUri.toUri(),
                GRANT_FLAGS,
            )
        }
    }

    fun showMessage(@androidx.annotation.StringRes messageRes: Int) {
        _state.update { it.copy(message = appContext.getString(messageRes)) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    companion object {
        /** Read and write are both needed to create and later delete exports. */
        private const val GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Serializes root-install and update-mode writes so AUTO_ROOT checks cannot interleave. */
        private val ROOT_AND_UPDATE_MODE_LOCK = Any()

        fun factory(container: AppContainer) = viewModelFactory {
            initializer { SettingsViewModel(container) }
        }
    }
}

/** User-facing text for one stable sync problem. */
internal fun WebDavProblem.messageRes(): Int = when (this) {
    WebDavProblem.INVALID_CONFIG -> R.string.settings_webdav_error_invalid_config
    WebDavProblem.PARENT_MISSING -> R.string.settings_webdav_error_parent
    WebDavProblem.AUTHENTICATION -> R.string.settings_webdav_error_authentication
    WebDavProblem.CREDENTIALS -> R.string.settings_webdav_error_credentials
    WebDavProblem.CONFLICT -> R.string.settings_webdav_error_conflict
    WebDavProblem.QUOTA -> R.string.settings_webdav_error_quota
    WebDavProblem.RETRYABLE -> R.string.settings_webdav_error_retryable
    WebDavProblem.MALFORMED -> R.string.settings_webdav_error_malformed
    WebDavProblem.UNSUPPORTED_VERSION -> R.string.settings_webdav_error_unsupported
    WebDavProblem.TOO_LARGE -> R.string.settings_webdav_error_too_large
    WebDavProblem.SERVER -> R.string.settings_webdav_error_server
}

/** Resolves the stored [WebDavProblem.name] of the last failure. */
internal fun webDavErrorMessageRes(name: String): Int =
    WebDavProblem.entries.firstOrNull { it.name == name }?.messageRes()
        ?: R.string.settings_webdav_error_unknown

internal fun WebDavSyncResult.messageRes(): Int = when (outcome) {
    WebDavSyncOutcome.UPLOADED -> R.string.settings_webdav_uploaded
    WebDavSyncOutcome.DOWNLOADED -> R.string.settings_webdav_downloaded
    WebDavSyncOutcome.UNCHANGED -> R.string.settings_webdav_unchanged
    WebDavSyncOutcome.CONFLICT -> R.string.settings_webdav_conflict_message
    WebDavSyncOutcome.ERROR -> error?.messageRes() ?: R.string.settings_webdav_error_unknown
}
