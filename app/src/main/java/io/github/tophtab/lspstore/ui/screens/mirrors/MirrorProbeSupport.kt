package io.github.tophtab.lspstore.ui.screens.mirrors

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.ui.design.KomiButton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@Stable
internal class MirrorProbeState {
    var latencies by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    var failures by mutableStateOf<Set<String>>(emptySet())
        private set
    var testing by mutableStateOf(false)
        private set
    var probeCompleted by mutableStateOf(false)
        private set
    var testTick by mutableIntStateOf(0)
        private set

    val fastestId: String? by derivedStateOf {
        latencies.minByOrNull { it.value }?.key
    }

    fun retest() {
        if (!testing) testTick++
    }

    internal suspend fun runProbe(
        onBeforeProbe: suspend () -> Unit = {},
        onProbeSuccess: suspend (Map<String, Long>) -> Unit = {},
        targets: suspend () -> List<Pair<String, suspend () -> Result<Long>>>,
    ) {
        testing = true
        probeCompleted = false
        latencies = emptyMap()
        failures = emptySet()
        try {
            onBeforeProbe()
            val probeTargets = targets()
            val results =
                coroutineScope {
                    probeTargets.map { (id, probe) -> async { id to probe() } }.awaitAll()
                }
            val measured = applyResults(results)
            onProbeSuccess(measured)
            probeCompleted = true
        } finally {
            testing = false
        }
    }

    internal fun applyResults(results: List<Pair<String, Result<Long>>>): Map<String, Long> {
        val measured = results.mapNotNull { (id, result) -> result.getOrNull()?.let { id to it } }.toMap()
        latencies = measured
        failures = results.filter { it.second.isFailure }.mapTo(mutableSetOf()) { it.first }
        return measured
    }

    fun recordResult(
        id: String,
        result: Result<Long>,
    ): Map<String, Long> {
        val nextLatencies =
            result.getOrNull()?.let { latencies + (id to it) }
                ?: (latencies - id)
        latencies = nextLatencies
        failures =
            if (result.isFailure) {
                failures + id
            } else {
                failures - id
            }
        return nextLatencies
    }

    fun removeResult(id: String): Map<String, Long> {
        val nextLatencies = latencies - id
        latencies = nextLatencies
        failures = failures - id
        return nextLatencies
    }
}

@Composable
internal fun rememberMirrorProbeState(
    onBeforeProbe: suspend () -> Unit = {},
    onProbeSuccess: suspend (Map<String, Long>) -> Unit = {},
    targets: suspend () -> List<Pair<String, suspend () -> Result<Long>>>,
): MirrorProbeState {
    val state = remember { MirrorProbeState() }
    val currentOnBeforeProbe by rememberUpdatedState(onBeforeProbe)
    val currentOnProbeSuccess by rememberUpdatedState(onProbeSuccess)
    val currentTargets by rememberUpdatedState(targets)

    LaunchedEffect(state.testTick) {
        state.runProbe(
            onBeforeProbe = { currentOnBeforeProbe() },
            onProbeSuccess = { currentOnProbeSuccess(it) },
            targets = { currentTargets() },
        )
    }
    return state
}

@Composable
internal fun mirrorProbeStatusLabel(
    id: String,
    state: MirrorProbeState,
    highlightFastest: Boolean = false,
): String? =
    when {
        id in state.failures -> {
            stringResource(R.string.mirror_unreachable)
        }

        state.latencies[id] != null -> {
            val ms = state.latencies.getValue(id).toInt()
            if (highlightFastest && id == state.fastestId) {
                stringResource(R.string.download_mirror_fastest, ms)
            } else {
                stringResource(R.string.mirror_latency, ms)
            }
        }

        state.testing -> {
            stringResource(R.string.mirror_testing)
        }

        else -> {
            null
        }
    }

@Composable
internal fun MirrorProbeFooter(state: MirrorProbeState) {
    KomiButton(
        onClick = state::retest,
        label = stringResource(if (state.testing) R.string.mirror_testing else R.string.mirror_test_all),
        enabled = !state.testing,
        loading = state.testing,
        fullWidth = true,
    )
    if (!state.testing && state.probeCompleted) {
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
