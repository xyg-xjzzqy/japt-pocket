package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.navigation.AppDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeQuickActionsTest {

    @Test
    fun defaultRowKeepsTheOriginalFourEntriesInOrder() {
        assertEquals(
            listOf("空教室", "查成绩", "请假", "倒计时"),
            HomeQuickActions.default.map { it.label },
        )
        assertEquals(
            listOf(
                AppDestination.FreeRoom,
                AppDestination.Grades,
                AppDestination.Leave(0),
                AppDestination.Countdown,
            ),
            HomeQuickActions.default.map { it.destination },
        )
    }

    @Test
    fun actionCatalogHasStableUniqueKeysAndRoutableEntries() {
        val actions = HomeQuickAction.entries
        assertEquals(actions.size, actions.map { it.key }.toSet().size)
        assertTrue(actions.all { it.key.isNotBlank() })
        assertTrue(actions.all { it.label.isNotBlank() })
        assertTrue(actions.all { it.key.none(Char::isWhitespace) })
    }

    @Test
    fun missingOrUnknownStoredValueFallsBackToDefaults() {
        assertEquals(HomeQuickActions.default, HomeQuickActions.decode(null))
        assertEquals(HomeQuickActions.default, HomeQuickActions.decode(""))
        assertEquals(HomeQuickActions.default, HomeQuickActions.decode("  "))
        assertEquals(HomeQuickActions.default, HomeQuickActions.decode("removed,unknown"))
    }

    @Test
    fun customOrderRoundTripsThroughPreferencesString() {
        val custom = listOf(
            HomeQuickAction.PARCEL,
            HomeQuickAction.GRADES,
            HomeQuickAction.ELECTRICITY,
            HomeQuickAction.LEAVE,
        )
        assertEquals(custom, HomeQuickActions.decode(HomeQuickActions.encode(custom)))
    }

    @Test
    fun everyCatalogEntryCanBePersistedAndRestored() {
        for (action in HomeQuickAction.entries) {
            val layout = listOf(action, HomeQuickAction.GRADES, HomeQuickAction.LEAVE, HomeQuickAction.COUNTDOWN)
            assertEquals(HomeQuickActions.normalize(layout), HomeQuickActions.decode(HomeQuickActions.encode(layout)))
        }
    }

    @Test
    fun partiallyInvalidStorageKeepsValidOrderAndFillsMissingSlots() {
        assertEquals(
            listOf(
                HomeQuickAction.PARCEL,
                HomeQuickAction.GRADES,
                HomeQuickAction.FREE_ROOM,
                HomeQuickAction.LEAVE,
            ),
            HomeQuickActions.decode("parcel,removed,grades,parcel"),
        )
    }

    @Test
    fun replaceWithUnusedActionKeepsTheOtherThreeSlotsUntouched() {
        val result = HomeQuickActions.replace(
            current = HomeQuickActions.default,
            index = 2,
            replacement = HomeQuickAction.PARCEL,
        )
        assertEquals(
            listOf(
                HomeQuickAction.FREE_ROOM,
                HomeQuickAction.GRADES,
                HomeQuickAction.PARCEL,
                HomeQuickAction.COUNTDOWN,
            ),
            result,
        )
        assertEquals(HomeQuickActions.SLOT_COUNT, result.size)
        assertEquals(result.size, result.toSet().size)
    }

    @Test
    fun replacingWithAnAlreadyUsedActionSwapsBothPositionsWithoutDuplicates() {
        val result = HomeQuickActions.replace(
            current = HomeQuickActions.default,
            index = 0,
            replacement = HomeQuickAction.COUNTDOWN,
        )
        assertEquals(
            listOf(
                HomeQuickAction.COUNTDOWN,
                HomeQuickAction.GRADES,
                HomeQuickAction.LEAVE,
                HomeQuickAction.FREE_ROOM,
            ),
            result,
        )
        assertEquals(HomeQuickActions.SLOT_COUNT, result.toSet().size)
    }

    @Test
    fun replacingWithTheCurrentActionOrInvalidIndexIsANoOp() {
        val unchanged = HomeQuickActions.default
        assertEquals(
            unchanged,
            HomeQuickActions.replace(unchanged, 1, HomeQuickAction.GRADES),
        )
        assertEquals(
            unchanged,
            HomeQuickActions.replace(unchanged, -1, HomeQuickAction.PARCEL),
        )
        assertEquals(
            unchanged,
            HomeQuickActions.replace(unchanged, 4, HomeQuickAction.PARCEL),
        )
    }

    @Test
    fun normalizeRepairsOverlongAndDuplicateInput() {
        val repaired = HomeQuickActions.normalize(
            listOf(
                HomeQuickAction.PARCEL,
                HomeQuickAction.PARCEL,
                HomeQuickAction.GRADES,
                HomeQuickAction.LEAVE,
                HomeQuickAction.COUNTDOWN,
                HomeQuickAction.NOTICE,
            ),
        )
        assertEquals(4, repaired.size)
        assertEquals(4, repaired.toSet().size)
        assertEquals(HomeQuickAction.PARCEL, repaired[0])
        assertEquals(HomeQuickAction.GRADES, repaired[1])
        assertEquals(HomeQuickAction.LEAVE, repaired[2])
        assertEquals(HomeQuickAction.COUNTDOWN, repaired[3])
        assertNotEquals(HomeQuickAction.NOTICE, repaired.last())
    }

    @Test
    fun editBadgesEnterHalfBeatLateAndStaggerAtMostSixSteps() {
        // 150ms 跟随延迟；每拍 45ms，到第 6 拍封顶后不再累加。
        assertEquals(150, quickEditBadgeEnterDelayMs(-1))
        assertEquals(150, quickEditBadgeEnterDelayMs(0))
        assertEquals(195, quickEditBadgeEnterDelayMs(1))
        assertEquals(240, quickEditBadgeEnterDelayMs(2))
        assertEquals(285, quickEditBadgeEnterDelayMs(3))
        assertEquals(420, quickEditBadgeEnterDelayMs(6))
        assertEquals(420, quickEditBadgeEnterDelayMs(60))
    }
}
