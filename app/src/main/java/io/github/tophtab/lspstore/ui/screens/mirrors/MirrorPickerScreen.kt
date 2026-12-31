package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.remote.MIRRORS
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.components.ToastMessageEffect
import io.github.tophtab.lspstore.ui.design.KomiRadioRow
import io.github.tophtab.lspstore.ui.design.KomiScrollableSubScreen
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import kotlinx.coroutines.launch

@Composable
fun MirrorPickerScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val preferred by container.settingsRepository.preferredMirror.collectAsStateWithLifecycle(initialValue = "")
    var message by remember { mutableStateOf<String?>(null) }
    val savedMessage = stringResource(R.string.mirror_saved)

    val probeState =
        rememberMirrorProbeState {
            MIRRORS.map { mirror -> mirror.host to suspend { container.mirrorTester.test(mirror) } }
        }

    fun select(host: String) {
        scope.launch {
            container.settingsRepository.setPreferredMirror(host)
            message = savedMessage
        }
    }

    ToastMessageEffect(message = message, onConsumed = { message = null })

    KomiScrollableSubScreen(
        title = stringResource(R.string.mirror_title),
        onBack = onBack,
    ) {
        KomiSettingsGroup(selectableGroup = true) {
            KomiRadioRow(
                title = stringResource(R.string.mirror_auto),
                subtitle = stringResource(R.string.mirror_auto_desc),
                selected = preferred.isBlank(),
                status = null,
                onSelect = { select("") },
            )
            MIRRORS.forEachIndexed { index, mirror ->
                KomiRadioRow(
                    title = mirror.name,
                    subtitle = mirror.host + "\n" + mirror.endpoints.joinToString(" · ") { it.path },
                    selected = preferred == mirror.host,
                    status = mirrorProbeStatusLabel(id = mirror.host, state = probeState),
                    onSelect = { select(mirror.host) },
                    last = index == MIRRORS.lastIndex,
                )
            }
        }
        MirrorProbeFooter(probeState)
    }
}
