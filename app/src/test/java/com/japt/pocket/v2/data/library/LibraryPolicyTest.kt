package com.japt.pocket.v2.data.library

import com.japt.pocket.v2.core.security.RequestOriginPolicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPolicyTest {
    private val base = "https://lib.japt.com.cn:8090"

    @Test
    fun redirectOriginRequiresExactSchemeHostAndPort() {
        assertTrue(RequestOriginPolicy.isSameOrigin(base, "$base/opac/reader/space"))
        assertTrue(RequestOriginPolicy.isSameOrigin("$base/opac/a", "/opac/b"))
        assertTrue(RequestOriginPolicy.isSameOrigin("$base/opac/a", "https://LIB.JAPT.COM.CN:8090/opac/b"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "http://lib.japt.com.cn:8090/opac/a"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "https://lib.japt.com.cn/opac/a"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "https://lib.japt.com.cn:9443/opac/a"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "https://lib.japt.com.cn.evil.example:8090/opac/a"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "not a url"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "//lib.japt.com.cn:8090/opac/a"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "/opac/a?x=1 2"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "/opac/\\evil"))
        assertFalse(RequestOriginPolicy.isSameOrigin(base, "/opac/a?x=\r\nSet-Cookie:a=b"))
    }

    @Test
    fun redirectResolutionRejectsUserInfoAndInvalidTargets() {
        val relative = RequestOriginPolicy.resolveRedirect("$base/opac/reader/space", "/opac/loan/currentLoanList?x=1")
        assertTrue(relative.canFollowSameOrigin)
        assertTrue(relative.nextUrl!!.startsWith("$base/opac/loan/currentLoanList"))

        assertFalse(RequestOriginPolicy.resolveRedirect(base, "https://evil.example/opac/steal").canFollowSameOrigin)
        assertFalse(RequestOriginPolicy.resolveRedirect(base, "//evil.example/opac/steal").canFollowSameOrigin)
        assertFalse(RequestOriginPolicy.resolveRedirect(base, "https://user:pass@lib.japt.com.cn:8090/opac/a").canFollowSameOrigin)
        val blank = RequestOriginPolicy.resolveRedirect(base, "   ")
        assertFalse(blank.valid)
        assertFalse(blank.canFollowSameOrigin)
        assertNull(blank.nextUrl)
        val whitespaceTarget = RequestOriginPolicy.resolveRedirect(base, "/opac/a b")
        assertFalse(whitespaceTarget.valid)
        assertFalse(whitespaceTarget.canFollowSameOrigin)
        val backslashTarget = RequestOriginPolicy.resolveRedirect(base, "/opac/\\evil.example")
        assertFalse(backslashTarget.valid)
        assertFalse(backslashTarget.canFollowSameOrigin)
    }

    @Test
    fun renewIsSingleChosenActionAndNeverVisitsAnotherEndpoint() {
        val linked = LibLoan(
            title = "书",
            barcode = "B1",
            renewUrl = "/opac/loan/doRenew?id=abc%2F1&barcode=B1",
        )
        val plan = LibRequestPolicy.renewPlan(linked, base)
        assertNotNull(plan)
        assertEquals("GET", plan!!.method)
        assertEquals("$base/opac/loan/doRenew?id=abc%2F1&barcode=B1", plan.url)
        assertTrue(plan.fields.isEmpty())
    }

    @Test
    fun renewRejectsForeignOrCredentialBearingLinksInsteadOfFallingBack() {
        val loan = LibLoan(title = "书", barcode = "B1")
        assertNull(LibRequestPolicy.renewPlan(loan.copy(renewUrl = "https://evil.example/opac/loan/doRenew?id=1"), base))
        assertNull(LibRequestPolicy.renewPlan(loan.copy(renewUrl = "//evil.example/opac/loan/doRenew?id=1"), base))
        assertFalse(
            RequestOriginPolicy.resolveRedirect(base, "https://x:y@lib.japt.com.cn:8090/opac/loan/doRenew")
                .canFollowSameOrigin,
        )
        assertNull(LibRequestPolicy.renewPlan(loan.copy(renewUrl = "http://lib.japt.com.cn:8090/opac/loan/doRenew?id=1"), base))
    }

    @Test
    fun renewWithoutLinkUsesOnlyDocumentedPostFallback() {
        val byArg = LibRequestPolicy.renewPlan(
            LibLoan(title = "书", barcode = "B1", renewArg = "R-9"),
            "$base/",
        )!!
        assertEquals("POST", byArg.method)
        assertEquals("$base/opac/loan/renew", byArg.url)
        assertEquals(mapOf("barcode" to "R-9"), byArg.fields)

        val byBarcode = LibRequestPolicy.renewPlan(LibLoan(title = "书", barcode = "B1"), base)!!
        assertEquals(mapOf("barcode" to "B1"), byBarcode.fields)
        assertNull(LibRequestPolicy.renewPlan(LibLoan(title = "书", barcode = "  ", renewArg = ""), base))
    }

    @Test
    fun onlyNonRenewGetCanBeAutoRetried() {
        assertTrue(LibRequestPolicy.canAutoRetry("GET", isRenew = false))
        assertTrue(LibRequestPolicy.canAutoRetry(" get ", isRenew = false))
        assertFalse(LibRequestPolicy.canAutoRetry("POST", isRenew = false))
        assertFalse(LibRequestPolicy.canAutoRetry("GET", isRenew = true))
        assertFalse(LibRequestPolicy.canAutoRetry("POST", isRenew = true))
    }

    @Test
    fun discoveredReadCandidatesExcludeUiActions() {
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/currentLoanList"))
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/currentLoanList?page=2"))
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/renewList"))
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/borrowHistory?page=1"))
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/reader/space?loanType=1&reservationType=1"))
        assertTrue(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/myLoanList"))

        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/doRenew?barcode=B1"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/renew?barcode=B1"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/renewAll"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/batchRenew?id=1,2"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/returnBook?id=1"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/myRenew?id=1"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/loan/currentLoanListAction"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/reservation/reserve?id=1"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("/opac/reader/logout"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead("https://evil.example/opac/loan/currentLoanList"))
        assertFalse(LibRequestPolicy.isSafeDiscoveredLoanRead(""))
    }
}
