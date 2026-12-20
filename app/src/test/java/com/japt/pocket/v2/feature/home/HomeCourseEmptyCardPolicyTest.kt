package com.japt.pocket.v2.feature.home

import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.CourseSession
import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCourseEmptyCardPolicyTest {
    private val ongoing = CourseSession(
        course = Course(
            name = "Android 开发",
            teacher = "张老师",
            room = "1-101",
            day = 1,
            sections = listOf(1, 2),
            weeks = setOf(1),
        ),
        date = LocalDate.of(2026, 12, 20),
        weekIndex = 1,
        sections = listOf(1, 2),
    )

    @Test
    fun emptyStateShowsWhenNeverDismissed() {
        assertTrue(
            HomeCourseEmptyCardPolicy.shouldShowCard(
                focus = HomeCourseFocus(),
                prefsLoaded = true,
                dismissedDate = null,
                todayKey = "2026-12-20",
            ),
        )
    }

    @Test
    fun emptyStateHiddenForSameDayAfterSwipe() {
        assertFalse(
            HomeCourseEmptyCardPolicy.shouldShowCard(
                focus = HomeCourseFocus(),
                prefsLoaded = true,
                dismissedDate = "2026-12-20",
                todayKey = "2026-12-20",
            ),
        )
    }

    @Test
    fun emptyStateReturnsOnNextDay() {
        assertTrue(
            HomeCourseEmptyCardPolicy.shouldShowCard(
                focus = HomeCourseFocus(),
                prefsLoaded = true,
                dismissedDate = "2026-12-20",
                todayKey = "2026-12-21",
            ),
        )
    }

    @Test
    fun emptyStateDoesNotFlashBeforePreferencesLoaded() {
        assertFalse(
            HomeCourseEmptyCardPolicy.shouldShowCard(
                focus = HomeCourseFocus(),
                prefsLoaded = false,
                dismissedDate = null,
                todayKey = "2026-12-20",
            ),
        )
    }

    @Test
    fun realCourseCardStillShowsEvenIfEmptyStateWasDismissedToday() {
        val focus = HomeCourseFocus(ongoing = ongoing, todaySessions = listOf(ongoing), hasAnyCourseInSemester = true)
        assertTrue(
            HomeCourseEmptyCardPolicy.shouldShowCard(
                focus = focus,
                prefsLoaded = true,
                dismissedDate = "2026-12-20",
                todayKey = "2026-12-20",
            ),
        )
        assertFalse(HomeCourseEmptyCardPolicy.isDismissibleEmptyState(focus))
    }

    @Test
    fun upcomingCourseAlsoCountsAsRealCard() {
        val focus = HomeCourseFocus(next = ongoing, todaySessions = listOf(ongoing), hasAnyCourseInSemester = true)
        assertTrue(HomeCourseEmptyCardPolicy.hasFeaturedCourse(focus))
        assertFalse(HomeCourseEmptyCardPolicy.isDismissibleEmptyState(focus))
    }

    @Test
    fun allNoCourseStatesAreDismissible() {
        assertTrue(HomeCourseEmptyCardPolicy.isDismissibleEmptyState(HomeCourseFocus()))
        assertTrue(
            HomeCourseEmptyCardPolicy.isDismissibleEmptyState(
                HomeCourseFocus(todaySessions = listOf(ongoing), totalTodayCount = 1),
            ),
        )
    }
}
