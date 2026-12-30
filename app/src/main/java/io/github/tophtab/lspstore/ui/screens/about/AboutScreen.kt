package io.github.tophtab.lspstore.ui.screens.about

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.BuildConfig
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.domain.model.formatByteSize
import io.github.tophtab.lspstore.domain.model.runCatchingCancellable
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsRow
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.splitScaffoldPadding
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import io.github.tophtab.lspstore.versionLabel
import kotlinx.coroutines.flow.first

private data class DiagnosticsSnapshot(
    val appVersion: String = "$versionLabel (${BuildConfig.VERSION_CODE})",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
    val device: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val installedModules: Int = 0,
    val repoModules: Int = 0,
    val indexCacheSize: Long = 0,
    val downloadsSize: Long = 0,
    val theme: String = "",
    val rootInstall: Boolean = false,
    val translationProvider: String = "",
) {
    fun asText(): String = buildString {
        appendLine("LSP Store diagnostics")
        appendLine("app: $appVersion")
        appendLine("android: $androidVersion")
        appendLine("device: $device")
        appendLine("installed modules: $installedModules")
        appendLine("repository modules: $repoModules")
        appendLine("index cache: $indexCacheSize bytes")
        appendLine("downloads: $downloadsSize bytes")
        appendLine("theme: $theme")
        appendLine("root install: $rootInstall")
        appendLine("translation: $translationProvider")
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit, onOpenLicenses: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var message by remember { mutableStateOf<String?>(null) }
    val copiedMessage = stringResource(R.string.diagnostics_copied)
    val shareTitle = stringResource(R.string.diagnostics_share)

    val state by produceState(initialValue = DiagnosticsSnapshot(), key1 = container) {
        val settings = container.settingsRepository
        val theme = settings.themeMode.first()
        val root = settings.rootInstall.first()
        val translation = settings.translationSettings.first()
        val installed = runCatchingCancellable { container.installedRepository.getInstalledModules() }
            .getOrDefault(emptyList())
            .count { it.isXposedModule }
        val repo = runCatchingCancellable { container.moduleRepository.getIndex(force = false).size }
            .getOrDefault(0)
        val downloadsSize = runCatchingCancellable { container.downloadManager.downloadedBytes() }
            .getOrDefault(0L)
        value = value.copy(
            installedModules = installed,
            repoModules = repo,
            indexCacheSize = container.moduleRepository.cacheSizeBytes(),
            downloadsSize = downloadsSize,
            theme = theme.name,
            rootInstall = root,
            translationProvider = translation.provider.name,
        )
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScaffold(
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.settings_about),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        val insets = innerPadding.splitScaffoldPadding()
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(insets.containerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        insets.scrollContentPadding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = 28.dp,
                        ),
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiSurface(
                    modifier = Modifier.padding(top = 8.dp),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_icon),
                                contentDescription = null,
                                modifier = Modifier.size(56.dp).clip(MaterialTheme.shapes.medium),
                            )
                            Spacer(Modifier.width(14.dp))
                            Column {
                                KomiText(
                                    text = stringResource(R.string.app_name),
                                    role = KomiTextRole.Display,
                                    fontSize = 24.sp,
                                    maxLines = 1,
                                )
                                KomiText(
                                    text = stringResource(R.string.about_version, versionLabel),
                                    role = KomiTextRole.Mono,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        KomiDivider(modifier = Modifier.padding(vertical = 14.dp))
                        KomiText(
                            text = stringResource(R.string.about_body),
                            role = KomiTextRole.Body,
                            fontSize = 13.5.sp,
                        )
                    }
                }

                KomiSurface(
                    contentPadding = PaddingValues(18.dp),
                    onClick = { runCatching { uriHandler.openUri("https://github.com/tophtab/lsp-store") } },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            KomiText(
                                text = stringResource(R.string.about_source_title),
                                role = KomiTextRole.Title,
                                fontSize = 14.sp,
                            )
                            KomiText(
                                text = stringResource(R.string.about_source_body),
                                role = KomiTextRole.Body,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.5.sp,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                AboutDiagnostics(
                    state = state,
                    onCopy = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("LSP Store diagnostics", state.asText()))
                        message = copiedMessage
                    },
                    onShare = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "LSP Store diagnostics")
                            putExtra(Intent.EXTRA_TEXT, state.asText())
                        }
                        runCatching { context.startActivity(Intent.createChooser(intent, shareTitle)) }
                    },
                    onOpenLicenses = onOpenLicenses,
                )
            }
        }
    }
}

@Composable
private fun AboutDiagnostics(
    state: DiagnosticsSnapshot,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    Column {
        KomiSettingsSectionHead(stringResource(R.string.diagnostics_app))
        KomiSettingsGroup {
            InfoRow(stringResource(R.string.diagnostics_version), state.appVersion)
            InfoRow(stringResource(R.string.diagnostics_android), state.androidVersion)
            InfoRow(stringResource(R.string.diagnostics_device), state.device, last = true)
        }

        KomiSettingsSectionHead(stringResource(R.string.diagnostics_modules))
        KomiSettingsGroup {
            InfoRow(stringResource(R.string.diagnostics_installed), state.installedModules.toString())
            InfoRow(stringResource(R.string.diagnostics_repo), state.repoModules.toString(), last = true)
        }

        KomiSettingsSectionHead(stringResource(R.string.diagnostics_storage))
        KomiSettingsGroup {
            InfoRow(
                stringResource(R.string.diagnostics_index_cache),
                formatByteSize(state.indexCacheSize, emptyValue = "0 MB"),
            )
            InfoRow(
                stringResource(R.string.diagnostics_downloads),
                formatByteSize(state.downloadsSize, emptyValue = "0 MB"),
                last = true,
            )
        }

        KomiSettingsSectionHead(stringResource(R.string.diagnostics_settings))
        KomiSettingsGroup {
            InfoRow(stringResource(R.string.settings_appearance), state.theme)
            InfoRow(stringResource(R.string.settings_root), state.rootInstall.toString())
            InfoRow(
                stringResource(R.string.settings_translation_provider),
                state.translationProvider,
                last = true,
            )
        }

        KomiSettingsSectionHead(stringResource(R.string.diagnostics_feedback))
        KomiSettingsGroup {
            Column(modifier = Modifier.padding(16.dp)) {
                KomiText(
                    text = stringResource(R.string.diagnostics_feedback_desc),
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KomiButton(
                        onClick = onCopy,
                        label = stringResource(R.string.diagnostics_copy),
                        variant = KomiButtonVariant.Outline,
                        size = KomiButtonSize.Small,
                    )
                    KomiButton(
                        onClick = onShare,
                        label = stringResource(R.string.diagnostics_share),
                        variant = KomiButtonVariant.Outline,
                        size = KomiButtonSize.Small,
                    )
                }
            }
        }

        KomiSettingsSectionHead(stringResource(R.string.licenses_title))
        KomiSettingsGroup {
            KomiSettingsRow(
                title = stringResource(R.string.licenses_title),
                subtitle = stringResource(R.string.licenses_intro),
                onClick = onOpenLicenses,
                last = true,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, last: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
            KomiText(
                text = label,
                role = KomiTextRole.Body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            KomiText(
                text = value,
                role = KomiTextRole.Mono,
                fontSize = 12.sp,
                maxLines = 1,
            )
        }
        if (!last) {
            KomiDivider(
                modifier = Modifier.padding(start = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}
