package io.github.tophtab.lspstore

import androidx.compose.runtime.saveable.SaverScope
import io.github.tophtab.lspstore.domain.model.ExploreMode
import io.github.tophtab.lspstore.ui.navigation.NavPlacement
import io.github.tophtab.lspstore.ui.navigation.Route
import io.github.tophtab.lspstore.ui.navigation.TopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.navPlacement
import io.github.tophtab.lspstore.ui.navigation.selectedTopLevelRoute
import io.github.tophtab.lspstore.ui.navigation.tabSwitchPopTarget
import io.github.tophtab.lspstore.ui.navigation.topLevelRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationLayoutTest {
    private val roots: Set<TopLevelRoute> = setOf(Route.Installed, Route.Home, Route.Settings)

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
        assertEquals(Route.Home, selectedTopLevelRoute(Route.Home, Route.Installed, roots))
        assertEquals(Route.Installed, selectedTopLevelRoute(null, Route.Installed, roots))
        assertEquals(Route.Home, selectedTopLevelRoute(null, Route.Home, roots))
        assertEquals(Route.Settings, selectedTopLevelRoute(null, Route.Settings, roots))
        assertNull(selectedTopLevelRoute(null, null, roots))

        assertEquals(
            Route.Home,
            tabSwitchPopTarget(
                currentTopLevelRoute = null,
                hasCurrentDestination = true,
                lastRootRoute = Route.Home,
                roots = roots,
            ),
        )
        assertEquals(
            Route.Installed,
            tabSwitchPopTarget(
                currentTopLevelRoute = null,
                hasCurrentDestination = true,
                lastRootRoute = Route.Installed,
                roots = roots,
            ),
        )
        assertEquals(
            Route.Settings,
            tabSwitchPopTarget(
                currentTopLevelRoute = null,
                hasCurrentDestination = true,
                lastRootRoute = Route.Settings,
                roots = roots,
            ),
        )
        assertNull(
            tabSwitchPopTarget(
                currentTopLevelRoute = Route.Home,
                hasCurrentDestination = true,
                lastRootRoute = Route.Home,
                roots = roots,
            ),
        )
        assertNull(
            tabSwitchPopTarget(
                currentTopLevelRoute = Route.Installed,
                hasCurrentDestination = true,
                lastRootRoute = Route.Home,
                roots = roots,
            ),
        )
        assertNull(
            tabSwitchPopTarget(
                currentTopLevelRoute = null,
                hasCurrentDestination = false,
                lastRootRoute = Route.Home,
                roots = roots,
            ),
        )

        assertEquals(listOf(Route.Installed, Route.Home, Route.Settings), topLevelRoutes(ExploreMode.OFF))
        assertEquals(listOf(Route.Installed, Route.Explore, Route.Settings), topLevelRoutes(ExploreMode.REPLACE_REPO))
        assertEquals(listOf(Route.Installed, Route.Home, Route.Explore, Route.Settings), topLevelRoutes(ExploreMode.ADD_TAB))

        val replacedRoots = topLevelRoutes(ExploreMode.REPLACE_REPO).toSet()
        assertNull(selectedTopLevelRoute(null, Route.Home, replacedRoots))
        assertNull(
            tabSwitchPopTarget(
                currentTopLevelRoute = null,
                hasCurrentDestination = true,
                lastRootRoute = Route.Home,
                roots = replacedRoots,
            ),
        )
    }

    @Test
    fun topLevelRouteSaverRoundTripsAndFallsBackOnUnknown() {
        val scope = SaverScope { true }
        val allTopLevelRoutes = listOf(Route.Installed, Route.Home, Route.Explore, Route.Settings)

        allTopLevelRoutes.forEach { route ->
            val saved = with(TopLevelRouteSaver) { scope.save(route) }
            assertNotNull("Expected non-null saved value for $route", saved)
            assertEquals(route, TopLevelRouteSaver.restore(saved!!))
        }

        assertNull(with(TopLevelRouteSaver) { scope.save(null) })
        assertNull(TopLevelRouteSaver.restore("unknown-route"))
        assertNull(TopLevelRouteSaver.restore(""))
    }
}
