package io.github.tophtab.lspstore.data.webdav

import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.github.tophtab.lspstore.data.remote.JSON_MEDIA_TYPE
import io.github.tophtab.lspstore.data.remote.executeCancellable
import io.github.tophtab.lspstore.domain.model.sha256Hex
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Connection fields of one WebDAV endpoint. [baseUrl] is the normalized
 * `https://host/path/` root, [username] the account name and [password] the
 * plaintext app password for this one request cycle.
 *
 * The app creates only its own `LSP-Store` child collection: the configured
 * parent must already exist.
 */
data class WebDavEndpoint(
    val baseUrl: String,
    val username: String,
    val password: String,
) {
    companion object {
        const val COLLECTION = "LSP-Store"
        const val FILE_NAME = "lsp-store-backup.json"

        /**
         * Validates and canonicalizes a configured root URL. Only HTTPS is
         * accepted; credentials never belong in the URL, and a query or
         * fragment would make the fixed child paths meaningless.
         */
        fun normalize(
            raw: String,
            allowHttp: Boolean = false,
        ): String {
            val url =
                raw.trim().toHttpUrlOrNull()
                    ?: throw WebDavException(WebDavProblem.INVALID_CONFIG)
            val schemeAllowed = url.scheme == "https" || (allowHttp && url.scheme == "http")
            if (!schemeAllowed) throw WebDavException(WebDavProblem.INVALID_CONFIG)
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
                throw WebDavException(WebDavProblem.INVALID_CONFIG)
            }
            if (url.query != null || url.fragment != null) {
                throw WebDavException(WebDavProblem.INVALID_CONFIG)
            }
            return url.toString().trimEnd('/') + "/"
        }

        /** Endpoint identity: normalized URL plus username, never the password. */
        fun fingerprint(
            normalizedBaseUrl: String,
            username: String,
        ): String = sha256Hex("$normalizedBaseUrl\n$username")
    }
}

/** What a read found on the server. */
sealed interface WebDavRead {
    /** No file yet: the first sync of this account. */
    data object Missing : WebDavRead

    data class Found(
        val backup: WebDavBackup,
        /** Missing when the server cannot guard replacements; such a file is never overwritten. */
        val etag: String?,
    ) : WebDavRead

    /** Server confirmed the remote file still matches the supplied ETag (HTTP 304). */
    data class NotModified(
        val etag: String? = null,
    ) : WebDavRead
}

/**
 * The three WebDAV calls the sync needs. There is no PROPFIND, no directory
 * listing and no version history: GET reads, PUT creates behind
 * `If-None-Match: *`, PUT replaces behind `If-Match`, and MKCOL creates only the
 * app-owned child collection.
 */
interface WebDavClient {
    suspend fun read(ifNoneMatch: String? = null): WebDavRead

    suspend fun create(body: String): String?

    suspend fun replace(
        body: String,
        etag: String,
    ): String?
}

/** Stable failure classes; UI and retry decisions key on these, never on text. */
enum class WebDavProblem {
    /** The configured URL is not a usable HTTPS WebDAV root. */
    INVALID_CONFIG,

    /** The configured parent collection does not exist (HTTP 409 on MKCOL). */
    PARENT_MISSING,

    /** The server rejected the username or app password (401/403). */
    AUTHENTICATION,

    /** The stored app password cannot be decrypted; the user must re-enter it. */
    CREDENTIALS,

    /** The remote file changed while it was being written (412). */
    CONFLICT,

    /** The server is out of space (413/507). */
    QUOTA,

    /** Network, timeout, 429 or 5xx: worth another attempt. */
    RETRYABLE,

    /** The remote document is not a valid backup. */
    MALFORMED,

    /** The remote document comes from a newer build. */
    UNSUPPORTED_VERSION,

    /** The remote document is larger than [WebDavBackup.MAX_BODY_BYTES]. */
    TOO_LARGE,

    /** The server cannot provide an ETag, or answered something unusable. */
    SERVER,
    ;

    val isRetryable: Boolean get() = this == RETRYABLE
}

class WebDavException(
    val problem: WebDavProblem,
    cause: Throwable? = null,
) : Exception(problem.name, cause)

/**
 * OkHttp implementation of [WebDavClient].
 *
 * [allowHttp] exists only for the JVM transport tests, where the fixture runs
 * on a plain `HttpServer`; the app always uses HTTPS.
 */
class OkHttpWebDavClient(
    endpoint: WebDavEndpoint,
    private val httpClient: OkHttpClient,
    allowHttp: Boolean = false,
) : WebDavClient {
    private val baseUrl = WebDavEndpoint.normalize(endpoint.baseUrl, allowHttp)
    private val collectionUrl = "$baseUrl${WebDavEndpoint.COLLECTION}/"
    private val fileUrl = "$collectionUrl${WebDavEndpoint.FILE_NAME}"
    private val authorization =
        Credentials.basic(
            endpoint.username,
            endpoint.password,
            Charsets.UTF_8,
        )

    override suspend fun read(ifNoneMatch: String?): WebDavRead {
        val conditionalEtag = ifNoneMatch?.trim()?.takeIf { it.isNotEmpty() }
        val request =
            Request
                .Builder()
                .url(fileUrl)
                .header("Authorization", authorization)
                .apply {
                    if (conditionalEtag != null) header("If-None-Match", conditionalEtag)
                }.get()
                .build()
        return execute(request) { response ->
            when (response.code) {
                200 -> {
                    val body = response.readBodyCapped()
                    val backup =
                        try {
                            WebDavBackup.decode(body)
                        } catch (error: LibraryBackupException) {
                            val problem =
                                when (error.problem) {
                                    LibraryBackupException.Problem.UNSUPPORTED_VERSION -> {
                                        WebDavProblem.UNSUPPORTED_VERSION
                                    }

                                    LibraryBackupException.Problem.MALFORMED -> {
                                        WebDavProblem.MALFORMED
                                    }
                                }
                            throw WebDavException(problem, error)
                        }
                    WebDavRead.Found(
                        backup = backup,
                        etag = response.etag(),
                    )
                }

                304 -> {
                    if (conditionalEtag == null) throw WebDavException(WebDavProblem.SERVER)
                    WebDavRead.NotModified(etag = response.etag())
                }

                404 -> {
                    WebDavRead.Missing
                }

                else -> {
                    throw statusProblem(response.code)
                }
            }
        }
    }

    override suspend fun create(body: String): String? {
        createCollection()
        return put(body, "If-None-Match", "*")
    }

    override suspend fun replace(
        body: String,
        etag: String,
    ): String? {
        if (etag.isBlank()) throw WebDavException(WebDavProblem.SERVER)
        return put(body, "If-Match", etag)
    }

    private suspend fun put(
        body: String,
        preconditionHeader: String,
        preconditionValue: String,
    ): String? {
        val request =
            Request
                .Builder()
                .url(fileUrl)
                .header("Authorization", authorization)
                .header(preconditionHeader, preconditionValue)
                .put(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
        return execute(request) { response ->
            when (response.code) {
                200, 201, 204 -> response.etag()
                412 -> throw WebDavException(WebDavProblem.CONFLICT)
                else -> throw statusProblem(response.code)
            }
        }
    }

    private suspend fun createCollection() {
        val request =
            Request
                .Builder()
                .url(collectionUrl)
                .header("Authorization", authorization)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
        execute(request) { response ->
            when (response.code) {
                // 405 = already exists: the read found no file, but the collection is there.
                200, 201, 204, 405 -> Unit

                else -> throw statusProblem(response.code)
            }
        }
    }

    private suspend fun <T> execute(
        request: Request,
        handle: (Response) -> T,
    ): T =
        try {
            httpClient.executeCancellable(request, handle)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: WebDavException) {
            throw error
        } catch (failure: IOException) {
            throw WebDavException(WebDavProblem.RETRYABLE, failure)
        } catch (failure: Exception) {
            throw WebDavException(WebDavProblem.SERVER, failure)
        }

    private fun statusProblem(status: Int): WebDavException =
        WebDavException(
            when {
                status == 401 || status == 403 -> WebDavProblem.AUTHENTICATION
                status == 409 -> WebDavProblem.PARENT_MISSING
                status == 412 -> WebDavProblem.CONFLICT
                status == 413 || status == 507 -> WebDavProblem.QUOTA
                status == 429 || status >= 500 -> WebDavProblem.RETRYABLE
                else -> WebDavProblem.SERVER
            },
        )

    private fun Response.etag(): String? = header("ETag")?.trim()?.takeIf { it.isNotEmpty() }

    private fun Response.readBodyCapped(): String {
        val declared = header("Content-Length")?.toLongOrNull()
        if (declared != null && declared > WebDavBackup.MAX_BODY_BYTES) {
            throw WebDavException(WebDavProblem.TOO_LARGE)
        }
        val stream = body?.byteStream() ?: return ""
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(FLUSH_BYTES)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > WebDavBackup.MAX_BODY_BYTES) throw WebDavException(WebDavProblem.TOO_LARGE)
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val FLUSH_BYTES = 8 * 1024
    }
}
