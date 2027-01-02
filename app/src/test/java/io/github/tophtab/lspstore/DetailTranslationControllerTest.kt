package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ModuleDetail
import io.github.tophtab.lspstore.domain.model.TranslationProvider
import io.github.tophtab.lspstore.domain.model.TranslationSettings
import io.github.tophtab.lspstore.ui.screens.detail.DetailTranslationController
import io.github.tophtab.lspstore.ui.screens.detail.ModuleDetailUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class DetailTranslationControllerTest {
    @Test
    fun manualRequestsRunConcurrentlyAndDeduplicateEachBlock() =
        runTest {
            val fixture = Fixture(this, uiDetail(uiModule(summary = "summary"), readme = "<p>README</p>"))
            val summary = CompletableDeferred<Result<String>>()
            val notes = CompletableDeferred<Result<String>>()
            val readme = CompletableDeferred<Result<String>>()
            fixture.translate = { if (it == "summary") summary.await() else notes.await() }
            fixture.translateHtml = { readme.await() }
            fixture.controller.toggleTranslation()
            fixture.controller.translateNotes("tag", "notes", manual = true)
            fixture.controller.translateNotes("tag", "notes", manual = true)
            runCurrent()
            assertEquals(3, fixture.state.value.translationsInFlight)
            assertEquals(listOf("summary", "notes"), fixture.textCalls)
            assertEquals(listOf("<p>README</p>"), fixture.htmlCalls)
            summary.complete(Result.success("translated summary"))
            readme.complete(Result.success("<p>translated README</p>"))
            runCurrent()
            assertEquals(1, fixture.state.value.translationsInFlight)
            notes.complete(Result.success("translated notes"))
            runCurrent()
            assertFalse(fixture.state.value.isTranslating)
            assertTrue(fixture.state.value.showTranslation)
            assertEquals("translated notes", fixture.state.value.translatedNotes["tag"])
        }

    @Test
    fun cancelledSuccessAndFailureCannotOverwriteOrStopAReplacement() =
        runTest {
            for (oldFails in listOf(false, true)) {
                val fixture = Fixture(this)
                val replacement = CompletableDeferred<Result<String>>()
                var calls = 0
                fixture.translate = {
                    if (++calls == 1) {
                        withContext(NonCancellable) { delay(100) }
                        if (oldFails) Result.failure(IOException("old failure")) else Result.success("old result")
                    } else {
                        replacement.await()
                    }
                }
                fixture.controller.toggleTranslation()
                runCurrent()
                fixture.controller.cancel()
                fixture.state.update { it.copy(detail = uiDetail(uiModule(summary = "new summary"))) }
                fixture.controller.onDetailLoaded()
                runCurrent()
                advanceTimeBy(100)
                runCurrent()
                assertEquals(1, fixture.state.value.translationsInFlight)
                assertNull(fixture.state.value.translatedSummary)
                assertNull(fixture.state.value.message)
                replacement.complete(Result.success("new result"))
                runCurrent()
                assertEquals("new result", fixture.state.value.translatedSummary)
                assertFalse(fixture.state.value.isTranslating)
            }
        }

    @Test
    fun showingOriginalRetainsTranslationsAndSuppressesAutomaticReloads() =
        runTest {
            val fixture = Fixture(this, preference = TranslationSettings(autoTranslate = true))
            fixture.controller.toggleTranslation()
            runCurrent()
            fixture.controller.toggleTranslation()
            assertFalse(fixture.state.value.showTranslation)
            assertEquals("translated:summary", fixture.state.value.translatedSummary)
            fixture.controller.cancel()
            fixture.state.update { it.copy(translatedSummary = null, detail = uiDetail(uiModule(summary = "new"))) }
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertFalse(fixture.state.value.showTranslation)
            assertEquals(1, fixture.textCalls.size)
            fixture.controller.toggleTranslation()
            runCurrent()
            assertTrue(fixture.state.value.showTranslation)
            assertEquals(2, fixture.state.value.translateRequest)
            assertEquals("translated:new", fixture.state.value.translatedSummary)
        }

    @Test
    fun automaticTranslationRequiresConfiguredOptIn() =
        runTest {
            for (preference in listOf(
                TranslationSettings(),
                TranslationSettings(provider = TranslationProvider.DEEPL, autoTranslate = true),
                TranslationSettings(autoTranslate = true),
            )) {
                val fixture = Fixture(this, preference = preference)
                fixture.controller.onDetailLoaded()
                runCurrent()
                val enabled = preference.autoTranslate && preference.isConfigured
                assertEquals(enabled, fixture.state.value.showTranslation)
                assertEquals(if (enabled) 1 else 0, fixture.textCalls.size)
            }
        }

    @Test
    fun automaticSkipsMatchingContentWhileManualForcesIt() =
        runTest {
            val english = "This is the module you can install and use with the application."
            val fixture =
                Fixture(
                    this,
                    uiDetail(
                        uiModule(summary = english),
                        readme = "<p>$english</p>",
                        releases = listOf(uiRelease().copy(descriptionHtml = english)),
                    ),
                    TranslationSettings(autoTranslate = true),
                )
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertTrue(fixture.textCalls.isEmpty())
            assertTrue(fixture.htmlCalls.isEmpty())
            assertFalse(fixture.state.value.showTranslation)
            fixture.controller.toggleTranslation()
            fixture.controller.translateNotes("tag", english, manual = true)
            runCurrent()
            assertEquals(2, fixture.textCalls.size)
            assertEquals(1, fixture.htmlCalls.size)
        }

    @Test
    fun automaticTranslationOnlyRequestsForeignBlocksAndNotesStayOnDemand() =
        runTest {
            val english = "This is the module you can install and use with the application."
            val fixture =
                Fixture(
                    this,
                    uiDetail(
                        uiModule(summary = english),
                        readme = "<p>这是模块的说明文档</p>",
                        releases = listOf(uiRelease().copy(descriptionHtml = english)),
                    ),
                    TranslationSettings(autoTranslate = true),
                )
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertTrue(fixture.state.value.showTranslation)
            assertTrue(fixture.textCalls.isEmpty())
            assertEquals(1, fixture.htmlCalls.size)
            fixture.controller.translateNotes("english", english)
            fixture.controller.translateNotes("chinese", "这是本次更新的内容")
            runCurrent()
            assertEquals(listOf("这是本次更新的内容"), fixture.textCalls)
        }

    @Test
    fun allConcurrentFailuresReturnToOriginalWithOneMessage() =
        runTest {
            val fixture = Fixture(this, uiDetail(uiModule(summary = "summary"), readme = "README"))
            fixture.translate = {
                delay(if (it == "summary") 20 else 10)
                Result.failure(IOException("failed"))
            }
            fixture.translateHtml = {
                delay(30)
                Result.failure(IOException("failed"))
            }
            fixture.controller.toggleTranslation()
            fixture.controller.translateNotes("tag", "notes", manual = true)
            runCurrent()
            advanceTimeBy(21)
            runCurrent()
            assertTrue(fixture.state.value.showTranslation)
            assertEquals(1, fixture.state.value.translationsInFlight)
            advanceUntilIdle()
            assertFalse(fixture.state.value.showTranslation)
            assertFalse(fixture.state.value.isTranslating)
            assertEquals("translation failed", fixture.state.value.message)
            assertEquals(1, fixture.failureMessages)
        }

    @Test
    fun partialFailureKeepsTheSuccessfulTranslationVisible() =
        runTest {
            val fixture = Fixture(this, uiDetail(uiModule(summary = "summary"), readme = "README"))
            fixture.translate = {
                delay(20)
                Result.failure(IOException("failed"))
            }
            fixture.translateHtml = {
                delay(10)
                Result.success("translated README")
            }
            fixture.controller.toggleTranslation()
            advanceUntilIdle()
            assertTrue(fixture.state.value.showTranslation)
            assertEquals("translated README", fixture.state.value.translatedReadmeHtml)
            assertNull(fixture.state.value.translatedSummary)
            assertFalse(fixture.state.value.isTranslating)
        }

    @Test
    fun aPendingAutomaticSettingReadCannotUndoTheUsersOriginalChoice() =
        runTest {
            val preference = MutableSharedFlow<TranslationSettings>()
            val fixture = Fixture(this, settings = preference)
            fixture.controller.onDetailLoaded()
            runCurrent()
            fixture.controller.toggleTranslation()
            runCurrent()
            fixture.controller.toggleTranslation()
            preference.emit(TranslationSettings(autoTranslate = true))
            runCurrent()
            assertFalse(fixture.state.value.showTranslation)
            assertEquals(1, fixture.textCalls.size)
        }

    @Test
    fun manualModeTranslatesNewReleaseNotesAcrossReloadWhileAutoRespectsLanguage() =
        runTest {
            val english = "This is the module you can install and use with the application."
            val fixture = Fixture(this, uiDetail(uiModule(summary = english)))
            fixture.controller.toggleTranslation()
            runCurrent()
            fixture.controller.cancel()
            fixture.state.update { it.copy(translatedSummary = null) }
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertEquals(2, fixture.textCalls.size)
            fixture.controller.translateNotes("v1.0", english)
            runCurrent()
            assertEquals("translated:$english", fixture.state.value.translatedNotes["v1.0"])

            // Turning manual translation off clears manual mode; auto mode retains language heuristic.
            fixture.controller.toggleTranslation()
            assertFalse(fixture.state.value.showTranslation)
            fixture.state.update { it.copy(showTranslation = true) }
            fixture.controller.translateNotes("v0.9", english)
            runCurrent()
            assertNull(fixture.state.value.translatedNotes["v0.9"])
        }

    @Test
    fun releaseNotesWithHtmlUseTranslateHtmlWhilePlainTextUsesTranslate() =
        runTest {
            val htmlNotes = "<ul><li>Fix <code>bug</code> and <a href=\"https://example.com\">link</a></li></ul>"
            val plainNotes = "Plain release notes"
            val fixture = Fixture(this, uiDetail(uiModule(summary = "summary")))
            fixture.controller.toggleTranslation()
            fixture.controller.translateNotes("v2.0", htmlNotes)
            fixture.controller.translateNotes("v1.0", plainNotes)
            runCurrent()
            assertEquals(listOf(htmlNotes), fixture.htmlCalls)
            assertEquals(listOf("summary", plainNotes), fixture.textCalls)
            assertEquals("translated:$htmlNotes", fixture.state.value.translatedNotes["v2.0"])
            assertEquals("translated:$plainNotes", fixture.state.value.translatedNotes["v1.0"])

            val autoFixture =
                Fixture(
                    this,
                    uiDetail(uiModule(summary = "这是简介")),
                    TranslationSettings(autoTranslate = true),
                )
            autoFixture.controller.onDetailLoaded()
            runCurrent()
            autoFixture.controller.translateNotes(
                "en-html",
                "<p>This is the module you can install and use with the application.</p>",
            )
            autoFixture.controller.translateNotes("zh-html", "<p>这是本次更新的内容</p>")
            runCurrent()
            assertNull(autoFixture.state.value.translatedNotes["en-html"])
            assertEquals("translated:<p>这是本次更新的内容</p>", autoFixture.state.value.translatedNotes["zh-html"])
            assertEquals(listOf("<p>这是本次更新的内容</p>"), autoFixture.htmlCalls)
        }

    @Test
    fun reloadingWhileManualTranslationIsActiveBumpsRequest() =
        runTest {
            val fixture = Fixture(this, uiDetail(uiModule(summary = "hello world")))
            fixture.controller.toggleTranslation()
            runCurrent()
            val before = fixture.state.value.translateRequest
            fixture.controller.cancel()
            fixture.state.update {
                it.copy(translatedSummary = null, detail = uiDetail(uiModule(summary = "updated summary")))
            }
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertTrue(fixture.state.value.showTranslation)
            assertEquals(before + 1, fixture.state.value.translateRequest)
            assertEquals("translated:updated summary", fixture.state.value.translatedSummary)
        }

    @Test
    fun failureSettlingAfterTranslationClosedIsSuppressed() =
        runTest {
            val fixture = Fixture(this, uiDetail(uiModule(summary = "summary")))
            val pending = CompletableDeferred<Result<String>>()
            fixture.translate = { pending.await() }
            fixture.controller.toggleTranslation()
            runCurrent()
            fixture.state.update { it.copy(showTranslation = false) }
            pending.complete(Result.failure(IOException("network down")))
            runCurrent()
            assertFalse(fixture.state.value.showTranslation)
            assertNull(fixture.state.value.message)
            assertEquals(0, fixture.failureMessages)
        }

    @Test
    fun automaticDetectionSkipsDispatchWhenDisabledOrUnconfigured() =
        runTest {
            for (preference in listOf(
                TranslationSettings(autoTranslate = false),
                TranslationSettings(provider = TranslationProvider.DEEPL, autoTranslate = true),
            )) {
                val detection = RecordingDispatcher(StandardTestDispatcher(testScheduler))
                val fixture =
                    Fixture(
                        this,
                        detail = uiDetail(uiModule(summary = "这是模块简介"), readme = "<p>这是说明文档</p>"),
                        preference = preference,
                        detectionDispatcher = detection,
                    )
                fixture.controller.onDetailLoaded()
                runCurrent()
                assertEquals(0, detection.dispatches)
                assertEquals(0, fixture.targetLanguageCalls)
                assertFalse(fixture.state.value.showTranslation)
            }
        }

    @Test
    fun automaticDetectionRunsOnDetectionDispatcherWhenEnabled() =
        runTest {
            val detection = RecordingDispatcher(StandardTestDispatcher(testScheduler))
            val fixture =
                Fixture(
                    this,
                    detail = uiDetail(uiModule(summary = "这是模块简介"), readme = "<p>这是说明文档</p>"),
                    preference = TranslationSettings(autoTranslate = true),
                    detectionDispatcher = detection,
                )
            fixture.controller.onDetailLoaded()
            runCurrent()
            assertEquals(1, detection.dispatches)
            assertTrue(fixture.state.value.showTranslation)
            assertEquals(listOf("这是模块简介"), fixture.textCalls)
            assertEquals(listOf("<p>这是说明文档</p>"), fixture.htmlCalls)
        }

    @Test
    fun cancelOrToggleDuringSuspendedDetectionDoesNotOverwriteShowTranslation() =
        runTest {
            val cancelDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler), hold = true)
            val cancelled =
                Fixture(
                    this,
                    detail = uiDetail(uiModule(summary = "这是模块简介")),
                    preference = TranslationSettings(autoTranslate = true),
                    detectionDispatcher = cancelDispatcher,
                )
            cancelled.controller.onDetailLoaded()
            runCurrent()
            assertEquals(1, cancelDispatcher.dispatches)
            assertFalse(cancelled.state.value.showTranslation)
            cancelled.controller.cancel()
            cancelDispatcher.releaseAll()
            runCurrent()
            assertFalse(cancelled.state.value.showTranslation)
            assertTrue(cancelled.textCalls.isEmpty())

            val toggleDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler), hold = true)
            val toggled =
                Fixture(
                    this,
                    detail = uiDetail(uiModule(summary = "这是模块简介")),
                    preference = TranslationSettings(autoTranslate = true),
                    detectionDispatcher = toggleDispatcher,
                )
            toggled.controller.onDetailLoaded()
            runCurrent()
            assertEquals(1, toggleDispatcher.dispatches)
            toggled.controller.toggleTranslation()
            runCurrent()
            toggled.controller.toggleTranslation()
            assertFalse(toggled.state.value.showTranslation)
            toggleDispatcher.releaseAll()
            runCurrent()
            assertFalse(toggled.state.value.showTranslation)
            assertEquals(1, toggled.textCalls.size)
        }

    private class RecordingDispatcher(
        private val delegate: CoroutineDispatcher,
        private val hold: Boolean = false,
    ) : CoroutineDispatcher() {
        var dispatches = 0
            private set
        private val queued = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatches++
            if (hold) {
                queued.addLast(context to block)
            } else {
                delegate.dispatch(context, block)
            }
        }

        fun releaseAll() {
            while (queued.isNotEmpty()) {
                val (context, block) = queued.removeFirst()
                delegate.dispatch(context, block)
            }
        }
    }

    private class Fixture(
        scope: TestScope,
        detail: ModuleDetail = uiDetail(uiModule(summary = "summary")),
        preference: TranslationSettings = TranslationSettings(),
        settings: Flow<TranslationSettings> = MutableStateFlow(preference),
        detectionDispatcher: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler),
    ) {
        val state = MutableStateFlow(ModuleDetailUiState(isLoading = false, detail = detail))
        val textCalls = mutableListOf<String>()
        val htmlCalls = mutableListOf<String>()
        var targetLanguageCalls = 0
        var failureMessages = 0
        var translate: suspend (String) -> Result<String> = { Result.success("translated:$it") }
        var translateHtml: suspend (String) -> Result<String> = { Result.success("translated:$it") }
        val controller =
            DetailTranslationController(
                scope = scope,
                readState = { state.value },
                updateState = { state.update(it) },
                translate = {
                    textCalls += it
                    translate(it)
                },
                translateHtml = {
                    htmlCalls += it
                    translateHtml(it)
                },
                settings = settings,
                targetLanguage = {
                    targetLanguageCalls++
                    "en"
                },
                failureMessage = {
                    failureMessages++
                    "translation failed"
                },
                detectionDispatcher = detectionDispatcher,
            )
    }
}
