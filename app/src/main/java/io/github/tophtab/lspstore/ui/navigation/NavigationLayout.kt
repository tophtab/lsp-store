package io.github.tophtab.lspstore.ui.navigation

import io.github.tophtab.lspstore.domain.model.ExploreMode

/** Which navigation container the app should use for the current window. */
enum class NavPlacement {
    /** Compact width: bottom navigation bar. */
    CompactBar,

    /** Wide but short window, portrait window, or tabletop posture: bottom bar. */
    MediumBar,

    /** Wide, landscape window: Material 3 navigation rail on the start edge. */
    Rail,
}

/**
 * Mirrors the window-size rules of Material 3's adaptive navigation guidance:
 * compact width always gets a bottom bar; a compact height or tabletop posture
 * keeps a bottom bar even when the window is wide; a tablet held in portrait
 * keeps the phone layout too. Only a wide, landscape window gets the rail.
 */
fun navPlacement(
    widthDp: Int,
    heightDp: Int,
    tabletop: Boolean,
): NavPlacement =
    when {
        widthDp < 600 -> NavPlacement.CompactBar
        heightDp < 480 || tabletop -> NavPlacement.MediumBar
        widthDp <= heightDp -> NavPlacement.MediumBar
        else -> NavPlacement.Rail
    }

/** Ordered top-level routes shown in the bottom bar and navigation rail. */
fun topLevelRoutes(exploreMode: ExploreMode): List<TopLevelRoute> =
    when (exploreMode) {
        ExploreMode.OFF -> listOf(Route.Installed, Route.Home, Route.Settings)
        ExploreMode.REPLACE_REPO -> listOf(Route.Installed, Route.Explore, Route.Settings)
        ExploreMode.ADD_TAB -> listOf(Route.Installed, Route.Home, Route.Explore, Route.Settings)
    }

/**
 * The root tab that should stay highlighted while a non-root page (a module
 * detail, author page, library list, ...) is on top of the back stack.
 */
fun selectedTopLevelRoute(
    currentTopLevelRoute: TopLevelRoute?,
    lastRootRoute: TopLevelRoute?,
    roots: Set<TopLevelRoute>,
): TopLevelRoute? = currentTopLevelRoute?.takeIf { it in roots } ?: lastRootRoute?.takeIf { it in roots }

/**
 * The root route a tab switch has to return to first, or null when the current
 * destination is already a root.
 *
 * Tab navigation saves the back stack with `popUpTo(saveState = true)`, which
 * snapshots every page above the graph's start destination, and
 * `restoreState = true` replays that whole snapshot. Left alone, a detail,
 * author or library page open at switch time is saved with its section and
 * re-opens the next time that tab is selected. Popping to the section root
 * without saving first keeps the saved state to the tab's list.
 */
fun tabSwitchPopTarget(
    currentTopLevelRoute: TopLevelRoute?,
    hasCurrentDestination: Boolean,
    lastRootRoute: TopLevelRoute?,
    roots: Set<TopLevelRoute>,
): TopLevelRoute? {
    if (!hasCurrentDestination || currentTopLevelRoute in roots) return null
    return lastRootRoute?.takeIf { it in roots }
}
