package com.japt.pocket.v2.feature.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeGlobalErrorSnackbarTest {

    @Test
    fun errorIsConsumedBeforeSnackbarSuspendsAndIsNotReplayedAfterLeaving() = runTest {
        val errors = MutableStateFlow<String?>("旧错误")
        var consumed = 0
        val shown = mutableListOf<String>()
        val showing = CompletableDeferred<Unit>()
        val dismiss = CompletableDeferred<Unit>()
        val consume: () -> Unit = {
            consumed += 1
            errors.value = null
        }

        val screen = launch(UnconfinedTestDispatcher(testScheduler)) {
            errors.consumeAndShowGlobalErrors(
                consume = consume,
                show = { message ->
                    shown += message
                    showing.complete(Unit)
                    dismiss.await()
                },
            )
        }
        showing.await()

        // snackbar 仍挂起（尚未消失）时，错误已经被确认消费。
        assertEquals(listOf("旧错误"), shown)
        assertEquals(1, consumed)
        assertNull(errors.value)

        // 离开页面取消展示协程，再进入页面重新观察同一状态：旧错误不得重播。
        screen.cancel()
        val returningScreen = launch(UnconfinedTestDispatcher(testScheduler)) {
            errors.consumeAndShowGlobalErrors(
                consume = consume,
                show = { shown += it },
            )
        }
        runCurrent()
        assertEquals(listOf("旧错误"), shown)
        assertEquals(1, consumed)
        returningScreen.cancel()
        dismiss.cancel()
    }

    @Test
    fun errorArrivingWhileSnackbarIsVisibleIsConsumedAndShownAfterCurrentOne() = runTest {
        val errors = MutableStateFlow<String?>("第一条")
        val shown = mutableListOf<String>()
        val releaseFirst = CompletableDeferred<Unit>()

        val screen = launch(UnconfinedTestDispatcher(testScheduler)) {
            errors.consumeAndShowGlobalErrors(
                consume = { errors.value = null },
                show = { message ->
                    shown += message
                    if (message == "第一条") releaseFirst.await()
                },
            )
        }
        runCurrent()
        assertEquals(listOf("第一条"), shown)
        assertNull(errors.value)

        errors.value = "第二条"
        runCurrent()
        assertEquals(listOf("第一条"), shown)

        releaseFirst.complete(Unit)
        runCurrent()
        assertEquals(listOf("第一条", "第二条"), shown)
        assertNull(errors.value)
        screen.cancel()
    }
}
