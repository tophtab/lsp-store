@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.tophtab.lspstore.data.probe

import io.github.tophtab.lspstore.data.cache.writeCacheAtomically
import io.github.tophtab.lspstore.data.device.ModuleMarker
import io.github.tophtab.lspstore.data.remote.DownloadMirrorState
import io.github.tophtab.lspstore.data.remote.executeCancellable
import io.github.tophtab.lspstore.domain.model.ReleaseAsset
import io.github.tophtab.lspstore.domain.variant.ApkMeta
import io.github.tophtab.lspstore.domain.variant.ApkProbe
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.Inflater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.cancellation.CancellationException

/** A transport that can return an exact byte range, or the whole file from 0. */
fun interface ByteRangeSource {
    suspend fun read(url: String, start: Long, endInclusive: Long): ByteArray?
}

private const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

class HttpRangeSource @JvmOverloads constructor(
    private val client: OkHttpClient,
    private val allowHttp: Boolean = false,
) : ByteRangeSource {
    override suspend fun read(url: String, start: Long, endInclusive: Long): ByteArray? {
        if (start < 0 || endInclusive < start || endInclusive - start >= MAX_RESPONSE_BYTES) return null
        val parsedUrl = url.toHttpUrlOrNull() ?: return null
        if (!allowHttp && !parsedUrl.isHttps) return null
        val length = endInclusive - start + 1
        val request = Request.Builder()
            .url(parsedUrl)
            .header("Range", "bytes=$start-$endInclusive")
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        return try {
            client.executeCancellable(request) { response ->
                val advertised = response.header("Content-Length")?.toLongOrNull()
                if (advertised != null && advertised != length) return@executeCancellable null
                val encoding = response.header("Content-Encoding")
                if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                    return@executeCancellable null
                }
                val valid = when (response.code) {
                    206 -> validContentRange(response.header("Content-Range"), start, endInclusive)
                    // An ignored Range is accepted only for the complete bounded file.
                    200 -> start == 0L && advertised == length
                    else -> false
                }
                val body = response.body
                if (!valid || body == null) null else readExactRange(body.byteStream(), length.toInt())
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }
    }

    private fun validContentRange(header: String?, start: Long, end: Long): Boolean {
        val match = CONTENT_RANGE.matchEntire(header?.trim().orEmpty()) ?: return false
        val actualStart = match.groupValues[1].toLongOrNull() ?: return false
        val actualEnd = match.groupValues[2].toLongOrNull() ?: return false
        val total = match.groupValues[3]
        return actualStart == start && actualEnd == end &&
            (total == "*" || total.toLongOrNull()?.let { it > end } == true)
    }

    private fun readExactRange(stream: InputStream, length: Int): ByteArray? {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = stream.read(bytes, offset, length - offset)
            if (read < 0) return null
            offset += read
        }
        // Unknown/chunked lengths must reach EOF. Read at most one extra byte.
        return if (stream.read() < 0) bytes else null
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)
    }
}

/**
 * P2 Range probe: central directory + AndroidManifest.xml +
 * `META-INF/xposed/module.prop`, with an 8 MB whole-file fallback, a persisted
 * LRU cache and a 10-minute negative cache. Any failure returns null and the
 * caller stays on the file-name layer — probing never blocks an install.
 */
class RangeProbe(
    private val source: ByteRangeSource,
    private val cacheFile: File,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val mirrorState: DownloadMirrorState = DownloadMirrorState(),
) : ApkProbe {

    constructor(
        client: OkHttpClient,
        cacheDir: File,
        json: Json,
        mirrorState: DownloadMirrorState = DownloadMirrorState(),
    ) : this(
        source = HttpRangeSource(client),
        cacheFile = File(cacheDir, CACHE_FILE),
        json = json,
        mirrorState = mirrorState,
    )

    private val mutex = Mutex()
    private val semaphore = Semaphore(MAX_CONCURRENCY)
    private val failures = ProbeFailureCache(clock)
    private var cache: LinkedHashMap<String, ApkMeta>? = null

    private val inFlight = KeyedMutex<String>()

    override suspend fun cached(asset: ReleaseAsset): ApkMeta? = cacheGet(cacheKey(asset))

    override suspend fun fetch(asset: ReleaseAsset): ApkMeta? =
        inFlight.withLock(cacheKey(asset)) { fetchOnce(asset) }

    private suspend fun fetchOnce(asset: ReleaseAsset): ApkMeta? {
        val key = cacheKey(asset)
        cacheGet(key)?.let { return it }
        if (failedRecently(key)) return null
        mirrorState.awaitLoaded()
        val urls = mirrorState.resolveAssetUrls(asset)
        val meta = semaphore.withPermit {
            withTimeoutOrNull(TIMEOUT_MS) {
                urls.firstNotNullOfOrNull { url ->
                    try {
                        probe(url, asset.size)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }
        if (meta == null) {
            mutex.withLock { failures.record(key) }
        } else {
            cachePut(key, meta)
        }
        return meta
    }

    private suspend fun probe(url: String, size: Long): ApkMeta? {
        if (size <= 0L) return null
        val tailStart = maxOf(0L, size - TAIL_BYTES)
        val tail = source.read(url, tailStart, size - 1) ?: return fullProbe(url, size)
        if (tail.size > MAX_TRAFFIC) return null
        // TAIL_BYTES exceeds max standard EOCD (65,557 B); if parsing a valid tail fails, fullProbe would fail identically.
        val end = ZipDirectory.findEndRecord(tail) ?: return null
        if (end.directorySize <= 0L || end.directorySize > MAX_DIRECTORY_BYTES) return null
        if (end.directoryOffset < 0L || end.directoryOffset > size - end.directorySize) return null
        val directory = source.read(
            url,
            end.directoryOffset,
            end.directoryOffset + end.directorySize - 1,
        ) ?: return fullProbe(url, size)
        var traffic = tail.size.toLong() + directory.size
        if (traffic > MAX_TRAFFIC) return null
        val (entries, abis) = ZipDirectory.scanApkDirectory(directory, end.entryCount, PROBE_ENTRY_NAMES)
        if (entries.isEmpty()) return null

        return buildMeta(entries, abis) { entry ->
            readRemoteEntry(url, size, entry) { bytes ->
                traffic += bytes
                traffic <= MAX_TRAFFIC
            }
        }
    }

    private suspend fun readRemoteEntry(
        url: String,
        size: Long,
        entry: ZipEntry,
        acceptBytes: (Int) -> Boolean,
    ): ByteArray? {
        if (entry.uncompressedSize == 0L) return byteArrayOf()
        if (entry.compressedSize <= 0L || entry.compressedSize > MAX_ENTRY_BYTES) return null
        if (entry.localHeaderOffset < 0L || entry.localHeaderOffset > size - 30L) return null
        val header = source.read(url, entry.localHeaderOffset, entry.localHeaderOffset + 29) ?: return null
        val dataOffset = ZipDirectory.dataOffset(header) ?: return null
        val start = entry.localHeaderOffset + dataOffset
        if (start < entry.localHeaderOffset || start > size - entry.compressedSize) return null
        val data = source.read(url, start, start + entry.compressedSize - 1) ?: return null
        if (!acceptBytes(header.size + data.size)) return null
        return decompress(entry, data)
    }

    private suspend fun fullProbe(url: String, size: Long): ApkMeta? {
        if (size <= 0L || size > MAX_FULL_BYTES) return null
        val bytes = source.read(url, 0, size - 1) ?: return null
        if (bytes.size.toLong() != size) return null
        val end = ZipDirectory.findEndRecord(bytes) ?: return null
        val limit = bytes.size.toLong()
        if (end.directoryOffset < 0L ||
            end.directorySize < 0L ||
            end.directoryOffset > limit - end.directorySize
        ) {
            return null
        }
        val start = end.directoryOffset.toInt()
        val finish = (end.directoryOffset + end.directorySize).toInt()
        val (entries, abis) = ZipDirectory.scanApkDirectory(
            bytes.copyOfRange(start, finish),
            end.entryCount,
            PROBE_ENTRY_NAMES,
        )
        if (entries.isEmpty()) return null
        return buildMeta(entries, abis) { entry -> extractLocal(bytes, entry) }
    }

    private suspend fun buildMeta(
        entries: List<ZipEntry>,
        abis: Set<String>,
        readEntry: suspend (ZipEntry) -> ByteArray?,
    ): ApkMeta? {
        var manifestEntry: ZipEntry? = null
        var propEntry: ZipEntry? = null
        var scopeEntry: ZipEntry? = null
        var hasModernMarker = false
        var hasLegacyInit = false
        for (entry in entries) {
            when (entry.name) {
                ANDROID_MANIFEST -> if (manifestEntry == null) manifestEntry = entry
                ModuleMarker.MODULE_PROP -> {
                    if (propEntry == null) propEntry = entry
                    hasModernMarker = true
                }
                ModuleMarker.SCOPE_LIST -> if (scopeEntry == null) scopeEntry = entry
                ModuleMarker.LEGACY_INIT -> hasLegacyInit = true
                in ModuleMarker.MODERN_MARKERS -> hasModernMarker = true
            }
        }
        val manifest = manifestEntry ?: return null
        if (manifest.uncompressedSize > MAX_ENTRY_BYTES ||
            manifest.compressedSize > MAX_ENTRY_BYTES
        ) {
            return null
        }
        val manifestBytes = readEntry(manifest) ?: return null
        val facts = AxmlParser.parse(manifestBytes) ?: return null

        val moduleProp = if (propEntry != null &&
            propEntry.uncompressedSize <= MAX_PROP_BYTES &&
            propEntry.compressedSize <= MAX_PROP_BYTES
        ) {
            val bytes = readEntry(propEntry) ?: return null
            parseProperties(bytes)
        } else {
            emptyMap()
        }
        val scope = if (scopeEntry != null &&
            scopeEntry.uncompressedSize in 1..MAX_PROP_BYTES &&
            scopeEntry.compressedSize in 1..MAX_PROP_BYTES
        ) {
            readEntry(scopeEntry)
                ?.let { String(it, Charsets.UTF_8) }
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toList()
                .orEmpty()
        } else {
            emptyList()
        }

        val legacyDeclaration = facts.metaData.containsKey(ModuleMarker.META_XPOSED_MODULE) ||
            facts.metaData.containsKey(ModuleMarker.META_XPOSED_MIN_VERSION)
        return ApkMeta(
            packageName = facts.packageName,
            versionCode = facts.versionCode,
            versionName = facts.versionName,
            minSdk = facts.minSdk,
            targetSdk = facts.targetSdk,
            debuggable = facts.debuggable,
            abis = abis,
            universal = false,
            hasXposedDeclaration = legacyDeclaration || facts.hasLibXposedProvider ||
                hasModernMarker || hasLegacyInit,
            minApiVersion = moduleProp["minApiVersion"]?.toIntOrNull(),
            targetApiVersion = moduleProp["targetApiVersion"]?.toIntOrNull(),
            hasLegacyInit = hasLegacyInit,
            scope = scope,
        )
    }

    private fun extractLocal(bytes: ByteArray, entry: ZipEntry): ByteArray? {
        val limit = bytes.size.toLong()
        if (entry.localHeaderOffset < 0L || entry.localHeaderOffset > limit - 30L) return null
        val offset = entry.localHeaderOffset.toInt()
        val dataOffset = ZipDirectory.dataOffset(bytes.copyOfRange(offset, offset + 30)) ?: return null
        val startLong = entry.localHeaderOffset + dataOffset
        if (entry.compressedSize < 0L ||
            startLong < entry.localHeaderOffset ||
            startLong > limit - entry.compressedSize
        ) {
            return null
        }
        val start = startLong.toInt()
        val end = (startLong + entry.compressedSize).toInt()
        return decompress(entry, bytes.copyOfRange(start, end))
    }

    private fun decompress(entry: ZipEntry, data: ByteArray): ByteArray? {
        if (entry.uncompressedSize == 0L) return byteArrayOf()
        if (entry.uncompressedSize < 0L || entry.uncompressedSize > MAX_ENTRY_BYTES) return null
        return when (entry.method) {
            0 -> data
            8 -> runCatching {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(data)
                    val output = ByteArray(entry.uncompressedSize.toInt())
                    var total = 0
                    while (!inflater.finished() && total < output.size) {
                        val read = inflater.inflate(output, total, output.size - total)
                        if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                        total += read
                    }
                    output.copyOf(total)
                } finally {
                    inflater.end()
                }
            }.getOrNull()

            else -> null
        }
    }

    private val persistMutex = Mutex()

    private suspend fun cacheGet(key: String): ApkMeta? = mutex.withLock { loadCache()[key] }

    private suspend fun cachePut(key: String, meta: ApkMeta) {
        mutex.withLock {
            failures.remove(key)
            loadCache()[key] = meta
        }
        persist()
    }

    private suspend fun loadCache(): LinkedHashMap<String, ApkMeta> {
        cache?.let { return it }
        val stored = withContext(Dispatchers.IO) {
            runCatching {
                if (!cacheFile.exists()) return@runCatching null
                BufferedInputStream(FileInputStream(cacheFile)).use {
                    json.decodeFromStream(ProbeCache.serializer(), it)
                }
            }.getOrNull()
        } ?: ProbeCache()
        val map = object : LinkedHashMap<String, ApkMeta>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ApkMeta>): Boolean =
                size > MAX_CACHE_ENTRIES
        }
        map.putAll(stored.entries)
        cache = map
        return map
    }

    private suspend fun persist() {
        persistMutex.withLock {
            val latest = mutex.withLock { cache?.toMap() } ?: return@withLock
            withContext(Dispatchers.IO) {
                runCatching {
                    cacheFile.parentFile?.mkdirs()
                    writeCacheAtomically(cacheFile) { output ->
                        json.encodeToStream(ProbeCache.serializer(), ProbeCache(latest), output)
                    }
                }
            }
        }
    }

    private suspend fun failedRecently(key: String): Boolean = mutex.withLock {
        failures.contains(key)
    }

    private fun cacheKey(asset: ReleaseAsset): String =
        asset.downloadUrl.substringBefore('?') + "|" + asset.size

    private fun parseProperties(bytes: ByteArray): Map<String, String> =
        String(bytes, Charsets.UTF_8).lineSequence()
            .mapNotNull { line ->
                val index = line.indexOf('=')
                if (index <= 0) null
                else line.substring(0, index).trim() to line.substring(index + 1).trim()
            }
            .toMap()

    private companion object {
        const val CACHE_FILE = "variant-cache.json"
        const val ANDROID_MANIFEST = "AndroidManifest.xml"
        val PROBE_ENTRY_NAMES = ModuleMarker.MODERN_MARKERS + setOf(
            ANDROID_MANIFEST,
            ModuleMarker.SCOPE_LIST,
            ModuleMarker.LEGACY_INIT,
        )
        const val TAIL_BYTES = 70_000L
        const val MAX_TRAFFIC = 1_500_000L
        const val MAX_FULL_BYTES = 8L * 1024 * 1024
        const val MAX_DIRECTORY_BYTES = 1_000_000L
        const val MAX_ENTRY_BYTES = 2L * 1024 * 1024
        const val MAX_PROP_BYTES = 64L * 1024
        const val MAX_CACHE_ENTRIES = 500
        const val MAX_CONCURRENCY = 3
        const val TIMEOUT_MS = 20_000L
    }
}

@Serializable
private data class ProbeCache(
    val entries: Map<String, ApkMeta> = emptyMap(),
)

/** Accessed under RangeProbe's cache mutex; expiry and size both bound retention. */
internal class ProbeFailureCache(
    private val clock: () -> Long,
    private val ttlMs: Long = 10 * 60 * 1000L,
    private val capacity: Int = 500,
) {
    private val failures = LinkedHashMap<String, Long>()
    val size: Int get() { prune(clock()); return failures.size }

    fun contains(key: String): Boolean {
        prune(clock())
        return key in failures
    }

    fun record(key: String) {
        val now = clock()
        prune(now)
        failures.remove(key)
        failures[key] = now
        while (failures.size > capacity) failures.remove(failures.keys.first())
    }

    fun remove(key: String) { failures.remove(key) }

    private fun prune(now: Long) {
        failures.entries.removeAll { (_, at) -> now < at || now - at >= ttlMs }
    }
}

/** Includes waiting callers in the reference count, including cancelled waiters. */
internal class KeyedMutex<K> {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<K, Entry>()

    val size: Int get() = synchronized(entries) { entries.size }

    suspend fun <T> withLock(key: K, action: suspend () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { action() }
        } finally {
            synchronized(entries) {
                entry.users--
                if (entry.users == 0) entries.remove(key)
            }
        }
    }
}
