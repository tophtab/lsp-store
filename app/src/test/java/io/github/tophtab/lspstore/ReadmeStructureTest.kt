package io.github.tophtab.lspstore

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeAlertKind
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeBlock
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeDocument
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeDocumentKey
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeLazyItem
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeTableCell
import io.github.tophtab.lspstore.ui.screens.detail.captionText
import io.github.tophtab.lspstore.ui.screens.detail.decodeHtmlEntities
import io.github.tophtab.lspstore.ui.screens.detail.isExternalImageLink
import io.github.tophtab.lspstore.ui.screens.detail.parseReadme
import io.github.tophtab.lspstore.ui.screens.detail.readmeDocumentId
import io.github.tophtab.lspstore.ui.screens.detail.readmeLazyItems
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeLink
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeUrl
import io.github.tophtab.lspstore.ui.screens.detail.scanReadmeStructure
import io.github.tophtab.lspstore.ui.screens.detail.toGalleryImages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadmeStructureTest {
    private val base = "https://github.com/example/module/blob/main"

    private fun blocks(
        html: String,
        dark: Boolean = false,
    ): List<ReadmeBlock> =
        parseReadme(
            scanReadmeStructure(html),
            base,
            null,
            dark,
            annotate = { AnnotatedString(decodeHtmlEntities(it.replace(Regex("<[^>]*>"), "")).trim()) },
            plain = ::decodeHtmlEntities,
        )

    @Test
    fun nestedDetailsOnlyUseTheirOwnDirectSummaryAndKeepTrailingBody() {
        val parsed = blocks("""<details><summary>Outer</summary><p>before</p><details><summary>Inner</summary><p>inside</p></details><p>after</p></details><p>tail</p>""")
        val outer = parsed[0] as ReadmeBlock.Details
        val inner = outer.blocks[1] as ReadmeBlock.Details
        assertEquals("Outer", outer.title)
        assertEquals("Inner", inner.title)
        assertEquals("before", (outer.blocks[0] as ReadmeBlock.Text).annotated.text)
        assertEquals("after", (outer.blocks[2] as ReadmeBlock.Text).annotated.text)
        assertEquals("tail", (parsed[1] as ReadmeBlock.Text).annotated.text)
        val noSummary = blocks("<details><details><summary>Nested</summary>body</details>end</details>").single() as ReadmeBlock.Details
        assertEquals("", noSummary.title)
        assertEquals("Nested", (noSummary.blocks[0] as ReadmeBlock.Details).title)
    }

    @Test
    fun identicalFoldTitlesHaveIndependentStablePaths() {
        val html = "<details><summary>Same</summary>one</details><details><summary>Same</summary>two</details>"
        val parsed = blocks(html)
        assertNotEquals(parsed[0].path, parsed[1].path)
        val items = readmeLazyItems(parsed, "doc", setOf(parsed[1].path))
        assertEquals(3, items.size)
        assertFalse((items[0] as ReadmeLazyItem.Details).expanded)
        assertTrue((items[1] as ReadmeLazyItem.Details).expanded)
        assertEquals("two", ((items[2] as ReadmeLazyItem.Block).block as ReadmeBlock.Text).annotated.text)
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }

    @Test
    fun collapsingAParentPreservesTheSavedDescendantChoiceAndExpansionOrder() {
        val parsed = blocks("<details><summary>A</summary>first<details><summary>B</summary>second</details>third</details>tail")
        val outer = parsed[0] as ReadmeBlock.Details
        val inner = outer.blocks[1] as ReadmeBlock.Details
        val saved = setOf(outer.path, inner.path)
        val expanded = readmeLazyItems(parsed, "doc", saved)
        assertEquals(
            listOf("A", "first", "B", "second", "third", "tail"),
            expanded.map {
                when (it) {
                    is ReadmeLazyItem.Details -> it.block.title
                    is ReadmeLazyItem.Block -> (it.block as ReadmeBlock.Text).annotated.text
                    else -> error("unexpected table")
                }
            },
        )
        assertEquals(2, readmeLazyItems(parsed, "doc", saved - outer.path).size)
        assertEquals(expanded, readmeLazyItems(parsed, "doc", saved))
    }

    @Test
    fun tablesUseLazyRowsAndKeepImagesCaptionsAndNestedTablesSeparate() {
        val html = """<table><thead><tr><th>Title</th></tr></thead><tbody><tr><td><img src='images/a.png'>caption</td></tr><tr><td>last<table><tr><td>nested</td></tr></table></td></tr></tbody></table>"""
        val table = blocks(html).single() as ReadmeBlock.Table
        assertEquals(2, table.rows.size)
        assertEquals("https://raw.githubusercontent.com/example/module/main/images/a.png", table.rows[0].cells[0].imageUrl)
        assertEquals("caption", table.rows[0].cells[0].captionText)
        val items = readmeLazyItems(listOf(table), "doc", emptySet()).map { it as ReadmeLazyItem.TableRow }
        assertEquals(3, items.size)
        assertTrue(items.first().first)
        assertTrue(items.last().last)
        assertEquals(3, items.map { it.key }.toSet().size)
    }

    @Test
    fun aLargeTableDoesNotBecomeOneEagerItem() {
        val html =
            buildString {
                append("<table>")
                repeat(1_000) { append("<tr><td>$it</td></tr>") }
                append("</table>")
            }
        val scanned = scanReadmeStructure(html)
        assertEquals(4_002, scanned.scannedTags)
        val items = readmeLazyItems(blocks(html), "doc", emptySet())
        assertEquals(1_000, items.size)
        assertTrue(items.all { it is ReadmeLazyItem.TableRow })
    }

    @Test
    fun tagsInsidePreAreOpaqueAndEscapedCodeIsDisplayedLiterally() {
        val html = "<pre><code><details><summary>code</summary></details> &lt;img src=&#39;x&#39;&gt;</code></pre><p>tail</p>"
        val scanned = scanReadmeStructure(html)
        assertEquals(4, scanned.scannedTags)
        assertTrue(scanned.nodes[0].children.isEmpty())
        val parsed = blocks(html)
        assertEquals("<details><summary>code</summary></details> <img src='x'>", (parsed[0] as ReadmeBlock.Code).text)
        assertEquals("tail", (parsed[1] as ReadmeBlock.Text).annotated.text)
    }

    @Test
    fun nestedListsKeepNumberingDepthAndTextAfterTheNestedList() {
        val parsed = blocks("<ol start=3><li>outer<ul><li>inner</li></ul></li><li value=8>next</li></ol><p>tail</p>")
        assertEquals(3, (parsed[0] as ReadmeBlock.Ordered).number)
        assertEquals("outer", (parsed[0] as ReadmeBlock.Ordered).annotated.text)
        assertEquals(1, (parsed[1] as ReadmeBlock.Bullet).depth)
        assertEquals("inner", (parsed[1] as ReadmeBlock.Bullet).annotated.text)
        assertEquals(8, (parsed[2] as ReadmeBlock.Ordered).number)
        assertEquals("tail", (parsed[3] as ReadmeBlock.Text).annotated.text)
    }

    @Test
    fun relativeLinksAndQuotedDelimitersUseTheScannedAttributes() {
        val structure = scanReadmeStructure("<p><a title='x > y' href='docs/help?x=1&amp;y=2'>help</a></p><img src=images/p.png>")
        val rendered = mutableListOf<String>()
        parseReadme(structure, base, null, false, annotate = {
            rendered += it
            AnnotatedString("text")
        }, plain = { it })
        assertTrue(rendered.single().contains("href=\"$base/docs/help?x=1&amp;y=2\""))
        assertEquals("images/p.png", structure.nodes[1].attributes["src"])
        assertEquals("mailto:a@example.test", resolveReadmeLink("mailto:a@example.test", base))
        assertNull(resolveReadmeLink("javascript:alert(1)", base))
    }

    @Test
    fun themeImagesShareDocumentIdentityWhileHtmlChangesResetIt() {
        val html = "<details><summary>fold</summary><img src='light.png#gh-light-mode-only'><img src='dark.png#gh-dark-mode-only'><p>tail</p></details>"
        val light = blocks(html)
        val dark = blocks(html, dark = true)
        val path = light.single().path
        val document = readmeDocumentId(html, base)
        val lightItems = readmeLazyItems(light, document, setOf(path))
        val darkItems = readmeLazyItems(dark, document, setOf(path))
        assertEquals(lightItems[0].key, darkItems[0].key)
        assertEquals(lightItems.last().key, darkItems.last().key)
        assertTrue((darkItems[0] as ReadmeLazyItem.Details).expanded)
        assertNotEquals(document, readmeDocumentId(html + "new", base))
        assertNotEquals(document, readmeDocumentId(html, "https://other.example/"))
    }

    @Test
    fun incompleteHtmlClosesAncestorsAndImpliedTableAndListSiblings() {
        val parsed = blocks("<details><summary>fold</summary><table><tr><td>one<td>two<tr><td>three</table><ul><li>a<li>b</ul>tail")
        val details = parsed.single() as ReadmeBlock.Details
        val table = details.blocks[0] as ReadmeBlock.Table
        assertEquals(listOf(2, 1), table.rows.map { it.cells.size })
        assertEquals(listOf("a", "b"), details.blocks.filterIsInstance<ReadmeBlock.Bullet>().map { it.annotated.text })
        assertEquals("tail", (details.blocks.last() as ReadmeBlock.Text).annotated.text)
    }

    @Test
    fun injectedScriptsCommentsSvgAndAdsDoNotRemoveCodeOrTheFollowingText() {
        val parsed = blocks("<script>if (a < b) {}</script><!-- hidden --><svg><path/></svg><aside class='ad-slot'>ad</aside><p>body</p><pre>&lt;script&gt;sample&lt;/script&gt;</pre>")
        assertEquals(2, parsed.size)
        assertEquals("body", (parsed[0] as ReadmeBlock.Text).annotated.text)
        assertEquals("<script>sample</script>", (parsed[1] as ReadmeBlock.Code).text)
    }

    @Test
    fun defaultCodeRendererPreservesMultilineIndentationAndHandlesMalformedCodeTag() {
        val multilineHtml =
            """
            <pre><code><span class="pl-k">fun</span> greet() {
                println(&quot;hello &lt;world&gt; &amp; friends&quot;)
            }</code></pre>
            """.trimIndent()
        val parsed =
            parseReadme(
                scanReadmeStructure(multilineHtml),
                baseUrl = null,
                links = null,
                dark = false,
                annotate = { AnnotatedString(decodeHtmlEntities(it.replace(Regex("<[^>]*>"), "")).trim()) },
            )
        val code = parsed.single() as ReadmeBlock.Code
        assertEquals(
            "fun greet() {\n    println(\"hello <world> & friends\")\n}",
            code.text,
        )

        val malformed = "<pre><code</code></pre>"
        val malformedParsed =
            parseReadme(
                scanReadmeStructure(malformed),
                baseUrl = null,
                links = null,
                dark = false,
                annotate = { AnnotatedString(it) },
            )
        assertTrue(malformedParsed.isNotEmpty())
    }

    @Test
    fun tableWithRowHeaderCellsKeepsAllDataRows() {
        val html =
            """
            <table>
              <tr><th>Key</th><th>Value</th></tr>
              <tr><th>Row 1</th><td>Alpha</td></tr>
              <tr><th>Row 2</th><td>Beta</td></tr>
            </table>
            """.trimIndent()
        val table = blocks(html).single() as ReadmeBlock.Table
        assertNotNull(table.header)
        assertEquals(listOf("Key", "Value"), table.header!!.cells.map { it.annotated.text })
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Row 1", "Alpha"), table.rows[0].cells.map { it.annotated.text })
        assertEquals(listOf("Row 2", "Beta"), table.rows[1].cells.map { it.annotated.text })
    }

    @Test
    fun urlAndLinkResolutionEnforcesAllowlistsAndExactGithubHost() {
        assertEquals("https://example.com/a.png", resolveReadmeUrl("HTTPS://example.com/a.png", base, dark = false))
        assertEquals("http://example.com/a.png", resolveReadmeUrl("HTTP://example.com/a.png", base, dark = false))
        listOf("file:///etc/passwd", "FILE:///etc/passwd", "content://a/b", "data:image/png;base64,AA", "javascript:alert(1)")
            .forEach { assertNull(resolveReadmeUrl(it, base, dark = false)) }

        assertEquals("HTTPS://example.com/docs", resolveReadmeLink("HTTPS://example.com/docs", base))
        assertEquals("MAILTO:dev@example.com", resolveReadmeLink("MAILTO:dev@example.com", base))
        assertNull(resolveReadmeLink("JAVASCRIPT:alert(1)", base))
        assertNull(resolveReadmeLink("file:///sdcard/a", base))

        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/docs/blob/sample.png",
            resolveReadmeUrl("https://github.com/owner/repo/blob/main/docs/blob/sample.png", base, dark = false),
        )
        assertEquals(
            "https://raw.githubusercontent.com/owner/repo/main/img.png",
            resolveReadmeUrl("https://www.github.com/owner/repo/blob/main/img.png", base, dark = false),
        )
        assertEquals(
            "https://notgithub.com/owner/repo/blob/main/img.png",
            resolveReadmeUrl("https://notgithub.com/owner/repo/blob/main/img.png", base, dark = false),
        )
    }

    @Test
    fun blockquotePreservesNestedBlockElements() {
        val quote =
            blocks(
                "<blockquote><p>Intro</p><ul><li>First</li><li>Second</li></ul><pre><code>val x = 1</code></pre></blockquote>",
            ).single() as ReadmeBlock.Quote
        assertEquals(4, quote.blocks.size)
        assertEquals("Intro", (quote.blocks[0] as ReadmeBlock.Text).annotated.text)
        assertEquals("First", (quote.blocks[1] as ReadmeBlock.Bullet).annotated.text)
        assertEquals("Second", (quote.blocks[2] as ReadmeBlock.Bullet).annotated.text)
        assertEquals("val x = 1", (quote.blocks[3] as ReadmeBlock.Code).text)
    }

    @Test
    fun tableImageCaptionStripsObjectReplacementChar() {
        assertEquals("", ReadmeTableCell(AnnotatedString("\uFFFC"), "https://example.com/1.png").captionText)
        assertEquals("支付宝", ReadmeTableCell(AnnotatedString("支付宝\uFFFC"), "https://example.com/1.png").captionText)
    }

    @Test
    fun readmeDocumentCachesOffThreadPreservesThemeAnchorAndDropsStaleOrCancelledParses() =
        runBlocking {
            fun key(html: String = "body") = ReadmeDocumentKey(html, "https://example.com/", false, Color.Red, Color.Gray)

            val caller = Thread.currentThread()
            var parserThread: Thread? = null
            var parses = 0
            val sampleBlocks = List(10) { ReadmeBlock.Text(AnnotatedString("b$it")) }
            val doc =
                ReadmeDocument {
                    parses++
                    parserThread = Thread.currentThread()
                    sampleBlocks
                }
            assertSame(sampleBlocks, doc.load(key()))
            assertNotSame(caller, parserThread)
            assertSame(sampleBlocks, doc.cached(key()))
            assertSame(sampleBlocks, doc.load(key()))
            assertEquals(1, parses)

            val recoloured = key().copy(dark = true, linkColor = Color.Blue)
            assertNull(doc.cached(recoloured))
            assertSame(sampleBlocks, doc.previousContent(recoloured))
            doc.load(recoloured)
            assertNull(doc.previousContent(key("new body")))
            assertNull(doc.previousContent(key().copy(baseUrl = "https://other.example/")))

            val entered = CompletableDeferred<Unit>()
            val cancelDoc =
                ReadmeDocument {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            val loading = async { cancelDoc.load(key()) }
            entered.await()
            loading.cancelAndJoin()
            assertNull(cancelDoc.cached(key()))

            val oldEntered = CompletableDeferred<Unit>()
            val finishOld = CompletableDeferred<Unit>()
            val raceDoc =
                ReadmeDocument { req ->
                    if (req.html == "old") {
                        oldEntered.complete(Unit)
                        finishOld.await()
                    }
                    listOf(ReadmeBlock.Text(AnnotatedString(req.html)))
                }
            val old = async { raceDoc.load(key("old")) }
            oldEntered.await()
            val fresh = raceDoc.load(key("fresh"))
            finishOld.complete(Unit)
            old.await()
            assertSame(fresh, raceDoc.cached(key("fresh")))
            assertNull(raceDoc.cached(key("old")))
        }

    @Test
    fun githubAlertsTaskListsPictureAlignmentAndClickableBadgesParseCleanly() {
        val alertHtml =
            """
            <div class="markdown-alert markdown-alert-warning">
              <p class="markdown-alert-title"><svg></svg>Warning</p>
              <p>Requires reboot.</p>
            </div>
            <blockquote><p>[!TIP] Enable scope first</p></blockquote>
            """.trimIndent()
        val alerts = blocks(alertHtml)
        val warn = alerts[0] as ReadmeBlock.Alert
        assertEquals(ReadmeAlertKind.WARNING, warn.kind)
        assertEquals("Warning", warn.title)
        assertEquals("Requires reboot.", (warn.blocks.single() as ReadmeBlock.Text).annotated.text)
        val tip = alerts[1] as ReadmeBlock.Alert
        assertEquals(ReadmeAlertKind.TIP, tip.kind)
        assertEquals("Enable scope first", (tip.blocks.single() as ReadmeBlock.Text).annotated.text)

        val tasks = blocks("<ul><li><input type=\"checkbox\" checked disabled> Done</li><li><input type=\"checkbox\" disabled> Todo</li></ul>")
        assertEquals(true, (tasks[0] as ReadmeBlock.Bullet).checked)
        assertEquals("Done", (tasks[0] as ReadmeBlock.Bullet).annotated.text)
        assertEquals(false, (tasks[1] as ReadmeBlock.Bullet).checked)
        assertEquals("Todo", (tasks[1] as ReadmeBlock.Bullet).annotated.text)

        val centeredBadges =
            blocks(
                """<div align="center"><h1>Title</h1><a href="https://t.me/demo"><img src="https://img.shields.io/badge/tg-join-blue"></a></div>""",
            )
        val heading = centeredBadges[0] as ReadmeBlock.Heading
        assertTrue(heading.centered)
        val badgeRow = centeredBadges[1] as ReadmeBlock.Badges
        assertTrue(badgeRow.centered)
        assertEquals("https://t.me/demo", badgeRow.badges.single().linkUrl)

        val picHtml = """<picture><source media="(prefers-color-scheme: dark)" srcset="dark.png"><source media="(prefers-color-scheme: light)" srcset="light.png"><img src="fallback.png"></picture>"""
        assertTrue((blocks(picHtml, dark = true).single() as ReadmeBlock.Image).url.endsWith("/dark.png"))
        assertTrue((blocks(picHtml, dark = false).single() as ReadmeBlock.Image).url.endsWith("/light.png"))

        assertTrue(isExternalImageLink("https://example.com/banner.png", "https://t.me/group"))
        assertFalse(isExternalImageLink("https://example.com/a.png", "https://example.com/a.png"))
        assertFalse(isExternalImageLink("https://example.com/a.png", "https://github.com/user-attachments/assets/abc-123"))
    }

    @Test
    fun pureScreenshotTablesBecomeFramelessGallery() {
        val html =
            """
            <h2>Features</h2>
            <table><tr><td><img src="images/1.png">Home</td><td><img src="images/2.png">Settings</td></tr></table>
            """.trimIndent()
        val items = readmeLazyItems(blocks(html), "doc", emptySet())
        val gallery = items.filterIsInstance<ReadmeLazyItem.Gallery>().single()
        assertEquals(listOf("Home", "Settings"), gallery.images.map { it.caption })
    }

    @Test
    fun imagesBadgesPicturesAndTablesExtractAltAndTitleAttributes() {
        val html =
            """
            <img src="images/hero.png" alt="Hero &amp; banner">
            <picture><source media="(prefers-color-scheme: dark)" srcset="dark.png"><img src="light.png" title="Theme preview"></picture>
            <p><img src="https://img.shields.io/badge/build-passing-green" alt="Build status"></p>
            <table><tr><td><img src="images/s1.png" alt="First screen"></td><td><img src="images/s2.png" title="Second screen"></td></tr></table>
            """.trimIndent()
        val parsed = blocks(html, dark = true)
        val hero = parsed[0] as ReadmeBlock.Image
        assertEquals("Hero & banner", hero.alt)
        val pic = parsed[1] as ReadmeBlock.Image
        assertEquals("Theme preview", pic.alt)
        val badges = parsed[2] as ReadmeBlock.Badges
        assertEquals("Build status", badges.badges.single().alt)
        val table = parsed[3] as ReadmeBlock.Table
        assertEquals(
            listOf("First screen", "Second screen"),
            table.rows
                .single()
                .cells
                .map { it.alt },
        )
        val gallery = table.toGalleryImages()!!
        assertEquals(listOf("First screen", "Second screen"), gallery.map { it.alt })
    }
}
