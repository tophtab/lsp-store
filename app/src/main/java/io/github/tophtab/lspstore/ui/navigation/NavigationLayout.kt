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
fun topLevelRoutes(exploreMode: ExploreMode): List<String> =
    when (exploreMode) {
        ExploreMode.OFF -> listOf(Routes.INSTALLED, Routes.HOME, Routes.SETTINGS)
        ExploreMode.REPLACE_REPO -> listOf(Routes.INSTALLED, Routes.EXPLORE, Routes.SETTINGS)
        ExploreMode.ADD_TAB -> listOf(Routes.INSTALLED, Routes.HOME, Routes.EXPLORE, Routes.SETTINGS)
    }

/**
 * The root tab that should stay highlighted while a non-root page (a module
 * detail, author page, library list, ...) is on top of the back stack.
 */
fun selectedTopLevelRoute(
    currentRoute: String?,
    lastRootRoute: String?,
    roots: Set<String>,
): String? = currentRoute?.takeIf { it in roots } ?: lastRootRoute?.takeIf { it in roots }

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
    currentRoute: String?,
    lastRootRoute: String?,
    roots: Set<String>,
): String? {
    if (currentRoute == null || currentRoute in roots) return null
    return lastRootRoute?.takeIf { it in roots }
}
