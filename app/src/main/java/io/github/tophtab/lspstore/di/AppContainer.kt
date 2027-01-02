package io.github.tophtab.lspstore.di

import android.content.Context
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.backup.LibraryBackupStore
import io.github.tophtab.lspstore.data.backup.SettingsBackup
import io.github.tophtab.lspstore.data.device.AutostartReminder
import io.github.tophtab.lspstore.data.device.DeviceProfileProvider
import io.github.tophtab.lspstore.data.device.LauncherIcon
import io.github.tophtab.lspstore.data.device.ScopeLabelResolver
import io.github.tophtab.lspstore.data.device.getPackageInfoCompat
import io.github.tophtab.lspstore.data.install.ApkExportStore
import io.github.tophtab.lspstore.data.install.ApkInstaller
import io.github.tophtab.lspstore.data.install.DownloadCleanupScheduler
import io.github.tophtab.lspstore.data.install.DownloadManager
import io.github.tophtab.lspstore.data.install.DownloadRetention
import io.github.tophtab.lspstore.data.install.DownloadSlots
import io.github.tophtab.lspstore.data.install.InstallConfirmation
import io.github.tophtab.lspstore.data.install.InstallExecution
import io.github.tophtab.lspstore.data.install.InstallForegroundState
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.install.ModuleInstallCoordinator
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.install.assetCacheKey
import io.github.tophtab.lspstore.data.install.isAssetCacheKey
import io.github.tophtab.lspstore.data.probe.RangeProbe
import io.github.tophtab.lspstore.data.remote.DownloadMirrorState
import io.github.tophtab.lspstore.data.remote.DownloadMirrorTester
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.MirrorTester
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.remote.createProbeHttpClient
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import io.github.tophtab.lspstore.data.remote.createStorageJson
import io.github.tophtab.lspstore.data.remote.createTranslationHttpClient
import io.github.tophtab.lspstore.data.remote.createWebDavHttpClient
import io.github.tophtab.lspstore.data.repository.ExploreRepository
import io.github.tophtab.lspstore.data.repository.ExploreRepositoryImpl
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepository
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepositoryImpl
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepository
import io.github.tophtab.lspstore.data.repository.InstalledModulesRepositoryImpl
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepositoryImpl
import io.github.tophtab.lspstore.data.repository.ModuleRepository
import io.github.tophtab.lspstore.data.repository.ModuleRepositoryImpl
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepositoryImpl
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepositoryImpl
import io.github.tophtab.lspstore.data.translation.TranslationRepository
import io.github.tophtab.lspstore.data.update.UpdateNotifier
import io.github.tophtab.lspstore.data.update.UpdateScheduler
import io.github.tophtab.lspstore.data.webdav.AndroidWebDavCredentialStore
import io.github.tophtab.lspstore.data.webdav.CredentialStore
import io.github.tophtab.lspstore.data.webdav.OkHttpWebDavClient
import io.github.tophtab.lspstore.data.webdav.WebDavSyncCoordinator
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.UpdateMode
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.usecase.BackgroundUpdateCheck
import io.github.tophtab.lspstore.domain.usecase.BatchFailureKind
import io.github.tophtab.lspstore.domain.usecase.BatchInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.DEFAULT_PENDING_MAX_AGE_MS
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PendingSettlement
import io.github.tophtab.lspstore.domain.usecase.PrepareModuleInstallUseCase
import io.github.tophtab.lspstore.domain.usecase.ResolveVariantUseCase
import io.github.tophtab.lspstore.domain.usecase.asModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.checkPendingInstalls
import io.github.tophtab.lspstore.domain.usecase.pendingInstallLanded
import io.github.tophtab.lspstore.domain.usecase.settlePendingInstall
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import io.github.tophtab.lspstore.domain.variant.DeviceProfile
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

class AppContainer(
    context: Context,
) {
    val appContext: Context = context.applicationContext
    private val json: Json = createJson()
    private val storageJson: Json = createStorageJson()

    /** Single shared connection pool and dispatcher reused across all HTTP clients and Coil. */
    internal val sharedOkHttpClient: OkHttpClient by lazy { createSharedOkHttpClient(appContext.cacheDir) }

    val mirrorState: MirrorState = MirrorState(initiallyLoaded = false)
    val downloadMirrorState: DownloadMirrorState = DownloadMirrorState(initiallyLoaded = false)
    private val httpClient: OkHttpClient by lazy { createHttpClient(sharedOkHttpClient) }

    /** P1: SDK + ABI immediately, vendor OS / LSPosed API after the startup refresh. */
    val deviceProfileProvider: DeviceProfileProvider = DeviceProfileProvider(appContext)
    val deviceProfileFlow = deviceProfileProvider.profile

    /** Vendor ROMs with their own autostart switch; AOSP/Pixel needs no reminder. */
    val autostartReminder: AutostartReminder by lazy { AutostartReminder() }
    val deviceProfile: DeviceProfile
        get() = deviceProfileProvider.profile.value

    /** P2: ranged probes with cache; failures degrade to the file-name layer. */
    private val probeHttpClient: OkHttpClient by lazy { createProbeHttpClient(sharedOkHttpClient) }
    private val variantProbe: ApkProbe by lazy {
        RangeProbe(probeHttpClient, appContext.cacheDir, json, downloadMirrorState)
    }
    val resolveVariantUseCase: ResolveVariantUseCase by lazy { ResolveVariantUseCase(variantProbe) }

    val moduleRepository: ModuleRepository by lazy {
        ModuleRepositoryImpl(appContext, LsposedRepoApi(httpClient, mirrorState, json), json)
    }
    val scopeLabelResolver: ScopeLabelResolver by lazy { ScopeLabelResolver(appContext) }
    val installedRepository: InstalledModulesRepository by lazy {
        InstalledModulesRepositoryImpl(
            appContext,
            json,
            trackedPackages = {
                val links = runCatchingCancellable { libraryRepository.links.first() }.getOrDefault(emptyMap())
                val states = runCatchingCancellable { libraryRepository.variantStates.first() }.getOrDefault(emptyMap())
                buildSet(links.size + states.size) {
                    addAll(links.keys)
                    states.values.forEach { state -> state.activePackage?.let(::add) }
                }
            },
        )
    }
    private val credentialStore: CredentialStore = AndroidWebDavCredentialStore()
    val settingsRepository: SettingsRepository = SettingsRepositoryImpl(appContext, credentialStore)

    /** True while InstalledViewModel is running a foreground batch update. */
    val batchInstallRunning: MutableStateFlow<Boolean> = MutableStateFlow(false)

    /**
     * Latest "max concurrent downloads" value, mirrored so [DownloadSlots] can
     * read it without suspending at every acquire.
     */
    private val maxConcurrentDownloadsState = MutableStateFlow(DownloadSlots.DEFAULT_LIMIT)

    /** One gate for batch updates and module page installs. */
    private val downloadSlots: DownloadSlots = DownloadSlots { maxConcurrentDownloadsState.value }

    val libraryRepository: LibraryRepository = LibraryRepositoryImpl(appContext, storageJson)
    val installHistoryRepository: InstallHistoryRepository by lazy { InstallHistoryRepositoryImpl(appContext, json) }
    val exploreRepository: ExploreRepository by lazy { ExploreRepositoryImpl(appContext) }
    val libraryBackupStore: LibraryBackupStore by lazy { LibraryBackupStore(appContext) }
    val pendingInstallRepository: PendingInstallRepository =
        PendingInstallRepositoryImpl(appContext, storageJson)
    val apkExportStore: ApkExportStore by lazy {
        ApkExportStore(
            appContext,
            location = { settingsRepository.downloadLocation.first() },
            retentionWeeks = { settingsRepository.downloadRetentionWeeks.first() },
        )
    }

    /** WebDAV keeps its own client: no disk cache and no automatic redirects. */
    private val webDavHttpClient: OkHttpClient by lazy { createWebDavHttpClient(sharedOkHttpClient) }

    /**
     * Manual, launch, worker, configuration and conflict-resolution triggers all
     * go through this one coordinator; its mutex serializes them.
     */
    val webDavSyncCoordinator: WebDavSyncCoordinator by lazy {
        WebDavSyncCoordinator(
            settings = settingsRepository,
            library = libraryRepository,
            credentials = credentialStore,
            clientFactory = { endpoint -> OkHttpWebDavClient(endpoint, webDavHttpClient) },
            applyRestoredSettings = ::applyRestoredSettings,
        )
    }

    /**
     * Non-DataStore side effects of a downloaded settings payload. The
     * preference flows already update theme, mirror and the settings screen.
     */
    private suspend fun applyRestoredSettings(
        previous: SettingsBackup,
        backup: SettingsBackup,
    ) = applyRestoredSettingsEffects(
        previous = previous,
        backup = backup,
        readUpdateMode = { settingsRepository.updateMode.first() },
        setLauncherHidden = { LauncherIcon.setHidden(appContext, it) },
        syncUpdateSchedule = { mode, intervalHours, wifiOnly, reset ->
            UpdateScheduler.sync(appContext, mode, intervalHours, wifiOnly, reset)
        },
        syncDownloadCleanup = { DownloadCleanupScheduler.sync(appContext, it) },
        cleanupExpiredDownloads = ::cleanupExpiredDownloads,
    )

    val installForegroundState: InstallForegroundState = InstallForegroundState()
    val downloadManager: DownloadManager by lazy {
        DownloadManager(appContext, apkExportStore, { sharedOkHttpClient }, downloadMirrorState)
    }
    val installer: ApkInstaller by lazy { ApkInstaller(appContext, downloadManager, installForegroundState) }
    private val systemInstallSerializer: SystemInstallSerializer = SystemInstallSerializer()

    /**
     * Application-lifetime scope for installs started from a module page. It is
     * deliberately not tied to any ViewModel: pressing back mid-download must not
     * cancel the install (komi keeps it running too).
     */
    private val installScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val appScope: CoroutineScope get() = installScope

    val aiConfig: AiConfigStore by lazy { AiConfigStore(appContext, installScope, credentialStore) }
    val aiClient: AiClient by lazy { AiClient(aiConfig, sharedOkHttpClient, storageJson) }
    val moduleAi: ModuleAiService by lazy {
        ModuleAiService(
            appContext,
            aiClient,
            installedRepository,
        ) { deviceProfileProvider.profile.value }
    }

    private suspend fun readInstalledOrNull(packageName: String): InstalledModule? = runCatchingCancellable { installedRepository.getInstalledModule(packageName) }.getOrNull()

    val installTaskRegistry = InstallTaskRegistry(initiallyReady = false)
    private val installConfirmation by lazy {
        InstallConfirmation(
            libraryRepository,
            pendingInstallRepository,
            installTaskRegistry,
            systemInstallSerializer,
            history = installHistoryRepository,
            onSettled = ::onInstallSettled,
            readInstalled = ::readInstalledOrNull,
        )
    }
    private val installExecution by lazy {
        InstallExecution(
            installer,
            settingsRepository,
            libraryRepository,
            pendingInstallRepository,
            systemInstallSerializer,
            installTaskRegistry,
            installConfirmation,
            history = installHistoryRepository,
            inProgressMessage = { appContext.getString(R.string.error_install_in_progress, it) },
        )
    }

    init {
        installScope.launch(Dispatchers.IO) {
            val restored =
                runCatchingCancellable { pendingInstallRepository.pending.first().values }
                    .getOrDefault(emptyList())
            installTaskRegistry.restore(restored)
        }
        // Mirror the setting once at startup and whenever it changes. The gate
        // itself is a plain lambda read, so no download waits on DataStore.
        installScope.launch {
            settingsRepository.maxConcurrentDownloads
                .catch { /* Keep last known limit if DataStore throws IOException. */ }
                .collect { value ->
                    maxConcurrentDownloadsState.value = value
                }
        }
    }

    /** Download → installer chain shared by every module page. */
    val moduleInstallCoordinator: ModuleInstallCoordinator by lazy {
        ModuleInstallCoordinator(
            context = appContext,
            scope = installScope,
            downloadManager = downloadManager,
            downloadSlots = downloadSlots,
            libraryRepository = libraryRepository,
            registry = installTaskRegistry,
            execution = installExecution,
            history = installHistoryRepository,
            readInstalled = ::readInstalledOrNull,
            onDownloadReleased = ::scheduleZeroRetentionCleanup,
        )
    }

    private val translationHttpClient: OkHttpClient by lazy {
        createTranslationHttpClient(sharedOkHttpClient)
    }
    val translationRepository: TranslationRepository by lazy {
        TranslationRepository(translationHttpClient, settingsRepository, json)
    }
    val mirrorTester: MirrorTester by lazy { MirrorTester(httpClient) }
    val downloadMirrorTester: DownloadMirrorTester by lazy { DownloadMirrorTester(probeHttpClient, json) }

    private fun createPrepareModuleInstallUseCase(useForegroundService: Boolean) =
        PrepareModuleInstallUseCase(
            moduleRepository = moduleRepository,
            libraryRepository = libraryRepository,
            downloadManager = downloadManager,
            resolveVariant = resolveVariantUseCase,
            deviceProfile = { deviceProfile },
            context = appContext,
            useForegroundService = useForegroundService,
        )

    /** "Update all": concurrent downloads, serialized installs. */
    val batchInstallUseCase: BatchInstallUseCase by lazy {
        createBatchInstallUseCase(source = InstallSource.BATCH, allowUi = true)
    }

    /** "Update all" for the background check: a non-root install just fails. */
    private val backgroundBatchInstallUseCase: BatchInstallUseCase by lazy {
        createBatchInstallUseCase(source = InstallSource.AUTO, allowUi = false)
    }

    private fun createBatchInstallUseCase(
        source: InstallSource,
        allowUi: Boolean,
    ): BatchInstallUseCase {
        val delegate = installExecution.asModuleInstaller(allowUi = allowUi, source = source)
        val selfPackage = appContext.packageName
        return BatchInstallUseCase(
            prepareInstall = createPrepareModuleInstallUseCase(useForegroundService = allowUi),
            installPrepared =
                if (allowUi) {
                    delegate
                } else {
                    ModuleInstaller { prepared ->
                        // Replacing LSP Store itself kills this process before batchInstall returns;
                        // stamp the cooldown right before self-install so the restarted worker does not rerun.
                        val info = prepared.info
                        if (info.module.packageName == selfPackage || info.installed.packageName == selfPackage) {
                            settingsRepository.setLastBackgroundCheckAt(System.currentTimeMillis())
                        }
                        delegate.install(prepared)
                    }
                },
            abandonDownload = ::abandonDownload,
            downloadSlots = downloadSlots,
            registry = installTaskRegistry,
            onPrepareFailure = { info, detail -> recordUpdatePrepareFailure(source, info, detail) },
            formatError = { error, kind ->
                val fallback =
                    if (kind == BatchFailureKind.DOWNLOAD) {
                        R.string.detail_download_failed
                    } else {
                        R.string.error_install_failed
                    }
                error.toUserMessage(appContext, fallback)
            },
        )
    }

    suspend fun recordUpdatePrepareFailure(
        source: InstallSource,
        info: UpdateInfo,
        errorMessage: String?,
    ) {
        installHistoryRepository.record(
            InstallHistoryEntry.create(
                repoPackageName = info.module.packageName,
                packageName = info.installed.packageName,
                title = info.module.title.ifBlank { info.module.packageName },
                source = source,
                succeeded = false,
                previousVersionCode = info.installed.versionCode,
                previousVersionName = info.installed.versionName,
                versionCode = info.latest.versionCode,
                versionName = info.latest.versionName,
                releaseTag = info.latest.raw,
                timestamp = System.currentTimeMillis(),
                errorMessage = errorMessage,
            ),
        )
    }

    val updateNotifier by lazy { UpdateNotifier(appContext) }

    /** One periodic cycle: refresh, find updates, install silently or notify. */
    val backgroundUpdateCheck: BackgroundUpdateCheck by lazy {
        BackgroundUpdateCheck(
            moduleRepository = moduleRepository,
            installedRepository = installedRepository,
            libraryRepository = libraryRepository,
            pendingRepository = pendingInstallRepository,
            settingsRepository = settingsRepository,
            installer = installer,
            batchInstall = backgroundBatchInstallUseCase,
            coordinator = moduleInstallCoordinator,
            notifier = updateNotifier,
            selfPackage = appContext.packageName,
            prunePending = { installed -> prunePendingInstalls(installed) },
        )
    }

    /**
     * Finishes one delegated install: records the variant outcome, releases the
     * install slot and persisted pending state, then tells the UI to refresh.
     *
     * The record is written here, from the persisted [io.github.tophtab.lspstore.domain.model.PendingInstall],
     * and not from a screen: the completion signal may arrive while no detail or
     * installed screen is composed (background broadcast, resume after a
     * system-installer round trip).
     */
    suspend fun completePendingInstall(
        packageName: String,
        expected: PendingInstall? = null,
    ) {
        val pending = expected ?: pendingInstallRepository.pending.first()[packageName] ?: return
        if (installConfirmation.confirm(pending)) installer.confirmInstalled(packageName)
    }

    suspend fun cancelPendingInstall(
        packageName: String,
        expected: PendingInstall? = null,
    ) {
        val pending = expected ?: pendingInstallRepository.pending.first()[packageName] ?: return
        installConfirmation.cancel(pending) {
            pending.downloadKey?.let { downloadManager.invalidate(it) }
        }
    }

    /**
     * Applies the retention policy to both exported APKs and idle private
     * working copies, while leaving active transfers and pending installs intact.
     */
    suspend fun cleanupExpiredDownloads() {
        downloadManager.deleteExpired(
            retentionWeeks = { settingsRepository.downloadRetentionWeeks.first() },
            pendingKeys = ::pendingDownloadKeys,
            activeKeys = ::activeInstallDownloadKeys,
        )
    }

    private fun activeInstallDownloadKeys(): Set<String> =
        installTaskRegistry.runs.value.values
            .mapNotNull { it.asset?.let(::assetCacheKey) }
            .toSet()

    private fun PendingInstall.downloadKeys(): List<String> =
        listOfNotNull(
            downloadKey?.takeIf(::isAssetCacheKey),
            target?.asset?.let(::assetCacheKey),
        )

    private suspend fun pendingDownloadKeys(): Set<String> =
        pendingInstallRepository.pending
            .first()
            .values
            .flatMap { it.downloadKeys() }
            .toSet()

    private suspend fun onInstallSettled(pending: PendingInstall) {
        pending.downloadKeys().distinct().forEach { key ->
            runCatchingCancellable { cleanupZeroRetentionDownload(key) }
        }
    }

    private suspend fun cleanupZeroRetentionDownload(key: String) {
        if (!isAssetCacheKey(key)) return
        if (DownloadRetention.normalize(settingsRepository.downloadRetentionWeeks.first()) != 0) return
        downloadManager.deleteWorkingCopy(
            key = key,
            pendingKeys = ::pendingDownloadKeys,
            activeKeys = ::activeInstallDownloadKeys,
        )
    }

    private fun scheduleZeroRetentionCleanup(key: String) {
        if (!isAssetCacheKey(key)) return
        installScope.launch {
            runCatchingCancellable { cleanupZeroRetentionDownload(key) }
        }
    }

    private fun abandonDownload(asset: ReleaseAsset) {
        val key = downloadManager.keyOf(asset)
        downloadManager.cancel(key)
        scheduleZeroRetentionCleanup(key)
    }

    /**
     * Removes a package through su when the root switch is on, otherwise (or
     * when su fails) through the system uninstaller's confirmation page. Both
     * the installed list and the module page share this decision so the two
     * uninstall buttons cannot drift apart.
     */
    suspend fun uninstallModule(packageName: String): InstallOutcome = installer.uninstall(packageName, settingsRepository.installMode.first())

    /**
     * Handles one package broadcast. Only a pending package is interesting:
     * [PACKAGE_ADDED]/[PACKAGE_REPLACED] settle it when the device now runs the
     * target, [PACKAGE_FULLY_REMOVED] drops it without recording success, and an
     * unrelated package must not release the install slot.
     */
    suspend fun onPackageEvent(
        packageName: String,
        removed: Boolean,
    ) {
        scopeLabelResolver.invalidate(packageName)
        val pending =
            runCatchingCancellable { pendingInstallRepository.pending.first()[packageName] }
                .getOrNull()
        if (removed) {
            if (pending != null) cancelPendingInstall(packageName, pending)
            installer.notifyPackageChanged(packageName)
            return
        }
        if (pending == null) {
            // Some other app installed or replaced: refresh the list, but never
            // touch the pending hand-off or the install slot.
            installer.notifyPackageChanged(packageName)
            return
        }
        // A package broadcast is about one package, so a cheap PackageManager
        // lookup is enough; a full installed scan here would run on every event
        // of an update-all.
        val packageInfo =
            runCatching {
                appContext.packageManager.getPackageInfoCompat(packageName)
            }.getOrNull()
        if (
            pendingInstallLanded(
                pending = pending,
                installedVersionCode = packageInfo?.longVersionCode,
                installedLastUpdateTime = packageInfo?.lastUpdateTime,
                installedVersionName = packageInfo?.versionName,
            )
        ) {
            completePendingInstall(packageName, pending)
        } else {
            if (
                installForegroundState.isResumed &&
                pending.createdAt > 0L &&
                System.currentTimeMillis() - pending.createdAt > ABANDONED_PENDING_MS
            ) {
                cancelPendingInstall(packageName, pending)
            }
            // PackageManager can lag the broadcast, so the installed list is
            // worth rescanning even while the hand-off stays pending.
            installer.notifyPackageChanged(packageName)
        }
        // The broadcast is the installer's own proof that it closed, so the slot
        // is free even when PackageManager has not caught up yet.
        systemInstallSerializer.markCompleted(packageName, InstallTaskRegistry.idOf(pending))
    }

    suspend fun prunePendingInstalls(installed: List<InstalledModule>): List<PendingInstall> {
        val entries =
            pendingInstallRepository.pending
                .first()
                .values
                .toList()
        val states = libraryRepository.variantStates.first()
        return settleAndPrune(entries, states, installed)
    }

    /** Opening a detail page only reconciles hand-offs and records for that module. */
    suspend fun prunePendingInstallsForModule(repoPackage: String): List<PendingInstall> {
        val entries =
            pendingInstallRepository.pending.first().values.filter {
                (it.repoPackageName ?: it.packageName) == repoPackage
            }
        val states = libraryRepository.variantStates.first().filterKeys { it == repoPackage }
        val names =
            (
                entries.map { it.packageName } +
                    states.values.mapNotNull {
                        it.confirmedInstall?.packageName
                    }
            ).toSet()
        val installed = names.mapNotNull { installedRepository.getInstalledModule(it) }
        return settleAndPrune(entries, states, installed)
    }

    private suspend fun settleAndPrune(
        entries: List<PendingInstall>,
        states: Map<String, ModuleVariantState>,
        installed: List<InstalledModule>,
    ): List<PendingInstall> {
        val byPackage = installed.associateBy { it.packageName }
        val reached = mutableListOf<PendingInstall>()
        entries.forEach { entry ->
            // DEFAULT_PENDING_MAX_AGE_MS is 24h, so entries older than that are safe to expire even in background.
            when (settlePendingInstall(entry, byPackage[entry.packageName], System.currentTimeMillis(), DEFAULT_PENDING_MAX_AGE_MS, allowAbandonment = true)) {
                PendingSettlement.LANDED -> {
                    completePendingInstall(entry.packageName, entry)
                    reached += entry
                }

                PendingSettlement.ABANDONED -> {
                    cancelPendingInstall(entry.packageName, entry)
                }

                PendingSettlement.PENDING -> {}
            }
        }
        // Drop invalid local source records as soon as a scan observes a replacement.
        states.forEach { (repo, state) ->
            val record = state.confirmedInstall ?: return@forEach
            val match = byPackage[record.packageName]
            if (!record.matches(match) && !record.matches(installConfirmation.installed(record.packageName))) {
                libraryRepository.invalidateConfirmedInstall(repo, record)
            }
        }
        return reached
    }

    /**
     * Finishes delegated installs when the app comes back to the foreground.
     *
     * `PACKAGE_ADDED` is an implicit broadcast: manifest receivers do not get it
     * while the app is backgrounded (Android 8+), which is exactly the state an
     * external installer puts us in. Querying target packages on resume is the
     * only reliable completion signal, so pending installs are reconciled here.
     */
    suspend fun reconcilePendingInstalls(
        retries: Int = 3,
        retryDelayMs: Long = 1200L,
        abandonAfterMs: Long = ABANDONED_PENDING_MS,
        abandonUnresolved: Boolean = false,
        snapshot: Collection<PendingInstall>? = null,
    ) {
        val entries =
            snapshot ?: pendingInstallRepository.pending
                .first()
                .values
                .toList()
        var unresolved = emptyList<PendingInstall>()
        var unreadable = emptySet<String>()
        repeat(retries) { attempt ->
            val current = pendingInstallRepository.pending.first()
            val pendingInstalls = entries.filter { current[it.packageName] == it }
            if (pendingInstalls.isEmpty()) return
            val stillOpen = mutableListOf<PendingInstall>()
            val checks =
                checkPendingInstalls(
                    pendingInstalls,
                    installedRepository::getInstalledModule,
                    System.currentTimeMillis(),
                    abandonAfterMs,
                    installForegroundState.isResumed,
                )
            unreadable = checks.filterNot { it.readable }.map { it.pending.packageName }.toSet()
            checks.forEach { check ->
                val pending = check.pending
                when (check.settlement) {
                    PendingSettlement.LANDED -> {
                        completePendingInstall(pending.packageName, pending)
                    }

                    PendingSettlement.ABANDONED -> {
                        if (installForegroundState.isResumed) {
                            cancelPendingInstall(pending.packageName, pending)
                        }
                    }

                    PendingSettlement.PENDING -> {
                        stillOpen += pending
                    }
                }
            }
            unresolved = stillOpen
            if (stillOpen.isEmpty()) return
            if (attempt < retries - 1) kotlinx.coroutines.delay(retryDelayMs)
        }
        // The device never reported the target, so the hand-off was dismissed or
        // cancelled. Keeping the entry would hide the update prompt (pending
        // packages are filtered out of the update list) until it ages out, so it
        // is dropped here: no result is recorded and the module keeps its state.
        // `abandonUnresolved` is used after the installer returns to the app,
        // where "still not installed" can only mean the dialog was cancelled.
        val now = System.currentTimeMillis()
        unresolved.forEach { pending ->
            if (pending.packageName in unreadable) return@forEach
            val expired =
                abandonUnresolved ||
                    (pending.createdAt > 0L && now - pending.createdAt > abandonAfterMs)
            if (expired && installForegroundState.isResumed) {
                cancelPendingInstall(pending.packageName, pending)
            }
        }
    }

    /**
     * Runs when the app comes back to the foreground after an installer round
     * trip. A cancelled installer screen sends no broadcast but does close, so
     * this is where its slot and pending entry are released.
     */
    suspend fun reconcileAfterInstallerReturn(returningTasks: Set<String>) {
        if (!installForegroundState.isResumed) return
        val entries =
            pendingInstallRepository.pending
                .first()
                .values
                .filter { InstallTaskRegistry.idOf(it) in returningTasks }
        entries.forEach {
            if (!installForegroundState.isResumed) return
            systemInstallSerializer.markCompleted(it.packageName, InstallTaskRegistry.idOf(it))
        }
        reconcilePendingInstalls(
            retries = 4,
            retryDelayMs = 800L,
            abandonUnresolved = true,
            snapshot = entries,
        )
    }

    private companion object {
        /**
         * Grace period before an unresolved pending install is treated as
         * abandoned. Long enough to cover PackageManager lag on a slow device
         * right after the installer returns.
         */
        const val ABANDONED_PENDING_MS: Long = 60_000L
    }
}

internal suspend fun applyRestoredSettingsEffects(
    previous: SettingsBackup,
    backup: SettingsBackup,
    readUpdateMode: suspend () -> UpdateMode,
    setLauncherHidden: suspend (Boolean) -> Unit,
    syncUpdateSchedule: suspend (UpdateMode, Int, Boolean, Boolean) -> Unit,
    syncDownloadCleanup: suspend (Int) -> Unit,
    cleanupExpiredDownloads: suspend () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) = withContext(ioDispatcher) {
    runCatchingCancellable { setLauncherHidden(backup.hideLauncherIcon) }
    val effectiveUpdateMode = readUpdateMode()
    syncUpdateSchedule(
        effectiveUpdateMode,
        backup.checkIntervalHours,
        backup.wifiOnly,
        UpdateScheduler.scheduleChanged(
            previousMode = previous.updateMode,
            previousIntervalHours = previous.checkIntervalHours,
            previousWifiOnly = previous.wifiOnly,
            nextMode = effectiveUpdateMode,
            nextIntervalHours = backup.checkIntervalHours,
            nextWifiOnly = backup.wifiOnly,
        ),
    )
    syncDownloadCleanup(backup.downloadRetentionWeeks)
    cleanupExpiredDownloads()
}
