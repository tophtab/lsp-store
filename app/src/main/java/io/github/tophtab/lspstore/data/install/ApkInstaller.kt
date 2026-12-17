package io.github.tophtab.lspstore.data.install

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import java.io.File
import java.util.concurrent.TimeUnit

// komi-store's AndroidInstaller hands the APK to the device's installer of record
// through a plain VIEW intent; nothing here targets a specific installer app.
internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"

private const val TAG = "LspStoreInstall"

/** Hidden UserHandle constant; uid = userId * range + appId. */
private const val PER_USER_RANGE = 100_000

/**
 * Result of an install request.
 *
 * Mirrors komi-store's `InstallOutcome`: the default (non-root) path hands the
 * APK to whatever installer the device has registered for APKs and therefore
 * never learns the final result itself - [DelegatedToSystem]. Only a privileged
 * install reports [Completed] directly.
 */
sealed interface InstallOutcome {
    /** A privileged (root) install finished in-process. */
    data object Completed : InstallOutcome

    /** The APK was handed to the device's installer app (InstallerX, system installer, ...). */
    data object DelegatedToSystem : InstallOutcome

    data class Failure(val message: String) : InstallOutcome
}

/**
 * Result of an uninstall request.
 *
 * A non-privileged caller has no in-process result: the system uninstaller owns
 * the confirmation page, and [PackageEventReceiver] reports the removal.
 */
sealed interface UninstallOutcome {
    /** su removed the package in-process. */
    data object Completed : UninstallOutcome

    /** The package was handed to the system uninstaller confirmation page. */
    data object DelegatedToSystem : UninstallOutcome

    data class Failure(val message: String) : UninstallOutcome
}

interface ApkInstallDriver {
    val canLaunchUi: Boolean get() = true
    suspend fun install(file: File, useRoot: Boolean, allowUi: Boolean = true): InstallOutcome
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

    /**
     * Packages the system reported as installed/removed, forwarded by
     * [PackageEventReceiver]. Delegated installs have no other completion signal.
     */
    val installedPackages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /**
     * Any add/replace/remove the system reported, including packages this store
     * did not install. The list rescans on it without claiming an install
     * finished.
     */
    val packageChanges = MutableSharedFlow<String>(extraBufferCapacity = 8)

    suspend fun isRootAvailable(timeoutMs: Long = 15_000L): Boolean = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            try {
                val finished = runInterruptible {
                    process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                }
                if (!finished) return@withContext false
                process.inputStream.bufferedReader().use { it.readText() }.contains("uid=0")
            } finally {
                if (process.isAlive) process.destroyForcibly()
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.outputStream.close() }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }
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
    ): InstallOutcome {
        // Privileged path (komi's InstallerType.ROOT): su installs the APK without
        // any system confirmation UI.
        if (useRoot && installSilently(file)) {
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
    suspend fun uninstall(packageName: String, useRoot: Boolean): UninstallOutcome {
        if (useRoot && uninstallSilently(packageName)) {
            return UninstallOutcome.Completed
        }
        return runCatching {
            delegateToSystemUninstaller(packageName)
            UninstallOutcome.DelegatedToSystem
        }.getOrElse {
            Log.w(TAG, "Cannot open uninstaller", it)
            UninstallOutcome.Failure(context.getString(R.string.installer_uninstall_launch_failed))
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

    private suspend fun installSilently(file: File): Boolean = installerCommandSucceeded(
        command = listOf("su", "-c", "pm install -r -d ${shellQuote(file.absolutePath)}"),
        logDirectory = context.cacheDir,
    )

    private suspend fun uninstallSilently(packageName: String): Boolean {
        // The installed list is scanned for the calling user, so removal is
        // scoped to that user's copy as well.
        val userId = Process.myUid() / PER_USER_RANGE
        return installerCommandSucceeded(
            command = listOf("su", "-c", "pm uninstall --user $userId ${shellQuote(packageName)}"),
            logDirectory = context.cacheDir,
        )
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    suspend fun clearDownloads() {
        downloadManager.clearAll()
    }

    override suspend fun invalidateDownload(asset: ReleaseAsset) {
        downloadManager.invalidate(downloadManager.keyOf(asset))
    }

    override suspend fun awaitForeground() { foregroundState.awaitResumed() }

    suspend fun downloadsSizeBytes(): Long = downloadManager.downloadedBytes()
}
