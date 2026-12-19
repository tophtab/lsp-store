package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.data.ai.AiException
import io.github.tophtab.lspstore.data.ai.ModuleAiService
import io.github.tophtab.lspstore.data.remote.createAiHttpClient
import io.github.tophtab.lspstore.data.remote.createSharedOkHttpClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ServerSocket

class AiClientTest {
    @get:Rule val tempFolder = TemporaryFolder()

    @Test
    fun cacheFileForPreventsPathTraversal() {
        val dir = tempFolder.newFolder("starry_ai")
        val traversal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "../../etc/passwd")
        val slash = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.ANALYZE, "com.a/../../evil")
        val normal = ModuleAiService.cacheFileFor(dir, ModuleAiService.Kind.EXPLAIN, "com.example.module")

        assertEquals(dir.canonicalFile, traversal.canonicalFile.parentFile)
        assertEquals(dir.canonicalFile, slash.canonicalFile.parentFile)
        assertFalse(".." in traversal.name || '/' in traversal.name)
        assertNotEquals(traversal.name, normal.name)
    }

    @Test
    fun streamReadFailureIsWrappedInAiException() = runBlocking {
        val socket = ServerSocket(0)
        val server = Thread {
            runCatching {
                socket.accept().use { conn ->
                    conn.getInputStream().read(ByteArray(4096))
                    conn.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: 1000\r\nConnection: close\r\n\r\n{\"choices\":").toByteArray(),
                        )
                        flush()
                    }
                }
            }
        }.apply { start() }
        val http = createAiHttpClient(createSharedOkHttpClient())
        try {
            val client = AiClient(
                loadConfig = { AiConfigStore.Config("http://127.0.0.1:${socket.localPort}", "test", "sk-test") },
                client = http,
            )
            val ex = assertThrows(AiException::class.java) { runBlocking { client.chat("sys", "user") } }
            assertTrue(ex.message.orEmpty().isNotBlank())
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
            socket.close()
            server.join(2_000)
        }
    }
}
