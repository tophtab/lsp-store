package io.github.tophtab.lspstore.domain.model

import kotlinx.serialization.Serializable
import java.util.UUID

/** How an installation or update was triggered inside LSP Store. */
@Serializable
enum class InstallSource {
    /** Started by the user from a module detail page or a single Installed row. */
    MANUAL,

    /** Started by the user through "Update all" on the Installed tab. */
    BATCH,

    /** Started silently in the background by automatic root updates. */
    AUTO,
}

/**
 * One locally recorded install/update attempt initiated by LSP Store.
 *
 * Stored as lightweight metadata only (no changelog snapshots): release notes
 * are fetched on demand so cross-version updates can show every intermediate
 * release without inflating local storage.
 */
@Serializable
data class InstallHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val repoPackageName: String,
    val packageName: String,
    val title: String,
    val action: InstallAction,
    val source: InstallSource = InstallSource.MANUAL,
    val succeeded: Boolean,
    val previousVersionCode: Long? = null,
    val previousVersionName: String? = null,
    val previousReleaseTag: String? = null,
    val versionCode: Long = 0L,
    val versionName: String = "",
    val releaseTag: String? = null,
    val assetName: String = "",
    val timestamp: Long,
    val errorMessage: String? = null,
)

/**
 * Classifies an install attempt from the previously installed package and the
 * target/landed version metadata.
 */
fun resolveInstallHistoryAction(
    previousVersionCode: Long?,
    previousVersionName: String?,
    previousReleaseTag: String?,
    targetVersionCode: Long,
    targetVersionName: String?,
    targetReleaseTag: String?,
): InstallAction {
    if (previousVersionCode == null) return InstallAction.INSTALL
    if (targetVersionCode > previousVersionCode) return InstallAction.UPDATE
    if (targetVersionCode < previousVersionCode) return InstallAction.DOWNGRADE
    val prevName = previousVersionName.orEmpty().replace(' ', '_')
    val nextName = targetVersionName.orEmpty().replace(' ', '_')
    if (prevName.isNotEmpty() && nextName.isNotEmpty() && prevName != nextName) {
        return InstallAction.UPDATE
    }
    if (!previousReleaseTag.isNullOrBlank() && !targetReleaseTag.isNullOrBlank() &&
        previousReleaseTag != targetReleaseTag
    ) {
        return InstallAction.UPDATE
    }
    return InstallAction.REINSTALL
}
