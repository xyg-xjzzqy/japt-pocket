package com.japt.pocket.v2.feature.library

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.data.library.LibActionChoice
import com.japt.pocket.v2.data.library.LibActionField
import com.japt.pocket.v2.data.library.LibActionFieldType
import com.japt.pocket.v2.data.library.LibActionResult
import com.japt.pocket.v2.data.library.LibBookDetail
import com.japt.pocket.v2.data.library.LibBorrowKind
import com.japt.pocket.v2.data.library.LibBorrowPage
import com.japt.pocket.v2.data.library.LibClient
import com.japt.pocket.v2.data.library.LibraryRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 借阅表单编辑值由 BookDetailViewModel.borrowState 持有，Activity 重建只重新订阅该状态；
 * 这里用同一个 ViewModel 模拟重建，验证编辑不丢、提交使用当前草稿、结束/换书不串数据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookDetailBorrowDraftTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var client: LibClient
    private var model: BookDetailViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        client = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        model?.viewModelScope?.cancel()
        model = null
        Dispatchers.resetMain()
    }

    private fun detail(recno: String) = LibBookDetail(bookRecno = recno, title = "馆藏书-$recno")

    private fun form(kind: LibBorrowKind, prefix: String) = LibBorrowPage.Form(
        kind = kind,
        message = "$prefix 提示",
        actionUrl = "/borrow/$prefix/submit",
        method = "POST",
        hidden = mapOf("token" to "token-$prefix"),
        fields = listOf(
            LibActionField(
                name = "pickup",
                label = "取书地点",
                type = LibActionFieldType.SELECT,
                value = "$prefix-default",
                options = listOf(
                    LibActionChoice("$prefix-default", "默认地点"),
                    LibActionChoice("$prefix-edited", "其他地点"),
                ),
                required = true,
            ),
            LibActionField(
                name = "note",
                label = "备注",
                type = LibActionFieldType.TEXT,
                value = "",
            ),
            LibActionField(
                name = "agree",
                label = "同意规则",
                type = LibActionFieldType.CHOICE,
                value = "$prefix-agree",
                required = true,
            ),
        ),
    )

    private fun newModel(): BookDetailViewModel =
        BookDetailViewModel(LibraryRepository(client, mockk(relaxed = true))).also { model = it }

    private fun stubExpressUnavailable(recno: String) {
        coEvery { client.loadBorrowPage(recno, LibBorrowKind.EXPRESS) } returns
            LibBorrowPage.Unavailable(LibBorrowKind.EXPRESS, "本馆暂不支持配送")
    }

    @Test
    fun reducerCopiesOnlyCurrentReadyFormDraftAndNeverMutatesEarlierSnapshot() {
        val ready = LibraryBorrowUiState.Ready(detail("B1"), form(LibBorrowKind.RESERVATION, "A"))
        assertEquals(
            mapOf("pickup" to "A-default", "note" to "", "agree" to "A-agree"),
            ready.values,
        )

        var edited: LibraryBorrowUiState = ready
        edited = edited.withEditedBorrowField("note", "北门自助机取书")
        edited = edited.withEditedBorrowField("pickup", "A-edited")
        val restored = edited as LibraryBorrowUiState.Ready

        assertEquals("北门自助机取书", restored.values["note"])
        assertEquals("A-edited", restored.values["pickup"])
        assertEquals("原快照不被原地修改", "", ready.values["note"])
        assertEquals("A-default", ready.values["pickup"])
        assertSame("非本表单字段不触发状态变更", restored, restored.withEditedBorrowField("foreign", "ignored"))

        val otherStates: List<LibraryBorrowUiState> = listOf(
            LibraryBorrowUiState.Closed,
            LibraryBorrowUiState.Menu(detail("B1")),
            LibraryBorrowUiState.Loading(detail("B1"), LibBorrowKind.RESERVATION),
            LibraryBorrowUiState.Unavailable(detail("B1"), LibBorrowKind.RESERVATION, "不可用"),
            LibraryBorrowUiState.ExpressCopies(
                detail("B1"),
                LibBorrowPage.ExpressCopies(LibBorrowKind.EXPRESS, "", emptyList()),
            ),
            LibraryBorrowUiState.Submitting(detail("B1"), ready.form),
            LibraryBorrowUiState.ResultState(detail("B1"), LibBorrowKind.RESERVATION, LibActionResult.Success("完成")),
            LibraryBorrowUiState.Error(detail("B1"), LibBorrowKind.RESERVATION, "失败"),
        )
        otherStates.forEach { state ->
            assertSame(state, state.withEditedBorrowField("note", "不能写入非编辑状态"))
        }
    }

    @Test
    fun viewModelRetainsDraftAcrossRecreationUsesStaleAwareDraftAndClearsAfterSuccess() = runTest(dispatcher) {
        val libDetail = detail("B1")
        val borrowForm = form(LibBorrowKind.RESERVATION, "A")
        coEvery { client.bookDetail("B1") } returns libDetail
        coEvery { client.loadBorrowPage("B1", LibBorrowKind.RESERVATION) } returns borrowForm
        stubExpressUnavailable("B1")
        val model = newModel()

        model.load("B1")
        runCurrent()
        assertTrue(model.state.value is BookDetailState.Ready)
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        val initial = model.borrowState.value as LibraryBorrowUiState.Ready

        model.editBorrowField("pickup", "A-edited")
        model.editBorrowField("note", "第一次填写：请放北门驿站")
        model.editBorrowField("not-in-form", "ignored")

        // Activity 重建：只重新观察 ViewModel 保留的 StateFlow，不再有任何 Composable remember。
        val restored = model.borrowState.value as LibraryBorrowUiState.Ready
        assertNotSame("编辑后产生新快照，旧快照不原地修改", initial, restored)
        assertEquals("A-edited", restored.values["pickup"])
        assertEquals("第一次填写：请放北门驿站", restored.values["note"])
        assertEquals("A-agree", restored.values["agree"])
        assertEquals("编辑不污染进入页面时的旧快照", "", initial.values["note"])

        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        var submittedForm: LibBorrowPage.Form? = null
        var submittedValues: Map<String, String>? = null
        coEvery { client.submitBorrowForm(any(), any()) } coAnswers {
            submittedForm = firstArg()
            submittedValues = secondArg()
            writeStarted.complete(Unit)
            releaseWrite.await()
            LibActionResult.Success("预约申请已提交")
        }

        // 即便调用方拿着重建前/编辑前的旧 map，也只能以 ViewModel 中保留的草稿为准。
        model.submitBorrow(restored.form, initial.values)
        runCurrent()
        assertTrue(writeStarted.isCompleted)
        assertTrue(model.borrowState.value is LibraryBorrowUiState.Submitting)
        assertEquals(borrowForm, submittedForm)
        assertEquals(
            mapOf("pickup" to "A-edited", "note" to "第一次填写：请放北门驿站", "agree" to "A-agree"),
            submittedValues,
        )

        releaseWrite.complete(Unit)
        runCurrent()
        val result = model.borrowState.value as LibraryBorrowUiState.ResultState
        assertTrue(result.result is LibActionResult.Success)
        assertEquals("预约申请已提交", (result.result as LibActionResult.Success).message)
        assertEquals("成功页不属于可编辑状态", result, result.withEditedBorrowField("note", "成功后不能改"))

        model.closeBorrow()
        assertEquals(LibraryBorrowUiState.Closed, model.borrowState.value)
    }

    @Test
    fun closingClearsDraftAndReopeningSameBookStartsFromFreshDefaults() = runTest(dispatcher) {
        val libDetail = detail("B1")
        val borrowForm = form(LibBorrowKind.RESERVATION, "A")
        coEvery { client.bookDetail("B1") } returns libDetail
        coEvery { client.loadBorrowPage("B1", LibBorrowKind.RESERVATION) } returns borrowForm
        stubExpressUnavailable("B1")
        val model = newModel()

        model.load("B1")
        runCurrent()
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        model.editBorrowField("pickup", "A-edited")
        model.editBorrowField("note", "取消前的草稿")
        assertEquals("取消前的草稿", (model.borrowState.value as LibraryBorrowUiState.Ready).values["note"])

        model.closeBorrow()
        assertEquals(LibraryBorrowUiState.Closed, model.borrowState.value)
        model.editBorrowField("note", "关闭后迟到输入不能复活草稿")
        assertEquals(LibraryBorrowUiState.Closed, model.borrowState.value)

        model.openBorrow("B1")
        runCurrent()
        assertTrue(model.borrowState.value is LibraryBorrowUiState.Menu)
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        val reopened = model.borrowState.value as LibraryBorrowUiState.Ready
        assertEquals("A-default", reopened.values["pickup"])
        assertEquals("重新打开必须回到表单默认值", "", reopened.values["note"])
        assertEquals("A-agree", reopened.values["agree"])
    }

    @Test
    fun switchingBooksIsolatesSameNamedFieldsInBothDirections() = runTest(dispatcher) {
        val firstDetail = detail("B1")
        val secondDetail = detail("B2")
        val firstForm = form(LibBorrowKind.RESERVATION, "A")
        val secondForm = form(LibBorrowKind.PRELEND, "B")
        coEvery { client.bookDetail("B1") } returns firstDetail
        coEvery { client.bookDetail("B2") } returns secondDetail
        coEvery { client.loadBorrowPage("B1", LibBorrowKind.RESERVATION) } returns firstForm
        coEvery { client.loadBorrowPage("B2", LibBorrowKind.PRELEND) } returns secondForm
        stubExpressUnavailable("B1")
        stubExpressUnavailable("B2")
        val model = newModel()

        model.load("B1")
        runCurrent()
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        model.editBorrowField("pickup", "A-edited")
        model.editBorrowField("note", "B1 的私人备注")

        model.load("B2")
        assertEquals("切书同步清掉旧书表单", LibraryBorrowUiState.Closed, model.borrowState.value)
        runCurrent()
        assertEquals("B2", (model.state.value as BookDetailState.Ready).detail.bookRecno)
        model.editBorrowField("note", "未打开新表单前的编辑忽略")
        assertEquals(LibraryBorrowUiState.Closed, model.borrowState.value)

        model.openBorrow("B2")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.PRELEND)
        runCurrent()
        val second = model.borrowState.value as LibraryBorrowUiState.Ready
        assertEquals("B2", second.detail.bookRecno)
        assertEquals(secondForm, second.form)
        assertEquals("B-default", second.values["pickup"])
        assertEquals("同名备注不串书", "", second.values["note"])
        assertEquals("B-agree", second.values["agree"])

        model.editBorrowField("pickup", "B-edited")
        model.editBorrowField("note", "B2 的新备注")

        model.load("B1")
        runCurrent()
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        val firstAgain = model.borrowState.value as LibraryBorrowUiState.Ready
        assertEquals("B1", firstAgain.detail.bookRecno)
        assertEquals("A-default", firstAgain.values["pickup"])
        assertEquals("切回旧书也不复活上一轮草稿", "", firstAgain.values["note"])
        assertEquals("A-agree", firstAgain.values["agree"])
    }

    @Test
    fun lateFormLoadAndLateSubmitFromPreviousBookCannotOverwriteCurrentDraft() = runTest(dispatcher) {
        val firstDetail = detail("B1")
        val secondDetail = detail("B2")
        val firstForm = form(LibBorrowKind.RESERVATION, "A")
        val secondForm = form(LibBorrowKind.RESERVATION, "B")
        coEvery { client.bookDetail("B1") } returns firstDetail
        coEvery { client.bookDetail("B2") } returns secondDetail
        coEvery { client.loadBorrowPage("B2", LibBorrowKind.RESERVATION) } returns secondForm
        stubExpressUnavailable("B2")
        val releaseFirstForm = CompletableDeferred<Unit>()
        val firstFormStarted = CompletableDeferred<Unit>()
        coEvery { client.loadBorrowPage("B1", LibBorrowKind.RESERVATION) } coAnswers {
            firstFormStarted.complete(Unit)
            releaseFirstForm.await()
            firstForm
        }
        val releaseFirstSubmit = CompletableDeferred<Unit>()
        val firstSubmitStarted = CompletableDeferred<Unit>()
        var submitCalls = 0
        var submittedForm: LibBorrowPage.Form? = null
        coEvery { client.submitBorrowForm(any(), any()) } coAnswers {
            submittedForm = firstArg()
            submitCalls++
            firstSubmitStarted.complete(Unit)
            releaseFirstSubmit.await()
            LibActionResult.Success("B2 的在途提交成功")
        }
        val model = newModel()

        model.load("B1")
        runCurrent()
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        assertTrue(firstFormStarted.isCompleted)

        // B1 的表单尚在加载时换到 B2；随后释放旧页面，不得把 B2 改成 Ready(A)。
        model.load("B2")
        runCurrent()
        model.openBorrow("B2")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        val b2Ready = model.borrowState.value as LibraryBorrowUiState.Ready
        model.editBorrowField("pickup", "B-edited")
        model.editBorrowField("note", "只属于 B2 的草稿")
        val b2Edited = model.borrowState.value as LibraryBorrowUiState.Ready
        releaseFirstForm.complete(Unit)
        runCurrent()
        val afterOldForm = model.borrowState.value as LibraryBorrowUiState.Ready
        assertSame("B1 的迟到表单不能替换 B2 的当前快照", b2Edited, afterOldForm)
        assertEquals("B2", afterOldForm.detail.bookRecno)
        assertEquals("B-edited", afterOldForm.values["pickup"])
        assertEquals("只属于 B2 的草稿", afterOldForm.values["note"])

        // B2 发起提交但在途时换到 B1；B1 已发出自己的提交也不能被旧成功页覆盖。
        model.submitBorrow(afterOldForm.form, afterOldForm.values)
        runCurrent()
        assertTrue(firstSubmitStarted.isCompleted)
        assertEquals(1, submitCalls)
        assertEquals(secondForm, submittedForm)
        model.load("B1")
        runCurrent()
        model.openBorrow("B1")
        runCurrent()
        model.chooseBorrow(LibBorrowKind.RESERVATION)
        runCurrent()
        val b1Again = model.borrowState.value as LibraryBorrowUiState.Ready
        assertEquals("B1", b1Again.detail.bookRecno)
        assertEquals(firstForm, b1Again.form)
        model.editBorrowField("note", "B1 重新进入后的草稿")
        releaseFirstSubmit.complete(Unit)
        runCurrent()
        val finalState = model.borrowState.value as LibraryBorrowUiState.Ready
        assertEquals("迟到旧提交不能覆盖当前书与当前编辑值", "B1 重新进入后的草稿", finalState.values["note"])
        assertEquals("A-default", finalState.values["pickup"])
    }
}
