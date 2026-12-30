package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.backup.LibraryBackup
import io.github.tophtab.lspstore.data.backup.LibraryBackupException
import io.github.tophtab.lspstore.domain.model.ConfirmedInstallRecord
import io.github.tophtab.lspstore.domain.variant.ModuleVariantState
import io.github.tophtab.lspstore.domain.variant.VariantSignature
import io.github.tophtab.lspstore.domain.variant.onUserPicked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBackupTest {
    private fun sample() =
        LibraryBackup(
            schemaVersion = LibraryBackup.SCHEMA_VERSION,
            exportedAt = 1_700_000_000_000L,
            favourites = listOf("com.example.a", "com.example.b"),
            recentlyViewed = listOf("com.example.c"),
            skippedUpdates = mapOf("com.example.a" to "10400-1.4.0"),
            ignoredUpdates = listOf("com.example.d"),
            ignoredModules = listOf("com.example.e"),
            ignoredKeywords = listOf("Douyin"),
            preReleaseModules = listOf("com.example.f"),
            searchHistory = listOf("example"),
            links = mapOf("com.installed" to "com.example.a"),
            variantStates =
                mapOf(
                    "com.example.a" to
                        ModuleVariantState(
                            status = ModuleVariantState.Status.TRUSTED,
                            updatedAt = 42L,
                        ),
                ),
        )

    @Test
    fun `round trip keeps every library field`() {
        val encoded = LibraryBackup.encode(sample())

        assertEquals(sample(), LibraryBackup.decode(encoded))
    }

    @Test
    fun `unknown fields are ignored`() {
        val encoded =
            LibraryBackup
                .encode(sample())
                .replaceFirst("{", "{\n  \"futureField\": [1, 2],")

        assertEquals(sample(), LibraryBackup.decode(encoded))
    }

    @Test
    fun `backup from a newer schema is rejected`() {
        val encoded =
            LibraryBackup.encode(
                sample().copy(schemaVersion = LibraryBackup.SCHEMA_VERSION + 1),
            )

        val error =
            assertThrows(LibraryBackupException::class.java) {
                LibraryBackup.decode(encoded)
            }
        assertEquals(LibraryBackupException.Problem.UNSUPPORTED_VERSION, error.problem)
    }

    @Test
    fun `file without a schema version is rejected`() {
        val error =
            assertThrows(LibraryBackupException::class.java) {
                LibraryBackup.decode("""{"favourites":["com.example.a"]}""")
            }
        assertEquals(LibraryBackupException.Problem.MALFORMED, error.problem)
    }

    @Test
    fun `non json content is rejected`() {
        val error =
            assertThrows(LibraryBackupException::class.java) {
                LibraryBackup.decode("not a backup")
            }
        assertEquals(LibraryBackupException.Problem.MALFORMED, error.problem)
    }

    @Test
    fun `merge unions lists with local entries first`() {
        val local =
            LibraryBackup(
                favourites = listOf("com.example.a", "com.example.b"),
                ignoredModules = listOf("com.example.x"),
                ignoredKeywords = listOf("Douyin"),
                recentlyViewed = listOf("com.example.r1"),
            )
        val incoming =
            LibraryBackup(
                favourites = listOf("com.example.b", "com.example.c"),
                ignoredModules = listOf("com.example.y"),
                ignoredKeywords = listOf("douyin", "TikTok"),
                recentlyViewed = listOf("com.example.r2", "com.example.r1"),
            )

        val merged = local.mergedWith(incoming)

        assertEquals(
            listOf("com.example.a", "com.example.b", "com.example.c"),
            merged.favourites,
        )
        assertEquals(listOf("com.example.x", "com.example.y"), merged.ignoredModules)
        // Keywords match case-insensitively, so the merge is case-insensitive too.
        assertEquals(listOf("Douyin", "TikTok"), merged.ignoredKeywords)
        assertEquals(listOf("com.example.r1", "com.example.r2"), merged.recentlyViewed)
    }

    @Test
    fun `merge keeps local map entries on conflict and adds new keys`() {
        val local =
            LibraryBackup(
                skippedUpdates = mapOf("com.example.a" to "local-version"),
                links = mapOf("com.installed" to "com.local"),
                variantStates =
                    mapOf(
                        "com.example.a" to ModuleVariantState(updatedAt = 1L),
                    ),
            )
        val incoming =
            LibraryBackup(
                skippedUpdates =
                    mapOf(
                        "com.example.a" to "backup-version",
                        "com.example.b" to "backup-only",
                    ),
                links =
                    mapOf(
                        "com.installed" to "com.backup",
                        "com.other" to "com.backup",
                    ),
                variantStates =
                    mapOf(
                        "com.example.a" to ModuleVariantState(updatedAt = 9L),
                        "com.example.b" to ModuleVariantState(updatedAt = 9L),
                    ),
            )

        val merged = local.mergedWith(incoming)

        assertEquals("local-version", merged.skippedUpdates["com.example.a"])
        assertEquals("backup-only", merged.skippedUpdates["com.example.b"])
        assertEquals("com.local", merged.links["com.installed"])
        assertEquals("com.backup", merged.links["com.other"])
        assertEquals(1L, merged.variantStates.getValue("com.example.a").updatedAt)
        assertEquals(9L, merged.variantStates.getValue("com.example.b").updatedAt)
    }

    @Test
    fun `merge caps recent views and search history`() {
        val local = (1..LibraryBackup.RECENT_LIMIT).map { "local-$it" }
        val incoming = (1..5).map { "incoming-$it" }
        val localSearches = (1..LibraryBackup.SEARCH_HISTORY_LIMIT).map { "local-$it" }
        val incomingSearches = (1..5).map { "incoming-$it" }

        val merged =
            LibraryBackup(
                recentlyViewed = local,
                searchHistory = localSearches,
            ).mergedWith(
                LibraryBackup(
                    recentlyViewed = incoming,
                    searchHistory = incomingSearches,
                ),
            )

        assertEquals(LibraryBackup.RECENT_LIMIT, merged.recentlyViewed.size)
        assertEquals(LibraryBackup.SEARCH_HISTORY_LIMIT, merged.searchHistory.size)
        assertEquals("local-1", merged.recentlyViewed.first())
        assertEquals("local-1", merged.searchHistory.first())
    }

    @Test
    fun `portable sanitizes delimiters deduplicates and caps lists`() {
        val portable =
            LibraryBackup(
                favourites = listOf("com.a\ncom.b", " com.a ", "", "com.c"),
                recentlyViewed = (1..40).map { "com.recent.$it" },
                searchHistory = (1..25).map { "query-$it" },
                ignoredUpdates = listOf("com.dup", "com.dup", "com.ok"),
                links = mapOf("bad=key" to "com.repo", "com.inst" to "com.repo", "" to "com.empty"),
            ).portable()

        assertEquals(listOf("com.a", "com.b", "com.c"), portable.favourites)
        assertEquals(LibraryBackup.RECENT_LIMIT, portable.recentlyViewed.size)
        assertEquals(LibraryBackup.SEARCH_HISTORY_LIMIT, portable.searchHistory.size)
        assertEquals(listOf("com.dup", "com.ok"), portable.ignoredUpdates)
        assertEquals(mapOf("com.inst" to "com.repo"), portable.links)
        assertEquals(portable, portable.portable())

        // Exports only preferences; merge retains local confirmedInstall.
        val record = ConfirmedInstallRecord(uiTarget(), "com.example.mod", 15, "1.5", 1_000L)
        val state =
            ModuleVariantState(confirmedInstall = record, preferenceMigrated = true)
                .onUserPicked(VariantSignature.ofAsset("OS3_module.apk"))
        val local = LibraryBackup(schemaVersion = 1, variantStates = mapOf("repo" to state))
        val roundTrip = LibraryBackup.decode(LibraryBackup.encode(local.portable()))
        assertNull(roundTrip.variantStates["repo"]?.confirmedInstall)
        assertNull(roundTrip.variantStates["repo"]?.signature)
        assertEquals(state.explicitPreference, roundTrip.variantStates["repo"]?.explicitPreference)
        assertEquals(record, local.mergedWith(roundTrip).variantStates["repo"]?.confirmedInstall)

        // Local install telemetry without an explicit preference is omitted from portable(),
        // and merge adopts incoming explicitPreference when local only has a seeded signature.
        val seededOnly =
            LibraryBackup(
                variantStates =
                    mapOf(
                        "repo" to
                            ModuleVariantState(
                                status = ModuleVariantState.Status.TRUSTED,
                                signature = VariantSignature(abi = "arm64-v8a"),
                                updatedAt = 999L,
                            ),
                    ),
            )
        assertTrue(seededOnly.portable().variantStates.isEmpty())
        val mergedPref = seededOnly.mergedWith(roundTrip).variantStates.getValue("repo")
        assertEquals(state.explicitPreference, mergedPref.explicitPreference)
        assertEquals("arm64-v8a", mergedPref.signature?.abi)
    }
}
