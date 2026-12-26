package com.japt.pocket.v2.data.announcement

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAnnouncementPolicyTest {

    private fun sample(
        id: Long,
        title: String = "公告 $id",
        content: String = "内容 $id",
        level: String = "info",
        pinned: Boolean = false,
        updatedAt: Long = 1_000L,
    ) = AppAnnouncement(
        id = id,
        title = title,
        content = content,
        level = level,
        pinned = pinned,
        updatedAt = updatedAt,
    )

    @Test
    fun selectPendingPopupSkipsAcknowledgedVersionKey() {
        val a = sample(id = 1L, updatedAt = 100L)
        val b = sample(id = 2L, updatedAt = 200L)

        assertEquals(a, selectPendingAnnouncementPopup(listOf(a, b), emptySet()))
        assertEquals(b, selectPendingAnnouncementPopup(listOf(a, b), setOf(a.versionKey)))
        assertNull(selectPendingAnnouncementPopup(listOf(a, b), setOf(a.versionKey, b.versionKey)))
    }

    @Test
    fun editedAnnouncementWithBumpedUpdatedAtTriggersPopupAgain() {
        val original = sample(id = 7L, updatedAt = 100L)
        val revised = original.copy(content = "修订后内容", updatedAt = 250L)

        assertEquals(
            revised,
            selectPendingAnnouncementPopup(listOf(revised), setOf(original.versionKey)),
        )
    }

    @Test
    fun selectPinnedBannerReturnsFirstPinnedOrNull() {
        val normal = sample(id = 1L, pinned = false)
        val pinnedFirst = sample(id = 2L, pinned = true)
        val pinnedSecond = sample(id = 3L, pinned = true)

        assertNull(selectPinnedAnnouncementBanner(listOf(normal)))
        assertEquals(pinnedFirst, selectPinnedAnnouncementBanner(listOf(normal, pinnedFirst, pinnedSecond)))
    }

    @Test
    fun isImportantDetectsImportantLevelCaseInsensitively() {
        assertTrue(sample(id = 1L, level = "important").isImportant)
        assertTrue(sample(id = 2L, level = "IMPORTANT").isImportant)
        assertFalse(sample(id = 3L, level = "info").isImportant)
    }
}
