package io.github.tophtab.lspstore.domain.model

import java.time.Instant
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
enum class ThemePalette {
    TEAL,
    COBALT,
    MONOCHROME,
    STARRY,
}

/**
 * Which release streams a module page offers. The page shows one stream picker
 * (stable / pre-release / all) instead of a single binary opt-in, so the same
 * three buttons work for modules that never published a pre-release too.
 */
enum class ReleaseChannel {
    /** Tagged stable releases only: the stream update checks use by default. */
    STABLE,

    /** Stable plus pre-release builds (what "track pre-releases" shows). */
    PRE_RELEASE,

    /** Every stream the repository exposes, including snapshots. */
    ALL,
}

@Serializable
data class ModuleVersion(
    val versionCode: Long,
    val versionName: String,
    val raw: String,
) {
    /** LSPosed's upgradability rule: higher code wins, or same code with a different name. */
    fun isNewerThan(installedCode: Long, installedName: String?): Boolean {
        if (versionCode > installedCode) return true
        if (versionCode != installedCode) return false
        val normalizedInstalled = installedName.orEmpty().replace(' ', '_')
        return versionName.replace(' ', '_') != normalizedInstalled
    }

    companion object {
        fun parse(raw: String?): ModuleVersion? {
            if (raw.isNullOrBlank()) return null
            val idx = raw.indexOf('-')
            if (idx <= 0) return null
            val code = raw.substring(0, idx).toLongOrNull() ?: return null
            return ModuleVersion(code, raw.substring(idx + 1), raw)
        }
    }
}

/**
 * A version the user chose to skip. New entries keep the repository tag
 * (`code-versionName`) so a module that reuses one versionCode for every release
 * (about 18% of the repository) only skips the version the user actually saw.
 *
 * Entries written by older builds contain only the numeric code; those keep the
 * old code-wide behaviour.
 */
data class SkippedVersion(val raw: String) {
    val versionCode: Long?
        get() = raw.substringBefore('-').toLongOrNull()

    /** The author's version name, without the internal `versionCode-` prefix. */
    val versionName: String
        get() = raw.substringAfter('-', "").ifBlank { raw }

    fun matches(version: ModuleVersion): Boolean =
        raw == version.raw || raw.toLongOrNull() == version.versionCode
}

private val SEARCH_TERM_SEPARATOR = Regex("[\\s\\u00A0\\u3000]+")

/**
 * Splits a query into whitespace-separated terms; blank input has no terms.
 * Shared by module search and ignore keywords so both read a space the same way.
 */
internal fun searchTerms(query: String): List<String> {
    val trimmed = query.trim()
    return if (trimmed.isEmpty()) emptyList() else trimmed.split(SEARCH_TERM_SEPARATOR)
}

/**
 * Whether every term occurs in at least one of the three searched fields.
 * Three explicit fields keep per-row search loops allocation-free.
 */
internal fun allTermsMatch(
    terms: List<String>,
    first: String?,
    second: String?,
    third: String?,
): Boolean =
    terms.isNotEmpty() && terms.all { term ->
        first?.contains(term, ignoreCase = true) == true ||
            second?.contains(term, ignoreCase = true) == true ||
            third?.contains(term, ignoreCase = true) == true
    }

data class Module(
    val packageName: String,
    val title: String,
    val summary: String?,
    val url: String?,
    val homepageUrl: String?,
    val sourceUrl: String?,
    val updatedAt: Instant?,
    val stars: Int,
    val contributor: String?,
    val contributorAvatarUrl: String?,
    val latestRelease: ModuleVersion?,
    val latestBetaRelease: ModuleVersion?,
    val latestSnapshotRelease: ModuleVersion?,
    val latestReleaseTime: String?,
    val latestBetaReleaseTime: String? = null,
    val latestSnapshotReleaseTime: String? = null,
) {
    /** Whether the author ever published a pre-release for this module. */
    val hasPreReleases: Boolean
        get() = latestBetaRelease != null

    /**
     * Whether user text matches what the repository index exposes: title,
     * package name and summary. Home search and keyword ignore share this so a
     * module the search can find is a module a keyword can hide.
     *
     * The query splits on whitespace and every term must occur in at least one
     * of those fields, so `抖音 微信` needs both words somewhere on the module
     * rather than the literal string including the space.
     *
     * A blank query matches nothing; callers that validate input still need
     * this to be safe for stored values.
     */
    fun matchesText(query: String): Boolean = matchesTerms(searchTerms(query))

    /**
     * Whether every already-split [term] occurs in a searched field. Search
     * splits the query once per keystroke and reuses it for every module.
     */
    internal fun matchesTerms(terms: List<String>): Boolean =
        allTermsMatch(terms, title, packageName, summary)

    /**
     * When the newest published build came out, or null when the module never
     * published a release.
     *
     * [updatedAt] is LSPosed's copy of GitHub's repo-level `updated_at`, which
     * GitHub also bumps for stars, README edits and metadata pushes; using it as
     * the "updated" time made a star look like a release (53.9% of the index was
     * more than a month newer than its last release). It is deliberately not a
     * fallback: a module without a release has no publication time to show.
     */
    val lastPublishedAt: Instant?
        get() = listOfNotNull(
            latestReleaseTime.takeIf { latestRelease != null },
            latestBetaReleaseTime.takeIf { latestBetaRelease != null },
            latestSnapshotReleaseTime.takeIf { latestSnapshotRelease != null },
        )
            .mapNotNull { raw -> runCatching { Instant.parse(raw) }.getOrNull() }
            .maxOrNull()

    /**
     * Latest version to offer, optionally following the pre-release stream.
     *
     * Following pre-releases does **not** mean "beta wins": 24 of the 29 modules
     * that publish pre-releases ship a beta whose versionCode is older than
     * their stable, so taking the beta unconditionally would hide stable
     * updates. Both streams are compared and the newer one wins, which is what
     * "track this module's pre-release updates" has to mean in practice.
     */
    fun latestFor(includePreReleases: Boolean): ModuleVersion? =
        chosenStream(includePreReleases).first

    /** Publication time of the tag that [latestFor] returns. */
    fun latestTimeFor(includePreReleases: Boolean): String? =
        chosenStream(includePreReleases).second

    /**
     * Newest version across the streams [channel] offers. Same rule as
     * [chosenStream]: a higher versionCode wins, and equal codes fall back to the
     * stream that was published last.
     */
    fun latestFor(channel: ReleaseChannel): ModuleVersion? = newestOf(channel)?.first

    /** Publication time of the tag that [latestFor] returns for [channel]. */
    fun latestTimeFor(channel: ReleaseChannel): String? = newestOf(channel)?.second

    private fun newestOf(channel: ReleaseChannel): Pair<ModuleVersion?, String?>? =
        streamsFor(channel)
            .filter { it.first != null }
            .maxWithOrNull(
                compareBy<Pair<ModuleVersion?, String?>> { it.first!!.versionCode }
                    .thenBy { it.second.orEmpty() },
            )

    private fun streamsFor(channel: ReleaseChannel): List<Pair<ModuleVersion?, String?>> =
        when (channel) {
            ReleaseChannel.STABLE -> listOf(latestRelease to latestReleaseTime)
            ReleaseChannel.PRE_RELEASE -> listOf(
                latestRelease to latestReleaseTime,
                latestBetaRelease to latestBetaReleaseTime,
            )

            ReleaseChannel.ALL -> listOf(
                latestRelease to latestReleaseTime,
                latestBetaRelease to latestBetaReleaseTime,
                latestSnapshotRelease to latestSnapshotReleaseTime,
            )
        }

    /**
     * The version and publication time to compare against the installed copy.
     * A higher versionCode wins; on identical codes the stream that was
     * published last wins, which is how an author re-uploading a tag under the
     * same code still shows up as an update.
     */
    private fun chosenStream(includePreReleases: Boolean): Pair<ModuleVersion?, String?> {
        val stable = latestRelease
        if (!includePreReleases) return stable to latestReleaseTime
        val beta = latestBetaRelease ?: return stable to latestReleaseTime
        val betaTime = latestBetaReleaseTime ?: latestReleaseTime
        if (stable == null) return beta to betaTime
        return when {
            beta.versionCode > stable.versionCode -> beta to betaTime
            beta.versionCode < stable.versionCode -> stable to latestReleaseTime
            // ISO-8601 timestamps with the same zone sort correctly as strings.
            betaTime.orEmpty() > latestReleaseTime.orEmpty() -> beta to betaTime
            else -> stable to latestReleaseTime
        }
    }
}

data class ModuleDetail(
    val module: Module,
    val readmeHtml: String?,
    val collaborators: List<String>,
    val scope: List<String>,
    val releases: List<Release>,
    val betaReleases: List<Release>,
    val snapshotReleases: List<Release>,
    val sourceUrl: String?,
    val homepageUrl: String?,
) {
    /** Releases offered by [channel], newest first, merged and de-duplicated by tag. */
    fun releasesFor(channel: ReleaseChannel): List<Release> {
        val streams = when (channel) {
            ReleaseChannel.STABLE -> listOf(releases)
            ReleaseChannel.PRE_RELEASE -> listOf(releases, betaReleases)
            ReleaseChannel.ALL -> listOf(releases, betaReleases, snapshotReleases)
        }
        val seen = HashSet<String>()
        return streams.flatten()
            .filter { seen.add(it.tagName) }
            .sortedByDescending { it.publishedAt }
    }

    fun latestReleaseFor(includePreReleases: Boolean): Release? = latestReleaseFor(
        if (includePreReleases) ReleaseChannel.PRE_RELEASE else ReleaseChannel.STABLE,
    )

    fun latestReleaseFor(channel: ReleaseChannel): Release? {
        val target = module.latestFor(channel) ?: return null
        return releaseForUpdate(target, channel)
    }

    /**
     * Prefer the version the update check selected. If its APK is no longer
     * available, a higher versionCode in the same release channel can satisfy
     * the update. A stale mirror must never substitute an older APK.
     */
    fun releaseForUpdate(version: ModuleVersion, includePreReleases: Boolean): Release? {
        return releaseForUpdate(version, if (includePreReleases) ReleaseChannel.PRE_RELEASE else ReleaseChannel.STABLE)
    }

    fun releaseForUpdate(version: ModuleVersion, channel: ReleaseChannel): Release? {
        val candidates = releasesFor(channel)
        val requested = candidates.firstOrNull { it.matchesVersion(version) }
        return requested?.takeIf { it.apkAssets.isNotEmpty() }
            ?: candidates.firstOrNull {
                (it.version?.versionCode ?: Long.MIN_VALUE) > version.versionCode &&
                    it.apkAssets.isNotEmpty()
            }
            ?: requested
    }
}

/** Null/blank means automatic; a missing manual selection stays unavailable. */
fun ModuleDetail.selectedRelease(channel: ReleaseChannel, manualTag: String?): Release? =
    if (manualTag.isNullOrBlank()) latestReleaseFor(channel)
    else releasesFor(channel).firstOrNull { it.tagName == manualTag }

data class Release(
    val tagName: String,
    val name: String?,
    val url: String?,
    val isPrerelease: Boolean,
    val publishedAt: Instant?,
    val descriptionHtml: String?,
    val version: ModuleVersion?,
    val assets: List<ReleaseAsset>,
) {
    val apkAssets: List<ReleaseAsset>
        get() = assets.filter { it.isApk }

    /**
     * Whether this release is the exact version an update check promised. A
     * stale mirror can return a detail payload that is days behind the index;
     * downloading its "latest" APK would install an older build.
     */
    fun matchesVersion(version: ModuleVersion): Boolean {
        val releaseVersion = this.version ?: return false
        return releaseVersion.versionCode == version.versionCode &&
            releaseVersion.versionName.replace(' ', '_') ==
            version.versionName.replace(' ', '_')
    }
}

@Serializable
data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val fallbackUrl: String?,
    val size: Long,
    val downloadCount: Int,
    val contentType: String?,
) {
    val isApk: Boolean
        get() = name.endsWith(".apk", ignoreCase = true) ||
            contentType?.contains("android.package", ignoreCase = true) == true
}

@Serializable
data class InstalledModule(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    val label: String,
    val isXposedModule: Boolean,
    val description: String?,
    // Added for the variant seed (P0). Defaults keep old caches readable.
    val minSdk: Int = 0,
    val targetSdk: Int = 0,
    val primaryCpuAbi: String? = null,
    val debuggable: Boolean = false,
    val hasLibXposedProvider: Boolean = false,
    /** PackageManager install/update timestamp; 0 when an old cache had no value. */
    val lastUpdateTime: Long = 0L,
)

data class UpdateInfo(
    val module: Module,
    val installed: InstalledModule,
    val latest: ModuleVersion,
)

/**
 * An install handed to an external installer that has not been confirmed by a
 * package broadcast yet. Mirrors komi-store's `isPendingInstall` state.
 */
@Serializable
data class PendingInstall(
    val packageName: String,
    val repoPackageName: String? = null,
    val title: String = "",
    val versionCode: Long = 0L,
    val versionName: String = "",
    val assetName: String = "",
    val createdAt: Long = 0L,
    val downloadKey: String? = null,
    val taskId: String? = null,
    val target: ResolvedInstallTarget? = null,
    val previousLastUpdateTime: Long? = null,
    val previousVersionCode: Long? = null,
    val previousVersionName: String? = null,
    val previousReleaseTag: String? = null,
    val source: InstallSource = InstallSource.MANUAL,
)
