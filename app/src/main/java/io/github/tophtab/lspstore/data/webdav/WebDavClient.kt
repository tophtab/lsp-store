package io.github.tophtab.lspstore.data.webdav

import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.data.backup.WebDavBackup
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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
    val collectionUrl: String get() = "$baseUrl$COLLECTION/"
    val fileUrl: String get() = "$baseUrl$COLLECTION/$FILE_NAME"

    companion object {
        const val COLLECTION = "LSP-Store"
        const val FILE_NAME = "lsp-store-backup.json"

        /**
         * Validates and canonicalizes a configured root URL. Only HTTPS is
         * accepted; credentials never belong in the URL, and a query or
         * fragment would make the fixed child paths meaningless.
         */
        fun normalize(raw: String, allowHttp: Boolean = false): String {
            val url = raw.trim().toHttpUrlOrNull()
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
        fun fingerprint(normalizedBaseUrl: String, username: String): String =
            sha256Hex("$normalizedBaseUrl\n$username")
    }
}

/** What a read found on the server. */
sealed interface WebDavRead {
    /** No file yet: the first sync of this account. */
    data object Missing : WebDavRead

    data class Found(
        val backup: WebDavBackup,
        val rawBody: String,
        /** Missing when the server cannot guard replacements; such a file is never overwritten. */
        val etag: String?,
    ) : WebDavRead
}

/**
 * The three WebDAV calls the sync needs. There is no PROPFIND, no directory
 * listing and no version history: GET reads, PUT creates behind
 * `If-None-Match: *`, PUT replaces behind `If-Match`, and MKCOL creates only the
 * app-owned child collection.
 */
interface WebDavClient {
    suspend fun read(): WebDavRead
    suspend fun create(body: String)
    suspend fun replace(body: String, etag: String)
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

internal fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/**
 * Ktor/OkHttp implementation of [WebDavClient].
 *
 * [allowHttp] exists only for the JVM transport tests, where the fixture runs
 * on a plain `HttpServer`; the app always uses HTTPS.
 */
class KtorWebDavClient(
    endpoint: WebDavEndpoint,
    private val httpClient: HttpClient,
    allowHttp: Boolean = false,
) : WebDavClient {

    private val baseUrl = WebDavEndpoint.normalize(endpoint.baseUrl, allowHttp)
    private val collectionUrl = "$baseUrl${WebDavEndpoint.COLLECTION}/"
    private val fileUrl = "$collectionUrl${WebDavEndpoint.FILE_NAME}"
    private val authorization = Credentials.basic(
        endpoint.username,
        endpoint.password,
        Charsets.UTF_8,
    )

    override suspend fun read(): WebDavRead {
        val response = execute {
            httpClient.get(fileUrl) {
                header(HttpHeaders.Authorization, authorization)
            }
        }
        return when (response.status.value) {
            HttpStatusCode.OK.value -> {
                val body = response.readBodyCapped()
                val backup = try {
                    WebDavBackup.decode(body)
                } catch (error: LibraryBackupException) {
                    val problem = when (error.problem) {
                        LibraryBackupException.Problem.UNSUPPORTED_VERSION ->
                            WebDavProblem.UNSUPPORTED_VERSION
                        LibraryBackupException.Problem.MALFORMED -> WebDavProblem.MALFORMED
                    }
                    throw WebDavException(problem, error)
                }
                WebDavRead.Found(
                    backup = backup,
                    rawBody = body,
                    etag = response.headers[HttpHeaders.ETag]?.trim()?.takeIf { it.isNotEmpty() },
                )
            }

            HttpStatusCode.NotFound.value -> {
                response.discardBody()
                WebDavRead.Missing
            }

            else -> {
                response.discardBody()
                throw statusProblem(response.status)
            }
        }
    }

    override suspend fun create(body: String) {
        // The file read just returned 404, so this is the first upload to this
        // account. Only the app-owned child collection is created; a missing
        // configured parent surfaces as PARENT_MISSING.
        createCollection()
        val response = execute {
            httpClient.put(fileUrl) {
                header(HttpHeaders.Authorization, authorization)
                header(HttpHeaders.IfNoneMatch, "*")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        response.discardBody()
        when (response.status.value) {
            HttpStatusCode.OK.value,
            HttpStatusCode.Created.value,
            HttpStatusCode.NoContent.value,
            -> Unit

            HttpStatusCode.PreconditionFailed.value -> throw WebDavException(WebDavProblem.CONFLICT)
            else -> throw statusProblem(response.status)
        }
    }

    override suspend fun replace(body: String, etag: String) {
        // Without an ETag the conditional write would degrade into an
        // unconditional overwrite, so refuse instead of dropping the guard.
        if (etag.isBlank()) throw WebDavException(WebDavProblem.SERVER)
        val response = execute {
            httpClient.put(fileUrl) {
                header(HttpHeaders.Authorization, authorization)
                header(HttpHeaders.IfMatch, etag)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        response.discardBody()
        when (response.status.value) {
            HttpStatusCode.OK.value,
            HttpStatusCode.Created.value,
            HttpStatusCode.NoContent.value,
            -> Unit

            HttpStatusCode.PreconditionFailed.value -> throw WebDavException(WebDavProblem.CONFLICT)
            else -> throw statusProblem(response.status)
        }
    }

    private suspend fun createCollection() {
        val response = execute {
            httpClient.request(collectionUrl) {
                method = HttpMethod("MKCOL")
                header(HttpHeaders.Authorization, authorization)
            }
        }
        response.discardBody()
        when (response.status.value) {
            HttpStatusCode.OK.value,
            HttpStatusCode.Created.value,
            HttpStatusCode.NoContent.value,
            // Already exists: the read found no file, but the collection is there.
            HttpStatusCode.MethodNotAllowed.value,
            -> Unit

            else -> throw statusProblem(response.status)
        }
    }

    private suspend fun execute(block: suspend () -> HttpResponse): HttpResponse = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: IOException) {
        throw WebDavException(WebDavProblem.RETRYABLE, failure)
    } catch (failure: Exception) {
        throw WebDavException(WebDavProblem.SERVER, failure)
    }

    private fun statusProblem(status: HttpStatusCode): WebDavException = WebDavException(
        when {
            status.value == 401 || status.value == 403 -> WebDavProblem.AUTHENTICATION
            status.value == 409 -> WebDavProblem.PARENT_MISSING
            status.value == 412 -> WebDavProblem.CONFLICT
            status.value == 413 || status.value == 507 -> WebDavProblem.QUOTA
            status.value == 429 || status.value >= 500 -> WebDavProblem.RETRYABLE
            else -> WebDavProblem.SERVER
        },
    )

    /**
     * Reads the document into memory, refusing anything above
     * [WebDavBackup.MAX_BODY_BYTES] before it is decoded. A declared length is
     * checked first; a chunked body is cut off as soon as the budget is spent.
     */
    private suspend fun HttpResponse.readBodyCapped(): String {
        val declared = headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > WebDavBackup.MAX_BODY_BYTES) {
            discardBody()
            throw WebDavException(WebDavProblem.TOO_LARGE)
        }
        val channel = bodyAsChannel()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(FLUSH_BYTES)
        try {
            while (!channel.isClosedForRead) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                if (output.size() + read > WebDavBackup.MAX_BODY_BYTES) {
                    throw WebDavException(WebDavProblem.TOO_LARGE)
                }
                output.write(buffer, 0, read)
            }
        } finally {
            channel.cancel(null)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /** Consumes a response body that the caller does not need, freeing the connection. */
    private suspend fun HttpResponse.discardBody() {
        val channel = bodyAsChannel()
        val buffer = ByteArray(FLUSH_BYTES)
        var total = 0
        try {
            while (!channel.isClosedForRead && total < DISCARD_LIMIT_BYTES) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read <= 0) break
                total += read
            }
        } finally {
            channel.cancel(null)
        }
    }

    private companion object {
        const val FLUSH_BYTES = 8 * 1024
        const val DISCARD_LIMIT_BYTES = 64 * 1024
    }
}
