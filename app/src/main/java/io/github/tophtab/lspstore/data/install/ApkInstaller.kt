package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.runProcess
import java.io.File

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val TAG = "LspStoreInstall"
private const val PER_USER_RANGE = 100_000
private val USER_INFO_REGEX = Regex("""UserInfo\{(\d+):(.*):([0-9a-fA-F]+)\}(.*)""")

/** One Android user profile parsed from `pm list users`. */
data class AndroidUserProfile(
    val id: Int,
    val name: String,
    val running: Boolean = true,
)

internal fun parsePmListUsers(output: String): List<AndroidUserProfile> =
    output.lineSequence()
        .mapNotNull { line ->
            val match = USER_INFO_REGEX.find(line) ?: return@mapNotNull null
            val id = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val name = match.groupValues[2].trim()
            val running = match.groupValues[4].contains("running", ignoreCase = true)
            AndroidUserProfile(id = id, name = name, running = running)
        }
        .distinctBy { it.id }
        .sortedBy { it.id }
        .toList()

internal fun resolveInstallTargetUsers(
    selectedUserIds: Set<Int>,
    currentUserId: Int,
): List<Int> = if (selectedUserIds.isEmpty()) listOf(currentUserId) else selectedUserIds.sorted()

/** Result of an install or uninstall request. */
sealed interface InstallOutcome {
    /** Privileged (root) operation finished in-process. */
    data object Completed : InstallOutcome

    /** Handed to the device's installer/uninstaller UI. */
    data object DelegatedToSystem : InstallOutcome

    data class Failure(val message: String) : InstallOutcome
}

/** Keep queued interactive installs until the user returns to the store. */
class InstallForegroundState {
    private val resumed = MutableStateFlow(false)
    val isResumed: Boolean get() = resumed.value

    fun setResumed(value: Boolean) { resumed.value = value }

    suspend fun awaitResumed() { resumed.first { it } }
}

/** Runs su/pm without letting a stuck permission prompt own the install queue forever. */
internal suspend fun installerCommandSucceeded(
    command: List<String>,
    logDirectory: File,
    timeoutMs: Long = 120_000L,
): Boolean {
    val result = runProcess(command, timeoutMs, logDirectory) ?: return false
    return result.exitCode == 0 || result.output.lineSequence().any { it.trim().equals("Success", ignoreCase = true) }
}

/** Builds the su/pm install command targeting one specific Android user ID. */
internal fun buildSilentInstallCommand(
    file: File,
    userId: Int,
): List<String> = listOf("su", "-c", "pm install -r -d --user $userId ${shellQuote(file.absolutePath)}")

internal fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

interface ApkInstallDriver {
    val canLaunchUi: Boolean get() = true
    suspend fun install(
        file: File,
        useRoot: Boolean,
        allowUi: Boolean = true,
        targetUserIds: Set<Int> = emptySet(),
    ): InstallOutcome
    suspend fun invalidateDownload(asset: ReleaseAsset)
    suspend fun awaitForeground() {}
}

class ApkInstaller(
    context: Context,
    private val downloadManager: DownloadManager,
) : ApkInstallDriver {
    private val context: Context = context.applicationContext
    val foregroundState = InstallForegroundState()
    override val canLaunchUi: Boolean get() = foregroundState.isResumed

    val installedPackages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val packageChanges = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun currentUserId(): Int = Process.myUid() / PER_USER_RANGE

    suspend fun isRootAvailable(timeoutMs: Long = 15_000L): Boolean =
        runProcess(listOf("su", "-c", "id"), timeoutMs)?.output?.contains("uid=0") == true

    suspend fun listUserProfiles(timeoutMs: Long = 15_000L): List<AndroidUserProfile> {
        val current = currentUserId()
        val result = runProcess(listOf("su", "-c", "pm list users"), timeoutMs)
        val parsed = result?.takeIf { it.exitCode == 0 }?.output?.let(::parsePmListUsers).orEmpty()
        return parsed.ifEmpty { listOf(AndroidUserProfile(id = current, name = "", running = true)) }
    }

    /**
     * Hands [file] to the privileged path or the device's installer app.
     *
     * Whether the APK may replace what is installed (signature, downgrade, ABI,
     * ...) is the installer's and PackageManager's call, not ours: rooted users
     * may run a patched installer that accepts a different signing key, and
     * blocking it here would take that choice away.
     *
     * The caller records the hand-off itself (bounding package and version in a
     * `PendingInstall`), because a delegated install returns no result here.
     */
    override suspend fun install(
        file: File,
        useRoot: Boolean,
        allowUi: Boolean,
        targetUserIds: Set<Int>,
    ): InstallOutcome {
        // Privileged path (komi's InstallerType.ROOT): su installs the APK without
        // any system confirmation UI.
        if (useRoot && installSilently(file, targetUserIds)) {
            return InstallOutcome.Completed
        }
        if (!allowUi) {
            return InstallOutcome.Failure(context.getString(R.string.installer_silent_failed))
        }

        // Default path (komi's InstallerType.DEFAULT): hand the APK to the user's
        // installer of choice. InstallerX/Dhizuku/AppManager all sit on this intent,
        // so no PackageInstaller session is created from this process.
        return runCatching {
            foregroundState.awaitResumed()
            delegateToInstaller(file)
        }.getOrElse {
            if (it is kotlin.coroutines.cancellation.CancellationException) throw it
            Log.w(TAG, "Cannot launch installer", it)
            InstallOutcome.Failure(context.getString(R.string.installer_launch_failed))
        }
    }

    /**
     * Removes [packageName], preferring the privileged path when [useRoot] is
     * set.
     *
     * Like [install], an unavailable or failed su falls back to the system
     * uninstaller instead of leaving the user with nothing. The fallback always
     * opens the confirmation page: a normal app cannot delete a package itself.
     */
    suspend fun uninstall(packageName: String, useRoot: Boolean): InstallOutcome {
        if (useRoot && uninstallSilently(packageName)) {
            return InstallOutcome.Completed
        }
        return runCatching {
            delegateToSystemUninstaller(packageName)
            InstallOutcome.DelegatedToSystem
        }.getOrElse {
            Log.w(TAG, "Cannot open uninstaller", it)
            InstallOutcome.Failure(context.getString(R.string.installer_uninstall_launch_failed))
        }
    }

    /**
     * Reports a delegated install that the store confirmed landed (package
     * broadcast or a resume-time rescan). The PACKAGE_ADDED broadcast is not
     * delivered to manifest receivers while the app is in the background
     * (Android 8+), so this is the one completion signal every path shares.
     */
    fun confirmInstalled(packageName: String) {
        installedPackages.tryEmit(packageName)
    }

    /** A package change that is not an install completion of ours. */
    fun notifyPackageChanged(packageName: String) {
        packageChanges.tryEmit(packageName)
    }

    private fun delegateToInstaller(file: File): InstallOutcome {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) == null) {
            return InstallOutcome.Failure(context.getString(R.string.installer_no_handler))
        }
        context.startActivity(intent)
        return InstallOutcome.DelegatedToSystem
    }

    private fun delegateToSystemUninstaller(packageName: String) {
        val intent = Intent(Intent.ACTION_DELETE, "package:$packageName".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private suspend fun installSilently(file: File, targetUserIds: Set<Int>): Boolean {
        val targets = resolveInstallTargetUsers(targetUserIds, currentUserId())
        return targets.all { userId ->
            installerCommandSucceeded(
                command = buildSilentInstallCommand(file, userId),
                logDirectory = context.cacheDir,
            )
        }
    }

    private suspend fun uninstallSilently(packageName: String): Boolean {
        // The installed list is scanned for the calling user, so removal is
        // scoped to that user's copy as well.
        val userId = currentUserId()
        return installerCommandSucceeded(
            command = listOf("su", "-c", "pm uninstall --user $userId ${shellQuote(packageName)}"),
            logDirectory = context.cacheDir,
        )
    }

    override suspend fun invalidateDownload(asset: ReleaseAsset) {
        downloadManager.invalidate(downloadManager.keyOf(asset))
    }

    override suspend fun awaitForeground() { foregroundState.awaitResumed() }
}
