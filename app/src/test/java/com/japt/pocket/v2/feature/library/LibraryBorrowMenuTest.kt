package com.japt.pocket.v2.feature.library

import com.japt.pocket.v2.data.library.LibBorrowKind
import com.japt.pocket.v2.data.library.LibBorrowPage
import com.japt.pocket.v2.data.library.LibBookDetail
import com.japt.pocket.v2.data.library.LibCopy
import com.japt.pocket.v2.data.library.LibExpressCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBorrowMenuTest {
    private fun detail(available: Int, borrowed: Int): LibBookDetail = LibBookDetail(
        bookRecno = "208083",
        title = "红楼梦",
        copies = buildList {
            repeat(available) { add(LibCopy(local = "中心馆", state = "在馆", available = true)) }
            repeat(borrowed) { add(LibCopy(local = "中心馆", state = "借出", available = false)) }
        },
    )

    @Test
    fun reservationIsDisabledWhileAnyCopyCanStillBeBorrowed() {
        val partiallyAvailable = detail(available = 2, borrowed = 1)
        val reason = reservationBlockedReason(partiallyAvailable)
        assertNotNull(reason)
        assertTrue(reason!!.contains("2 册"))

        assertNull(reservationBlockedReason(detail(available = 0, borrowed = 1)))
        assertNull(reservationBlockedReason(detail(available = 0, borrowed = 0)))
    }

    @Test
    fun expressEntryDoesNotOfferTheButtonWhenAllCopiesAreOut() {
        val allOut = detail(available = 0, borrowed = 2)
        assertTrue(expressBlockedByHoldings(allOut))
        assertFalse(expressMenuEnabled(allOut, ExpressAvailability.Unknown))
        assertTrue(expressMenuSubtitle(allOut, ExpressAvailability.Unknown).contains("没有在馆可借"))

        val onShelf = detail(available = 1, borrowed = 1)
        assertFalse(expressBlockedByHoldings(onShelf))
    }

    @Test
    fun expressEntryWaitsForServerCheckThenExplainsOfficialRefusal() {
        val onShelf = detail(available = 1, borrowed = 1)
        assertFalse(expressMenuEnabled(onShelf, ExpressAvailability.Checking))
        assertTrue(expressMenuSubtitle(onShelf, ExpressAvailability.Checking).contains("正在向图书馆确认"))

        val copies = LibBorrowPage.ExpressCopies(
            kind = LibBorrowKind.EXPRESS,
            message = "",
            copies = listOf(LibExpressCopy(barcode = "ZYZ36080649302")),
        )
        val available = ExpressAvailability.Available(copies)
        assertTrue(expressMenuEnabled(onShelf, available))
        assertTrue(expressMenuSubtitle(onShelf, available).contains("1 个可配送复本"))

        val refused = ExpressAvailability.Unavailable("图书馆标注：不可配送")
        assertFalse(expressMenuEnabled(onShelf, refused))
        assertEquals("图书馆标注：不可配送", expressMenuSubtitle(onShelf, refused))
        // 网络预检失败不能把整个入口锁死，用户仍可主动重试。
        assertTrue(expressMenuEnabled(onShelf, ExpressAvailability.Unknown))
    }
}
