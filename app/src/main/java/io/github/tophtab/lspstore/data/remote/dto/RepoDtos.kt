package io.github.tophtab.lspstore.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ModuleListResponseDto(
    val modules: List<ModuleListItemDto> = emptyList(),
    val pageCount: Int = 1,
)

@Serializable
data class ModuleListItemDto(
    val name: String,
    val description: String? = null,
    val summary: String? = null,
    val url: String? = null,
    val homepageUrl: String? = null,
    val sourceUrl: String? = null,
    val updatedAt: String? = null,
    val stargazerCount: Int = 0,
    val firstContributor: String? = null,
    val firstContributorAvatarUrl: String? = null,
    val latestRelease: String? = null,
    val latestBetaRelease: String? = null,
    val latestSnapshotRelease: String? = null,
    val latestReleaseTime: String? = null,
    val latestBetaReleaseTime: String? = null,
    val latestSnapshotReleaseTime: String? = null,
)

/**
 * Lightweight shape of `/modules.json`. The official LSPosed Manager downloads
 * this single file as its full repository index; we only decode the fields the
 * list/card UI needs and ignore readme/release payloads.
 */
@Serializable
data class FullModuleIndexDto(
    val name: String,
    val description: String? = null,
    val summary: String? = null,
    val url: String? = null,
    val homepageUrl: String? = null,
    val sourceUrl: String? = null,
    val updatedAt: String? = null,
    val stargazerCount: Int = 0,
    val collaborators: List<CollaboratorDto> = emptyList(),
    val latestRelease: String? = null,
    val latestBetaRelease: String? = null,
    val latestSnapshotRelease: String? = null,
    val latestReleaseTime: String? = null,
    val latestBetaReleaseTime: String? = null,
    val latestSnapshotReleaseTime: String? = null,
)

/** `/modules.json` entry with the release download counts the popularity ranking needs. */
@Serializable
data class PopularIndexDto(
    val name: String,
    val description: String? = null,
    val summary: String? = null,
    val url: String? = null,
    val homepageUrl: String? = null,
    val sourceUrl: String? = null,
    val updatedAt: String? = null,
    val createdAt: String? = null,
    val stargazerCount: Int = 0,
    val hide: Boolean = false,
    val collaborators: List<CollaboratorDto>? = null,
    val releases: List<PopularReleaseDto>? = null,
    val latestRelease: String? = null,
    val latestBetaRelease: String? = null,
    val latestSnapshotRelease: String? = null,
    val latestReleaseTime: String? = null,
    val latestBetaReleaseTime: String? = null,
    val latestSnapshotReleaseTime: String? = null,
)

@Serializable
data class PopularReleaseDto(
    val publishedAt: String? = null,
    val createdAt: String? = null,
    val releaseAssets: List<PopularAssetDto>? = null,
)

@Serializable
data class PopularAssetDto(
    val downloadCount: Long = 0,
)

@Serializable
data class OnlineModuleDto(
    val name: String,
    val description: String? = null,
    val url: String? = null,
    val homepageUrl: String? = null,
    val collaborators: List<CollaboratorDto> = emptyList(),
    val additionalAuthors: List<AdditionalAuthorDto> = emptyList(),
    val summary: String? = null,
    val sourceUrl: String? = null,
    val scope: List<String>? = null,
    val releases: List<ReleaseDto> = emptyList(),
    val betaReleases: List<ReleaseDto> = emptyList(),
    val snapshotReleases: List<ReleaseDto> = emptyList(),
    val latestRelease: String? = null,
    val latestBetaRelease: String? = null,
    val latestSnapshotRelease: String? = null,
    val latestReleaseTime: String? = null,
    val latestBetaReleaseTime: String? = null,
    val latestSnapshotReleaseTime: String? = null,
    val updatedAt: String? = null,
    val stargazerCount: Int = 0,
    val readmeHTML: String? = null,
)

@Serializable
data class CollaboratorDto(
    val login: String? = null,
    val name: String? = null,
)

@Serializable
data class AdditionalAuthorDto(
    val name: String? = null,
)

@Serializable
data class ReleaseDto(
    val name: String? = null,
    val url: String? = null,
    val createdAt: String? = null,
    val publishedAt: String? = null,
    val tagName: String? = null,
    val isPrerelease: Boolean = false,
    val description: String? = null,
    @SerialName("descriptionHTML")
    val descriptionHtml: String? = null,
    val releaseAssets: List<ReleaseAssetDto> = emptyList(),
)

@Serializable
data class ReleaseAssetDto(
    val name: String? = null,
    val contentType: String? = null,
    val downloadUrl: String? = null,
    val downloadCount: Int = 0,
    val size: Long = 0,
    val originalDownloadUrl: String? = null,
)
