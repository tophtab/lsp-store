package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.MIRRORS
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiDivider
import io.github.tophtab.lspstore.ui.design.KomiScaffold
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.design.splitScaffoldPadding
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
fun MirrorPickerScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val preferred by container.settingsRepository.preferredMirror.collectAsStateWithLifecycle(initialValue = "")
    var latencies by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var failures by remember { mutableStateOf<Set<String>>(emptySet()) }
    var testing by remember { mutableStateOf(false) }
    var testTick by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val savedMessage = stringResource(R.string.mirror_saved)

    LaunchedEffect(testTick) {
        testing = true
        latencies = emptyMap()
        failures = emptySet()
        try {
            val results = coroutineScope {
                MIRRORS.map { mirror -> async { mirror.host to container.mirrorTester.test(mirror) } }.awaitAll()
            }
            latencies = results.mapNotNull { (host, result) -> result.getOrNull()?.let { host to it } }.toMap()
            failures = results.filter { it.second.isFailure }.mapTo(mutableSetOf()) { it.first }
        } finally {
            testing = false
        }
    }

    fun select(host: String) {
        scope.launch {
            container.settingsRepository.setPreferredMirror(host)
            message = savedMessage
        }
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScaffold(
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.mirror_title),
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
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        insets.scrollContentPadding(
                            start = 16.dp,
                            top = 8.dp,
                            end = 16.dp,
                            bottom = 28.dp,
                        ),
                    ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiSettingsGroup {
                    MirrorRow(
                        title = stringResource(R.string.mirror_auto),
                        subtitle = stringResource(R.string.mirror_auto_desc),
                        selected = preferred.isBlank(),
                        status = null,
                        onSelect = { select("") },
                    )
                    MIRRORS.forEachIndexed { index, mirror ->
                        MirrorRow(
                            title = mirror.name,
                            subtitle = mirror.host + "\n" + mirror.endpoints.joinToString(" · ") { it.path },
                            selected = preferred == mirror.host,
                            status = when {
                                mirror.host in failures -> stringResource(R.string.mirror_unreachable)
                                latencies[mirror.host] != null -> stringResource(
                                    R.string.mirror_latency,
                                    latencies.getValue(mirror.host).toInt(),
                                )
                                testing -> stringResource(R.string.mirror_testing)
                                else -> null
                            },
                            onSelect = { select(mirror.host) },
                            last = index == MIRRORS.lastIndex,
                        )
                    }
                }
                KomiButton(
                    onClick = { if (!testing) testTick++ },
                    label = stringResource(if (testing) R.string.mirror_testing else R.string.mirror_test_all),
                    enabled = !testing,
                    loading = testing,
                    fullWidth = true,
                )
            }
        }
    }
}

@Composable
private fun MirrorRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    status: String?,
    onSelect: () -> Unit,
    last: Boolean = false,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = selected, onClick = onSelect)
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onSelect)
            Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                KomiText(text = title, role = KomiTextRole.Body, fontSize = 14.sp, maxLines = 1)
                KomiText(
                    text = subtitle,
                    role = KomiTextRole.Mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 2,
                )
            }
            status?.let {
                KomiText(
                    text = it,
                    role = KomiTextRole.Mono,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }
        if (!last) {
            KomiDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
        }
    }
}
