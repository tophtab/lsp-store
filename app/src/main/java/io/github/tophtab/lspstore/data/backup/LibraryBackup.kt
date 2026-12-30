package io.github.tophtab.lspstore.data.backup

import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val BACKUP_JSON =
    Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

internal fun <T> decodeBackup(
    serializer: KSerializer<T>,
    text: String,
    schemaVersion: (T) -> Int,
    minVersion: Int,
    maxVersion: Int,
): T {
    val backup =
        try {
            BACKUP_JSON.decodeFromString(serializer, text)
        } catch (error: Exception) {
            throw LibraryBackupException(LibraryBackupException.Problem.MALFORMED, error)
        }
    val version = schemaVersion(backup)
    when {
        version > maxVersion -> throw LibraryBackupException(LibraryBackupException.Problem.UNSUPPORTED_VERSION)
        version < minVersion -> throw LibraryBackupException(LibraryBackupException.Problem.MALFORMED)
    }
    return backup
}

/**
 * One JSON snapshot of the user library (everything in the `library` DataStore).
 *
 * Settings are deliberately absent: the translation API keys must never leave
 * the device in a file the user may copy to a cloud drive, so the backup covers
 * only favourites, ignored and skipped entries, links and variant choices.
 *
 * Fields only ever get added. [Json] ignores unknown keys, so a backup written
 * by a newer build still loads most of its content here, and [schemaVersion]
 * still gates files this build cannot interpret.
 */
@Serializable
data class LibraryBackup(
    val schemaVersion: Int = 0,
    val exportedAt: Long = 0L,
    val favourites: List<String> = emptyList(),
    val recentlyViewed: List<String> = emptyList(),
    /** package name -> raw skipped version ("versionCode-versionName") */
    val skippedUpdates: Map<String, String> = emptyMap(),
    val ignoredUpdates: List<String> = emptyList(),
    val ignoredModules: List<String> = emptyList(),
    /** Case-insensitive substrings hidden from every browsing list. */
    val ignoredKeywords: List<String> = emptyList(),
    val preReleaseModules: List<String> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    /** installed package name -> repository package name */
    val links: Map<String, String> = emptyMap(),
    /** repository package name -> install/variant state */
    val variantStates: Map<String, ModuleVariantState> = emptyMap(),
) {
    fun portable(): LibraryBackup =
        copy(
            favourites = sanitizeLines(favourites),
            recentlyViewed = sanitizeLines(recentlyViewed).take(RECENT_LIMIT),
            skippedUpdates = sanitizeMap(skippedUpdates, ':'),
            ignoredUpdates = sanitizeLines(ignoredUpdates),
            ignoredModules = sanitizeLines(ignoredModules),
            ignoredKeywords = sanitizeLines(ignoredKeywords),
            preReleaseModules = sanitizeLines(preReleaseModules),
            searchHistory = sanitizeLines(searchHistory).take(SEARCH_HISTORY_LIMIT),
            links = sanitizeMap(links, '='),
            variantStates =
                variantStates
                    .mapNotNull { (key, state) ->
                        val pref = state.migrated().explicitPreference ?: return@mapNotNull null
                        key to
                            ModuleVariantState(
                                status = ModuleVariantState.Status.TRUSTED,
                                explicitPreference = pref,
                                preferenceMigrated = true,
                            )
                    }.toMap(),
        )

    /**
     * Merges [incoming] under this snapshot. Lists become a union with the local
     * entries first; maps keep the local value on a key conflict. Nothing already
     * on the device is removed by a merge.
     */
    fun mergedWith(incoming: LibraryBackup): LibraryBackup =
        LibraryBackup(
            schemaVersion = SCHEMA_VERSION,
            exportedAt = incoming.exportedAt,
            favourites = mergeLists(favourites, incoming.favourites),
            recentlyViewed =
                mergeLists(recentlyViewed, incoming.recentlyViewed)
                    .take(RECENT_LIMIT),
            skippedUpdates = incoming.skippedUpdates + skippedUpdates,
            ignoredUpdates = mergeLists(ignoredUpdates, incoming.ignoredUpdates),
            ignoredModules = mergeLists(ignoredModules, incoming.ignoredModules),
            ignoredKeywords = mergeKeywords(ignoredKeywords, incoming.ignoredKeywords),
            preReleaseModules = mergeLists(preReleaseModules, incoming.preReleaseModules),
            searchHistory =
                mergeLists(searchHistory, incoming.searchHistory)
                    .take(SEARCH_HISTORY_LIMIT),
            links = incoming.links + links,
            variantStates =
                (incoming.variantStates.keys + variantStates.keys).associateWith { key ->
                    val localState = variantStates[key]
                    val incomingState = incoming.variantStates[key]
                    when {
                        localState == null -> {
                            incomingState!!
                        }

                        incomingState == null -> {
                            localState
                        }

                        localState.migrated().explicitPreference != null -> {
                            localState
                        }

                        incomingState.migrated().explicitPreference != null -> {
                            localState.migrated().copy(
                                explicitPreference = incomingState.migrated().explicitPreference,
                            )
                        }

                        else -> {
                            localState
                        }
                    }
                },
        )

    companion object {
        const val SCHEMA_VERSION = 1
        const val MIN_SCHEMA_VERSION = 1

        /** Recently viewed entries carried through backup files; the app does not record new ones. */
        const val RECENT_LIMIT = 30

        /** Search queries carried through backup files; the app does not record new ones. */
        const val SEARCH_HISTORY_LIMIT = 15

        fun encode(backup: LibraryBackup): String = BACKUP_JSON.encodeToString(serializer(), backup)

        fun decode(text: String): LibraryBackup =
            decodeBackup(
                serializer(),
                text,
                LibraryBackup::schemaVersion,
                MIN_SCHEMA_VERSION,
                SCHEMA_VERSION,
            )

        /**
         * Union of two ordered lists: every local entry keeps its place, then the
         * incoming entries the device does not have yet follow in their order.
         */
        fun mergeLists(
            local: List<String>,
            incoming: List<String>,
        ): List<String> {
            val known = local.toMutableSet()
            return local + incoming.filter { known.add(it) }
        }

        /** Keywords are case-insensitive at match time, so merge them the same way. */
        private fun mergeKeywords(
            local: List<String>,
            incoming: List<String>,
        ): List<String> {
            val merged = local.toMutableList()
            incoming.forEach { candidate ->
                if (merged.none { it.equals(candidate, ignoreCase = true) }) merged += candidate
            }
            return merged
        }

        private fun sanitizeLines(values: List<String>): List<String> =
            values
                .flatMap { it.split('\n') }
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()

        private fun sanitizeMap(
            values: Map<String, String>,
            delimiter: Char,
        ): Map<String, String> =
            values.entries
                .mapNotNull { (key, value) ->
                    if (key.isEmpty() || '\n' in key || delimiter in key || '\n' in value) return@mapNotNull null
                    if (delimiter == ':' && value.isBlank()) return@mapNotNull null
                    key to value
                }.toMap()
    }
}

/** Whether an imported snapshot replaces the library or only fills in gaps. */
enum class LibraryRestoreMode { MERGE, REPLACE }

/** A backup file that could not be parsed or comes from an unsupported schema. */
class LibraryBackupException(
    val problem: Problem,
    cause: Throwable? = null,
) : Exception(problem.name, cause) {
    enum class Problem { MALFORMED, UNSUPPORTED_VERSION }
}
