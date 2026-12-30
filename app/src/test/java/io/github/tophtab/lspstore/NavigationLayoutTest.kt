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
    fun navPlacementBoundaries() {
        data class Case(
            val w: Int,
            val h: Int,
            val tabletop: Boolean,
            val expected: NavPlacement,
        )
        listOf(
            Case(599, 800, false, NavPlacement.CompactBar),
            Case(599, 800, true, NavPlacement.CompactBar),
            Case(600, 480, false, NavPlacement.Rail),
            Case(839, 600, false, NavPlacement.Rail),
            Case(840, 600, false, NavPlacement.Rail),
            Case(1280, 800, false, NavPlacement.Rail),
            Case(800, 1280, false, NavPlacement.MediumBar),
            Case(1280, 1600, false, NavPlacement.MediumBar),
            Case(900, 900, false, NavPlacement.MediumBar),
            Case(800, 479, false, NavPlacement.MediumBar),
            Case(800, 480, false, NavPlacement.Rail),
            Case(1280, 800, true, NavPlacement.MediumBar),
            Case(700, 850, false, NavPlacement.MediumBar),
            Case(700, 700, false, NavPlacement.MediumBar),
            Case(1100, 920, false, NavPlacement.Rail),
        ).forEach { (w, h, tabletop, expected) ->
            assertEquals("${w}x$h/tabletop=$tabletop", expected, navPlacement(w, h, tabletop))
        }
    }

    @Test
    fun selectedRouteAndTabSwitchPopTargetAndExploreTabOrder() {
        assertEquals("home", selectedTopLevelRoute("home", "installed", roots))
        assertEquals("installed", selectedTopLevelRoute("module/app.lsposed.demo", "installed", roots))
        assertEquals("home", selectedTopLevelRoute("author/someone", "home", roots))
        assertEquals("settings", selectedTopLevelRoute("library/favourites", "settings", roots))
        assertNull(selectedTopLevelRoute("module/app.lsposed.demo", null, roots))

        assertEquals("home", tabSwitchPopTarget("module/app.lsposed.demo", "home", roots))
        assertEquals("installed", tabSwitchPopTarget("author/someone", "installed", roots))
        assertEquals("settings", tabSwitchPopTarget("library/favourites", "settings", roots))
        assertNull(tabSwitchPopTarget("home", "home", roots))
        assertNull(tabSwitchPopTarget("installed", "home", roots))
        assertNull(tabSwitchPopTarget(null, "home", roots))

        assertEquals(listOf(Routes.INSTALLED, Routes.HOME, Routes.SETTINGS), topLevelRoutes(ExploreMode.OFF))
        assertEquals(listOf(Routes.INSTALLED, Routes.EXPLORE, Routes.SETTINGS), topLevelRoutes(ExploreMode.REPLACE_REPO))
        assertEquals(listOf(Routes.INSTALLED, Routes.HOME, Routes.EXPLORE, Routes.SETTINGS), topLevelRoutes(ExploreMode.ADD_TAB))

        val replacedRoots = topLevelRoutes(ExploreMode.REPLACE_REPO).toSet()
        assertNull(selectedTopLevelRoute("module/app.lsposed.demo", Routes.HOME, replacedRoots))
        assertNull(tabSwitchPopTarget("module/app.lsposed.demo", Routes.HOME, replacedRoots))
    }
}
