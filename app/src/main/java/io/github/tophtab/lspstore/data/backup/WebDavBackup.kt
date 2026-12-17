package io.github.tophtab.lspstore.data.backup

import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.domain.model.ExploreCooldown
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.domain.model.ThemeMode
import io.github.tophtab.lspstore.domain.model.ThemePalette
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.domain.model.UpdateMode
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The WebDAV payload: the portable library plus the user settings that are safe
 * to move between devices.
 *
 * Unlike [LibraryBackup] this snapshot also carries preferences, because the
 * translation provider and its API keys are the point of syncing. It still
 * excludes everything that is device-specific or that describes the sync itself:
 * the download-location tree URI and its grant, the notification dedup
 * signature, all `webdav_*` preferences and the sync metadata. The document
 * travels over HTTPS only; at rest on the server the translation keys are
 * readable JSON.
 *
 * Fields only ever get added. Unknown keys are ignored and [schemaVersion] gates
 * documents this build cannot interpret.
 */
@Serializable
data class WebDavBackup(
    val schemaVersion: Int = 0,
    val exportedAt: Long = 0L,
    val library: LibraryBackup,
    val settings: SettingsBackup,
) {

    /** Canonical fingerprint of the content, independent of write timestamps. */
    fun contentHash(): String = contentHash(this)

    companion object {
        const val SCHEMA_VERSION = 1
        const val MIN_SCHEMA_VERSION = 1

        /** Upper bound for one downloaded document, checked before decoding. */
        const val MAX_BODY_BYTES = 4 * 1024 * 1024

        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun encode(backup: WebDavBackup): String = json.encodeToString(serializer(), backup)

        fun decode(text: String): WebDavBackup {
            val backup = try {
                json.decodeFromString(serializer(), text)
            } catch (error: Exception) {
                throw LibraryBackupException(LibraryBackupException.Problem.MALFORMED, error)
            }
            when {
                backup.schemaVersion > SCHEMA_VERSION ->
                    throw LibraryBackupException(LibraryBackupException.Problem.UNSUPPORTED_VERSION)
                backup.schemaVersion < MIN_SCHEMA_VERSION ->
                    throw LibraryBackupException(LibraryBackupException.Problem.MALFORMED)
            }
            return backup
        }

        /**
         * Hash of the whole document. Both timestamps are normalized away, and
         * the library is reduced to its portable form, so two devices that hold
         * the same content produce the same fingerprint even though each stores
         * its own confirmation records.
         */
        fun contentHash(backup: WebDavBackup): String = sha256(
            encode(
                backup.copy(
                    exportedAt = 0L,
                    library = backup.library.portable().copy(exportedAt = 0L),
                    settings = backup.settings.normalized(),
                ),
            ),
        )

        /** Canonical hash of one library payload, used to guard a download. */
        fun libraryHash(backup: LibraryBackup): String =
            sha256(LibraryBackup.encode(backup.portable().copy(exportedAt = 0L)))

        /** Canonical hash of one settings payload, used to guard a download. */
        fun settingsHash(backup: SettingsBackup): String =
            sha256(json.encodeToString(SettingsBackup.serializer(), backup.normalized()))

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

/**
 * User preferences carried through WebDAV. Every field default matches the
 * repository default, so a document written by a build that predates a field
 * restores the same value the repository would report.
 *
 * Deliberately absent: [io.github.tophtab.lspstore.data.repository.SettingsRepository.downloadLocation],
 * [io.github.tophtab.lspstore.data.repository.SettingsRepository.notifiedUpdateSignature]
 * and every WebDAV preference.
 */
@Serializable
data class SettingsBackup(
    val onboardingComplete: Boolean = false,
    val rootInstall: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val themePalette: ThemePalette = ThemePalette.TEAL,
    val amoled: Boolean = true,
    val dynamicColor: Boolean = false,
    val preferredMirror: String = "",
    val translation: TranslationSettings = TranslationSettings(),
    val maxConcurrentDownloads: Int = DownloadSlots.DEFAULT_LIMIT,
    val downloadRetentionWeeks: Int = DownloadRetention.DEFAULT_WEEKS,
    val backgroundCheck: Boolean = false,
    val checkIntervalHours: Int = UpdateScheduler.DEFAULT_INTERVAL_HOURS,
    val wifiOnly: Boolean = false,
    val autoUpdateRoot: Boolean = false,
    val hideLauncherIcon: Boolean = false,
    val exploreMode: ExploreMode = ExploreMode.OFF,
    val exploreCooldownDays: Int = ExploreCooldown.DEFAULT_DAYS,
) {
    /**
     * The document keeps the two legacy booleans so older builds still read it;
     * this is the only interpretation of the pair. Not serialized.
     */
    val updateMode: UpdateMode
        get() = UpdateMode.fromStored(rootInstall, backgroundCheck, autoUpdateRoot)

    /** Matches the normalization performed when persisting to DataStore. */
    fun normalized(): SettingsBackup {
        val mode = updateMode
        return copy(
            translation = translation.copy(
                deeplKey = translation.deeplKey.trim(),
                libreUrl = translation.libreUrl.trim(),
                libreKey = translation.libreKey.trim(),
                microsoftKey = translation.microsoftKey.trim(),
                microsoftRegion = translation.microsoftRegion.trim(),
            ),
            maxConcurrentDownloads = maxConcurrentDownloads.coerceIn(1, DownloadSlots.MAX_LIMIT),
            downloadRetentionWeeks = DownloadRetention.normalize(downloadRetentionWeeks),
            backgroundCheck = mode.backgroundCheck,
            checkIntervalHours = checkIntervalHours.coerceIn(
                UpdateScheduler.MIN_INTERVAL_HOURS,
                UpdateScheduler.MAX_INTERVAL_HOURS,
            ),
            autoUpdateRoot = mode.autoUpdateRoot,
            exploreCooldownDays = ExploreCooldown.normalize(exploreCooldownDays),
        )
    }
}
