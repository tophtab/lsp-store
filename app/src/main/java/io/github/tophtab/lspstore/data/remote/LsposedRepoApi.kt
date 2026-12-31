@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.tophtab.lspstore.data.remote

import io.github.tophtab.lspstore.data.remote.dto.FullModuleIndexDto
import io.github.tophtab.lspstore.data.remote.dto.ModuleListResponseDto
import io.github.tophtab.lspstore.data.remote.dto.OnlineModuleDto
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

sealed interface ConditionalResponse<out T> {
    val etag: String?

    data class Modified<out T>(
        val value: T,
        override val etag: String? = null,
    ) : ConditionalResponse<T>

    data class NotModified(
        override val etag: String? = null,
    ) : ConditionalResponse<Nothing>
}

/**
 * Talks to the LSPosed module repository. Hosts are resolved per endpoint: no host
 * serves all three, so a single fallback list would send requests to a host that is
 * guaranteed to answer 403 or 404 (see [MIRRORS]).
 */
class LsposedRepoApi(
    private val client: OkHttpClient,
    private val mirrorState: MirrorState = MirrorState(),
    private val json: Json = createJson(),
) {
    // ~2 MB: the paginated fallback must not wait out the client's default 30 s
    // request timeout on a stalled single file.
    private val fullIndexClient: OkHttpClient by lazy {
        client
            .newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun <T> fetch(
        endpoint: RepoEndpoint,
        path: String,
        maxAttempts: Int = Int.MAX_VALUE,
        request: suspend (String) -> T,
    ): T {
        mirrorState.awaitLoaded()
        val hosts = mirrorState.orderedHosts(endpoint)
        val attempts = minOf(maxAttempts, hosts.size)
        var last: Throwable? = null
        for (host in hosts.take(attempts)) {
            try {
                return request(host + path)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (t: Throwable) {
                last = t
            }
        }
        throw last ?: IOException("No repository host reachable")
    }

    private fun buildGetRequest(
        url: String,
        forceNetwork: Boolean,
        ifNoneMatch: String? = null,
    ): Request =
        Request
            .Builder()
            .url(url)
            .get()
            .apply {
                if (forceNetwork) cacheControl(CacheControl.FORCE_NETWORK)
                ifNoneMatch?.trim()?.takeIf { it.isNotEmpty() }?.let { header("If-None-Match", it) }
            }.build()

    private suspend fun <T> getConditionalJson(
        httpClient: OkHttpClient,
        url: String,
        serializer: KSerializer<T>,
        forceNetwork: Boolean = false,
        ifNoneMatch: String? = null,
    ): ConditionalResponse<T> {
        val conditionalEtag = ifNoneMatch?.trim()?.takeIf { it.isNotEmpty() }
        return httpClient.executeCancellable(buildGetRequest(url, forceNetwork, conditionalEtag)) { response ->
            val etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
            if (response.code == 304 && conditionalEtag != null) {
                return@executeCancellable ConditionalResponse.NotModified(etag ?: conditionalEtag)
            }
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            val body = response.body ?: throw IOException("Empty response body")
            ConditionalResponse.Modified(
                value = json.decodeFromStream(serializer, body.byteStream()),
                etag = etag,
            )
        }
    }

    private suspend fun <T> getJson(
        httpClient: OkHttpClient,
        url: String,
        serializer: KSerializer<T>,
        forceNetwork: Boolean = false,
    ): T =
        httpClient.executeCancellable(buildGetRequest(url, forceNetwork)) { response ->
            if (!response.isSuccessful) throw HttpStatusException(response.code)
            val body = response.body ?: throw IOException("Empty response body")
            json.decodeFromStream(serializer, body.byteStream())
        }

    suspend fun moduleListPage(
        page: Int,
        forceNetwork: Boolean = false,
        ifNoneMatch: String? = null,
    ): ConditionalResponse<ModuleListResponseDto> =
        fetch(RepoEndpoint.LIST, "module-list/$page.json") { url ->
            getConditionalJson(client, url, ModuleListResponseDto.serializer(), forceNetwork, ifNoneMatch)
        }

    suspend fun moduleList(
        page: Int,
        forceNetwork: Boolean = false,
    ): ModuleListResponseDto =
        when (val result = moduleListPage(page, forceNetwork)) {
            is ConditionalResponse.Modified -> result.value
            is ConditionalResponse.NotModified -> throw HttpStatusException(304)
        }

    /**
     * Single-request full index. Only the backup host serves it; the official host
     * rejects the path with 403, so there is nothing to rotate over.
     */
    suspend fun fullModuleIndex(
        forceNetwork: Boolean = false,
        ifNoneMatch: String? = null,
    ): ConditionalResponse<List<FullModuleIndexDto>> =
        fetch(RepoEndpoint.INDEX, "modules.json", maxAttempts = 1) { url ->
            getConditionalJson(
                fullIndexClient,
                url,
                ListSerializer(FullModuleIndexDto.serializer()),
                forceNetwork,
                ifNoneMatch,
            )
        }

    suspend fun moduleDetail(
        packageName: String,
        forceNetwork: Boolean = false,
    ): OnlineModuleDto {
        val encoded = URLEncoder.encode(packageName, "UTF-8").replace("+", "%20")
        return fetch(RepoEndpoint.DETAIL, "module/$encoded.json") { url ->
            getJson(client, url, OnlineModuleDto.serializer(), forceNetwork)
        }
    }

    fun clearHttpCache() {
        runCatching { client.cache?.evictAll() }
    }

    /**
     * True when the user pinned a host that only serves the single-file index, i.e. the
     * catalogue has to come from `modules.json` for that choice to mean anything.
     */
    fun prefersFullIndex(): Boolean = mirrorState.prefersFullIndex()

    suspend fun awaitPrefersFullIndex(): Boolean {
        mirrorState.awaitLoaded()
        return mirrorState.prefersFullIndex()
    }
}
