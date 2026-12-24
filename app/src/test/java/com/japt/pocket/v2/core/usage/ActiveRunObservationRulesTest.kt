package com.japt.pocket.v2.core.usage

import com.japt.pocket.v2.data.qiekj.QiekjCategory
import com.japt.pocket.v2.data.qiekj.QiekjOperationLogic
import com.japt.pocket.v2.data.qzxy.classifyQzxyCloudRunObservation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveRunObservationRulesTest {
    private fun qzxyJson(raw: String): JsonObject = Json.parseToJsonElement(raw) as JsonObject

    private fun qiekjJson(raw: String): JsonObject = Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun oneStoppedObservationIsNotEnough() {
        val once = advanceStopEvidence(StopConfirmationEvidence(), ActiveRunObservation.STOPPED)
        assertEquals(1, once.consecutiveStopped)
        assertFalse(once.confirmedStopped)
    }

    @Test
    fun twoConsecutiveStoppedObservationsConfirm() {
        val once = advanceStopEvidence(StopConfirmationEvidence(), ActiveRunObservation.STOPPED)
        val twice = advanceStopEvidence(once, ActiveRunObservation.STOPPED)
        assertEquals(2, twice.consecutiveStopped)
        assertTrue(twice.confirmedStopped)
    }

    @Test
    fun runningOrUnknownBreaksConfirmationStreak() {
        val once = advanceStopEvidence(StopConfirmationEvidence(), ActiveRunObservation.STOPPED)
        val afterUnknown = advanceStopEvidence(once, ActiveRunObservation.UNKNOWN)
        assertEquals(0, afterUnknown.consecutiveStopped)
        assertFalse(afterUnknown.confirmedStopped)
        val again = advanceStopEvidence(afterUnknown, ActiveRunObservation.STOPPED)
        assertFalse(again.confirmedStopped)
        val afterRunning = advanceStopEvidence(again, ActiveRunObservation.RUNNING)
        assertEquals(0, afterRunning.consecutiveStopped)
        assertFalse(afterRunning.confirmedStopped)
    }

    @Test
    fun confirmedStopSurvivesUnknownAndProbeIntervalsBackOff() {
        val confirmed = StopConfirmationEvidence(consecutiveStopped = 2, confirmedStopped = true)
        assertEquals(confirmed, advanceStopEvidence(confirmed, ActiveRunObservation.UNKNOWN))
        assertEquals(confirmed, advanceStopEvidence(confirmed, ActiveRunObservation.STOPPED))
        assertEquals(4_000L, activeProbeDelayMs(ActiveRunObservation.RUNNING, 0))
        assertEquals(4_000L, activeProbeDelayMs(ActiveRunObservation.STOPPED, 0))
        assertEquals(8_000L, activeProbeDelayMs(ActiveRunObservation.UNKNOWN, 1))
        assertEquals(16_000L, activeProbeDelayMs(ActiveRunObservation.UNKNOWN, 2))
        assertEquals(30_000L, activeProbeDelayMs(ActiveRunObservation.UNKNOWN, 3))
        assertEquals(30_000L, activeProbeDelayMs(ActiveRunObservation.UNKNOWN, 99))
    }

    @Test
    fun explicitRunningClearsConfirmedStopAndRequiresFreshEvidence() {
        val confirmed = StopConfirmationEvidence(consecutiveStopped = 2, confirmedStopped = true)
        val resumed = advanceStopEvidence(confirmed, ActiveRunObservation.RUNNING)
        assertEquals(0, resumed.consecutiveStopped)
        assertFalse(resumed.confirmedStopped)

        val once = advanceStopEvidence(resumed, ActiveRunObservation.STOPPED)
        assertFalse(once.confirmedStopped)
        val twice = advanceStopEvidence(once, ActiveRunObservation.STOPPED)
        assertTrue(twice.confirmedStopped)
    }

    @Test
    fun resumedMonitorOnlyRestoresConfirmationForSameActiveRun() {
        val retained = ActiveRunDetection(activeKey = "run-a", confirmedStopped = true)
        val same = resumeStopEvidence(retained, "run-a")
        assertTrue(same.confirmedStopped)
        assertEquals(2, same.consecutiveStopped)

        val other = resumeStopEvidence(retained, "run-b")
        assertFalse(other.confirmedStopped)
        assertEquals(0, other.consecutiveStopped)
        assertFalse(resumeStopEvidence(retained, null).confirmedStopped)
        assertFalse(resumeStopEvidence(ActiveRunDetection(activeKey = "run-a"), "run-a").confirmedStopped)
    }

    @Test
    fun qzxyCloudObservationRequiresExplicitSuccessfulData() {
        assertEquals(
            ActiveRunObservation.RUNNING,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true,"data":{"orderNo":"A1"}}"""), "A1"),
        )
        assertEquals(
            ActiveRunObservation.STOPPED,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true,"data":{"orderNo":"B2"}}"""), "A1"),
        )
        assertEquals(
            ActiveRunObservation.STOPPED,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true,"data":{"orderNo":""}}"""), "A1"),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":false,"data":{"orderNo":""}}"""), "A1"),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true}"""), "A1"),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true,"data":"null"}"""), "A1"),
        )
        assertEquals(ActiveRunObservation.UNKNOWN, classifyQzxyCloudRunObservation(null, "A1"))
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            classifyQzxyCloudRunObservation(qzxyJson("""{"success":true,"data":{"orderNo":""}}"""), ""),
        )
    }

    @Test
    fun qiekjObservationOnlyTrustsWaterAndShowerWorkStatus() {
        fun envelope(status: String): JsonObject = buildJsonObject {
            put("code", 0)
            put("data", buildJsonObject { put("workStatus", JsonPrimitive(status)) })
        }
        assertEquals(
            ActiveRunObservation.RUNNING,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.WATER, envelope("2")),
        )
        assertEquals(
            ActiveRunObservation.RUNNING,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.SHOWER, envelope("2")),
        )
        assertEquals(
            ActiveRunObservation.STOPPED,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.WATER, envelope("0")),
        )
        assertEquals(
            ActiveRunObservation.STOPPED,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.SHOWER, envelope("3")),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.WASH, envelope("0")),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(QiekjCategory.WATER, null),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(
                QiekjCategory.WATER,
                qiekjJson("""{"code":0,"data":{"workStatus":""}}"""),
            ),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(
                QiekjCategory.WATER,
                qiekjJson("""{"code":0,"data":{}}"""),
            ),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(
                QiekjCategory.SHOWER,
                qiekjJson("""{"code":500,"data":{"workStatus":0}}"""),
            ),
        )
        assertEquals(
            ActiveRunObservation.UNKNOWN,
            QiekjOperationLogic.classifyWaterOrShowerObservation(
                QiekjCategory.WATER,
                qiekjJson("""{"code":0,"success":false,"data":{"workStatus":0}}"""),
            ),
        )
    }
}
