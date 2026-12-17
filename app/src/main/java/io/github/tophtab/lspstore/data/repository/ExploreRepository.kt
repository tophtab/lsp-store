package io.github.tophtab.lspstore.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.tophtab.lspstore.domain.model.ExploreDeck
import io.github.tophtab.lspstore.domain.model.ExploreSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.exploreDataStore by preferencesDataStore(name = "explore")

/** Combined Explore persistence snapshot emitted atomically when backed by DataStore. */
data class ExploreState(
    val seenAt: Map<String, Long> = emptyMap(),
    val snapshot: ExploreSnapshot = ExploreSnapshot(),
)

/**
 * Local-only Explore state: viewed timestamps, frozen list snapshot and reading
 * position anchors.
 *
 * Kept out of [LibraryRepository] and WebDAV backups on purpose so browsing
 * progress never dirties cloud sync.
 */
interface ExploreRepository {
    /** Repository package name -> epoch millis when last viewed. */
    val seenAt: Flow<Map<String, Long>>

    /** Frozen snapshot order and saved scroll anchors per shelf. */
    val snapshot: Flow<ExploreSnapshot>

    /** Combined stream so resetting seen history + snapshot emits once rather than racing. */
    val state: Flow<ExploreState>
        get() = combine(seenAt, snapshot, ::ExploreState).distinctUntilChanged()

    suspend fun markSeen(packageName: String, nowMillis: Long = System.currentTimeMillis())

    suspend fun saveSnapshot(
        packages: List<String>,
        recentAnchorPackage: String? = null,
        starredAnchorPackage: String? = null,
    )

    suspend fun saveAnchor(tabIndex: Int, packageName: String?)

    suspend fun clearSeen()

    suspend fun resetSeenAndSaveSnapshot(
        packages: List<String>,
        recentAnchorPackage: String? = null,
        starredAnchorPackage: String? = null,
    )
}

class ExploreRepositoryImpl(private val context: Context) : ExploreRepository {

    private object Keys {
        val SEEN_AT = stringPreferencesKey("seen_at")
        val SNAPSHOT_PACKAGES = stringPreferencesKey("snapshot_packages")
        val RECENT_ANCHOR_PACKAGE = stringPreferencesKey("anchor_package")
        val STARRED_ANCHOR_PACKAGE = stringPreferencesKey("starred_anchor_package")
    }

    override val seenAt: Flow<Map<String, Long>> = context.exploreDataStore.data
        .decodedField(Keys.SEEN_AT, ::decodeSeenAt)

    override val snapshot: Flow<ExploreSnapshot> = context.exploreDataStore.data
        .map { prefs ->
            ExploreSnapshot(
                packages = decodeSnapshotPackages(prefs[Keys.SNAPSHOT_PACKAGES]),
                recentAnchorPackage = prefs[Keys.RECENT_ANCHOR_PACKAGE]?.trim()?.takeIf { it.isNotEmpty() },
                starredAnchorPackage = prefs[Keys.STARRED_ANCHOR_PACKAGE]?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        .distinctUntilChanged()

    override val state: Flow<ExploreState> = context.exploreDataStore.data
        .map { prefs ->
            ExploreState(
                seenAt = decodeSeenAt(prefs[Keys.SEEN_AT]),
                snapshot = ExploreSnapshot(
                    packages = decodeSnapshotPackages(prefs[Keys.SNAPSHOT_PACKAGES]),
                    recentAnchorPackage = prefs[Keys.RECENT_ANCHOR_PACKAGE]?.trim()?.takeIf { it.isNotEmpty() },
                    starredAnchorPackage = prefs[Keys.STARRED_ANCHOR_PACKAGE]?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        .distinctUntilChanged()

    override suspend fun markSeen(packageName: String, nowMillis: Long) {
        if (packageName.isBlank()) return
        context.exploreDataStore.edit { prefs ->
            val current = ExploreDeck.pruneExpired(decodeSeenAt(prefs[Keys.SEEN_AT]), nowMillis)
                .toMutableMap()
            current[packageName] = nowMillis
            prefs[Keys.SEEN_AT] = encodeSeenAt(current)
        }
    }

    override suspend fun saveSnapshot(
        packages: List<String>,
        recentAnchorPackage: String?,
        starredAnchorPackage: String?,
    ) {
        context.exploreDataStore.edit { prefs ->
            prefs[Keys.SNAPSHOT_PACKAGES] = encodeSnapshotPackages(packages)
            prefs[Keys.RECENT_ANCHOR_PACKAGE] = recentAnchorPackage?.trim().orEmpty()
            prefs[Keys.STARRED_ANCHOR_PACKAGE] = starredAnchorPackage?.trim().orEmpty()
        }
    }

    override suspend fun saveAnchor(tabIndex: Int, packageName: String?) {
        val key = if (tabIndex == 1) Keys.STARRED_ANCHOR_PACKAGE else Keys.RECENT_ANCHOR_PACKAGE
        context.exploreDataStore.edit { prefs ->
            prefs[key] = packageName?.trim().orEmpty()
        }
    }

    override suspend fun clearSeen() {
        context.exploreDataStore.edit { prefs ->
            prefs[Keys.SEEN_AT] = ""
            prefs[Keys.SNAPSHOT_PACKAGES] = ""
            prefs[Keys.RECENT_ANCHOR_PACKAGE] = ""
            prefs[Keys.STARRED_ANCHOR_PACKAGE] = ""
        }
    }

    override suspend fun resetSeenAndSaveSnapshot(
        packages: List<String>,
        recentAnchorPackage: String?,
        starredAnchorPackage: String?,
    ) {
        context.exploreDataStore.edit { prefs ->
            prefs[Keys.SEEN_AT] = ""
            prefs[Keys.SNAPSHOT_PACKAGES] = encodeSnapshotPackages(packages)
            prefs[Keys.RECENT_ANCHOR_PACKAGE] = recentAnchorPackage?.trim().orEmpty()
            prefs[Keys.STARRED_ANCHOR_PACKAGE] = starredAnchorPackage?.trim().orEmpty()
        }
    }

    companion object {
        internal fun decodeSeenAt(raw: String?): Map<String, Long> =
            raw?.split('\n')
                ?.mapNotNull { line ->
                    val index = line.indexOf('=')
                    if (index <= 0) return@mapNotNull null
                    val pkg = line.substring(0, index).trim()
                    val ts = line.substring(index + 1).trim().toLongOrNull() ?: return@mapNotNull null
                    if (pkg.isEmpty() || ts <= 0L) return@mapNotNull null
                    pkg to ts
                }
                ?.toMap()
                ?: emptyMap()

        internal fun encodeSeenAt(values: Map<String, Long>): String =
            values.entries.joinToString("\n") { "${it.key}=${it.value}" }

        internal fun decodeSnapshotPackages(raw: String?): List<String> =
            raw?.split('\n')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?: emptyList()

        internal fun encodeSnapshotPackages(packages: List<String>): String =
            packages.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString("\n")
    }
}
