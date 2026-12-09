package io.github.tophtab.lspstore.ui.components

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * Shows a view model message as a native toast and clears it at once.
 *
 * The toast lifetime belongs to the system, so the message is consumed as soon
 * as the toast is posted: leaving and re-entering the screen, or a
 * configuration change, cannot replay it.
 */
@Composable
fun ToastMessageEffect(
    message: String?,
    onConsumed: () -> Unit,
    duration: Int = Toast.LENGTH_SHORT,
) {
    val context = LocalContext.current
    val consumed by rememberUpdatedState(onConsumed)
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        Toast.makeText(context, text, duration).show()
        consumed()
    }
}
