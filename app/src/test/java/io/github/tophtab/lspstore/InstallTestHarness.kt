package io.github.tophtab.lspstore

import android.content.Context
import android.content.ContextWrapper
import io.github.tophtab.lspstore.data.install.ApkInstallDriver
import io.github.tophtab.lspstore.data.install.InstallConfirmation
import io.github.tophtab.lspstore.data.install.InstallExecution
import io.github.tophtab.lspstore.data.install.InstallOutcome
import io.github.tophtab.lspstore.data.install.InstallTaskRegistry
import io.github.tophtab.lspstore.data.install.SystemInstallSerializer
import io.github.tophtab.lspstore.data.repository.InstallHistoryRepository
import io.github.tophtab.lspstore.data.repository.LibraryRepository
import io.github.tophtab.lspstore.data.repository.PendingInstallRepository
import io.github.tophtab.lspstore.data.repository.SettingsRepository
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.InstallMode
import io.github.tophtab.lspstore.domain.model.InstalledModule
import io.github.tophtab.lspstore.domain.model.PendingInstall
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.model.UpdateInfo
import io.github.tophtab.lspstore.domain.usecase.ModuleInstallPreparer
import io.github.tophtab.lspstore.domain.usecase.ModuleInstaller
import io.github.tophtab.lspstore.domain.usecase.PreparedInstall
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import java.io.File
import java.lang.reflect.Proxy

@Suppress("UNCHECKED_CAST")
internal fun <T> strictProxy(
    type: Class<T>,
    call: (String, Array<out Any?>) -> Any?,
): T =
    Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        if (method.name == "toString") {
            "Proxy(${type.simpleName})"
        } else {
            call(method.name, args ?: emptyArray())
        }
    } as T

internal fun preparerOf(block: suspend (UpdateInfo, (ReleaseAsset) -> Unit, (Long, Long) -> Unit) -> PreparedInstall) = ModuleInstallPreparer { info, _, _, onAsset, onProgress -> block(info, onAsset, onProgress) }

internal fun installerOf(block: suspend (PreparedInstall.Ready) -> InstallOutcome) = ModuleInstaller { block(it) }

internal class FakeApkDriver(
    var outcome: InstallOutcome = InstallOutcome.Completed,
    var onInstall: suspend (File, InstallMode, Boolean) -> InstallOutcome = { _, _, _ -> outcome },
) : ApkInstallDriver {
    val files = mutableListOf<File>()
    val invalidated = mutableListOf<ReleaseAsset>()
    val attempts = mutableListOf<Pair<Boolean, Boolean>>()
    override var canLaunchUi: Boolean = true
    var onAwaitForeground: suspend () -> Unit = {}

    override suspend fun install(
        file: File,
        installMode: InstallMode,
        allowUi: Boolean,
    ): InstallOutcome {
        files += file
        attempts += installMode.isPrivileged to allowUi
        return onInstall(file, installMode, allowUi)
    }

    override suspend fun invalidateDownload(asset: ReleaseAsset) {
        invalidated += asset
    }

    override suspend fun awaitForeground() = onAwaitForeground()
}

internal class FakeInstallHistory : InstallHistoryRepository {
    val recorded = mutableListOf<InstallHistoryEntry>()
    private val flow = MutableStateFlow<List<InstallHistoryEntry>>(emptyList())
    override val entries: Flow<List<InstallHistoryEntry>> = flow

    override suspend fun record(entry: InstallHistoryEntry) {
        recorded.add(0, entry)
        flow.value = recorded.toList()
    }

    override suspend fun clear() {
        recorded.clear()
        flow.value = emptyList()
    }
}

internal class InstallPipelineHarness(
    val driver: FakeApkDriver = FakeApkDriver(),
    rootInstall: Boolean = false,
    val history: FakeInstallHistory? = null,
    val clock: () -> Long = { 5_000L },
    onSettled: suspend (PendingInstall) -> Unit = {},
    readInstalled: (String) -> InstalledModule? = { null },
    inProgressMessage: (String) -> String = { "localized-in-progress:$it" },
) {
    val events = mutableListOf<String>()
    val states = MutableStateFlow<Map<String, ModuleVariantState>>(emptyMap())
    val pending = MutableStateFlow<Map<String, PendingInstall>>(emptyMap())
    val links = mutableListOf<Pair<String, String>>()
    val results = mutableListOf<Triple<String, Boolean, VariantSignature?>>()
    val markedPending = mutableListOf<PendingInstall>()
    val registry = InstallTaskRegistry()
    val serializer = SystemInstallSerializer()
    var installedLookup: (String) -> InstalledModule? = readInstalled

    val settings: SettingsRepository =
        strictProxy(SettingsRepository::class.java) { name, _ ->
            when (name) {
                "getInstallMode" -> flowOf(if (rootInstall) InstallMode.ROOT else InstallMode.SYSTEM)
                else -> error("Unexpected settings call $name")
            }
        }
    val library: LibraryRepository =
        strictProxy(LibraryRepository::class.java) { name, args ->
            when (name) {
                "getVariantStates" -> {
                    states
                }

                "linkModule" -> {
                    val pair = args[0] as String to args[1] as String
                    links += pair
                    events += "link:${pair.first}:${pair.second}"
                    Unit
                }

                "recordConfirmedInstall" -> {
                    events += "record"
                    val repo = args[0] as String
                    states.value = states.value + (
                        repo to
                            (states.value[repo] ?: ModuleVariantState()).copy(
                                confirmedInstall = args[1] as ConfirmedInstallRecord,
                            )
                    )
                    Unit
                }

                "recordInstallResult" -> {
                    events += "legacy"
                    results += Triple(args[0] as String, args[1] as Boolean, args[2] as VariantSignature?)
                    Unit
                }

                else -> {
                    error("Unexpected library call $name")
                }
            }
        }
    val pendingRepo: PendingInstallRepository =
        strictProxy(PendingInstallRepository::class.java) { name, args ->
            when (name) {
                "getPending" -> {
                    pending
                }

                "markPending" -> {
                    val entry = args[0] as PendingInstall
                    markedPending += entry
                    pending.value = pending.value + (entry.packageName to entry)
                    Unit
                }

                "clearIfCurrent" -> {
                    val entry = args[0] as PendingInstall
                    val match = pending.value[entry.packageName] == entry
                    if (match) {
                        events += "clear"
                        pending.value = pending.value - entry.packageName
                    }
                    match
                }

                else -> {
                    error("Unexpected pending call $name")
                }
            }
        }
    val confirmation =
        InstallConfirmation(
            library = library,
            pendingRepository = pendingRepo,
            registry = registry,
            serializer = serializer,
            history = history,
            clock = clock,
            onSettled = onSettled,
        ) { installedLookup(it) }

    val execution =
        InstallExecution(
            driver,
            settings,
            library,
            pendingRepo,
            serializer,
            registry,
            confirmation,
            history,
            clock,
            inProgressMessage,
        )
}

internal class RecordingContext : ContextWrapper(null) {
    var applicationContextCalls = 0
    var cacheDirCalls = 0
    var cacheRoot: File? = null
    var onCacheDir: (() -> Unit)? = null

    override fun getApplicationContext(): Context {
        applicationContextCalls++
        return this
    }

    override fun getCacheDir(): File {
        cacheDirCalls++
        onCacheDir?.invoke()
        return cacheRoot ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
    }
}

internal fun allocateRecordingContext(): RecordingContext {
    val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
    field.isAccessible = true
    val unsafe = field.get(null) as sun.misc.Unsafe
    return unsafe.allocateInstance(RecordingContext::class.java) as RecordingContext
}
