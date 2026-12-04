package io.github.tophtab.lspstore.ui.screens.diagnose

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.diagnose.CrashReport
import io.github.tophtab.lspstore.data.diagnose.ModuleSuspect
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiSettingsGroup
import io.github.tophtab.lspstore.ui.design.KomiSettingsSectionHead
import io.github.tophtab.lspstore.ui.design.KomiSurface
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun CrashDoctorScreen(
    onBack: () -> Unit,
    onOpenModule: (String) -> Unit,
) {
    val container = LocalAppContainer.current
    val viewModel: CrashDoctorViewModel = viewModel(factory = CrashDoctorViewModel.factory(container))
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) { if (state.report == null && !state.running) viewModel.run() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            KomiTopBar(
                title = stringResource(R.string.doctor_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
            ) {
                KomiText(
                    text = stringResource(R.string.doctor_desc),
                    role = KomiTextRole.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier.padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KomiButton(
                        onClick = viewModel::run,
                        label = stringResource(if (state.running) R.string.doctor_running else R.string.doctor_run),
                        enabled = !state.running,
                        loading = state.running,
                    )
                    state.report?.let { report ->
                        KomiButton(
                            onClick = { copyReport(context, report) },
                            label = stringResource(R.string.doctor_copy),
                            variant = KomiButtonVariant.Outline,
                            enabled = !state.running,
                        )
                    }
                }

                state.error?.let { error ->
                    KomiSurface(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        KomiText(
                            text = error,
                            role = KomiTextRole.Body,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }

                state.report?.let { report -> ReportContent(report, onOpenModule) }
            }
        }
    }
}

@Composable
private fun ReportContent(report: CrashReport, onOpenModule: (String) -> Unit) {
    KomiSurface(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        KomiText(
            text = report.verdict,
            role = KomiTextRole.Body,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(14.dp),
        )
    }

    if (report.storm.isNotEmpty()) {
        KomiSettingsSectionHead(stringResource(R.string.doctor_overview))
        KomiSettingsGroup {
            val fmt = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()) }
            val first = report.storm.minOf { it.time }
            val last = report.storm.maxOf { it.time }
            InfoLine(
                stringResource(R.string.doctor_crash_count),
                "${report.storm.size} · ${fmt.format(first)} – ${fmt.format(last)}",
            )
            InfoLine(stringResource(R.string.doctor_processes), report.crashedPackages.joinToString("\n"))
            InfoLine(
                stringResource(R.string.doctor_signatures),
                report.signatures.entries.joinToString("\n") { "${it.value} × ${it.key}" },
            )
            if (report.afterSoftReboot) InfoLine(stringResource(R.string.doctor_soft_reboot), stringResource(R.string.doctor_yes))
            InfoLine(
                stringResource(R.string.doctor_safe_mode),
                stringResource(if (report.safeMode) R.string.doctor_yes else R.string.doctor_no),
                last = true,
            )
        }
    }

    if (report.suspects.isNotEmpty()) {
        KomiSettingsSectionHead(stringResource(R.string.doctor_suspects))
        report.suspects.forEachIndexed { index, suspect ->
            SuspectCard(index + 1, suspect, onOpen = { onOpenModule(suspect.packageName) })
        }
    }

    if (report.pairSuspects.isNotEmpty()) {
        KomiSettingsSectionHead(stringResource(R.string.doctor_pairs))
        KomiSettingsGroup {
            report.pairSuspects.forEachIndexed { i, (a, b) ->
                InfoLine("${i + 1}", "$a + $b", last = i == report.pairSuspects.lastIndex)
            }
        }
    }

    report.storm.firstOrNull()?.let { sample ->
        var expanded by remember { mutableStateOf(false) }
        KomiSettingsSectionHead(stringResource(R.string.doctor_sample))
        KomiSurface(modifier = Modifier.fillMaxWidth(), onClick = { expanded = !expanded }) {
            Column(modifier = Modifier.padding(12.dp)) {
                KomiText(text = "${sample.process} · ${sample.kind}", role = KomiTextRole.Label)
                sample.abort?.let {
                    KomiText(text = it, role = KomiTextRole.Mono, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
                KomiText(
                    text = sample.frames.take(if (expanded) 30 else 6).joinToString("\n"),
                    role = KomiTextRole.Mono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SuspectCard(rank: Int, suspect: ModuleSuspect, onOpen: () -> Unit) {
    val barColor = when {
        suspect.score >= 60 -> MaterialTheme.colorScheme.error
        suspect.score >= 35 -> Color(0xFFE0A030)
        else -> MaterialTheme.colorScheme.outline
    }
    KomiSurface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        onClick = onOpen,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KomiText(text = "#$rank", role = KomiTextRole.Stamp, modifier = Modifier.padding(end = 10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    KomiText(
                        text = suspect.label + if (suspect.enabled) "" else " · " + stringResource(R.string.doctor_disabled),
                        role = KomiTextRole.Title,
                        fontSize = 15.sp,
                        maxLines = 1,
                    )
                    KomiText(
                        text = suspect.packageName,
                        role = KomiTextRole.Mono,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                KomiText(
                    text = suspect.score.toString(),
                    role = KomiTextRole.Display,
                    fontSize = 22.sp,
                    color = barColor,
                )
            }
            Box(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(suspect.score / 100f)
                        .fillMaxHeight()
                        .background(barColor),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            suspect.reasons.forEach { reason ->
                KomiText(
                    text = "· $reason",
                    role = KomiTextRole.Body,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun InfoLine(title: String, value: String, last: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        KomiText(text = title, role = KomiTextRole.Label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        KomiText(text = value, role = KomiTextRole.Body, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
    }
    if (!last) Spacer(modifier = Modifier.height(2.dp))
}

private fun copyReport(context: Context, report: CrashReport) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("crash report", report.toText()))
    Toast.makeText(context, context.getString(R.string.doctor_copied), Toast.LENGTH_SHORT).show()
}
