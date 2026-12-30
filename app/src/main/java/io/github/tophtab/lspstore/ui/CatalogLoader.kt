package io.github.tophtab.lspstore.ui

import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Cache-first catalog loading shared by the browsing and installed screens. */
internal class CatalogLoader(
    private val modules: ModuleRepository,
    private val installed: InstalledModulesRepository,
) {
    /**
     * The caller owns the job, dataset and refresh tick; scans run alongside the refresh.
     * When [waitForScan] is true, [onRefreshed] waits for the concurrent scan to finish so
     * callers rebuilding an exclusion snapshot see newly installed modules.
     */
    suspend fun load(
        hasIndex: Boolean,
        forceRefresh: Boolean,
        forceScan: Boolean,
        waitForScan: Boolean = false,
        onCache: suspend (List<Module>, List<InstalledModule>?) -> Unit,
        onLoading: (isLoading: Boolean, isRefreshing: Boolean) -> Unit,
        onScanned: suspend (List<InstalledModule>) -> Unit,
        onPartial: (suspend (List<Module>) -> Unit)? = null,
        onRefreshed: suspend (List<Module>) -> Unit,
        onFailure: (Throwable?) -> Unit,
    ) = coroutineScope {
        ensureActive()
        var hasContent = hasIndex
        var paintedFromCache = false
        if (!hasIndex) {
            modules.getCachedIndex()?.let { cached ->
                val cachedInstalled = installed.getCachedInstalledModules()
                ensureActive()
                onCache(cached, cachedInstalled)
                hasContent = cached.isNotEmpty()
                paintedFromCache = true
            }
        }
        // Check freshness after disk cache hydration so a recently synced cache skips the refresh spinner.
        val showRefresh = forceRefresh || !modules.hasFetchedIndexThisSession()
        if (paintedFromCache) {
            onLoading(false, showRefresh)
        } else {
            onLoading(!hasIndex, showRefresh && hasIndex)
        }

        val scanJob =
            launch {
                val scanned =
                    try {
                        installed.getInstalledModules(force = forceScan)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        // An unreadable PackageManager scan leaves the cached list in place.
                        return@launch
                    }
                ensureActive()
                onScanned(scanned)
            }

        try {
            val partialHandler: (suspend (List<Module>) -> Unit)? =
                onPartial?.let { deliver ->
                    { partial ->
                        ensureActive()
                        if (partial.isNotEmpty()) hasContent = true
                        deliver(partial)
                    }
                }
            val refreshed = modules.refreshIndexIfNeeded(forceRefresh, partialHandler)
            if (waitForScan) scanJob.join()
            ensureActive()
            onRefreshed(refreshed)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            ensureActive()
            // A refresh failure is visible only when there is no index to keep showing.
            onFailure(if (hasContent) null else failure)
        }
    }
}

/**
 * Cancels any in-flight refresh before starting the next one and propagates coroutine
 * cancellation cleanly via [runCatchingCancellable].
 */
internal class SingleLoadRunner(
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    fun <T> launch(
        onStart: () -> Unit,
        load: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        job?.cancel()
        job =
            scope.launch {
                onStart()
                runCatchingCancellable { load() }
                    .onSuccess(onSuccess)
                    .onFailure(onFailure)
            }
    }
}
