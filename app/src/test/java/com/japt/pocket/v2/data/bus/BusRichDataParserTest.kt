package com.japt.pocket.v2.data.bus

import com.japt.pocket.v2.domain.traffic.BusArrival
import com.japt.pocket.v2.domain.traffic.BusLine
import com.japt.pocket.v2.domain.traffic.BusQueryException
import com.japt.pocket.v2.domain.traffic.BusStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BusRichDataParserTest {
    @Test
    fun neighbourhoods_keepBothDirectionsArrivalsTrafficAndInterval() {
        val raw = """{"jsonr":{"status":"00","data":{"nearLines":[{
          "sId":"S1","sn":"人民广场","lat":27.116,"lng":114.979,
          "lines":[
            {"line":{"lineId":"L1","name":"1路","startSn":"总站","endSn":"西站","direction":1,"state":1,"desc":"运营中","price":"1元","stationsNum":18,"depIntervalM":9},
             "stnStates":[
               {"value":3,"time":5,"seconds":300,"busId":"B3"},
               {"value":0,"time":0,"travelTime":10,"busId":"B1"},
               {"value":1,"travelTime":56,"busId":"B2"}
             ],"traffic":"畅通","depIntervalM":8},
            {"line":{"lineId":"L1","name":"1路","startSn":"总站","endSn":"西站","direction":1,"state":1,"desc":"运营中"},
             "stnStates":[{"value":2,"time":8,"seconds":480}]}
          ]
        }]}}}"""

        val near = BusParser.neighbourhoods(raw).single()
        assertEquals("人民广场", near.station.name)
        assertEquals(27.116, near.station.lat, 0.000001)
        val board = near.lines.single()
        assertEquals("畅通", board.traffic)
        assertEquals(8, board.intervalMinutes)
        assertEquals(1, board.line.direction)
        assertEquals("运营中", board.line.status)
        assertEquals("1元", board.line.price)
        assertEquals(18, board.line.stationCount)
        assertEquals(listOf("B1", "B2", "B3"), board.arrivals.map(BusArrival::vehicleId))
        assertEquals(listOf(10, 56, 300), board.arrivals.map(BusArrival::etaSeconds))
    }

    @Test
    fun nearbyStations_andStationLinesUsePhysicalIdAndDropMalformedRows() {
        val physical = """{"jsonr":{"status":"00","data":{"nearStations":[
          {"sId":"S1","sn":"人民广场","physicalStId":"P1","lat":27.1,"lng":114.9,"distance":123},
          {"sId":"S1","sn":"人民广场重复","physicalStId":"P1","distance":300},
          {"sId":"","sn":"坏站"}
        ]}}}"""
        val station = BusParser.nearbyStations(physical).single()
        assertEquals("P1", station.physicalId)
        assertEquals(123, station.distanceMeters)
        val lines = """{"jsonr":{"status":"00","data":{"nearLines":[
          {"sId":"S1","sn":"人民广场","lines":[
            {"line":{"lineId":"L1","name":"1路","startSn":"A","endSn":"B","state":1,"desc":"运营中"},"stnStates":[{"value":2,"time":4}]},
            {"line":{"lineId":"L2","name":"2路","startSn":"B","endSn":"A"},"stnStates":[]}
          ]},
          {"sId":"OTHER","sn":"其他站","lines":[]}
        ]}}}"""
        val parsed = BusParser.stationLines(lines, "S1")
        assertEquals(listOf("L1", "L2"), parsed.map(BusLine::id))
        assertTrue(BusParser.stationLines(lines, "MISSING").isEmpty())
    }

    @Test
    fun staticAndDynamicLine_mergeWithoutInventingFields() {
        val staticRaw = """{"jsonr":{"status":"00","data":{
          "line":{"lineId":"L1","name":"1路","startSn":"总站","endSn":"西站","direction":1,"state":1,"desc":"运营中","price":"2元","stationsNum":3,"depIntervalM":10,"firstTime":"06:00","lastTime":"22:00"},
          "stations":[{"sId":"A","sn":"总站","order":1},{"sId":"B","sn":"中站","order":2},{"sId":"C","sn":"西站","order":3}],
          "realData":false
        }}}"""
        val dynamicRaw = """{"jsonr":{"status":"00","data":{
          "line":{"lineId":"L1","name":"1路","state":2,"desc":"晚点"},
          "buses":[{"busId":"V1","order":2,"nextStationName":"西站","busDesc":"下一站西站","state":1,"timeStr":"12:00:08"}],
          "predictionText":"官方发车提示","depDesc":"预计5分钟后发车","targetOrder":2,"nearStnOrder":1,"realData":true
        }}}"""

        val static = BusParser.lineDetail(staticRaw)
        assertNotNull(static)
        val dynamic = BusParser.dynamicLine(dynamicRaw)
        val merged = BusParser.mergeDynamic(static!!, dynamic)

        assertEquals("运营中", static.line?.status)
        assertEquals("晚点", merged.line?.status)
        assertEquals(2, merged.line?.state)
        assertEquals("2元", merged.line?.price)
        assertEquals(3, merged.line?.stationCount)
        assertEquals(10, merged.line?.intervalMinutes)
        assertEquals(listOf("总站", "中站", "西站"), merged.stops.map { it.name })
        assertEquals("V1", merged.vehicles.single().vehicleId)
        assertEquals("下一站西站", merged.vehicles.single().detail)
        assertEquals("预计5分钟后发车", merged.departureNote)
        assertEquals("官方发车提示", merged.prediction)
        assertEquals(2, merged.targetOrder)
        assertEquals(1, merged.nearOrder)
        assertTrue(merged.realTime)
        assertEquals(static, BusParser.mergeDynamic(static, null))
    }

    @Test
    fun officialEmptyPayloadIsNull_andMalformedEncryptedDataIsReported() {
        assertEquals(null, BusParser.lineDetail("""{"jsonr":{"status":"01","errmsg":"无数据"}}"""))
        val error = assertThrows(BusQueryException::class.java) {
            BusParser.lineDetail("""{"jsonr":{"status":"00","data":{"encryptResult":"not-a-cipher"}}}""")
        }
        assertEquals("公交线路详情无法解析", error.message)
    }

    @Test
    fun stationBoard_matchesPhysicalPlatformAndKeepsRicherArrivalRow() {
        val raw = """{"jsonr":{"status":"00","data":{"stationList":[
          {"sId":"S1","physicalStId":"P1","sn":"人民广场","lat":27.116,"lng":114.98,"distance":88,"lines":[
            {"line":{"lineId":"L1","name":"1路","startSn":"总站","endSn":"西站","direction":1,"state":1,"desc":"运营中"},"stnStates":[{"value":3,"time":6}]},
            {"line":{"lineId":"L2","name":"2路","startSn":"西站","endSn":"东站","direction":0,"state":1,"desc":"运营中"},"stnStates":[{"value":1,"time":2}]}
          ]},
          {"sId":"S1","physicalStId":"P1","sn":"人民广场另一站台","distance":40,"lines":[
            {"line":{"lineId":"L1","name":"1路","startSn":"总站","endSn":"西站","direction":1,"state":1,"desc":"运营中"},"stnStates":[{"value":1,"time":1},{"value":4,"time":9}]}
          ]},
          {"sId":"OTHER","physicalStId":"P2","sn":"不应匹配","lines":[]}
        ]}}}"""
        val station = BusStation(id = "S1", name = "人民广场", physicalId = "P1", distanceMeters = 120)

        val board = BusParser.stationBoard(raw, station)
        assertNotNull(board)
        board!!
        assertEquals(2, board.platformCount)
        assertEquals(2, board.lines.size)
        val l1 = board.lines.single { it.line.id == "L1" }
        assertEquals(2, l1.arrivals.size)
        assertEquals(listOf(1, 4), l1.arrivals.map(BusArrival::stopsAway))
        assertEquals("P1", board.station.physicalId)
        assertEquals(88, board.station.distanceMeters)
        assertEquals(null, BusParser.stationBoard(raw, station.copy(physicalId = "MISSING")))
    }

    @Test
    fun dynamicLine_missingStateOrStatusDoesNotEraseStaticMetadata() {
        val static = BusParser.lineDetail(
            """{"jsonr":{"status":"00","data":{"line":{"lineId":"L1","name":"1路","state":1,"desc":"运营中","price":"2元"}}}}""",
        )!!
        val dynamic = BusParser.dynamicLine(
            """{"jsonr":{"status":"00","data":{"line":{"lineId":"L1","name":"1路","desc":""},"buses":[{"busId":"V1"}],"realData":true}}}""",
        )

        val merged = BusParser.mergeDynamic(static, dynamic)

        assertEquals(1, merged.line?.state)
        assertEquals("运营中", merged.line?.status)
        assertEquals("2元", merged.line?.price)
    }

    @Test
    fun epochOnlyArrival_isParsedAndSortedByAbsoluteEtaRatherThanStopCount() {
        val now = System.currentTimeMillis()
        val soon = now + 60_000
        val later = now + 600_000
        val raw = """{"jsonr":{"status":"00","data":{"stationList":[{
          "sId":"S1","sn":"人民广场","lines":[{"line":{"lineId":"L1","name":"1路","state":1,"desc":"运营中"},
            "stnStates":[
              {"value":10,"arrivalTime":$later,"busId":"E-LATER"},
              {"value":2,"arrivalTime":$soon,"busId":"E-SOON"}
            ]}]
        }]}}}"""

        val arrivals = BusParser.stationBoard(raw, BusStation("S1", "人民广场"))!!.lines.single().arrivals

        assertEquals(listOf("E-SOON", "E-LATER"), arrivals.map { it.vehicleId })
        assertEquals(soon, arrivals.first().arrivalAtEpochMs)
        assertEquals(-1, arrivals.first().etaMinutes)
        assertEquals(-1, arrivals.first().etaSeconds)
    }
}
