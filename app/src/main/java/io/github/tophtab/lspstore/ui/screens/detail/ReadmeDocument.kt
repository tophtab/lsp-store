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

/** One page's parsed content survives composition without retaining a URI handler. */
internal class ReadmeDocument(
    private val parse: (suspend (ReadmeDocumentKey) -> List<ReadmeBlock>)? = null,
    private val computeDocumentId: (String, String?) -> String = ::readmeDocumentId,
) {
    private data class Entry(
        val key: ReadmeDocumentKey,
        val document: ParsedReadmeDocument,
    )

    @Volatile private var entry: Entry? = null

    @Volatile private var structure: Pair<String, ReadmeStructure>? = null
    private val generation = AtomicLong()

    fun cached(key: ReadmeDocumentKey): ParsedReadmeDocument? = entry?.takeIf { it.key == key }?.document

    /** Keep the item count/scroll anchor while recolouring the same document. */
    fun previousContent(key: ReadmeDocumentKey): ParsedReadmeDocument? =
        entry
            ?.takeIf {
                it.key.html == key.html && it.key.baseUrl == key.baseUrl
            }?.document

    suspend fun load(key: ReadmeDocumentKey): ParsedReadmeDocument {
        val request = generation.incrementAndGet()
        cached(key)?.let { return it }
        val document =
            withContext(Dispatchers.Default) {
                val documentId =
                    entry
                        ?.takeIf { it.key.html == key.html && it.key.baseUrl == key.baseUrl }
                        ?.document
                        ?.documentId
                        ?: computeDocumentId(key.html, key.baseUrl)
                val blocks =
                    parse?.invoke(key) ?: run {
                        val scanned =
                            structure?.takeIf { it.first == key.html }?.second ?: scanReadmeStructure(key.html).also {
                                if (generation.get() == request) structure = key.html to it
                            }
                        val links =
                            ReadmeLinks(
                                TextLinkStyles(SpanStyle(color = key.linkColor, textDecoration = TextDecoration.Underline)),
                                listener = null,
                                inlineCodeBackground = key.inlineCodeBackground,
                            )
                        parseReadme(scanned, key.baseUrl, links, key.dark)
                    }
                ParsedReadmeDocument(documentId = documentId, blocks = blocks)
            }
        if (generation.get() == request) entry = Entry(key, document)
        return document
    }
}

/** One page's parsed release notes survive composition and re-colouring off the main thread. */
internal class ReleaseNotesDocument(
    private val parse: (suspend (ReadmeDocumentKey) -> ParsedReleaseNotes)? = null,
) {
    private data class Entry(
        val key: ReadmeDocumentKey,
        val notes: ParsedReleaseNotes,
    )

    @Volatile private var entry: Entry? = null

    @Volatile private var structure: Pair<String, ReadmeStructure>? = null

    @Volatile private var plainText: Pair<String, String?>? = null
    private val generation = AtomicLong()

    fun cached(key: ReadmeDocumentKey): ParsedReleaseNotes? = entry?.takeIf { it.key == key }?.notes

    /** Keep previous notes visible while re-colouring the same release HTML. */
    fun previousContent(key: ReadmeDocumentKey): ParsedReleaseNotes? =
        entry
            ?.takeIf {
                it.key.html == key.html && it.key.baseUrl == key.baseUrl
            }?.notes

    suspend fun load(key: ReadmeDocumentKey): ParsedReleaseNotes {
        val request = generation.incrementAndGet()
        cached(key)?.let { return it }
        val notes =
            withContext(Dispatchers.Default) {
                parse?.invoke(key) ?: run {
                    val plain =
                        plainText?.takeIf { it.first == key.html }?.second ?: htmlToPlainText(key.html).also {
                            if (generation.get() == request) plainText = key.html to it
                        }
                    val scanned =
                        structure?.takeIf { it.first == key.html }?.second ?: scanReadmeStructure(key.html).also {
                            if (generation.get() == request) structure = key.html to it
                        }
                    val links =
                        ReadmeLinks(
                            TextLinkStyles(SpanStyle(color = key.linkColor, textDecoration = TextDecoration.Underline)),
                            listener = null,
                            inlineCodeBackground = key.inlineCodeBackground,
                        )
                    val blocks = parseReadme(scanned, key.baseUrl, links, key.dark).takeIf { it.isNotEmpty() }
                    ParsedReleaseNotes(plainText = plain, richBlocks = blocks)
                }
            }
        if (generation.get() == request) entry = Entry(key, notes)
        return notes
    }
}
