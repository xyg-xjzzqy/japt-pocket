package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.core.navigation.AppDestination
import com.japt.pocket.v2.data.prefs.UiPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeQuickActionsTest {

    @Test
    fun defaultGridKeepsTheOriginalFourInTheFirstRowAndProvidesFourMore() {
        assertEquals(
            listOf("空教室", "查成绩", "请假", "倒计时", "取快递", "宿舍电费", "校园卡", "图书馆"),
            HomeQuickActions.default.map { it.label },
        )
        assertEquals(
            listOf(
                AppDestination.FreeRoom,
                AppDestination.Grades,
                AppDestination.Leave(0),
                AppDestination.Countdown,
                AppDestination.Parcel,
                AppDestination.Electricity,
                AppDestination.CampusCard,
                AppDestination.Library,
            ),
            HomeQuickActions.default.map { it.destination },
        )
        assertEquals(8, HomeQuickActions.SLOT_COUNT)
        assertEquals(HomeQuickActions.SLOT_COUNT, HomeQuickActions.default.toSet().size)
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
        val custom = HomeQuickAction.entries.take(8)
        assertEquals(custom, HomeQuickActions.decode(HomeQuickActions.encode(custom)))
    }

    @Test
    fun legacyFourSlotPreferenceLoadsFirstRowAndAddsDefaultSecondRow() {
        assertEquals(
            HomeQuickActions.default,
            HomeQuickActions.decode("free_room,grades,leave,countdown"),
        )
    }

    @Test
    fun customOrderKeepsItsPrefixAndFillsRemainingSlotsWithDefaults() {
        val custom = listOf(
            HomeQuickAction.PARCEL,
            HomeQuickAction.GRADES,
            HomeQuickAction.ELECTRICITY,
            HomeQuickAction.LEAVE,
        )
        val restored = HomeQuickActions.decode(HomeQuickActions.encode(custom))
        assertEquals(custom, restored.take(4))
        assertEquals(HomeQuickActions.SLOT_COUNT, restored.size)
        assertEquals(restored.size, restored.toSet().size)
    }

    @Test
    fun everyCatalogEntryCanBePersistedAndRestored() {
        for (action in HomeQuickAction.entries) {
            val layout = listOf(action) + HomeQuickActions.default.drop(1)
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
                HomeQuickAction.COUNTDOWN,
                HomeQuickAction.ELECTRICITY,
                HomeQuickAction.CAMPUS_CARD,
                HomeQuickAction.LIBRARY,
            ),
            HomeQuickActions.decode("parcel,removed,grades,parcel"),
        )
    }

    @Test
    fun replaceWithUnusedActionKeepsTheOtherSevenSlotsUntouched() {
        val result = HomeQuickActions.replace(
            current = HomeQuickActions.default,
            index = 2,
            replacement = HomeQuickAction.ACADEMIC,
        )
        assertEquals(
            listOf(
                HomeQuickAction.FREE_ROOM,
                HomeQuickAction.GRADES,
                HomeQuickAction.ACADEMIC,
                HomeQuickAction.COUNTDOWN,
                HomeQuickAction.PARCEL,
                HomeQuickAction.ELECTRICITY,
                HomeQuickAction.CAMPUS_CARD,
                HomeQuickAction.LIBRARY,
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
                HomeQuickAction.PARCEL,
                HomeQuickAction.ELECTRICITY,
                HomeQuickAction.CAMPUS_CARD,
                HomeQuickAction.LIBRARY,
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
            HomeQuickActions.replace(unchanged, HomeQuickActions.SLOT_COUNT, HomeQuickAction.PARCEL),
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
        assertEquals(8, repaired.size)
        assertEquals(8, repaired.toSet().size)
        assertEquals(HomeQuickAction.PARCEL, repaired[0])
        assertEquals(HomeQuickAction.GRADES, repaired[1])
        assertEquals(HomeQuickAction.LEAVE, repaired[2])
        assertEquals(HomeQuickAction.COUNTDOWN, repaired[3])
        assertEquals(HomeQuickAction.NOTICE, repaired[4])
        assertEquals(HomeQuickAction.FREE_ROOM, repaired[5])
        assertEquals(HomeQuickAction.ELECTRICITY, repaired[6])
        assertEquals(HomeQuickAction.CAMPUS_CARD, repaired[7])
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

    @Test
    fun quickActionsAreCollapsedByDefaultInUiStateAndPrefs() {
        assertFalse(UiPrefs().homeQuickActionsExpanded)
        assertFalse(HomeUiState().quickActionsExpanded)
    }

    @Test
    fun horizontalSwipeResolvesExpandAndCollapseWithFlingAndHysteresis() {
        // 右滑甩动直接展开，左滑甩动直接收起
        assertTrue(resolveQuickRowExpandTarget(progress = 0.05f, velocityPxPerSec = 500f, currentExpanded = false, flingThresholdPx = 260f))
        assertFalse(resolveQuickRowExpandTarget(progress = 0.95f, velocityPxPerSec = -500f, currentExpanded = true, flingThresholdPx = 260f))
        // 慢速拖动磁滞：收起态右拉过 28% 即可展开，未过则弹回
        assertTrue(resolveQuickRowExpandTarget(progress = 0.30f, velocityPxPerSec = 0f, currentExpanded = false, flingThresholdPx = 260f))
        assertFalse(resolveQuickRowExpandTarget(progress = 0.20f, velocityPxPerSec = 0f, currentExpanded = false, flingThresholdPx = 260f))
        // 展开态左拉回 72% 以下即可收起，微动保持展开
        assertFalse(resolveQuickRowExpandTarget(progress = 0.65f, velocityPxPerSec = 0f, currentExpanded = true, flingThresholdPx = 260f))
        assertTrue(resolveQuickRowExpandTarget(progress = 0.80f, velocityPxPerSec = 0f, currentExpanded = true, flingThresholdPx = 260f))
    }
}
