package com.japt.pocket.v2.data.bus

import com.japt.pocket.v2.domain.traffic.BusCity
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusStation
import com.japt.pocket.v2.domain.traffic.BusStop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class BusParserTest {
    @Test
    fun cities_readsOfficialWrapperAndDropsInvalidDuplicates() {
        val raw = """{"jsonr":{"data":{"allRealtimeCity":[
          {"cityId":"258","cityName":"吉安","pinyin":"jian","hot":1},
          {"cityId":"258","cityName":"重复吉安"},
          {"cityId":"","cityName":"坏数据"},
          {"cityId":"027","cityName":"北京","pinyin":"beijing"}
        ]}}}"""

        val cities = BusParser.cities(raw)
        assertEquals(listOf("258", "027"), cities.map(BusCity::id))
        assertEquals("吉安", cities.first().name)
    }

    @Test
    fun cities_acceptsLegacyOkStatusAndIgnoresPlayfulErrmsg() {
        val raw = """{"data":{"allRealtimeCity":[
          {"cityId":"258","cityName":"吉安","pinyin":"jian","hot":1}
        ]},"status":"OK","errmsg":"接口昨天OK"}"""

        val cities = BusParser.cities(raw)
        assertEquals(listOf(BusCity("258", "吉安", "jian", hot = true)), cities)
    }

    @Test
    fun cities_rejectsLegacyNonSuccessStatus() {
        val error = assertThrows(BusQueryException::class.java) {
            BusParser.cities("""{"data":{"allRealtimeCity":[]},"status":"ERROR","errmsg":"服务维护中"}""")
        }
        assertEquals("公交服务：服务维护中", error.message)
    }

    @Test
    fun lines_parsesEnvelopeAndRouteFallbackFields() {
        val raw = """{"jsonr":{"data":{"allLines":{"all":[
          {"lineId":"L1","lineName":"1路","startStopName":"总站","endStopName":"火车站","firstTime":"06:00","lastTime":"21:00"},
          {"lineId":"L2","name":"2路","startSn":"东站","endSn":"西站"}
        ]}}}}"""

        val lines = BusParser.lines(raw)
        assertEquals(2, lines.size)
        assertEquals(BusLine("L1", "1路", "总站", "火车站", "06:00", "21:00"), lines.first())
        assertEquals("西站", lines.last().end)
    }

    @Test
    fun stopsSortsByStationOrderAndSkipsMalformedRows() {
        val raw = """{"jsonr":{"data":{"stations":[
          {"sId":"3","sn":"末站","order":3},
          {"sId":"1","sn":"始发站","order":1},
          {"sId":"bad","sn":"坏序号","order":"oops"},
          {"sId":"2","sn":"第二站","order":2}
        ]}}}"""
        val stops = BusParser.stops(raw)
        assertEquals(listOf(1, 2, 3), stops.map(BusStop::order))
        assertEquals(listOf("始发站", "第二站", "末站"), stops.map(BusStop::name))
    }

    @Test
    fun rejectsFailedServiceEnvelopeAndMalformedPayload() {
        assertThrows(BusQueryException::class.java) {
            BusParser.lines("""{"jsonr":{"status":false,"msg":"城市无效"}}""")
        }
        assertThrows(BusQueryException::class.java) { BusParser.cities("not json") }
    }

    @Test
    fun validEmptyLineResponseReturnsEmptyList() {
        assertTrue(BusParser.lines("""{"jsonr":{"data":{"allLines":{"all":[]}}}}""").isEmpty())
    }

    @Test
    fun placeSearchDecryptsStationsAndLinesWithDuplicateAndInvalidRowsRemoved() {
        val payload = """{"result":{
          "lines":[
            {"lineId":"796142183982","name":"1","startSn":"市公交总站（余家河）","endSn":"吉安西站","firstTime":"06:00","lastTime":"22:00"},
            {"lineId":"796142183982","name":"重复线路"},
            {"lineId":"","name":"坏线路"}
          ],
          "stations":[
            {"sId":"0796-103","sn":"人民广场","lat":27.115986,"lng":114.979466},
            {"sId":"0796-103","sn":"重复站点"},
            {"sId":"0796-200","sn":"井冈山大道","lat":27.115,"lng":114.98}
          ]
        }}"""
        val raw = """{"jsonr":{"status":"00","data":{"encryptResult":"${encryptSearch(payload)}"}}}"""

        val found = BusParser.placeSearch(raw)
        assertEquals(listOf("人民广场", "井冈山大道"), found.stations.map(BusStation::name))
        assertEquals(27.115986, found.stations.first().lat, 0.000001)
        assertEquals(114.979466, found.stations.first().lng, 0.000001)
        assertEquals(
            BusLine("796142183982", "1", "市公交总站（余家河）", "吉安西站", "06:00", "22:00"),
            found.lines.single(),
        )
    }

    @Test
    fun placeSearchTreatsOfficialEmptyStatusAsNoResults() {
        val found = BusParser.placeSearch("""{"jsonr":{"status":"01","errmsg":"没有找到"}}""")
        assertTrue(found.stations.isEmpty())
        assertTrue(found.lines.isEmpty())
    }

    @Test
    fun stationLinesUsesExactMatchingStationAndKeepsAllDirections() {
        val raw = """{"jsonr":{"status":"00","data":{"nearLines":[
          {"sId":"0796-other","lines":[{"line":{"lineId":"X","name":"99"}}]},
          {"sId":"0796-103","lines":[
            {"line":{"lineId":"L1","name":"1","startSn":"A","endSn":"B","firstTime":"06:00","lastTime":"22:00"}},
            {"line":{"lineId":"L1","name":"重复"}},
            {"line":{"lineId":"L2","lineNo":"102A","startStopName":"C","endStopName":"D"}},
            {"line":{"lineId":"","name":"坏线路"}}
          ]}
        ]}}}"""

        val lines = BusParser.stationLines(raw, "0796-103")
        assertEquals(listOf("L1", "L2"), lines.map(BusLine::id))
        assertEquals(BusLine("L1", "1", "A", "B", "06:00", "22:00"), lines.first())
        assertEquals("C", lines.last().start)
        assertTrue(BusParser.stationLines(raw, "not-exist").isEmpty())
    }

    private fun encryptSearch(payload: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec("422556651C7F7B2B5C266EED06068230".toByteArray(Charsets.UTF_8), "AES"),
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(payload.toByteArray(Charsets.UTF_8)))
    }
}
