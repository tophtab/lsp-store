@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.tophtab.lspstore.data.remote

import io.github.tophtab.lspstore.data.remote.dto.OnlineModuleDto
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

const val DOWNLOAD_MIRROR_DEFAULT = ""
const val DOWNLOAD_MIRROR_DIRECT = "direct"
const val DOWNLOAD_MIRROR_AUTO = "auto"
const val DOWNLOAD_MIRROR_CUSTOM = "custom"

data class DownloadMirror(
    val id: String,
    val name: String,
    val template: String,
)

/**
 * Curated GitHub release-asset mirrors that support HTTP 206 Range and full APK transfers.
 * Keep this list small and rely on client-side probing + custom mirror input to handle churn.
 */
val DOWNLOAD_MIRRORS: List<DownloadMirror> =
    listOf(
        DownloadMirror(
            id = "gh_proxy_org",
            name = "gh-proxy.org",
            template = "https://gh-proxy.org/{url}",
        ),
        DownloadMirror(
            id = "hk_gh_proxy_org",
            name = "hk.gh-proxy.org",
            template = "https://hk.gh-proxy.org/{url}",
        ),
        DownloadMirror(
            id = "edgeone_gh_proxy_org",
            name = "edgeone.gh-proxy.org",
            template = "https://edgeone.gh-proxy.org/{url}",
        ),
        DownloadMirror(
            id = "ghproxy_net",
            name = "ghproxy.net",
            template = "https://ghproxy.net/{url}",
        ),
        DownloadMirror(
            id = "gh_proxy_com",
            name = "gh-proxy.com",
            template = "https://gh-proxy.com/{url}",
        ),
        DownloadMirror(
            id = "ghfast_top",
            name = "ghfast.top",
            template = "https://ghfast.top/{url}",
        ),
    )

data class DownloadMirrorSettings(
    val selectedId: String = DOWNLOAD_MIRROR_DEFAULT,
    val customTemplate: String = "",
    val rankedIds: List<String> = emptyList(),
)

fun isThirdPartyDownloadMirror(selectedId: String): Boolean = selectedId != DOWNLOAD_MIRROR_DEFAULT && selectedId != DOWNLOAD_MIRROR_DIRECT

fun resolveEffectiveDownloadMirrorId(
    selectedId: String,
    customTemplate: String,
): String =
    when {
        selectedId == DOWNLOAD_MIRROR_DEFAULT ||
            selectedId == DOWNLOAD_MIRROR_DIRECT ||
            selectedId == DOWNLOAD_MIRROR_AUTO -> {
            selectedId
        }

        selectedId == DOWNLOAD_MIRROR_CUSTOM -> {
            if (normalizeCustomMirrorTemplate(customTemplate) != null) {
                DOWNLOAD_MIRROR_CUSTOM
            } else {
                DOWNLOAD_MIRROR_DEFAULT
            }
        }

        DOWNLOAD_MIRRORS.any { it.id == selectedId } -> {
            selectedId
        }

        else -> {
            DOWNLOAD_MIRROR_DEFAULT
        }
    }

private val GITHUB_ASSET_HOSTS =
    setOf(
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

fun isGitHubAssetUrl(url: String): Boolean {
    val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
    return host in GITHUB_ASSET_HOSTS
}

/**
 * Accepts either a full `{url}` template (e.g. `https://example.com/{url}`) or a bare
 * HTTPS prefix (e.g. `https://example.com/` -> `https://example.com/{url}`).
 * Returns null if the input is blank, non-HTTPS, contains whitespace, or has an invalid host.
 */
fun normalizeCustomMirrorTemplate(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return null
    if (!trimmed.startsWith("https://", ignoreCase = true)) return null
    val normalizedScheme = "https://" + trimmed.substring("https://".length)
    val template =
        if ("{url}" in normalizedScheme) {
            if (normalizedScheme.split("{url}").size - 1 != 1) return null
            normalizedScheme
        } else {
            normalizedScheme.trimEnd('/') + "/{url}"
        }
    val sample = template.replace("{url}", "https://github.com/example/repo")
    val uri = runCatching { URI(sample) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return null
    return template
}

fun applyMirrorTemplate(
    template: String,
    githubUrl: String,
): String? {
    if (!isGitHubAssetUrl(githubUrl) || "{url}" !in template) return null
    return template.replace("{url}", githubUrl)
}

fun customMirrorHostLabel(template: String): String? =
    normalizeCustomMirrorTemplate(template)
        ?.replace("{url}", "https://github.com/example/repo")
        ?.let { runCatching { URI(it).host }.getOrNull() }
        ?.takeIf { it.isNotBlank() }

/**
 * Resolves ordered APK download / Range-probe URLs according to the user's download
 * acceleration preference, with short-lived runtime cooldown for mirrors that just failed.
 */
class DownloadMirrorState(
    initiallyLoaded: Boolean = true,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val ready = CompletableDeferred<Unit>().apply { if (initiallyLoaded) complete(Unit) }
    private val failedMirrors = HashMap<String, Long>()

    @Volatile
    var settings: DownloadMirrorSettings = DownloadMirrorSettings()
        private set

    fun update(next: DownloadMirrorSettings) {
        val previous = settings
        settings = next
        if (previous.selectedId != next.selectedId || previous.customTemplate != next.customTemplate) {
            clearFailures()
        }
        ready.complete(Unit)
    }

    suspend fun awaitLoaded() {
        ready.await()
    }

    fun markFailed(mirrorId: String) {
        if (mirrorId.isBlank()) return
        synchronized(failedMirrors) {
            pruneFailuresLocked(clock())
            failedMirrors[mirrorId] = clock()
        }
    }

    fun isMirrorUrl(url: String): Boolean = matchMirror(url) != null

    fun markUrlFailed(url: String) {
        matchMirror(url)?.let { markFailed(it.id) }
    }

    private fun matchMirror(url: String): DownloadMirror? =
        allConfiguredMirrors(settings).firstOrNull { mirror ->
            val prefix = mirror.template.substringBefore("{url}")
            prefix.isNotEmpty() && url.startsWith(prefix)
        }

    fun clearFailures() {
        synchronized(failedMirrors) { failedMirrors.clear() }
    }

    fun resolveAssetUrls(asset: ReleaseAsset): List<String> {
        val rawUrls =
            listOfNotNull(
                asset.downloadUrl.takeIf { it.isNotBlank() },
                asset.fallbackUrl?.takeIf { it.isNotBlank() },
            ).distinct()
        if (rawUrls.isEmpty()) return emptyList()

        val githubUrl = rawUrls.firstOrNull(::isGitHubAssetUrl) ?: return rawUrls
        val officialNonGithub = rawUrls.filterNot { it == githubUrl }
        val current = settings
        val effectiveId = resolveEffectiveDownloadMirrorId(current.selectedId, current.customTemplate)

        return when (effectiveId) {
            DOWNLOAD_MIRROR_DEFAULT -> {
                rawUrls
            }

            DOWNLOAD_MIRROR_DIRECT -> {
                (listOf(githubUrl) + officialNonGithub).distinct()
            }

            DOWNLOAD_MIRROR_CUSTOM -> {
                val mirrored =
                    normalizeCustomMirrorTemplate(current.customTemplate)
                        ?.let { applyMirrorTemplate(it, githubUrl) }
                (listOfNotNull(mirrored) + officialNonGithub + githubUrl).distinct()
            }

            DOWNLOAD_MIRROR_AUTO -> {
                val ordered = orderedAutoMirrors(current)
                val mirrored = ordered.mapNotNull { applyMirrorTemplate(it.template, githubUrl) }
                (mirrored + officialNonGithub + githubUrl).distinct()
            }

            else -> {
                val preset =
                    DOWNLOAD_MIRRORS.firstOrNull { it.id == effectiveId }
                        ?: return rawUrls
                val mirrored = applyMirrorTemplate(preset.template, githubUrl)
                (listOfNotNull(mirrored) + officialNonGithub + githubUrl).distinct()
            }
        }
    }

    private fun orderedAutoMirrors(current: DownloadMirrorSettings): List<DownloadMirror> {
        val candidates = allConfiguredMirrors(current)
        val byId = candidates.associateBy { it.id }
        val ranked = current.rankedIds.mapNotNull { byId[it] }
        val unranked = candidates.filterNot { candidate -> ranked.any { it.id == candidate.id } }
        val combined = ranked + unranked
        val failed = activeFailedIds()
        return combined.filterNot { it.id in failed }
    }

    private fun allConfiguredMirrors(current: DownloadMirrorSettings): List<DownloadMirror> {
        val customTemplate = normalizeCustomMirrorTemplate(current.customTemplate)
        return if (customTemplate == null) {
            DOWNLOAD_MIRRORS
        } else {
            DOWNLOAD_MIRRORS +
                DownloadMirror(
                    id = DOWNLOAD_MIRROR_CUSTOM,
                    name = customMirrorHostLabel(customTemplate) ?: customTemplate,
                    template = customTemplate,
                )
        }
    }

    private fun activeFailedIds(): Set<String> =
        synchronized(failedMirrors) {
            pruneFailuresLocked(clock())
            failedMirrors.keys.toSet()
        }

    private fun pruneFailuresLocked(now: Long) {
        failedMirrors.entries.removeAll { (_, at) -> now < at || now - at >= FAILURE_COOLDOWN_MS }
    }

    private companion object {
        const val FAILURE_COOLDOWN_MS = 10 * 60 * 1000L
    }
}

/**
 * Probes official CDN, GitHub direct, and mirrors with a 64 KB Range request against a real
 * release APK. Reading 64 KB verifies release-asset proxying, HTTP 206 Range support, non-HTML
 * payload, and exposes severely throttled proxies that look fast on a tiny ping.
 */
class DownloadMirrorTester(
    client: OkHttpClient,
    private val json: Json = createJson(),
    private val probeAssetUrl: String = PROBE_ASSET_URL,
    private val officialDetailUrl: String = OFFICIAL_PROBE_DETAIL_URL,
) {
    private val probeClient: OkHttpClient =
        client
            .newBuilder()
            .cache(null)
            .followSslRedirects(false)
            .requireHttps()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()

    suspend fun test(urlTemplate: String?): Result<Long> {
        val targetUrl =
            when {
                urlTemplate == null -> {
                    probeAssetUrl
                }

                else -> {
                    val normalized =
                        normalizeCustomMirrorTemplate(urlTemplate)
                            ?: return Result.failure(
                                if (urlTemplate.trim().startsWith("http://", ignoreCase = true)) {
                                    CleartextNotPermittedException()
                                } else {
                                    IllegalArgumentException("Invalid mirror template")
                                },
                            )
                    normalized.replace("{url}", probeAssetUrl)
                }
            }
        return probeUrl(targetUrl)
    }

    /**
     * Fetches a fresh signed asset URL from the official repository metadata, then times
     * only the 64 KB CDN Range transfer so latency stays comparable with direct/mirror probes.
     */
    suspend fun testOfficialCdn(): Result<Long> {
        val cdnUrl =
            try {
                resolveOfficialCdnUrl()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (t: Throwable) {
                return Result.failure(t)
            }
        return probeUrl(cdnUrl)
    }

    private suspend fun resolveOfficialCdnUrl(): String {
        if (!isHttpsUrl(officialDetailUrl)) {
            throw CleartextNotPermittedException()
        }
        val request =
            Request
                .Builder()
                .url(officialDetailUrl)
                .header("Accept", "application/json")
                .get()
                .build()
        val module =
            probeClient.executeCancellable(request) { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                val body = response.body ?: throw IOException("Empty response")
                json.decodeFromStream(OnlineModuleDto.serializer(), body.byteStream())
            }
        return module.releases
            .asSequence()
            .flatMap { it.releaseAssets.asSequence() }
            .filter { it.name.orEmpty().endsWith(".apk", ignoreCase = true) }
            .mapNotNull { it.downloadUrl?.trim()?.takeIf(String::isNotBlank) }
            .firstOrNull { isHttpsUrl(it) && !isGitHubAssetUrl(it) }
            ?: throw IOException("No official CDN probe URL")
    }

    private suspend fun probeUrl(targetUrl: String): Result<Long> {
        if (!isHttpsUrl(targetUrl)) {
            return Result.failure(CleartextNotPermittedException())
        }
        val request =
            Request
                .Builder()
                .url(targetUrl)
                .header("Range", "bytes=0-${PROBE_BYTES - 1}")
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
                .get()
                .build()
        return try {
            val started = System.currentTimeMillis()
            probeClient.executeCancellable(request) { response ->
                val contentType = response.header("Content-Type").orEmpty()
                if (contentType.startsWith("text/html", ignoreCase = true)) {
                    throw IOException("Unexpected HTML response")
                }
                val okRange =
                    response.code == 206 ||
                        (response.code == 200 && response.body?.contentLength() in 1L..PROBE_BYTES)
                if (!okRange) throw HttpStatusException(response.code)
                val body = response.body ?: throw IOException("Empty response")
                val buffer = ByteArray(PROBE_BYTES)
                val read = readUpTo(body.byteStream(), buffer)
                if (read < 4 || !isZipMagic(buffer)) {
                    throw IOException("Invalid APK payload")
                }
            }
            Result.success(System.currentTimeMillis() - started)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun isHttpsUrl(url: String): Boolean = url.toHttpUrlOrNull()?.isHttps == true

    private fun readUpTo(
        stream: java.io.InputStream,
        target: ByteArray,
    ): Int {
        var total = 0
        while (total < target.size) {
            val n = stream.read(target, total, target.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun isZipMagic(bytes: ByteArray): Boolean =
        bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    companion object {
        const val PROBE_BYTES = 64 * 1024
        const val PROBE_ASSET_URL =
            "https://github.com/Xposed-Modules-Repo/io.github.tophtab.lspstore/releases/download/11502-1.15.2/LSP-Store-1.15.2.apk"
        const val OFFICIAL_PROBE_DETAIL_URL =
            "https://modules.lsposed.org/module/io.github.tophtab.lspstore.json"
    }
}
