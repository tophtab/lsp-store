package io.github.tophtab.lspstore.ui.screens.detail

/** Source ranges retain inline HTML while the structural scanner stays JVM-only. */
internal data class ReadmeHtmlNode(
    val tag: String,
    val attributes: Map<String, String>,
    val children: List<ReadmeHtmlNode>,
    val path: String,
    private val source: String,
    private val start: Int,
    private val contentStart: Int,
    private val contentEnd: Int,
    private val end: Int,
    val hasBlocks: Boolean,
) {
    val html: String get() = source.substring(start, end)
    val innerHtml: String get() = source.substring(contentStart, contentEnd)
    val openingHtml: String get() = source.substring(start, contentStart)
    val closingHtml: String get() = source.substring(contentEnd, end)
    val summary: ReadmeHtmlNode? get() = children.firstOrNull { it.tag == "summary" }

    fun descendants(stopAt: Set<String> = emptySet()): Sequence<ReadmeHtmlNode> =
        sequence {
            val pending = ArrayDeque<ReadmeHtmlNode>()
            for (i in children.lastIndex downTo 0) pending.addLast(children[i])
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                yield(node)
                if (node.tag !in stopAt) {
                    for (i in node.children.lastIndex downTo 0) pending.addLast(node.children[i])
                }
            }
        }
}

internal data class ReadmeStructure(
    val nodes: List<ReadmeHtmlNode>,
    val scannedTags: Int,
)

internal const val MAX_HTML_NESTING_DEPTH = 64

private val BLOCK_TAGS = setOf("img", "picture", "pre", "blockquote", "table", "details", "ul", "ol", "li", "hr", "h1", "h2", "h3", "h4", "h5", "h6")
private val VOID_TAGS = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
private val OPAQUE_TAGS = setOf("pre", "script", "style", "svg", "textarea")
private val LIST_BOUNDARY_TAGS = setOf("ul", "ol")
private val TABLE_ROW_BOUNDARY_TAGS = setOf("table")
private val TABLE_CELL_BOUNDARY_TAGS = setOf("tr", "table")
private val TABLE_CELL_TAGS = setOf("td", "th")

private data class HtmlTag(
    val name: String,
    val attributes: Map<String, String>,
    val closing: Boolean,
    val selfClosing: Boolean,
    val end: Int,
)

/** Reads a tag once; quoted `>` and unquoted attributes cannot truncate it. */
private fun readTag(
    html: String,
    start: Int,
): HtmlTag? {
    var cursor = start + 1
    val closing = html.getOrNull(cursor) == '/'
    if (closing) cursor++
    if (html.getOrNull(cursor)?.isLetter() != true) return null
    val nameStart = cursor
    while (cursor < html.length && (html[cursor].isLetterOrDigit() || html[cursor] in "-:")) cursor++
    val name = html.substring(nameStart, cursor).lowercase()
    val attributes = mutableMapOf<String, String>()
    var selfClosing = false
    while (cursor < html.length) {
        while (cursor < html.length && html[cursor].isWhitespace()) cursor++
        when (html.getOrNull(cursor)) {
            '>' -> {
                return HtmlTag(name, attributes, closing, selfClosing, cursor + 1)
            }

            '/' -> {
                selfClosing = true
                cursor++
                continue
            }

            null -> {
                return null
            }
        }
        val attributeStart = cursor
        while (cursor < html.length && !html[cursor].isWhitespace() && html[cursor] !in "=/>\"'") cursor++
        if (cursor == attributeStart) {
            cursor++
            continue
        }
        val attribute = html.substring(attributeStart, cursor).lowercase()
        while (cursor < html.length && html[cursor].isWhitespace()) cursor++
        var value = ""
        if (html.getOrNull(cursor) == '=') {
            cursor++
            while (cursor < html.length && html[cursor].isWhitespace()) cursor++
            val quote = html.getOrNull(cursor)?.takeIf { it == '\'' || it == '"' }
            if (quote != null) cursor++
            val valueStart = cursor
            while (cursor < html.length && if (quote != null) html[cursor] != quote else !html[cursor].isWhitespace() && html[cursor] != '>') cursor++
            value = html.substring(valueStart, cursor)
            if (quote != null && cursor < html.length) cursor++
        }
        attributes.putIfAbsent(attribute, value)
    }
    return null
}

private class OpenNode(
    val tag: String,
    val attributes: Map<String, String>,
    val start: Int,
    val contentStart: Int,
) {
    var contentEnd = contentStart
    var end = contentStart
    val children = mutableListOf<OpenNode>()

    fun freeze(
        html: String,
        path: String,
    ): ReadmeHtmlNode {
        class Frame(
            val node: OpenNode,
            val path: String,
            var nextChild: Int = 0,
            val frozenChildren: MutableList<ReadmeHtmlNode> =
                if (node.children.isEmpty()) mutableListOf() else ArrayList(node.children.size),
        )

        val frames = ArrayDeque<Frame>()
        frames.addLast(Frame(this, path))
        var result: ReadmeHtmlNode? = null
        while (frames.isNotEmpty()) {
            val frame = frames.last()
            if (frame.nextChild < frame.node.children.size) {
                val childIndex = frame.nextChild++
                val child = frame.node.children[childIndex]
                frames.addLast(Frame(child, "${frame.path}/$childIndex"))
            } else {
                frames.removeLast()
                val frozenChildren = if (frame.frozenChildren.isEmpty()) emptyList() else frame.frozenChildren
                val frozen =
                    ReadmeHtmlNode(
                        frame.node.tag,
                        frame.node.attributes,
                        frozenChildren,
                        frame.path,
                        html,
                        frame.node.start,
                        frame.node.contentStart,
                        frame.node.contentEnd,
                        frame.node.end,
                        frame.node.tag in BLOCK_TAGS || frozenChildren.any { it.hasBlocks },
                    )
                if (frames.isEmpty()) {
                    result = frozen
                } else {
                    frames.last().frozenChildren += frozen
                }
            }
        }
        return result!!
    }
}

/** One forward tag scan and an ancestor stack handle nesting and missing end tags. */
internal fun scanReadmeStructure(html: String): ReadmeStructure {
    val root = OpenNode("", emptyMap(), 0, 0)
    val stack = mutableListOf(root)
    val overflowTags = mutableListOf<String>()
    val overflowTagCounts = mutableMapOf<String, Int>()
    var cursor = 0
    var textStart = 0
    var scannedTags = 0

    fun text(
        start: Int,
        end: Int,
    ) {
        if (start >= end) return
        stack.last().children +=
            OpenNode("", emptyMap(), start, start).also {
                it.contentEnd = end
                it.end = end
            }
    }

    fun closeFrom(
        index: Int,
        contentEnd: Int,
        end: Int,
    ) {
        while (stack.lastIndex >= index) {
            stack.removeAt(stack.lastIndex).also {
                it.contentEnd = contentEnd
                it.end = end
            }
        }
    }

    fun closeOverflowTag(name: String): Boolean {
        if ((overflowTagCounts[name] ?: 0) <= 0) return false
        while (overflowTags.isNotEmpty()) {
            val popped = overflowTags.removeAt(overflowTags.lastIndex)
            val remaining = (overflowTagCounts[popped] ?: 1) - 1
            if (remaining <= 0) overflowTagCounts.remove(popped) else overflowTagCounts[popped] = remaining
            if (popped == name) return true
        }
        return false
    }

    while (cursor < html.length) {
        val start = html.indexOf('<', cursor)
        if (start < 0) break
        if (html.startsWith("<!--", start)) {
            text(textStart, start)
            cursor = html.indexOf("-->", start + 4).let { if (it < 0) html.length else it + 3 }
            textStart = cursor
            continue
        }
        val tag = readTag(html, start)
        if (tag == null) {
            cursor = start + 1
            continue
        }
        scannedTags++
        text(textStart, start)
        if (tag.closing) {
            if (!closeOverflowTag(tag.name)) {
                val index = stack.indexOfLast { it.tag == tag.name }
                if (index > 0) {
                    overflowTags.clear()
                    overflowTagCounts.clear()
                    // Unclosed descendants end before their ancestor's closing tag.
                    if (stack.lastIndex > index) closeFrom(index + 1, start, start)
                    closeFrom(index, start, tag.end)
                } else {
                    text(start, tag.end)
                }
            }
        } else {
            val boundaries =
                when (tag.name) {
                    "li" -> LIST_BOUNDARY_TAGS
                    "tr" -> TABLE_ROW_BOUNDARY_TAGS
                    "td", "th" -> TABLE_CELL_BOUNDARY_TAGS
                    else -> emptySet()
                }
            if (overflowTags.isEmpty() && boundaries.isNotEmpty()) {
                for (index in stack.lastIndex downTo 1) {
                    if (stack[index].tag in boundaries) break
                    if (stack[index].tag == tag.name || (tag.name in TABLE_CELL_TAGS && stack[index].tag in TABLE_CELL_TAGS)) {
                        closeFrom(index, start, start)
                        break
                    }
                }
            }
            when {
                tag.selfClosing || tag.name in VOID_TAGS -> {
                    stack.last().children += OpenNode(tag.name, tag.attributes, start, tag.end)
                }

                tag.name in OPAQUE_TAGS -> {
                    val node = OpenNode(tag.name, tag.attributes, start, tag.end)
                    stack.last().children += node
                    var search = tag.end
                    var closing: HtmlTag? = null
                    var closeStart = html.length
                    while (search < html.length) {
                        val candidate = html.indexOf("</${tag.name}", search, ignoreCase = true)
                        if (candidate < 0) break
                        val endTag = readTag(html, candidate)
                        if (endTag?.closing == true && endTag.name == tag.name) {
                            closing = endTag
                            closeStart = candidate
                            break
                        }
                        search = candidate + 2
                    }
                    node.contentEnd = closeStart
                    node.end = closing?.end ?: html.length
                    if (closing != null) scannedTags++
                    cursor = node.end
                    textStart = cursor
                    continue
                }

                overflowTags.isNotEmpty() || stack.size >= MAX_HTML_NESTING_DEPTH -> {
                    overflowTags += tag.name
                    overflowTagCounts[tag.name] = (overflowTagCounts[tag.name] ?: 0) + 1
                }

                else -> {
                    val node = OpenNode(tag.name, tag.attributes, start, tag.end)
                    stack.last().children += node
                    stack += node
                }
            }
        }
        cursor = tag.end
        textStart = cursor
    }
    text(textStart, html.length)
    closeFrom(1, html.length, html.length)
    root.contentEnd = html.length
    root.end = html.length
    return ReadmeStructure(root.children.mapIndexed { index, node -> node.freeze(html, index.toString()) }, scannedTags)
}
