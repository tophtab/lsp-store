package io.github.tophtab.lspstore.data.remote

import io.github.tophtab.lspstore.data.remote.dto.CollaboratorDto
import io.github.tophtab.lspstore.data.remote.dto.FullModuleIndexDto
import io.github.tophtab.lspstore.data.remote.dto.ModuleListItemDto
import io.github.tophtab.lspstore.data.remote.dto.OnlineModuleDto
import io.github.tophtab.lspstore.data.remote.dto.ReleaseAssetDto
import io.github.tophtab.lspstore.data.remote.dto.ReleaseDto
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.ModuleVersion
import io.github.tophtab.lspstore.domain.model.Release
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.parseInstantOrNull
import io.github.tophtab.lspstore.domain.model.sanitizeHttpUrl

/**
 * Converts the single-file `/modules.json` payload into the same list DTO used by
 * the paginated index, so the cache format stays unchanged.
 */
fun FullModuleIndexDto.toModuleListItem(): ModuleListItemDto =
    ModuleListItemDto(
        name = this.name,
        description = this.description,
        summary = summary,
        url = url,
        homepageUrl = homepageUrl,
        sourceUrl = sourceUrl,
        updatedAt = updatedAt,
        stargazerCount = stargazerCount,
        firstContributor = collaborators.firstContributor(),
        firstContributorAvatarUrl = collaborators.firstContributorAvatarUrl(),
        latestRelease = latestRelease,
        latestBetaRelease = latestBetaRelease,
        latestSnapshotRelease = latestSnapshotRelease,
        latestReleaseTime = latestReleaseTime,
        latestBetaReleaseTime = latestBetaReleaseTime,
        latestSnapshotReleaseTime = latestSnapshotReleaseTime,
        scope = normalizeScope(scope),
    )

internal fun normalizeScope(scope: List<String>?): List<String> {
    if (scope.isNullOrEmpty()) return emptyList()
    return scope.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
}

/** The first collaborator's GitHub login, which is also what the avatar URL is built from. */
private fun List<CollaboratorDto>.firstLogin(): String? = firstOrNull()?.login?.takeIf { it.isNotBlank() }

private fun List<CollaboratorDto>.firstContributor(): String? = firstLogin() ?: firstOrNull()?.name?.takeIf { it.isNotBlank() }

private fun List<CollaboratorDto>.firstContributorAvatarUrl(): String? = firstLogin()?.let { "https://github.com/$it.png?size=200" }

fun ModuleListItemDto.toModule(): Module =
    buildModule(
        name,
        description,
        summary,
        url,
        homepageUrl,
        sourceUrl,
        updatedAt,
        stargazerCount,
        firstContributor,
        firstContributorAvatarUrl,
        latestRelease,
        latestBetaRelease,
        latestSnapshotRelease,
        latestReleaseTime,
        latestBetaReleaseTime,
        latestSnapshotReleaseTime,
        normalizeScope(scope),
    )

fun OnlineModuleDto.toModule(): Module =
    buildModule(
        name,
        description,
        summary,
        url,
        homepageUrl,
        sourceUrl,
        updatedAt,
        stargazerCount,
        collaborators.firstContributor(),
        collaborators.firstContributorAvatarUrl(),
        latestRelease,
        latestBetaRelease,
        latestSnapshotRelease,
        latestReleaseTime,
        latestBetaReleaseTime,
        latestSnapshotReleaseTime,
        normalizeScope(scope),
    )

private fun buildModule(
    name: String,
    description: String?,
    summary: String?,
    url: String?,
    homepageUrl: String?,
    sourceUrl: String?,
    updatedAt: String?,
    stars: Int,
    contributor: String?,
    contributorAvatarUrl: String?,
    latestRelease: String?,
    latestBetaRelease: String?,
    latestSnapshotRelease: String?,
    latestReleaseTime: String?,
    latestBetaReleaseTime: String?,
    latestSnapshotReleaseTime: String?,
    scope: List<String>,
): Module =
    Module(
        packageName = name,
        title = description?.takeIf { it.isNotBlank() } ?: name,
        summary = summary?.takeIf { it.isNotBlank() },
        url = sanitizeHttpUrl(url),
        homepageUrl = sanitizeHttpUrl(homepageUrl),
        sourceUrl = sanitizeHttpUrl(sourceUrl),
        updatedAt = parseInstantOrNull(updatedAt),
        stars = stars,
        contributor = contributor,
        contributorAvatarUrl = contributorAvatarUrl,
        latestRelease = ModuleVersion.parse(latestRelease),
        latestBetaRelease = ModuleVersion.parse(latestBetaRelease),
        latestSnapshotRelease = ModuleVersion.parse(latestSnapshotRelease),
        latestReleaseTime = latestReleaseTime,
        latestBetaReleaseTime = latestBetaReleaseTime,
        latestSnapshotReleaseTime = latestSnapshotReleaseTime,
        scope = scope,
    )

fun OnlineModuleDto.toDetail(): ModuleDetail =
    ModuleDetail(
        module = toModule(),
        readmeHtml = readmeHTML,
        collaborators =
            (
                collaborators.mapNotNull { it.displayName() } +
                    additionalAuthors.mapNotNull { it.name?.takeIf(String::isNotBlank) }
            ).distinct(),
        scope = normalizeScope(scope),
        releases = releases.map { it.toRelease() },
        betaReleases = betaReleases.map { it.toRelease() },
        snapshotReleases = snapshotReleases.map { it.toRelease() },
        sourceUrl = sanitizeHttpUrl(sourceUrl),
        homepageUrl = sanitizeHttpUrl(homepageUrl),
    )

private fun CollaboratorDto.displayName(): String? = name?.takeIf { it.isNotBlank() } ?: login?.takeIf { it.isNotBlank() }

fun ReleaseDto.toRelease(): Release =
    Release(
        tagName = tagName.orEmpty(),
        name = name?.takeIf { it.isNotBlank() },
        url = url,
        isPrerelease = isPrerelease,
        publishedAt = parseInstantOrNull(publishedAt ?: createdAt),
        descriptionHtml = descriptionHtml ?: description,
        version = ModuleVersion.parse(tagName),
        assets = releaseAssets.map { it.toAsset() },
    )

private fun ReleaseAssetDto.toAsset(): ReleaseAsset =
    ReleaseAsset(
        name = name.orEmpty(),
        downloadUrl = downloadUrl.orEmpty(),
        fallbackUrl = originalDownloadUrl?.takeIf { it.isNotBlank() },
        size = size,
        downloadCount = downloadCount,
        contentType = contentType,
    )
