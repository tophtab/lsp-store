package io.github.tophtab.lspstore.data.repository

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryRestoreMode
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.createStorageJson
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.SkippedVersion
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.onInstallFailed
import io.github.tophtab.lspstore.domain.variant.onInstallSucceeded
import io.github.tophtab.lspstore.domain.variant.onUserPicked
import io.github.tophtab.lspstore.domain.variant.withoutNotApplicableVerdicts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.libraryDataStore by preferencesDataStore(name = "library")

/**
 * User-curated lists: favourites, ignored modules and ignored updates. Ordered lists are stored newline separated; skipped updates as
 * "package:tag" lines (older builds wrote "package:versionCode").
 */
interface LibraryRepository {
    val favourites: Flow<List<String>>
    val skippedUpdates: Flow<Map<String, SkippedVersion>>
    val ignoredUpdates: Flow<Set<String>>

    /** Repository package names hidden from every browsing list. */
    val ignoredModules: Flow<Set<String>>

    /**
     * Substrings that hide every module whose name, package or summary matches.
     * Stored trimmed and unique case-insensitively.
     */
    val ignoredKeywords: Flow<List<String>>

    /** Package-level and keyword rules combined, ready for browsing filters. */
    val hiddenModules: Flow<HiddenModules>

    /** Repository package names whose update checks also follow pre-releases. */
    val preReleaseModules: Flow<Set<String>>
    val links: Flow<Map<String, String>>
    val variantStates: Flow<Map<String, ModuleVariantState>>

    suspend fun toggleFavourite(packageName: String)

    suspend fun skipUpdate(
        packageName: String,
        version: ModuleVersion,
    )

    suspend fun unskipUpdate(packageName: String)

    suspend fun clearSkippedUpdates()

    suspend fun setUpdateCheckEnabled(
        packageName: String,
        enabled: Boolean,
    )

    suspend fun setModuleIgnored(
        packageName: String,
        ignored: Boolean,
    )

    suspend fun addIgnoredKeyword(keyword: String)

    suspend fun removeIgnoredKeyword(keyword: String)

    suspend fun setPreReleasesEnabled(
        packageName: String,
        enabled: Boolean,
    )

    suspend fun clearIgnoredUpdates()

    suspend fun linkModule(
        installedPackage: String,
        repoPackage: String,
    )

    suspend fun unlinkModule(installedPackage: String)

    suspend fun clearVariantState(packageName: String)

    suspend fun setExplicitPreference(
        packageName: String,
        signature: VariantSignature,
    )

    /** Stores each entry only when the package has no variant state yet. */
    suspend fun seedVariantStates(entries: Map<String, ModuleVariantState>)

    suspend fun recordInstallResult(
        packageName: String,
        ok: Boolean,
        signature: VariantSignature? = null,
    )

    suspend fun recordConfirmedInstall(
        packageName: String,
        record: ConfirmedInstallRecord,
    )

    /** Drops the confirmed install only while it still equals [expected]. */
    suspend fun invalidateConfirmedInstall(
        packageName: String,
        expected: ConfirmedInstallRecord,
    )

    /** Idempotent one-off migration of the legacy asset-name preferences. */
    suspend fun migratePreferredVariants()

    /**
     * Idempotent migration: forget all legacy NOT_APPLICABLE verdicts. A failed
     * attempt must not hide a module or prevent it being evaluated again.
     */
    suspend fun dropNotApplicableVerdicts()

    /** Whole library as one payload for an export file. */
    suspend fun snapshot(): LibraryBackup

    /**
     * Applies an imported [backup]. [LibraryRestoreMode.MERGE] keeps every local
     * entry and only adds what is missing; [LibraryRestoreMode.REPLACE] discards
     * the current library first.
     */
    suspend fun restore(
        backup: LibraryBackup,
        mode: LibraryRestoreMode,
    )

    /**
     * Replaces the library only while the current content still hashes to
     * [expectedHash]. A concurrent change returns false without writing
     * anything. The hash check and the write share one DataStore transaction.
     */
    suspend fun restoreIfUnchanged(
        backup: LibraryBackup,
        expectedHash: String,
    ): Boolean
}

class LibraryRepositoryImpl(
    private val context: Context,
    private val json: Json = createStorageJson(),
) : LibraryRepository {
    private object Keys {
        val FAVOURITES = stringPreferencesKey("favourites")
        val RECENTLY_VIEWED = stringPreferencesKey("recently_viewed")
        val SKIPPED = stringPreferencesKey("skipped")
        val IGNORED_UPDATES = stringPreferencesKey("ignored_updates")
        val IGNORED_MODULES = stringPreferencesKey("ignored_modules")
        val IGNORED_KEYWORDS = stringPreferencesKey("ignored_keywords")
        val PRE_RELEASE_MODULES = stringPreferencesKey("pre_release_modules")
        val SEARCH_HISTORY = stringPreferencesKey("search_history")
        val LINKS = stringPreferencesKey("manual_links")
        val PREFERRED_VARIANTS = stringPreferencesKey("preferred_variants")
        val VARIANT_STATE = stringPreferencesKey("variant_state")
    }

    private val variantStatesSerializer =
        MapSerializer(String.serializer(), ModuleVariantState.serializer())

    override val favourites: Flow<List<String>> =
        context.libraryDataStore.data
            .decodedField(Keys.FAVOURITES, ::decodeLines)

    override val skippedUpdates: Flow<Map<String, SkippedVersion>> =
        context.libraryDataStore.data
            .decodedField(Keys.SKIPPED, ::decodeSkipped)

    override val ignoredUpdates: Flow<Set<String>> =
        context.libraryDataStore.data
            .decodedField(Keys.IGNORED_UPDATES) { decodeLines(it).toSet() }

    override val ignoredModules: Flow<Set<String>> =
        context.libraryDataStore.data
            .decodedField(Keys.IGNORED_MODULES) { decodeLines(it).toSet() }

    override val ignoredKeywords: Flow<List<String>> =
        context.libraryDataStore.data
            .decodedField(Keys.IGNORED_KEYWORDS, ::decodeLines)

    override val hiddenModules: Flow<HiddenModules> =
        combine(ignoredModules, ignoredKeywords) { packages, keywords ->
            HiddenModules(packages = packages, keywords = keywords)
        }

    override val preReleaseModules: Flow<Set<String>> =
        context.libraryDataStore.data
            .decodedField(Keys.PRE_RELEASE_MODULES) { decodeLines(it).toSet() }

    override val links: Flow<Map<String, String>> =
        context.libraryDataStore.data
            .decodedField(Keys.LINKS, ::decodeLinks)

    override val variantStates: Flow<Map<String, ModuleVariantState>> =
        context.libraryDataStore.data
            .decodedField(Keys.VARIANT_STATE) { raw ->
                decodeVariantStates(raw).mapValues { it.value.migrated() }.withoutNotApplicableVerdicts()
            }.flowOn(Dispatchers.Default)

    private suspend fun editList(
        key: Preferences.Key<String>,
        transform: (List<String>) -> List<String>,
    ) {
        context.libraryDataStore.edit { prefs ->
            val current = decodeLines(prefs[key])
            val updated = transform(current)
            if (updated != current) prefs[key] = encodeLines(updated)
        }
    }

    private suspend fun editFlaggedList(
        key: Preferences.Key<String>,
        item: String,
        include: Boolean,
    ) = editList(key) { current -> if (include) listOf(item) + (current - item) else current - item }

    private suspend fun editVariantStates(transform: (MutableMap<String, ModuleVariantState>) -> Unit) {
        context.libraryDataStore.edit { prefs ->
            val before = decodeVariantStates(prefs[Keys.VARIANT_STATE])
            val states = before.toMutableMap()
            transform(states)
            if (states != before) prefs[Keys.VARIANT_STATE] = encodeVariantStates(states)
        }
    }

    override suspend fun toggleFavourite(packageName: String) =
        editList(Keys.FAVOURITES) { current ->
            if (packageName in current) current - packageName else listOf(packageName) + current
        }

    override suspend fun skipUpdate(
        packageName: String,
        version: ModuleVersion,
    ) {
        context.libraryDataStore.edit { prefs ->
            val current = decodeSkipped(prefs[Keys.SKIPPED]).toMutableMap()
            current[packageName] = SkippedVersion(version.raw)
            prefs[Keys.SKIPPED] = encodeDelimitedMap(current, ':') { it.raw }
        }
    }

    override suspend fun unskipUpdate(packageName: String) {
        context.libraryDataStore.edit { prefs ->
            val current = decodeSkipped(prefs[Keys.SKIPPED]).toMutableMap()
            current.remove(packageName)
            prefs[Keys.SKIPPED] = encodeDelimitedMap(current, ':') { it.raw }
        }
    }

    override suspend fun clearSkippedUpdates() {
        context.libraryDataStore.edit { it[Keys.SKIPPED] = "" }
    }

    override suspend fun setUpdateCheckEnabled(
        packageName: String,
        enabled: Boolean,
    ) = editFlaggedList(Keys.IGNORED_UPDATES, packageName, include = !enabled)

    override suspend fun setPreReleasesEnabled(
        packageName: String,
        enabled: Boolean,
    ) = editFlaggedList(Keys.PRE_RELEASE_MODULES, packageName, include = enabled)

    override suspend fun clearIgnoredUpdates() {
        context.libraryDataStore.edit { it[Keys.IGNORED_UPDATES] = "" }
    }

    override suspend fun setModuleIgnored(
        packageName: String,
        ignored: Boolean,
    ) = editFlaggedList(Keys.IGNORED_MODULES, packageName, include = ignored)

    override suspend fun addIgnoredKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty() || trimmed.length > HiddenModules.MAX_KEYWORD_LENGTH) return
        editList(Keys.IGNORED_KEYWORDS) { current ->
            if (current.any { it.equals(trimmed, ignoreCase = true) } || current.size >= HiddenModules.MAX_KEYWORDS) {
                current
            } else {
                listOf(trimmed) + current
            }
        }
    }

    override suspend fun removeIgnoredKeyword(keyword: String) =
        editList(Keys.IGNORED_KEYWORDS) { current ->
            current.filterNot { it.equals(keyword, ignoreCase = true) }
        }

    override suspend fun linkModule(
        installedPackage: String,
        repoPackage: String,
    ) {
        context.libraryDataStore.edit { prefs ->
            val current = decodeLinks(prefs[Keys.LINKS]).toMutableMap()
            current[installedPackage] = repoPackage
            prefs[Keys.LINKS] = encodeDelimitedMap(current, '=')
        }
    }

    override suspend fun unlinkModule(installedPackage: String) {
        context.libraryDataStore.edit { prefs ->
            val current = decodeLinks(prefs[Keys.LINKS]).toMutableMap()
            current.remove(installedPackage)
            prefs[Keys.LINKS] = encodeDelimitedMap(current, '=')
        }
    }

    override suspend fun setExplicitPreference(
        packageName: String,
        signature: VariantSignature,
    ) = editVariantStates { states ->
        states[packageName] = (states[packageName] ?: ModuleVariantState()).migrated().onUserPicked(signature)
    }

    override suspend fun seedVariantStates(entries: Map<String, ModuleVariantState>) {
        if (entries.isEmpty()) return
        editVariantStates { states ->
            entries.forEach { (packageName, state) ->
                if (packageName !in states) states[packageName] = state.migrated()
            }
        }
    }

    override suspend fun clearVariantState(packageName: String) =
        editVariantStates { states ->
            states[packageName]?.let { state ->
                states[packageName] = state.migrated().copy(explicitPreference = null, preferenceMigrated = true)
            }
        }

    override suspend fun recordInstallResult(
        packageName: String,
        ok: Boolean,
        signature: VariantSignature?,
    ) = editVariantStates { states ->
        val state = (states[packageName] ?: ModuleVariantState()).migrated()
        states[packageName] = if (ok) state.onInstallSucceeded(signature) else state.onInstallFailed()
    }

    override suspend fun invalidateConfirmedInstall(
        packageName: String,
        expected: ConfirmedInstallRecord,
    ) = editVariantStates { states ->
        val current = states[packageName] ?: return@editVariantStates
        if (current.confirmedInstall == expected) {
            states[packageName] = current.migrated().copy(confirmedInstall = null, signature = null)
        }
    }

    override suspend fun recordConfirmedInstall(
        packageName: String,
        record: ConfirmedInstallRecord,
    ) = editVariantStates { states ->
        val state = (states[packageName] ?: ModuleVariantState()).migrated()
        states[packageName] =
            state
                .onInstallSucceeded(record.target.signature.copy(packageName = record.packageName))
                .copy(confirmedInstall = record, preferenceMigrated = true)
    }

    /**
     * One-off migration from v1's asset file names to semantic signatures. The
     * file name is the only information those entries had.
     */
    override suspend fun migratePreferredVariants() {
        context.libraryDataStore.edit { prefs ->
            val legacy = decodeLinks(prefs[Keys.PREFERRED_VARIANTS])
            if (legacy.isEmpty()) return@edit
            val states = decodeVariantStates(prefs[Keys.VARIANT_STATE]).toMutableMap()
            val now = System.currentTimeMillis()
            legacy.forEach { (packageName, assetName) ->
                if (packageName !in states) {
                    states[packageName] =
                        ModuleVariantState(
                            status = ModuleVariantState.Status.TRUSTED,
                            signature = VariantSignature.ofAsset(assetName),
                            updatedAt = now,
                        )
                }
            }
            prefs[Keys.VARIANT_STATE] = encodeVariantStates(states)
            prefs[Keys.PREFERRED_VARIANTS] = ""
        }
    }

    override suspend fun dropNotApplicableVerdicts() {
        context.libraryDataStore.edit { prefs ->
            val current = decodeVariantStates(prefs[Keys.VARIANT_STATE])
            val cleaned = current.withoutNotApplicableVerdicts()
            if (cleaned != current) {
                prefs[Keys.VARIANT_STATE] = encodeVariantStates(cleaned)
            }
        }
    }

    override suspend fun snapshot(): LibraryBackup =
        readBackup(context.libraryDataStore.data.first()).portable().copy(
            exportedAt = System.currentTimeMillis(),
        )

    override suspend fun restore(
        backup: LibraryBackup,
        mode: LibraryRestoreMode,
    ) {
        context.libraryDataStore.edit { prefs ->
            val current = readBackup(prefs)
            val portable = backup.portable()
            val target =
                when (mode) {
                    LibraryRestoreMode.MERGE -> {
                        current.mergedWith(portable)
                    }

                    LibraryRestoreMode.REPLACE -> {
                        portable.copy(
                            variantStates = preserveLocalVariantEvidence(current.variantStates, portable.variantStates),
                        )
                    }
                }
            writeBackup(prefs, target)
            prefs[Keys.PREFERRED_VARIANTS] = ""
        }
    }

    override suspend fun restoreIfUnchanged(
        backup: LibraryBackup,
        expectedHash: String,
    ): Boolean {
        var applied = false
        context.libraryDataStore.edit { prefs ->
            val current = readBackup(prefs)
            if (WebDavBackup.libraryHash(current) != expectedHash) {
                return@edit
            }
            val portable = backup.portable()
            writeBackup(
                prefs,
                portable.copy(
                    variantStates = preserveLocalVariantEvidence(current.variantStates, portable.variantStates),
                ),
            )
            prefs[Keys.PREFERRED_VARIANTS] = ""
            applied = true
        }
        return applied
    }

    private fun preserveLocalVariantEvidence(
        local: Map<String, ModuleVariantState>,
        incoming: Map<String, ModuleVariantState>,
    ): Map<String, ModuleVariantState> =
        (local.keys + incoming.keys)
            .mapNotNull { key ->
                val localState = local[key]?.migrated()
                val incomingPref = incoming[key]?.migrated()?.explicitPreference
                val hasLocalEvidence = localState?.confirmedInstall != null || localState?.signature != null
                when {
                    incomingPref != null && localState != null -> {
                        key to
                            localState.copy(
                                status = ModuleVariantState.Status.TRUSTED,
                                explicitPreference = incomingPref,
                                preferenceMigrated = true,
                            )
                    }

                    incomingPref != null -> {
                        key to
                            ModuleVariantState(
                                status = ModuleVariantState.Status.TRUSTED,
                                explicitPreference = incomingPref,
                                preferenceMigrated = true,
                            )
                    }

                    hasLocalEvidence -> {
                        key to
                            localState.copy(
                                explicitPreference = null,
                                preferenceMigrated = true,
                            )
                    }

                    else -> {
                        null
                    }
                }
            }.toMap()

    private fun readBackup(prefs: Preferences): LibraryBackup =
        LibraryBackup(
            schemaVersion = LibraryBackup.SCHEMA_VERSION,
            favourites = decodeLines(prefs[Keys.FAVOURITES]),
            recentlyViewed = decodeLines(prefs[Keys.RECENTLY_VIEWED]),
            skippedUpdates = decodeSkipped(prefs[Keys.SKIPPED]).mapValues { it.value.raw },
            ignoredUpdates = decodeLines(prefs[Keys.IGNORED_UPDATES]),
            ignoredModules = decodeLines(prefs[Keys.IGNORED_MODULES]),
            ignoredKeywords = decodeLines(prefs[Keys.IGNORED_KEYWORDS]),
            preReleaseModules = decodeLines(prefs[Keys.PRE_RELEASE_MODULES]),
            searchHistory = decodeLines(prefs[Keys.SEARCH_HISTORY]),
            links = decodeLinks(prefs[Keys.LINKS]),
            variantStates = decodeVariantStates(prefs[Keys.VARIANT_STATE]),
        )

    private fun writeBackup(
        prefs: MutablePreferences,
        backup: LibraryBackup,
    ) {
        val sanitized = backup.portable()
        prefs[Keys.FAVOURITES] = encodeLines(sanitized.favourites)
        prefs[Keys.RECENTLY_VIEWED] = encodeLines(sanitized.recentlyViewed)
        prefs[Keys.SKIPPED] = encodeDelimitedMap(sanitized.skippedUpdates, ':')
        prefs[Keys.IGNORED_UPDATES] = encodeLines(sanitized.ignoredUpdates)
        prefs[Keys.IGNORED_MODULES] = encodeLines(sanitized.ignoredModules)
        prefs[Keys.IGNORED_KEYWORDS] = encodeLines(sanitized.ignoredKeywords)
        prefs[Keys.PRE_RELEASE_MODULES] = encodeLines(sanitized.preReleaseModules)
        prefs[Keys.SEARCH_HISTORY] = encodeLines(sanitized.searchHistory)
        prefs[Keys.LINKS] = encodeDelimitedMap(sanitized.links, '=')
        prefs[Keys.VARIANT_STATE] = encodeVariantStates(backup.variantStates)
    }

    private fun decodeVariantStates(raw: String?): Map<String, ModuleVariantState> =
        if (raw.isNullOrBlank()) {
            emptyMap()
        } else {
            runCatching { json.decodeFromString(variantStatesSerializer, raw) }.getOrDefault(emptyMap())
        }

    private fun encodeVariantStates(states: Map<String, ModuleVariantState>): String = json.encodeToString(variantStatesSerializer, states)

    private fun decodeSkipped(raw: String?): Map<String, SkippedVersion> = decodeDelimitedMap(raw, ':') { value -> value.takeIf { it.isNotBlank() }?.let(::SkippedVersion) }

    private fun decodeLinks(raw: String?): Map<String, String> = decodeDelimitedMap(raw, '=') { it }
}
