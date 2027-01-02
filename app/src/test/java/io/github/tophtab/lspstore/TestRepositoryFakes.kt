package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail

internal class FakeModuleRepository(
    var cache: List<Module>? = null,
    var fetched: Boolean = false,
    var readCached: (suspend () -> List<Module>?)? = null,
    var onCacheRead: () -> Unit = {},
    var cacheSize: () -> Long = { 0L },
    var refresh: suspend (Boolean) -> List<Module> = { force -> error("Unexpected refreshIndexIfNeeded($force)") },
    var refreshWithPartial: (suspend (Boolean, (suspend (List<Module>) -> Unit)?) -> List<Module>)? = null,
) : ModuleRepository {
    var cacheReads = 0
    var indexCalls = 0
    val refreshForces = mutableListOf<Boolean>()

    override suspend fun getCachedIndex(): List<Module>? {
        cacheReads++
        onCacheRead()
        val reader = readCached
        return if (reader != null) reader() else cache
    }

    override suspend fun getIndex(force: Boolean): List<Module> {
        indexCalls++
        error("Unexpected getIndex($force)")
    }

    override suspend fun refreshIndexIfNeeded(
        force: Boolean,
        onPartial: (suspend (List<Module>) -> Unit)?,
    ): List<Module> {
        refreshForces += force
        return refreshWithPartial?.invoke(force, onPartial) ?: refresh(force)
    }

    override fun hasFetchedIndexThisSession(): Boolean = fetched

    override suspend fun getDetail(packageName: String): ModuleDetail = error("Unexpected getDetail($packageName)")

    override suspend fun clearCache() = Unit

    override fun cacheSizeBytes(): Long = cacheSize()
}

internal class FakeInstalledModulesRepository(
    var cache: List<InstalledModule>? = null,
    var allowCacheReads: Boolean = false,
    var scan: suspend (Boolean) -> List<InstalledModule> = { emptyList() },
) : InstalledModulesRepository {
    var cacheReads = 0
    val scanForces = mutableListOf<Boolean>()

    override suspend fun getCachedInstalledModules(): List<InstalledModule>? {
        if (!allowCacheReads) error("Unexpected getCachedInstalledModules")
        cacheReads++
        return cache
    }

    override suspend fun getInstalledModules(force: Boolean): List<InstalledModule> {
        scanForces += force
        return scan(force)
    }

    override suspend fun getInstalledModule(packageName: String): InstalledModule? = error("Unexpected getInstalledModule($packageName)")
}
