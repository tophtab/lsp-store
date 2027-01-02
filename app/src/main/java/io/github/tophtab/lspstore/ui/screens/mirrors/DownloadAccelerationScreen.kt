package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRRORS
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_AUTO
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_CUSTOM
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DEFAULT
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DIRECT
import io.github.tophtab.lspstore.data.remote.isThirdPartyDownloadMirror
import io.github.tophtab.lspstore.data.remote.normalizeCustomMirrorTemplate
import io.github.tophtab.lspstore.data.remote.resolveEffectiveDownloadMirrorId
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiRadioRow
import io.github.tophtab.lspstore.ui.design.KomiScrollableSubScreen
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiValidatedInputDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun DownloadAccelerationScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val selectedId by container.settingsRepository.downloadMirror.collectAsStateWithLifecycle(
        initialValue = DOWNLOAD_MIRROR_DEFAULT,
    )
    val customTemplate by container.settingsRepository.customDownloadMirror.collectAsStateWithLifecycle(
        initialValue = "",
    )
    val normalizedCustom = remember(customTemplate) { normalizeCustomMirrorTemplate(customTemplate) }
    val effectiveSelectedId =
        remember(selectedId, customTemplate) {
            resolveEffectiveDownloadMirrorId(selectedId, customTemplate)
        }

    var customDialogOpen by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val savedMessage = stringResource(R.string.mirror_saved)
    val thirdPartyRiskMessage = stringResource(R.string.download_mirror_third_party_toast)

    suspend fun persistRanking(measured: Map<String, Long>) {
        val rankedThirdParty =
            measured.entries
                .filter { (id, _) -> isThirdPartyDownloadMirror(id) }
                .sortedBy { it.value }
                .map { it.key }
        if (rankedThirdParty.isNotEmpty()) {
            container.settingsRepository.setDownloadMirrorOrder(rankedThirdParty)
        }
    }

    val probeState =
        rememberMirrorProbeState(
            onBeforeProbe = { container.downloadMirrorState.clearFailures() },
            onProbeSuccess = ::persistRanking,
        ) {
            val savedCustom =
                normalizeCustomMirrorTemplate(
                    container.settingsRepository.customDownloadMirror.first(),
                )
            buildList {
                add(DOWNLOAD_MIRROR_DEFAULT to suspend { container.downloadMirrorTester.testOfficialCdn() })
                add(DOWNLOAD_MIRROR_DIRECT to suspend { container.downloadMirrorTester.test(null) })
                DOWNLOAD_MIRRORS.forEach { mirror ->
                    add(mirror.id to suspend { container.downloadMirrorTester.test(mirror.template) })
                }
                if (savedCustom != null) {
                    add(DOWNLOAD_MIRROR_CUSTOM to suspend { container.downloadMirrorTester.test(savedCustom) })
                }
            }
        }

    fun select(id: String) {
        scope.launch {
            container.settingsRepository.setDownloadMirror(id)
            message = if (isThirdPartyDownloadMirror(id)) thirdPartyRiskMessage else savedMessage
        }
    }

    fun saveCustom(normalized: String) {
        customDialogOpen = false
        scope.launch {
            container.settingsRepository.setCustomDownloadMirror(normalized)
            container.settingsRepository.setDownloadMirror(DOWNLOAD_MIRROR_CUSTOM)
            message = thirdPartyRiskMessage
            val result = container.downloadMirrorTester.test(normalized)
            val nextLatencies = probeState.recordResult(DOWNLOAD_MIRROR_CUSTOM, result)
            persistRanking(nextLatencies)
        }
    }

    fun clearCustom() {
        customDialogOpen = false
        scope.launch {
            container.settingsRepository.setCustomDownloadMirror("")
            if (container.settingsRepository.downloadMirror.first() == DOWNLOAD_MIRROR_CUSTOM) {
                container.settingsRepository.setDownloadMirror(DOWNLOAD_MIRROR_DEFAULT)
            }
            probeState.removeResult(DOWNLOAD_MIRROR_CUSTOM)
            val currentOrder = container.settingsRepository.downloadMirrorOrder.first()
            val cleanedOrder = currentOrder.filterNot { it == DOWNLOAD_MIRROR_CUSTOM }
            if (cleanedOrder != currentOrder) {
                container.settingsRepository.setDownloadMirrorOrder(cleanedOrder)
            }
            container.downloadMirrorState.clearFailures()
            message = savedMessage
        }
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScrollableSubScreen(
        title = stringResource(R.string.download_mirror_title),
        onBack = onBack,
    ) {
        KomiSettingsGroup(selectableGroup = true) {
            KomiRadioRow(
                title = stringResource(R.string.download_mirror_default),
                subtitle = stringResource(R.string.download_mirror_default_desc),
                selected = effectiveSelectedId == DOWNLOAD_MIRROR_DEFAULT,
                status =
                    mirrorProbeStatusLabel(
                        id = DOWNLOAD_MIRROR_DEFAULT,
                        state = probeState,
                        highlightFastest = true,
                    ),
                statusError = DOWNLOAD_MIRROR_DEFAULT in probeState.failures,
                onSelect = { select(DOWNLOAD_MIRROR_DEFAULT) },
            )
            KomiRadioRow(
                title = stringResource(R.string.download_mirror_direct),
                subtitle = stringResource(R.string.download_mirror_direct_desc),
                selected = effectiveSelectedId == DOWNLOAD_MIRROR_DIRECT,
                status =
                    mirrorProbeStatusLabel(
                        id = DOWNLOAD_MIRROR_DIRECT,
                        state = probeState,
                        highlightFastest = true,
                    ),
                statusError = DOWNLOAD_MIRROR_DIRECT in probeState.failures,
                onSelect = { select(DOWNLOAD_MIRROR_DIRECT) },
            )
            KomiRadioRow(
                title = stringResource(R.string.download_mirror_auto),
                subtitle = stringResource(R.string.download_mirror_auto_desc),
                selected = effectiveSelectedId == DOWNLOAD_MIRROR_AUTO,
                status = null,
                statusError = false,
                onSelect = { select(DOWNLOAD_MIRROR_AUTO) },
                last = true,
            )
        }

        KomiSettingsSectionHead(stringResource(R.string.download_mirror_section_community))
        KomiSettingsGroup(selectableGroup = true) {
            DOWNLOAD_MIRRORS.forEach { mirror ->
                KomiRadioRow(
                    title = mirror.name,
                    subtitle = mirror.template,
                    selected = effectiveSelectedId == mirror.id,
                    status =
                        mirrorProbeStatusLabel(
                            id = mirror.id,
                            state = probeState,
                            highlightFastest = true,
                        ),
                    statusError = mirror.id in probeState.failures,
                    onSelect = { select(mirror.id) },
                )
            }
            KomiRadioRow(
                title = stringResource(R.string.download_mirror_custom),
                subtitle = normalizedCustom ?: stringResource(R.string.download_mirror_custom_empty),
                selected = effectiveSelectedId == DOWNLOAD_MIRROR_CUSTOM,
                status =
                    if (normalizedCustom != null) {
                        mirrorProbeStatusLabel(
                            id = DOWNLOAD_MIRROR_CUSTOM,
                            state = probeState,
                            highlightFastest = true,
                        )
                    } else {
                        null
                    },
                statusError = normalizedCustom != null && DOWNLOAD_MIRROR_CUSTOM in probeState.failures,
                onSelect = {
                    if (normalizedCustom == null || effectiveSelectedId == DOWNLOAD_MIRROR_CUSTOM) {
                        customDialogOpen = true
                    } else {
                        select(DOWNLOAD_MIRROR_CUSTOM)
                    }
                },
                trailingAction =
                    if (normalizedCustom != null) {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                KomiButton(
                                    onClick = { customDialogOpen = true },
                                    label = stringResource(R.string.download_mirror_custom_edit),
                                    variant = KomiButtonVariant.Text,
                                    size = KomiButtonSize.Small,
                                )
                                KomiButton(
                                    onClick = ::clearCustom,
                                    label = stringResource(R.string.action_clear),
                                    variant = KomiButtonVariant.Text,
                                    size = KomiButtonSize.Small,
                                )
                            }
                        }
                    } else {
                        null
                    },
                last = true,
            )
        }

        MirrorProbeFooter(probeState)
    }

    if (customDialogOpen) {
        KomiValidatedInputDialog(
            title = stringResource(R.string.download_mirror_custom),
            initialValue = customTemplate,
            parse = { raw ->
                if (raw.isBlank() && customTemplate.isNotBlank()) "" else normalizeCustomMirrorTemplate(raw)
            },
            invalidMessage = stringResource(R.string.download_mirror_custom_invalid),
            onConfirm = { normalized ->
                if (normalized.isEmpty()) clearCustom() else saveCustom(normalized)
            },
            onDismiss = { customDialogOpen = false },
            description = stringResource(R.string.download_mirror_custom_dialog_desc),
            placeholder = "https://mirror.example/{url}",
            keyboardType = KeyboardType.Uri,
        )
    }
}
