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

data class ModuleListPage(
    val response: ModuleListResponseDto,
    val etag: String? = null,
)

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
    ): Request =
        Request
            .Builder()
            .url(url)
            .get()
            .apply {
                if (forceNetwork) cacheControl(CacheControl.FORCE_NETWORK)
            }.build()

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
    ): ModuleListPage =
        fetch(RepoEndpoint.LIST, "module-list/$page.json") { url ->
            client.executeCancellable(buildGetRequest(url, forceNetwork)) { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                val body = response.body ?: throw IOException("Empty response body")
                ModuleListPage(
                    response = json.decodeFromStream(ModuleListResponseDto.serializer(), body.byteStream()),
                    etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }

    suspend fun moduleList(
        page: Int,
        forceNetwork: Boolean = false,
    ): ModuleListResponseDto = moduleListPage(page, forceNetwork).response

    /**
     * Single-request full index. Only the backup host serves it; the official host
     * rejects the path with 403, so there is nothing to rotate over.
     */
    suspend fun fullModuleIndex(forceNetwork: Boolean = false): List<FullModuleIndexDto> =
        fetch(RepoEndpoint.INDEX, "modules.json", maxAttempts = 1) { url ->
            getJson(fullIndexClient, url, ListSerializer(FullModuleIndexDto.serializer()), forceNetwork)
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
