package com.noop.personal

import com.noop.analytics.RouteMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

/** The route drawing's geometry: fit, true scale, kilometre cuts and the scale bar. */
class RouteGeometryTest {

    private val lat0 = 51.5
    private val lon0 = -0.1
    private fun north(metres: Double) = RouteMath.LatLng(lat0 + metres / 111_320.0, lon0)
    private fun east(metres: Double, northMetres: Double = 0.0) =
        RouteMath.LatLng(lat0 + northMetres / 111_320.0, lon0 + metres / (111_320.0 * cos(Math.toRadians(lat0))))

    @Test
    fun theRouteFitsTheCanvasWithNorthUpAndEastRight() {
        // 2 km north, then 1 km east.
        val layout = RouteGeometry.layout(listOf(north(0.0), north(2000.0), east(1000.0, 2000.0)), 400f, 300f, 20f)!!
        val all = layout.pieces.flatMap { listOf(it.x1 to it.y1, it.x2 to it.y2) }
        assertTrue(all.all { it.first in 19.9f..380.1f && it.second in 19.9f..280.1f })
        assertTrue("going north moves up the canvas", layout.pieces.first().y2 < layout.pieces.first().y1)
        assertTrue("going east moves right", layout.finish.first > layout.start.first)
        assertEquals(3000.0, layout.totalMetres, 15.0)
        // True to scale: 2 km of height and 1 km of width are drawn 2 to 1.
        val heightPx = layout.start.second - layout.finish.second
        val widthPx = layout.finish.first - layout.start.first
        assertEquals(2.0, (heightPx / widthPx).toDouble(), 0.02)
        assertEquals(2000.0 / heightPx, layout.metresPerPixel, 0.1)
    }

    @Test
    fun theLineIsCutAtEveryWholeKilometre() {
        // Several lengths, each giving its own marks: the cuts follow the distance, not the points.
        for (metres in listOf(2500.0, 3200.0, 6550.0)) {
            val layout = RouteGeometry.layout(listOf(north(0.0), north(metres)), 300f, 600f, 20f)!!
            val whole = (metres / 1000).toInt()
            assertEquals("marks for $metres", (1..whole).toList(), layout.marks.map { it.km })
            assertEquals((1..whole + 1).toList(), layout.pieces.map { it.km })
            // Marks are evenly spaced up a straight line.
            val ys = listOf(layout.start.second) + layout.marks.map { it.y }
            val gaps = ys.zipWithNext { a, b -> a - b }
            assertTrue(gaps.all { abs(it - gaps[0]) < 0.5f })
            assertEquals(metres, layout.pieces.last().endMetres, metres * 0.005)
        }
    }

    @Test
    fun aRouteWithNothingToDrawGivesNothing() {
        assertNull(RouteGeometry.layout(listOf(north(0.0)), 300f, 300f, 20f))
        assertNull("no ground covered", RouteGeometry.layout(listOf(north(0.0), north(0.0)), 300f, 300f, 20f))
        assertNull("no room", RouteGeometry.layout(listOf(north(0.0), north(500.0)), 30f, 300f, 20f))
    }

    @Test
    fun theScaleBarIsTheLongestRoundLengthThatFits() {
        assertEquals(500, RouteGeometry.scaleBar(10.0, 90f)!!.first)
        assertEquals(50f, RouteGeometry.scaleBar(10.0, 90f)!!.second, 1e-4f)
        assertEquals(1000, RouteGeometry.scaleBar(10.0, 100f)!!.first)
        assertEquals(100, RouteGeometry.scaleBar(1.5, 90f)!!.first)
        assertNull("too zoomed in for any round length", RouteGeometry.scaleBar(0.2, 90f))
        assertEquals(10_000, RouteGeometry.scaleBar(1000.0, 10f)!!.first)
        assertNull(RouteGeometry.scaleBar(0.0, 10f))
        assertEquals("500 m", RouteGeometry.scaleLabel(500))
        assertEquals("2 km", RouteGeometry.scaleLabel(2000))
    }

    @Test
    fun aFasterKilometreIsDrawnStrongerAndAWalkedOneIsNotToned() {
        val paces = mapOf(1 to 600.0, 2 to 350.0, 3 to 322.0, 4 to 384.0)
        assertNull("walked", RouteGeometry.tone(1, paces, 420))
        assertEquals(1.0, RouteGeometry.tone(3, paces, 420)!!, 1e-9)
        assertEquals(0.35, RouteGeometry.tone(4, paces, 420)!!, 1e-9)
        assertTrue(RouteGeometry.tone(2, paces, 420)!! in 0.36..0.99)
        assertNull("no time recorded for that kilometre", RouteGeometry.tone(7, paces, 420))
    }
}
