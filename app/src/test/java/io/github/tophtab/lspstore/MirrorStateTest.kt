package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.MIRRORS
import io.github.tophtab.lspstore.data.remote.Mirror
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.MirrorTester
import io.github.tophtab.lspstore.data.remote.RepoEndpoint
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.takeFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

class MirrorStateTest {

    private val backup = "https://backup.modules.lsposed.org/"
    private val official = "https://modules.lsposed.org/"

    @Test
    fun endpointRoutingAndFullIndexPreference() {
        RepoEndpoint.entries.forEach { ep -> assertTrue("no host serves $ep", MIRRORS.any { ep in it.endpoints }) }

        val default = MirrorState()
        assertEquals(listOf(backup), default.orderedHosts(RepoEndpoint.INDEX))
        assertEquals(listOf(official), default.orderedHosts(RepoEndpoint.LIST))
        assertEquals(listOf(official, backup), default.orderedHosts(RepoEndpoint.DETAIL))
        assertFalse(default.prefersFullIndex())

        val pinnedBackup = MirrorState().apply { preferred = backup }
        assertEquals(listOf(backup, official), pinnedBackup.orderedHosts(RepoEndpoint.DETAIL))
        assertEquals(listOf(backup), pinnedBackup.orderedHosts(RepoEndpoint.INDEX))
        assertEquals(listOf(official), pinnedBackup.orderedHosts(RepoEndpoint.LIST))
        assertTrue(pinnedBackup.prefersFullIndex())

        val pinnedOfficial = MirrorState().apply { preferred = official }
        assertFalse(pinnedOfficial.prefersFullIndex())

        val unknown = MirrorState().apply { preferred = "https://example.invalid/" }
        RepoEndpoint.entries.forEach { ep ->
            assertEquals(MIRRORS.filter { ep in it.endpoints }.map { it.host }, unknown.orderedHosts(ep))
        }
    }

    @Test
    fun awaitLoadedSuspendsUntilInitialPreferenceArrives() = runBlocking {
        val state = MirrorState(initiallyLoaded = false)
        val done = AtomicBoolean(false)
        val waiter = launch(Dispatchers.Default) { state.awaitLoaded(); done.set(true) }
        delay(30)
        assertFalse(done.get())
        state.preferred = backup
        waiter.join()
        assertTrue(done.get() && state.prefersFullIndex())
    }

    @Test
    fun mirrorTesterPropagatesCancellation() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        LoopbackHttpServer { ex ->
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            ex.respond(200)
        }.use { server ->
            createHttpClient(createJson()).use { client ->
                try {
                    val mirror = Mirror("Test", server.url(), setOf(RepoEndpoint.LIST))
                    val deferred = async(Dispatchers.Default) { MirrorTester(client).test(mirror) }
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    deferred.cancel()
                    assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test
    fun transientOfficialFailureDoesNotPinSubsequentDetailsToBackup() = runBlocking {
        LoopbackHttpServer { it.respondText(200, """{"name":"fixture"}""") }.use { server ->
            createHttpClient(createJson()).use { client ->
                val hosts = mutableListOf<String>()
                client.plugin(HttpSend).intercept { request ->
                    hosts += request.url.host
                    if (hosts.size == 1) throw IOException("transient failure")
                    request.url.takeFrom(server.url("/fixture"))
                    execute(request)
                }
                val state = MirrorState()
                val api = LsposedRepoApi(client, state)
                api.moduleDetail("fixture")
                api.moduleDetail("fixture")
                state.preferred = backup
                api.moduleDetail("fixture")
                assertEquals(
                    listOf("modules.lsposed.org", "backup.modules.lsposed.org", "modules.lsposed.org", "backup.modules.lsposed.org"),
                    hosts,
                )
            }
        }
    }
}
