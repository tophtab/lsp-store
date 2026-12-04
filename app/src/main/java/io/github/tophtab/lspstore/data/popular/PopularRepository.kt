package io.github.tophtab.lspstore.data.popular

import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.dto.FullModuleIndexDto
import io.github.tophtab.lspstore.data.remote.dto.PopularIndexDto
import io.github.tophtab.lspstore.data.remote.toModule
import io.github.tophtab.lspstore.data.remote.toModuleListItem
import io.github.tophtab.lspstore.domain.model.Module
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText

const val STARRY_INDEX_BASE = "https://raw.githubusercontent.com/Starry1513/lsp-store/index"
private const val STARRY_POPULAR_URL = "$STARRY_INDEX_BASE/popular.json"

/** The four windows the popular page offers. */
enum class PopularPeriod(val days: Long) {
    DAY(1),
    WEEK(7),
    MONTH(30),
    YEAR(365),
}

/**
 * One ranked module. [downloads] is the number of downloads inside the window.
 * [exact] tells whether it came from two real snapshots (true) or was estimated
 * from the downloads of releases published inside the window (false).
 */
data class PopularEntry(
    val module: Module,
    val downloads: Long,
    val totalDownloads: Long,
    val starsGained: Int?,
    val exact: Boolean,
)

data class PopularRanking(
    val period: PopularPeriod,
    val entries: List<PopularEntry>,
    /** Day of the snapshot the exact numbers are measured against, if any. */
    val baselineDay: LocalDate?,
    val fetchedAt: Instant,
    /** Newest release in the index: the mirror can lag days behind GitHub. */
    val dataAsOf: Instant,
)

@Serializable
private data class Snapshot(
    val epochDay: Long,
    val downloads: Map<String, Long>,
    val stars: Map<String, Int>,
)

@Serializable
private data class SnapshotFile(val snapshots: List<Snapshot> = emptyList())

private data class IndexedModule(
    val module: Module,
    val totalDownloads: Long,
    val stars: Int,
    val createdAt: Instant?,
    /** (publish time, downloads of that release) */
    val releases: List<Pair<Instant, Long>>,
)

/**
 * Ranks repository modules by how much they were downloaded in a recent window.
 *
 * The repository only publishes running totals, so a real "downloads this week"
 * needs a total from a week ago: every refresh stores one snapshot per day on the
 * device. Until a snapshot old enough exists, the ranking falls back to the
 * downloads of releases published inside the window (an author's new release is
 * what people download), and each entry says which of the two it is.
 */
@Serializable
private data class StarryEntryDto(
    val name: String,
    val downloads: Long = 0,
    val total: Long = 0,
    val starsGained: Int? = null,
)

@Serializable
private data class StarryPeriodDto(
    val exact: Boolean = false,
    val baseline: String? = null,
    val entries: List<StarryEntryDto> = emptyList(),
)

@Serializable
private data class StarryPopularDto(
    val generatedAt: String? = null,
    val dataAsOf: String? = null,
    val periods: Map<String, StarryPeriodDto> = emptyMap(),
    val modules: Map<String, PopularIndexDto> = emptyMap(),
)

class PopularRepository(
    private val api: LsposedRepoApi,
    filesDir: File,
    private val json: Json,
    private val http: io.ktor.client.HttpClient? = null,
) {
    private var starryCache: Pair<Instant, StarryPopularDto>? = null

    /**
     * The 群星 index (rebuilt hourly from GitHub by the fork's `Starry index`
     * workflow) is fresh and already carries day/week/month/year rankings.
     * The official modules.json lags by about a week, so it is only the fallback.
     */
    private suspend fun starryRanking(period: PopularPeriod, forceRefresh: Boolean, limit: Int): PopularRanking? {
        val client = http ?: return null
        val cached = starryCache
        val dto = if (!forceRefresh && cached != null && cached.first.isAfter(Instant.now().minusSeconds(10 * 60))) {
            cached.second
        } else {
            val text = runCatching {
                client.get(STARRY_POPULAR_URL) {
                    timeout { requestTimeoutMillis = 30_000; socketTimeoutMillis = 30_000 }
                }.bodyAsText()
            }.getOrNull() ?: return null
            val parsed = runCatching { json.decodeFromString(StarryPopularDto.serializer(), text) }.getOrNull() ?: return null
            starryCache = Instant.now() to parsed
            parsed
        }
        val key = period.name.lowercase()
        val p = dto.periods[key] ?: return null
        val entries = p.entries.mapNotNull { e ->
            val meta = dto.modules[e.name] ?: return@mapNotNull null
            PopularEntry(meta.toIndexed().module, e.downloads, e.total, e.starsGained, p.exact)
        }.take(limit)
        return PopularRanking(
            period = period,
            entries = entries,
            baselineDay = p.baseline?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            fetchedAt = parseInstant(dto.generatedAt) ?: Instant.now(),
            dataAsOf = parseInstant(dto.dataAsOf) ?: Instant.now(),
        )
    }

    private val file = File(filesDir, "popular_snapshots.json")
    private val mutex = Mutex()
    private var cache: Pair<Instant, List<IndexedModule>>? = null

    /** The index's own "now": its newest release, falling back to the fetch time. */
    private fun asOf(modules: List<IndexedModule>, fetchedAt: Instant): Instant =
        modules.asSequence().flatMap { it.releases.asSequence() }.map { it.first }
            .filter { !it.isAfter(fetchedAt) }
            .maxOrNull() ?: fetchedAt

    suspend fun ranking(period: PopularPeriod, forceRefresh: Boolean = false, limit: Int = 100): PopularRanking {
        starryRanking(period, forceRefresh, limit)?.let { return it }
        val (fetchedAt, modules) = index(forceRefresh)
        return withContext(Dispatchers.Default) {
            val snapshots = mutex.withLock { readSnapshots() }
            val dataAsOf = asOf(modules, fetchedAt)
            val today = dataAsOf.atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            val baseline = snapshots
                .filter { it.epochDay <= today - period.days }
                .maxByOrNull { it.epochDay }
            val windowStart = dataAsOf.minusSeconds(period.days * 86_400L)
            val entries = modules.map { m ->
                if (baseline != null) {
                    val before = baseline.downloads[m.module.packageName]
                    // A module that did not exist at the baseline: all of its downloads are new.
                    val delta = if (before == null) m.totalDownloads else (m.totalDownloads - before).coerceAtLeast(0)
                    val starDelta = baseline.stars[m.module.packageName]?.let { m.stars - it }
                    PopularEntry(m.module, delta, m.totalDownloads, starDelta, exact = true)
                } else {
                    val recent = if (m.createdAt != null && m.createdAt.isAfter(windowStart)) {
                        m.totalDownloads
                    } else {
                        m.releases.filter { it.first.isAfter(windowStart) }.sumOf { it.second }
                    }
                    PopularEntry(m.module, recent, m.totalDownloads, null, exact = false)
                }
            }
                .filter { it.downloads > 0 }
                .sortedWith(compareByDescending<PopularEntry> { it.downloads }.thenByDescending { it.module.stars })
                .take(limit)
            PopularRanking(
                period = period,
                entries = entries,
                baselineDay = baseline?.let { LocalDate.ofEpochDay(it.epochDay) },
                fetchedAt = fetchedAt,
                dataAsOf = dataAsOf,
            )
        }
    }

    private suspend fun index(forceRefresh: Boolean): Pair<Instant, List<IndexedModule>> {
        val cached = cache
        if (!forceRefresh && cached != null && cached.first.isAfter(Instant.now().minusSeconds(15 * 60))) {
            return cached
        }
        val raw = api.fullModuleIndexWithReleases()
        val now = Instant.now()
        val modules = withContext(Dispatchers.Default) {
            raw.asSequence()
                .filter { !it.hide && it.name.isNotBlank() }
                .map { it.toIndexed() }
                .toList()
        }
        mutex.withLock { recordSnapshot(modules, asOf(modules, now)) }
        return (now to modules).also { cache = it }
    }

    /** Keyed by the index's own date, so a lagging mirror does not fake a day of zero downloads. */
    private fun recordSnapshot(modules: List<IndexedModule>, dataAsOf: Instant) {
        val today = dataAsOf.atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val existing = readSnapshots()
        if (existing.any { it.epochDay == today }) return
        val snap = Snapshot(
            epochDay = today,
            downloads = modules.associate { it.module.packageName to it.totalDownloads },
            stars = modules.associate { it.module.packageName to it.stars },
        )
        val kept = prune(existing + snap, today)
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(SnapshotFile.serializer(), SnapshotFile(kept)))
            tmp.renameTo(file)
        }
    }

    /**
     * Daily snapshots for the last 40 days, then the oldest snapshot of each month
     * up to ~13 months: enough to measure day/week/month/year without letting the
     * file grow without bound.
     */
    private fun prune(all: List<Snapshot>, today: Long): List<Snapshot> {
        val recent = all.filter { today - it.epochDay <= 40 }
        val older = all.filter { today - it.epochDay in 41..400 }
            .groupBy { LocalDate.ofEpochDay(it.epochDay).withDayOfMonth(1) }
            .values
            .map { month -> month.minBy { it.epochDay } }
        return (older + recent).distinctBy { it.epochDay }.sortedBy { it.epochDay }
    }

    private fun readSnapshots(): List<Snapshot> = runCatching {
        if (!file.isFile) return emptyList()
        json.decodeFromString(SnapshotFile.serializer(), file.readText()).snapshots
    }.getOrDefault(emptyList())
}

private fun parseInstant(raw: String?): Instant? =
    raw?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun PopularIndexDto.toIndexed(): IndexedModule {
    val module = FullModuleIndexDto(
        name = name,
        description = description,
        summary = summary,
        url = url,
        homepageUrl = homepageUrl,
        sourceUrl = sourceUrl,
        updatedAt = updatedAt,
        stargazerCount = stargazerCount,
        collaborators = collaborators.orEmpty(),
        latestRelease = latestRelease,
        latestBetaRelease = latestBetaRelease,
        latestSnapshotRelease = latestSnapshotRelease,
        latestReleaseTime = latestReleaseTime,
        latestBetaReleaseTime = latestBetaReleaseTime,
        latestSnapshotReleaseTime = latestSnapshotReleaseTime,
    ).toModuleListItem().toModule()
    val releasePairs = releases.orEmpty().mapNotNull { r ->
        val at = parseInstant(r.publishedAt) ?: parseInstant(r.createdAt) ?: return@mapNotNull null
        at to r.releaseAssets.orEmpty().sumOf { it.downloadCount }
    }
    return IndexedModule(
        module = module,
        totalDownloads = releasePairs.sumOf { it.second },
        stars = stargazerCount,
        createdAt = parseInstant(createdAt),
        releases = releasePairs,
    )
}
