package io.github.tophtab.lspstore

import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.ui.navigation.NavPlacement
import io.github.tophtab.lspstore.ui.navigation.Routes
import io.github.tophtab.lspstore.ui.navigation.navPlacement
import io.github.tophtab.lspstore.ui.navigation.selectedTopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.tabSwitchPopTarget
import io.github.tophtab.lspstore.ui.navigation.topLevelRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationLayoutTest {

    private val roots = setOf("installed", "home", "settings")

    @Test
    fun compactWidthAlwaysGetsTheCompactBar() {
        assertEquals(NavPlacement.CompactBar, navPlacement(widthDp = 599, heightDp = 800, tabletop = false))
        // Compact width wins over a tabletop posture too.
        assertEquals(NavPlacement.CompactBar, navPlacement(widthDp = 599, heightDp = 800, tabletop = true))
    }

    @Test
    fun wideLandscapeWindowGetsTheRail() {
        assertEquals(NavPlacement.Rail, navPlacement(widthDp = 600, heightDp = 480, tabletop = false))
        assertEquals(NavPlacement.Rail, navPlacement(widthDp = 839, heightDp = 600, tabletop = false))
        assertEquals(NavPlacement.Rail, navPlacement(widthDp = 840, heightDp = 600, tabletop = false))
        assertEquals(NavPlacement.Rail, navPlacement(widthDp = 1280, heightDp = 800, tabletop = false))
    }

    @Test
    fun portraitTabletKeepsThePhoneLayout() {
        assertEquals(NavPlacement.MediumBar, navPlacement(widthDp = 800, heightDp = 1280, tabletop = false))
        assertEquals(NavPlacement.MediumBar, navPlacement(widthDp = 1280, heightDp = 1600, tabletop = false))
        // Square windows are not worth a rail either.
        assertEquals(NavPlacement.MediumBar, navPlacement(widthDp = 900, heightDp = 900, tabletop = false))
    }

    @Test
    fun shortWindowKeepsABottomBar() {
        assertEquals(NavPlacement.MediumBar, navPlacement(widthDp = 800, heightDp = 479, tabletop = false))
        assertEquals(NavPlacement.Rail, navPlacement(widthDp = 800, heightDp = 480, tabletop = false))
    }

    @Test
    fun tabletopKeepsABottomBar() {
        assertEquals(NavPlacement.MediumBar, navPlacement(widthDp = 1280, heightDp = 800, tabletop = true))
    }

    @Test
    fun rootRouteSelectsItself() {
        assertEquals("home", selectedTopLevelRoute("home", "installed", roots))
    }

    @Test
    fun detailRouteKeepsTheLastRootSelected() {
        assertEquals("installed", selectedTopLevelRoute("module/app.lsposed.demo", "installed", roots))
        assertEquals("home", selectedTopLevelRoute("author/someone", "home", roots))
        assertEquals("settings", selectedTopLevelRoute("library/favourites", "settings", roots))
    }

    @Test
    fun noRootHistorySelectsNothing() {
        assertNull(selectedTopLevelRoute("module/app.lsposed.demo", null, roots))
    }

    @Test
    fun nonRootPageIsPoppedBackToItsSectionBeforeSwitchingTabs() {
        // A detail/author/library page on top: return to the section root so
        // the tab's saved state (restored on the next visit) contains only the
        // list, not the page that was open.
        assertEquals("home", tabSwitchPopTarget("module/app.lsposed.demo", "home", roots))
        assertEquals("installed", tabSwitchPopTarget("author/someone", "installed", roots))
        assertEquals("settings", tabSwitchPopTarget("library/favourites", "settings", roots))
    }

    @Test
    fun rootPageNeedsNoPopBeforeSwitchingTabs() {
        assertNull(tabSwitchPopTarget("home", "home", roots))
        assertNull(tabSwitchPopTarget("installed", "home", roots))
        assertNull(tabSwitchPopTarget(null, "home", roots))
    }

    @Test
    fun exploreModeControlsTopLevelTabOrder() {
        assertEquals(
            listOf(Routes.INSTALLED, Routes.HOME, Routes.SETTINGS),
            topLevelRoutes(ExploreMode.OFF),
        )
        assertEquals(
            listOf(Routes.INSTALLED, Routes.EXPLORE, Routes.SETTINGS),
            topLevelRoutes(ExploreMode.REPLACE_REPO),
        )
        assertEquals(
            listOf(Routes.INSTALLED, Routes.HOME, Routes.EXPLORE, Routes.SETTINGS),
            topLevelRoutes(ExploreMode.ADD_TAB),
        )
    }

    @Test
    fun removedRootRouteIsIgnoredWhenResolvingSelectionOrPopTarget() {
        val replacedRoots = topLevelRoutes(ExploreMode.REPLACE_REPO).toSet()
        assertNull(selectedTopLevelRoute("module/app.lsposed.demo", Routes.HOME, replacedRoots))
        assertNull(tabSwitchPopTarget("module/app.lsposed.demo", Routes.HOME, replacedRoots))
    }
}
