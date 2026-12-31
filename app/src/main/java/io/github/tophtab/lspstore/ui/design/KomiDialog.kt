package io.github.tophtab.lspstore.ui.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.tophtab.lspstore.R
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

@Composable
fun <T> KomiValidatedInputDialog(
    title: String,
    initialValue: String,
    parse: (String) -> T?,
    invalidMessage: String,
    onConfirm: (T) -> Unit,
    onDismiss: () -> Unit,
    description: String? = null,
    label: String? = null,
    placeholder: String? = null,
    confirmLabel: String = stringResource(R.string.action_save),
    dismissLabel: String = stringResource(R.string.action_cancel),
    keyboardType: KeyboardType = KeyboardType.Text,
    transformInput: (String) -> String = { it },
) {
    var input by rememberSaveable(initialValue) { mutableStateOf(initialValue) }
    var invalid by rememberSaveable(initialValue) { mutableStateOf(false) }

    fun submit() {
        val parsed = parse(input)
        if (parsed == null) {
            invalid = true
        } else {
            onConfirm(parsed)
        }
    }

    KomiDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmLabel = confirmLabel,
        onConfirm = ::submit,
        dismissLabel = dismissLabel,
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            description?.let {
                KomiText(
                    text = it,
                    role = KomiTextRole.BodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            KomiTextField(
                value = input,
                onValueChange = { value ->
                    input = transformInput(value)
                    invalid = false
                },
                placeholder = placeholder,
                label = label,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            if (invalid) {
                KomiText(
                    text = invalidMessage,
                    role = KomiTextRole.BodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
