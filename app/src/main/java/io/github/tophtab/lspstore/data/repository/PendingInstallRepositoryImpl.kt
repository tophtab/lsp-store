package io.github.tophtab.lspstore.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.tophtab.lspstore.data.remote.createStorageJson
import io.github.tophtab.lspstore.domain.model.PendingInstall
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val Context.pendingInstallDataStore by preferencesDataStore(name = "pending_installs")

interface PendingInstallRepository {
    /** package name -> pending install */
    val pending: Flow<Map<String, PendingInstall>>

    suspend fun markPending(install: PendingInstall)

    /** Clears [install] only while it is still the stored entry; true when it was removed. */
    suspend fun clearIfCurrent(install: PendingInstall): Boolean
}

/**
 * Persists installs that were handed to an external installer but have not been
 * confirmed by a package broadcast yet, mirroring komi-store's
 * `isPendingInstall` flag on its installed-app records.
 *
 * The state survives process death so the UI can keep showing "pending install"
 * until [clearIfCurrent] settles or cancels the hand-off.
 */
class PendingInstallRepositoryImpl(
    private val context: Context,
    private val json: Json = createStorageJson(),
) : PendingInstallRepository {
    private object Keys {
        val INSTALLS = stringPreferencesKey("pending_installs")
    }

    override val pending: Flow<Map<String, PendingInstall>> =
        context.pendingInstallDataStore.data
            .decodedField(Keys.INSTALLS) { raw -> decode(raw).associateBy(PendingInstall::packageName) }

    override suspend fun markPending(install: PendingInstall) {
        context.pendingInstallDataStore.edit { prefs ->
            val current =
                decode(prefs[Keys.INSTALLS])
                    .filterNot { it.packageName == install.packageName }
            prefs[Keys.INSTALLS] = encode(current + install)
        }
    }

    override suspend fun clearIfCurrent(install: PendingInstall): Boolean {
        var cleared = false
        context.pendingInstallDataStore.edit { prefs ->
            val current = decode(prefs[Keys.INSTALLS])
            if (install in current) {
                prefs[Keys.INSTALLS] = encode(current - install)
                cleared = true
            }
        }
        return cleared
    }

    private fun decode(raw: String?): List<PendingInstall> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(PendingInstallState.serializer(), raw).installs
        }.getOrDefault(emptyList())
    }

    private fun encode(installs: List<PendingInstall>): String = json.encodeToString(PendingInstallState.serializer(), PendingInstallState(installs))

    @Serializable
    private data class PendingInstallState(
        val installs: List<PendingInstall> = emptyList(),
    )
}
