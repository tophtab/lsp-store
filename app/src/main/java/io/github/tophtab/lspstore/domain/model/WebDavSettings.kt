package io.github.tophtab.lspstore.domain.model

/**
 * Grouped WebDAV connection and schedule state.
 *
 * [hasPassword] only reports that an encrypted app password is stored; the
 * ciphertext itself never reaches the UI. The endpoint is complete once a
 * server URL, a username and a password exist, which is also when automatic
 * sync starts running.
 *
 * Deliberately absent: the sync anchor, baseline, last status and conflict
 * marker. Those are runtime bookkeeping and live in
 * [io.github.tophtab.lspstore.data.webdav.WebDavSyncState]; only this model's
 * fields are user-facing.
 */
data class WebDavSettings(
    val serverUrl: String = "",
    val username: String = "",
    val hasPassword: Boolean = false,
    val autoSync: Boolean = true,
    val intervalHours: Int = DEFAULT_INTERVAL_HOURS,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && hasPassword

    companion object {
        /** Automatic sync cadence until the user picks another whole hour count. */
        const val DEFAULT_INTERVAL_HOURS = 6

        /** Bounds of a custom interval; the repository clamps stored values to them. */
        const val MIN_INTERVAL_HOURS = 1
        const val MAX_INTERVAL_HOURS = 168
    }
}
