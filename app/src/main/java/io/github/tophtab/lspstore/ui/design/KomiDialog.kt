package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.tophtab.lspstore.ui.theme.KomiTextRole

/**
 * Panel dialog matching komi's `KomiDialog`: a [KomiSurface] panel with an
 * optional title, free-form content and text buttons along the bottom edge.
 */
@Composable
fun KomiDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    confirmLabel: String? = null,
    confirmVariant: KomiButtonVariant = KomiButtonVariant.Text,
    onConfirm: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = null,
    scrollable: Boolean = true,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        KomiSurface(
            modifier = modifier.widthIn(max = 420.dp),
            shape = MaterialTheme.shapes.extraLarge,
            contentPadding = PaddingValues(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                title?.let {
                    KomiText(
                        text = it,
                        role = KomiTextRole.Title,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                ) {
                    content()
                }
                if (confirmLabel != null || dismissLabel != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (dismissLabel != null) {
                            KomiButton(
                                onClick = { onDismiss?.invoke() },
                                label = dismissLabel,
                                variant = KomiButtonVariant.Text,
                                size = KomiButtonSize.Small,
                            )
                        }
                        if (confirmLabel != null) {
                            KomiButton(
                                onClick = { onConfirm?.invoke() },
                                label = confirmLabel,
                                variant = confirmVariant,
                                size = KomiButtonSize.Small,
                            )
                        }
                    }
                }
            }
        }
    }
}
