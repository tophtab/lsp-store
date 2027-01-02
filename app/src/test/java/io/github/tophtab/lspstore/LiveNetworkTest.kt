package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.probe.RangeProbe
import io.github.tophtab.lspstore.data.remote.ConditionalResponse
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.remote.createProbeHttpClient
import io.github.tophtab.lspstore.data.remote.toDetail
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Opt-in tests hitting live modules.lsposed.org and GitHub release CDNs.
 * Run with `LIVE_REPO_TEST=1 ./gradlew :app:testDebugUnitTest --tests io.github.tophtab.lspstore.LiveNetworkTest`.
 */
class LiveNetworkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = createJson()

    private fun liveAsset(
        pkg: String,
        name: String,
    ): ReleaseAsset {
        val release = VariantFixtures.latestRelease(pkg)
        val entry = release.assets.first { it.name == name }
        return entry.copy(
            downloadUrl = "https://github.com/Xposed-Modules-Repo/$pkg/releases/download/${release.tagName}/$name",
        )
    }

    @Test
    fun fetchesIndexAndModuleDetail() =
        runBlocking {
            assumeTrue("set LIVE_REPO_TEST=1 to run", System.getenv("LIVE_REPO_TEST") == "1")
            val client = createHttpClient()
            val api = LsposedRepoApi(client, json = json)
            val page = api.moduleList(1)
            assertTrue("pageCount=${page.pageCount}", page.pageCount >= 30)
            assertTrue(page.modules.any { it.name.isNotBlank() })

            val response = api.moduleDetailConditional("io.github.guys222.processkeepalive")
            assertTrue(response is ConditionalResponse.Modified)
            val detail = (response as ConditionalResponse.Modified).value.toDetail()
            assertEquals("io.github.guys222.processkeepalive", detail.module.packageName)
            assertNotNull(detail.module.latestRelease)
            assertTrue(detail.releases.any { it.apkAssets.isNotEmpty() })
        }

    @Test
    fun readsLegacyLibXposedAndFallbackApksOverHttpRanges() =
        runBlocking {
            assumeTrue("set LIVE_REPO_TEST=1 to run", System.getenv("LIVE_REPO_TEST") == "1")
            val client = createProbeHttpClient()
            val probe = RangeProbe(client, tempFolder.newFolder("live-probe"), json)

            val legacy = probe.fetch(liveAsset("com.sevtinge.hyperceiler", "OS3_HyperCeiler-2.10.166-20260331-release.apk"))!!
            assertEquals("com.sevtinge.hyperceiler", legacy.packageName)
            assertEquals(4571L, legacy.versionCode)
            assertEquals(35, legacy.minSdk)
            assertEquals(37, legacy.targetSdk)
            assertEquals(setOf("arm64-v8a"), legacy.abis)
            assertTrue(legacy.hasXposedDeclaration)

            val modern = probe.fetch(liveAsset("io.github.lcebot.clipsync", "app-release.apk"))!!
            assertEquals("io.github.lcebot.clipsync", modern.packageName)
            assertEquals(35, modern.minSdk)
            assertEquals(102, modern.minApiVersion)
            assertTrue(modern.hasXposedDeclaration)
            assertEquals(listOf("system"), modern.scope)

            val fallback = probe.fetch(liveAsset("com.amanoteam.nel", "app-release.apk"))!!
            assertEquals("com.amanoteam.nel", fallback.packageName)
            assertTrue(fallback.hasXposedDeclaration)
        }
}
