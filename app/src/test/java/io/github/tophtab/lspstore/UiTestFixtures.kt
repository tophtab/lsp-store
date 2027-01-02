package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.ResolvedInstallTarget
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import java.time.Instant

internal fun uiAsset(
    name: String = "module.apk",
    downloads: Int = 0,
    size: Long = 1_024,
    baseUrl: String = "https://example.test",
    fallbackUrl: String? = null,
    contentType: String? = null,
): ReleaseAsset = ReleaseAsset(name, "$baseUrl/$name", fallbackUrl, size, downloads, contentType)

internal fun uiModule(
    packageName: String = "module",
    title: String = packageName,
    summary: String? = null,
    stars: Int = 0,
    updatedAt: Instant? = null,
    latest: String? = "2-new",
    latestBeta: String? = null,
    latestSnapshot: String? = null,
    latestTime: String? = null,
    latestBetaTime: String? = null,
    latestSnapshotTime: String? = null,
    contributor: String? = null,
    scope: List<String> = emptyList(),
): Module =
    Module(
        packageName = packageName,
        title = title,
        summary = summary,
        url = null,
        homepageUrl = null,
        sourceUrl = null,
        updatedAt = updatedAt,
        stars = stars,
        contributor = contributor,
        contributorAvatarUrl = null,
        latestRelease = ModuleVersion.parse(latest),
        latestBetaRelease = ModuleVersion.parse(latestBeta),
        latestSnapshotRelease = ModuleVersion.parse(latestSnapshot),
        latestReleaseTime = latestTime,
        latestBetaReleaseTime = latestBetaTime,
        latestSnapshotReleaseTime = latestSnapshotTime,
        scope = scope,
    )

internal fun uiInstalled(
    packageName: String = "module",
    label: String = packageName,
    code: Long = 1,
    name: String? = "old",
    xposed: Boolean = true,
    updatedAt: Long = 0,
    description: String? = null,
): InstalledModule =
    InstalledModule(
        packageName = packageName,
        versionCode = code,
        versionName = name,
        label = label,
        isXposedModule = xposed,
        description = description,
        lastUpdateTime = updatedAt,
    )

internal fun uiRelease(
    tag: String = "2-new",
    names: List<String> = listOf("module.apk"),
    isPrerelease: Boolean = false,
    publishedAt: Instant? = null,
    descriptionHtml: String? = "Release notes",
    name: String? = tag,
): Release =
    Release(
        tagName = tag,
        name = name,
        url = null,
        isPrerelease = isPrerelease,
        publishedAt = publishedAt,
        descriptionHtml = descriptionHtml,
        version = ModuleVersion.parse(tag),
        assets = names.map { uiAsset(it) },
    )

internal fun uiDetail(
    module: Module = uiModule(),
    readme: String? = null,
    releases: List<Release> = listOf(uiRelease()),
    betaReleases: List<Release> = emptyList(),
    snapshotReleases: List<Release> = emptyList(),
): ModuleDetail =
    ModuleDetail(
        module,
        readme,
        emptyList(),
        emptyList(),
        releases,
        betaReleases,
        snapshotReleases,
        null,
        null,
    )

internal fun uiUpdate(
    packageName: String = "module",
    installedPackage: String = packageName,
    latest: String = "2-new",
    installedCode: Long = 1,
    installedName: String = "old",
): UpdateInfo {
    val module = uiModule(packageName = packageName, title = packageName.substringAfterLast('.'), latest = latest)
    return UpdateInfo(
        module = module,
        installed = uiInstalled(installedPackage, code = installedCode, name = installedName),
        latest = module.latestRelease!!,
    )
}

internal fun uiTarget(
    tag: String = "15-1.5",
    asset: ReleaseAsset = uiAsset("mod-1.5.apk", baseUrl = "https://example.invalid", size = 10),
    publishedAt: String? = "2026-11-15T00:00:00Z",
    apkPackage: String? = "io.example.mod",
    apkCode: Long? = 15,
    apkName: String? = "1.5",
): ResolvedInstallTarget =
    ResolvedInstallTarget(
        releaseTag = tag,
        releaseVersion = ModuleVersion.parse(tag),
        publishedAt = publishedAt,
        asset = asset,
        signature = VariantSignature.ofAsset(asset.name),
        apkPackageName = apkPackage,
        apkVersionCode = apkCode,
        apkVersionName = apkName,
    )

internal fun uiPending(
    packageName: String = "com.example.mod",
    repoPackage: String? = packageName,
    versionCode: Long = 10L,
    versionName: String = "1.1",
    createdAt: Long = 1_000L,
    previousLastUpdateTime: Long? = null,
    taskId: String? = null,
    target: ResolvedInstallTarget? = null,
    source: InstallSource = InstallSource.MANUAL,
): PendingInstall =
    PendingInstall(
        packageName = packageName,
        repoPackageName = repoPackage,
        title = packageName,
        versionCode = versionCode,
        versionName = versionName,
        assetName = target?.asset?.name ?: "module.apk",
        createdAt = createdAt,
        taskId = taskId,
        target = target,
        previousLastUpdateTime = previousLastUpdateTime,
        source = source,
    )
