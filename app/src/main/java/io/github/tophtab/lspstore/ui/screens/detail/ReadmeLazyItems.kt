package io.github.tophtab.lspstore.ui.screens.detail

import io.github.tophtab.lspstore.domain.model.sha256Hex

/** Theme colours do not identify a document; new HTML or a new base URL does. */
internal fun readmeDocumentId(
    html: String?,
    baseUrl: String?,
): String = sha256Hex(baseUrl.orEmpty() + "\u0000" + html.orEmpty())

internal sealed interface ReadmeLazyItem {
    val key: String
    val depth: Int

    data class Block(
        val block: ReadmeBlock,
        override val key: String,
        override val depth: Int,
    ) : ReadmeLazyItem

    data class Details(
        val block: ReadmeBlock.Details,
        val path: String,
        val expanded: Boolean,
        override val key: String,
        override val depth: Int,
    ) : ReadmeLazyItem

    data class TableRow(
        val row: ReadmeTableRow,
        val first: Boolean,
        val last: Boolean,
        override val key: String,
        override val depth: Int,
    ) : ReadmeLazyItem

    data class Gallery(
        val images: List<ReadmeGalleryImage>,
        override val key: String,
        override val depth: Int,
    ) : ReadmeLazyItem
}

/** Expanded descendants and individual table rows join the page's one LazyColumn. */
internal fun readmeLazyItems(
    blocks: List<ReadmeBlock>,
    documentId: String,
    expandedPaths: Set<String>,
): List<ReadmeLazyItem> =
    buildList {
        fun append(
            blocks: List<ReadmeBlock>,
            parent: String = "",
            depth: Int = 0,
        ) {
            if (depth > MAX_HTML_NESTING_DEPTH) return
            blocks.forEachIndexed { index, block ->
                val path = block.path.ifEmpty { "$parent/$index" }
                val key = "readme:$documentId:$path"
                when (block) {
                    is ReadmeBlock.Details -> {
                        val expanded = path in expandedPaths
                        add(ReadmeLazyItem.Details(block, path, expanded, key, depth))
                        if (expanded && depth < MAX_HTML_NESTING_DEPTH) append(block.blocks, path, depth + 1)
                    }

                    is ReadmeBlock.Table -> {
                        val gallery = block.toGalleryImages()
                        if (gallery != null) {
                            add(ReadmeLazyItem.Gallery(gallery, key, depth))
                        } else {
                            val rows = listOfNotNull(block.header) + block.rows
                            rows.forEachIndexed { rowIndex, row ->
                                add(
                                    ReadmeLazyItem.TableRow(
                                        row = row,
                                        first = rowIndex == 0,
                                        last = rowIndex == rows.lastIndex,
                                        key = "$key/row:${row.path.ifEmpty { rowIndex.toString() }}",
                                        depth = depth,
                                    ),
                                )
                            }
                        }
                    }

                    else -> {
                        add(ReadmeLazyItem.Block(block, key, depth))
                    }
                }
            }
        }
        append(blocks)
    }
