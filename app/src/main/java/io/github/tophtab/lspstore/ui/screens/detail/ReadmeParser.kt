package io.github.tophtab.lspstore.ui.screens.detail

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.fromHtml

internal enum class ReadmeAlertKind(
    val defaultTitle: String,
) {
    NOTE("Note"),
    TIP("Tip"),
    IMPORTANT("Important"),
    WARNING("Warning"),
    CAUTION("Caution"),
}

internal data class ReadmeBadge(
    val imageUrl: String,
    val linkUrl: String? = null,
    val alt: String = "",
)

internal data class ReadmeGalleryImage(
    val url: String,
    val caption: String = "",
    val alt: String = "",
)

internal sealed interface ReadmeBlock {
    val path: String

    data class Text(
        val annotated: AnnotatedString,
        override val path: String = "",
        val centered: Boolean = false,
    ) : ReadmeBlock

    data class Heading(
        val level: Int,
        val annotated: AnnotatedString,
        override val path: String = "",
        val centered: Boolean = false,
    ) : ReadmeBlock

    data class Code(
        val text: String,
        override val path: String = "",
    ) : ReadmeBlock

    data class Bullet(
        val annotated: AnnotatedString,
        override val path: String = "",
        val depth: Int = 0,
        val checked: Boolean? = null,
    ) : ReadmeBlock

    data class Ordered(
        val number: Int,
        val annotated: AnnotatedString,
        override val path: String = "",
        val depth: Int = 0,
    ) : ReadmeBlock

    data class Quote(
        val blocks: List<ReadmeBlock>,
        override val path: String = "",
    ) : ReadmeBlock

    data class Alert(
        val kind: ReadmeAlertKind,
        val title: String,
        val blocks: List<ReadmeBlock>,
        override val path: String = "",
    ) : ReadmeBlock

    data class Image(
        val url: String,
        override val path: String = "",
        val linkUrl: String? = null,
        val centered: Boolean = false,
        val alt: String = "",
    ) : ReadmeBlock

    data class Badges(
        val badges: List<ReadmeBadge>,
        override val path: String = "",
        val centered: Boolean = false,
    ) : ReadmeBlock {
        val urls: List<String> get() = badges.map { it.imageUrl }
    }

    data class Table(
        val header: ReadmeTableRow?,
        val rows: List<ReadmeTableRow>,
        override val path: String = "",
    ) : ReadmeBlock

    data class Details(
        val title: String,
        val blocks: List<ReadmeBlock>,
        override val path: String = "",
    ) : ReadmeBlock

    data class Divider(
        override val path: String = "",
    ) : ReadmeBlock
}

internal data class ReadmeTableCell(
    val annotated: AnnotatedString,
    val imageUrl: String? = null,
    val isHeader: Boolean = false,
    val alt: String = "",
    val imageLinkUrl: String? = null,
)

/** Images render separately, so captions strip HTML's OBJ placeholder while keeping rich spans and links. */
internal val ReadmeTableCell.captionAnnotated: AnnotatedString
    get() = annotated.stripObjectReplacementAndTrim()

internal val ReadmeTableCell.captionText: String
    get() = captionAnnotated.text

internal data class ReadmeTableRow(
    val cells: List<ReadmeTableCell>,
    val isHeader: Boolean,
    val path: String = "",
)

/**
 * Pure screenshot layout tables (2+ non-badge images with no text-only rows or
 * text headers) render as a frameless horizontal gallery instead of a grid box.
 */
internal fun ReadmeBlock.Table.toGalleryImages(): List<ReadmeGalleryImage>? {
    val headerImages =
        header
            ?.let { row ->
                val nonBlank = row.cells.filter { it.imageUrl != null || it.annotated.text.isNotBlank() }
                if (nonBlank.isEmpty()) {
                    emptyList()
                } else if (nonBlank.all { it.imageUrl != null && !isBadgeUrl(it.imageUrl) }) {
                    nonBlank.map { ReadmeGalleryImage(it.imageUrl!!, it.captionText, it.alt) }
                } else {
                    return null
                }
            }.orEmpty()
    val bodyImages = mutableListOf<ReadmeGalleryImage>()
    for (row in rows) {
        val nonBlank = row.cells.filter { it.imageUrl != null || it.annotated.text.isNotBlank() }
        if (nonBlank.isEmpty()) continue
        if (!nonBlank.all { it.imageUrl != null && !isBadgeUrl(it.imageUrl) }) return null
        nonBlank.forEach { bodyImages += ReadmeGalleryImage(it.imageUrl!!, it.captionText, it.alt) }
    }
    val all = headerImages + bodyImages
    return all.takeIf { it.size >= 2 }
}

internal class ReadmeLinks(
    val styles: TextLinkStyles,
    val listener: LinkInteractionListener?,
    val inlineCodeBackground: Color,
)

private val TABLE_STOP_TAGS = setOf("table")
private val IGNORED_BLOCK_TAGS = setOf("script", "style", "svg")
private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val CONTAINER_BLOCK_TAGS = setOf("p", "div", "section", "article", "center")

/** Android styling is an adapter; structure and ordering are testable with JVM text renderers. */
internal fun parseReadme(
    structure: ReadmeStructure,
    baseUrl: String?,
    links: ReadmeLinks?,
    dark: Boolean,
    annotate: (String) -> AnnotatedString = { htmlToAnnotated(it, links) },
    plain: (String) -> String = ::plainCodeText,
): List<ReadmeBlock> {
    fun inline(
        nodes: List<ReadmeHtmlNode>,
        stripImages: Boolean = false,
    ): String =
        nodes.joinToString("") { node ->
            inlineReadmeHtml(node, baseUrl, dark, stripImages)
        }

    fun table(node: ReadmeHtmlNode): ReadmeBlock.Table {
        val rows =
            node
                .descendants(TABLE_STOP_TAGS)
                .filter { it.tag == "tr" }
                .map { row ->
                    val cells =
                        row.children.filter { it.tag == "td" || it.tag == "th" }.map { cell ->
                            val picture = cell.descendants(TABLE_STOP_TAGS).firstOrNull { it.tag == "picture" }
                            val imgNode =
                                picture?.children?.firstOrNull { it.tag == "img" }
                                    ?: cell.descendants(TABLE_STOP_TAGS).firstOrNull { it.tag == "img" && it.attributes["src"] != null }
                            val image =
                                picture?.let { resolvePictureUrl(it, baseUrl, dark) }
                                    ?: imgNode?.attributes?.get("src")?.let { src -> resolveReadmeUrl(src, baseUrl, dark) }
                            val alt = imgNode?.let(::extractImageAlt).orEmpty()
                            val imageLinkUrl =
                                if (image != null) {
                                    (picture ?: imgNode)?.let { findEnclosingLinkHref(cell.children, it, baseUrl) }
                                } else {
                                    null
                                }
                            ReadmeTableCell(
                                annotated = annotate(inline(cell.children, stripImages = true)),
                                imageUrl = image,
                                isHeader = cell.tag == "th",
                                alt = alt,
                                imageLinkUrl = imageLinkUrl,
                            )
                        }
                    val isHeaderRow = cells.isNotEmpty() && cells.all { it.isHeader }
                    ReadmeTableRow(cells, isHeaderRow, row.path)
                }.toList()
        val header = rows.firstOrNull { it.isHeader }
        return ReadmeBlock.Table(header, if (header == null) rows else rows.filterNot { it === header }, node.path)
    }

    fun blocks(
        nodes: List<ReadmeHtmlNode>,
        listDepth: Int = 0,
        centered: Boolean = false,
        activeLink: String? = null,
        depth: Int = 0,
    ): List<ReadmeBlock> {
        if (depth > MAX_HTML_NESTING_DEPTH) {
            val fallback = annotate(collectPlainHtmlText(nodes))
            return if (fallback.text.isNotBlank()) {
                listOf(ReadmeBlock.Text(fallback, nodes.firstOrNull()?.path.orEmpty(), centered = centered))
            } else {
                emptyList()
            }
        }
        val output = mutableListOf<ReadmeBlock>()
        val text = StringBuilder()
        var textPath = ""

        fun flush() {
            if (text.isNotEmpty()) {
                val value = annotate(text.toString())
                if (value.text.isNotBlank()) output += ReadmeBlock.Text(value, textPath, centered = centered)
                text.clear()
            }
        }

        fun append(node: ReadmeHtmlNode) {
            if (text.isEmpty()) textPath = node.path
            text.append(inlineReadmeHtml(node, baseUrl, dark))
        }

        fun listItem(
            node: ReadmeHtmlNode,
            number: Int?,
        ) {
            val (checked, cleanedChildren) = extractTaskCheckbox(node.children)
            val (nested, inlineChildren) = cleanedChildren.partition { it.hasBlocks }
            val value = annotate(inline(inlineChildren))
            if (value.text.isNotBlank()) {
                output +=
                    if (number == null || checked != null) {
                        ReadmeBlock.Bullet(value, node.path, listDepth, checked = checked)
                    } else {
                        ReadmeBlock.Ordered(number, value, node.path, listDepth)
                    }
            }
            output += blocks(nested, listDepth + 1, centered = false, activeLink = activeLink, depth = depth + 1)
        }
        for (node in nodes) {
            val nodeCentered = centered || node.isCentered
            when {
                node.tag in IGNORED_BLOCK_TAGS -> {
                    flush()
                }

                node.tag == "aside" &&
                    node.attributes["class"]
                        .orEmpty()
                        .split(' ')
                        .any { it.startsWith("ad-slot") }
                -> {
                    flush()
                }

                node.tag == "div" && alertKindFromClass(node.attributes["class"]) != null -> {
                    flush()
                    val kind = alertKindFromClass(node.attributes["class"])!!
                    val titleNode =
                        node.children.firstOrNull { child ->
                            "markdown-alert-title" in child.attributes["class"].orEmpty().split(' ')
                        }
                    val title =
                        titleNode
                            ?.let { annotate(inline(it.children)).text.trim() }
                            .orEmpty()
                            .ifBlank { kind.defaultTitle }
                    val bodyNodes = node.children.filterNot { it === titleNode }
                    val bodyBlocks = blocks(bodyNodes, listDepth, centered = false, activeLink = activeLink, depth = depth + 1)
                    if (bodyBlocks.isNotEmpty() || title.isNotBlank()) {
                        output += ReadmeBlock.Alert(kind, title, bodyBlocks, node.path)
                    }
                }

                node.tag == "picture" -> {
                    flush()
                    val alt =
                        node.children
                            .firstOrNull { it.tag == "img" }
                            ?.let(::extractImageAlt)
                            .orEmpty()
                    resolvePictureUrl(node, baseUrl, dark)?.let {
                        output += ReadmeBlock.Image(it, node.path, linkUrl = activeLink, centered = nodeCentered, alt = alt)
                    }
                }

                node.tag == "img" -> {
                    flush()
                    val alt = extractImageAlt(node)
                    node.attributes["src"]?.let { resolveReadmeUrl(it, baseUrl, dark) }?.let {
                        output += ReadmeBlock.Image(it, node.path, linkUrl = activeLink, centered = nodeCentered, alt = alt)
                    }
                }

                node.tag == "a" && node.hasBlocks -> {
                    flush()
                    val href = node.attributes["href"]?.let { resolveReadmeLink(it, baseUrl) }
                    output += blocks(node.children, listDepth, centered = nodeCentered, activeLink = href ?: activeLink, depth = depth + 1)
                }

                node.tag == "pre" -> {
                    flush()
                    val value = plain(extractPreCode(node.innerHtml))
                    if (value.isNotBlank()) output += ReadmeBlock.Code(value, node.path)
                }

                node.tag in HEADING_TAGS -> {
                    flush()
                    val value = annotate(inline(node.children))
                    if (value.text.isNotBlank()) {
                        output += ReadmeBlock.Heading(node.tag.last().digitToInt(), value, node.path, centered = nodeCentered)
                    }
                }

                node.tag == "blockquote" -> {
                    flush()
                    val quoted = blocks(node.children, listDepth, centered = false, activeLink = activeLink, depth = depth + 1)
                    if (quoted.isNotEmpty()) {
                        output += quoteOrAlert(quoted, node.path)
                    }
                }

                node.tag == "table" -> {
                    flush()
                    output += table(node)
                }

                node.tag == "details" -> {
                    flush()
                    val summary = node.summary
                    val title = summary?.let { annotate(inline(it.children)).text.trim() }.orEmpty()
                    output +=
                        ReadmeBlock.Details(
                            title,
                            blocks(node.children.filterNot { it === summary }, listDepth, depth = depth + 1),
                            node.path,
                        )
                }

                node.tag == "ul" || node.tag == "ol" -> {
                    flush()
                    var number = node.attributes["start"]?.toIntOrNull() ?: 1
                    for (child in node.children) {
                        if (child.tag == "li") {
                            val current = child.attributes["value"]?.toIntOrNull() ?: number
                            listItem(child, if (node.tag == "ol") current else null)
                            number = current + 1
                        } else {
                            output += blocks(listOf(child), listDepth, depth = depth + 1)
                        }
                    }
                }

                node.tag == "li" -> {
                    flush()
                    listItem(node, null)
                }

                node.tag == "hr" -> {
                    flush()
                    output += ReadmeBlock.Divider(node.path)
                }

                node.tag in CONTAINER_BLOCK_TAGS || node.hasBlocks -> {
                    flush()
                    output += blocks(node.children, listDepth, centered = nodeCentered, activeLink = activeLink, depth = depth + 1)
                }

                else -> {
                    append(node)
                }
            }
        }
        flush()
        return groupBadges(output)
    }
    return blocks(structure.nodes)
}

private val ReadmeHtmlNode.isCentered: Boolean
    get() = tag == "center" || attributes["align"].equals("center", ignoreCase = true)

private fun alertKindFromClass(classAttr: String?): ReadmeAlertKind? {
    if (classAttr.isNullOrBlank()) return null
    val classes = classAttr.split(' ')
    return when {
        "markdown-alert-note" in classes -> ReadmeAlertKind.NOTE
        "markdown-alert-tip" in classes -> ReadmeAlertKind.TIP
        "markdown-alert-important" in classes -> ReadmeAlertKind.IMPORTANT
        "markdown-alert-warning" in classes -> ReadmeAlertKind.WARNING
        "markdown-alert-caution" in classes -> ReadmeAlertKind.CAUTION
        else -> null
    }
}

private val BLOCKQUOTE_ALERT_PREFIX = Regex("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*", RegexOption.IGNORE_CASE)

private fun quoteOrAlert(
    blocks: List<ReadmeBlock>,
    path: String,
): ReadmeBlock {
    val first = blocks.firstOrNull() as? ReadmeBlock.Text ?: return ReadmeBlock.Quote(blocks, path)
    val match = BLOCKQUOTE_ALERT_PREFIX.find(first.annotated.text) ?: return ReadmeBlock.Quote(blocks, path)
    val kind = ReadmeAlertKind.valueOf(match.groupValues[1].uppercase())
    val remainderStart = match.range.last + 1
    val tail =
        if (remainderStart < first.annotated.length) {
            first.annotated.subSequence(remainderStart, first.annotated.length)
        } else {
            AnnotatedString("")
        }
    val remainingBlocks =
        buildList {
            if (tail.text.isNotBlank()) add(first.copy(annotated = tail))
            addAll(blocks.drop(1))
        }
    return ReadmeBlock.Alert(kind, kind.defaultTitle, remainingBlocks, path)
}

private fun extractTaskCheckbox(children: List<ReadmeHtmlNode>): Pair<Boolean?, List<ReadmeHtmlNode>> {
    val directIdx = children.indexOfFirst { it.tag == "input" && it.attributes["type"].equals("checkbox", ignoreCase = true) }
    if (directIdx >= 0) {
        val checked = "checked" in children[directIdx].attributes
        return checked to children.filterIndexed { i, _ -> i != directIdx }
    }
    // Loose task lists wrap `<input type="checkbox">` inside the first `<p>`.
    val firstParagraphIdx = children.indexOfFirst { it.tag == "p" }
    if (firstParagraphIdx >= 0) {
        val paragraph = children[firstParagraphIdx]
        val nestedIdx =
            paragraph.children.indexOfFirst {
                it.tag == "input" && it.attributes["type"].equals("checkbox", ignoreCase = true)
            }
        if (nestedIdx >= 0) {
            val checked = "checked" in paragraph.children[nestedIdx].attributes
            val trimmedParagraph = paragraph.copy(children = paragraph.children.filterIndexed { i, _ -> i != nestedIdx })
            return checked to children.mapIndexed { i, child -> if (i == firstParagraphIdx) trimmedParagraph else child }
        }
    }
    return null to children
}

private fun extractImageAlt(node: ReadmeHtmlNode): String {
    val raw =
        node.attributes["alt"]?.takeIf { it.isNotBlank() }
            ?: node.attributes["title"]?.takeIf { it.isNotBlank() }
            ?: return ""
    return decodeHtmlEntities(raw).trim()
}

internal fun resolvePictureUrl(
    node: ReadmeHtmlNode,
    baseUrl: String?,
    dark: Boolean,
): String? {
    val targetScheme = if (dark) "dark" else "light"
    val matchingSource =
        node.children.firstOrNull { child ->
            child.tag == "source" &&
                child.attributes["media"]?.lowercase()?.contains("prefers-color-scheme") == true &&
                child.attributes["media"]?.lowercase()?.contains(targetScheme) == true
        }
    val sourceUrl =
        matchingSource
            ?.attributes
            ?.get("srcset")
            ?.trim()
            ?.split(SRCSET_SPLIT)
            ?.firstOrNull { it.isNotBlank() }
            ?.let { resolveReadmeUrl(it, baseUrl, dark) }
    if (sourceUrl != null) return sourceUrl
    return node.children
        .firstOrNull { it.tag == "img" }
        ?.attributes
        ?.get("src")
        ?.let { resolveReadmeUrl(it, baseUrl, dark) }
}

private val SRCSET_SPLIT = Regex("[\\s,]+")

private val IGNORED_INLINE_TAGS = setOf("script", "style", "svg", "input")

private fun findEnclosingLinkHref(
    nodes: List<ReadmeHtmlNode>,
    target: ReadmeHtmlNode,
    baseUrl: String?,
    activeHref: String? = null,
    depth: Int = 0,
): String? {
    if (depth > MAX_HTML_NESTING_DEPTH) return null
    for (node in nodes) {
        if (node === target) return activeHref
        if (node.tag in TABLE_STOP_TAGS) continue
        val nextHref =
            if (node.tag == "a") {
                node.attributes["href"]?.let { resolveReadmeLink(it, baseUrl) } ?: activeHref
            } else {
                activeHref
            }
        val found = findEnclosingLinkHref(node.children, target, baseUrl, nextHref, depth + 1)
        if (found != null) return found
    }
    return null
}

private fun collectPlainHtmlText(nodes: List<ReadmeHtmlNode>): String {
    val out = StringBuilder()
    val pending = ArrayDeque<ReadmeHtmlNode>()
    for (i in nodes.lastIndex downTo 0) pending.addLast(nodes[i])
    while (pending.isNotEmpty()) {
        val node = pending.removeLast()
        if (node.tag in IGNORED_INLINE_TAGS) continue
        if (node.children.isEmpty()) {
            if (node.tag.isEmpty()) out.append(node.html)
        } else {
            for (i in node.children.lastIndex downTo 0) pending.addLast(node.children[i])
        }
    }
    return out.toString()
}

/** Link attributes are rewritten from scanned nodes, without scanning the HTML again. */
private fun inlineReadmeHtml(
    node: ReadmeHtmlNode,
    baseUrl: String?,
    dark: Boolean,
    stripImages: Boolean = false,
    depth: Int = 0,
): String {
    if (node.tag in IGNORED_INLINE_TAGS) return ""
    if (stripImages && (node.tag == "img" || node.tag == "picture")) return ""
    if (node.children.isEmpty()) return node.html
    if (depth > MAX_HTML_NESTING_DEPTH) return collectPlainHtmlText(listOf(node))
    val inner = node.children.joinToString("") { inlineReadmeHtml(it, baseUrl, dark, stripImages, depth + 1) }
    if (node.tag == "a") {
        if (stripImages && inner.isBlank()) return ""
        val href = node.attributes["href"]?.let { resolveReadmeLink(it, baseUrl) }
        return if (href == null) inner else "<a href=\"${href.replace("&", "&amp;").replace("\"", "&quot;")}\">$inner</a>"
    }
    return node.openingHtml + inner + node.closingHtml
}

private val HTTP_SCHEMES = setOf("http", "https")

internal fun resolveReadmeLink(
    href: String,
    baseUrl: String?,
): String? {
    val value = decodeHtmlEntities(href).trim()
    if (value.startsWith("mailto:", ignoreCase = true)) return value
    val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
    val resolved =
        if (uri.isAbsolute) {
            uri
        } else {
            baseUrl?.takeIf { it.isNotBlank() }?.let {
                runCatching { java.net.URI(it.trimEnd('/') + "/").resolve(uri) }.getOrNull()
            } ?: return null
        }
    return resolved.toString().takeIf { resolved.scheme?.lowercase() in HTTP_SCHEMES }
}

internal fun plainCodeText(code: String): String = decodeHtmlEntities(code).trim('\r', '\n')

/** Extracts code text from `<pre>` while preserving newlines, indentation, and literal tags. */
internal fun extractPreCode(rawInnerHtml: String): String {
    val trimmed = rawInnerHtml.trim()
    val unwrapped =
        if (trimmed.startsWith("<code", ignoreCase = true) && trimmed.endsWith("</code>", ignoreCase = true)) {
            val openEnd = trimmed.indexOf('>')
            val closeStart = trimmed.length - 7
            if (openEnd in 5..closeStart) trimmed.substring(openEnd + 1, closeStart) else trimmed
        } else {
            trimmed
        }
    // Strip syntax-highlighting wrapper spans GitHub emits around highlighted code
    // while keeping literal tags like `<details>` untouched.
    return HIGHLIGHT_SPAN_TAG.replace(unwrapped, "")
}

private val HIGHLIGHT_SPAN_TAG = Regex("</?span(?:\\s+[^>]*)?>", RegexOption.IGNORE_CASE)

/** Runs of consecutive badge images with matching alignment share a row. */
internal fun groupBadges(blocks: List<ReadmeBlock>): List<ReadmeBlock> {
    val grouped = mutableListOf<ReadmeBlock>()
    val pending = mutableListOf<ReadmeBadge>()
    var path = ""
    var centered = false

    fun flush() {
        if (pending.isNotEmpty()) {
            grouped += ReadmeBlock.Badges(pending.toList(), path, centered = centered)
            pending.clear()
        }
    }
    blocks.forEach { block ->
        when {
            block is ReadmeBlock.Image && isBadgeUrl(block.url) -> {
                if (pending.isNotEmpty() && block.centered != centered) flush()
                if (pending.isEmpty()) {
                    path = block.path
                    centered = block.centered
                }
                pending += ReadmeBadge(block.url, block.linkUrl, block.alt)
            }

            block is ReadmeBlock.Badges -> {
                if (pending.isNotEmpty() && block.centered != centered) flush()
                if (pending.isEmpty()) {
                    path = block.path
                    centered = block.centered
                }
                pending += block.badges
            }

            else -> {
                flush()
                grouped += block
            }
        }
    }
    flush()
    return grouped
}

internal val BADGE_HOSTS =
    setOf(
        "img.shields.io",
        "shields.io",
        "raster.shields.io",
        "badgen.net",
        "flat.badgen.net",
        "badge.fury.io",
        "forthebadge.com",
        "codecov.io",
        "coveralls.io",
        "travis-ci.org",
        "travis-ci.com",
        "circleci.com",
        "jitpack.io",
        "badges.gitter.im",
    )

internal fun isBadgeUrl(url: String): Boolean {
    val withoutQuery = url.lowercase().substringBefore('?').substringBefore('#')
    val withoutScheme = withoutQuery.removePrefix("https://").removePrefix("http://")
    val host = withoutScheme.substringBefore('/')
    val path = "/" + withoutScheme.substringAfter('/', "")
    return host in BADGE_HOSTS ||
        "/badge" in path ||
        "/badges/" in path ||
        path.endsWith("badge.svg") ||
        ("/workflows/" in path && path.endsWith(".svg"))
}

private val IMAGE_EXTENSIONS = setOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg")

/**
 * GitHub wraps standalone screenshots in an `<a href="...same-asset...">`; only
 * treat an image's enclosing link as an external destination when it points to
 * a webpage rather than directly to an image asset.
 */
internal fun isExternalImageLink(
    imageUrl: String,
    linkUrl: String?,
): Boolean {
    if (linkUrl.isNullOrBlank() || linkUrl == imageUrl) return false
    val lower = linkUrl.lowercase()
    val path = lower.substringBefore('?').substringBefore('#')
    if (IMAGE_EXTENSIONS.any { path.endsWith(it) }) return false
    if ("user-images.githubusercontent.com" in lower || "/user-attachments/assets/" in path) return false
    return true
}

internal fun htmlToAnnotated(
    html: String,
    links: ReadmeLinks?,
): AnnotatedString =
    runCatching {
        val parsed =
            if (links == null) {
                AnnotatedString.fromHtml(html)
            } else {
                AnnotatedString.fromHtml(html, links.styles, links.listener)
            }
        links?.let { parsed.withInlineCodeBackground(it.inlineCodeBackground) } ?: parsed
    }.getOrElse { AnnotatedString("") }

/** GitHub renders inline code as monospace only; komi also tints its background. */
internal fun AnnotatedString.withInlineCodeBackground(color: Color): AnnotatedString {
    if (spanStyles.none { it.item.fontFamily == FontFamily.Monospace }) return this
    val builder = AnnotatedString.Builder(this)
    spanStyles.forEach { range ->
        if (range.item.fontFamily == FontFamily.Monospace) {
            builder.addStyle(SpanStyle(background = color), range.start, range.end)
        }
    }
    return builder.toAnnotatedString()
}

internal fun AnnotatedString.stripObjectReplacementAndTrim(): AnnotatedString {
    val cleaned =
        if ('\uFFFC' !in text) {
            this
        } else {
            val builder = AnnotatedString.Builder()
            var start = 0
            while (start < length) {
                val next = text.indexOf('\uFFFC', start)
                if (next < 0) {
                    builder.append(subSequence(start, length))
                    break
                }
                if (next > start) builder.append(subSequence(start, next))
                start = next + 1
            }
            builder.toAnnotatedString()
        }
    var trimStart = 0
    var trimEnd = cleaned.length
    while (trimStart < trimEnd && cleaned.text[trimStart].isWhitespace()) trimStart++
    while (trimEnd > trimStart && cleaned.text[trimEnd - 1].isWhitespace()) trimEnd--
    return if (trimStart == 0 && trimEnd == cleaned.length) {
        cleaned
    } else {
        cleaned.subSequence(trimStart, trimEnd)
    }
}

internal fun resolveReadmeUrl(
    src: String,
    baseUrl: String?,
    dark: Boolean,
): String? {
    val trimmed = decodeHtmlEntities(src).trim()
    if (trimmed.isEmpty() || trimmed.startsWith("data:", ignoreCase = true)) return null
    // GitHub's theme-aware images use #gh-dark-mode-only / #gh-light-mode-only.
    val fragment = trimmed.substringAfter('#', "").lowercase()
    if (fragment.contains("gh-dark-mode-only") && !dark) return null
    if (fragment.contains("gh-light-mode-only") && dark) return null
    val parsed = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
    val resolved =
        if (parsed.isAbsolute) {
            parsed
        } else {
            val base = baseUrl?.takeIf { it.isNotBlank() } ?: return null
            runCatching { java.net.URI(base.trimEnd('/') + "/").resolve(parsed) }.getOrNull() ?: return null
        }
    val scheme = resolved.scheme?.lowercase() ?: return null
    if (scheme !in HTTP_SCHEMES) return null
    val host = resolved.host?.lowercase()
    val path = resolved.rawPath.orEmpty()
    // GitHub blob links are HTML pages; raw.githubusercontent serves the image.
    if ((host == "github.com" || host == "www.github.com") && "/blob/" in path) {
        val blobIndex = path.indexOf("/blob/")
        val rawPath = path.substring(0, blobIndex) + "/" + path.substring(blobIndex + "/blob/".length)
        return buildString {
            append(scheme).append("://raw.githubusercontent.com").append(rawPath)
            resolved.rawQuery?.let { append('?').append(it) }
            resolved.rawFragment?.let { append('#').append(it) }
        }
    }
    val raw = resolved.toString()
    return if (resolved.scheme != scheme) scheme + raw.substring(scheme.length) else raw
}

/** Image src attributes arrive HTML-escaped, e.g. `?sign=..&amp;t=..`. */
internal fun decodeHtmlEntities(value: String): String =
    value
        .let { text ->
            NUMERIC_ENTITY.replace(text) { match ->
                val code = match.groupValues[1].toIntOrNull() ?: match.groupValues[2].toIntOrNull(16)
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
            }
        }.replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

private val NUMERIC_ENTITY = Regex("&#(?:([0-9]+)|[xX]([0-9a-fA-F]+));")
