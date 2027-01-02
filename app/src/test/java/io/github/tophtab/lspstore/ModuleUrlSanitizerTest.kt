package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.dto.ModuleListItemDto
import io.github.tophtab.lspstore.data.remote.dto.OnlineModuleDto
import io.github.tophtab.lspstore.data.remote.toDetail
import io.github.tophtab.lspstore.data.remote.toModule
import io.github.tophtab.lspstore.domain.model.sanitizeHttpUrl
import io.github.tophtab.lspstore.ui.screens.detail.ModuleSharePayload
import io.github.tophtab.lspstore.ui.screens.detail.canTranslateDetail
import io.github.tophtab.lspstore.ui.screens.detail.resolveSharePayload
import io.github.tophtab.lspstore.ui.screens.detail.resolveSourceUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleUrlSanitizerTest {
    @Test
    fun acceptsValidHttpAndHttpsUrlsWithTrimmingAndMixedCase() {
        assertEquals("https://github.com/tophtab/lsp-store", sanitizeHttpUrl("https://github.com/tophtab/lsp-store"))
        assertEquals("http://example.com/path?q=1#section", sanitizeHttpUrl("http://example.com/path?q=1#section"))
        assertEquals("HTTPS://GitHub.com/user/repo", sanitizeHttpUrl("  HTTPS://GitHub.com/user/repo \n\t "))
        assertEquals("HtTp://localhost:8080/mod", sanitizeHttpUrl(" HtTp://localhost:8080/mod "))
        assertEquals("https://[::1]:8443/repo", sanitizeHttpUrl("https://[::1]:8443/repo"))
    }

    @Test
    fun rejectsDisallowedSchemesAndMalformedStrings() {
        val rejected =
            listOf(
                null,
                "",
                "   \t\n  ",
                "tel:+15551234567",
                "sms:+15551234567",
                "market://details?id=com.example.app",
                "content://com.example.provider/item/1",
                "intent:#Intent;scheme=https;package=com.example;end",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "mailto:user@example.com",
                "example-scheme://marker-action",
                "//github.com/tophtab/lsp-store",
                "github.com/tophtab/lsp-store",
                "https:github.com/tophtab/lsp-store",
                "https://",
                "http://",
                "https:///path-without-host",
                "https://user@",
                "https://github.com/space in path",
            )
        for (raw in rejected) {
            assertNull("Expected null for: $raw", sanitizeHttpUrl(raw))
        }
    }

    @Test
    fun mappersSanitizeUrlsAndPreserveValidFallback() {
        val item =
            ModuleListItemDto(
                name = "com.example.mod",
                url = "  https://github.com/example/mod  ",
                homepageUrl = "javascript:alert(1)",
                sourceUrl = "intent:#Intent;action=android.intent.action.VIEW;end",
            ).toModule()

        assertEquals("https://github.com/example/mod", item.url)
        assertNull(item.homepageUrl)
        assertNull(item.sourceUrl)

        val detailWithFallback =
            OnlineModuleDto(
                name = "com.example.mod",
                url = "https://github.com/example/mod",
                homepageUrl = "market://details?id=com.example.mod",
                sourceUrl = "tel:12345",
            ).toDetail()

        assertEquals("https://github.com/example/mod", detailWithFallback.module.url)
        assertNull(detailWithFallback.sourceUrl)
        assertNull(detailWithFallback.homepageUrl)
        assertEquals("https://github.com/example/mod", resolveSourceUrl(detailWithFallback))

        val detailBothInvalid =
            OnlineModuleDto(
                name = "com.example.mod",
                url = "content://com.example.provider/1",
                homepageUrl = "  ",
                sourceUrl = "example-scheme://marker-action",
            ).toDetail()

        assertNull(detailBothInvalid.module.url)
        assertNull(detailBothInvalid.sourceUrl)
        assertNull(resolveSourceUrl(detailBothInvalid))
    }

    @Test
    fun resolveSourceUrlGuardsUnmappedDetailAndFallsBackToModuleUrl() {
        val moduleWithValidUrl = uiModule("com.example.mod").copy(url = "https://gitlab.com/example/mod")
        val directDetailInvalidSource =
            uiDetail(moduleWithValidUrl).copy(
                sourceUrl = "example-scheme://marker-action",
            )
        assertEquals("https://gitlab.com/example/mod", resolveSourceUrl(directDetailInvalidSource))

        val directDetailValidSource =
            uiDetail(moduleWithValidUrl).copy(
                sourceUrl = "  HTTPS://github.com/example/mod  ",
            )
        assertEquals("HTTPS://github.com/example/mod", resolveSourceUrl(directDetailValidSource))

        val moduleWithInvalidUrl = uiModule("com.example.mod").copy(url = "javascript:void(0)")
        val directDetailBothInvalid = uiDetail(moduleWithInvalidUrl).copy(sourceUrl = "sms:123")
        assertNull(resolveSourceUrl(directDetailBothInvalid))
        assertNull(resolveSourceUrl(null))
    }

    @Test
    fun resolveSharePayloadUsesSanitizedSourceUrlAndTrimmedTitle() {
        val module =
            uiModule(
                packageName = "com.example.mod",
                title = "  Example Module  ",
            ).copy(url = "https://gitlab.com/example/mod")

        val withValidSource =
            uiDetail(module).copy(sourceUrl = "  https://github.com/example/mod  ")
        assertEquals(
            ModuleSharePayload(
                url = "https://github.com/example/mod",
                subject = "Example Module",
            ),
            resolveSharePayload(withValidSource),
        )

        val withFallbackUrl =
            uiDetail(module).copy(sourceUrl = "javascript:alert(1)")
        assertEquals(
            ModuleSharePayload(
                url = "https://gitlab.com/example/mod",
                subject = "Example Module",
            ),
            resolveSharePayload(withFallbackUrl),
        )

        val withBlankTitle =
            uiDetail(module.copy(title = "   ")).copy(sourceUrl = "https://github.com/example/mod")
        assertEquals(
            ModuleSharePayload(
                url = "https://github.com/example/mod",
                subject = null,
            ),
            resolveSharePayload(withBlankTitle),
        )

        val withoutSafeUrl =
            uiDetail(module.copy(url = "intent:#Intent;end")).copy(sourceUrl = "tel:123")
        assertNull(resolveSharePayload(withoutSafeUrl))
        assertNull(resolveSharePayload(null))
    }

    @Test
    fun canTranslateDetailChecksSummaryReadmeAndAllReleaseStreams() {
        val blankRelease = uiRelease("1-1.0", descriptionHtml = "   \n\t ")
        val notedRelease = uiRelease("2-2.0", descriptionHtml = "<p>Fixes crash</p>")
        val emptyDetail =
            uiDetail(
                module = uiModule("com.example.mod", summary = "   "),
                readme = "  ",
                releases = listOf(blankRelease),
                betaReleases = listOf(blankRelease),
                snapshotReleases = listOf(blankRelease),
            )

        assertFalse(canTranslateDetail(null))
        assertFalse(canTranslateDetail(emptyDetail))
        assertTrue(canTranslateDetail(emptyDetail.copy(module = emptyDetail.module.copy(summary = "Short summary"))))
        assertTrue(canTranslateDetail(emptyDetail.copy(readmeHtml = "<p>About</p>")))
        assertTrue(canTranslateDetail(emptyDetail.copy(releases = listOf(blankRelease, notedRelease))))
        assertTrue(canTranslateDetail(emptyDetail.copy(betaReleases = listOf(notedRelease))))
        assertTrue(canTranslateDetail(emptyDetail.copy(snapshotReleases = listOf(notedRelease))))
    }
}
