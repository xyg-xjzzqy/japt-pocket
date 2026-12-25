package com.japt.pocket.v2.perf

import com.japt.pocket.v2.core.crypto.TextCipher
import com.japt.pocket.v2.core.designsystem.AppIcons
import com.japt.pocket.v2.core.designsystem.MorphIconEngine
import com.japt.pocket.v2.data.db.EncryptedCacheDao
import com.japt.pocket.v2.data.db.EncryptedCacheEntity
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.schedule.TimeSlot
import com.japt.pocket.v2.domain.schedule.WeeksSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Reproducible JVM micro-benchmarks for Stage 1 hot-path optimizations.
 * Measures real before/after speedup ratios on:
 * 1. MorphIconEngine settled plan cache vs cold Hungarian + Procrustes planning
 * 2. WeeksSpec.parse cached vs uncached full parse
 * 3. TimeSlot.parseHm zero-regex scanner vs legacy per-call Regex compilation
 * 4. EncryptedCacheStore decoded cache hit vs full AES-GCM decrypt + JSON decode
 */
class PerformanceBenchmarkTest {

    @Serializable
    private data class PayloadItem(val id: Int, val title: String, val score: Double)

    @Serializable
    private data class LargePayload(val items: List<PayloadItem>)

    private class RealAesGcmCipher : TextCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val rng = SecureRandom()
        val decryptCalls = AtomicInteger(0)

        override fun encrypt(plainText: String): String {
            val iv = ByteArray(12).also(rng::nextBytes)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val out = c.doFinal(plainText.toByteArray(Charsets.UTF_8))
            return Base64.getEncoder().encodeToString(iv + out)
        }

        override fun decrypt(cipherText: String): String? {
            decryptCalls.incrementAndGet()
            return runCatching {
                val raw = Base64.getDecoder().decode(cipherText)
                val iv = raw.copyOfRange(0, 12)
                val body = raw.copyOfRange(12, raw.size)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(c.doFinal(body), Charsets.UTF_8)
            }.getOrNull()
        }
    }

    private class FakeDao : EncryptedCacheDao {
        private val map = MutableStateFlow<Map<String, EncryptedCacheEntity>>(emptyMap())
        override fun observe(key: String): Flow<EncryptedCacheEntity?> = map.map { it[key] }
        override suspend fun get(key: String): EncryptedCacheEntity? = map.value[key]
        override suspend fun upsert(entity: EncryptedCacheEntity) { map.value = map.value + (entity.cacheKey to entity) }
        override suspend fun delete(key: String) { map.value = map.value - key }
        override suspend fun deleteByOwner(ownerAuth: String) { map.value = map.value.filterValues { it.ownerAuth != ownerAuth } }
        override suspend fun deleteAll() { map.value = emptyMap() }
        override fun observeCount(): Flow<Int> = map.map { it.size }
    }

    private inline fun medianSpeedup(trials: Int = 3, measure: () -> Double): Double {
        val samples = DoubleArray(trials)
        for (i in 0 until trials) {
            samples[i] = measure()
        }
        samples.sort()
        return samples[trials / 2]
    }

    @Test
    fun stage1BenchmarksDemonstrateMassiveHotPathSpeedups() = runTest {
        // 1. MorphIconEngine settled plan cache vs cold Hungarian + Procrustes
        val from = AppIcons.ContentCopy
        val to = AppIcons.Check
        val fromSampled = from.compiled.sampled
        val toSampled = to.compiled.sampled
        // Warmup & deterministic cache identity check
        repeat(20) { MorphIconEngine.planMorph(fromSampled, toSampled) }
        val cachedPlan1 = MorphIconEngine.planMorph(from, to)
        val cachedPlan2 = MorphIconEngine.planMorph(from, to)
        assertSame(cachedPlan1, cachedPlan2)

        val morphColdN = 200
        val morphHotN = 100_000
        var morphColdNsPerOp = 0.0
        var morphHotNsPerOp = 0.0
        val morphSpeedup = medianSpeedup {
            val tMorphCold0 = System.nanoTime()
            repeat(morphColdN) { MorphIconEngine.planMorph(fromSampled, toSampled) }
            morphColdNsPerOp = (System.nanoTime() - tMorphCold0).toDouble() / morphColdN

            val tMorphHot0 = System.nanoTime()
            repeat(morphHotN) { MorphIconEngine.planMorph(from, to) }
            morphHotNsPerOp = (System.nanoTime() - tMorphHot0).toDouble() / morphHotN
            morphColdNsPerOp / morphHotNsPerOp.coerceAtLeast(0.1)
        }

        // 2. WeeksSpec.parse cached vs uncached normalize+parseInts
        val spec = "第1-16周（单周）,18周"
        val expectedWeeks = setOf(1, 3, 5, 7, 9, 11, 13, 15, 18)
        assertEquals(expectedWeeks, WeeksSpec.parse(spec))

        val weeksColdN = 3_000
        val weeksHotN = 200_000
        var weeksColdNsPerOp = 0.0
        var weeksHotNsPerOp = 0.0
        val weeksSpeedup = medianSpeedup {
            val tWeeksCold0 = System.nanoTime()
            repeat(weeksColdN) {
                val s = WeeksSpec.normalizeText(spec)
                assertTrue(s.isNotEmpty())
                WeeksSpec.parseInts(spec)
            }
            weeksColdNsPerOp = (System.nanoTime() - tWeeksCold0).toDouble() / weeksColdN

            val tWeeksHot0 = System.nanoTime()
            repeat(weeksHotN) {
                assertEquals(9, WeeksSpec.parse(spec).size)
            }
            weeksHotNsPerOp = (System.nanoTime() - tWeeksHot0).toDouble() / weeksHotN
            weeksColdNsPerOp / weeksHotNsPerOp.coerceAtLeast(0.1)
        }

        // 3. TimeSlot.parseHm zero-regex vs legacy per-call Regex compilation
        fun legacyParseHm(raw: String): Int {
            val m = Regex("^(\\d{1,2}):(\\d{2})").find(raw.trim()) ?: return -1
            return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        }
        repeat(1_000) { legacyParseHm("08:15"); TimeSlot.parseHm("08:15") }
        val hmN = 30_000
        var hmOldNs = 0.0
        var hmNewNs = 0.0
        val hmSpeedup = medianSpeedup {
            val tHmOld0 = System.nanoTime()
            repeat(hmN) { assertEquals(495, legacyParseHm("08:15")) }
            hmOldNs = (System.nanoTime() - tHmOld0).toDouble() / hmN

            val tHmNew0 = System.nanoTime()
            repeat(hmN) { assertEquals(8, TimeSlot.parseHm("08:15")!!.hour) }
            hmNewNs = (System.nanoTime() - tHmNew0).toDouble() / hmN
            hmOldNs / hmNewNs.coerceAtLeast(0.1)
        }

        // 4. EncryptedCacheStore decoded cache hit vs real AES-GCM + JSON decode
        val dao = FakeDao()
        val cipher = RealAesGcmCipher()
        val json = Json { ignoreUnknownKeys = true }
        val store = EncryptedCacheStore(dao, cipher, json)
        val payload = LargePayload((1..120).map { PayloadItem(it, "高等数学第${it}讲", 88.5 + (it % 10)) })
        store.put("grades_bench", AuthKind.ZF, payload, LargePayload.serializer(), 1234L)
        val rawEntity = dao.get("grades_bench")!!

        val decN = 200
        val decHotN = 3_000
        var decColdNs = 0.0
        var decHotNs = 0.0
        val cacheSpeedup = medianSpeedup {
            val tDecCold0 = System.nanoTime()
            repeat(decN) {
                val plain = cipher.decrypt(rawEntity.cipherText)!!
                val parsed = json.decodeFromString(LargePayload.serializer(), plain)
                assertEquals(120, parsed.items.size)
            }
            decColdNs = (System.nanoTime() - tDecCold0).toDouble() / decN

            cipher.decryptCalls.set(0)
            val tDecHot0 = System.nanoTime()
            repeat(decHotN) {
                val snap = store.get("grades_bench", LargePayload.serializer())
                assertNotNull(snap)
                assertEquals(120, snap!!.value.items.size)
            }
            decHotNs = (System.nanoTime() - tDecHot0).toDouble() / decHotN
            decColdNs / decHotNs.coerceAtLeast(0.1)
        }

        println(
            """
            |=== STAGE 1 JVM BENCHMARKS ===
            |MorphIconEngine.planMorph : cold=%.1f us  hot=%.3f us  speedup=%.1fx
            |WeeksSpec.parse           : cold=%.2f us  hot=%.3f us  speedup=%.1fx
            |TimeSlot.parseHm          : old=%.2f us   new=%.3f us  speedup=%.1fx
            |EncryptedCacheStore.get   : cold=%.1f us  hot=%.2f us  speedup=%.1fx (decryptCalls=%d)
            """.trimMargin().format(
                morphColdNsPerOp / 1e3, morphHotNsPerOp / 1e3, morphSpeedup,
                weeksColdNsPerOp / 1e3, weeksHotNsPerOp / 1e3, weeksSpeedup,
                hmOldNs / 1e3, hmNewNs / 1e3, hmSpeedup,
                decColdNs / 1e3, decHotNs / 1e3, cacheSpeedup, cipher.decryptCalls.get(),
            ),
        )

        assertEquals(0, cipher.decryptCalls.get())
        assertTrue("Expected MorphIconEngine cache speedup >= 10x, got $morphSpeedup", morphSpeedup >= 10.0)
        assertTrue("Expected WeeksSpec cache speedup >= 10x, got $weeksSpeedup", weeksSpeedup >= 10.0)
        assertTrue("Expected TimeSlot.parseHm speedup >= 3x, got $hmSpeedup", hmSpeedup >= 3.0)
        assertTrue("Expected EncryptedCacheStore hit speedup >= 20x, got $cacheSpeedup", cacheSpeedup >= 20.0)
    }
}
