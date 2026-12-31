package io.github.tophtab.lspstore.ui.screens.installed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.di.AppContainer
import io.github.tophtab.lspstore.domain.model.InstallSource
import io.github.tophtab.lspstore.domain.model.InstalledCopies
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.RepositoryIndex
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.domain.model.tracksPreReleases
import io.github.tophtab.lspstore.domain.usecase.BatchInstallPhase
import io.github.tophtab.lspstore.domain.usecase.InstalledListPreferences
import io.github.tophtab.lspstore.domain.usecase.installedListSnapshots
import io.github.tophtab.lspstore.domain.variant.InstalledVariantHint
import io.github.tophtab.lspstore.ui.CatalogLoader
import io.github.tophtab.lspstore.ui.reportUninstallOutcome
import io.github.tophtab.lspstore.ui.toUserMessage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How often a visible screen re-checks pending installs that never landed. */
private const val PENDING_RECONCILE_MS = 30_000L

/** The link picker is a quick search, not a browse screen. */
internal const val LINK_PICKER_LIMIT = 50

internal data class LinkPickerSearchResult(
    val query: String,
    val results: List<Module>,
)

internal fun linkPickerResults(
    query: String,
    modules: List<Module>,
): List<Module> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return modules.take(LINK_PICKER_LIMIT)
    return modules
        .asSequence()
        .filter {
            it.title.contains(trimmed, ignoreCase = true) ||
                it.packageName.contains(trimmed, ignoreCase = true)
        }.take(LINK_PICKER_LIMIT)
        .toList()
}

/** Cancels superseded link-picker searches before they can publish stale results. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun linkPickerSearchResults(
    modules: Flow<List<Module>>,
    query: Flow<String?>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): Flow<LinkPickerSearchResult> =
    combine(modules, query) { currentModules, currentQuery ->
        currentModules to currentQuery
    }.mapLatest { (currentModules, currentQuery) ->
        if (currentQuery == null) {
            null
        } else {
            val matched = withContext(dispatcher) { linkPickerResults(currentQuery, currentModules) }
            LinkPickerSearchResult(currentQuery, matched)
        }
    }.filterNotNull()

@OptIn(ExperimentalCoroutinesApi::class)
class InstalledViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val moduleRepository = container.moduleRepository
    private val installedRepository = container.installedRepository
    private val catalogLoader = CatalogLoader(moduleRepository, installedRepository)
    private val settingsRepository = container.settingsRepository
    private val libraryRepository = container.libraryRepository
    private val pendingRepository: PendingInstallRepository = container.pendingInstallRepository
    private val installer = container.installer

    private val coordinator = container.moduleInstallCoordinator

    private val _state = MutableStateFlow(InstalledUiState())
    val state = _state.asStateFlow()
    val pageState =
        state
            .map(InstalledUiState::withoutProgress)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, InstalledUiState())

    fun rowState(packageName: String) =
        state
            .map {
                it.rowStates[packageName] ?: it.detailRuns[packageName]
            }.distinctUntilChanged()

    private val indexModules = MutableStateFlow<List<Module>>(emptyList())
    private val linkQuery = MutableStateFlow<String?>(null)
    private val installedInput = MutableStateFlow<List<InstalledModule>>(emptyList())
    private val repositoryIndex = MutableStateFlow(RepositoryIndex.build(emptyList()))
    private val installedCopies =
        combine(installedInput, libraryRepository.links) { modules, links ->
            modules to links
        }.mapLatest { (modules, links) ->
            withContext(Dispatchers.Default) { InstalledCopies.build(modules, links) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, InstalledCopies.build(emptyList(), emptyMap()))
    private val preferences =
        combine(
            libraryRepository.skippedUpdates,
            libraryRepository.preReleaseModules,
            libraryRepository.ignoredUpdates,
            libraryRepository.variantStates,
            pendingRepository.pending,
        ) { skipped, preReleases, ignored, variants, pending ->
            InstalledListPreferences(skipped, preReleases, ignored, variants, pending)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, InstalledListPreferences())
    private val preReleases get() = preferences.value.preReleases
    private val ignoredUpdates get() = preferences.value.ignoredUpdates
    private val links get() = installedCopies.value.links
    private var followedCopies: Map<String, InstalledModule> = emptyMap()
    private var loadJob: Job? = null

    private val updateController =
        InstalledUpdateController(
            scope = viewModelScope,
            readState = { _state.value },
            updateState = { transform ->
                _state.update(transform)
                container.batchInstallRunning.value = _state.value.batchRunning
            },
            batchInstall = container.batchInstallUseCase,
            registry = container.installTaskRegistry,
            getDetail = moduleRepository::getDetail,
            resolveVariant = { release, state, installed ->
                container.resolveVariantUseCase.resolve(
                    release = release,
                    state = state,
                    device = container.deviceProfile,
                    expectedPackage = installed.packageName,
                    installed = InstalledVariantHint.of(installed),
                )
            },
            recordFailure = { libraryRepository.recordInstallResult(it, ok = false) },
            recordHistoryFailure = { info, message ->
                container.recordUpdatePrepareFailure(InstallSource.MANUAL, info, message)
            },
            startInstall = coordinator::start,
            cancelInstall = coordinator::cancel,
            reloadInstalled = ::reloadInstalled,
            selfPackage = container.appContext.packageName,
            text = installedUpdateText(container.appContext),
        )

    private val variantController =
        InstalledVariantController(
            scope = viewModelScope,
            readState = { _state.value },
            updateState = { transform -> _state.update(transform) },
            getDetail = moduleRepository::getDetail,
            titleFor = { repoPackage ->
                repositoryIndex.value.byPackage[repoPackage]?.title
                    ?: installedCopies.value.byPackage[repoPackage]?.label
                    ?: repoPackage
            },
            installedFor = { repoPackage ->
                followedCopies[repoPackage]
                    ?: installedCopies.value.forRepo(repoPackage, preferences.value.variantStates[repoPackage]?.activePackage)
            },
            resolveVariant = container.resolveVariantUseCase,
            device = { container.deviceProfile },
            clearPreference = libraryRepository::clearVariantState,
            savePreference = libraryRepository::setExplicitPreference,
            startInstall = coordinator::start,
            text =
                InstalledVariantText(
                    empty = { container.appContext.getString(R.string.installed_variant_empty) },
                    loadFailed = { container.appContext.getString(R.string.installed_variant_load_failed) },
                    saved = { automatic ->
                        container.appContext.getString(
                            if (automatic) R.string.installed_variant_auto_saved else R.string.installed_variant_saved,
                        )
                    },
                ),
        )

    init {
        viewModelScope.launch {
            settingsRepository.installMode.collect { mode ->
                _state.update { it.copy(rootInstall = mode.isPrivileged) }
            }
        }
        viewModelScope.launch {
            // The picker can open before the cached index arrives; keep its
            // results current off the main thread as the user types or the index updates.
            linkPickerSearchResults(indexModules, linkQuery).collect { result ->
                _state.update { current ->
                    val picker = current.linkPicker ?: return@update current
                    if (picker.query != result.query) return@update current
                    current.copy(linkPicker = picker.copy(results = result.results))
                }
            }
        }
        viewModelScope.launch {
            installedListSnapshots(repositoryIndex, installedCopies, preferences).collect { snapshot ->
                followedCopies = snapshot.installedByRepo
                _state.update { it.withSnapshot(snapshot) }
            }
        }
        viewModelScope.launch {
            // Delegated installs (InstallerX, system installer, ...) finish in
            // another app. The completion signal (package broadcast, or the resume
            // reconcile) already recorded the variant outcome and cleared the
            // pending state; here we only refresh what is on screen. The toast
            // itself is emitted once at the root in MainContent.
            installer.installedPackages.collect { _ ->
                reloadInstalled()
            }
        }
        viewModelScope.launch {
            // Removals and external installs (another app, system settings) do
            // not complete a hand-off of ours, but the list should still follow
            // what is on the device. No snackbar: nothing was installed from here.
            installer.packageChanges.collect { reloadInstalled() }
        }
        viewModelScope.launch {
            // Installs started from a module page keep running after returning
            // here, so the row has to show their progress too (and not offer a
            // second update while they are active).
            coordinator.runs.collect { runs ->
                updateController.onRunsChanged(runs)
            }
        }
        viewModelScope.launch {
            // A delegated install whose installer dialog the user dismissed never
            // produces a package event. The resume hook only runs on foreground
            // transitions, so without a periodic re-check the pending entry would
            // keep the row's Update button hidden until the app is restarted.
            while (true) {
                delay(PENDING_RECONCILE_MS)
                if (preferences.value.pending.isEmpty()) continue
                val current = _state.value
                // A batch or active non-pending install may still be waiting for
                // its own hand-off; abandoning the pending entry now would release
                // the install slot too early.
                if (current.batchRunning ||
                    current.detailRuns.values.any { it.phase != BatchInstallPhase.PENDING_CONFIRMATION }
                ) {
                    continue
                }
                container.reconcilePendingInstalls()
            }
        }
        load(force = false)
    }

    fun refresh() {
        load(force = true)
        // Pull-to-refresh is another chance to settle a hand-off the installer
        // never completed (same reconciliation the resume hook runs).
        viewModelScope.launch { container.reconcilePendingInstalls() }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun update(info: UpdateInfo) = updateController.update(info)

    fun updateAll() = updateController.updateAll()

    fun cancelRow(packageName: String) = updateController.cancelRow(packageName)

    fun cancelBatch() = updateController.cancelBatch()

    private suspend fun reloadInstalled() {
        // A package broadcast, an installer hand-off or a root uninstall can
        // land here while PackageManager is still settling, so a failed scan
        // must not escape into viewModelScope: that would crash the app over a
        // refresh the list performs on its own. Keep the current list instead.
        val modules =
            runCatchingCancellable {
                installedRepository.getInstalledModules(force = true)
            }.getOrNull() ?: return
        container.prunePendingInstalls(modules)
        installedInput.value = modules
    }

    /**
     * Uninstalls [packageName] from a row's menu. With the root switch on, su
     * removes the package in-process and the list refreshes without leaving the
     * screen; otherwise the system uninstaller takes over, and its confirmation
     * page is the report.
     */
    fun uninstall(
        packageName: String,
        label: String,
    ) {
        viewModelScope.launch {
            reportUninstallOutcome(
                outcome = container.uninstallModule(packageName),
                completedMessage = container.appContext.getString(R.string.installed_uninstalled, label),
                onCompleted = ::reloadInstalled,
                onMessage = { message -> _state.update { it.copy(message = message) } },
            )
        }
    }

    fun openVariantPicker(
        repoPackageName: String,
        caller: UpdateInfo? = null,
    ) = variantController.openVariantPicker(repoPackageName, caller)

    fun selectVariant(assetName: String?) = variantController.selectVariant(assetName)

    fun dismissVariantPicker() = variantController.dismissVariantPicker()

    /** Opens the repository module search for an installed copy missing from the index. */
    fun openLinkPicker(installedPackage: String) {
        linkQuery.value = ""
        _state.update {
            it.copy(
                linkPicker =
                    InstalledLinkPicker(
                        installedPackage = installedPackage,
                        results = indexModules.value.take(LINK_PICKER_LIMIT),
                    ),
            )
        }
    }

    fun closeLinkPicker() {
        linkQuery.value = null
        _state.update { it.copy(linkPicker = null) }
    }

    fun onLinkQueryChange(query: String) {
        val currentPicker = _state.value.linkPicker ?: return
        if (query == currentPicker.query) return
        linkQuery.value = query
        _state.update { current ->
            val picker = current.linkPicker ?: return@update current
            current.copy(
                linkPicker =
                    picker.copy(
                        query = query,
                        results = if (query.isBlank()) indexModules.value.take(LINK_PICKER_LIMIT) else picker.results,
                    ),
            )
        }
    }

    fun linkModule(repoPackageName: String) {
        val installedPackage = _state.value.linkPicker?.installedPackage ?: return
        viewModelScope.launch {
            // Linking moves the row into the repository list through the same
            // links flow the rest of the page observes.
            libraryRepository.linkModule(installedPackage, repoPackageName)
            linkQuery.value = null
            _state.update {
                it.copy(
                    linkPicker = null,
                    message = container.appContext.getString(R.string.import_linked),
                )
            }
        }
    }

    fun unlinkModule(installedPackage: String) {
        viewModelScope.launch {
            libraryRepository.unlinkModule(installedPackage)
            _state.update { it.copy(message = container.appContext.getString(R.string.import_unlinked)) }
        }
    }

    /**
     * Skips only the version currently shown in [info]. Stored as the repository
     * tag, not the numeric code: many modules reuse one versionCode for every
     * release, and a code-wide skip would hide all future updates.
     */
    fun skipVersion(info: UpdateInfo) {
        viewModelScope.launch {
            libraryRepository.skipUpdate(info.module.packageName, info.latest)
            _state.update {
                it.copy(
                    message =
                        container.appContext.getString(
                            R.string.installed_update_skipped,
                            info.module.title,
                        ),
                )
            }
        }
    }

    /**
     * Toggles pre-release tracking for one module: while it is on, the update
     * check follows that module's pre-release stream instead of only its stable
     * releases. When the stable build is newer than the newest pre-release it
     * still wins, so tracking pre-releases never hides a stable update.
     */
    fun togglePreReleases(repoPackageName: String) {
        val module = repositoryIndex.value.byPackage[repoPackageName] ?: return
        val installedPackage =
            installedCopies.value.byPackage[repoPackageName]?.packageName
                ?: links.entries.firstOrNull { it.value == repoPackageName }?.key
        val enabled = !preReleases.tracksPreReleases(installedPackage, repoPackageName)
        viewModelScope.launch {
            libraryRepository.setPreReleasesEnabled(repoPackageName, enabled)
            if (installedPackage != null && installedPackage != repoPackageName) {
                // Older data may hold the preference under the installed package
                // name; a toggle must update both so the read-back cannot keep a
                // stale "on" entry.
                libraryRepository.setPreReleasesEnabled(installedPackage, false)
            }
            _state.update {
                it.copy(
                    message =
                        container.appContext.getString(
                            if (enabled) {
                                R.string.installed_pre_releases_on
                            } else {
                                R.string.installed_pre_releases_off
                            },
                            module.title,
                        ),
                )
            }
        }
    }

    /**
     * Toggles the per-module update check. Ignored modules stay installed but
     * are left out of the updates list until the user restores them.
     */
    fun toggleIgnoreUpdate(repoPackageName: String) {
        val module = repositoryIndex.value.byPackage[repoPackageName] ?: return
        val installedPackage =
            installedCopies.value.byPackage[repoPackageName]?.packageName
                ?: links.entries.firstOrNull { it.value == repoPackageName }?.key
                ?: repoPackageName
        val ignored = installedPackage in ignoredUpdates || repoPackageName in ignoredUpdates
        viewModelScope.launch {
            libraryRepository.setUpdateCheckEnabled(installedPackage, enabled = ignored)
            if (repoPackageName != installedPackage) {
                libraryRepository.setUpdateCheckEnabled(repoPackageName, enabled = ignored)
            }
            val nextIgnored =
                if (ignored) {
                    ignoredUpdates - installedPackage - repoPackageName
                } else {
                    ignoredUpdates + installedPackage
                }
            _state.update {
                it.copy(
                    ignoredUpdates = nextIgnored,
                    message =
                        container.appContext.getString(
                            if (ignored) {
                                R.string.installed_update_unignored
                            } else {
                                R.string.installed_update_ignored
                            },
                            module.title,
                        ),
                )
            }
        }
    }

    private suspend fun publishIndex(modules: List<Module>) {
        val built = withContext(Dispatchers.Default) { RepositoryIndex.build(modules) }
        currentCoroutineContext().ensureActive()
        indexModules.value = modules
        repositoryIndex.value = built
    }

    private fun load(force: Boolean) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch {
                catalogLoader.load(
                    hasIndex = indexModules.value.isNotEmpty(),
                    forceRefresh = force,
                    forceScan = force,
                    onCache = { modules, cachedInstalled ->
                        cachedInstalled?.let { installedInput.value = it }
                        publishIndex(modules)
                    },
                    onLoading = { loading, refreshing ->
                        _state.update {
                            it.copy(isLoading = loading, isRefreshing = refreshing, error = null)
                        }
                    },
                    onScanned = { modules ->
                        container.prunePendingInstalls(modules)
                        currentCoroutineContext().ensureActive()
                        installedInput.value = modules
                    },
                    onPartial = { modules ->
                        publishIndex(modules)
                        _state.update { it.copy(isLoading = false, error = null) }
                    },
                    onRefreshed = { modules ->
                        if (modules !== indexModules.value) {
                            publishIndex(modules)
                        }
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = null,
                            )
                        }
                    },
                    onFailure = { error ->
                        _state.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                error = error?.toUserMessage(container.appContext, R.string.installed_check_failed),
                            )
                        }
                    },
                )
            }
    }

    override fun onCleared() {
        container.batchInstallRunning.value = false
        super.onCleared()
    }
}
