package io.github.tophtab.lspstore.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
sealed interface Route {
    @Serializable
    data object Installed : TopLevelRoute

    @Serializable
    data object Home : TopLevelRoute

    @Serializable
    data object Explore : TopLevelRoute

    @Serializable
    data object Settings : TopLevelRoute

    @Serializable
    data object Favourites : Route

    @Serializable
    data object History : Route

    @Serializable
    data object Skipped : Route

    @Serializable
    data object IgnoredModules : Route

    @Serializable
    data object About : Route

    @Serializable
    data object Licenses : Route

    @Serializable
    data object Mirrors : Route

    @Serializable
    data object DownloadMirrors : Route

    @Serializable
    data object WebDav : Route

    @Serializable
    data object AiSettings : Route

    @Serializable
    data class Detail(
        val packageName: String,
    ) : Route

    @Serializable
    data class Author(
        val author: String,
    ) : Route
}

@Serializable
sealed interface TopLevelRoute : Route
