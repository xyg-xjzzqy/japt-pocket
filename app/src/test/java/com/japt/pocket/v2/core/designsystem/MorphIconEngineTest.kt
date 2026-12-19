package com.japt.pocket.v2.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

class MorphIconEngineTest {

    @Test
    fun allAppIconsCompileWithFiniteBoundedGeometry() {
        val glyphs = AppIcons.allGlyphs
        assertTrue("Expected at least 70 icons", glyphs.size >= 70)
        val seenNames = HashSet<String>()
        for (glyph in glyphs) {
            assertTrue("Duplicate icon name: ${glyph.name}", seenNames.add(glyph.name))
            val compiled = glyph.compiled
            assertTrue("${glyph.name} has empty analytical subpaths", compiled.analytical.isNotEmpty())
            assertEquals(compiled.analytical.size, compiled.sampled.size)
            for (sp in compiled.sampled) {
                assertEquals("${glyph.name} sample count mismatch", MorphIconEngine.SAMPLE_COUNT, sp.pointCount)
                for (i in 0 until sp.pointCount) {
                    val x = sp.points[i * 2]
                    val y = sp.points[i * 2 + 1]
                    assertFalse("${glyph.name} has NaN x", x.isNaN())
                    assertFalse("${glyph.name} has NaN y", y.isNaN())
                    assertTrue("${glyph.name} x=$x out of generous viewBox bounds", x in -4f..28f)
                    assertTrue("${glyph.name} y=$y out of generous viewBox bounds", y in -4f..28f)
                }
            }
        }
    }

    @Test
    fun svgParserHandlesCompactArcFlagsAndRelativeCommands() {
        // Compact flags "01" and "10" without spaces, negative separators, leading dot decimals
        val subpaths = MorphIconEngine.parseSvgPath("M12 2a10 10 0 0110 10a10 10 0 10-20 0M12 17h.01")
        assertEquals(2, subpaths.size)
        val circleSampled = MorphIconEngine.resampleAnalytical(subpaths[0])
        assertTrue("Arc path should have non-trivial arc length", circleSampled.length > 20f)
        val dotSampled = MorphIconEngine.resampleAnalytical(subpaths[1])
        assertEquals(0f, dotSampled.length, 0.05f)
        assertEquals(12f, dotSampled.centroidX, 0.05f)
        assertEquals(17f, dotSampled.centroidY, 0.05f)
    }

    @Test
    fun procrustesEmerges180DegreeRotationForExpandMoreToExpandLess() {
        val from = AppIcons.ExpandMore.compiled.sampled
        val to = AppIcons.ExpandLess.compiled.sampled
        val plan = MorphIconEngine.planMorph(from, to)
        assertEquals(1, plan.pairs.size)
        val angleDeg = abs(plan.pairs[0].optimalAngleRad * 180.0 / PI)
        assertEquals("ExpandMore -> ExpandLess should emerge a 180deg rotation", 180.0, angleDeg, 2.0)

        // Midpoint t=0.5 should remain rigid (not collapse flat to a line along y=12!)
        val mid = MorphIconEngine.evaluate(plan, 0.5f)[0]
        assertTrue("Midpoint chevron should preserve stroke length", mid.length > 14f)
    }

    @Test
    fun procrustesEmergesCoherent45DegreeRotationForAddToClose() {
        val from = AppIcons.Add.compiled.sampled
        val to = AppIcons.Close.compiled.sampled
        val plan = MorphIconEngine.planMorph(from, to)
        assertEquals(2, plan.pairs.size)
        val angle0 = plan.pairs[0].optimalAngleRad * 180.0 / PI
        val angle1 = plan.pairs[1].optimalAngleRad * 180.0 / PI
        assertEquals(45.0, abs(angle0), 2.5)
        assertEquals(45.0, abs(angle1), 2.5)
        // Both lines should spin in the SAME direction (not scissor!)
        assertTrue("Both strokes of Add->Close should rotate in unison: $angle0 vs $angle1", angle0 * angle1 > 0)
    }

    @Test
    fun differentSubpathCountsSplitAndMergeCleanlyAndEndpointsMatchExactly() {
        // Visibility (2 subpaths) -> VisibilityOff (4 subpaths)
        val from = AppIcons.Visibility.compiled.sampled
        val to = AppIcons.VisibilityOff.compiled.sampled
        val plan = MorphIconEngine.planMorph(from, to)
        assertEquals(4, plan.pairs.size)
        assertEquals(2, plan.pairs.count { it.alphaMode == SubpathAlphaMode.FADE_IN })

        val atZero = MorphIconEngine.evaluate(plan, 0f)
        val atOne = MorphIconEngine.evaluate(plan, 1f)
        // Newly born strokes start transparent at t=0 and reach full opacity at t=1
        assertEquals(2, atZero.count { it.alpha == 0f })
        assertTrue(atOne.all { it.alpha == 1f })

        // Mid-flight interruption: evaluate at t=0.4, re-plan back to Visibility, verify smooth start!
        val midSnapshot = MorphIconEngine.evaluate(plan, 0.4f)
        val interruptedPlan = MorphIconEngine.planMorph(midSnapshot, from)
        val restartFrame = MorphIconEngine.evaluate(interruptedPlan, 0f)
        assertEquals(midSnapshot.size, restartFrame.size)
        // Every solid stroke's centroid should match the mid-flight snapshot with < 0.01 error (zero visual jump!)
        for (idx in midSnapshot.indices) {
            val orig = midSnapshot[idx]
            val closest = restartFrame.minBy {
                hypot((it.centroidX - orig.centroidX).toDouble(), (it.centroidY - orig.centroidY).toDouble())
            }
            val jump = hypot((closest.centroidX - orig.centroidX).toDouble(), (closest.centroidY - orig.centroidY).toDouble())
            assertTrue("Interruption caused jump=$jump", jump < 0.05)
        }
    }

    @Test
    fun gridOutlinedToGridFilledRotatesTopRightSquareIntoDiamond() {
        val from = AppIcons.GridOutlined.compiled.sampled
        val to = AppIcons.GridFilled.compiled.sampled
        val plan = MorphIconEngine.planMorph(from, to)
        assertEquals(4, plan.pairs.size)
        // 3 tiles stay near 0 deg; 1 tile (top-right) rotates ~45 deg into a diamond!
        val angles = plan.pairs.map { abs(it.optimalAngleRad * 180.0 / PI) }.sorted()
        assertTrue("3 static tiles should barely rotate: $angles", angles[2] < 5.0)
        assertEquals("Top-right tile should rotate 45deg into diamond", 45.0, angles[3], 5.0)
    }

    @Test
    fun hungarianSolverFindsGlobalMinimumAssignment() {
        val cost = arrayOf(
            floatArrayOf(10f, 1f, 9f),
            floatArrayOf(2f, 8f, 9f),
            floatArrayOf(9f, 9f, 1f),
        )
        val res = MorphIconEngine.solveMinAssignment(cost)
        assertEquals(1, res[0])
        assertEquals(0, res[1])
        assertEquals(2, res[2])
    }
}
