package io.github.tophtab.lspstore.data.repository

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

class SettingsRepositoryImpl(private val context: Context) : SettingsRepository {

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

    override val rootInstall: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.ROOT_INSTALL] ?: false }

    private val legacyStarryPrefs by lazy {
        context.applicationContext.getSharedPreferences(LEGACY_STARRY_PREFS, Context.MODE_PRIVATE)
    }

    override val themeMode: Flow<ThemeMode> = context.settingsDataStore.data
        .map { prefs -> ThemeMode.entries.firstOrNull { it.name == prefs[Keys.THEME_MODE] } ?: ThemeMode.SYSTEM }

    override val themePalette: Flow<ThemePalette> = context.settingsDataStore.data
        .map(::readThemePalette)

    override val amoled: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.AMOLED] ?: true }

    override val dynamicColor: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.DYNAMIC_COLOR] ?: false }

    override val onboardingComplete: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.ONBOARDING_DONE] ?: false }

    override val preferredMirror: Flow<String> = context.settingsDataStore.data
        .map { it[Keys.PREFERRED_MIRROR] ?: "" }

    override val maxConcurrentDownloads: Flow<Int> = context.settingsDataStore.data
        .map { prefs ->
            (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: DownloadSlots.DEFAULT_LIMIT)
                .coerceIn(1, DownloadSlots.MAX_LIMIT)
        }

    override val updateMode: Flow<UpdateMode> = context.settingsDataStore.data
        .map(::readUpdateMode)

    override val downloadRetentionWeeks: Flow<Int> = context.settingsDataStore.data
        .map { DownloadRetention.normalize(it[Keys.DOWNLOAD_RETENTION_WEEKS] ?: DownloadRetention.DEFAULT_WEEKS) }

    override val checkIntervalHours: Flow<Int> = context.settingsDataStore.data
        .map {
            (it[Keys.CHECK_INTERVAL_HOURS] ?: UpdateScheduler.DEFAULT_INTERVAL_HOURS)
                .coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        }

    override val wifiOnly: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.WIFI_ONLY] ?: false }

    override val hideLauncherIcon: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.HIDE_LAUNCHER_ICON] ?: false }

    override val exploreMode: Flow<ExploreMode> = context.settingsDataStore.data
        .map(::readExploreMode)

    override val exploreCooldownDays: Flow<Int> = context.settingsDataStore.data
        .map { ExploreCooldown.normalize(it[Keys.EXPLORE_COOLDOWN_DAYS] ?: ExploreCooldown.DEFAULT_DAYS) }

    override val downloadLocation: Flow<String> = context.settingsDataStore.data
        .map { it[Keys.DOWNLOAD_LOCATION].orEmpty() }

    override val notifiedUpdateSignature: Flow<String> = context.settingsDataStore.data
        .map { it[Keys.NOTIFIED_UPDATE_SIGNATURE] ?: "" }

    override val lastBackgroundCheckAt: Flow<Long> = context.settingsDataStore.data
        .map { it[Keys.LAST_BACKGROUND_CHECK_AT] ?: 0L }

    override val webDavSettings: Flow<WebDavSettings> = context.settingsDataStore.data.map { prefs ->
        WebDavSettings(
            serverUrl = prefs[Keys.WEBDAV_SERVER_URL].orEmpty(),
            username = prefs[Keys.WEBDAV_USERNAME].orEmpty(),
            hasPassword = prefs[Keys.WEBDAV_ENCRYPTED_PASSWORD].orEmpty().isNotBlank(),
            autoSync = prefs[Keys.WEBDAV_AUTO_SYNC] ?: true,
            intervalHours = webDavInterval(prefs),
        )
    }

    override val webDavAutoSync: Flow<Boolean> = context.settingsDataStore.data
        .map { it[Keys.WEBDAV_AUTO_SYNC] ?: true }

    override val webDavIntervalHours: Flow<Int> = context.settingsDataStore.data
        .map(::webDavInterval)

    override val webDavSyncState: Flow<WebDavSyncState> = context.settingsDataStore.data
        .map(::readWebDavSyncState)

    override val webDavEncryptedPassword: Flow<String> = context.settingsDataStore.data
        .map { it[Keys.WEBDAV_ENCRYPTED_PASSWORD].orEmpty() }

    override val translationSettings: Flow<TranslationSettings> = context.settingsDataStore.data.map(::readTranslation)

    override suspend fun setRootInstall(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ROOT_INSTALL] = enabled }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setThemePalette(palette: ThemePalette) {
        context.settingsDataStore.edit {
            it[Keys.THEME_PALETTE] = palette.name
            it.remove(Keys.STARRY_THEME)
        }
        legacyStarryPrefs.edit().putBoolean(LEGACY_STARRY_KEY, palette == ThemePalette.STARRY).apply()
    }

    override suspend fun setAmoled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AMOLED] = enabled }
    }

    override suspend fun setDynamicColor(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    override suspend fun setOnboardingComplete(complete: Boolean) {
        context.settingsDataStore.edit { it[Keys.ONBOARDING_DONE] = complete }
    }

    override suspend fun setTranslationSettings(settings: TranslationSettings) {
        context.settingsDataStore.edit {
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
        context.settingsDataStore.edit { it[Keys.PREFERRED_MIRROR] = host }
    }

    override suspend fun setMaxConcurrentDownloads(count: Int) {
        context.settingsDataStore.edit {
            it[Keys.MAX_CONCURRENT_DOWNLOADS] = count.coerceIn(1, DownloadSlots.MAX_LIMIT)
        }
    }

    override suspend fun setUpdateMode(mode: UpdateMode) {
        // Both legacy keys are written together so a stored pair always maps
        // back to exactly this mode.
        context.settingsDataStore.edit {
            it[Keys.BACKGROUND_CHECK] = mode.backgroundCheck
            it[Keys.AUTO_UPDATE_ROOT] = mode.autoUpdateRoot
        }
    }

    override suspend fun setDownloadRetentionWeeks(weeks: Int) {
        context.settingsDataStore.edit {
            it[Keys.DOWNLOAD_RETENTION_WEEKS] = DownloadRetention.normalize(weeks)
        }
    }

    override suspend fun setCheckIntervalHours(hours: Int) {
        context.settingsDataStore.edit {
            it[Keys.CHECK_INTERVAL_HOURS] =
                hours.coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        }
    }

    override suspend fun setWifiOnly(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    override suspend fun setHideLauncherIcon(hidden: Boolean) {
        context.settingsDataStore.edit { it[Keys.HIDE_LAUNCHER_ICON] = hidden }
    }

    override suspend fun setExploreMode(mode: ExploreMode) {
        context.settingsDataStore.edit {
            it[Keys.EXPLORE_MODE] = mode.name
            it.remove(Keys.EXPLORE_ENABLED)
        }
    }

    override suspend fun setExploreCooldownDays(days: Int) {
        context.settingsDataStore.edit {
            it[Keys.EXPLORE_COOLDOWN_DAYS] = ExploreCooldown.normalize(days)
        }
    }

    override suspend fun setDownloadLocation(treeUri: String) {
        context.settingsDataStore.edit { it[Keys.DOWNLOAD_LOCATION] = treeUri }
    }

    override suspend fun setNotifiedUpdateSignature(signature: String) {
        context.settingsDataStore.edit { it[Keys.NOTIFIED_UPDATE_SIGNATURE] = signature }
    }

    override suspend fun setLastBackgroundCheckAt(timestampMillis: Long) {
        context.settingsDataStore.edit { it[Keys.LAST_BACKGROUND_CHECK_AT] = timestampMillis }
    }

    override suspend fun saveWebDavConfig(
        serverUrl: String,
        username: String,
        encryptedPassword: String?,
        configFingerprint: String,
        configLocalHash: String,
    ) {
        context.settingsDataStore.edit { prefs ->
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
        context.settingsDataStore.edit { it[Keys.WEBDAV_AUTO_SYNC] = enabled }
    }

    override suspend fun setWebDavIntervalHours(hours: Int) {
        context.settingsDataStore.edit {
            it[Keys.WEBDAV_INTERVAL_HOURS] = hours.coerceIn(
                WebDavSettings.MIN_INTERVAL_HOURS,
                WebDavSettings.MAX_INTERVAL_HOURS,
            )
        }
    }

    override suspend fun setWebDavSyncState(state: WebDavSyncState) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.WEBDAV_BASELINE_HASH] = state.baselineHash
            prefs[Keys.WEBDAV_LAST_SUCCESS_AT] = state.lastSuccessAt
            prefs[Keys.WEBDAV_LAST_ERROR] = state.lastError
            prefs[Keys.WEBDAV_CONFLICT_PENDING] = state.conflictPending
        }
    }

    override suspend fun backupSnapshot(): SettingsBackup =
        readSettingsBackup(context.settingsDataStore.data.first())

    override suspend fun restoreBackup(backup: SettingsBackup) {
        context.settingsDataStore.edit { writeSettingsBackup(it, backup) }
    }

    override suspend fun restoreBackupIfUnchanged(
        backup: SettingsBackup,
        expectedHash: String,
    ): Boolean {
        var applied = false
        context.settingsDataStore.edit { prefs ->
            if (WebDavBackup.settingsHash(readSettingsBackup(prefs)) != expectedHash) {
                return@edit
            }
            writeSettingsBackup(prefs, backup)
            applied = true
        }
        return applied
    }

    private fun readThemePalette(prefs: Preferences): ThemePalette {
        val stored = prefs[Keys.THEME_PALETTE]
        if (stored != null) {
            return ThemePalette.entries.firstOrNull { it.name == stored } ?: ThemePalette.TEAL
        }
        val legacyStarry = prefs[Keys.STARRY_THEME] ?: legacyStarryPrefs.getBoolean(LEGACY_STARRY_KEY, false)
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
        // The document keeps the two legacy booleans, but they are written from
        // the one mode, so an old "auto install, check off" pair is repaired.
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
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: DownloadSlots.DEFAULT_LIMIT)
                .coerceIn(1, DownloadSlots.MAX_LIMIT),
            downloadRetentionWeeks = DownloadRetention.normalize(
                prefs[Keys.DOWNLOAD_RETENTION_WEEKS] ?: DownloadRetention.DEFAULT_WEEKS,
            ),
            backgroundCheck = updateMode.backgroundCheck,
            checkIntervalHours = (prefs[Keys.CHECK_INTERVAL_HOURS] ?: UpdateScheduler.DEFAULT_INTERVAL_HOURS)
                .coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
            autoUpdateRoot = updateMode.autoUpdateRoot,
            hideLauncherIcon = prefs[Keys.HIDE_LAUNCHER_ICON] ?: false,
            exploreMode = readExploreMode(prefs),
            exploreCooldownDays = ExploreCooldown.normalize(
                prefs[Keys.EXPLORE_COOLDOWN_DAYS] ?: ExploreCooldown.DEFAULT_DAYS,
            ),
        )
    }

    /**
     * Writes exactly the synchronized settings and leaves excluded keys alone:
     * the download location and its grant, the notification signature and every
     * `webdav_*` preference stay on this device.
     */
    private fun writeSettingsBackup(prefs: MutablePreferences, backup: SettingsBackup) {
        val rootInstall = backup.rootInstall
        val updateMode = backup.updateMode
        prefs[Keys.ONBOARDING_DONE] = backup.onboardingComplete
        prefs[Keys.ROOT_INSTALL] = rootInstall
        prefs[Keys.THEME_MODE] = backup.themeMode.name
        prefs[Keys.THEME_PALETTE] = backup.themePalette.name
        prefs.remove(Keys.STARRY_THEME)
        legacyStarryPrefs.edit().putBoolean(LEGACY_STARRY_KEY, backup.themePalette == ThemePalette.STARRY).apply()
        prefs[Keys.AMOLED] = backup.amoled
        prefs[Keys.DYNAMIC_COLOR] = backup.dynamicColor
        prefs[Keys.PREFERRED_MIRROR] = backup.preferredMirror
        prefs[Keys.TRANSLATION_PROVIDER] = backup.translation.provider.name
        prefs[Keys.TRANSLATION_AUTO] = backup.translation.autoTranslate
        prefs[Keys.DEEPL_KEY] = backup.translation.deeplKey.trim()
        prefs[Keys.LIBRE_URL] = backup.translation.libreUrl.trim()
        prefs[Keys.LIBRE_KEY] = backup.translation.libreKey.trim()
        prefs[Keys.MICROSOFT_KEY] = backup.translation.microsoftKey.trim()
        prefs[Keys.MICROSOFT_REGION] = backup.translation.microsoftRegion.trim()
        prefs[Keys.MAX_CONCURRENT_DOWNLOADS] =
            backup.maxConcurrentDownloads.coerceIn(1, DownloadSlots.MAX_LIMIT)
        prefs[Keys.DOWNLOAD_RETENTION_WEEKS] = DownloadRetention.normalize(backup.downloadRetentionWeeks)
        prefs[Keys.BACKGROUND_CHECK] = updateMode.backgroundCheck
        prefs[Keys.CHECK_INTERVAL_HOURS] =
            backup.checkIntervalHours.coerceIn(UpdateScheduler.MIN_INTERVAL_HOURS, UpdateScheduler.MAX_INTERVAL_HOURS)
        prefs[Keys.WIFI_ONLY] = backup.wifiOnly
        prefs[Keys.AUTO_UPDATE_ROOT] = updateMode.autoUpdateRoot
        prefs[Keys.HIDE_LAUNCHER_ICON] = backup.hideLauncherIcon
        prefs[Keys.EXPLORE_MODE] = backup.exploreMode.name
        prefs.remove(Keys.EXPLORE_ENABLED)
        prefs[Keys.EXPLORE_COOLDOWN_DAYS] = ExploreCooldown.normalize(backup.exploreCooldownDays)
    }

    private companion object {
        const val LEGACY_STARRY_PREFS = "starry_ui"
        const val LEGACY_STARRY_KEY = "starry_backdrop"
    }
}
