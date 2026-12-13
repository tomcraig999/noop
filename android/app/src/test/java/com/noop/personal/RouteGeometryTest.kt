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

    @Test
    fun theWorldMapPositionsMatchTheStandardStreetMapProjection() {
        assertEquals(0.5, RouteGeometry.worldX(0.0), 1e-12)
        assertEquals(0.5, RouteGeometry.worldY(0.0), 1e-12)
        assertEquals(0.25, RouteGeometry.worldX(-90.0), 1e-12)
        assertTrue("north is nearer the top", RouteGeometry.worldY(51.5) < RouteGeometry.worldY(0.0))
        // Known tile: central London at zoom 10 is column 511, row 340.
        assertEquals(511, Math.floor(RouteGeometry.worldX(-0.1276) * 1024).toInt())
        assertEquals(340, Math.floor(RouteGeometry.worldY(51.5072) * 1024).toInt())
        // And another, well away from it: Sydney at zoom 10 is column 942, row 614.
        assertEquals(942, Math.floor(RouteGeometry.worldX(151.2093) * 1024).toInt())
        assertEquals(614, Math.floor(RouteGeometry.worldY(-33.8688) * 1024).toInt())
    }

    @Test
    fun theTilesCoverTheCanvasAndSitWhereTheRouteDoes() {
        for (metres in listOf(800.0, 3000.0, 21_000.0)) {
            val layout = RouteGeometry.layout(listOf(north(0.0), north(metres), east(metres * 0.6, metres)), 1080f, 660f, 80f)!!
            val tiles = RouteGeometry.tiles(layout, 1080f, 660f)
            assertTrue("between 1 and ${RouteGeometry.MAX_TILES} tiles for $metres, was ${tiles.size}", tiles.size in 1..RouteGeometry.MAX_TILES)
            assertTrue(tiles.all { it.z == tiles[0].z && it.z in 0..RouteGeometry.MAX_ZOOM })
            // Every corner of the canvas falls inside some tile.
            for ((cx, cy) in listOf(0f to 0f, 1079f to 0f, 0f to 659f, 1079f to 659f)) {
                assertTrue(tiles.any { cx >= it.left && cx < it.left + it.size && cy >= it.top && cy < it.top + it.size })
            }
            // The tile the start point lies in is the tile the projection says it should be.
            val n = 1 shl tiles[0].z
            val start = tiles.single { layout.start.first >= it.left && layout.start.first < it.left + it.size && layout.start.second >= it.top && layout.start.second < it.top + it.size }
            assertEquals(Math.floor(RouteGeometry.worldX(lon0) * n).toInt(), start.x)
            assertEquals(Math.floor(RouteGeometry.worldY(lat0) * n).toInt(), start.y)
            // A longer route is drawn from a coarser map.
        }
        val short = RouteGeometry.tiles(RouteGeometry.layout(listOf(north(0.0), north(800.0)), 1080f, 660f, 80f)!!, 1080f, 660f)[0].z
        val long = RouteGeometry.tiles(RouteGeometry.layout(listOf(north(0.0), north(21_000.0)), 1080f, 660f, 80f)!!, 1080f, 660f)[0].z
        assertTrue(short > long)
    }

    @Test
    fun heartRateShadingRunsFromTheLowestKilometreToTheHighest() {
        val hr = mapOf(1 to 120, 2 to 150, 3 to 160)
        assertEquals(0.35, RouteGeometry.heartTone(1, hr)!!, 1e-9)
        assertEquals(1.0, RouteGeometry.heartTone(3, hr)!!, 1e-9)
        assertEquals(0.35 + 0.65 * 30 / 40, RouteGeometry.heartTone(2, hr)!!, 1e-9)
        assertNull(RouteGeometry.heartTone(9, hr))
        assertEquals(1.0, RouteGeometry.heartTone(1, mapOf(1 to 150, 2 to 150))!!, 1e-9)
    }

    @Test
    fun mapTilesAreQuietedAndTurnedDarkForADarkTheme() {
        fun apply(m: FloatArray, r: Float, g: Float, b: Float) = (0..2).map { row -> m[row * 5] * r + m[row * 5 + 1] * g + m[row * 5 + 2] * b + m[row * 5 + 4] }
        val light = RouteGeometry.tileTint(dark = false)
        assertEquals(listOf(255f, 255f, 255f), apply(light, 255f, 255f, 255f).map { Math.round(it).toFloat() })
        val red = apply(light, 255f, 0f, 0f)
        assertTrue("a strong colour is pulled most of the way to grey", red[0] - red[1] < 80f && red[0] > red[1])
        val darkTint = RouteGeometry.tileTint(dark = true)
        assertEquals("white paper becomes black", listOf(0f, 0f, 0f), apply(darkTint, 255f, 255f, 255f).map { Math.round(it).toFloat() })
        assertEquals("black lettering becomes white", listOf(255f, 255f, 255f), apply(darkTint, 0f, 0f, 0f).map { Math.round(it).toFloat() })
    }

    @Test
    fun theSharedPictureCarriesTheWorkoutsFigures() {
        val row = com.noop.data.WorkoutRow(deviceId = "d", startTs = 1_700_600_000L, endTs = 1_700_600_000L + 2532, sport = "Running", source = "manual", avgHr = 151, distanceM = 6550.0)
        assertEquals(
            listOf("Distance" to "6.55 km", "Time" to "42:12", "Pace" to "6:27 /km", "Avg heart rate" to "151 bpm"),
            RoutePicture.stats(row, null).map { it.label to it.value },
        )
        val run = PaceRun(1_700_600_000_000L, 1812, 5400.0, 321, 330)
        assertEquals("Running pace" to "5:36 /km", RoutePicture.stats(row, run).map { it.label to it.value }[2])
        assertEquals(listOf("Time"), RoutePicture.stats(row.copy(distanceM = null, avgHr = null), null).map { it.label })
        assertEquals("1:02:12", RoutePicture.clock(3732))
        assertEquals("0:58", RoutePicture.clock(58))
        assertEquals("https://tile.openstreetmap.org/15/16370/10894.png", MapTileStore.url(15, 16370, 10894))
        assertTrue(MapTileStore.fresh(6L * 86_400_000L))
        assertTrue("past a month the server is asked again", !MapTileStore.fresh(31L * 86_400_000L))
    }
}
