package io.github.tophtab.lspstore.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reachability probe for the mirror picker.
 *
 * Each host is probed on a path it actually claims to serve: probing everyone with
 * `module-list/1.json` reports the backup host as unreachable even though it is the
 * only host that serves `modules.json`. HEAD keeps the 2 MB index off the wire; the
 * paginated list is preferred because it is ~27 KB.
 */
class MirrorTester(
    client: OkHttpClient,
) {
    private val probeClient: OkHttpClient =
        client
            .newBuilder()
            .cache(null)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()

    suspend fun test(mirror: Mirror): Result<Long> {
        val probePath =
            when {
                RepoEndpoint.LIST in mirror.endpoints -> RepoEndpoint.LIST.probePath
                RepoEndpoint.INDEX in mirror.endpoints -> RepoEndpoint.INDEX.probePath
                else -> "" // detail-only host: ask for the site root
            }
        return try {
            val started = System.currentTimeMillis()
            probeClient.executeCancellable(
                Request
                    .Builder()
                    .url(mirror.host + probePath)
                    .head()
                    .build(),
            ) { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code)
            }
            Result.success(System.currentTimeMillis() - started)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
