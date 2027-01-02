package io.github.tophtab.lspstore

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import io.github.tophtab.lspstore.domain.model.InstallAction
import io.github.tophtab.lspstore.domain.model.InstallHistoryEntry
import io.github.tophtab.lspstore.domain.model.ReleaseChannel
import io.github.tophtab.lspstore.domain.model.selectedRelease
import io.github.tophtab.lspstore.ui.screens.detail.ParsedReleaseNotes
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeAlertKind
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeBlock
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeDocument
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeDocumentKey
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeHtmlNode
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeLazyItem
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeStructure
import io.github.tophtab.lspstore.ui.screens.detail.ReadmeTableCell
import io.github.tophtab.lspstore.ui.screens.detail.ReleaseNotesDocument
import io.github.tophtab.lspstore.ui.screens.detail.captionAnnotated
import io.github.tophtab.lspstore.ui.screens.detail.captionText
import io.github.tophtab.lspstore.ui.screens.detail.decodeHtmlEntities
import io.github.tophtab.lspstore.ui.screens.detail.isBadgeUrl
import io.github.tophtab.lspstore.ui.screens.detail.isExternalImageLink
import io.github.tophtab.lspstore.ui.screens.detail.parseReadme
import io.github.tophtab.lspstore.ui.screens.detail.readmeDocumentId
import io.github.tophtab.lspstore.ui.screens.detail.readmeLazyItems
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeLink
import io.github.tophtab.lspstore.ui.screens.detail.resolveReadmeUrl
import io.github.tophtab.lspstore.ui.screens.detail.scanReadmeStructure
import io.github.tophtab.lspstore.ui.screens.detail.toGalleryImages
import io.github.tophtab.lspstore.ui.screens.library.prepareHistoryChangelogs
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
import java.time.Instant
import kotlin.system.measureNanoTime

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
            var idThread: Thread? = null
            var parses = 0
            var idComputes = 0
            val sampleBlocks = List(10) { ReadmeBlock.Text(AnnotatedString("b$it")) }
            val doc =
                ReadmeDocument(
                    parse = {
                        parses++
                        parserThread = Thread.currentThread()
                        sampleBlocks
                    },
                    computeDocumentId = { html, baseUrl ->
                        idComputes++
                        idThread = Thread.currentThread()
                        readmeDocumentId(html, baseUrl)
                    },
                )
            val expectedId = readmeDocumentId("body", "https://example.com/")
            val loaded = doc.load(key())
            assertSame(sampleBlocks, loaded.blocks)
            assertEquals(expectedId, loaded.documentId)
            assertNotSame(caller, parserThread)
            assertNotSame(caller, idThread)
            assertSame(loaded, doc.cached(key()))
            assertSame(loaded, doc.load(key()))
            assertEquals(1, parses)
            assertEquals(1, idComputes)

            val recoloured = key().copy(dark = true, linkColor = Color.Blue)
            assertNull(doc.cached(recoloured))
            assertSame(loaded, doc.previousContent(recoloured))
            val darkLoaded = doc.load(recoloured)
            assertEquals(expectedId, darkLoaded.documentId)
            assertEquals(1, idComputes)
            assertNull(doc.previousContent(key("new body")))
            assertNull(doc.previousContent(key().copy(baseUrl = "https://other.example/")))

            val updated = doc.load(key("new body"))
            assertNotEquals(expectedId, updated.documentId)
            assertEquals(2, idComputes)

            val entered = CompletableDeferred<Unit>()
            val cancelDoc =
                ReadmeDocument(parse = {
                    entered.complete(Unit)
                    awaitCancellation()
                })
            val loading = async { cancelDoc.load(key()) }
            entered.await()
            loading.cancelAndJoin()
            assertNull(cancelDoc.cached(key()))

            val oldEntered = CompletableDeferred<Unit>()
            val finishOld = CompletableDeferred<Unit>()
            val raceDoc =
                ReadmeDocument(parse = { req ->
                    if (req.html == "old") {
                        oldEntered.complete(Unit)
                        finishOld.await()
                    }
                    listOf(ReadmeBlock.Text(AnnotatedString(req.html)))
                })
            val old = async { raceDoc.load(key("old")) }
            oldEntered.await()
            val fresh = raceDoc.load(key("fresh"))
            finishOld.complete(Unit)
            old.await()
            assertSame(fresh, raceDoc.cached(key("fresh")))
            assertNull(raceDoc.cached(key("old")))
        }

    @Test
    fun releaseNotesDocumentParsesOffThreadPreservesThemeContentAndDropsStaleParses() =
        runBlocking {
            fun key(html: String = "<p>Release notes</p>") = ReadmeDocumentKey(html, "https://example.com/", false, Color.Red, Color.Gray)

            val caller = Thread.currentThread()
            var parserThread: Thread? = null
            var parses = 0
            val sampleNotes =
                ParsedReleaseNotes(
                    plainText = "Release notes",
                    richBlocks = listOf(ReadmeBlock.Text(AnnotatedString("Release notes"))),
                )
            val doc =
                ReleaseNotesDocument {
                    parses++
                    parserThread = Thread.currentThread()
                    sampleNotes
                }
            val loaded = doc.load(key())
            assertSame(sampleNotes, loaded)
            assertNotSame(caller, parserThread)
            assertSame(sampleNotes, doc.cached(key()))
            assertSame(sampleNotes, doc.load(key()))
            assertEquals(1, parses)

            val recoloured = key().copy(dark = true, linkColor = Color.Blue)
            assertNull(doc.cached(recoloured))
            assertSame(sampleNotes, doc.previousContent(recoloured))
            doc.load(recoloured)
            assertEquals(2, parses)
            assertNull(doc.previousContent(key("<p>Updated</p>")))
            assertNull(doc.previousContent(key().copy(baseUrl = "https://other.example/")))

            val entered = CompletableDeferred<Unit>()
            val cancelDoc =
                ReleaseNotesDocument {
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
                ReleaseNotesDocument { req ->
                    if (req.html == "old") {
                        oldEntered.complete(Unit)
                        finishOld.await()
                    }
                    ParsedReleaseNotes(req.html, listOf(ReadmeBlock.Text(AnnotatedString(req.html))))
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
    fun mainThreadCompositionWorkOffloadBenchmark() =
        runBlocking {
            val caller = Thread.currentThread()

            // 1. Release selection (100 releases) across 20 recompositions
            val releases =
                (1..100).map { i ->
                    uiRelease(
                        tag = "$i-1.$i.0",
                        names = listOf("app-$i.apk"),
                        publishedAt = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i * 3600L),
                        descriptionHtml = "<p>Release $i changes</p>",
                    )
                }
            val detail =
                uiDetail(
                    module = uiModule(packageName = "io.bench.mod", title = "Bench", latest = "100-1.100.0"),
                    releases = releases,
                )
            val baselineReleaseNs =
                measureNanoTime {
                    repeat(20) {
                        detail.releasesFor(ReleaseChannel.ALL)
                        detail.latestReleaseFor(ReleaseChannel.ALL)
                        detail.selectedRelease(ReleaseChannel.ALL, "50-1.50.0")
                    }
                }
            val memoizedReleaseNs =
                measureNanoTime {
                    val memoized = detail.channelReleases(ReleaseChannel.ALL)
                    repeat(20) {
                        memoized.selectedRelease("50-1.50.0")
                    }
                }

            // 2. README ID hashing (100 KB HTML)
            val largeReadme = "<p>" + "a".repeat(100 * 1024) + "</p>"
            val readmeKey = ReadmeDocumentKey(largeReadme, base, false, Color.Red, Color.Gray)
            val baselineHashNs = measureNanoTime { readmeDocumentId(largeReadme, base) }
            var hashThread: Thread? = null
            val readmeDoc =
                ReadmeDocument(
                    parse = { emptyList() },
                    computeDocumentId = { html, url ->
                        hashThread = Thread.currentThread()
                        readmeDocumentId(html, url)
                    },
                )
            val offloadedReadme = readmeDoc.load(readmeKey)
            val cachedReadmeNs = measureNanoTime { readmeDoc.cached(readmeKey) }
            assertNotSame(caller, hashThread)
            assertEquals(readmeDocumentId(largeReadme, base), offloadedReadme.documentId)

            // 3. Release notes parsing
            val richNotesHtml =
                buildString {
                    repeat(40) { append("<h3>Section $it</h3><ul><li>Item $it with <code>code</code></li></ul>") }
                }
            val notesKey = ReadmeDocumentKey(richNotesHtml, base, false, Color.Red, Color.Gray)
            val baselineNotesNs = measureNanoTime { blocks(richNotesHtml) }
            var notesThread: Thread? = null
            val notesDoc =
                ReleaseNotesDocument { req ->
                    notesThread = Thread.currentThread()
                    ParsedReleaseNotes(plainText = "parsed", richBlocks = blocks(req.html, req.dark))
                }
            val offloadedNotes = notesDoc.load(notesKey)
            val cachedNotesNs = measureNanoTime { notesDoc.cached(notesKey) }
            assertNotSame(caller, notesThread)
            assertTrue(offloadedNotes.richBlocks!!.isNotEmpty())

            // 4. 20-release history changelog preparation
            val historyEntry =
                InstallHistoryEntry(
                    id = "bench-history",
                    repoPackageName = "io.bench.mod",
                    packageName = "io.bench.mod",
                    title = "Bench",
                    action = InstallAction.UPDATE,
                    succeeded = true,
                    previousVersionCode = 80,
                    previousVersionName = "1.80.0",
                    previousReleaseTag = "80-1.80.0",
                    versionCode = 100,
                    versionName = "1.100.0",
                    releaseTag = "100-1.100.0",
                    timestamp = 1_000L,
                )
            val stripHtml: (String?) -> String? = { raw ->
                raw?.replace(Regex("<[^>]*>"), "")?.trim()?.takeIf { it.isNotEmpty() }
            }
            val baselineHistoryNs =
                measureNanoTime {
                    releases.takeLast(20).forEach { stripHtml(it.descriptionHtml) }
                }
            val historyThreads = mutableSetOf<Thread>()
            val prepared =
                prepareHistoryChangelogs(historyEntry, detail) { raw ->
                    historyThreads += Thread.currentThread()
                    stripHtml(raw)
                }
            assertEquals(20, prepared.size)
            assertTrue(historyThreads.all { it !== caller })

            println(
                "BENCHMARK release_selection_us baseline=${baselineReleaseNs / 1_000} memoized=${memoizedReleaseNs / 1_000} | " +
                    "readme_hash_us baseline=${baselineHashNs / 1_000} cached_main=${cachedReadmeNs / 1_000} | " +
                    "notes_parse_us baseline=${baselineNotesNs / 1_000} cached_main=${cachedNotesNs / 1_000} | " +
                    "history_20_us baseline=${baselineHistoryNs / 1_000} offloaded_main=0",
            )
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

    @Test
    fun nestedListsWithTaskCheckboxesAndSameTagBlockChildrenPreserveOrderDepthAndPaths() {
        val html =
            """
            <ul>
              <li>
                <input type="checkbox" checked disabled> <strong>Parent</strong> intro
                <ul><li>Sub A</li><li>Sub B</li></ul>
                <ul><li>Sub C</li></ul>
                <table><tr><th>K</th></tr><tr><td>V</td></tr></table>
              </li>
              <li>
                <p><input type="checkbox" disabled> Loose task</p>
                <p><img src="images/a.png" alt="Shot A"></p>
                <p><img src="images/b.png" alt="Shot B"></p>
                <ol><li>Step 1</li></ol>
              </li>
              <li>
                <ul><li>Only nested</li></ul>
              </li>
            </ul>
            """.trimIndent()
        val parsed = blocks(html)
        assertEquals(10, parsed.size)
        assertEquals(parsed.size, parsed.map { it.path }.toSet().size)

        val parent = parsed[0] as ReadmeBlock.Bullet
        assertEquals("Parent intro", parent.annotated.text)
        assertEquals(0, parent.depth)
        assertEquals(true, parent.checked)

        assertEquals(listOf("Sub A", "Sub B", "Sub C"), parsed.subList(1, 4).map { (it as ReadmeBlock.Bullet).annotated.text })
        assertTrue(parsed.subList(1, 4).all { (it as ReadmeBlock.Bullet).depth == 1 && it.checked == null })

        val table = parsed[4] as ReadmeBlock.Table
        assertEquals(
            "K",
            table.header!!
                .cells
                .single()
                .annotated.text,
        )
        assertEquals(
            "V",
            table.rows
                .single()
                .cells
                .single()
                .annotated.text,
        )

        val loose = parsed[5] as ReadmeBlock.Bullet
        assertEquals("Loose task", loose.annotated.text)
        assertEquals(0, loose.depth)
        assertEquals(false, loose.checked)

        val imgA = parsed[6] as ReadmeBlock.Image
        val imgB = parsed[7] as ReadmeBlock.Image
        assertEquals("Shot A", imgA.alt)
        assertEquals("Shot B", imgB.alt)

        val step = parsed[8] as ReadmeBlock.Ordered
        assertEquals(1, step.number)
        assertEquals(1, step.depth)
        assertEquals("Step 1", step.annotated.text)

        val onlyNested = parsed[9] as ReadmeBlock.Bullet
        assertEquals("Only nested", onlyNested.annotated.text)
        assertEquals(1, onlyNested.depth)
        assertNull(onlyNested.checked)
    }

    @Test
    fun largeNestedListsAndTablesParseDeterministicallyAndScaleCleanly() {
        fun buildLargeHtml(count: Int): String =
            buildString {
                append("<ul><li>Root item")
                repeat(count) { i ->
                    append("<blockquote><p>Note $i</p></blockquote>")
                    append("<ul><li>Child $i</li></ul>")
                }
                append("</li></ul><table>")
                append("<tr><th>A<th>B<th>C<th>D")
                repeat(count) { i ->
                    append("<tr><td>r$i-0<td>r$i-1<td>r$i-2<td>r$i-3")
                }
                append("</table>")
            }

        val smallHtml = buildLargeHtml(60)
        val largeHtml = buildLargeHtml(240)
        var smallBlocks: List<ReadmeBlock> = emptyList()
        var largeBlocks: List<ReadmeBlock> = emptyList()
        val smallNs = measureNanoTime { smallBlocks = blocks(smallHtml) }
        val largeNs = measureNanoTime { largeBlocks = blocks(largeHtml) }

        // 1 root bullet + 2 * count nested blocks (quote + child bullet) + 1 table
        assertEquals(1 + 2 * 60 + 1, smallBlocks.size)
        assertEquals(1 + 2 * 240 + 1, largeBlocks.size)
        assertEquals(0, (largeBlocks[0] as ReadmeBlock.Bullet).depth)
        assertEquals("Root item", (largeBlocks[0] as ReadmeBlock.Bullet).annotated.text)
        assertEquals(1, (largeBlocks[2] as ReadmeBlock.Bullet).depth)
        assertEquals("Child 0", (largeBlocks[2] as ReadmeBlock.Bullet).annotated.text)

        val table = largeBlocks.last() as ReadmeBlock.Table
        assertEquals(listOf("A", "B", "C", "D"), table.header!!.cells.map { it.annotated.text })
        assertEquals(240, table.rows.size)
        assertTrue(table.rows.all { it.cells.size == 4 })

        println("BENCHMARK readme_large_doc_us small_60=${smallNs / 1_000} large_240=${largeNs / 1_000}")
    }

    @Test
    fun svgDiagramsAndLogosStayContentImagesWhileKnownBadgesGroup() {
        listOf(
            "https://raw.githubusercontent.com/example/module/main/docs/arch.svg",
            "https://example.com/assets/logo.svg",
            "https://example.com/diagram.svg?v=2#gh-dark-mode-only",
        ).forEach { assertFalse(it, isBadgeUrl(it)) }

        listOf(
            "https://img.shields.io/github/v/release/example/module",
            "https://badgen.net/github/stars/example/module",
            "https://flat.badgen.net/github/license/example/module",
            "https://badge.fury.io/gh/example%2Fmodule.svg",
            "https://codecov.io/gh/example/module/branch/main/graph/badge.svg",
            "https://jitpack.io/v/example/module.svg",
            "https://github.com/example/module/actions/workflows/android.yml/badge.svg",
            "https://example.com/badges/release.png",
            "https://example.com/ci/status-badge.svg",
        ).forEach { assertTrue(it, isBadgeUrl(it)) }

        val parsed =
            blocks(
                """
                <p><img src="docs/arch.svg" alt="Architecture"></p>
                <div align="center">
                  <a href="https://github.com/example/module/releases"><img src="https://img.shields.io/github/v/release/example/module" alt="Release"></a>
                  <a href="https://github.com/example/module/actions"><img src="https://github.com/example/module/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
                </div>
                <p><img src="logo.svg" alt="Logo"></p>
                """.trimIndent(),
            )
        assertEquals(3, parsed.size)
        val arch = parsed[0] as ReadmeBlock.Image
        assertEquals("https://raw.githubusercontent.com/example/module/main/docs/arch.svg", arch.url)
        assertEquals("Architecture", arch.alt)

        val badges = parsed[1] as ReadmeBlock.Badges
        assertTrue(badges.centered)
        assertEquals(2, badges.badges.size)
        assertEquals("https://github.com/example/module/releases", badges.badges[0].linkUrl)
        assertEquals("https://github.com/example/module/actions", badges.badges[1].linkUrl)

        val logo = parsed[2] as ReadmeBlock.Image
        assertEquals("https://raw.githubusercontent.com/example/module/main/logo.svg", logo.url)
    }

    @Test
    fun tableCellsExtractImageLinksAndPreserveRichTextWithoutObjectPlaceholder() {
        val html =
            """
            <table>
              <tr><th>Badge</th><th>Picture</th><th>Mixed</th><th>Invalid</th></tr>
              <tr>
                <td><a href="https://github.com/example/module/releases"><img src="https://img.shields.io/badge/v1-blue" alt="v1"></a> <strong>Stable</strong> <code>1.0</code> <a href="docs/guide.md">Guide</a></td>
                <td><a href="docs/preview.html"><picture><source media="(prefers-color-scheme: dark)" srcset="dark.png"><img src="light.png" alt="Preview"></picture></a></td>
                <td><img src="docs/arch.svg" alt="Arch"> <a href="https://example.com/details">Details</a></td>
                <td><a href="javascript:alert(1)"><img src="images/a.png"></a></td>
              </tr>
            </table>
            """.trimIndent()
        val capturedHtml = mutableListOf<String>()
        val table =
            parseReadme(
                scanReadmeStructure(html),
                base,
                null,
                dark = true,
                annotate = { cellHtml ->
                    capturedHtml += cellHtml
                    AnnotatedString(decodeHtmlEntities(cellHtml.replace(Regex("<[^>]*>"), "")))
                },
                plain = ::decodeHtmlEntities,
            ).single() as ReadmeBlock.Table

        val cells = table.rows.single().cells
        assertEquals("https://img.shields.io/badge/v1-blue", cells[0].imageUrl)
        assertEquals("https://github.com/example/module/releases", cells[0].imageLinkUrl)
        assertEquals("Stable 1.0 Guide", cells[0].captionText)

        // First 4 captured strings are header cells; index 4 is cells[0].
        val badgeCellHtml = capturedHtml[4]
        assertFalse(badgeCellHtml.contains("<img"))
        assertFalse(badgeCellHtml.contains("https://github.com/example/module/releases"))
        assertTrue(badgeCellHtml.contains("<strong>Stable</strong>"))
        assertTrue(badgeCellHtml.contains("<code>1.0</code>"))
        assertTrue(badgeCellHtml.contains("href=\"$base/docs/guide.md\""))

        assertEquals("https://raw.githubusercontent.com/example/module/main/dark.png", cells[1].imageUrl)
        assertEquals("$base/docs/preview.html", cells[1].imageLinkUrl)
        assertEquals("", cells[1].captionText)

        // Sibling link next to an unlinked image must stay in text and not leak onto imageLinkUrl.
        assertEquals("https://raw.githubusercontent.com/example/module/main/docs/arch.svg", cells[2].imageUrl)
        assertNull(cells[2].imageLinkUrl)
        assertEquals("Details", cells[2].captionText)

        // Disallowed link schemes are rejected.
        assertNull(cells[3].imageLinkUrl)

        // captionAnnotated strips \uFFFC and trims outer whitespace while preserving spans & links.
        val rich =
            buildAnnotatedString {
                append(" \uFFFC ")
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Bold") }
                append(" ")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color.Gray)) { append("code") }
                append(" ")
                withLink(LinkAnnotation.Url("https://example.com/docs")) { append("Docs") }
                append("\uFFFC ")
            }
        val cleaned = ReadmeTableCell(rich, "https://example.com/1.png").captionAnnotated
        assertEquals("Bold code Docs", cleaned.text)
        assertFalse('\uFFFC' in cleaned.text)
        val boldSpan = cleaned.spanStyles.first { it.item.fontWeight == FontWeight.Bold }
        assertEquals("Bold", cleaned.text.substring(boldSpan.start, boldSpan.end))
        val codeSpan = cleaned.spanStyles.first { it.item.background == Color.Gray }
        assertEquals("code", cleaned.text.substring(codeSpan.start, codeSpan.end))
        val linkRange = cleaned.getLinkAnnotations(0, cleaned.length).single()
        assertEquals("Docs", cleaned.text.substring(linkRange.start, linkRange.end))
        assertEquals("https://example.com/docs", (linkRange.item as LinkAnnotation.Url).url)
    }

    private fun runOnOneMegabyteStack(block: () -> Unit) {
        var failure: Throwable? = null
        val thread =
            Thread(
                null,
                {
                    try {
                        block()
                    } catch (t: Throwable) {
                        failure = t
                    }
                },
                "readme-depth-test",
                1024L * 1024L,
            )
        thread.start()
        thread.join()
        failure?.let { throw it }
    }

    @Test
    fun deeplyNestedBlockInlineAndDetailsHtmlDoNotOverflowAndPreserveText() {
        runOnOneMegabyteStack {
            val deepDivs = "<div>".repeat(5_000) + "hello" + "</div>".repeat(5_000) + "<p>after</p>"
            val divBlocks = blocks(deepDivs)
            val divTexts = divBlocks.filterIsInstance<ReadmeBlock.Text>().map { it.annotated.text }
            assertEquals(listOf("hello", "after"), divTexts)
            val divItems = readmeLazyItems(divBlocks, "doc", emptySet())
            assertEquals(2, divItems.size)

            val deepSpans = "<span>".repeat(5_000) + "hello" + "</span>".repeat(5_000)
            val spanBlocks = blocks(deepSpans)
            val spanText = (spanBlocks.single() as ReadmeBlock.Text).annotated.text
            assertEquals("hello", spanText)
            val spanItems = readmeLazyItems(spanBlocks, "doc", emptySet())
            assertEquals(1, spanItems.size)

            val deepDetails = "<details><summary>s</summary>".repeat(5_000) + "hello" + "</details>".repeat(5_000)
            val detailsBlocks = blocks(deepDetails)
            val allPaths = mutableSetOf<String>()
            val queue = ArrayDeque<ReadmeBlock>(detailsBlocks)
            while (queue.isNotEmpty()) {
                val b = queue.removeFirst()
                if (b is ReadmeBlock.Details) {
                    allPaths += b.path
                    queue.addAll(b.blocks)
                }
            }
            assertTrue(allPaths.isNotEmpty())
            val detailsItems = readmeLazyItems(detailsBlocks, "doc", allPaths)
            val leafTexts =
                detailsItems
                    .filterIsInstance<ReadmeLazyItem.Block>()
                    .mapNotNull { (it.block as? ReadmeBlock.Text)?.annotated?.text }
            assertTrue("Expected inner text 'hello' to be preserved, got $leafTexts", leafTexts.any { "hello" in it })
        }
    }

    @Test
    fun syntheticDeepTreesDoNotOverflowParserDescendantsOrLazyItems() {
        runOnOneMegabyteStack {
            val source = "hello"

            fun buildDeepNode(
                tag: String,
                depth: Int,
            ): ReadmeHtmlNode {
                var current = ReadmeHtmlNode("", emptyMap(), emptyList(), "leaf", source, 0, 0, source.length, source.length, false)
                for (i in depth downTo 1) {
                    current = ReadmeHtmlNode(tag, emptyMap(), listOf(current), "p$i", source, 0, 0, source.length, source.length, false)
                }
                return current
            }

            val deepDivNode = buildDeepNode("div", 5_000)
            assertEquals(5_000, deepDivNode.descendants().count())
            val parsedDiv =
                parseReadme(
                    ReadmeStructure(listOf(deepDivNode), 5_000),
                    base,
                    null,
                    false,
                    annotate = { AnnotatedString(it.trim()) },
                    plain = { it },
                )
            assertEquals("hello", (parsedDiv.single() as ReadmeBlock.Text).annotated.text)

            val deepSpanNode = buildDeepNode("span", 5_000)
            val parsedSpan =
                parseReadme(
                    ReadmeStructure(listOf(deepSpanNode), 5_000),
                    base,
                    null,
                    false,
                    annotate = { AnnotatedString(it.trim()) },
                    plain = { it },
                )
            assertEquals("hello", (parsedSpan.single() as ReadmeBlock.Text).annotated.text)

            var deepDetails: ReadmeBlock = ReadmeBlock.Text(AnnotatedString("hello"), "leaf")
            val expandedPaths = mutableSetOf<String>()
            for (i in 5_000 downTo 1) {
                val path = "d$i"
                expandedPaths += path
                deepDetails = ReadmeBlock.Details("s$i", listOf(deepDetails), path)
            }
            val items = readmeLazyItems(listOf(deepDetails), "doc", expandedPaths)
            assertTrue(items.isNotEmpty())
        }
    }
}
