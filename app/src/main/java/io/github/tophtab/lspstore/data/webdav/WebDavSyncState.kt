package io.github.tophtab.lspstore.data.webdav

/**
 * Runtime bookkeeping for WebDAV sync.
 *
 * [configFingerprint] and [configLocalHash] are written when the connection is
 * saved: the fingerprint identifies the endpoint (normalized URL + username,
 * never the password) and the local hash is the device content at that moment.
 * [baselineHash] is the content both sides agreed on after the last successful
 * transfer. A pending [conflictPending] blocks every ordinary trigger until the
 * user resolves it.
 */
data class WebDavSyncState(
    val configFingerprint: String = "",
    val configLocalHash: String = "",
    val baselineHash: String = "",
    val lastSuccessAt: Long = 0L,
    /** Stable [WebDavProblem] name of the last failure; blank means no error. */
    val lastError: String = "",
    val conflictPending: Boolean = false,
)
