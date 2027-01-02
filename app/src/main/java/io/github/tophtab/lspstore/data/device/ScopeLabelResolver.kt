package io.github.tophtab.lspstore.data.device

import android.content.Context
import io.github.tophtab.lspstore.domain.model.isChineseLocale
import io.github.tophtab.lspstore.domain.model.resolveScopeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class ResolvedScopeTarget(
    val packageName: String,
    val label: String,
    val installed: Boolean,
    val hasFriendlyName: Boolean = !label.equals(packageName, ignoreCase = true),
)

/**
 * Lazy, locale-aware, in-memory cache of installed host app labels loaded via
 * [android.content.pm.PackageManager.getApplicationLabel] on [Dispatchers.IO].
 *
 * Keeps cold-start package scanning fast by only resolving labels for packages
 * actually referenced by module `scope` lists on demand.
 */
class ScopeLabelResolver internal constructor(
    private val localeTagProvider: () -> String,
    private val isChineseProvider: () -> Boolean,
    private val loadInstalledLabel: (String) -> InstalledLabelResult,
) {
    constructor(context: Context) : this(
        localeTagProvider = {
            context.resources.configuration.locales
                .toLanguageTags()
        },
        isChineseProvider = {
            val locales = context.resources.configuration.locales
            val primary = if (!locales.isEmpty) locales[0] else Locale.getDefault()
            isChineseLocale(primary)
        },
        loadInstalledLabel = { packageName ->
            val pm = context.packageManager
            val info = runCatching { pm.getApplicationInfoCompat(packageName) }.getOrNull()
            if (info == null) {
                InstalledLabelResult.NotInstalled
            } else {
                val label =
                    runCatching { pm.getApplicationLabel(info).toString().trim() }
                        .getOrNull()
                        ?.takeIf { it.isNotEmpty() }
                InstalledLabelResult.Installed(label)
            }
        },
    )

    internal sealed interface InstalledLabelResult {
        data class Installed(
            val label: String?,
        ) : InstalledLabelResult

        data object NotInstalled : InstalledLabelResult
    }

    private val cacheLock = Any()

    @Volatile private var cachedLocaleTag: String = ""
    private val cache = ConcurrentHashMap<String, InstalledLabelResult>()

    private fun ensureLocaleFresh() {
        val currentLocale = localeTagProvider()
        if (cachedLocaleTag == currentLocale) return
        synchronized(cacheLock) {
            if (cachedLocaleTag != currentLocale) {
                cache.clear()
                cachedLocaleTag = currentLocale
            }
        }
    }

    fun invalidate(packageName: String) {
        cache.remove(packageName)
    }

    fun invalidateAll() {
        cache.clear()
    }

    /**
     * Resolves installed app labels for [packages] on [Dispatchers.IO], reusing
     * cached entries for the active locale. Returns a map of `packageName -> label`
     * for installed packages whose label was resolved.
     */
    suspend fun resolveInstalledLabels(packages: Collection<String>): Map<String, String> {
        if (packages.isEmpty()) return emptyMap()
        ensureLocaleFresh()
        val missing = packages.filter { !cache.containsKey(it) && it != "system" }
        if (missing.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                for (pkg in missing) {
                    cache.computeIfAbsent(pkg) { loadInstalledLabel(pkg) }
                }
            }
        }
        return buildMap(packages.size) {
            for (pkg in packages) {
                val entry = cache[pkg] as? InstalledLabelResult.Installed ?: continue
                val label = entry.label?.takeIf { !it.equals(pkg, ignoreCase = true) } ?: continue
                put(pkg, label)
            }
        }
    }

    /**
     * Resolves module detail `scope` entries using two-tier resolution (installed
     * PackageManager label > static Chinese/English fallback > raw package name),
     * lifting installed targets first.
     */
    internal suspend fun resolveDetailScope(scope: List<String>): List<ResolvedScopeTarget> {
        if (scope.isEmpty()) return emptyList()
        ensureLocaleFresh()
        val isChinese = isChineseProvider()
        return withContext(Dispatchers.IO) {
            scope
                .map { pkg ->
                    if (pkg == "android" || pkg == "system") {
                        val result =
                            if (pkg == "android") {
                                cache.computeIfAbsent(pkg) { loadInstalledLabel(pkg) }
                            } else {
                                InstalledLabelResult.NotInstalled
                            }
                        val installedLabel = (result as? InstalledLabelResult.Installed)?.label
                        val display = resolveScopeName(pkg, installedLabel, isChinese)
                        ResolvedScopeTarget(
                            packageName = pkg,
                            label = display,
                            installed = true,
                        )
                    } else {
                        val result = cache.computeIfAbsent(pkg) { loadInstalledLabel(pkg) }
                        when (result) {
                            is InstalledLabelResult.Installed -> {
                                val display = resolveScopeName(pkg, result.label, isChinese)
                                ResolvedScopeTarget(
                                    packageName = pkg,
                                    label = display,
                                    installed = true,
                                )
                            }

                            InstalledLabelResult.NotInstalled -> {
                                val display = resolveScopeName(pkg, null, isChinese)
                                ResolvedScopeTarget(
                                    packageName = pkg,
                                    label = display,
                                    installed = false,
                                )
                            }
                        }
                    }
                }.sortedByDescending { it.installed }
        }
    }
}
