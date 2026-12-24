package com.aggapp.platform.sf

import com.aggapp.core.model.ExpressItem
import com.aggapp.core.model.Platform
import com.japt.pocket.v2.domain.parcel.ParcelMergePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SfCampusExpressIdentityTest {

    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    /** 模拟 SfAdapter.fetchExpressList / Repository 的映射与去重。 */
    private fun mapRows(rows: List<JsonObject>): List<ExpressItem> {
        val mapped = rows.map { row ->
            val identity = SfCampusExpressIdentityResolver.resolve(row)
            ExpressItem(
                id = identity.id,
                platform = Platform.SF,
                station = row["storeName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                trackingNo = identity.waybillNo,
                pickupCode = row["pickUpCode"]?.jsonPrimitive?.contentOrNull,
                raw = row.toString(),
            )
        }
        return ParcelMergePolicy.dedupe(mapped)
    }

    @Test
    fun realWaybillNoIsStableId_andDistinguishesPickupCodesAcrossStationsAndTypes() {
        val rows = listOf(
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"2","waybillNo":"SF1001"}"""),
            obj("""{"storeName":"西区驿站","pickUpCode":"5-1-203","waitingPickType":"2","waybillNo":"SF1002"}"""),
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"1","waybillNo":"SF1003"}"""),
            // 同驿站、同码、同类型也不能把不同真实运单覆盖。
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"2","waybillNo":"SF1004"}"""),
        )
        val items = ParcelMergePolicy.dedupe(mapRows(rows))
        assertEquals(listOf("SF1001", "SF1002", "SF1003", "SF1004"), items.map { it.id })
        assertEquals(items.map { it.id }, items.map { it.trackingNo })
        assertEquals(listOf("东区驿站", "西区驿站", "东区驿站", "东区驿站"), items.map { it.station })
        assertEquals(4, items.map { ParcelMergePolicy.keyOf(it) }.distinct().size)
    }

    @Test
    fun realWaybillNoWinsOverGenericIdAndMetaKey() {
        val row = obj("""{"waybillNo":" SF900 ","id":"row-1","metaKey":"meta-1","pickUpCode":"A-1"}""")
        val id = SfCampusExpressIdentityResolver.resolve(row)
        assertEquals("SF900", id.id)
        assertEquals("SF900", id.waybillNo)
        assertNull(SfCampusExpressIdentityResolver.legacyFallbackKey(row))
    }

    @Test
    fun metaKeyOrRecordIdIsUsedWhenWaybillNoIsAbsent() {
        val meta = SfCampusExpressIdentityResolver.resolve(
            obj("""{"storeName":"驿站","pickUpCode":"A-1","waitingPickType":"2","metaKey":"meta-77"}"""),
        )
        assertEquals("meta-77", meta.id)
        assertNull(meta.waybillNo)

        val record = SfCampusExpressIdentityResolver.resolve(
            obj("""{"storeName":"驿站","pickUpCode":"A-1","waitingPickType":"2","recordId":"rec-88"}"""),
        )
        assertEquals("rec-88", record.id)
        assertNull(record.waybillNo)
        assertNotEquals(meta.id, record.id)
    }

    @Test
    fun legacyFallbackKeepsExactOldCompositeKey_andUniqueOldRecordDedupeStillWorks() {
        val row = obj("""{"storeName":"菜鸟驿站","pickUpCode":"5-1-203","waitingPickType":"2"}""")
        val id = SfCampusExpressIdentityResolver.resolve(row)
        assertEquals("菜鸟驿站|5-1-203|2", id.id)
        assertNull(id.waybillNo)

        val duplicateOldRow = mapRows(listOf(row, obj("""{"waitingPickType":"2","pickUpCode":"5-1-203","storeName":"菜鸟驿站"}""")))
        assertEquals(1, duplicateOldRow.size)
        assertEquals("菜鸟驿站|5-1-203|2", duplicateOldRow.single().id)
    }

    @Test
    fun legacyFallbackStillDistinguishesStationAndType() {
        val items = ParcelMergePolicy.dedupe(
            mapRows(
                listOf(
                    obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2"}"""),
                    obj("""{"storeName":"西区驿站","pickUpCode":"A-1","waitingPickType":"2"}"""),
                    obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"1"}"""),
                ),
            ),
        )
        assertEquals(listOf("东区驿站|A-1|2", "西区驿站|A-1|2", "东区驿站|A-1|1"), items.map { it.id })
    }

    @Test
    fun duplicateLegacyKeysWithDifferentExtraContentGetStableContentAddressedIds() {
        val first = obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2","originateContacts":"张三","destinationContacts":"李四"}""")
        val second = obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2","originateContacts":"王五","destinationContacts":"赵六"}""")
        // 字段顺序改变不应改变指纹；重复的同一行仍应合并。
        val firstReordered = obj("""{"destinationContacts":"李四","waitingPickType":"2","originateContacts":"张三","pickUpCode":"A-1","storeName":"东区驿站"}""")
        val rows = mapRows(listOf(first, second, firstReordered))
        val ids = rows.map { it.id }
        assertTrue(ids.all { it.startsWith("东区驿站|A-1|2#") })
        assertEquals(2, ids.size)
        assertEquals(2, ids.distinct().size)
        // 同一条记录单独出现、与另一件一起出现、倒序出现时 ID 必须保持不变。
        assertEquals(rows[0].id, mapRows(listOf(first)).single().id)
        assertEquals(listOf(rows[1].id, rows[0].id), mapRows(listOf(second, first)).map { it.id })
    }

    @Test
    fun normalizedContentFingerprintIgnoresWhitespaceFieldOrderAndNullOptionalFields() {
        val first = obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2","originateContacts":" 张三 ","originateCityName":"北京","destinationContacts":null}""")
        val second = obj("""{"destinationContacts":null,"originateCityName":" 北京 ","originateContacts":"张三","waitingPickType":"2","pickUpCode":"A-1","storeName":"东区驿站"}""")
        val changedCity = obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2","originateContacts":"张三","originateCityName":"上海","destinationContacts":null}""")
        val oldShapeWithoutExtraContent = obj("""{"storeName":"东区驿站","pickUpCode":"A-1","waitingPickType":"2"}""")

        val firstId = SfCampusExpressIdentityResolver.resolve(first).id
        assertEquals(firstId, SfCampusExpressIdentityResolver.resolve(second).id)
        assertNotEquals(firstId, SfCampusExpressIdentityResolver.resolve(changedCity).id)
        assertTrue(firstId.startsWith("东区驿站|A-1|2#"))
        assertEquals("东区驿站|A-1|2", SfCampusExpressIdentityResolver.resolve(oldShapeWithoutExtraContent).id)
    }

    @Test
    fun realisticDocumentedCampusFieldsKeepDifferentPackagesWithSamePickupCode() {
        // sf.md §5.3 的渲染字段：同站同码同类型时，收发件人/城市是真实可区分的业务内容。
        val rows = listOf(
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"2","originateContacts":"张三","originateCityName":"北京","destinationContacts":"李四","destinationCityName":"上海"}"""),
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"2","originateContacts":"王五","originateCityName":"广州","destinationContacts":"赵六","destinationCityName":"深圳"}"""),
            obj("""{"storeName":"东区驿站","pickUpCode":"5-1-203","waitingPickType":"2","originateContacts":"张三","originateCityName":"北京","destinationContacts":"李四","destinationCityName":"上海"}"""),
        )
        val items = mapRows(rows)
        assertEquals(2, items.size)
        assertTrue(items.all { it.pickupCode == "5-1-203" && it.platform == Platform.SF })
        assertTrue(items.all { it.id.startsWith("东区驿站|5-1-203|2#") })
        assertEquals(2, items.map { ParcelMergePolicy.keyOf(it) }.distinct().size)
    }

    @Test
    fun legacyRowsWithNoRealIdentityStillHandleBlankFieldsSafely() {
        val blank = obj("""{}""")
        assertEquals("||", SfCampusExpressIdentityResolver.resolve(blank).id)
        val rows = mapRows(listOf(blank, blank))
        assertEquals(1, rows.size)
        assertEquals("||", rows.single().id)
        assertTrue(rows.single().trackingNo == null)
    }
}
