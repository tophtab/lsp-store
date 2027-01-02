package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.cache.readJsonCache
import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
import io.github.tophtab.lspstore.data.cache.writeJsonCache
import io.github.tophtab.lspstore.data.remote.HttpStatusException
import io.github.tophtab.lspstore.data.remote.LsposedRepoApi
import io.github.tophtab.lspstore.data.remote.MirrorState
import io.github.tophtab.lspstore.data.remote.createHttpClient
import io.github.tophtab.lspstore.data.remote.createJson
import io.github.tophtab.lspstore.data.repository.ModuleRepositoryImpl
import io.github.tophtab.lspstore.domain.model.Module
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

class IndexRefreshTest {
    @get:Rule val directory = TemporaryFolder()

    private class Fixture(
        file: File,
        pageHandler: ((Int) -> Pair<String, Map<String, String>>)? = null,
        fullIndexHandler: (() -> Pair<String, Map<String, String>>)? = null,
        detailHandler: ((String) -> Pair<String, Map<String, String>>)? = null,
        support304: Boolean = true,
        autoBackfillScopes: Boolean = false,
        clock: () -> Long = { 1_000_000L },
        writeDisk: suspend (suspend () -> Unit) -> Unit = { it() },
    ) : AutoCloseable {
        private val json = createJson()
        val responseStatuses = CopyOnWriteArrayList<Int>()
        val responseBodyBytes = AtomicLong()
        private val server =
            LoopbackHttpServer { exchange ->
                val path = exchange.requestURI.path
                val (body, headers) =
                    when {
                        path == "/modules.json" -> {
                            fullIndexHandler?.invoke() ?: ("""[{"name":"backup"}]""" to emptyMap())
                        }

                        path.startsWith("/module/") -> {
                            val pkg = path.removePrefix("/module/").removeSuffix(".json")
                            detailHandler?.invoke(pkg) ?: ("""{"name":"$pkg","description":"Desc $pkg"}""" to emptyMap())
                        }

                        else -> {
                            val page = path.substringAfterLast('/').substringBefore('.').toInt()
                            pageHandler?.invoke(page) ?: (
                                "{\"page\":$page,\"pageCount\":3,\"total\":3,\"modules\":[{\"name\":\"page-$page\"}]}" to emptyMap()
                            )
                        }
                    }
                val etag = headers.entries.firstOrNull { it.key.equals("ETag", ignoreCase = true) }?.value
                val ifNoneMatch = exchange.requestHeaders.getFirst("If-None-Match")?.trim()
                if (support304 && etag != null && ifNoneMatch != null && ifNoneMatch == etag.trim()) {
                    responseStatuses += 304
                    exchange.respond(304, headers = mapOf("ETag" to etag))
                } else {
                    responseStatuses += 200
                    responseBodyBytes.addAndGet(body.toByteArray(Charsets.UTF_8).size.toLong())
                    exchange.respondText(200, body, headers = headers)
                }
            }
        val requests = CopyOnWriteArrayList<String>()
        val ifNoneMatchHeaders = CopyOnWriteArrayList<Pair<String, String?>>()

        @Volatile var beforeRequest: suspend (String) -> Unit = {}
        val mirror = MirrorState()
        private val client =
            createHttpClient()
                .newBuilder()
                .addInterceptor { chain ->
                    val original = chain.request()
                    val path = original.url.encodedPath
                    requests += path
                    ifNoneMatchHeaders += path to original.header("If-None-Match")
                    try {
                        runBlocking { beforeRequest(path) }
                    } catch (e: InterruptedException) {
                        throw IOException("cancelled", e)
                    }
                    chain.proceed(original.newBuilder().url(server.url(path)).build())
                }.build()
        val api = LsposedRepoApi(client, mirror, json)
        val repository = ModuleRepositoryImpl(file, api, json, clock, writeDisk, autoBackfillScopes = autoBackfillScopes)

        override fun close() {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            server.close()
        }
    }

    @Test
    fun `overlapping forced refreshes share one full pagination round and a later refresh is independent`() =
        runBlocking {
            Fixture(directory.newFile()).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module-list/1.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val repository = fixture.repository
                val first = async(start = CoroutineStart.UNDISPATCHED) { repository.getIndex(force = true) }
                entered.await()
                val second = async(start = CoroutineStart.UNDISPATCHED) { repository.refreshIndexIfNeeded(force = true) }
                val third = async(start = CoroutineStart.UNDISPATCHED) { repository.getIndex(force = true) }
                release.complete(Unit)
                val modules = first.await()
                assertSame(modules, second.await())
                assertSame(modules, third.await())
                assertEquals(listOf("page-1", "page-2", "page-3"), modules.map { it.packageName })
                assertEquals(3, fixture.requests.size)
                repository.getIndex(force = true)
                assertEquals(6, fixture.requests.size)
                repository.getIndex(force = false)
                repository.refreshIndexIfNeeded(force = false)
                assertEquals(6, fixture.requests.size)
            }
        }

    @Test
    fun `a failed refresh is not shared and a waiting refresh can retry`() =
        runBlocking {
            Fixture(directory.newFile()).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val firstPages = AtomicInteger()
                fixture.beforeRequest = { path ->
                    if (path == "/module-list/1.json" && firstPages.getAndIncrement() == 0) {
                        entered.complete(Unit)
                        release.await()
                        throw IOException("first paginated attempt failed")
                    }
                    if (path == "/modules.json") throw IOException("backup unavailable")
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { runCatching { fixture.repository.getIndex(force = true) } }
                entered.await()
                val second = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.refreshIndexIfNeeded(force = true) }
                release.complete(Unit)
                assertTrue(first.await().isFailure)
                assertEquals(3, second.await().size)
                assertEquals(2, firstPages.get())
                assertEquals(1, fixture.requests.count { it == "/modules.json" })
            }
        }

    @Test
    fun `mirror changes do not reuse a success from another index source`() =
        runBlocking {
            Fixture(directory.newFile()).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module-list/1.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                entered.await()
                fixture.mirror.preferred = "https://backup.modules.lsposed.org/"
                val backup = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                release.complete(Unit)
                assertEquals(3, first.await().size)
                assertEquals(listOf("backup"), backup.await().map { it.packageName })
                assertEquals(4, fixture.requests.size)
                assertTrue(fixture.repository.hasFetchedIndexThisSession())
                fixture.mirror.preferred = ""
                assertFalse(fixture.repository.hasFetchedIndexThisSession())
                assertEquals(3, fixture.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(7, fixture.requests.size)

                // Within TTL, switching mirrors must invalidate the memory cache on getIndex(force = false).
                fixture.mirror.preferred = "https://backup.modules.lsposed.org/"
                assertEquals(listOf("backup"), fixture.repository.getIndex(force = false).map { it.packageName })
                assertEquals(8, fixture.requests.size)
            }
        }

    @Test
    fun `clear invalidates in-flight and queued writes while overlapping callers still share the result`() =
        runBlocking {
            val file = directory.newFile()
            Fixture(file).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module-list/1.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                entered.await()
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.refreshIndexIfNeeded(force = true) }
                fixture.repository.clearCache()
                release.complete(Unit)
                assertSame(first.await(), waiting.await())
                assertEquals(3, fixture.requests.size)
                assertFalse(file.exists())
                assertEquals(0L, fixture.repository.cacheSizeBytes())
                assertNull(fixture.repository.getCachedIndex())
                assertFalse(fixture.repository.hasFetchedIndexThisSession())
                fixture.repository.getIndex(force = true)
                assertEquals(6, fixture.requests.size)
                assertTrue(file.exists())
                assertNotNull(fixture.repository.getCachedIndex())
            }
        }

    @Test
    fun `a cancelled caller releases refresh ownership and does not suppress a waiting retry`() =
        runBlocking {
            Fixture(directory.newFile()).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val firstPages = AtomicInteger()
                fixture.beforeRequest = { path ->
                    if (path == "/module-list/1.json" && firstPages.getAndIncrement() == 0) {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val first = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                entered.await()
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                first.cancelAndJoin()
                assertEquals(3, waiting.await().size)
                assertEquals(2, firstPages.get())
            }
        }

    @Test
    fun `old cache format is readable and stale cache remains the ordinary offline fallback`() =
        runBlocking {
            val file = directory.newFile().apply { writeText("{\"savedAt\":1,\"modules\":[{\"name\":\"old\"}]}") }
            Fixture(file) { 30_000_000L }.use { fixture ->
                fixture.beforeRequest = { throw IOException("offline") }
                assertEquals(
                    "old",
                    fixture.repository
                        .getCachedIndex()!!
                        .single()
                        .packageName,
                )
                assertEquals(
                    "old",
                    fixture.repository
                        .getIndex(force = false)
                        .single()
                        .packageName,
                )
                val forced = runCatching { fixture.repository.getIndex(force = true) }
                assertTrue(forced.isFailure)
                assertFalse(fixture.repository.hasFetchedIndexThisSession())
            }
        }

    @Test
    fun `corrupt cache is ignored and rebuilt from the entire index`() =
        runBlocking {
            val file = directory.newFile().apply { writeText("{truncated") }
            Fixture(file).use { fixture ->
                assertNull(fixture.repository.getCachedIndex())
                assertEquals(3, fixture.repository.getIndex().size)
                assertEquals(3, fixture.requests.size)
                assertTrue(file.readText().contains("page-3"))
                assertEquals(
                    setOf(file.name),
                    file.parentFile!!
                        .listFiles()!!
                        .map { it.name }
                        .toSet(),
                )
            }
        }

    @Test
    fun `atomic cache failure does not lose a successful network result or trigger fallback`() =
        runBlocking {
            val unwritableTarget = directory.newFolder("cache.json")
            Fixture(unwritableTarget).use { fixture ->
                val modules = fixture.repository.getIndex(force = true)
                assertEquals(3, modules.size)
                assertEquals(3, fixture.requests.size)
                assertTrue(fixture.repository.hasFetchedIndexThisSession())
                assertSame(modules, fixture.repository.getCachedIndex())
                assertTrue(unwritableTarget.isDirectory)
                assertEquals(listOf("cache.json"), directory.root.listFiles()!!.map { it.name })
            }
        }

    @Test
    fun `atomic cache writes replace cleanly and preserve old file on failure`() {
        val file = directory.newFile("cache.json").apply { writeText("old cache") }
        assertThrows(IOException::class.java) {
            writeCacheAtomically(file, "new cache") { staged, target ->
                assertEquals(file.toPath(), target)
                assertEquals(file.parentFile!!.toPath(), staged.parent)
                assertEquals("new cache", staged.toFile().readText())
                throw IOException("atomic rename failed")
            }
        }
        assertEquals("old cache", file.readText())
        assertEquals(listOf("cache.json"), directory.root.listFiles()!!.map { it.name })

        val nested = File(directory.root, "nested/cache.json")
        writeCacheAtomically(nested, "旧缓存")
        writeCacheAtomically(nested, "new complete cache")
        assertEquals("new complete cache", nested.readText())
        assertEquals(listOf("cache.json"), nested.parentFile!!.listFiles()!!.map { it.name })
    }

    @Test
    fun `json cache helpers round-trip, handle corrupt or unwritable targets, and propagate cancellation`() =
        runBlocking {
            val json = createJson()
            val serializer = MapSerializer(String.serializer(), String.serializer())
            val missing = File(directory.root, "missing.json")
            assertNull(readJsonCache(missing, json, serializer))

            val file = File(directory.root, "nested-json/cache.json")
            val payload = mapOf("k" to "v")
            writeJsonCache(file, json, serializer, payload)
            assertEquals(payload, readJsonCache(file, json, serializer))

            file.writeText("{not valid json")
            assertNull(readJsonCache(file, json, serializer))

            val unwritable = directory.newFolder("unwritable.json")
            writeJsonCache(unwritable, json, serializer, payload)
            assertTrue(unwritable.isDirectory)

            val cancelledJob = Job().apply { cancel() }
            var readCancelled = false
            try {
                withContext(cancelledJob) { readJsonCache(file, json, serializer) }
            } catch (_: CancellationException) {
                readCancelled = true
            }
            assertTrue(readCancelled)

            var writeCancelled = false
            try {
                withContext(cancelledJob) { writeJsonCache(file, json, serializer, payload) }
            } catch (_: CancellationException) {
                writeCancelled = true
            }
            assertTrue(writeCancelled)
        }

    @Test
    fun `fresh disk cache skips network on restart until cooldown expires and force still refreshes`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            Fixture(file, clock = { now }).use { firstSession ->
                assertEquals(3, firstSession.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(3, firstSession.requests.size)
                firstSession.repository.awaitPendingWrite()
            }
            now += 3 * 60 * 1000L // 3 minutes later, inside 5-minute cooldown
            Fixture(file, clock = { now }).use { secondSession ->
                val cached = secondSession.repository.getCachedIndex()!!
                assertTrue(secondSession.repository.hasFetchedIndexThisSession())
                assertSame(cached, secondSession.repository.refreshIndexIfNeeded(force = false))
                assertTrue(secondSession.requests.isEmpty())

                // Pull-to-refresh bypasses cooldown.
                secondSession.repository.refreshIndexIfNeeded(force = true)
                assertEquals(3, secondSession.requests.size)
            }
        }

    @Test
    fun `unchanged page 1 etag short-circuits incremental refresh in one request`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val ts = "2026-12-1${9 - page}T10:00:00Z"
                val body = """{"page":$page,"pageCount":5,"total":5,"modules":[{"name":"mod-$page","latestReleaseTime":"$ts"}]}"""
                body to if (page == 1) mapOf("ETag" to """W/"etag-v1"""") else emptyMap()
            }
            Fixture(file, pageHandler = handler, clock = { now }).use { first ->
                assertEquals(5, first.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(5, first.requests.size)
                first.repository.awaitPendingWrite()
            }
            now += 24 * 60 * 60 * 1000L // 24 hours later: past 5m cooldown, within 72h full-sync window
            Fixture(file, pageHandler = handler, clock = { now }).use { second ->
                val cached = second.repository.getCachedIndex()!!
                assertFalse(second.repository.hasFetchedIndexThisSession())
                val refreshed = second.repository.refreshIndexIfNeeded(force = false)
                assertSame(cached, refreshed)
                assertEquals(listOf("/module-list/1.json"), second.requests)
            }
        }

    @Test
    fun `watermark incremental refresh fetches only pages until tail predates cached watermark and merges updates`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            var version = 1
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val body =
                    if (version == 1) {
                        val ts = "2026-12-1${9 - page}T10:00:00Z"
                        """{"page":$page,"pageCount":5,"total":5,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"$ts"}]}"""
                    } else if (version == 2) {
                        when (page) {
                            1 -> """{"page":1,"pageCount":5,"total":6,"modules":[{"name":"mod-new","latestRelease":"1-1.0","latestReleaseTime":"2026-12-19T12:00:00Z"},{"name":"mod-1","latestRelease":"2-2.0","latestReleaseTime":"2026-12-19T11:00:00Z"}]}"""
                            2 -> """{"page":2,"pageCount":5,"total":6,"modules":[{"name":"mod-2","latestRelease":"1-1.0","latestReleaseTime":"2026-12-17T10:00:00Z"}]}"""
                            else -> """{"page":$page,"pageCount":5,"total":6,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"2026-12-1${9 - page}T10:00:00Z"}]}"""
                        }
                    } else {
                        // Single new release on page 1 whose tail already predates the cached watermark (2026-12-19T12:00:00Z).
                        """{"page":1,"pageCount":5,"total":7,"modules":[{"name":"mod-latest","latestRelease":"1-1.0","latestReleaseTime":"2026-12-19T15:00:00Z"},{"name":"mod-old-tail","latestRelease":"1-1.0","latestReleaseTime":"2026-12-19T11:00:00Z"}]}"""
                    }
                body to if (page == 1) mapOf("ETag" to """W/"etag-v$version"""") else emptyMap()
            }
            Fixture(file, pageHandler = handler, clock = { now }).use { first ->
                assertEquals(5, first.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(5, first.requests.size)
                first.repository.awaitPendingWrite()
            }
            version = 2
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { second ->
                val modules = second.repository.refreshIndexIfNeeded(force = false)
                // Page 1 tail is still newer than cached watermark (2026-12-18T10:00:00Z), so batch 2..4 runs and stops before page 5.
                assertFalse("/module-list/5.json" in second.requests)
                val byPkg = modules.associateBy { it.packageName }
                assertEquals(setOf("mod-new", "mod-1", "mod-2", "mod-3", "mod-4", "mod-5"), byPkg.keys)
                assertEquals("2-2.0", byPkg["mod-1"]!!.latestRelease!!.raw)
                second.repository.awaitPendingWrite()
            }
            version = 3
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { third ->
                val modules = third.repository.refreshIndexIfNeeded(force = false)
                assertEquals(listOf("/module-list/1.json"), third.requests)
                assertTrue(modules.any { it.packageName == "mod-latest" })
                assertTrue(modules.any { it.packageName == "mod-5" })
            }
        }

    @Test
    fun `expired full sync interval and backup fallback both trigger full paginated sync`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val ts = "2026-12-1${9 - page}T10:00:00Z"
                """{"page":$page,"pageCount":4,"total":4,"modules":[{"name":"mod-$page","latestReleaseTime":"$ts"}]}""" to
                    if (page == 1) mapOf("ETag" to """W/"etag-1"""") else emptyMap()
            }
            Fixture(file, pageHandler = handler, clock = { now }).use { first ->
                assertEquals(4, first.repository.refreshIndexIfNeeded(force = false).size)
                first.repository.awaitPendingWrite()
            }
            now += 73 * 60 * 60 * 1000L // past 72h full-sync interval
            Fixture(file, pageHandler = handler, clock = { now }).use { second ->
                assertEquals(4, second.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(4, second.requests.size)
            }

            // Degrading to backup on official failure must not suppress an official retry either in-session or after restart.
            val degradedFile = directory.newFile()
            Fixture(degradedFile, pageHandler = handler, clock = { now }).use { degraded ->
                degraded.beforeRequest = { path -> if (path.startsWith("/module-list/")) throw IOException("down") }
                assertEquals(listOf("backup"), degraded.repository.refreshIndexIfNeeded(force = false).map { it.packageName })
                assertFalse(degraded.repository.hasFetchedIndexThisSession())
                degraded.beforeRequest = {}
                assertEquals(4, degraded.repository.refreshIndexIfNeeded(force = false).size)
                assertTrue(degraded.repository.hasFetchedIndexThisSession())
                degraded.repository.awaitPendingWrite()
            }
            val restartFile = directory.newFile()
            Fixture(restartFile, pageHandler = handler, clock = { now }).use { degraded ->
                degraded.beforeRequest = { path -> if (path.startsWith("/module-list/")) throw IOException("down") }
                assertEquals(listOf("backup"), degraded.repository.refreshIndexIfNeeded(force = false).map { it.packageName })
                degraded.repository.awaitPendingWrite()
            }
            now += 2 * 60 * 1000L
            Fixture(restartFile, pageHandler = handler, clock = { now }).use { recovered ->
                recovered.repository.getCachedIndex()
                assertFalse(recovered.repository.hasFetchedIndexThisSession())
                assertEquals(4, recovered.repository.refreshIndexIfNeeded(force = false).size)
                assertEquals(4, recovered.requests.size)
            }
        }

    @Test
    fun `multi-page full refresh streams page 1 and subsequent pages as they arrive`() =
        runBlocking {
            val file = directory.newFile()
            var version = 1
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val name = if (version == 2 && page in listOf(1, 3)) "page-$page-fresh" else "page-$page"
                """{"page":$page,"pageCount":3,"total":3,"modules":[{"name":"$name"}]}""" to emptyMap()
            }
            Fixture(file, pageHandler = handler).use { fixture ->
                val page2Blocked = CompletableDeferred<Unit>()
                val releasePage2 = CompletableDeferred<Unit>()
                val page3Blocked = CompletableDeferred<Unit>()
                val releasePage3 = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    when (path) {
                        "/module-list/2.json" -> {
                            page2Blocked.complete(Unit)
                            releasePage2.await()
                        }

                        "/module-list/3.json" -> {
                            page3Blocked.complete(Unit)
                            releasePage3.await()
                        }
                    }
                }
                val coldPartials = CopyOnWriteArrayList<List<String>>()
                val page1Emitted = CompletableDeferred<Unit>()
                val page3Emitted = CompletableDeferred<Unit>()
                val coldJob =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.refreshIndexIfNeeded(force = false) { partial ->
                            val names = partial.map { it.packageName }
                            coldPartials += names
                            if (names == listOf("page-1")) page1Emitted.complete(Unit)
                            if ("page-3" in names) page3Emitted.complete(Unit)
                        }
                    }
                page2Blocked.await()
                page3Blocked.await()
                page1Emitted.await()
                assertEquals(listOf(listOf("page-1")), coldPartials)

                // Releasing page 3 while page 2 is still blocked streams page 3 immediately.
                releasePage3.complete(Unit)
                page3Emitted.await()
                assertEquals(listOf("page-1", "page-3"), coldPartials.last())

                releasePage2.complete(Unit)
                assertEquals(listOf("page-1", "page-2", "page-3"), coldJob.await().map { it.packageName })

                // Warm forced refresh merges fresh pages onto the existing cache as each page arrives.
                version = 2
                val warmPage2Blocked = CompletableDeferred<Unit>()
                val releaseWarmPage2 = CompletableDeferred<Unit>()
                val warmPage3Blocked = CompletableDeferred<Unit>()
                val releaseWarmPage3 = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    when (path) {
                        "/module-list/2.json" -> {
                            warmPage2Blocked.complete(Unit)
                            releaseWarmPage2.await()
                        }

                        "/module-list/3.json" -> {
                            warmPage3Blocked.complete(Unit)
                            releaseWarmPage3.await()
                        }
                    }
                }
                val warmPartials = CopyOnWriteArrayList<List<String>>()
                val warmPage1Emitted = CompletableDeferred<Unit>()
                val warmPage3Emitted = CompletableDeferred<Unit>()
                var warmFinished = false
                val warmJob =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.refreshIndexIfNeeded(force = true) { partial ->
                            assertFalse(warmFinished)
                            val names = partial.map { it.packageName }
                            warmPartials += names
                            if ("page-1-fresh" in names && "page-3-fresh" !in names) warmPage1Emitted.complete(Unit)
                            if ("page-3-fresh" in names) warmPage3Emitted.complete(Unit)
                        }
                    }
                warmPage2Blocked.await()
                warmPage3Blocked.await()
                warmPage1Emitted.await()
                assertEquals(listOf("page-1-fresh", "page-1", "page-2", "page-3"), warmPartials.first())

                releaseWarmPage3.complete(Unit)
                warmPage3Emitted.await()
                assertEquals(listOf("page-1-fresh", "page-3-fresh", "page-1", "page-2", "page-3"), warmPartials.last())

                releaseWarmPage2.complete(Unit)
                val warm = warmJob.await()
                warmFinished = true
                assertEquals(listOf("page-1-fresh", "page-2", "page-3-fresh"), warm.map { it.packageName })
            }
        }

    @Test
    fun `incremental watermark refresh streams page 1 and later batch pages before finishing`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            var version = 1
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val body =
                    if (version == 1) {
                        val ts = "2026-12-1${9 - page}T10:00:00Z"
                        """{"page":$page,"pageCount":5,"total":5,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"$ts"}]}"""
                    } else {
                        when (page) {
                            1 -> """{"page":1,"pageCount":5,"total":6,"modules":[{"name":"mod-1","latestRelease":"2-2.0","latestReleaseTime":"2026-12-19T12:00:00Z"}]}"""
                            2 -> """{"page":2,"pageCount":5,"total":6,"modules":[{"name":"mod-2","latestRelease":"2-2.0","latestReleaseTime":"2026-12-18T11:00:00Z"}]}"""
                            3 -> """{"page":3,"pageCount":5,"total":6,"modules":[{"name":"mod-3","latestRelease":"2-2.0","latestReleaseTime":"2026-12-17T09:00:00Z"}]}"""
                            else -> """{"page":$page,"pageCount":5,"total":6,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"2026-12-1${9 - page}T10:00:00Z"}]}"""
                        }
                    }
                body to if (page == 1) mapOf("ETag" to """W/"etag-inc-$version"""") else emptyMap()
            }
            Fixture(file, pageHandler = handler, clock = { now }).use { first ->
                assertEquals(5, first.repository.refreshIndexIfNeeded(force = false).size)
                first.repository.awaitPendingWrite()
            }
            version = 2
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { second ->
                val page2Blocked = CompletableDeferred<Unit>()
                val releasePage2 = CompletableDeferred<Unit>()
                val page3Blocked = CompletableDeferred<Unit>()
                val releasePage3 = CompletableDeferred<Unit>()
                val page4Blocked = CompletableDeferred<Unit>()
                val releasePage4 = CompletableDeferred<Unit>()
                second.beforeRequest = { path ->
                    when (path) {
                        "/module-list/2.json" -> {
                            page2Blocked.complete(Unit)
                            releasePage2.await()
                        }

                        "/module-list/3.json" -> {
                            page3Blocked.complete(Unit)
                            releasePage3.await()
                        }

                        "/module-list/4.json" -> {
                            page4Blocked.complete(Unit)
                            releasePage4.await()
                        }
                    }
                }
                val partials = CopyOnWriteArrayList<Map<String, String?>>()
                val page1Updated = CompletableDeferred<Unit>()
                val page3Updated = CompletableDeferred<Unit>()
                val job =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        second.repository.refreshIndexIfNeeded(force = false) { partial ->
                            val versions = partial.associate { it.packageName to it.latestRelease?.raw }
                            partials += versions
                            if (versions["mod-1"] == "2-2.0" && versions["mod-3"] == "1-1.0") page1Updated.complete(Unit)
                            if (versions["mod-3"] == "2-2.0") page3Updated.complete(Unit)
                        }
                    }
                page2Blocked.await()
                page3Blocked.await()
                page4Blocked.await()
                page1Updated.await()
                assertEquals("2-2.0", partials.first()["mod-1"])
                assertEquals("1-1.0", partials.first()["mod-5"])

                releasePage3.complete(Unit)
                page3Updated.await()
                assertEquals("2-2.0", partials.last()["mod-1"])
                assertEquals("2-2.0", partials.last()["mod-3"])
                assertEquals("1-1.0", partials.last()["mod-2"])

                releasePage2.complete(Unit)
                releasePage4.complete(Unit)
                val finalModules = job.await().associateBy { it.packageName }
                assertEquals("2-2.0", finalModules["mod-2"]!!.latestRelease!!.raw)
                assertFalse("/module-list/5.json" in second.requests)
            }
        }

    @Test
    fun `cold-start revalidateIndex uses 1 request on unchanged etag, stops at watermark, calibrates after 72h, and throws on error`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            var version = 1
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val body =
                    if (version == 1) {
                        val ts = "2026-12-1${9 - page}T10:00:00Z"
                        """{"page":$page,"pageCount":5,"total":5,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"$ts"}]}"""
                    } else {
                        when (page) {
                            1 -> """{"page":1,"pageCount":5,"total":6,"modules":[{"name":"mod-new","latestRelease":"1-1.0","latestReleaseTime":"2026-12-19T12:00:00Z"},{"name":"mod-1","latestRelease":"2-2.0","latestReleaseTime":"2026-12-18T09:00:00Z"}]}"""
                            else -> """{"page":$page,"pageCount":5,"total":6,"modules":[{"name":"mod-$page","latestRelease":"1-1.0","latestReleaseTime":"2026-12-1${9 - page}T10:00:00Z"}]}"""
                        }
                    }
                body to if (page == 1) mapOf("ETag" to """W/"bg-etag-v$version"""") else emptyMap()
            }

            // Seed cache on initial full sync (5 requests).
            Fixture(file, pageHandler = handler, clock = { now }).use { seed ->
                assertEquals(5, seed.repository.revalidateIndex().size)
                assertEquals(5, seed.requests.size)
            }

            // Cold worker start with unchanged ETag: 1 request (down from 5) and no disk rewrite.
            now += 60 * 60 * 1000L
            val mtimeBefore = file.lastModified()
            Fixture(file, pageHandler = handler, clock = { now }).use { unchanged ->
                val modules = unchanged.repository.revalidateIndex()
                assertEquals(5, modules.size)
                assertEquals(listOf("/module-list/1.json"), unchanged.requests)
                assertEquals(mtimeBefore, file.lastModified())
            }

            // Cold worker start with new release whose page 1 tail predates watermark: 1 request and persisted before return.
            version = 2
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { incremental ->
                val modules = incremental.repository.revalidateIndex()
                assertEquals(listOf("/module-list/1.json"), incremental.requests)
                assertTrue(modules.any { it.packageName == "mod-new" })
                assertTrue(file.readText().contains("mod-new"))
            }

            // Cold worker start after 72h calibration window: full 5-page sync.
            now += 73 * 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { calibrated ->
                assertEquals(6, calibrated.repository.revalidateIndex().size)
                assertEquals(5, calibrated.requests.size)
            }

            // Network failure during background revalidation must throw instead of returning stale cache.
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = handler, clock = { now }).use { offline ->
                offline.beforeRequest = { throw IOException("offline") }
                val result = runCatching { offline.repository.revalidateIndex() }
                assertTrue(result.isFailure)
            }
        }

    @Test
    fun `concurrent getIndex and clearCache do not block behind an in-flight disk write and leave no stale file`() =
        runBlocking {
            val file = directory.newFile()
            val writeEntered = CompletableDeferred<Unit>()
            val releaseWrite = CompletableDeferred<Unit>()
            val writeDisk: suspend (suspend () -> Unit) -> Unit = { write ->
                withContext(NonCancellable) {
                    writeEntered.complete(Unit)
                    releaseWrite.await()
                    write()
                }
            }
            Fixture(file, writeDisk = writeDisk).use { fixture ->
                val refresh = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getIndex(force = true) }
                writeEntered.await()

                // getIndex(force = false) returns immediately from memory without waiting for disk persistence.
                val cached = fixture.repository.getIndex(force = false)
                assertEquals(listOf("page-1", "page-2", "page-3"), cached.map { it.packageName })
                assertEquals(3, fixture.requests.size)

                // clearCache() resets in-memory state immediately, then deletes the file after the active write finishes.
                val clear = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.clearCache() }
                assertFalse(fixture.repository.hasFetchedIndexThisSession())

                releaseWrite.complete(Unit)
                assertEquals(3, refresh.await().size)
                clear.await()

                assertFalse(file.exists())
                assertEquals(0L, fixture.repository.cacheSizeBytes())
                assertNull(fixture.repository.getCachedIndex())
            }
        }

    @Test
    fun `conditional 304 revalidation reads zero body bytes for paginated and backup indexes and supports 200 etag fallback`() =
        runBlocking {
            val paginatedFile = directory.newFile()
            var now = 10_000_000L
            val pageHandler: (Int) -> Pair<String, Map<String, String>> = { page ->
                val ts = "2026-12-1${9 - page}T10:00:00Z"
                val body = """{"page":$page,"pageCount":3,"total":3,"modules":[{"name":"mod-$page","latestReleaseTime":"$ts"}]}"""
                body to if (page == 1) mapOf("ETag" to """W/"page1-v1"""") else emptyMap()
            }
            Fixture(paginatedFile, pageHandler = pageHandler, clock = { now }).use { seed ->
                assertEquals(3, seed.repository.revalidateIndex().size)
                assertTrue(seed.responseBodyBytes.get() > 0L)
            }

            // Paginated 304: sends If-None-Match, receives 304 with 0 body bytes, skips disk rewrite.
            now += 60 * 60 * 1000L
            val paginatedMtime = paginatedFile.lastModified()
            Fixture(paginatedFile, pageHandler = pageHandler, clock = { now }).use { revalidated ->
                val modules = revalidated.repository.revalidateIndex()
                assertEquals(listOf("mod-1", "mod-2", "mod-3"), modules.map { it.packageName })
                assertEquals(listOf("/module-list/1.json" to """W/"page1-v1""""), revalidated.ifNoneMatchHeaders)
                assertEquals(listOf(304), revalidated.responseStatuses)
                assertEquals(0L, revalidated.responseBodyBytes.get())
                assertEquals(paginatedMtime, paginatedFile.lastModified())

                // Forced refresh must not send If-None-Match.
                revalidated.ifNoneMatchHeaders.clear()
                revalidated.repository.getIndex(force = true)
                assertTrue(revalidated.ifNoneMatchHeaders.all { it.second == null })
            }

            // HTTP 200 ETag fallback when server ignores If-None-Match.
            now += 60 * 60 * 1000L
            val fallbackMtime = paginatedFile.lastModified()
            Fixture(paginatedFile, pageHandler = pageHandler, support304 = false, clock = { now }).use { fallback ->
                val cached = fallback.repository.getCachedIndex()!!
                val modules = fallback.repository.revalidateIndex()
                assertSame(cached, modules)
                assertEquals(listOf("/module-list/1.json" to """W/"page1-v1""""), fallback.ifNoneMatchHeaders)
                assertEquals(listOf(200), fallback.responseStatuses)
                assertEquals(fallbackMtime, paginatedFile.lastModified())
            }

            // Pinned backup modules.json: 304 within 72h, forced refresh and post-72h calibration omit If-None-Match.
            val backupFile = directory.newFile()
            val fullIndexHandler: () -> Pair<String, Map<String, String>> = {
                """[{"name":"backup-a"},{"name":"backup-b"}]""" to mapOf("ETag" to """"backup-etag-v1"""")
            }
            Fixture(backupFile, fullIndexHandler = fullIndexHandler, clock = { now }).use { seed ->
                seed.mirror.preferred = "https://backup.modules.lsposed.org/"
                assertEquals(listOf("backup-a", "backup-b"), seed.repository.revalidateIndex().map { it.packageName })
                assertEquals(listOf("/modules.json" to null), seed.ifNoneMatchHeaders)
                assertTrue(seed.responseBodyBytes.get() > 0L)
            }

            now += 60 * 60 * 1000L
            val backupMtime = backupFile.lastModified()
            Fixture(backupFile, fullIndexHandler = fullIndexHandler, clock = { now }).use { revalidated ->
                revalidated.mirror.preferred = "https://backup.modules.lsposed.org/"
                val cached = revalidated.repository.getCachedIndex()!!
                val modules = revalidated.repository.revalidateIndex()
                assertSame(cached, modules)
                assertEquals(listOf("/modules.json" to """"backup-etag-v1""""), revalidated.ifNoneMatchHeaders)
                assertEquals(listOf(304), revalidated.responseStatuses)
                assertEquals(0L, revalidated.responseBodyBytes.get())
                assertEquals(backupMtime, backupFile.lastModified())

                // Forced refresh on backup mirror omits If-None-Match.
                revalidated.ifNoneMatchHeaders.clear()
                revalidated.repository.getIndex(force = true)
                assertEquals(listOf("/modules.json" to null), revalidated.ifNoneMatchHeaders)
            }

            // Past 72h calibration window on backup mirror omits If-None-Match and downloads full payload.
            now += 73 * 60 * 60 * 1000L
            Fixture(backupFile, fullIndexHandler = fullIndexHandler, clock = { now }).use { calibrated ->
                calibrated.mirror.preferred = "https://backup.modules.lsposed.org/"
                assertEquals(2, calibrated.repository.revalidateIndex().size)
                assertEquals(listOf("/modules.json" to null), calibrated.ifNoneMatchHeaders)
                assertEquals(listOf(200), calibrated.responseStatuses)
                assertTrue(calibrated.responseBodyBytes.get() > 0L)
            }
        }

    @Test
    fun `mirror fallback never sends stale etags and unexpected 304 without ifNoneMatch throws`() =
        runBlocking {
            val file = directory.newFile()
            var now = 10_000_000L
            val pageHandler: (Int) -> Pair<String, Map<String, String>> = { page ->
                """{"page":$page,"pageCount":2,"total":2,"modules":[{"name":"mod-$page","latestReleaseTime":"2026-12-1${9 - page}T10:00:00Z"}]}""" to
                    if (page == 1) mapOf("ETag" to """W/"official-etag"""") else emptyMap()
            }
            val fullIndexHandler: () -> Pair<String, Map<String, String>> = {
                """[{"name":"backup-1"}]""" to mapOf("ETag" to """"backup-etag"""")
            }

            // Seed official cache, then fail official -> fallback to backup must send no If-None-Match.
            Fixture(file, pageHandler = pageHandler, fullIndexHandler = fullIndexHandler, clock = { now }).use { seed ->
                assertEquals(2, seed.repository.revalidateIndex().size)
            }
            now += 60 * 60 * 1000L
            Fixture(file, pageHandler = pageHandler, fullIndexHandler = fullIndexHandler, clock = { now }).use { degraded ->
                degraded.beforeRequest = { path -> if (path.startsWith("/module-list/")) throw IOException("official down") }
                assertEquals(listOf("backup-1"), degraded.repository.revalidateIndex().map { it.packageName })
                assertEquals(
                    listOf("/module-list/1.json" to """W/"official-etag"""", "/modules.json" to null),
                    degraded.ifNoneMatchHeaders,
                )
            }

            // Seed backup cache, then fail backup -> fallback to official must send no If-None-Match.
            val backupFile = directory.newFile()
            Fixture(backupFile, pageHandler = pageHandler, fullIndexHandler = fullIndexHandler, clock = { now }).use { seed ->
                seed.mirror.preferred = "https://backup.modules.lsposed.org/"
                assertEquals(listOf("backup-1"), seed.repository.revalidateIndex().map { it.packageName })
            }
            now += 60 * 60 * 1000L
            Fixture(backupFile, pageHandler = pageHandler, fullIndexHandler = fullIndexHandler, clock = { now }).use { degraded ->
                degraded.mirror.preferred = "https://backup.modules.lsposed.org/"
                degraded.beforeRequest = { path -> if (path == "/modules.json") throw IOException("backup down") }
                assertEquals(listOf("mod-1", "mod-2"), degraded.repository.revalidateIndex().map { it.packageName })
                assertEquals(
                    listOf("/modules.json" to """"backup-etag"""", "/module-list/1.json" to null, "/module-list/2.json" to null),
                    degraded.ifNoneMatchHeaders,
                )
            }

            // Server returning 304 when ifNoneMatch is null must throw HttpStatusException(304).
            LoopbackHttpServer { exchange -> exchange.respond(304) }.use { server ->
                val client =
                    createHttpClient()
                        .newBuilder()
                        .addInterceptor { chain ->
                            val original = chain.request()
                            chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
                        }.build()
                try {
                    val api = LsposedRepoApi(client, MirrorState(), createJson())
                    val pageError = runCatching { api.moduleListPage(1, ifNoneMatch = null) }.exceptionOrNull()
                    assertTrue(pageError is HttpStatusException && pageError.statusCode == 304)
                    val indexError = runCatching { api.fullModuleIndex(ifNoneMatch = null) }.exceptionOrNull()
                    assertTrue(indexError is HttpStatusException && indexError.statusCode == 304)
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `multi-page onPartial refresh reuses PartialPageEmitter mapped instances and matches deduplication order`() =
        runBlocking {
            val file = directory.newFile()
            val handler: (Int) -> Pair<String, Map<String, String>> = { page ->
                when (page) {
                    1 -> {
                        """{"page":1,"pageCount":3,"total":4,"modules":[{"name":" "},{"name":"mod-a","description":"From Page 1"},{"name":"mod-dup","description":"Dup Page 1"}]}""" to
                            emptyMap()
                    }

                    2 -> {
                        """{"page":2,"pageCount":3,"total":4,"modules":[{"name":"mod-dup","description":"Dup Page 2"},{"name":"mod-b","description":"From Page 2"}]}""" to
                            emptyMap()
                    }

                    else -> {
                        """{"page":3,"pageCount":3,"total":4,"modules":[{"name":"mod-c","description":"From Page 3"},{"name":"mod-a","description":"Dup Page 3"}]}""" to
                            emptyMap()
                    }
                }
            }
            Fixture(file, pageHandler = handler).use { fixture ->
                val emittedByPkg = LinkedHashMap<String, Module>()
                val finalModules =
                    fixture.repository.refreshIndexIfNeeded(force = false) { partial ->
                        synchronized(emittedByPkg) {
                            for (module in partial) {
                                emittedByPkg.putIfAbsent(module.packageName, module)
                            }
                        }
                    }

                assertEquals(listOf("mod-a", "mod-dup", "mod-b", "mod-c"), finalModules.map { it.packageName })
                assertEquals("Dup Page 1", finalModules.first { it.packageName == "mod-dup" }.title)
                assertEquals("From Page 1", finalModules.first { it.packageName == "mod-a" }.title)
                // Every module emitted during onPartial must be reused by identity (single toModule() pass).
                for (module in finalModules) {
                    emittedByPkg[module.packageName]?.let { emitted ->
                        assertSame("Expected ${module.packageName} to reuse PartialPageEmitter instance", emitted, module)
                    }
                }
                assertTrue("Expected at least page 1 modules to be emitted via onPartial", emittedByPkg.containsKey("mod-a"))
            }
        }

    @Test
    fun `concurrent getDetail calls coalesce force=false and force=true per package while later force=true revalidates`() =
        runBlocking {
            Fixture(
                directory.newFile(),
                detailHandler = { pkg -> """{"name":"$pkg","description":"Detail $pkg"}""" to mapOf("ETag" to """W/"$pkg-v1"""") },
            ).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module/com.example.a.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val a1 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = false) }
                entered.await()
                val a2 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = false) }
                val a3 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = false) }
                // Different package is not blocked by com.example.a's in-flight lock.
                val b = fixture.repository.getDetail("com.example.b", force = false)
                assertEquals("com.example.b", b.module.packageName)

                release.complete(Unit)
                val detailA = a1.await()
                assertSame(detailA, a2.await())
                assertSame(detailA, a3.await())
                assertEquals(1, fixture.requests.count { it == "/module/com.example.a.json" })

                // Overlapping force=true calls share one network round-trip; a later force=true triggers a new request.
                val forceEntered = CompletableDeferred<Unit>()
                val forceRelease = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module/com.example.a.json") {
                        forceEntered.complete(Unit)
                        forceRelease.await()
                    }
                }
                val f1 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = true) }
                forceEntered.await()
                val f2 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = true) }
                val f3 = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.a", force = true) }
                forceRelease.complete(Unit)
                val forcedDetail = f1.await()
                assertSame(forcedDetail, f2.await())
                assertSame(forcedDetail, f3.await())
                assertEquals(2, fixture.requests.count { it == "/module/com.example.a.json" })

                fixture.beforeRequest = {}
                fixture.repository.getDetail("com.example.a", force = true)
                assertEquals(3, fixture.requests.count { it == "/module/com.example.a.json" })
            }
        }

    @Test
    fun `getDetail conditional 304 refreshes TTL with zero body bytes and 200 updates detail and ETag`() =
        runBlocking {
            var now = 10_000_000L
            var version = 1
            val detailHandler: (String) -> Pair<String, Map<String, String>> = { pkg ->
                """{"name":"$pkg","description":"Version $version"}""" to mapOf("ETag" to """W/"detail-v$version"""")
            }
            Fixture(directory.newFile(), detailHandler = detailHandler, clock = { now }).use { fixture ->
                // Initial fetch: HTTP 200 with ETag.
                val initial = fixture.repository.getDetail("com.example.mod")
                assertEquals("Version 1", initial.module.title)
                assertEquals(listOf("/module/com.example.mod.json" to null), fixture.ifNoneMatchHeaders)
                assertEquals(listOf(200), fixture.responseStatuses)
                assertTrue(fixture.responseBodyBytes.get() > 0L)

                // Pull-to-refresh (force=true) sends If-None-Match, gets 304 with 0 body bytes, preserves cached instance.
                fixture.responseBodyBytes.set(0L)
                fixture.responseStatuses.clear()
                fixture.ifNoneMatchHeaders.clear()
                val refreshed = fixture.repository.getDetail("com.example.mod", force = true)
                assertSame(initial, refreshed)
                assertEquals(listOf("/module/com.example.mod.json" to """W/"detail-v1""""), fixture.ifNoneMatchHeaders)
                assertEquals(listOf(304), fixture.responseStatuses)
                assertEquals(0L, fixture.responseBodyBytes.get())

                // After 2-minute TTL expires, non-force getDetail sends If-None-Match, gets 304, and refreshes TTL.
                now += 3 * 60 * 1000L
                fixture.responseBodyBytes.set(0L)
                fixture.responseStatuses.clear()
                fixture.ifNoneMatchHeaders.clear()
                val revalidated = fixture.repository.getDetail("com.example.mod", force = false)
                assertSame(initial, revalidated)
                assertEquals(listOf("/module/com.example.mod.json" to """W/"detail-v1""""), fixture.ifNoneMatchHeaders)
                assertEquals(listOf(304), fixture.responseStatuses)
                assertEquals(0L, fixture.responseBodyBytes.get())

                // Subsequent non-force call within refreshed 2-minute TTL hits memory cache with zero network requests.
                now += 60 * 1000L
                val countBefore = fixture.requests.size
                assertSame(initial, fixture.repository.getDetail("com.example.mod", force = false))
                assertEquals(countBefore, fixture.requests.size)

                // Remote update: HTTP 200 with new ETag replaces cached detail and ETag.
                version = 2
                fixture.responseStatuses.clear()
                fixture.ifNoneMatchHeaders.clear()
                val updated = fixture.repository.getDetail("com.example.mod", force = true)
                assertEquals("Version 2", updated.module.title)
                assertEquals(listOf("/module/com.example.mod.json" to """W/"detail-v1""""), fixture.ifNoneMatchHeaders)
                assertEquals(listOf(200), fixture.responseStatuses)

                // Subsequent conditional request carries the updated ETag.
                fixture.responseStatuses.clear()
                fixture.ifNoneMatchHeaders.clear()
                fixture.responseBodyBytes.set(0L)
                assertSame(updated, fixture.repository.getDetail("com.example.mod", force = true))
                assertEquals(listOf("/module/com.example.mod.json" to """W/"detail-v2""""), fixture.ifNoneMatchHeaders)
                assertEquals(listOf(304), fixture.responseStatuses)
                assertEquals(0L, fixture.responseBodyBytes.get())
            }

            // Unexpected 304 when ifNoneMatch is null throws HttpStatusException(304).
            LoopbackHttpServer { exchange -> exchange.respond(304) }.use { server ->
                val client =
                    createHttpClient()
                        .newBuilder()
                        .addInterceptor { chain ->
                            val original = chain.request()
                            chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
                        }.build()
                try {
                    val api = LsposedRepoApi(client, MirrorState(), createJson())
                    val error = runCatching { api.moduleDetailConditional("com.example.mod", ifNoneMatch = null) }.exceptionOrNull()
                    assertTrue(error is HttpStatusException && error.statusCode == 304)
                } finally {
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }

    @Test
    fun `clearCache invalidates in-flight getDetail writeback and clears stored ETag`() =
        runBlocking {
            Fixture(
                directory.newFile(),
                detailHandler = { pkg -> """{"name":"$pkg","description":"Payload"}""" to mapOf("ETag" to """W/"stale-etag"""") },
            ).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module/com.example.mod.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val inFlight = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.mod", force = false) }
                entered.await()
                fixture.repository.clearCache()
                release.complete(Unit)
                assertEquals("com.example.mod", inFlight.await().module.packageName)

                // The pre-clear response must not populate detailCache or leave behind its ETag.
                fixture.beforeRequest = {}
                fixture.ifNoneMatchHeaders.clear()
                fixture.repository.getDetail("com.example.mod", force = false)
                assertEquals(2, fixture.requests.size)
                assertEquals(listOf("/module/com.example.mod.json" to null), fixture.ifNoneMatchHeaders)
            }
        }

    @Test
    fun `cancelling one waiting getDetail caller does not disrupt other waiters or leak keyed locks`() =
        runBlocking {
            Fixture(
                directory.newFile(),
                detailHandler = { pkg -> """{"name":"$pkg","description":"Payload"}""" to mapOf("ETag" to """W/"v1"""") },
            ).use { fixture ->
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                fixture.beforeRequest = { path ->
                    if (path == "/module/com.example.mod.json") {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                val holder = async(start = CoroutineStart.UNDISPATCHED) { fixture.repository.getDetail("com.example.mod", force = true) }
                entered.await()
                val cancelledWaiter =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.getDetail("com.example.mod", force = true)
                    }
                val survivingWaiter =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.getDetail("com.example.mod", force = true)
                    }

                cancelledWaiter.cancelAndJoin()
                release.complete(Unit)
                val detail = holder.await()
                assertSame(detail, survivingWaiter.await())
                assertEquals(1, fixture.requests.size)
                assertEquals(0, fixture.repository.inFlightDetailLockCount())

                // Cancelling the active holder lets a waiting caller take over and succeed without leaking locks.
                val holder2Entered = CompletableDeferred<Unit>()
                val holder2Release = CompletableDeferred<Unit>()
                val attempts = AtomicInteger()
                fixture.beforeRequest = { path ->
                    if (path == "/module/com.example.mod.json" && attempts.getAndIncrement() == 0) {
                        holder2Entered.complete(Unit)
                        holder2Release.await()
                    }
                }
                val cancelledHolder =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.getDetail("com.example.mod", force = true)
                    }
                holder2Entered.await()
                val retryWaiter =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.repository.getDetail("com.example.mod", force = true)
                    }
                cancelledHolder.cancelAndJoin()
                assertEquals("com.example.mod", retryWaiter.await().module.packageName)
                assertEquals(2, attempts.get())
                assertEquals(0, fixture.repository.inFlightDetailLockCount())
            }
        }

    @Test
    fun `out-of-range pageCount is rejected before allocation or fan-out and falls back to modules json`() =
        runBlocking {
            val invalidPageCounts = listOf(Int.MAX_VALUE, ModuleRepositoryImpl.MAX_PAGINATED_PAGES + 1)
            for (badPageCount in invalidPageCounts) {
                // With backup available: refreshIndexIfNeeded (with onPartial) falls back cleanly to /modules.json.
                val fallbackFile = directory.newFile()
                Fixture(
                    fallbackFile,
                    pageHandler = { page ->
                        """{"page":$page,"pageCount":$badPageCount,"total":1,"modules":[{"name":"com.example.mod"}]}""" to emptyMap()
                    },
                ).use { fixture ->
                    val partials = CopyOnWriteArrayList<List<Module>>()
                    val modules = fixture.repository.refreshIndexIfNeeded(force = true) { partials += it }
                    assertEquals(listOf("backup"), modules.map { it.packageName })
                    assertTrue(partials.isEmpty())
                    assertEquals(listOf("/module-list/1.json"), fixture.requests.filter { it.startsWith("/module-list/") })
                    assertEquals(1, fixture.requests.count { it == "/modules.json" })
                    fixture.repository.awaitPendingWrite()
                    assertFalse(fallbackFile.readText().contains(badPageCount.toString()))
                }

                // Without backup available: getIndex (without onPartial) and refreshIndexIfNeeded (with onPartial)
                // throw IOException cleanly without OutOfMemoryError or requests beyond page 1.
                Fixture(
                    directory.newFile(),
                    pageHandler = { page ->
                        """{"page":$page,"pageCount":$badPageCount,"total":1,"modules":[{"name":"com.example.mod"}]}""" to emptyMap()
                    },
                ).use { fixture ->
                    fixture.beforeRequest = { path ->
                        if (path == "/modules.json") throw HttpStatusException(503, "backup unavailable")
                    }
                    val refreshError =
                        runCatching {
                            fixture.repository.refreshIndexIfNeeded(force = true) {}
                        }.exceptionOrNull()
                    assertTrue("Expected IOException, got $refreshError", refreshError is IOException)
                    assertEquals(listOf("/module-list/1.json"), fixture.requests.filter { it.startsWith("/module-list/") })

                    fixture.requests.clear()
                    val getIndexError = runCatching { fixture.repository.getIndex(force = true) }.exceptionOrNull()
                    assertTrue("Expected IOException, got $getIndexError", getIndexError is IOException)
                    assertEquals(listOf("/module-list/1.json"), fixture.requests.filter { it.startsWith("/module-list/") })
                }
            }
        }

    @Test
    fun `multi-page fetch beyond worker pool size preserves page ordering`() =
        runBlocking {
            val totalPages = 25
            Fixture(
                directory.newFile(),
                pageHandler = { page ->
                    """{"page":$page,"pageCount":$totalPages,"total":$totalPages,"modules":[{"name":"mod-$page"}]}""" to emptyMap()
                },
            ).use { fixture ->
                val modules = fixture.repository.getIndex(force = true)
                assertEquals((1..totalPages).map { "mod-$it" }, modules.map { it.packageName })
                assertEquals(totalPages, fixture.requests.size)
            }
        }

    @Test
    fun `full index fetch decodes scope persists scope_index cache and old module_index cache remains readable`() =
        runBlocking {
            val indexFile = directory.newFile("module_index.json")
            val scopeFile = File(indexFile.parentFile, "scope_index.json")
            // Seed legacy module_index.json without any `scope` field to verify backward compatibility.
            indexFile.writeText(
                """{"savedAtMs":1000000,"mirror":"","modules":[{"name":"com.legacy.mod","description":"Legacy"}]}""",
            )
            Fixture(
                indexFile,
                fullIndexHandler = {
                    """[{"name":"com.wx.mod","description":"WX","scope":["com.tencent.mm"," ","com.tencent.mm"]},{"name":"com.bili.mod","description":"Bili","scope":["tv.danmaku.bili"]}]""" to
                        mapOf("ETag" to "\"full-v1\"")
                },
            ).use { fixture ->
                val legacy = fixture.repository.getCachedIndex()
                assertNotNull(legacy)
                assertEquals(listOf("com.legacy.mod"), legacy!!.map { it.packageName })
                assertEquals(emptyList<String>(), legacy.single().scope)

                // Switching to backup mirror uses /modules.json directly (zero extra requests for scopes).
                fixture.mirror.preferred = "https://backup.modules.lsposed.org/"
                val modules = fixture.repository.getIndex(force = true)
                fixture.repository.awaitPendingWrite()
                fixture.repository.awaitPendingScopeWrite()

                assertEquals(listOf("/modules.json"), fixture.requests)
                assertEquals(listOf("com.tencent.mm"), modules.first { it.packageName == "com.wx.mod" }.scope)
                assertEquals(listOf("tv.danmaku.bili"), modules.first { it.packageName == "com.bili.mod" }.scope)
                assertEquals(
                    mapOf("com.wx.mod" to listOf("com.tencent.mm"), "com.bili.mod" to listOf("tv.danmaku.bili")),
                    fixture.repository.scopeIndex.value,
                )
                assertTrue(scopeFile.exists())
                assertTrue(fixture.repository.cacheSizeBytes() >= indexFile.length() + scopeFile.length())
            }

            // Cold start with a fresh repository restores scope_index.json and merges into cached modules.
            Fixture(indexFile).use { coldFixture ->
                val cached = coldFixture.repository.getCachedIndex()
                assertNotNull(cached)
                assertEquals(listOf("com.tencent.mm"), cached!!.first { it.packageName == "com.wx.mod" }.scope)
                assertEquals(
                    mapOf("com.wx.mod" to listOf("com.tencent.mm"), "com.bili.mod" to listOf("tv.danmaku.bili")),
                    coldFixture.repository.scopeIndex.value,
                )
            }
        }

    @Test
    fun `paginated fetch triggers non-blocking conditional scope backfill with ETag 304 and tolerates failure`() =
        runBlocking {
            val indexFile = directory.newFile("module_index_paginated.json")
            var fullEtag = "\"scopes-v1\""
            var failFull = false
            var now = 1_000_000L
            Fixture(
                indexFile,
                pageHandler = { page ->
                    """{"page":$page,"pageCount":1,"total":1,"modules":[{"name":"com.wx.mod","description":"WX"}]}""" to emptyMap()
                },
                fullIndexHandler = {
                    """[{"name":"com.wx.mod","scope":["com.tencent.mm"]}]""" to mapOf("ETag" to fullEtag)
                },
                clock = { now },
                autoBackfillScopes = true,
            ).use { fixture ->
                fixture.beforeRequest = { path ->
                    if (path == "/modules.json" && failFull) {
                        throw IOException("scope backfill network error")
                    }
                }
                // First paginated fetch succeeds immediately and schedules background /modules.json backfill.
                val first = fixture.repository.getIndex(force = true)
                assertEquals(listOf("com.wx.mod"), first.map { it.packageName })
                fixture.repository.awaitScopeBackfill()
                fixture.repository.awaitPendingScopeWrite()

                assertEquals(mapOf("com.wx.mod" to listOf("com.tencent.mm")), fixture.repository.scopeIndex.value)
                assertEquals(1, fixture.requests.count { it == "/modules.json" })

                // Second forced refresh after 12h scope backfill interval sends If-None-Match and handles 304 Not Modified.
                now += 13L * 60L * 60L * 1_000L
                fixture.repository.getIndex(force = true)
                fixture.repository.awaitScopeBackfill()
                fixture.repository.awaitPendingScopeWrite()

                val fullHeaders = fixture.ifNoneMatchHeaders.filter { it.first == "/modules.json" }.map { it.second }
                assertEquals(listOf(null, fullEtag), fullHeaders)
                assertTrue(fixture.responseStatuses.contains(304))
                assertEquals(mapOf("com.wx.mod" to listOf("com.tencent.mm")), fixture.repository.scopeIndex.value)

                // Failure during background backfill never breaks paginated index refresh or wipes cached scopes.
                now += 13L * 60L * 60L * 1_000L
                failFull = true
                val afterFailure = fixture.repository.getIndex(force = true)
                fixture.repository.awaitScopeBackfill()
                assertEquals(listOf("com.wx.mod"), afterFailure.map { it.packageName })
                assertEquals(mapOf("com.wx.mod" to listOf("com.tencent.mm")), fixture.repository.scopeIndex.value)
            }
        }

    @Test
    fun `getDetail merges scope into scope_index and clearCache deletes scope_index`() =
        runBlocking {
            val indexFile = directory.newFile("module_index_detail.json")
            val scopeFile = File(indexFile.parentFile, "scope_index.json")
            Fixture(
                indexFile,
                pageHandler = { page ->
                    """{"page":$page,"pageCount":1,"total":1,"modules":[{"name":"com.detail.mod","description":"DetailMod"}]}""" to emptyMap()
                },
                detailHandler = { pkg ->
                    """{"name":"$pkg","description":"DetailMod","scope":["com.eg.android.AlipayGphone","com.android.systemui"]}""" to emptyMap()
                },
            ).use { fixture ->
                fixture.repository.getIndex(force = true)
                assertTrue(
                    fixture.repository.scopeIndex.value
                        .isEmpty(),
                )

                val detail = fixture.repository.getDetail("com.detail.mod")
                fixture.repository.awaitPendingScopeWrite()

                assertEquals(listOf("com.eg.android.AlipayGphone", "com.android.systemui"), detail.scope)
                assertEquals(
                    mapOf("com.detail.mod" to listOf("com.eg.android.AlipayGphone", "com.android.systemui")),
                    fixture.repository.scopeIndex.value,
                )
                assertTrue(scopeFile.exists())

                fixture.repository.clearCache()
                assertFalse(scopeFile.exists())
                assertTrue(
                    fixture.repository.scopeIndex.value
                        .isEmpty(),
                )
                assertEquals(0L, fixture.repository.cacheSizeBytes())
            }
        }
}
