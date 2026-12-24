package com.japt.pocket.v2.feature.sponsor

import org.junit.Assert.assertEquals
import org.junit.Test

class SponsorFlipPolicyTest {
    @Test
    fun frontIsWeChatAndBackIsAlipayAcrossFullTurns() {
        assertEquals(SponsorFace.WECHAT, SponsorFlipPolicy.faceAt(0f))
        assertEquals(SponsorFace.ALIPAY, SponsorFlipPolicy.faceAt(180f))
        assertEquals(SponsorFace.WECHAT, SponsorFlipPolicy.faceAt(360f))
        assertEquals(SponsorFace.ALIPAY, SponsorFlipPolicy.faceAt(-180f))
        assertEquals(SponsorFace.WECHAT, SponsorFlipPolicy.faceAt(-360f))
    }

    @Test
    fun wechatFrontFollowsFingerWithPositiveRotationAndClampsAtOneFace() {
        // 微信正面：向右拖使 rotationY 增加，向左拖使其减小。
        assertEquals(1f, SponsorFlipPolicy.rotationDirectionFor(0f), 0.001f)
        assertEquals(1f, SponsorFlipPolicy.rotationDirectionFor(360f), 0.001f)
        assertEquals(1f, SponsorFlipPolicy.rotationDirectionFor(-360f), 0.001f)
        assertEquals(90f, SponsorFlipPolicy.dragRotation(0f, 150f, 300f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.dragRotation(0f, 500f, 300f), 0.001f)
        assertEquals(-180f, SponsorFlipPolicy.dragRotation(0f, -500f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.dragRotation(0f, 150f, 0f), 0.001f)
    }

    @Test
    fun alipayBackUsesTheOppositeRotationSignToFollowTheSameFinger() {
        assertEquals(-1f, SponsorFlipPolicy.rotationDirectionFor(180f), 0.001f)
        assertEquals(-1f, SponsorFlipPolicy.rotationDirectionFor(-180f), 0.001f)
        val fromPositiveRest = SponsorFlipPolicy.dragRotation(180f, 75f, 300f)
        val fromNegativeRest = SponsorFlipPolicy.dragRotation(-180f, 75f, 300f)

        assertEquals(135f, fromPositiveRest, 0.001f)
        assertEquals(-225f, fromNegativeRest, 0.001f)
        assertEquals(SponsorFace.ALIPAY, SponsorFlipPolicy.faceAt(fromPositiveRest))
        assertEquals(SponsorFace.ALIPAY, SponsorFlipPolicy.faceAt(fromNegativeRest))
        assertEquals(225f, SponsorFlipPolicy.dragRotation(180f, -75f, 300f), 0.001f)
        assertEquals(-135f, SponsorFlipPolicy.dragRotation(-180f, -75f, 300f), 0.001f)
    }

    @Test
    fun releaseUsesAngleThresholdInBothDirections() {
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(0f, 70f, 0f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, 69f, 0f, 300f), 0.001f)
        assertEquals(-180f, SponsorFlipPolicy.releaseTarget(0f, -70f, 0f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, -69f, 0f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(180f, 110f, 0f, 300f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(180f, 111f, 0f, 300f), 0.001f)
        assertEquals(360f, SponsorFlipPolicy.releaseTarget(180f, 250f, 0f, 300f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(180f, 249f, 0f, 300f), 0.001f)
    }

    @Test
    fun shortFastFlingCommitsOnlyInItsOwnDirection() {
        // 微信正面：屏幕上向右甩为正速度，与 rotationY 的正增量同向才可提交。
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(0f, 10f, 500f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, 10f, 499f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, 10f, -1_000f, 300f), 0.001f)
        assertEquals(-180f, SponsorFlipPolicy.releaseTarget(0f, -10f, -500f, 300f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, -10f, 1_000f, 300f), 0.001f)

        // 支付宝背面：同样的向右甩对应 rotationY 的负增量，仍能翻到微信。
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(180f, 170f, 500f, 300f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(180f, 170f, -500f, 300f), 0.001f)
        assertEquals(360f, SponsorFlipPolicy.releaseTarget(180f, 190f, -500f, 300f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(180f, 190f, 500f, 300f), 0.001f)
    }

    @Test
    fun rotationXIsBoundedSignedStereoTiltThatNeverDecidesAFlip() {
        assertEquals(0f, SponsorFlipPolicy.rotationXForDrag(0f, 0f), 0.001f)
        assertEquals(-6f, SponsorFlipPolicy.rotationXForDrag(0f, -45f), 0.001f)
        assertEquals(6f, SponsorFlipPolicy.rotationXForDrag(0f, 45f), 0.001f)
        assertEquals(-12f, SponsorFlipPolicy.rotationXForDrag(0f, -90f), 0.001f)
        assertEquals(12f, SponsorFlipPolicy.rotationXForDrag(0f, 90f), 0.001f)
        assertEquals(-12f, SponsorFlipPolicy.rotationXForDrag(0f, -180f), 0.001f)
        assertEquals(12f, SponsorFlipPolicy.rotationXForDrag(0f, 180f), 0.001f)
        assertEquals(4f, SponsorFlipPolicy.rotationXForDrag(-180f, -150f), 0.001f)
        assertEquals(-4f, SponsorFlipPolicy.rotationXForDrag(180f, 150f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.rotationXForDrag(Float.NaN, 90f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.rotationXForDrag(0f, Float.POSITIVE_INFINITY), 0.001f)

        // 倾角接近上限但 Y 轴行程未到阈值时仍回弹；X 轴不参与翻面判定。
        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, -60f, 0f, 300f), 0.001f)
        assertEquals(-180f, SponsorFlipPolicy.releaseTarget(0f, -70f, 0f, 300f), 0.001f)
    }

    @Test
    fun clickTargetContinuesToNextFaceWithoutResettingRotation() {
        assertEquals(180f, SponsorFlipPolicy.nextFaceTarget(0f), 0.001f)
        assertEquals(360f, SponsorFlipPolicy.nextFaceTarget(180f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.nextFaceTarget(-180f), 0.001f)
        assertEquals(0f, SponsorFlipPolicy.nearestRestRotation(40f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.nearestRestRotation(120f), 0.001f)
    }

    @Test
    fun velocityTrackerUsesMotionFromLastHundredMilliseconds() {
        val tracker = SponsorVelocityTracker()
        tracker.addSample(0L, 0f)
        tracker.addSample(30L, 30f)
        tracker.addSample(60L, 60f)
        tracker.addSample(90L, 90f)

        assertEquals(1_000f, tracker.velocityPxPerSecond(90L), 0.001f)
    }

    @Test
    fun holdingStillBeforeReleaseDropsOldFlingVelocity() {
        val tracker = SponsorVelocityTracker()
        tracker.addSample(0L, 0f)
        tracker.addSample(20L, 30f)
        tracker.addSample(40L, 60f)
        tracker.addSample(60L, 90f)
        tracker.addSample(350L, 90f)

        val velocity = tracker.velocityPxPerSecond(350L)
        assertEquals(0f, velocity, 0.001f)
        assertEquals(
            0f,
            SponsorFlipPolicy.releaseTarget(0f, 54f, velocity, 300f),
            0.001f,
        )
    }

    @Test
    fun invalidClockAndGeometryNeverProduceOutOfRangeRotation() {
        val tracker = SponsorVelocityTracker()
        tracker.addSample(100L, 20f)
        tracker.addSample(90L, 10f)
        assertEquals(0f, tracker.velocityPxPerSecond(90L), 0.001f)

        assertEquals(0f, SponsorFlipPolicy.releaseTarget(0f, 150f, 1_000f, 0f), 0.001f)
        assertEquals(180f, SponsorFlipPolicy.releaseTarget(0f, 150f, Float.NaN, 300f), 0.001f)
    }
}
