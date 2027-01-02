package io.github.tophtab.lspstore.ui

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiErrorReason
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "LspStoreError"

/**
 * Maps a network/IO failure to a localized message. Returns null for anything
 * that is not a recognised transport error so callers can fall back to their
 * own screen-specific string instead of leaking a raw exception message.
 */
private fun Throwable.localizedNetworkMessage(
    getString: (Int) -> String,
    getIntString: (Int, Int) -> String,
): String? =
    when (this) {
        is UnknownHostException -> getString(R.string.error_network)
        is SocketTimeoutException -> getString(R.string.error_timeout)
        is InterruptedIOException -> getString(R.string.error_timeout)
        is HttpStatusException -> getIntString(R.string.error_http, statusCode)
        is IOException -> getString(R.string.error_network)
        else -> null
    }

/**
 * Localized message for a failed operation: a transport error when recognised,
 * otherwise the caller's own contextual string.
 */
fun Throwable.toUserMessage(
    context: Context,
    @StringRes fallback: Int,
): String = resolveUserMessage(fallback, context::getString) { id, arg -> context.getString(id, arg) }

private fun Throwable.resolveUserMessage(
    @StringRes fallback: Int,
    getString: (Int) -> String,
    getIntString: (Int, Int) -> String,
): String {
    // Keep the raw cause in logcat for bug reports while the UI stays localized.
    runCatching { Log.w(TAG, "Operation failed", this) }
    return localizedNetworkMessage(getString, getIntString) ?: getString(fallback)
}

internal fun Throwable.toAiErrorMessage(
    context: Context,
    @StringRes fallback: Int,
): String = resolveAiErrorMessage(fallback, context::getString) { id, arg -> context.getString(id, arg) }

internal fun Throwable.resolveAiErrorMessage(
    @StringRes fallback: Int,
    getString: (Int) -> String,
    getIntString: (Int, Int) -> String,
): String {
    val aiError = this as? AiException ?: return resolveUserMessage(fallback, getString, getIntString)
    return when (aiError.reason) {
        AiErrorReason.DISABLED -> {
            getString(R.string.ai_error_disabled)
        }

        AiErrorReason.NOT_CONFIGURED -> {
            getString(R.string.ai_error_not_configured)
        }

        AiErrorReason.INVALID_BASE_URL -> {
            getString(R.string.ai_error_invalid_base_url)
        }

        AiErrorReason.EMPTY_RESPONSE -> {
            getString(R.string.ai_error_empty_response)
        }

        AiErrorReason.UNAUTHORIZED -> {
            getString(R.string.ai_error_unauthorized)
        }

        AiErrorReason.PAYMENT_REQUIRED -> {
            getString(R.string.ai_error_payment_required)
        }

        AiErrorReason.RATE_LIMITED -> {
            getString(R.string.ai_error_rate_limited)
        }

        AiErrorReason.HTTP_STATUS -> {
            aiError.statusCode?.let { getIntString(R.string.ai_error_http_status, it) }
                ?: getString(fallback)
        }

        AiErrorReason.NETWORK -> {
            aiError.cause?.resolveUserMessage(fallback, getString, getIntString) ?: getString(R.string.error_network)
        }
    }
}
