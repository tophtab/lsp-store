package io.github.tophtab.lspstore.data.device

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import io.github.tophtab.lspstore.domain.model.InstalledModule

internal class AndroidInstalledPackageSource(
    private val context: Context,
) : InstalledPackageSource {
    override val environmentKey: String
        get() = "${Build.VERSION.SDK_INT}:${context.resources.configuration.locales.toLanguageTags()}"

    // Enumerate without metadata/providers: one large Binder reply with those
    // flags can fail the entire list. Expensive fields stay in per-package reads.
    override fun allPackages(trackedPackages: Set<String>): List<InstalledPackageCandidate> =
        context.packageManager.getInstalledPackagesCompat().map { pkg ->
            candidate(pkg, requireLabel = pkg.packageName in trackedPackages)
        }

    override fun packageNamed(packageName: String): InstalledPackageCandidate? =
        try {
            candidate(context.packageManager.getPackageInfoCompat(packageName), requireLabel = true)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    private fun candidate(
        pkg: PackageInfo,
        requireLabel: Boolean,
    ): InstalledPackageCandidate {
        val app = pkg.applicationInfo
        val fallback =
            InstalledModule(
                packageName = pkg.packageName,
                versionCode = pkg.longVersionCode,
                versionName = pkg.versionName,
                label = pkg.packageName,
                isXposedModule = false,
                description = null,
                minSdk = app?.minSdkVersion ?: 0,
                targetSdk = app?.targetSdkVersion ?: 0,
                lastUpdateTime = pkg.lastUpdateTime,
            )
        return InstalledPackageCandidate(
            packageName = pkg.packageName,
            fingerprint =
                PackageFingerprint(
                    versionCode = pkg.longVersionCode,
                    versionName = pkg.versionName,
                    lastUpdateTime = pkg.lastUpdateTime,
                    sourceDir = app?.sourceDir,
                    splitSourceDirs = app?.splitSourceDirs?.toList().orEmpty(),
                    environment = environmentKey,
                    minSdk = app?.minSdkVersion ?: 0,
                    targetSdk = app?.targetSdkVersion ?: 0,
                    flags = app?.flags ?: 0,
                    nativeLibraryDir = app?.nativeLibraryDir,
                ),
            fallback = fallback,
            requireLabel = requireLabel,
            read = {
                if (app == null) {
                    InstalledPackageRead(fallback, reusable = false, labelLoaded = false)
                } else {
                    read(pkg, app, requireLabel)
                }
            },
        )
    }

    private fun read(
        pkg: PackageInfo,
        app: ApplicationInfo,
        requireLabel: Boolean,
    ): InstalledPackageRead {
        val pm = context.packageManager
        val extras =
            runCatching {
                pm.getPackageInfoCompat(pkg.packageName, PackageManager.GET_META_DATA or PackageManager.GET_PROVIDERS)
            }.getOrNull()
        val meta = extras?.applicationInfo?.metaData
        val legacy =
            meta != null && (
                meta.containsKey(ModuleMarker.META_XPOSED_MODULE) ||
                    meta.containsKey(ModuleMarker.META_XPOSED_MIN_VERSION)
            )
        val provider =
            extras?.providers?.any {
                it.name == ModuleMarker.XPOSED_PROVIDER
            } == true
        return resolvePackageRead(
            packageName = pkg.packageName,
            versionCode = pkg.longVersionCode,
            versionName = pkg.versionName,
            lastUpdateTime = pkg.lastUpdateTime,
            minSdk = app.minSdkVersion,
            targetSdk = app.targetSdkVersion,
            reflectedPrimaryCpuAbi =
                runCatching {
                    primaryCpuAbiField?.get(app) as? String
                }.getOrNull(),
            nativeLibraryDir = app.nativeLibraryDir,
            debuggable = app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            hasExtras = extras?.applicationInfo != null,
            hasLegacyMeta = legacy,
            hasLibXposedProvider = provider,
            descriptionResult = runCatching { meta?.getString(ModuleMarker.META_XPOSED_DESCRIPTION) },
            readArchiveMarker = { ModuleMarker.readArchiveMarker(app.sourceDir, app.splitSourceDirs) },
            requireLabel = requireLabel,
            loadLabel = { runCatching { pm.getApplicationLabel(app).toString() } },
        )
    }

    private companion object {
        val primaryCpuAbiField by lazy {
            runCatching { ApplicationInfo::class.java.getField("primaryCpuAbi") }.getOrNull()
        }
    }
}

internal fun resolvePackageRead(
    packageName: String,
    versionCode: Long,
    versionName: String?,
    lastUpdateTime: Long,
    minSdk: Int,
    targetSdk: Int,
    reflectedPrimaryCpuAbi: String?,
    nativeLibraryDir: String?,
    debuggable: Boolean,
    hasExtras: Boolean,
    hasLegacyMeta: Boolean,
    hasLibXposedProvider: Boolean,
    descriptionResult: Result<String?>,
    readArchiveMarker: () -> ModuleMarker.ArchiveMarker?,
    requireLabel: Boolean,
    loadLabel: () -> Result<String>,
): InstalledPackageRead {
    val marker = if (hasLibXposedProvider) ModuleMarker.ArchiveMarker.NONE else readArchiveMarker()
    val hasLegacy = hasLegacyMeta || marker == ModuleMarker.ArchiveMarker.LEGACY
    val hasModern = marker == ModuleMarker.ArchiveMarker.MODERN
    val isXposedModule = hasLegacy || hasLibXposedProvider || hasModern
    val shouldLoadLabel = requireLabel || isXposedModule
    val label = if (shouldLoadLabel) loadLabel() else Result.success(packageName)
    val module =
        ScannedPackage(
            packageName = packageName,
            label = label.getOrDefault(packageName),
            versionCode = versionCode,
            versionName = versionName,
            hasLegacyXposedMeta = hasLegacy,
            hasLibXposedProvider = hasLibXposedProvider,
            hasModernMarker = hasModern,
            description = descriptionResult.getOrNull(),
            minSdk = minSdk,
            targetSdk = targetSdk,
            reflectedPrimaryCpuAbi = reflectedPrimaryCpuAbi,
            nativeLibraryDir = nativeLibraryDir,
            debuggable = debuggable,
            lastUpdateTime = lastUpdateTime,
        ).toInstalledModule()
    return InstalledPackageRead(
        module = module,
        reusable = hasExtras && marker != null && label.isSuccess && descriptionResult.isSuccess,
        labelLoaded = shouldLoadLabel && label.isSuccess,
    )
}
