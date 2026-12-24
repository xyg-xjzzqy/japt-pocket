package com.japt.pocket.v2.data.train

import com.japt.pocket.v2.domain.traffic.TrainStation
import com.japt.pocket.v2.domain.traffic.TrainSeat
import com.japt.pocket.v2.domain.traffic.TrainTicket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainTicketParserTest {

    private val jian = TrainStation("吉安", "VAG", "jian", "ja")
    private val jianxi = TrainStation("吉安西", "JIG", "jianxi", "jax")
    private val beijing = TrainStation("北京", "BJP", "beijing", "bj")
    private val beijingSouth = TrainStation("北京南", "VNP", "beijingnan", "bjn")

    @Test
    fun parseInitQueryPath_acceptsCurrentDynamicEndpointOnly() {
        assertEquals(
            "leftTicket/queryG",
            TrainTicketParser.parseInitQueryPath("""<script>var CLeftTicketUrl = 'leftTicket/queryG';</script>"""),
        )
        assertEquals(
            "leftTicket/queryZ9",
            TrainTicketParser.parseInitQueryPath("""var CLeftTicketUrl="/otn/leftTicket/queryZ9";"""),
        )
        assertNull(TrainTicketParser.parseInitQueryPath("""var CLeftTicketUrl='https://evil.test/query';"""))
        assertNull(TrainTicketParser.parseInitQueryPath("""var CLeftTicketUrl='//evil.test/query';"""))
        assertNull(TrainTicketParser.parseInitQueryPath("""var CLeftTicketUrl='leftTicket/queryG?x=1';"""))
        assertNull(TrainTicketParser.parseInitQueryPath("plain html"))
    }

    @Test
    fun parseStationIndex_handlesBomCrLfInvalidRowsAndDuplicateCodes() {
        val raw = "\uFEFF# comment\r\n吉安\tvag\tJian\tJA\r\n" +
            "broken line\r\n" +
            "\tVXX\tempty\tempty\r\n" +
            "吉安西\tJIG\tjianxi\tjax\r\n" +
            "重复站\tVAG\tdup\tdup\r\n"
        val stations = TrainTicketParser.parseStationIndex(raw)

        assertEquals(listOf("吉安", "吉安西"), stations.map { it.name })
        assertEquals("VAG", stations.first().telecode)
        assertEquals("jian", stations.first().pinyin)
        assertEquals("jax", stations.last().shortPinyin)
    }

    @Test
    fun parseStationScript_matchesOfficialStationNameJsShape() {
        val raw = "var station_names ='@ja|吉安|VAG|jian|ja|江西|0@jax|吉安西|JIG|jianxi|jax|江西|0';"
        val stations = TrainTicketParser.parseStationScript(raw)

        assertEquals(listOf(jian, jianxi), stations)
    }

    @Test
    fun filterStations_matchesNamePinyinShortPinyinAndTelecode() {
        val stations = listOf(beijing, beijingSouth, jian, jianxi)

        assertEquals(listOf(jianxi), TrainTicketParser.filterStations(stations, "jax"))
        assertEquals(listOf(jianxi), TrainTicketParser.filterStations(stations, "  JIG "))
        assertEquals(listOf(jian, jianxi), TrainTicketParser.filterStations(stations, "吉安"))
        assertEquals(listOf(beijing, beijingSouth), TrainTicketParser.filterStations(stations, "bj"))
        assertEquals(stations, TrainTicketParser.filterStations(stations, "   "))
        assertTrue(TrainTicketParser.filterStations(stations, "不存在").isEmpty())
    }

    @Test
    fun parseTickets_readsTimesSeatsStationFallbackAndBookability() {
        val row = ticketRow(
            trainCode = "G3838",
            trainNo = "24000000G38380",
            depart = "11:03",
            arrive = "21:57",
            duration = "10:54",
            bookable = "Y",
            values = mapOf(
                1 to "预订",
                32 to "6",
                31 to "3",
                30 to "有",
                26 to "无",
                21 to "*",
                33 to "--",
            ),
        )
        val raw = """{"status":true,"data":{"map":{"BJP":"北京","BXP":"北京西"},"result":["$row","broken",42]}}"""

        val tickets = TrainTicketParser.parseTickets(
            raw,
            mapOf("JIG" to "吉安西", "GOG" to "赣州西"),
        )

        assertEquals(1, tickets.size)
        val ticket = tickets.single()
        assertEquals("G3838", ticket.trainCode)
        assertEquals("24000000G38380", ticket.trainNo)
        assertEquals("吉安西", ticket.fromStation)
        assertEquals("北京西", ticket.toStation)
        assertEquals("赣州西", ticket.startStation)
        assertEquals("北京西", ticket.endStation)
        assertEquals("11:03", ticket.departTime)
        assertEquals("21:57", ticket.arriveTime)
        assertEquals("10:54", ticket.duration)
        assertEquals(0, ticket.arriveDayOffset)
        assertTrue(ticket.bookable)
        assertEquals("预订", ticket.purchaseHint)
        assertEquals(listOf("商务座", "一等座", "二等座", "无座"), ticket.seats.map { it.label })
        assertEquals(listOf("6", "3", "有", "无"), ticket.seats.map { it.availability })
        assertTrue(ticket.seats[0].isAvailable)
        assertTrue(ticket.seats[2].isAvailable)
        assertFalse(ticket.seats[3].isAvailable)
    }

    @Test
    fun parseTickets_marksNextDayArrivalAndUsesResponseMapName() {
        val row = ticketRow(
            trainCode = "K123",
            depart = "23:45",
            arrive = "01:25",
            duration = "01:40",
            bookable = "N",
            values = mapOf(30 to "候补", 33 to ""),
        )
        val raw = """{"status":true,"data":{"map":{"VAG":"吉安","FTP":"北京丰台","GOG":"接口给出的站名"},"result":["$row"]}}"""

        val ticket = TrainTicketParser.parseTickets(raw, mapOf("BXP" to "北京西")).single()

        assertEquals("接口给出的站名", ticket.startStation)
        assertEquals("北京西", ticket.toStation)
        assertEquals(1, ticket.arriveDayOffset)
        assertFalse(ticket.bookable)
        assertEquals(listOf(TrainSeat("二等座", "候补")), ticket.seats)
        assertFalse(ticket.seats.single().isAvailable)
    }

    @Test
    fun parseTickets_validEmptyResultReturnsEmptyList() {
        val raw = """{"httpstatus":200,"status":true,"data":{"flag":"true","map":{},"result":[]}}"""
        assertTrue(TrainTicketParser.parseTickets(raw).isEmpty())
    }

    @Test
    fun parseTickets_rejectsNonEmptyResultWhenEveryRowIsMalformed() {
        val raw = """{"httpstatus":200,"status":true,"data":{"flag":"true","map":{},"result":["broken",42]}}"""

        assertThrows(TrainPayloadFormatException::class.java) {
            TrainTicketParser.parseTickets(raw)
        }
    }

    @Test
    fun parseTickets_keepsValidRowsWhenSiblingRowsAreMalformed() {
        val row = ticketRow(
            trainCode = "G1",
            depart = "08:00",
            arrive = "09:00",
            duration = "01:00",
            bookable = "Y",
        )
        val raw = """{"httpstatus":200,"status":true,"data":{"map":{},"result":["broken",${
            "\"$row\""
        }]}}"""

        assertEquals("G1", TrainTicketParser.parseTickets(raw).single().trainCode)
    }

    @Test
    fun parseTickets_rejectsBlankNonJsonFalseAndMissingPayloads() {
        val invalid = listOf(
            "",
            "<html>not json</html>",
            """{"status":false,"data":{"result":[]}}""",
            """{"status":true}""",
            """{"status":true,"data":{}}""",
            """{"status":true,"data":{"result":"oops"}}""",
        )
        invalid.forEach { raw ->
            assertThrows(TrainPayloadFormatException::class.java) {
                TrainTicketParser.parseTickets(raw)
            }
        }
    }

    @Test
    fun displayHelpers_formatDurationAndTrainTypes() {
        assertEquals("10小时54分", TrainTicketParser.formatTrainDuration("10:54"))
        assertEquals("2小时", TrainTicketParser.formatTrainDuration("02:00"))
        assertEquals("25分", TrainTicketParser.formatTrainDuration("00:25"))
        assertEquals("--", TrainTicketParser.formatTrainDuration(""))
        assertEquals("raw", TrainTicketParser.formatTrainDuration("raw"))
        assertEquals("高铁", TrainTicketParser.trainTypeLabel("G3838"))
        assertEquals("动车", TrainTicketParser.trainTypeLabel("d28"))
        assertEquals("直达", TrainTicketParser.trainTypeLabel("Z112"))
        assertEquals("普速", TrainTicketParser.trainTypeLabel("1454"))
        assertEquals("普速", TrainTicketParser.trainTypeLabel(""))
    }

    private fun ticketRow(
        trainCode: String,
        trainNo: String = "24000000${trainCode}0",
        depart: String,
        arrive: String,
        duration: String,
        bookable: String,
        values: Map<Int, String> = emptyMap(),
    ): String {
        val fields = MutableList(59) { "" }
        fields[2] = trainNo
        fields[3] = trainCode
        fields[4] = "GOG"
        fields[5] = "BXP"
        fields[6] = "JIG"
        fields[7] = "BXP"
        fields[8] = depart
        fields[9] = arrive
        fields[10] = duration
        fields[11] = bookable
        values.forEach { (index, value) -> fields[index] = value }
        return fields.joinToString("|")
    }
}
