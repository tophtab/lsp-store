package io.github.tophtab.lspstore.ui.screens.home

import io.github.tophtab.lspstore.domain.model.HiddenModules
import io.github.tophtab.lspstore.domain.model.Module
import io.github.tophtab.lspstore.domain.model.searchTerms
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import java.time.Instant

/** Sorted once per catalogue/visibility change; search filters once and re-sorts only hits. */
internal data class HomeShelves(
    val recentlyUpdated: List<Module> = emptyList(),
    val mostStarred: List<Module> = emptyList(),
) {
    fun search(query: String): HomeShelves {
        val terms = searchTerms(query)
        if (terms.isEmpty()) return HomeShelves()
        val recent = recentlyUpdated.filter { module -> module.matchesTerms(terms) }
        if (recent.isEmpty()) return HomeShelves()
        return HomeShelves(
            recentlyUpdated = recent,
            mostStarred =
                if (recent.size <= 1) {
                    recent
                } else {
                    recent.sortedWith(MOST_STARRED_COMPARATOR)
                },
        )
    }

    companion object {
        private val MOST_STARRED_COMPARATOR =
            compareByDescending<Module> { it.stars }
                .thenBy { it.title }
                .thenBy { it.packageName }

        fun build(
            index: List<Module>,
            hidden: HiddenModules,
        ): HomeShelves {
            val visible = hidden.filter(index)
            return HomeShelves(
                recentlyUpdated = visible.sortedByDescending { it.lastPublishedAt ?: Instant.EPOCH },
                mostStarred = visible.sortedWith(MOST_STARRED_COMPARATOR),
            )
        }
    }
}

internal data class CatalogSearchResult(
    val query: String,
    val shelves: HomeShelves = HomeShelves(),
)

/** Cancels superseded catalog searches before they can publish stale results. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun catalogSearchResults(
    shelves: Flow<HomeShelves>,
    query: Flow<String>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): Flow<CatalogSearchResult> =
    combine(shelves, query) { currentShelves, currentQuery ->
        currentShelves to currentQuery
    }.mapLatest { (currentShelves, currentQuery) ->
        if (currentQuery.isBlank()) {
            CatalogSearchResult(currentQuery)
        } else {
            val matched = withContext(dispatcher) { currentShelves.search(currentQuery) }
            CatalogSearchResult(currentQuery, matched)
        }
    }
