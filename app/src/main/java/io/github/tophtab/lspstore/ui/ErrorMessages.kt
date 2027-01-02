package io.github.tophtab.lspstore.ui

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiErrorReason
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.install.UnexpectedContentTypeException
import io.github.tophtab.lspstore.data.remote.CleartextNotPermittedException
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "LspStoreError"

internal data class LocalizedError(
    @param:StringRes val resId: Int,
    val args: List<Any> = emptyList(),
)

/**
 * Maps a transport, mirror, or download failure to a localized string resource.
 * Falls back to [fallback] so raw exception messages never reach the UI or history.
 */
internal fun Throwable.resolveUserError(
    @StringRes fallback: Int,
): LocalizedError =
    when (this) {
        is UnknownHostException -> LocalizedError(R.string.error_network)
        is SocketTimeoutException -> LocalizedError(R.string.error_timeout)
        is InterruptedIOException -> LocalizedError(R.string.error_timeout)
        is HttpStatusException -> LocalizedError(R.string.error_http, listOf(statusCode))
        is UnexpectedContentTypeException -> LocalizedError(R.string.error_download_unexpected_html)
        is CleartextNotPermittedException -> LocalizedError(R.string.error_download_invalid_url)
        is IOException -> resolveIoError(message)
        else -> LocalizedError(fallback)
    }

private fun resolveIoError(message: String?): LocalizedError {
    val text = message.orEmpty()
    return when {
        text.equals("Unexpected HTML response", ignoreCase = true) -> {
            LocalizedError(R.string.error_download_unexpected_html)
        }

        text.equals("Invalid APK payload", ignoreCase = true) -> {
            LocalizedError(R.string.error_download_invalid_apk)
        }

        text.startsWith("Incomplete download", ignoreCase = true) ||
            text.startsWith("Downloaded size ", ignoreCase = true) -> {
            LocalizedError(R.string.error_download_incomplete)
        }

        text.equals("Invalid download URL", ignoreCase = true) ||
            text.equals("No download URL available", ignoreCase = true) ||
            text.equals("No official CDN probe URL", ignoreCase = true) -> {
            LocalizedError(R.string.error_download_invalid_url)
        }

        text.startsWith("Empty response", ignoreCase = true) -> {
            LocalizedError(R.string.error_download_empty_response)
        }

        text.equals("Download cancelled", ignoreCase = true) -> {
            LocalizedError(R.string.download_cancelled)
        }

        else -> {
            LocalizedError(R.string.error_network)
        }
    }
}

/**
 * Localized message for a failed operation: a recognised transport/download error
 * when matched, otherwise the caller's own contextual string.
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
    val resolved = resolveUserError(fallback)
    val intArg = resolved.args.singleOrNull() as? Int
    return if (intArg != null) {
        getIntString(resolved.resId, intArg)
    } else {
        getString(resolved.resId)
    }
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
