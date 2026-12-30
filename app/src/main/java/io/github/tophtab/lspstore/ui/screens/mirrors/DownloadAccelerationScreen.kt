package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRRORS
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_AUTO
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_CUSTOM
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DEFAULT
import io.github.tophtab.lspstore.data.remote.DOWNLOAD_MIRROR_DIRECT
import io.github.tophtab.lspstore.data.remote.isThirdPartyDownloadMirror
import io.github.tophtab.lspstore.data.remote.normalizeCustomMirrorTemplate
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonSize
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiDialog
import io.github.tophtab.lspstore.ui.design.KomiRadioRow
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTextField
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.splitBottomInset
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    var latencies by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var failures by remember { mutableStateOf<Set<String>>(emptySet()) }
    var testing by remember { mutableStateOf(false) }
    var probeCompleted by remember { mutableStateOf(false) }
    var testTick by remember { mutableIntStateOf(0) }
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

    LaunchedEffect(testTick) {
        testing = true
        probeCompleted = false
        latencies = emptyMap()
        failures = emptySet()
        container.downloadMirrorState.clearFailures()
        try {
            val savedCustom =
                normalizeCustomMirrorTemplate(
                    container.settingsRepository.customDownloadMirror.first(),
                )
            val results =
                coroutineScope {
                    buildList {
                        add(async { DOWNLOAD_MIRROR_DEFAULT to container.downloadMirrorTester.testOfficialCdn() })
                        add(async { DOWNLOAD_MIRROR_DIRECT to container.downloadMirrorTester.test(null) })
                        DOWNLOAD_MIRRORS.forEach { mirror ->
                            add(async { mirror.id to container.downloadMirrorTester.test(mirror.template) })
                        }
                        if (savedCustom != null) {
                            add(async { DOWNLOAD_MIRROR_CUSTOM to container.downloadMirrorTester.test(savedCustom) })
                        }
                    }.awaitAll()
                }
            val measured = results.mapNotNull { (id, result) -> result.getOrNull()?.let { id to it } }.toMap()
            latencies = measured
            failures = results.filter { it.second.isFailure }.mapTo(mutableSetOf()) { it.first }
            persistRanking(measured)
            probeCompleted = true
        } finally {
            testing = false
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
            val nextLatencies =
                result.getOrNull()?.let { latencies + (DOWNLOAD_MIRROR_CUSTOM to it) }
                    ?: (latencies - DOWNLOAD_MIRROR_CUSTOM)
            latencies = nextLatencies
            failures =
                if (result.isFailure) {
                    failures + DOWNLOAD_MIRROR_CUSTOM
                } else {
                    failures - DOWNLOAD_MIRROR_CUSTOM
                }
            persistRanking(nextLatencies)
        }
    }

    val fastestId =
        remember(latencies) {
            latencies.minByOrNull { it.value }?.key
        }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScaffold(
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.download_mirror_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        val split = innerPadding.splitBottomInset()
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(split.container)) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp, bottom = 28.dp + split.bottom),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiSettingsGroup(selectableGroup = true) {
                    KomiRadioRow(
                        title = stringResource(R.string.download_mirror_default),
                        subtitle = stringResource(R.string.download_mirror_default_desc),
                        selected = selectedId == DOWNLOAD_MIRROR_DEFAULT,
                        status =
                            statusLabel(
                                id = DOWNLOAD_MIRROR_DEFAULT,
                                latencies = latencies,
                                failures = failures,
                                testing = testing,
                                fastestId = fastestId,
                            ),
                        statusError = DOWNLOAD_MIRROR_DEFAULT in failures,
                        onSelect = { select(DOWNLOAD_MIRROR_DEFAULT) },
                    )
                    KomiRadioRow(
                        title = stringResource(R.string.download_mirror_direct),
                        subtitle = stringResource(R.string.download_mirror_direct_desc),
                        selected = selectedId == DOWNLOAD_MIRROR_DIRECT,
                        status =
                            statusLabel(
                                id = DOWNLOAD_MIRROR_DIRECT,
                                latencies = latencies,
                                failures = failures,
                                testing = testing,
                                fastestId = fastestId,
                            ),
                        statusError = DOWNLOAD_MIRROR_DIRECT in failures,
                        onSelect = { select(DOWNLOAD_MIRROR_DIRECT) },
                    )
                    KomiRadioRow(
                        title = stringResource(R.string.download_mirror_auto),
                        subtitle = stringResource(R.string.download_mirror_auto_desc),
                        selected = selectedId == DOWNLOAD_MIRROR_AUTO,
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
                            selected = selectedId == mirror.id,
                            status =
                                statusLabel(
                                    id = mirror.id,
                                    latencies = latencies,
                                    failures = failures,
                                    testing = testing,
                                    fastestId = fastestId,
                                ),
                            statusError = mirror.id in failures,
                            onSelect = { select(mirror.id) },
                        )
                    }
                    KomiRadioRow(
                        title = stringResource(R.string.download_mirror_custom),
                        subtitle = normalizedCustom ?: stringResource(R.string.download_mirror_custom_empty),
                        selected = selectedId == DOWNLOAD_MIRROR_CUSTOM && normalizedCustom != null,
                        status =
                            if (normalizedCustom != null) {
                                statusLabel(
                                    id = DOWNLOAD_MIRROR_CUSTOM,
                                    latencies = latencies,
                                    failures = failures,
                                    testing = testing,
                                    fastestId = fastestId,
                                )
                            } else {
                                null
                            },
                        statusError = normalizedCustom != null && DOWNLOAD_MIRROR_CUSTOM in failures,
                        onSelect = {
                            if (normalizedCustom == null || selectedId == DOWNLOAD_MIRROR_CUSTOM) {
                                customDialogOpen = true
                            } else {
                                select(DOWNLOAD_MIRROR_CUSTOM)
                            }
                        },
                        trailingAction =
                            if (normalizedCustom != null) {
                                {
                                    KomiButton(
                                        onClick = { customDialogOpen = true },
                                        label = stringResource(R.string.download_mirror_custom_edit),
                                        variant = KomiButtonVariant.Text,
                                        size = KomiButtonSize.Small,
                                    )
                                }
                            } else {
                                null
                            },
                        last = true,
                    )
                }

                KomiButton(
                    onClick = { if (!testing) testTick++ },
                    label = stringResource(if (testing) R.string.mirror_testing else R.string.mirror_test_all),
                    enabled = !testing,
                    loading = testing,
                    fullWidth = true,
                )
                if (!testing && probeCompleted) {
                    val doneText = stringResource(R.string.a11y_mirror_probe_done)
                    Box(
                        modifier =
                            Modifier
                                .size(0.dp)
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    contentDescription = doneText
                                },
                    )
                }
            }
        }
    }

    if (customDialogOpen) {
        CustomDownloadMirrorDialog(
            initialTemplate = customTemplate,
            onConfirm = ::saveCustom,
            onDismiss = { customDialogOpen = false },
        )
    }
}

@Composable
private fun statusLabel(
    id: String,
    latencies: Map<String, Long>,
    failures: Set<String>,
    testing: Boolean,
    fastestId: String?,
): String? =
    when {
        id in failures -> {
            stringResource(R.string.mirror_unreachable)
        }

        latencies[id] != null -> {
            val ms = latencies.getValue(id).toInt()
            if (id == fastestId) {
                stringResource(R.string.download_mirror_fastest, ms)
            } else {
                stringResource(R.string.mirror_latency, ms)
            }
        }

        testing -> {
            stringResource(R.string.mirror_testing)
        }

        else -> {
            null
        }
    }

@Composable
private fun CustomDownloadMirrorDialog(
    initialTemplate: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable(initialTemplate) { mutableStateOf(initialTemplate) }
    var invalid by rememberSaveable { mutableStateOf(false) }

    fun submit() {
        val normalized = normalizeCustomMirrorTemplate(input)
        if (normalized == null) {
            invalid = true
        } else {
            onConfirm(normalized)
        }
    }

    KomiDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.download_mirror_custom),
        confirmLabel = stringResource(R.string.action_save),
        onConfirm = ::submit,
        dismissLabel = stringResource(R.string.action_cancel),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KomiText(
                text = stringResource(R.string.download_mirror_custom_dialog_desc),
                role = KomiTextRole.BodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            KomiTextField(
                value = input,
                onValueChange = {
                    input = it
                    invalid = false
                },
                placeholder = "https://mirror.example/{url}",
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (invalid) {
                KomiText(
                    text = stringResource(R.string.download_mirror_custom_invalid),
                    role = KomiTextRole.BodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
