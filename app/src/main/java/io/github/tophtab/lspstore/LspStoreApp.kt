package io.github.tophtab.lspstore

import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import io.github.tophtab.lspstore.data.device.LauncherIcon
import io.github.tophtab.lspstore.data.device.PackageIconFetcher
import io.github.tophtab.lspstore.data.device.PackageIconKeyer
import io.github.tophtab.lspstore.data.install.DownloadCleanupScheduler
import io.github.tophtab.lspstore.data.install.PackageEventReceiver
import io.github.tophtab.lspstore.data.remote.DownloadMirrorSettings
import io.github.tophtab.lspstore.data.remote.requireHttps
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.data.webdav.WebDavSyncScheduler
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class LspStoreApp :
    Application(),
    ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    /** Outlives any single screen/receiver; used for install bookkeeping. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val foregroundWebDavSyncStarted =
        java.util.concurrent.atomic
            .AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ContextCompat.registerReceiver(
            this,
            PackageEventReceiver(),
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        applyMirror()
        launchStartup {
            val settings = container.settingsRepository
            LauncherIcon.setHidden(this@LspStoreApp, settings.hideLauncherIcon.first())
            UpdateScheduler.sync(
                context = this@LspStoreApp,
                mode = settings.updateMode.first(),
                intervalHours = settings.checkIntervalHours.first(),
                wifiOnly = settings.wifiOnly.first(),
                reset = false,
            )
            val weeks = settings.downloadRetentionWeeks.first()
            DownloadCleanupScheduler.sync(this@LspStoreApp, weeks)
            container.cleanupExpiredDownloads()
        }
        launchStartup {
            val settings = container.settingsRepository.webDavSettings.first()
            val enabled = settings.autoSync && settings.isConfigured
            WebDavSyncScheduler.sync(this@LspStoreApp, enabled, settings.intervalHours, reset = false)
        }
        launchStartup { container.reconcilePendingInstalls() }
        launchStartup { seedVariantStates() }
        launchStartup { dropNotApplicableVerdicts() }
        launchStartup { container.deviceProfileProvider.refresh() }
        launchStartup {
            // Disposable caches moved to cacheDir; drop any leftovers in filesDir once.
            java.io.File(filesDir, "module_index.json").delete()
            java.io.File(filesDir, "installed_modules.json").delete()
        }
    }

    /** Runs at most once per process when the UI opens, never on cold background worker wakes. */
    fun triggerForegroundWebDavSync() {
        if (!foregroundWebDavSyncStarted.compareAndSet(false, true)) return
        launchStartup {
            val settings = container.settingsRepository.webDavSettings.first()
            if (settings.autoSync && settings.isConfigured) {
                container.webDavSyncCoordinator.sync()
            }
        }
    }

    /** Async package icons plus SVG support and a browser UA for CDN badges. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader
            .Builder(this)
            .components {
                add(SvgDecoder.Factory())
                add(PackageIconFetcher.Factory())
                add(PackageIconKeyer())
            }.okHttpClient {
                container.sharedOkHttpClient
                    .newBuilder()
                    .cache(null)
                    .followSslRedirects(false)
                    .requireHttps()
                    .addInterceptor { chain ->
                        chain.proceed(
                            chain
                                .request()
                                .newBuilder()
                                .header("User-Agent", BROWSER_UA)
                                .header(
                                    "Accept",
                                    "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8",
                                ).build(),
                        )
                    }.build()
            }.build()

    private fun launchStartup(block: suspend () -> Unit) {
        appScope.launch { runCatchingCancellable { block() } }
    }

    private suspend fun seedVariantStates() {
        val prefs = getSharedPreferences(VARIANT_PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_VARIANT_SEED_DONE, false)) return
        container.libraryRepository.migratePreferredVariants()
        val installed = container.installedRepository.getInstalledModules()
        val states = container.libraryRepository.variantStates.first()
        val links = container.libraryRepository.links.first()
        val now = System.currentTimeMillis()
        val seeds =
            buildMap {
                installed.filter { it.isXposedModule }.forEach { module ->
                    val repoPackage = links[module.packageName] ?: module.packageName
                    if (repoPackage !in states && repoPackage !in this) {
                        put(
                            repoPackage,
                            ModuleVariantState(
                                status = ModuleVariantState.Status.TRUSTED,
                                signature = VariantSignature.of(module),
                                updatedAt = now,
                            ),
                        )
                    }
                }
            }
        container.libraryRepository.seedVariantStates(seeds)
        prefs.edit { putBoolean(KEY_VARIANT_SEED_DONE, true) }
    }

    private suspend fun dropNotApplicableVerdicts() {
        val prefs = getSharedPreferences(VARIANT_PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_VERDICT_CLEANUP_DONE, false)) return
        container.libraryRepository.dropNotApplicableVerdicts()
        prefs.edit { putBoolean(KEY_VERDICT_CLEANUP_DONE, true) }
    }

    private fun applyMirror() {
        appScope.launch {
            try {
                runCatchingCancellable {
                    container.settingsRepository.preferredMirror.collect { host ->
                        container.mirrorState.preferred = host
                    }
                }
            } finally {
                // Ensure waiters never block forever if collection fails.
                container.mirrorState.preferred = container.mirrorState.preferred
            }
        }
        appScope.launch {
            try {
                runCatchingCancellable {
                    combine(
                        container.settingsRepository.downloadMirror,
                        container.settingsRepository.customDownloadMirror,
                        container.settingsRepository.downloadMirrorOrder,
                        ::DownloadMirrorSettings,
                    ).collect { settings ->
                        container.downloadMirrorState.update(settings)
                    }
                }
            } finally {
                // Ensure waiters never block forever if collection fails.
                container.downloadMirrorState.update(container.downloadMirrorState.settings)
            }
        }
    }

    private companion object {
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36 LSPStore/1.0"
        const val VARIANT_PREFS = "variant_state"
        const val KEY_VARIANT_SEED_DONE = "variant_seed_done"
        const val KEY_VERDICT_CLEANUP_DONE = "not_applicable_verdict_cleanup_done"
    }
}
