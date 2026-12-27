package com.japt.pocket.v2.property

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.ExpressStatus
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.core.designsystem.RelativeTime
import com.japt.pocket.v2.core.designsystem.minuteTickerFlow
import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.time.CampusTime
import com.japt.pocket.v2.data.bus.BusParser
import com.japt.pocket.v2.data.message.AffairCounts
import com.japt.pocket.v2.data.message.MessageCenterRefreshPolicy
import com.japt.pocket.v2.data.message.MessageCenterSnapshot
import com.japt.pocket.v2.data.message.PortalMessageItem
import com.japt.pocket.v2.data.message.UnifiedTodoItem
import com.japt.pocket.v2.data.widget.ClassReminderPlanner
import com.japt.pocket.v2.data.widget.ClassWidgetSession
import com.japt.pocket.v2.data.widget.ParcelWidgetItem
import com.japt.pocket.v2.data.widget.ParcelWidgetSnapshot
import com.japt.pocket.v2.data.widget.ScheduleSnapshotBuilder
import com.japt.pocket.v2.domain.chat.ChatException
import com.japt.pocket.v2.domain.chat.ChatGateway
import com.japt.pocket.v2.domain.chat.ChatAccessState
import com.japt.pocket.v2.domain.chat.ChatMessage
import com.japt.pocket.v2.domain.chat.ChatMessagesPage
import com.japt.pocket.v2.domain.chat.ChatSession
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import com.japt.pocket.v2.domain.chat.ChatUploadedMedia
import com.japt.pocket.v2.domain.chat.ChatUser
import com.japt.pocket.v2.domain.schedule.Course
import com.japt.pocket.v2.domain.schedule.ScheduleDefaults
import com.japt.pocket.v2.domain.schedule.Semester
import com.japt.pocket.v2.domain.schedule.WeekCalculator
import com.japt.pocket.v2.domain.schedule.WeeksSpec
import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusPlaceSearch
import com.japt.pocket.v2.domain.traffic.BusQueryGateway
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStop
import com.japt.pocket.v2.feature.bus.BusQueryViewModel
import com.japt.pocket.v2.feature.chat.ChatDelivery
import com.japt.pocket.v2.feature.chat.ChatUiMessage
import com.japt.pocket.v2.feature.chat.ChatViewModel
import com.japt.pocket.v2.feature.chat.mergeChatMessages
import com.japt.pocket.v2.feature.parcel.ParcelUiState
import com.japt.pocket.v2.feature.parcel.ParcelWidgetSnapshots
import com.japt.pocket.v2.feature.parcel.defaultPlatformStates
import com.japt.pocket.v2.widgets.WidgetContentFactory
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private data class RawStopRow(val order: Int?, val name: String)

private data class RawLineRow(val id: String, val name: String, val ordinal: Int)

private data class RawStationRow(val id: String, val name: String)

private fun RawLineRow.toJson(): JSONObject = JSONObject()
    .put("lineId", id)
    .put("name", name)
    .put("startSn", "始发-$ordinal")
    .put("endSn", "终点-$ordinal")
    .put("firstTime", "06:00")
    .put("lastTime", "22:00")

private fun RawLineRow.toExpectedLine(): BusLine = BusLine(
    id = id.trim(),
    name = name.trim(),
    start = "始发-$ordinal",
    end = "终点-$ordinal",
    firstTime = "06:00",
    lastTime = "22:00",
)

/**
 * Fake-only, in-memory bus source with explicit gates for the two requests that used to leak
 * across a city switch. No real HTTP client is constructed.
 */
private class GatedBusGateway(
    private val cityA: BusCity,
    private val cityB: BusCity,
    private val stopsGate: CompletableDeferred<Unit>,
    private val stationGate: CompletableDeferred<Unit>,
    private val staleStops: List<BusStop>,
    private val staleStationLines: List<BusLine>,
) : BusQueryGateway {
    override suspend fun loadCities(): List<BusCity> = listOf(cityA, cityB)

    override suspend fun loadLines(cityId: String): List<BusLine> = listOf(
        BusLine(
            id = if (cityId == cityA.id) "old-line" else "new-line",
            name = "线路-$cityId",
            start = "起点-$cityId",
            end = "终点-$cityId",
        ),
    )

    override suspend fun loadStops(cityId: String, lineId: String): List<BusStop> {
        if (lineId == "old-line") {
            stopsGate.await()
            return staleStops
        }
        return emptyList()
    }

    override suspend fun searchPlaces(cityId: String, query: String): BusPlaceSearch = BusPlaceSearch()

    override suspend fun loadStationLines(cityId: String, station: BusStation): List<BusLine> {
        if (station.id == "old-station") {
            stationGate.await()
            return staleStationLines
        }
        return emptyList()
    }
}

/** Scriptable chat port: models only the concurrency outcomes relevant to each property. */
private class ScriptedChatGateway(
    var current: ChatSession?,
    var listHandler: suspend (Long?, Int, String?) -> ChatMessagesPage = { _, _, _ -> ChatMessagesPage() },
    var sendHandler: suspend (String, String, String?) -> ChatMessage = { _, _, _ ->
        throw UnsupportedOperationException("send handler not configured")
    },
) : ChatGateway {
    override fun currentSession(): ChatSession? = current

    override suspend fun applyAccess(studentId: String): ChatAccessState =
        throw UnsupportedOperationException("not used")

    override suspend fun accessStatus(studentId: String): ChatAccessState =
        throw UnsupportedOperationException("not used")

    override suspend fun enterAccess(studentId: String): ChatUser =
        throw UnsupportedOperationException("not used")

    override suspend fun deleteAccount(studentId: String) = Unit

    override suspend fun disable() = Unit

    override suspend fun listMessages(
        afterId: Long?,
        limit: Int,
        expectedToken: String?,
    ): ChatMessagesPage = listHandler(afterId, limit, expectedToken)

    override suspend fun sendMessage(
        text: String,
        clientId: String,
        expectedToken: String?,
        replyToId: Long?,
        msgType: String,
        mediaId: String?,
    ): ChatMessage = sendHandler(text, clientId, expectedToken)

    override suspend fun uploadMedia(
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
        kind: String,
        expectedToken: String?,
    ): ChatUploadedMedia = throw UnsupportedOperationException("not used")

    override suspend fun fetchMediaBytes(
        mediaId: String,
        expectedToken: String?,
    ): Pair<ByteArray, String> = throw UnsupportedOperationException("not used")

    override suspend fun updateNickname(nickname: String, expectedToken: String?): ChatUser =
        throw UnsupportedOperationException("not used")

    override suspend fun updateAvatar(avatar: String, expectedToken: String?): ChatUser =
        throw UnsupportedOperationException("not used")

    override suspend fun recallMessage(messageId: Long, expectedToken: String?): ChatMessage =
        throw UnsupportedOperationException("not used")

    override suspend fun editMessage(
        messageId: Long,
        text: String,
        expectedToken: String?,
    ): ChatMessage = throw UnsupportedOperationException("not used")

    override suspend fun toggleReaction(
        messageId: Long,
        emoji: String,
        expectedToken: String?,
    ): ChatMessage = throw UnsupportedOperationException("not used")

    override suspend fun listUsers(userIds: Set<String>, expectedToken: String?): List<ChatUser> =
        throw UnsupportedOperationException("not used")
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppServicesPropertiesTest {
    private val staleStopsArb = Arb.list(Arb.int(1..200), 1..6).map { values ->
        values.mapIndexed { index, order -> BusStop(order * 10 + index, "旧站-$index-$order") }
    }

    private val staleLinesArb = Arb.list(Arb.int(1..999), 1..5).map { values ->
        values.mapIndexed { index, value ->
            BusLine("stale-$index-$value", "旧线路-$index-$value", "旧起点-$index", "旧终点-$index")
        }
    }

    /**
     * Runs one generated case under a fresh virtual Main dispatcher, then always restores the
     * shared Dispatchers.Main so a shrunk failure cannot poison subsequent Kotest cases.
     */
    private fun runOnTestMain(block: suspend TestScope.() -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) { this.block() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // Bug: stop rows arrived out of order and malformed/duplicate rows leaked into the route list.
    @Test
    fun `bus stops are strictly ordered, de-duplicated and drop malformed rows`() = forAll(
        Arb.list(Arb.int(1..240), 1..20).map { orders ->
            val rows = mutableListOf<RawStopRow>()
            orders.forEachIndexed { index, order ->
                rows += RawStopRow(order, "站点-$index-$order")
                if (index % 2 == 0) rows += RawStopRow(order, "重复-$index")
            }
            rows += RawStopRow(null, "坏序号")
            rows += RawStopRow(0, "零序号")
            rows += RawStopRow(-7, "负序号")
            rows += RawStopRow(orders.first(), "   ")
            rows.shuffled(kotlin.random.Random(orders.fold(11) { acc, value -> acc * 31 + value }))
        },
    ) { rows ->
        val stations = JSONArray()
        rows.forEach { row ->
            stations.put(JSONObject().put("order", row.order ?: "oops").put("sn", row.name))
        }
        val raw = JSONObject().put(
            "jsonr",
            JSONObject().put("status", "00").put("data", JSONObject().put("stations", stations)),
        ).toString()

        val expected = rows
            .filter { it.order != null && it.order > 0 && it.name.trim().isNotEmpty() }
            .distinctBy { it.order }
            .sortedBy { it.order }
            .map { BusStop(it.order!!, it.name.trim()) }

        val actual = BusParser.stops(raw)
        assertEquals(expected, actual)
        assertEquals(actual.map { it.order }.sorted(), actual.map { it.order })
        assertEquals(actual.map { it.order }.distinct().size, actual.size)
        assertTrue(actual.all { it.order > 0 && it.name.isNotBlank() })
    }

    // Bug: nearby-line lookup could select another station's group or repeat a line direction.
    @Test
    fun `station lines select exactly the requested station and keep only first valid line ids`() = forAll(
        Arb.int(1..9_999),
        Arb.list(Arb.int(1..80), 1..10),
    ) { stationNumber, ids ->
        val rows = mutableListOf<RawLineRow>()
        ids.forEachIndexed { index, id ->
            rows += RawLineRow(" L$id ", "线路-$index-$id", index)
            if (index % 2 == 0) rows += RawLineRow("L$id", "重复-$index", index + 100)
        }
        rows += RawLineRow("", "坏线路", 900)
        rows += RawLineRow("L-${ids.first()}", "   ", 901)

        val targetId = "S-$stationNumber"
        val targetLines = JSONArray()
        rows.forEach { row -> targetLines.put(JSONObject().put("line", row.toJson())) }
        targetLines.put(JSONObject().put("not-a-line", true))

        val otherGroup = JSONObject()
            .put("sId", "S-$stationNumber-other")
            .put(
                "lines",
                JSONArray().put(
                    JSONObject().put(
                        "line",
                        JSONObject().put("lineId", "X-other").put("name", "别的站线路"),
                    ),
                ),
            )
        val targetGroup = JSONObject().put("sId", targetId).put("lines", targetLines)
        val raw = JSONObject().put(
            "jsonr",
            JSONObject().put("status", "00").put(
                "data",
                JSONObject().put("nearLines", JSONArray().put(otherGroup).put(targetGroup)),
            ),
        ).toString()

        val expected = rows
            .filter { it.id.trim().isNotEmpty() && it.name.trim().isNotEmpty() }
            .distinctBy { it.id.trim() }
            .map { it.toExpectedLine() }

        val actual = BusParser.stationLines(raw, targetId)
        assertEquals(expected, actual)
        assertEquals(actual.map { it.id }.distinct().size, actual.size)
        assertTrue(actual.none { it.id == "X-other" })
        assertTrue(BusParser.stationLines(raw, "S-missing-$stationNumber").isEmpty())
    }

    // Bug: official place search repeated the same station/line rows and admitted empty ids.
    @Test
    fun `place search keeps first valid unique station and line entries`() = forAll(
        Arb.int(1..9_999),
        Arb.list(Arb.int(1..60), 1..8),
    ) { tag, ids ->
        val lineRows = mutableListOf<RawLineRow>()
        val stationRows = mutableListOf<RawStationRow>()
        ids.forEachIndexed { index, id ->
            lineRows += RawLineRow(" L$id ", "搜索线路-$index-$id", index)
            stationRows += RawStationRow(" ST-$id ", "搜索站点-$index-$id")
            if (index % 2 == 0) {
                lineRows += RawLineRow("L$id", "重复线路-$index", index + 50)
                stationRows += RawStationRow("ST-$id", "重复站点-$index")
            }
        }
        lineRows += RawLineRow("", "坏线路", 800)
        lineRows += RawLineRow("L-bad", "   ", 801)
        stationRows += RawStationRow("", "坏站点")
        stationRows += RawStationRow("ST-bad", " ")

        val linesJson = JSONArray()
        lineRows.forEach { row -> linesJson.put(row.toJson()) }
        val stationsJson = JSONArray()
        stationRows.forEach { row ->
            stationsJson.put(JSONObject().put("sId", row.id).put("sn", row.name))
        }
        val result = JSONObject().put("lines", linesJson).put("stations", stationsJson)
        val raw = JSONObject().put(
            "jsonr",
            JSONObject().put("status", "00").put(
                "data",
                JSONObject().put("result", result).put("trace", "search-$tag"),
            ),
        ).toString()

        val expectedLines = lineRows
            .filter { it.id.trim().isNotEmpty() && it.name.trim().isNotEmpty() }
            .distinctBy { it.id.trim() }
            .map { it.toExpectedLine() }
        val expectedStations = stationRows
            .filter { it.id.trim().isNotEmpty() && it.name.trim().isNotEmpty() }
            .distinctBy { it.id.trim() }
            .map { BusStation(it.id.trim(), it.name.trim()) }

        val actual = BusParser.placeSearch(raw)
        assertEquals(expectedLines, actual.lines)
        assertEquals(expectedStations, actual.stations)
        assertEquals(actual.lines.map { it.id }.distinct().size, actual.lines.size)
        assertEquals(actual.stations.map { it.id }.distinct().size, actual.stations.size)
        assertTrue(actual.lines.all { it.id.isNotBlank() && it.name.isNotBlank() })
        assertTrue(actual.stations.all { it.id.isNotBlank() && it.name.isNotBlank() })
    }

    // Bug: a late route/station-line response from the old city overwrote the newly selected city.
    @Test
    fun `late bus responses from an old city cannot repopulate stops or station lines`() = forAll(
        staleStopsArb,
        staleLinesArb,
    ) { staleStops, staleLines ->
        assertTrue(staleStops.isNotEmpty())
        assertTrue(staleLines.isNotEmpty())
        runOnTestMain {
            val stopsGate = CompletableDeferred<Unit>()
            val stationGate = CompletableDeferred<Unit>()
            val cityA = BusCity("258", "旧城市")
            val cityB = BusCity("027", "新城市")
            val gateway = GatedBusGateway(cityA, cityB, stopsGate, stationGate, staleStops, staleLines)
            val vm = BusQueryViewModel(
                SavedStateHandle(mapOf("bus_city_id" to cityA.id)),
                gateway,
            )
            advanceUntilIdle()
            assertEquals(cityA.id, vm.state.value.city?.id)

            vm.selectLine(vm.state.value.lines.single())
            advanceUntilIdle()
            vm.selectStation(BusStation("old-station", "旧站点"))
            advanceUntilIdle()
            assertEquals("old-line", vm.state.value.selectedLine?.id)
            assertEquals("old-station", vm.state.value.selectedStation?.id)
            assertTrue(vm.state.value.stopsLoading)
            assertTrue(vm.state.value.stationLinesLoading)

            vm.selectCity(cityB)
            advanceUntilIdle()
            assertEquals(cityB.id, vm.state.value.city?.id)
            assertEquals(listOf("new-line"), vm.state.value.lines.map { it.id })
            assertNull(vm.state.value.selectedLine)
            assertNull(vm.state.value.selectedStation)
            assertTrue(vm.state.value.stops.isEmpty())
            assertTrue(vm.state.value.stationLines.isEmpty())
            assertFalse(vm.state.value.stopsLoading)
            assertFalse(vm.state.value.stationLinesLoading)

            stopsGate.complete(Unit)
            stationGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(cityB.id, vm.state.value.city?.id)
            assertEquals(listOf("new-line"), vm.state.value.lines.map { it.id })
            assertNull(vm.state.value.selectedLine)
            assertNull(vm.state.value.selectedStation)
            assertTrue(vm.state.value.stops.isEmpty())
            assertTrue(vm.state.value.stationLines.isEmpty())
            assertFalse(vm.state.value.stopsLoading)
            assertFalse(vm.state.value.stationLinesLoading)
            vm.viewModelScope.cancel()
        }
    }

    // Bug: an echo could be guessed onto the wrong failed/concurrent local bubble or be duplicated.
    @Test
    fun `chat echo reconciles only one unambiguous sending bubble and merge is idempotent`() = forAll(
        Arb.list(Arb.int(0..4), 1..5).map { values -> values.map { "收到-$it" } },
        Arb.list(Arb.int(0..11), 1..8),
        Arb.int(0..99_999),
    ) { texts, statusCodes, selector ->
        val userId = "u_me"
        val existing = statusCodes.mapIndexed { index, code ->
            val delivery = when (code % 3) {
                0 -> ChatDelivery.Sending
                1 -> ChatDelivery.Failed
                else -> ChatDelivery.Sent
            }
            val outgoing = code % 4 != 0
            ChatUiMessage(
                clientId = "c_$index",
                serverId = if (delivery == ChatDelivery.Sent) 50L + index else null,
                senderId = if (outgoing) userId else "u_other",
                senderName = if (outgoing) "我" else "对方",
                text = texts[index % texts.size],
                sentAt = 1_000L + index,
                outgoing = outgoing,
                delivery = delivery,
            )
        }
        val incoming = ChatMessage(
            id = 100_000L + selector,
            senderId = if (selector % 2 == 0) userId else "u_other",
            senderName = if (selector % 2 == 0) "我" else "对方",
            text = texts[selector % texts.size],
            sentAt = 5_000L + (selector % 200),
        )

        val candidates = existing.withIndex().filter { indexed ->
            incoming.senderId == userId &&
                indexed.value.serverId == null &&
                indexed.value.outgoing &&
                indexed.value.text == incoming.text &&
                indexed.value.delivery == ChatDelivery.Sending
        }
        val merged = mergeChatMessages(existing, listOf(incoming), userId)

        assertEquals(merged.map { it.sentAt }.sorted(), merged.map { it.sentAt })
        assertEquals(1, merged.count { it.serverId == incoming.id })
        val expectedPending = existing.count { it.serverId == null } - if (candidates.size == 1) 1 else 0
        assertEquals(expectedPending, merged.count { it.serverId == null })
        assertEquals(if (candidates.size == 1) existing.size else existing.size + 1, merged.size)

        val failedBefore = existing.filter { it.delivery == ChatDelivery.Failed }
        failedBefore.forEach { failed ->
            assertEquals(failed, merged.single { it.clientId == failed.clientId })
        }

        if (candidates.size == 1) {
            val claimed = merged.single { it.serverId == incoming.id }
            assertEquals(existing[candidates.single().index].clientId, claimed.clientId)
            assertEquals(ChatDelivery.Sent, claimed.delivery)
            assertEquals(userId, claimed.senderId)
        } else {
            assertTrue(merged.any { it.clientId == "srv-${incoming.id}" })
            existing.forEach { previous -> assertTrue(previous in merged) }
        }

        val mergedTwice = mergeChatMessages(merged, listOf(incoming, incoming), userId)
        assertEquals(merged, mergedTwice)
    }

    // Bug: a failed send could look delivered, and retrying created a different idempotency key.
    @Test
    fun `chat send failure stays failed and retry reuses the same client id`() = forAll(
        Arb.int(1..9_999),
        Arb.int(100..999),
        Arb.int(1..9),
    ) { seed, errorCode, serverIdSeed ->
        runOnTestMain {
            val session = ChatSession("token-$seed", "u_$seed", "同学$seed")
            val gateway = ScriptedChatGateway(session)
            val attempts = mutableListOf<Triple<String, String, String?>>()
            val errorMessage = "连接失败-$errorCode"
            val serverId = 70_000L + serverIdSeed
            gateway.sendHandler = { text, clientId, expectedToken ->
                attempts += Triple(text, clientId, expectedToken)
                if (attempts.size == 1) throw ChatException(errorMessage)
                ChatMessage(
                    id = serverId,
                    senderId = session.userId,
                    senderName = session.nickname,
                    text = text,
                    sentAt = 9_000L + serverIdSeed,
                )
            }
            val vm = ChatViewModel(gateway)
            vm.onInputChange("  消息-$seed  ")
            vm.sendMessage()
            advanceUntilIdle()

            val failed = vm.state.value.messages.single()
            assertEquals(ChatDelivery.Failed, failed.delivery)
            assertNull(failed.serverId)
            assertEquals("消息-$seed", failed.text)
            assertEquals(errorMessage, vm.state.value.sendError)
            assertFalse(vm.state.value.authExpired)

            vm.retryMessage(failed.clientId)
            advanceUntilIdle()

            val sent = vm.state.value.messages.single()
            assertEquals(ChatDelivery.Sent, sent.delivery)
            assertEquals(serverId, sent.serverId)
            assertEquals(failed.clientId, sent.clientId)
            assertEquals("消息-$seed", sent.text)
            assertNull(vm.state.value.sendError)
            assertEquals(2, attempts.size)
            assertEquals(attempts[0], attempts[1])
            assertEquals(session.token, attempts[0].third)
            vm.viewModelScope.cancel()
        }
    }

    // Bug: a stale send failure after re-enabling chat expired or mutated the new account.
    @Test
    fun `stale chat send failure adopts the new session and never exposes old messages`() = forAll(
        Arb.int(1..9_999),
        Arb.list(Arb.int(1..50), 1..4),
    ) { variant, rawIds ->
        runOnTestMain {
            val oldSession = ChatSession("old-token-$variant", "u_old_$variant", "旧同学")
            val newSession = ChatSession("new-token-$variant", "u_new_$variant", "新同学")
            val incoming = rawIds.distinct().mapIndexed { index, id ->
                ChatMessage(
                    id = 500L + id,
                    senderId = "u_peer_${variant % 7}_$index",
                    senderName = "朋友$index",
                    text = "新消息-$variant-$id",
                    sentAt = 800L + index * 10L,
                )
            }
            val page = ChatMessagesPage(
                messages = incoming,
                online = 1 + rawIds.size % 4,
                serverTime = 2_000L + variant,
            )
            val gateway = ScriptedChatGateway(oldSession)
            gateway.listHandler = { _, _, token ->
                when (token) {
                    oldSession.token -> ChatMessagesPage(serverTime = 100L)
                    newSession.token -> page
                    else -> throw ChatException("unexpected token")
                }
            }
            val sendStarted = CompletableDeferred<Unit>()
            val releaseSend = CompletableDeferred<Unit>()
            gateway.sendHandler = { _, _, token ->
                if (token == oldSession.token) {
                    sendStarted.complete(Unit)
                    releaseSend.await()
                    throw ChatStaleSessionException()
                }
                throw ChatException("unexpected send token")
            }

            val vm = ChatViewModel(gateway)
            vm.startPolling()
            runCurrent()
            assertTrue(vm.state.value.messages.isEmpty())

            vm.onInputChange("旧请求-$variant")
            vm.sendMessage()
            runCurrent()
            assertTrue(sendStarted.isCompleted)
            assertEquals(ChatDelivery.Sending, vm.state.value.messages.single().delivery)

            gateway.current = newSession
            releaseSend.complete(Unit)
            runCurrent()

            assertEquals(newSession.userId, vm.state.value.userId)
            assertEquals(newSession.nickname, vm.state.value.nickname)
            assertFalse(vm.state.value.authExpired)
            assertNull(vm.state.value.loadError)
            assertNull(vm.state.value.sendError)
            assertTrue(vm.state.value.messages.isEmpty())

            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(incoming.map { it.id }, vm.state.value.messages.map { it.serverId })
            assertEquals(incoming.map { it.text }, vm.state.value.messages.map { it.text })
            assertTrue(vm.state.value.messages.none { it.outgoing })
            assertEquals(page.online, vm.state.value.online)
            assertFalse(vm.state.value.authExpired)
            assertEquals(newSession.userId, vm.state.value.userId)
            vm.stopPolling()
            vm.viewModelScope.cancel()
        }
    }

    // Bug: cached parcels/accounts requiring re-login were still serialized into the widget snapshot.
    @Test
    fun `parcel widget snapshot keeps only usable accounts and derives counts from the same items`() = forAll(
        Arb.list(Arb.int(0..11), 4..4),
        Arb.list(Arb.int(0..999), 0..24),
        Arb.long(1_000_000L, 9_000_000L),
    ) { flags, rawItems, nowMs ->
        val lastRefreshAt = if (flags[0] % 2 == 0) null else nowMs - (flags.sum() * 37L % 5_000L) - 1L
        val fetchedAt = lastRefreshAt ?: nowMs
        val base = defaultPlatformStates()
        val platforms = Platform.entries.associateWith { platform ->
            val flag = flags[platform.ordinal]
            base.getValue(platform).copy(
                loggedIn = flag % 3 != 0,
                needRelogin = flag % 4 == 0,
                // 新契约按平台自己的抓取时间判断取件码是否新鲜；可展示账号视为刚成功同步。
                updatedAt = fetchedAt.takeIf { flag % 3 != 0 && flag % 4 != 0 },
            )
        }
        val items = rawItems.mapIndexed { index, value ->
            ExpressItem(
                id = "item-$index",
                platform = Platform.entries[value % Platform.entries.size],
                station = " 驿站-$index-${value % 17} ",
                pickupCode = when {
                    value % 4 == 0 -> " 取-$index-${value % 991} "
                    value % 4 == 1 -> "   "
                    else -> null
                },
                status = ExpressStatus.entries[(value / 3) % ExpressStatus.entries.size],
            )
        }
        val state = ParcelUiState(
            initialized = true,
            platforms = platforms,
            allItems = items,
            lastRefreshAt = lastRefreshAt,
        )

        val actual = ParcelWidgetSnapshots.build(state, nowMs)
        assertNotNull(actual)
        if (platforms.values.none { it.loggedIn }) {
            assertEquals(ParcelWidgetSnapshot(updatedAtMs = nowMs), actual)
            return@forAll
        }

        val usablePlatforms = platforms.values
            .filter { it.loggedIn && !it.needRelogin }
            .map { it.platform }
            .toSet()
        val usableItems = items.filter { it.platform in usablePlatforms }
        val waiting = usableItems.filter { it.status == ExpressStatus.WAIT_PICKUP }
        val transit = usableItems.filter {
            it.status == ExpressStatus.IN_TRANSIT || it.status == ExpressStatus.UNKNOWN
        }
        // 有效平台的等待/在途项都保有各自平台的同步时间；先待取、再在途，最多展示三条。
        val primary = (waiting + transit).take(3)
        val needsAttention = platforms.values.any { it.loggedIn && it.needRelogin }
        val expected = ParcelWidgetSnapshot(
            // 全局时间只代表最近一次真实同步，不因其它账号需重新登录而被伪造成“刚刚更新”。
            updatedAtMs = lastRefreshAt ?: nowMs,
            waitingCount = waiting.size,
            transitCount = transit.size,
            items = primary.map { item ->
                ParcelWidgetItem(
                    platformLabel = item.platform.label,
                    station = item.station.trim(),
                    pickupCode = item.pickupCode?.trim()?.takeIf { it.isNotEmpty() },
                    inTransit = item.status != ExpressStatus.WAIT_PICKUP,
                    updatedAtMs = fetchedAt,
                )
            },
            needsAttention = needsAttention,
        )
        assertEquals(expected, actual)
        val usableLabels = usablePlatforms.map { it.label }.toSet()
        assertTrue(actual!!.items.all { it.platformLabel in usableLabels })
        assertEquals(usableItems.count { it.status == ExpressStatus.WAIT_PICKUP }, actual.waitingCount)
        assertEquals(
            usableItems.count { it.status == ExpressStatus.IN_TRANSIT || it.status == ExpressStatus.UNKNOWN },
            actual.transitCount,
        )
        assertTrue(actual.items.all { it.updatedAtMs == fetchedAt })
    }

    // Bug: an expired snapshot or a logged-out-only snapshot could still render a cached pickup code.
    @Test
    fun `parcel widget content hides sensitive codes after ttl or when re-login is required`() = forAll(
        Arb.long(-1_000L, 1_000_000L),
        Arb.long(-2_000L, 2L * WidgetContentFactory.PARCEL_SNAPSHOT_TTL_MS + 2_000L),
        Arb.list(Arb.int(0..99_999), 1..3),
    ) { updatedAt, delta, rawCodes ->
        val nowMs = updatedAt + delta
        val waitingCount = rawCodes.first() % 8 - 2
        val transitCount = (rawCodes.first() / 7) % 6
        val needsAttention = (rawCodes.first() / 31) % 2 == 0
        val codes = rawCodes.mapIndexed { index, value -> "SENSITIVE-CODE-$index-$value" }
        val snapshot = ParcelWidgetSnapshot(
            updatedAtMs = updatedAt,
            waitingCount = waitingCount,
            transitCount = transitCount,
            items = codes.mapIndexed { index, code ->
                ParcelWidgetItem("平台${index % 3}", "驿站", code, inTransit = index % 2 == 1)
            },
            needsAttention = needsAttention,
        )
        val content = WidgetContentFactory.parcel(snapshot, nowMs = nowMs)
        val rendered = listOf(content.title, content.meta, content.footer).joinToString("|")
        // 零/负时间戳、超前于当前时钟的不可信时间、以及超过 TTL 的旧数据均不得展示取件码。
        val expired = updatedAt <= 0L ||
            updatedAt > nowMs ||
            nowMs - updatedAt > WidgetContentFactory.PARCEL_SNAPSHOT_TTL_MS
        val safeWaiting = waitingCount.coerceAtLeast(0)
        val safeTransit = transitCount.coerceAtLeast(0)

        when {
            expired -> {
                assertEquals("快递信息待刷新", content.title)
                codes.forEach { code -> assertFalse(rendered.contains(code)) }
            }
            needsAttention && safeWaiting == 0 -> {
                assertEquals("快递账号需重新登录", content.title)
                codes.forEach { code -> assertFalse(rendered.contains(code)) }
            }
            else -> {
                val expectedTitle = when {
                    safeWaiting > 0 -> "$safeWaiting 件快递待取"
                    safeTransit > 0 -> "$safeTransit 件快递在路上"
                    else -> "暂无待取快递"
                }
                assertEquals(expectedTitle, content.title)
            }
        }
    }

    // Bug: just-now/minutes/hours/days boundaries and future timestamps were formatted inconsistently.
    @Test
    fun `relative age matches every time bucket and freshness never doubles its prefix`() = forAll(
        Arb.long(1_000_000_000_000L, 1_900_000_000_000L),
        Arb.long(-777_600_000L, 777_600_000L),
        Arb.int(0..2).map { index -> listOf("更新于 ", "最后同步 ", "")[index] },
    ) { updatedAt, signedDelta, prefix ->
        val nowMs = updatedAt + signedDelta
        val elapsed = (nowMs - updatedAt).coerceAtLeast(0L)
        val minutes = elapsed / 60_000L
        val expected = when {
            minutes < 1L -> "刚刚更新"
            minutes < 60L -> "$minutes 分钟前"
            minutes < 24L * 60L -> "${minutes / 60L} 小时前"
            else -> "${minutes / (24L * 60L)} 天前"
        }
        assertEquals(expected, RelativeTime.formatAge(updatedAt, nowMs))
        assertEquals(if (expected == "刚刚更新") expected else prefix + expected, RelativeTime.formatFreshness(updatedAt, nowMs, prefix))
        assertEquals("尚未同步", RelativeTime.formatAge(0L, nowMs))
        assertEquals("尚未同步", RelativeTime.formatAge(-1L, nowMs))
        assertEquals("尚未同步", RelativeTime.formatFreshness(0L, nowMs, prefix))
    }

    // Bug: an aligned minute returned zero delay and caused an empty refresh loop.
    @Test
    fun `minute boundary delay is positive and lands exactly on the next boundary`() = forAll(
        Arb.long(-1_000_000_000_000L, 1_000_000_000_000L),
    ) { nowMs ->
        val wait = RelativeTime.millisUntilNextMinute(nowMs)
        val remainder = Math.floorMod(nowMs, 60_000L)
        assertTrue(wait in 1L..60_000L)
        assertEquals(if (remainder == 0L) 60_000L else 60_000L - remainder, wait)
        assertEquals(0L, Math.floorMod(nowMs + wait, 60_000L))
        assertTrue(nowMs + wait > nowMs)
    }

    // Bug: foreground clock could emit mid-minute or wait a full minute when started mid-minute.
    @Test
    fun `minute ticker emits immediately then only at aligned virtual-clock boundaries`() = forAll(
        Arb.long(-1_000_000_000L, 1_000_000_000L),
        Arb.int(0..59_999),
    ) { baseEpoch, offset ->
        runOnTestMain {
            val startedAt = baseEpoch + offset
            val firstWait = RelativeTime.millisUntilNextMinute(startedAt)
            val emitted = mutableListOf<Long>()
            val job = launch {
                minuteTickerFlow { startedAt + testScheduler.currentTime }
                    .take(3)
                    .collect { emitted += it }
            }
            runCurrent()
            assertEquals(listOf(startedAt), emitted)

            advanceTimeBy(firstWait - 1L)
            runCurrent()
            assertEquals(listOf(startedAt), emitted)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(startedAt, startedAt + firstWait), emitted)

            advanceTimeBy(59_999L)
            runCurrent()
            assertEquals(2, emitted.size)

            advanceTimeBy(1L)
            runCurrent()
            job.join()
            assertEquals(
                listOf(startedAt, startedAt + firstWait, startedAt + firstWait + 60_000L),
                emitted,
            )
            assertEquals(0L, Math.floorMod(emitted.last(), 60_000L))
        }
    }

    // Bug: saving/opening a sparse week set expanded gaps; parity ranges lost their full display bound.
    @Test
    fun `weeks spec round-trips sparse and parity sets without expanding gaps`() = forAll(
        Arb.list(Arb.int(1..30), 0..20),
        Arb.int(1..40),
    ) { rawWeeks, totalWeeks ->
        val weeks = rawWeeks.toSet()
        val normalized = WeeksSpec.normalize(weeks)
        val expected = if (normalized.isEmpty()) {
            (1..totalWeeks.coerceIn(1, WeeksSpec.MAX_WEEK)).toSet()
        } else {
            normalized
        }
        val spec = WeeksSpec.from(weeks, totalWeeks)
        assertEquals(expected, spec.weeks())
        assertEquals(spec, WeeksSpec.from(spec.weeks(), totalWeeks))
    }

    // Bug: UTC/device-zone conversions shifted campus classes, and horizon boundaries could show past classes.
    @Test
    fun `schedule snapshot and widget keep campus wall clock across device timezones`() = forAll(
        Arb.long(
            Instant.parse("2026-09-06T00:00:00Z").toEpochMilli(),
            Instant.parse("2026-09-06T15:59:59.999Z").toEpochMilli(),
        ),
        Arb.int(0..3),
    ) { nowMs, zoneIndex ->
        val deviceZone = listOf(
            ZoneId.of("UTC"),
            ZoneId.of("America/Los_Angeles"),
            ZoneId.of("Europe/London"),
            ZoneId.of("Pacific/Kiritimati"),
        )[zoneIndex]
        val campus = CampusTime.ZONE
        val semester = Semester(
            id = 1,
            name = "2026 秋季学期",
            term = 1,
            startDate = "2026-09-07",
            totalWeeks = 18,
            isActive = true,
        )
        val course = Course(
            id = 7,
            name = "高等数学",
            room = "教学楼 A203",
            day = 1,
            sections = listOf(1, 2),
            weeks = (1..16).toSet(),
            semesterId = 1,
        )
        val snapshot = ScheduleSnapshotBuilder.build(
            semester = semester,
            courses = listOf(course),
            timeTables = listOf(ScheduleDefaults.defaultTimeTable()),
            now = Instant.ofEpochMilli(nowMs).atZone(deviceZone),
            horizonDays = 1,
        )
        val expectedStart = ZonedDateTime.of(2026, 9, 7, 8, 15, 0, 0, campus)
            .toInstant().toEpochMilli()
        val expectedEnd = ZonedDateTime.of(2026, 9, 7, 9, 55, 0, 0, campus)
            .toInstant().toEpochMilli()

        assertEquals(nowMs, snapshot.updatedAtMs)
        assertEquals(1, snapshot.sessions.size)
        val session = snapshot.sessions.single()
        assertEquals(expectedStart, session.startEpochMs)
        assertEquals(expectedEnd, session.endEpochMs)
        assertEquals("1-2", session.sectionLabel)
        assertTrue(snapshot.sessions.all { it.startEpochMs > nowMs })
        assertEquals(snapshot.sessions.map { it.startEpochMs }.sorted(), snapshot.sessions.map { it.startEpochMs })

        val content = WidgetContentFactory.schedule(snapshot, nowMs = nowMs)
        assertEquals("下一节 · 明天", content.kicker)
        assertEquals("高等数学", content.title)
        assertEquals("08:15–09:55 · 教学楼 A203", content.meta)
        assertTrue(content.footer.contains("2026 秋季学期"))
        assertTrue(content.footer.contains("第1学期"))
    }

    // Bug: `startMinutes * 31 + courseId` request codes collided and replaced another class reminder.
    @Test
    fun `class reminders get distinct request codes and retain exactly all future valid sessions`() = forAll(
        Arb.long(1_700_000_000_000L, 1_800_000_000_000L),
        Arb.int(0..120),
        Arb.list(Arb.int(0..300), 0..30),
    ) { nowMs, leadMinutes, rawValues ->
        val leadMs = leadMinutes * 60_000L
        val generated = rawValues.mapIndexed { index, value ->
            val start = nowMs + ((value % 301).toLong() - 60L) * 60_000L
            val durationMinutes = when (value % 5) {
                0 -> -5L
                1 -> 0L
                2 -> 15L
                3 -> 30L
                else -> 45L
            }
            ClassWidgetSession(
                courseId = (value % 6).toLong(),
                courseName = "课程-${value % 4}-$index",
                room = "教室-${value % 3}",
                startEpochMs = start,
                endEpochMs = start + durationMinutes * 60_000L,
                sectionLabel = "1-2",
            )
        }
        // These two satisfy the old formula's collision: (5 extra minutes * 31) == 255 - 100.
        val collisionBase = nowMs + leadMs + 30L * 60_000L
        val collisionPair = listOf(
            ClassWidgetSession(
                courseId = 255,
                courseName = "碰撞课程A",
                room = "A-101",
                startEpochMs = collisionBase,
                endEpochMs = collisionBase + 45L * 60_000L,
                sectionLabel = "1-2",
            ),
            ClassWidgetSession(
                courseId = 100,
                courseName = "碰撞课程B",
                room = "B-202",
                startEpochMs = collisionBase + 5L * 60_000L,
                endEpochMs = collisionBase + 50L * 60_000L,
                sectionLabel = "3-4",
            ),
        )
        val sessions = generated + collisionPair
        val planned = ClassReminderPlanner.plan(sessions, nowMs, leadMs)
        val plannedAgain = ClassReminderPlanner.plan(sessions.reversed(), nowMs, leadMs)
        val expected = sessions
            .filter { it.startEpochMs > nowMs && it.endEpochMs > it.startEpochMs }
            .filter { it.startEpochMs - leadMs > nowMs }
            .sortedWith(
                compareBy<ClassWidgetSession> { it.startEpochMs }
                    .thenBy { it.courseId }
                    .thenBy { it.endEpochMs }
                    .thenBy { it.courseName }
                    .thenBy { it.room }
                    .thenBy { it.sectionLabel },
            )

        assertEquals(planned, plannedAgain)
        assertEquals(expected.size, planned.size)
        assertEquals(expected.groupingBy { it }.eachCount(), planned.map { it.session }.groupingBy { it }.eachCount())
        assertEquals(planned.size, planned.map { it.requestCode }.toSet().size)
        assertTrue(
            planned.all { reminder ->
                reminder.triggerAtMs == reminder.session.startEpochMs - leadMs &&
                    reminder.triggerAtMs > nowMs &&
                    reminder.session.endEpochMs > reminder.session.startEpochMs
            },
        )
        assertTrue(planned.zipWithNext().all { (a, b) -> a.triggerAtMs <= b.triggerAtMs })
    }

    // Bug: one failed message slice erased cached messages or made unread counts disagree with data.
    @Test
    fun `message center partial refresh preserves failed slices and unread count tracks current messages`() = forAll(
        Arb.list(Arb.int(0..31), 0..8),
        Arb.list(Arb.int(0..31), 0..8),
        Arb.int(0..7),
    ) { previousRaw, nextRaw, successMask ->
        fun oldMessages() = previousRaw.mapIndexed { index, value ->
            PortalMessageItem(id = "old-m-$index", title = "旧消息-$value", isRead = value % 2 == 0)
        }
        fun oldTodos() = previousRaw.reversed().mapIndexed { index, value ->
            UnifiedTodoItem(id = "old-t-$index", title = "旧待办-$value", isRead = value % 3 == 0)
        }
        val previous = MessageCenterSnapshot(
            messages = oldMessages(),
            todos = oldTodos(),
            affairCounts = AffairCounts(
                todo = previousRaw.getOrNull(0),
                apply = previousRaw.getOrNull(1),
                done = previousRaw.getOrNull(2),
            ),
        )
        val newMessages = nextRaw.mapIndexed { index, value ->
            PortalMessageItem(id = "new-m-$index", title = "新消息-$value", isRead = value % 2 == 1)
        }
        val newTodos = nextRaw.reversed().mapIndexed { index, value ->
            UnifiedTodoItem(id = "new-t-$index", title = "新待办-$value", isRead = value % 3 == 1)
        }
        val newCounts = AffairCounts(
            todo = nextRaw.getOrNull(0),
            apply = nextRaw.getOrNull(1),
            done = nextRaw.getOrNull(2),
        )
        val messagesResult: Result<List<PortalMessageItem>> =
            if ((successMask and 1) != 0) Result.success(newMessages)
            else Result.failure(AppError.Network("消息接口失败-$successMask"))
        val todosResult: Result<List<UnifiedTodoItem>> =
            if ((successMask and 2) != 0) Result.success(newTodos)
            else Result.failure(AppError.Network("待办接口失败-$successMask"))
        val countsResult: Result<AffairCounts> =
            if ((successMask and 4) != 0) Result.success(newCounts)
            else Result.failure(AppError.Network("计数接口失败-$successMask"))

        val merged = MessageCenterRefreshPolicy.merge(
            previous,
            messagesResult,
            todosResult,
            countsResult,
        )
        if (successMask == 0) {
            assertNull(merged.snapshot)
            assertNotNull(merged.messagesError)
            assertNotNull(merged.todosError)
            assertNotNull(merged.countsError)
        } else {
            val snapshot = merged.snapshot
            assertNotNull(snapshot)
            val actual = snapshot!!
            assertEquals(
                if ((successMask and 1) != 0) newMessages else previous.messages,
                actual.messages,
            )
            assertEquals(
                if ((successMask and 2) != 0) newTodos else previous.todos,
                actual.todos,
            )
            assertEquals(
                if ((successMask and 4) != 0) newCounts else previous.affairCounts,
                actual.affairCounts,
            )
            assertEquals(actual.messages.count { !it.isRead }, actual.unreadCount)
            assertEquals((successMask and 1) == 0, merged.messagesError != null)
            assertEquals((successMask and 2) == 0, merged.todosError != null)
            assertEquals((successMask and 4) == 0, merged.countsError != null)
        }
    }

    // Bug: week/date calculations drifted across start-day weekdays or admitted out-of-term dates.
    @Test
    fun `teaching weeks and dates are consecutive and bounded at both semester edges`() = forAll(
        Arb.int(0..3_650),
        Arb.int(1..30),
        Arb.int(1..30),
    ) { startOffsetDays, totalWeeks, rawWeek ->
        val start = LocalDate.of(2026, 1, 1).plusDays(startOffsetDays.toLong())
        val semester = Semester(
            id = startOffsetDays.toLong(),
            name = "属性学期-$startOffsetDays",
            startDate = start.toString(),
            totalWeeks = totalWeeks,
        )
        val week = (rawWeek - 1) % totalWeeks + 1
        val dates = WeekCalculator.datesOfWeek(semester, week)
        assertEquals(7, dates.size)
        assertEquals(1, dates.first().dayOfWeek.value)
        assertEquals(7, dates.last().dayOfWeek.value)
        assertTrue(dates.zipWithNext().all { (a, b) -> b == a.plusDays(1) })
        assertEquals(dates, (1..7).map { day -> WeekCalculator.dateOf(semester, week, day) })
        assertTrue(dates.all { date -> WeekCalculator.weekOf(semester, date) == week })
        assertNull(WeekCalculator.dateOf(semester, week, 0))
        assertNull(WeekCalculator.dateOf(semester, week, 8))
        val firstWeekDates = WeekCalculator.datesOfWeek(semester, 1)
        val lastWeekDates = WeekCalculator.datesOfWeek(semester, totalWeeks)
        assertEquals(0, WeekCalculator.weekOf(semester, firstWeekDates.first().minusDays(1)))
        assertEquals(0, WeekCalculator.weekOf(semester, lastWeekDates.last().plusDays(1)))
        assertEquals(1, WeekCalculator.weekOf(semester, firstWeekDates.first()))
        assertEquals(totalWeeks, WeekCalculator.weekOf(semester, lastWeekDates.last()))
    }
}
