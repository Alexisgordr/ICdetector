package com.alexisgordr.icdetector.storage

import com.alexisgordr.icdetector.core.CellGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2.0 — The box used to select rows near a position before the row limit applies. */
class GeoBoxTest {
    private val lat = 42.827; private val lon = -1.646

    @Test fun `the box contains every point of the circle`() {
        val box = GeoBox.around(lat, lon, 500.0)
        // Points at 500 m in the four directions and the diagonals.
        val dLat = 500.0 / 111_195.0
        val dLon = dLat / Math.cos(Math.toRadians(lat))
        listOf(1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0, 0.7 to 0.7, -0.7 to -0.7).forEach { (a, b) ->
            val pLat = lat + a * dLat; val pLon = lon + b * dLon
            assertTrue("($a, $b)", pLat in box.latMin..box.latMax && pLon in box.lonMin..box.lonMax)
            assertTrue(CellGeometry.distanceMeters(lat, lon, pLat, pLon) <= 500.5)
        }
    }

    @Test fun `it is not much larger than needed`() {
        val box = GeoBox.around(lat, lon, 500.0)
        assertTrue(CellGeometry.distanceMeters(lat, lon, box.latMax, lon) in 500.0..600.0)
        assertTrue(CellGeometry.distanceMeters(lat, lon, lat, box.lonMax) in 500.0..600.0)
        // A point 2 km away is outside.
        assertTrue(lat + 2_000.0 / 111_195.0 > box.latMax)
    }

    @Test fun `longitude widens with latitude and gives up near the poles`() {
        val equator = GeoBox.around(0.0, 10.0, 1_000.0)
        val north = GeoBox.around(60.0, 10.0, 1_000.0)
        assertTrue((north.lonMax - north.lonMin) > 1.9 * (equator.lonMax - equator.lonMin))
        val pole = GeoBox.around(89.9, 10.0, 1_000.0)
        assertEquals(-180.0, pole.lonMin, 0.0); assertEquals(180.0, pole.lonMax, 0.0)
        assertTrue(pole.latMax <= 90.0)
    }

    @Test fun `across the antimeridian it keeps every longitude instead of losing rows`() {
        val box = GeoBox.around(10.0, 179.999, 1_000.0)
        assertEquals(-180.0, box.lonMin, 0.0); assertEquals(180.0, box.lonMax, 0.0)
    }

    @Test fun `sql and arguments go in the same order`() {
        assertEquals("lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?", GeoBox.sql("lat", "lon"))
        val box = GeoBox.around(lat, lon, 500.0)
        assertEquals(listOf(box.latMin, box.latMax, box.lonMin, box.lonMax).map { it.toString() }, box.args().toList())
    }
}
