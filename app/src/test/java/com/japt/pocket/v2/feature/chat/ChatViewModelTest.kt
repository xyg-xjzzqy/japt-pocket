package com.japt.pocket.v2.feature.chat

import androidx.lifecycle.viewModelScope
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatMessagesPage
import com.japt.pocket.v2.domain.chat.ChatPinnedMessage
import com.japt.pocket.v2.domain.chat.ChatReaction
import com.japt.pocket.v2.domain.chat.ChatReplyPreview
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import com.japt.pocket.v2.domain.chat.ChatUploadedMedia
import com.japt.pocket.v2.domain.chat.ChatUser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val session = ChatSession(token = "token-1", userId = "u_me", nickname = "小明")
    private lateinit var repository: ChatGateway

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        repository = mockk()
        every { repository.currentSession() } returns session
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sendingShowsOptimisticBubbleThenReplacesItWithServerMessage() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.sendMessage("你好", any(), session.token) } returns ChatMessage(
            id = 12L,
            senderId = "u_me",
            senderName = "小明",
            text = "你好",
            sentAt = 1_700_000_000_000L,
        )
        val capturedId = mutableListOf<String>()
        coEvery { repository.sendMessage(any(), capture(capturedId), any()) } answers {
            ChatMessage(12L, "u_me", "小明", "你好", 1_700_000_000_000L)
        }

        viewModel.onInputChange("  你好  ")
        viewModel.sendMessage()

        val pending = viewModel.state.value.messages.single()
        assertEquals("你好", pending.text)
        assertEquals(ChatDelivery.Sending, pending.delivery)
        assertNull(pending.serverId)
        assertEquals("", viewModel.state.value.input)

        dispatcher.scheduler.advanceUntilIdle()
        val sent = viewModel.state.value.messages.single()
        assertEquals(pending.clientId, sent.clientId)
        assertEquals(12L, sent.serverId)
        assertEquals(ChatDelivery.Sent, sent.delivery)
        assertTrue(sent.outgoing)
        assertNull(viewModel.state.value.sendError)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun failedMessageKeepsClientIdForIdempotentRetry() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        val ids = mutableListOf<String>()
        var attempt = 0
        coEvery { repository.sendMessage("稍后见", capture(ids), any()) } answers {
            attempt++
            if (attempt == 1) throw ChatException("连接聊天服务器失败，请检查网络后重试")
            ChatMessage(21L, "u_me", "小明", "稍后见", 1_700_000_000_100L)
        }

        viewModel.onInputChange("稍后见")
        viewModel.sendMessage()
        dispatcher.scheduler.advanceUntilIdle()

        val failed = viewModel.state.value.messages.single()
        assertEquals(ChatDelivery.Failed, failed.delivery)
        assertEquals("连接聊天服务器失败，请检查网络后重试", viewModel.state.value.sendError)

        viewModel.retryMessage(failed.clientId)
        dispatcher.scheduler.advanceUntilIdle()

        val sent = viewModel.state.value.messages.single()
        assertEquals(ChatDelivery.Sent, sent.delivery)
        assertEquals(21L, sent.serverId)
        assertEquals(2, ids.size)
        assertEquals(ids[0], ids[1])
        assertNull(viewModel.state.value.sendError)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun pollingRequestsOnlyMessagesAfterLatestServerId() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(ChatMessage(1L, "u_other", "小红", "早", 100L)),
            online = 2,
            serverTime = 200L,
        )
        coEvery { repository.listMessages(afterId = 1L, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(ChatMessage(2L, "u_other", "小红", "上午有课吗", 2_000L)),
            online = 3,
            serverTime = 2_100L,
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(1L), viewModel.state.value.messages.map { it.serverId })
        assertEquals(2, viewModel.state.value.online)

        dispatcher.scheduler.advanceTimeBy(2_000L)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(1L, 2L), viewModel.state.value.messages.map { it.serverId })
        assertEquals(3, viewModel.state.value.online)
        assertNull(viewModel.state.value.loadError)

        viewModel.stopPolling()
        coVerify(exactly = 1) { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) }
        coVerify(exactly = 1) { repository.listMessages(afterId = 1L, limit = 100, expectedToken = session.token) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun expiredSessionStopsPollingAndShowsReenableState() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(any(), any(), session.token) } throws ChatAuthExpiredException()

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()

        val state = viewModel.state.value
        assertTrue(state.authExpired)
        assertFalse(state.initialLoading)
        assertEquals("聊天登录状态已失效，请在设置中重新开启", state.loadError)
        coVerify(exactly = 1) { repository.listMessages(any(), any(), session.token) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun stalePollAfterSessionSwitchIsDiscardedAndNewSessionStartsClean() = runTest(dispatcher) {
        val next = ChatSession(token = "token-2", userId = "u_new", nickname = "小红")
        var current: ChatSession? = session
        every { repository.currentSession() } answers { current }
        val viewModel = ChatViewModel(repository)
        coEvery {
            repository.listMessages(afterId = null, limit = 100, expectedToken = session.token)
        } answers {
            current = next
            throw ChatStaleSessionException()
        }
        coEvery {
            repository.listMessages(afterId = null, limit = 100, expectedToken = next.token)
        } returns ChatMessagesPage(
            messages = listOf(ChatMessage(7L, "u_new", "小红", "新会话", 500L)),
            online = 1,
            serverTime = 600L,
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()

        // 旧 token 的失败/401/成功都已被仓储判为过时：页面应立刻切到新身份，不能误显示失效。
        assertEquals("u_new", viewModel.state.value.userId)
        assertEquals("小红", viewModel.state.value.nickname)
        assertFalse(viewModel.state.value.authExpired)
        assertTrue(viewModel.state.value.messages.isEmpty())

        dispatcher.scheduler.advanceTimeBy(2_000L)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf("新会话"), viewModel.state.value.messages.map { it.text })
        assertFalse(viewModel.state.value.authExpired)
        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun staleSendFailureAfterReenableDoesNotExpireOrMutateNewSession() = runTest(dispatcher) {
        val next = ChatSession(token = "token-2", userId = "u_me", nickname = "小明")
        var current: ChatSession? = session
        every { repository.currentSession() } answers { current }
        val viewModel = ChatViewModel(repository)
        coEvery {
            repository.listMessages(afterId = null, limit = 100, expectedToken = session.token)
        } returns ChatMessagesPage(serverTime = 100L)
        coEvery {
            repository.listMessages(afterId = null, limit = 100, expectedToken = next.token)
        } returns ChatMessagesPage(
            messages = listOf(ChatMessage(8L, "u_other", "朋友", "欢迎回来", 800L)),
            online = 2,
            serverTime = 900L,
        )
        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()

        coEvery { repository.sendMessage("旧请求", any(), session.token) } answers {
            current = next
            throw ChatStaleSessionException()
        }
        viewModel.onInputChange("旧请求")
        viewModel.sendMessage()
        dispatcher.scheduler.runCurrent()

        assertFalse(viewModel.state.value.authExpired)
        assertEquals("token-2", current?.token)
        assertTrue(viewModel.state.value.messages.isEmpty())
        assertNull(viewModel.state.value.sendError)
        assertNull(viewModel.state.value.loadError)

        dispatcher.scheduler.advanceTimeBy(2_000L)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf("欢迎回来"), viewModel.state.value.messages.map { it.text })
        assertFalse(viewModel.state.value.messages.single().outgoing)
        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun identicalConcurrentSendsAreNotArbitrarilyReconciledByText() {
        fun pending(clientId: String, delivery: ChatDelivery) = ChatUiMessage(
            clientId = clientId,
            serverId = null,
            senderId = "u_me",
            senderName = "小明",
            text = "收到",
            sentAt = 1_000L,
            outgoing = true,
            delivery = delivery,
        )
        val merged = mergeChatMessages(
            existing = listOf(
                pending("c_first_failed", ChatDelivery.Failed),
                pending("c_second_sending", ChatDelivery.Sending),
                pending("c_third_sending", ChatDelivery.Sending),
            ),
            incoming = listOf(ChatMessage(31L, "u_me", "小明", "收到", 1_200L)),
            userId = "u_me",
        )

        // 两条相同文本的 Sending 无法区分归属，失败气泡也不能猜；服务端记录先独立展示。
        assertEquals(4, merged.size)
        assertEquals(setOf("c_first_failed", "c_second_sending", "c_third_sending"), merged.filter { it.serverId == null }.map { it.clientId }.toSet())
        assertEquals(31L, merged.single { it.serverId == 31L }.serverId)
    }

    @Test
    fun serverEchoReconcilesPendingMessageInsteadOfDuplicatingIt() {
        val pending = ChatUiMessage(
            clientId = "c_local",
            serverId = null,
            senderId = "u_me",
            senderName = "小明",
            text = "收到",
            sentAt = 1_000L,
            outgoing = true,
            delivery = ChatDelivery.Sending,
        )
        val merged = mergeChatMessages(
            existing = listOf(pending),
            incoming = listOf(
                ChatMessage(8L, "u_me", "小明", "收到", 1_050L),
                ChatMessage(9L, "u_other", "小红", "好的", 1_100L),
            ),
            userId = "u_me",
        )

        assertEquals(2, merged.size)
        assertEquals("c_local", merged[0].clientId)
        assertEquals(8L, merged[0].serverId)
        assertEquals(ChatDelivery.Sent, merged[0].delivery)
        assertEquals("好的", merged[1].text)
        assertFalse(merged[1].outgoing)
    }

    @Test
    fun nicknameValidationCountsCharactersAndRejectsBlankOrTooLong() {
        assertEquals("请输入昵称", chatNicknameError("   ".trim()))
        assertNull(chatNicknameError("小明"))
        assertNull(chatNicknameError("一二三四五六七八九十一二三四五六"))
        assertEquals("昵称最多 16 个字", chatNicknameError("一二三四五六七八九十一二三四五六七"))
    }

    @Test
    fun mutedUserCannotSendOrRetryUntilServerTimePassesMute() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            online = 4,
            serverTime = 1_000L,
            me = ChatUser(id = "u_me", nickname = "小明", mutedUntil = 5_000L),
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        assertTrue(viewModel.state.value.muted)

        viewModel.onInputChange("禁言时不能发")
        viewModel.sendMessage()

        assertTrue(viewModel.state.value.messages.isEmpty())
        assertEquals("禁言时不能发", viewModel.state.value.input)
        assertEquals("你已被禁言，暂时无法发送消息", viewModel.state.value.sendError)
        coVerify(exactly = 0) { repository.sendMessage(any(), any(), any()) }
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun recallMergesServerTombstoneAndClearsInFlightMarker() = runTest(dispatcher) {
        val original = ChatMessage(
            id = 31L,
            senderId = "u_me",
            senderName = "小明",
            text = "稍后撤回",
            sentAt = 1_000L,
            revision = 4L,
        )
        val tombstone = original.copy(revision = 5L, recalled = true, recalledAt = 1_500L, text = "")
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(original),
            online = 2,
            serverTime = 1_100L,
        )
        coEvery { repository.recallMessage(31L, session.token) } returns tombstone

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        viewModel.recallMessage("srv-31")
        dispatcher.scheduler.runCurrent()

        val message = viewModel.state.value.messages.single()
        assertTrue(message.recalled)
        assertEquals("", message.text)
        assertEquals(1_500L, message.recalledAt)
        assertEquals(5L, message.revision)
        assertTrue(viewModel.state.value.recallingIds.isEmpty())
        assertNull(viewModel.state.value.actionError)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun newerAuthorAvatarIsFetchedOnceAndOldHistoryDoesNotRefetch() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        val me = ChatUser(id = "u_me", nickname = "小明", avatar = "data:image/jpeg;base64,AA==", avatarVersion = 2)
        val peer = ChatUser(id = "u_other", nickname = "小红", avatar = "data:image/jpeg;base64,AQ==", avatarVersion = 3)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(ChatMessage(1L, "u_other", "小红", "新头像", 1_000L, revision = 4L, senderAvatarVersion = 3)),
            online = 2,
            serverTime = 1_200L,
            me = me,
            resetEpoch = 7L,
        )
        coEvery { repository.listUsers(setOf("u_other"), session.token) } returns listOf(peer)
        coEvery { repository.listMessages(afterId = 4L, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = emptyList(),
            online = 2,
            serverTime = 3_200L,
            me = me,
            resetEpoch = 7L,
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        assertEquals(peer.avatar, viewModel.state.value.profiles["u_other"]?.avatar)
        assertEquals(me.avatar, viewModel.state.value.avatar)

        dispatcher.scheduler.advanceTimeBy(2_000L)
        dispatcher.scheduler.runCurrent()
        coVerify(exactly = 1) { repository.listUsers(setOf("u_other"), session.token) }
        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun serverEpochChangeReplacesOldTimeline() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(ChatMessage(1L, "u_other", "小红", "旧频道", 1_000L, revision = 9L)),
            serverTime = 1_100L,
            resetEpoch = 1L,
        )
        coEvery { repository.listMessages(afterId = 9L, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(ChatMessage(2L, "u_other", "小红", "频道已重置", 2_000L, revision = 1L)),
            serverTime = 2_100L,
            resetEpoch = 2L,
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        dispatcher.scheduler.advanceTimeBy(2_000L)
        dispatcher.scheduler.runCurrent()

        assertEquals(listOf("频道已重置"), viewModel.state.value.messages.map { it.text })
        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun avatarValidationAcceptsOnlyBoundedBase64ImageDataUrls() {
        assertNull(chatAvatarError("data:image/jpeg;base64,QUJD"))
        assertNull(chatAvatarError("data:image/png;base64,AA=="))
        assertEquals("头像格式不支持，请重新选择", chatAvatarError("https://example.test/avatar.jpg"))
        assertEquals("头像图片数据无效，请重新选择", chatAvatarError("data:image/jpeg;base64,@@@"))
        assertNull(chatAvatarError("data:image/jpeg;base64," + "A".repeat(43_700)))
        assertEquals("头像图片过大，请换一张更小的图片", chatAvatarError("data:image/jpeg;base64," + "A".repeat(44_000)))
        assertEquals("头像图片过大，请换一张更小的图片", chatAvatarError("data:image/jpeg;base64," + "A".repeat(100_000)))
    }

    @Test
    fun telegramReplyEditAndReactionsSyncCleanly() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        val initialMsg = ChatMessage(
            id = 10L,
            senderId = "u_me",
            senderName = "小明",
            text = "原消息",
            sentAt = 1_000L,
            revision = 1L,
        )
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = listOf(initialMsg),
            serverTime = 1_100L,
            pinnedMessage = ChatPinnedMessage(10L, "小明", "原消息"),
        )
        coEvery { repository.editMessage(10L, "已修改内容", session.token) } returns initialMsg.copy(
            text = "已修改内容",
            editedAt = 2_000L,
            revision = 2L,
        )
        coEvery { repository.toggleReaction(10L, "👍", session.token) } returns initialMsg.copy(
            text = "已修改内容",
            editedAt = 2_000L,
            revision = 3L,
            reactions = listOf(ChatReaction("👍", count = 1, me = true)),
        )
        coEvery { repository.sendMessage("收到！", any(), session.token, 10L) } returns ChatMessage(
            id = 11L,
            senderId = "u_me",
            senderName = "小明",
            text = "收到！",
            sentAt = 3_000L,
            revision = 4L,
            replyTo = ChatReplyPreview(10L, "小明", "已修改内容"),
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()
        assertEquals(10L, viewModel.state.value.pinnedMessage?.id)

        val msg = viewModel.state.value.messages.single()
        viewModel.startEdit(msg)
        assertEquals("原消息", viewModel.state.value.input)
        viewModel.onInputChange("已修改内容")
        viewModel.sendMessage()
        dispatcher.scheduler.runCurrent()
        assertEquals("已修改内容", viewModel.state.value.messages.single().text)
        assertEquals(2_000L, viewModel.state.value.messages.single().editedAt)

        viewModel.toggleReaction(msg.clientId, "👍")
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(ChatReaction("👍", 1, true)), viewModel.state.value.messages.single().reactions)

        viewModel.startReply(viewModel.state.value.messages.single())
        viewModel.onInputChange("收到！")
        viewModel.sendMessage()
        dispatcher.scheduler.runCurrent()
        val replied = viewModel.state.value.messages.last()
        assertEquals(10L, replied.replyTo?.id)
        assertNull(viewModel.state.value.replyingTo)

        viewModel.mentionUser("小红")
        assertEquals("@小红 ", viewModel.state.value.input)

        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun sendEmojiStickerAndMediaUploadCommitCorrectMessageTypes() = runTest(dispatcher) {
        val viewModel = ChatViewModel(repository)
        coEvery { repository.listMessages(afterId = null, limit = 100, expectedToken = session.token) } returns ChatMessagesPage(
            messages = emptyList(),
            serverTime = 1_000L,
        )
        coEvery {
            repository.sendMessage(
                text = "🎉",
                clientId = any(),
                expectedToken = session.token,
                replyToId = null,
                msgType = "emoji_sticker",
                mediaId = null,
            )
        } returns ChatMessage(
            id = 21L,
            senderId = "u_me",
            senderName = "小明",
            text = "🎉",
            sentAt = 2_000L,
            revision = 1L,
            msgType = "emoji_sticker",
        )
        coEvery {
            repository.uploadMedia(any(), "image/jpeg", 640, 480, "image", session.token)
        } returns ChatUploadedMedia(
            id = "m_1234567890abcdef12345678",
            mime = "image/jpeg",
            width = 640,
            height = 480,
            kind = "image",
        )
        coEvery {
            repository.sendMessage(
                text = "",
                clientId = any(),
                expectedToken = session.token,
                replyToId = null,
                msgType = "image",
                mediaId = "m_1234567890abcdef12345678",
            )
        } returns ChatMessage(
            id = 22L,
            senderId = "u_me",
            senderName = "小明",
            text = "",
            sentAt = 3_000L,
            revision = 2L,
            msgType = "image",
            mediaId = "m_1234567890abcdef12345678",
            mediaMime = "image/jpeg",
            mediaWidth = 640,
            mediaHeight = 480,
        )

        viewModel.startPolling()
        dispatcher.scheduler.runCurrent()

        viewModel.sendEmojiSticker("🎉")
        dispatcher.scheduler.runCurrent()
        assertEquals(1, viewModel.state.value.messages.size)
        assertEquals("emoji_sticker", viewModel.state.value.messages.first().msgType)
        assertEquals("🎉", viewModel.state.value.messages.first().text)

        var uploadedId: String? = null
        viewModel.sendMediaBytes(
            bytes = byteArrayOf(1, 2, 3, 4),
            mime = "image/jpeg",
            width = 640,
            height = 480,
            kind = "image",
            onUploadedMediaId = { uploadedId = it },
        )
        dispatcher.scheduler.runCurrent()
        assertEquals("m_1234567890abcdef12345678", uploadedId)
        val imgMsg = viewModel.state.value.messages.last()
        assertEquals("image", imgMsg.msgType)
        assertEquals("m_1234567890abcdef12345678", imgMsg.mediaId)
        assertEquals(640, imgMsg.mediaWidth)
        assertEquals(480, imgMsg.mediaHeight)

        // 撤回图片消息时清理本地媒体元数据，防止墓碑继续渲染原图
        val mergedAfterRecall = mergeChatMessages(
            existing = viewModel.state.value.messages,
            incoming = listOf(
                ChatMessage(
                    id = 22L,
                    senderId = "u_me",
                    senderName = "小明",
                    text = "",
                    sentAt = 3_000L,
                    revision = 3L,
                    recalled = true,
                    recalledAt = 4_000L,
                ),
            ),
            userId = "u_me",
        )
        val recalledImg = mergedAfterRecall.first { it.serverId == 22L }
        assertTrue(recalledImg.recalled)
        assertNull(recalledImg.mediaId)

        viewModel.stopPolling()
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun computeChatMediaBoxSizeStrictlyRespectsBoundsWithoutOverflow() {
        val portraitSticker = computeChatMediaBoxSize(512, 900, maxWidthDp = 156f, maxHeightDp = 172f, minWidthDp = 88f, minHeightDp = 88f, defaultRatio = 1f)
        assertTrue(portraitSticker.first.value in 88f..156f)
        assertTrue(portraitSticker.second.value in 88f..172f)
        assertEquals(172f, portraitSticker.second.value, 0.5f)

        val portraitPhoto = computeChatMediaBoxSize(720, 1100, maxWidthDp = 236f, maxHeightDp = 280f, minWidthDp = 120f, minHeightDp = 120f)
        assertTrue(portraitPhoto.first.value in 120f..236f)
        assertTrue(portraitPhoto.second.value in 120f..280f)
        assertEquals(280f, portraitPhoto.second.value, 0.5f)
        assertEquals(280f * (720f / 1100f), portraitPhoto.first.value, 1.0f)

        val landscapePhoto = computeChatMediaBoxSize(1600, 900, maxWidthDp = 236f, maxHeightDp = 280f, minWidthDp = 120f, minHeightDp = 120f)
        assertEquals(236f, landscapePhoto.first.value, 0.5f)
        assertTrue(landscapePhoto.second.value in 120f..280f)

        val unknownDims = computeChatMediaBoxSize(0, 0, maxWidthDp = 156f, maxHeightDp = 172f, minWidthDp = 88f, minHeightDp = 88f, defaultRatio = 1f)
        assertEquals(156f, unknownDims.first.value, 0.5f)
        assertEquals(156f, unknownDims.second.value, 0.5f)
    }
}
