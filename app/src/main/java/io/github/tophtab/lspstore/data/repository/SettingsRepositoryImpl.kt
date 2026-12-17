package io.github.tophtab.lspstore.data.repository

import android.content.Context
import androidx.core.content.edit
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.data.webdav.WebDavSyncState
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.WebDavSettings

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

interface SettingsRepository {
    val rootInstall: Flow<Boolean>
    val themeMode: Flow<ThemeMode>
    val themePalette: Flow<ThemePalette>
    val amoled: Flow<Boolean>
    val dynamicColor: Flow<Boolean>
    val onboardingComplete: Flow<Boolean>
    val preferredMirror: Flow<String>
    val translationSettings: Flow<TranslationSettings>

    /** APK transfers allowed to run at once, shared by batches and module pages. */
    val maxConcurrentDownloads: Flow<Int>

    /** Weeks to keep exported APKs: 0, 1, 2, 4, or DownloadRetention.FOREVER. */
    val downloadRetentionWeeks: Flow<Int>

    /** Background update behaviour: off, notify only, or silent root install. */
    val updateMode: Flow<UpdateMode>

    /**
     * Hours between background checks: one of UpdateScheduler.INTERVAL_OPTIONS
     * or a custom value inside UpdateScheduler.MIN_INTERVAL_HOURS..MAX_INTERVAL_HOURS.
     */
    val checkIntervalHours: Flow<Int>

    /** Require an unmetered network for the background check. */
    val wifiOnly: Flow<Boolean>

    /** Remove the launcher entry; off until the user turns it on. */
    val hideLauncherIcon: Flow<Boolean>

    /** Where the Explore browse tab appears: off, replacing Repository, or added beside it. */
    val exploreMode: Flow<ExploreMode>

    /** Days a viewed module stays out of the Explore feed. */
    val exploreCooldownDays: Flow<Int>

    /**
     * Document tree URI of the folder APKs are exported to. Blank keeps the
     * default `Download/LSP_Store`.
     */
    val downloadLocation: Flow<String>

    /** Notification dedup state: update set already announced. Not user-facing. */
    val notifiedUpdateSignature: Flow<String>

    /** Epoch millis of the last completed or started background update cycle. Local-only. */
    val lastBackgroundCheckAt: Flow<Long>

    /** WebDAV connection and schedule, as the settings screen shows it. */
    val webDavSettings: Flow<WebDavSettings>

    /** Whether background sync is on; manual sync ignores it. */
    val webDavAutoSync: Flow<Boolean>

    /** Hours between background syncs, clamped to the WebDAV interval bounds. */
    val webDavIntervalHours: Flow<Int>

    /** Sync anchor, baseline, last outcome and pending conflict. */
    val webDavSyncState: Flow<WebDavSyncState>

    /** Encrypted app password; blank until the user saved one. */
    val webDavEncryptedPassword: Flow<String>

    suspend fun setRootInstall(enabled: Boolean)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setThemePalette(palette: ThemePalette)
    suspend fun setAmoled(enabled: Boolean)
    suspend fun setDynamicColor(enabled: Boolean)
    suspend fun setOnboardingComplete(complete: Boolean)
    suspend fun setTranslationSettings(settings: TranslationSettings)
    suspend fun setPreferredMirror(host: String)
    suspend fun setMaxConcurrentDownloads(count: Int)
    suspend fun setDownloadRetentionWeeks(weeks: Int)
    suspend fun setUpdateMode(mode: UpdateMode)
    suspend fun setCheckIntervalHours(hours: Int)
    suspend fun setWifiOnly(enabled: Boolean)
    suspend fun setHideLauncherIcon(hidden: Boolean)
    suspend fun setExploreMode(mode: ExploreMode)
    suspend fun setExploreCooldownDays(days: Int)
    suspend fun setDownloadLocation(treeUri: String)
    suspend fun setNotifiedUpdateSignature(signature: String)
    suspend fun setLastBackgroundCheckAt(timestampMillis: Long)

    /**
     * Stores the connection fields. A null [encryptedPassword] keeps the
     * existing ciphertext, so re-saving without retyping the password does not
     * erase it. [configLocalHash] is persisted only when
     * [configFingerprint] differs from the stored endpoint identity, and then
     * the baseline, conflict and status are cleared together.
     */
    suspend fun saveWebDavConfig(
        serverUrl: String,
        username: String,
        encryptedPassword: String?,
        configFingerprint: String,
        configLocalHash: String,
    )

    suspend fun setWebDavAutoSync(enabled: Boolean)
    suspend fun setWebDavIntervalHours(hours: Int)

    /** Writes only the runtime bookkeeping keys; the configuration stays put. */
    suspend fun setWebDavSyncState(state: WebDavSyncState)

    /** Whole settings payload for a WebDAV sync. */
    suspend fun backupSnapshot(): SettingsBackup

    /** Replaces every synchronized setting; Use cloud is the only caller. */
    suspend fun restoreBackup(backup: SettingsBackup)

    /**
     * Replaces the synchronized settings only while the current content still
     * hashes to [expectedHash]. A concurrent change returns false without
     * writing anything.
     */
    suspend fun restoreBackupIfUnchanged(backup: SettingsBackup, expectedHash: String): Boolean
}

class SettingsRepositoryImpl internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val readLegacyStarry: () -> Boolean,
    private val writeLegacyStarry: (Boolean) -> Unit,
) : SettingsRepository {

    constructor(context: Context) : this(
        dataStore = context.applicationContext.settingsDataStore,
        readLegacyStarry = {
            context.applicationContext
                .getSharedPreferences(LEGACY_STARRY_PREFS, Context.MODE_PRIVATE)
                .getBoolean(LEGACY_STARRY_KEY, false)
        },
        writeLegacyStarry = { starry ->
            context.applicationContext
                .getSharedPreferences(LEGACY_STARRY_PREFS, Context.MODE_PRIVATE)
                .edit { putBoolean(LEGACY_STARRY_KEY, starry) }
        },
    )

    private object Keys {
        val ROOT_INSTALL = booleanPreferencesKey("root_install")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THEME_PALETTE = stringPreferencesKey("theme_palette")
        val STARRY_THEME = booleanPreferencesKey("starry_theme")
        val AMOLED = booleanPreferencesKey("amoled")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val TRANSLATION_PROVIDER = stringPreferencesKey("translation_provider")
        val TRANSLATION_AUTO = booleanPreferencesKey("translation_auto")
        val DEEPL_KEY = stringPreferencesKey("deepl_key")
        val LIBRE_URL = stringPreferencesKey("libre_url")
        val LIBRE_KEY = stringPreferencesKey("libre_key")
        val MICROSOFT_KEY = stringPreferencesKey("microsoft_key")
        val MICROSOFT_REGION = stringPreferencesKey("microsoft_region")
        val PREFERRED_MIRROR = stringPreferencesKey("preferred_mirror")
        val MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        val DOWNLOAD_RETENTION_WEEKS = intPreferencesKey("download_retention_weeks")
        val BACKGROUND_CHECK = booleanPreferencesKey("background_check_enabled")
        val CHECK_INTERVAL_HOURS = intPreferencesKey("check_interval_hours")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val AUTO_UPDATE_ROOT = booleanPreferencesKey("auto_update_root")
        val HIDE_LAUNCHER_ICON = booleanPreferencesKey("hide_launcher_icon")
        val EXPLORE_ENABLED = booleanPreferencesKey("explore_enabled")
        val EXPLORE_MODE = stringPreferencesKey("explore_mode")
        val EXPLORE_COOLDOWN_DAYS = intPreferencesKey("explore_cooldown_days")
        val DOWNLOAD_LOCATION = stringPreferencesKey("download_location")
        val NOTIFIED_UPDATE_SIGNATURE = stringPreferencesKey("notified_update_signature")
        val LAST_BACKGROUND_CHECK_AT = longPreferencesKey("last_background_check_at")

        val WEBDAV_SERVER_URL = stringPreferencesKey("webdav_server_url")
        val WEBDAV_USERNAME = stringPreferencesKey("webdav_username")
        val WEBDAV_ENCRYPTED_PASSWORD = stringPreferencesKey("webdav_encrypted_password")
        val WEBDAV_AUTO_SYNC = booleanPreferencesKey("webdav_auto_sync")
        val WEBDAV_INTERVAL_HOURS = intPreferencesKey("webdav_interval_hours")
        val WEBDAV_CONFIG_FINGERPRINT = stringPreferencesKey("webdav_config_fingerprint")
        val WEBDAV_CONFIG_LOCAL_HASH = stringPreferencesKey("webdav_config_local_hash")
        val WEBDAV_BASELINE_HASH = stringPreferencesKey("webdav_baseline_hash")
        val WEBDAV_LAST_SUCCESS_AT = longPreferencesKey("webdav_last_success_at")
        val WEBDAV_LAST_ERROR = stringPreferencesKey("webdav_last_error")
        val WEBDAV_CONFLICT_PENDING = booleanPreferencesKey("webdav_conflict_pending")
    }

    override val rootInstall: Flow<Boolean> = dataStore.data
        .map { it[Keys.ROOT_INSTALL] ?: false }
        .distinctUntilChanged()

    override val themeMode: Flow<ThemeMode> = dataStore.data
        .map { prefs -> ThemeMode.entries.firstOrNull { it.name == prefs[Keys.THEME_MODE] } ?: ThemeMode.SYSTEM }
        .distinctUntilChanged()

    override val themePalette: Flow<ThemePalette> = dataStore.data
        .map(::readThemePalette)
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    override val amoled: Flow<Boolean> = dataStore.data
        .map { it[Keys.AMOLED] ?: true }
        .distinctUntilChanged()

    override val dynamicColor: Flow<Boolean> = dataStore.data
        .map { it[Keys.DYNAMIC_COLOR] ?: false }
        .distinctUntilChanged()

    override val onboardingComplete: Flow<Boolean> = dataStore.data
        .map { it[Keys.ONBOARDING_DONE] ?: false }
        .distinctUntilChanged()

    override val preferredMirror: Flow<String> = dataStore.data
        .map { it[Keys.PREFERRED_MIRROR] ?: "" }
        .distinctUntilChanged()

    override val maxConcurrentDownloads: Flow<Int> = dataStore.data
        .map { prefs ->
            (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: DownloadSlots.DEFAULT_LIMIT)
                .coerceIn(1, DownloadSlots.MAX_LIMIT)
        }
        .distinctUntilChanged()

    override val updateMode: Flow<UpdateMode> = dataStore.data
        .map(::readUpdateMode)
        .distinctUntilChanged()

    override val downloadRetentionWeeks: Flow<Int> = dataStore.data
        .map { DownloadRetention.normalize(it[Keys.DOWNLOAD_RETENTION_WEEKS] ?: DownloadRetention.DEFAULT_WEEKS) }
        .distinctUntilChanged()

    override val checkIntervalHours: Flow<Int> = dataStore.data
        .map {
            (it[Keys.CHECK_INTERVAL_HOURS] ?: UpdateScheduler.DEFAULT_INTERVAL_HOURS)
                .coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        }
        .distinctUntilChanged()

    override val wifiOnly: Flow<Boolean> = dataStore.data
        .map { it[Keys.WIFI_ONLY] ?: false }
        .distinctUntilChanged()

    override val hideLauncherIcon: Flow<Boolean> = dataStore.data
        .map { it[Keys.HIDE_LAUNCHER_ICON] ?: false }
        .distinctUntilChanged()

    override val exploreMode: Flow<ExploreMode> = dataStore.data
        .map(::readExploreMode)
        .distinctUntilChanged()

    override val exploreCooldownDays: Flow<Int> = dataStore.data
        .map { ExploreCooldown.normalize(it[Keys.EXPLORE_COOLDOWN_DAYS] ?: ExploreCooldown.DEFAULT_DAYS) }
        .distinctUntilChanged()

    override val downloadLocation: Flow<String> = dataStore.data
        .map { it[Keys.DOWNLOAD_LOCATION].orEmpty() }
        .distinctUntilChanged()

    override val notifiedUpdateSignature: Flow<String> = dataStore.data
        .map { it[Keys.NOTIFIED_UPDATE_SIGNATURE] ?: "" }
        .distinctUntilChanged()

    override val lastBackgroundCheckAt: Flow<Long> = dataStore.data
        .map { it[Keys.LAST_BACKGROUND_CHECK_AT] ?: 0L }
        .distinctUntilChanged()

    override val webDavSettings: Flow<WebDavSettings> = dataStore.data
        .map { prefs ->
            WebDavSettings(
                serverUrl = prefs[Keys.WEBDAV_SERVER_URL].orEmpty(),
                username = prefs[Keys.WEBDAV_USERNAME].orEmpty(),
                hasPassword = prefs[Keys.WEBDAV_ENCRYPTED_PASSWORD].orEmpty().isNotBlank(),
                autoSync = prefs[Keys.WEBDAV_AUTO_SYNC] ?: true,
                intervalHours = webDavInterval(prefs),
            )
        }
        .distinctUntilChanged()

    override val webDavAutoSync: Flow<Boolean> = dataStore.data
        .map { it[Keys.WEBDAV_AUTO_SYNC] ?: true }
        .distinctUntilChanged()

    override val webDavIntervalHours: Flow<Int> = dataStore.data
        .map(::webDavInterval)
        .distinctUntilChanged()

    override val webDavSyncState: Flow<WebDavSyncState> = dataStore.data
        .map(::readWebDavSyncState)
        .distinctUntilChanged()

    override val webDavEncryptedPassword: Flow<String> = dataStore.data
        .map { it[Keys.WEBDAV_ENCRYPTED_PASSWORD].orEmpty() }
        .distinctUntilChanged()

    override val translationSettings: Flow<TranslationSettings> = dataStore.data
        .map(::readTranslation)
        .distinctUntilChanged()

    override suspend fun setRootInstall(enabled: Boolean) {
        dataStore.edit { it[Keys.ROOT_INSTALL] = enabled }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setThemePalette(palette: ThemePalette) {
        dataStore.edit {
            it[Keys.THEME_PALETTE] = palette.name
            it.remove(Keys.STARRY_THEME)
        }
        syncLegacyStarryPref(palette)
    }

    override suspend fun setAmoled(enabled: Boolean) {
        dataStore.edit { it[Keys.AMOLED] = enabled }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    override suspend fun setOnboardingComplete(complete: Boolean) {
        dataStore.edit { it[Keys.ONBOARDING_DONE] = complete }
    }

    override suspend fun setTranslationSettings(settings: TranslationSettings) {
        dataStore.edit {
            it[Keys.TRANSLATION_PROVIDER] = settings.provider.name
            it[Keys.TRANSLATION_AUTO] = settings.autoTranslate
            it[Keys.DEEPL_KEY] = settings.deeplKey.trim()
            it[Keys.LIBRE_URL] = settings.libreUrl.trim()
            it[Keys.LIBRE_KEY] = settings.libreKey.trim()
            it[Keys.MICROSOFT_KEY] = settings.microsoftKey.trim()
            it[Keys.MICROSOFT_REGION] = settings.microsoftRegion.trim()
        }
    }

    override suspend fun setPreferredMirror(host: String) {
        dataStore.edit { it[Keys.PREFERRED_MIRROR] = host }
    }

    override suspend fun setMaxConcurrentDownloads(count: Int) {
        dataStore.edit {
            it[Keys.MAX_CONCURRENT_DOWNLOADS] = count.coerceIn(1, DownloadSlots.MAX_LIMIT)
        }
    }

    override suspend fun setUpdateMode(mode: UpdateMode) {
        // Both legacy keys are written together so a stored pair always maps
        // back to exactly this mode.
        dataStore.edit {
            it[Keys.BACKGROUND_CHECK] = mode.backgroundCheck
            it[Keys.AUTO_UPDATE_ROOT] = mode.autoUpdateRoot
        }
    }

    override suspend fun setDownloadRetentionWeeks(weeks: Int) {
        dataStore.edit {
            it[Keys.DOWNLOAD_RETENTION_WEEKS] = DownloadRetention.normalize(weeks)
        }
    }

    override suspend fun setCheckIntervalHours(hours: Int) {
        dataStore.edit {
            it[Keys.CHECK_INTERVAL_HOURS] =
                hours.coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        }
    }

    override suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    override suspend fun setHideLauncherIcon(hidden: Boolean) {
        dataStore.edit { it[Keys.HIDE_LAUNCHER_ICON] = hidden }
    }

    override suspend fun setExploreMode(mode: ExploreMode) {
        dataStore.edit {
            it[Keys.EXPLORE_MODE] = mode.name
            it.remove(Keys.EXPLORE_ENABLED)
        }
    }

    override suspend fun setExploreCooldownDays(days: Int) {
        dataStore.edit {
            it[Keys.EXPLORE_COOLDOWN_DAYS] = ExploreCooldown.normalize(days)
        }
    }

    override suspend fun setDownloadLocation(treeUri: String) {
        dataStore.edit { it[Keys.DOWNLOAD_LOCATION] = treeUri }
    }

    override suspend fun setNotifiedUpdateSignature(signature: String) {
        dataStore.edit { it[Keys.NOTIFIED_UPDATE_SIGNATURE] = signature }
    }

    override suspend fun setLastBackgroundCheckAt(timestampMillis: Long) {
        dataStore.edit { it[Keys.LAST_BACKGROUND_CHECK_AT] = timestampMillis }
    }

    override suspend fun saveWebDavConfig(
        serverUrl: String,
        username: String,
        encryptedPassword: String?,
        configFingerprint: String,
        configLocalHash: String,
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.WEBDAV_SERVER_URL] = serverUrl
            prefs[Keys.WEBDAV_USERNAME] = username
            if (encryptedPassword != null) {
                prefs[Keys.WEBDAV_ENCRYPTED_PASSWORD] = encryptedPassword
            }
            val previous = prefs[Keys.WEBDAV_CONFIG_FINGERPRINT].orEmpty()
            prefs[Keys.WEBDAV_CONFIG_FINGERPRINT] = configFingerprint
            // A password-only edit keeps the fingerprint, so the anchor and the
            // baseline survive it. A different endpoint starts from scratch.
            if (previous != configFingerprint) {
                prefs[Keys.WEBDAV_CONFIG_LOCAL_HASH] = configLocalHash
                prefs[Keys.WEBDAV_BASELINE_HASH] = ""
                prefs[Keys.WEBDAV_CONFLICT_PENDING] = false
                prefs[Keys.WEBDAV_LAST_ERROR] = ""
                prefs[Keys.WEBDAV_LAST_SUCCESS_AT] = 0L
            }
        }
    }

    override suspend fun setWebDavAutoSync(enabled: Boolean) {
        dataStore.edit { it[Keys.WEBDAV_AUTO_SYNC] = enabled }
    }

    override suspend fun setWebDavIntervalHours(hours: Int) {
        dataStore.edit {
            it[Keys.WEBDAV_INTERVAL_HOURS] = hours.coerceIn(
                WebDavSettings.MIN_INTERVAL_HOURS,
                WebDavSettings.MAX_INTERVAL_HOURS,
            )
        }
    }

    override suspend fun setWebDavSyncState(state: WebDavSyncState) {
        dataStore.edit { prefs ->
            prefs[Keys.WEBDAV_BASELINE_HASH] = state.baselineHash
            prefs[Keys.WEBDAV_LAST_SUCCESS_AT] = state.lastSuccessAt
            prefs[Keys.WEBDAV_LAST_ERROR] = state.lastError
            prefs[Keys.WEBDAV_CONFLICT_PENDING] = state.conflictPending
        }
    }

    override suspend fun backupSnapshot(): SettingsBackup = withContext(Dispatchers.IO) {
        readSettingsBackup(dataStore.data.first())
    }

    override suspend fun restoreBackup(backup: SettingsBackup) {
        val normalized = backup.normalized()
        dataStore.edit { writeSettingsBackup(it, normalized) }
        syncLegacyStarryPref(normalized.themePalette)
    }

    override suspend fun restoreBackupIfUnchanged(
        backup: SettingsBackup,
        expectedHash: String,
    ): Boolean {
        val normalized = backup.normalized()
        var applied = false
        dataStore.edit { prefs ->
            if (WebDavBackup.settingsHash(readSettingsBackup(prefs)) != expectedHash) {
                return@edit
            }
            writeSettingsBackup(prefs, normalized)
            applied = true
        }
        if (applied) syncLegacyStarryPref(normalized.themePalette)
        return applied
    }

    private suspend fun syncLegacyStarryPref(palette: ThemePalette) {
        withContext(Dispatchers.IO) {
            writeLegacyStarry(palette == ThemePalette.STARRY)
        }
    }

    private fun readThemePalette(prefs: Preferences): ThemePalette {
        val stored = prefs[Keys.THEME_PALETTE]
        if (stored != null) {
            return ThemePalette.entries.firstOrNull { it.name == stored } ?: ThemePalette.TEAL
        }
        val legacyStarry = prefs[Keys.STARRY_THEME] ?: readLegacyStarry()
        return if (legacyStarry) ThemePalette.STARRY else ThemePalette.TEAL
    }

    private fun readUpdateMode(prefs: Preferences): UpdateMode = UpdateMode.fromStored(
        rootInstall = prefs[Keys.ROOT_INSTALL] ?: false,
        backgroundCheck = prefs[Keys.BACKGROUND_CHECK] ?: false,
        autoUpdateRoot = prefs[Keys.AUTO_UPDATE_ROOT] ?: false,
    )

    private fun readExploreMode(prefs: Preferences): ExploreMode {
        val raw = prefs[Keys.EXPLORE_MODE]
        if (raw != null) {
            return ExploreMode.entries.firstOrNull { it.name == raw } ?: ExploreMode.OFF
        }
        return if (prefs[Keys.EXPLORE_ENABLED] == true) ExploreMode.ADD_TAB else ExploreMode.OFF
    }

    private fun webDavInterval(prefs: Preferences): Int =
        (prefs[Keys.WEBDAV_INTERVAL_HOURS] ?: WebDavSettings.DEFAULT_INTERVAL_HOURS)
            .coerceIn(WebDavSettings.MIN_INTERVAL_HOURS, WebDavSettings.MAX_INTERVAL_HOURS)

    private fun readWebDavSyncState(prefs: Preferences): WebDavSyncState = WebDavSyncState(
        configFingerprint = prefs[Keys.WEBDAV_CONFIG_FINGERPRINT].orEmpty(),
        configLocalHash = prefs[Keys.WEBDAV_CONFIG_LOCAL_HASH].orEmpty(),
        baselineHash = prefs[Keys.WEBDAV_BASELINE_HASH].orEmpty(),
        lastSuccessAt = prefs[Keys.WEBDAV_LAST_SUCCESS_AT] ?: 0L,
        lastError = prefs[Keys.WEBDAV_LAST_ERROR].orEmpty(),
        conflictPending = prefs[Keys.WEBDAV_CONFLICT_PENDING] ?: false,
    )

    private fun readTranslation(prefs: Preferences): TranslationSettings = TranslationSettings(
        provider = TranslationProvider.entries
            .firstOrNull { it.name == prefs[Keys.TRANSLATION_PROVIDER] }
            ?: TranslationProvider.GOOGLE,
        autoTranslate = prefs[Keys.TRANSLATION_AUTO] ?: false,
        deeplKey = prefs[Keys.DEEPL_KEY] ?: "",
        libreUrl = prefs[Keys.LIBRE_URL] ?: "",
        libreKey = prefs[Keys.LIBRE_KEY] ?: "",
        microsoftKey = prefs[Keys.MICROSOFT_KEY] ?: "",
        microsoftRegion = prefs[Keys.MICROSOFT_REGION] ?: "",
    )

    /**
     * Reads one settings payload with every value normalized the same way the
     * repository flows normalize it, so the guarded hash and the value written
     * on a download describe the same state.
     */
    private fun readSettingsBackup(prefs: Preferences): SettingsBackup {
        val rootInstall = prefs[Keys.ROOT_INSTALL] ?: false
        val updateMode = readUpdateMode(prefs)
        return SettingsBackup(
            onboardingComplete = prefs[Keys.ONBOARDING_DONE] ?: false,
            rootInstall = rootInstall,
            themeMode = ThemeMode.entries
                .firstOrNull { it.name == prefs[Keys.THEME_MODE] }
                ?: ThemeMode.SYSTEM,
            themePalette = readThemePalette(prefs),
            amoled = prefs[Keys.AMOLED] ?: true,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            preferredMirror = prefs[Keys.PREFERRED_MIRROR].orEmpty(),
            translation = readTranslation(prefs),
            maxConcurrentDownloads = prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: DownloadSlots.DEFAULT_LIMIT,
            downloadRetentionWeeks = prefs[Keys.DOWNLOAD_RETENTION_WEEKS] ?: DownloadRetention.DEFAULT_WEEKS,
            backgroundCheck = updateMode.backgroundCheck,
            checkIntervalHours = prefs[Keys.CHECK_INTERVAL_HOURS] ?: UpdateScheduler.DEFAULT_INTERVAL_HOURS,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoUpdateRoot = updateMode.autoUpdateRoot,
            hideLauncherIcon = prefs[Keys.HIDE_LAUNCHER_ICON] ?: false,
            exploreMode = readExploreMode(prefs),
            exploreCooldownDays = prefs[Keys.EXPLORE_COOLDOWN_DAYS] ?: ExploreCooldown.DEFAULT_DAYS,
        ).normalized()
    }

    /**
     * Writes exactly the synchronized settings and leaves excluded keys alone:
     * the download location and its grant, the notification signature and every
     * `webdav_*` preference stay on this device. Caller passes a normalized backup.
     */
    private fun writeSettingsBackup(prefs: MutablePreferences, backup: SettingsBackup) {
        prefs[Keys.ONBOARDING_DONE] = backup.onboardingComplete
        prefs[Keys.ROOT_INSTALL] = backup.rootInstall
        prefs[Keys.THEME_MODE] = backup.themeMode.name
        prefs[Keys.THEME_PALETTE] = backup.themePalette.name
        prefs.remove(Keys.STARRY_THEME)
        prefs[Keys.AMOLED] = backup.amoled
        prefs[Keys.DYNAMIC_COLOR] = backup.dynamicColor
        prefs[Keys.PREFERRED_MIRROR] = backup.preferredMirror
        prefs[Keys.TRANSLATION_PROVIDER] = backup.translation.provider.name
        prefs[Keys.TRANSLATION_AUTO] = backup.translation.autoTranslate
        prefs[Keys.DEEPL_KEY] = backup.translation.deeplKey
        prefs[Keys.LIBRE_URL] = backup.translation.libreUrl
        prefs[Keys.LIBRE_KEY] = backup.translation.libreKey
        prefs[Keys.MICROSOFT_KEY] = backup.translation.microsoftKey
        prefs[Keys.MICROSOFT_REGION] = backup.translation.microsoftRegion
        prefs[Keys.MAX_CONCURRENT_DOWNLOADS] = backup.maxConcurrentDownloads
        prefs[Keys.DOWNLOAD_RETENTION_WEEKS] = backup.downloadRetentionWeeks
        prefs[Keys.BACKGROUND_CHECK] = backup.backgroundCheck
        prefs[Keys.CHECK_INTERVAL_HOURS] = backup.checkIntervalHours
        prefs[Keys.WIFI_ONLY] = backup.wifiOnly
        prefs[Keys.AUTO_UPDATE_ROOT] = backup.autoUpdateRoot
        prefs[Keys.HIDE_LAUNCHER_ICON] = backup.hideLauncherIcon
        prefs[Keys.EXPLORE_MODE] = backup.exploreMode.name
        prefs.remove(Keys.EXPLORE_ENABLED)
        prefs[Keys.EXPLORE_COOLDOWN_DAYS] = backup.exploreCooldownDays
    }

    private companion object {
        const val LEGACY_STARRY_PREFS = "starry_ui"
        const val LEGACY_STARRY_KEY = "starry_backdrop"
    }
}
