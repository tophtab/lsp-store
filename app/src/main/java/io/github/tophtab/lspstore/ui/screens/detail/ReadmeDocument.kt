package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import io.github.tophtab.lspstore.ui.components.htmlToPlainText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

internal data class ReadmeDocumentKey(
    val html: String,
    val baseUrl: String?,
    val dark: Boolean,
    val linkColor: Color,
    val inlineCodeBackground: Color,
)

internal data class ParsedReadmeDocument(
    val documentId: String,
    val blocks: List<ReadmeBlock>,
)

internal data class ParsedReleaseNotes(
    val plainText: String?,
    val richBlocks: List<ReadmeBlock>?,
)

/** Shared off-thread HTML document cache with generation guarding and structure reuse. */
internal abstract class HtmlDocumentCache<T> {
    private data class Entry<T>(
        val key: ReadmeDocumentKey,
        val value: T,
    )

    @Volatile private var entry: Entry<T>? = null

    @Volatile private var structure: Pair<String, ReadmeStructure>? = null
    private val generation = AtomicLong()

    fun cached(key: ReadmeDocumentKey): T? = entry?.takeIf { it.key == key }?.value

    /** Keep previous content visible while recolouring the same HTML document. */
    fun previousContent(key: ReadmeDocumentKey): T? =
        entry
            ?.takeIf {
                it.key.html == key.html && it.key.baseUrl == key.baseUrl
            }?.value

    suspend fun load(key: ReadmeDocumentKey): T {
        val request = generation.incrementAndGet()
        cached(key)?.let { return it }
        val value = withContext(Dispatchers.Default) { parseDocument(key, request) }
        if (isCurrent(request)) entry = Entry(key, value)
        return value
    }

    protected abstract suspend fun parseDocument(
        key: ReadmeDocumentKey,
        request: Long,
    ): T

    protected fun isCurrent(request: Long): Boolean = generation.get() == request

    protected fun parseHtmlBlocks(
        key: ReadmeDocumentKey,
        request: Long,
    ): List<ReadmeBlock> {
        val scanned =
            structure?.takeIf { it.first == key.html }?.second ?: scanReadmeStructure(key.html).also {
                if (isCurrent(request)) structure = key.html to it
            }
        val links =
            ReadmeLinks(
                TextLinkStyles(SpanStyle(color = key.linkColor, textDecoration = TextDecoration.Underline)),
                listener = null,
                inlineCodeBackground = key.inlineCodeBackground,
            )
        return parseReadme(scanned, key.baseUrl, links, key.dark)
    }
}

/** One page's parsed content survives composition without retaining a URI handler. */
internal class ReadmeDocument(
    private val parse: (suspend (ReadmeDocumentKey) -> List<ReadmeBlock>)? = null,
    private val computeDocumentId: (String, String?) -> String = ::readmeDocumentId,
) : HtmlDocumentCache<ParsedReadmeDocument>() {
    override suspend fun parseDocument(
        key: ReadmeDocumentKey,
        request: Long,
    ): ParsedReadmeDocument {
        val documentId = previousContent(key)?.documentId ?: computeDocumentId(key.html, key.baseUrl)
        val blocks = parse?.invoke(key) ?: parseHtmlBlocks(key, request)
        return ParsedReadmeDocument(documentId = documentId, blocks = blocks)
    }
}

/** One page's parsed release notes survive composition and re-colouring off the main thread. */
internal class ReleaseNotesDocument(
    private val parse: (suspend (ReadmeDocumentKey) -> ParsedReleaseNotes)? = null,
) : HtmlDocumentCache<ParsedReleaseNotes>() {
    @Volatile private var plainText: Pair<String, String?>? = null

    override suspend fun parseDocument(
        key: ReadmeDocumentKey,
        request: Long,
    ): ParsedReleaseNotes =
        parse?.invoke(key) ?: run {
            val plain =
                plainText?.takeIf { it.first == key.html }?.second ?: htmlToPlainText(key.html).also {
                    if (isCurrent(request)) plainText = key.html to it
                }
            val blocks = parseHtmlBlocks(key, request).takeIf { it.isNotEmpty() }
            ParsedReleaseNotes(plainText = plain, richBlocks = blocks)
        }
}
