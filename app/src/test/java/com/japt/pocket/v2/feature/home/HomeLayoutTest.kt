package com.japt.pocket.v2.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLayoutTest {

    @Test
    fun defaultLayoutContainsEverySectionExactlyOnceInCatalogOrder() {
        val layout = HomeLayout()
        assertEquals(HomeSection.entries, layout.order)
        assertEquals(layout.order.size, layout.order.toSet().size)
        assertEquals(layout.order.size, HomeSection.entries.map { it.key }.toSet().size)
        assertTrue(HomeSection.entries.all { it.key.isNotBlank() && it.title.isNotBlank() })
        assertTrue(layout.hidden.isEmpty())
    }

    @Test
    fun orderAndHiddenSectionsRoundTripThroughPreferences() {
        val custom = HomeLayout(
            order = listOf(
                HomeSection.QUICK_ROW,
                HomeSection.HERO_STATUS,
                HomeSection.TODAY_TIMELINE,
                HomeSection.METRICS_STRIP,
                HomeSection.NOTICES,
                HomeSection.COUNTDOWN_STRIP,
                HomeSection.ELECTRICITY_STRIP,
                HomeSection.CLASS_FOCUS,
                HomeSection.OVERVIEW_STALE_BANNER,
            ),
            hidden = setOf(HomeSection.ELECTRICITY_STRIP, HomeSection.OVERVIEW_STALE_BANNER),
        )

        val restored = HomeLayout.decode(custom.encodeOrder(), custom.encodeHidden())

        assertEquals(custom, restored)
        assertEquals(
            custom.order.filterNot { it in custom.hidden },
            restored.visibleOrder(),
        )
    }

    @Test
    fun missingOrUnknownEntriesAreRepairedWithoutLosingTheValidLayout() {
        val restored = HomeLayout.decode(
            orderRaw = "notices,removed_section,quick_row,notices",
            hiddenRaw = "removed_section,electricity_strip,electricity_strip",
        )

        assertEquals(HomeSection.entries.size, restored.order.size)
        assertEquals(HomeSection.NOTICES, restored.order.first())
        assertEquals(HomeSection.QUICK_ROW, restored.order[1])
        assertEquals(listOf(HomeSection.ELECTRICITY_STRIP), restored.hidden.toList())
    }

    @Test
    fun moveChangesOnlyTheRequestedSectionPosition() {
        val default = HomeLayout()
        val hero = HomeSection.HERO_STATUS

        val movedDown = default.move(hero, 3)
        assertEquals(
            listOf(
                "QUICK_ROW",
                "CLASS_FOCUS",
                "COUNTDOWN_STRIP",
                "HERO_STATUS",
            ),
            movedDown.order.take(4).map { it.name },
        )
        assertEquals(default.order.toSet(), movedDown.order.toSet())

        val movedBack = movedDown.move(hero, 0)
        assertEquals(default, movedBack)
    }

    @Test
    fun moveOutOfRangeClampsToFirstAndLastPosition() {
        val default = HomeLayout()
        val movedToEnd = default.move(HomeSection.HERO_STATUS, 999)
        assertEquals(HomeSection.HERO_STATUS, movedToEnd.order.last())

        val movedToStart = default.move(HomeSection.NOTICES, -50)
        assertEquals(HomeSection.NOTICES, movedToStart.order.first())
    }

    @Test
    fun hiddenSectionKeepsItsPositionWhenShownAgain() {
        val default = HomeLayout()
        val hidden = default.toggleHidden(HomeSection.METRICS_STRIP)

        assertTrue(HomeSection.METRICS_STRIP in hidden.hidden)
        assertFalse(HomeSection.METRICS_STRIP in hidden.visibleOrder())
        assertEquals(default.order, hidden.order)
        assertEquals(default, hidden.toggleHidden(HomeSection.METRICS_STRIP))
    }

    @Test
    fun hidingEverySectionLeavesNoVisibleCardsAndCanBeRestored() {
        val hidden = HomeLayout(hidden = HomeSection.entries.toSet())

        assertTrue(hidden.visibleOrder().isEmpty())
        assertEquals(HomeSection.entries.size, hidden.order.size)
        assertEquals(HomeLayout(), hidden.copy(hidden = emptySet()).normalized())
    }

}
