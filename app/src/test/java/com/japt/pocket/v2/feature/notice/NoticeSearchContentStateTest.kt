package com.japt.pocket.v2.feature.notice

import org.junit.Assert.assertEquals
import org.junit.Test

/** 全站搜索加载态/空态/错误态正文策略回归，同时锁定普通列表既有行为。 */
class NoticeSearchContentStateTest {

    private fun state(
        isSearchMode: Boolean = true,
        searchLoading: Boolean = false,
        searchError: String? = null,
        listLoading: Boolean = false,
        listHasSettled: Boolean = true,
        listError: String? = null,
        visibleItemCount: Int = 0,
    ) = noticeContentState(
        isSearchMode = isSearchMode,
        searchLoading = searchLoading,
        searchError = searchError,
        listLoading = listLoading,
        listHasSettled = listHasSettled,
        listError = listError,
        visibleItemCount = visibleItemCount,
    )

    @Test
    fun searchLoading_withNoResults_showsLoadingNeverEmptyResult() {
        assertEquals(NoticeContentState.Loading, state(searchLoading = true, visibleItemCount = 0))
        // 即使普通频道已完成并处于刷新态，也不能影响全站搜索的检索中判定。
        assertEquals(
            NoticeContentState.Loading,
            state(searchLoading = true, listLoading = true, listHasSettled = true),
        )
    }

    @Test
    fun searchLoading_withExistingResults_keepsItemsForLoadMore() {
        assertEquals(NoticeContentState.Items, state(searchLoading = true, visibleItemCount = 1))
    }

    @Test
    fun searchFinished_withNoErrorAndNoResults_showsEmptyResult() {
        assertEquals(NoticeContentState.Empty, state(searchLoading = false, searchError = null))
        assertEquals(NoticeContentState.Empty, state(searchLoading = false, searchError = "  "))
    }

    @Test
    fun searchError_withoutResults_suppressesEmptyResultCard() {
        assertEquals(NoticeContentState.ErrorOnly, state(searchLoading = false, searchError = "学校官网请求失败"))
        // 错误态即使普通列表已完成，也不能被误判成“未找到匹配”的空结果卡。
        assertEquals(
            NoticeContentState.ErrorOnly,
            state(
                searchLoading = false,
                searchError = "学校官网请求失败",
                listLoading = true,
                listHasSettled = false,
            ),
        )
    }

    @Test
    fun searchError_withExistingResults_keepsItemsVisible() {
        assertEquals(
            NoticeContentState.Items,
            state(searchLoading = false, searchError = "加载更多失败", visibleItemCount = 2),
        )
    }

    @Test
    fun normalList_coldLoadWithoutData_showsSkeleton() {
        assertEquals(
            NoticeContentState.Loading,
            state(isSearchMode = false, listLoading = true, listHasSettled = false),
        )
    }

    @Test
    fun normalList_settledRefreshWithEmptyData_keepsEmptyCard() {
        assertEquals(
            NoticeContentState.Empty,
            state(isSearchMode = false, listLoading = true, listHasSettled = true),
        )
        assertEquals(
            NoticeContentState.Empty,
            state(isSearchMode = false, listLoading = false, listHasSettled = true),
        )
    }

    @Test
    fun normalList_withErrorOrItems_preservesExistingBranches() {
        assertEquals(
            NoticeContentState.Empty,
            state(isSearchMode = false, listLoading = true, listHasSettled = false, listError = "刷新失败"),
        )
        assertEquals(
            NoticeContentState.Items,
            state(isSearchMode = false, listLoading = true, listHasSettled = false, visibleItemCount = 3),
        )
    }
}
