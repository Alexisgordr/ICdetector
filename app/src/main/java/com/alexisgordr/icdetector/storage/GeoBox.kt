package com.alexisgordr.icdetector.storage

import kotlin.math.cos

/**
 * 3.2.0 — Latitude/longitude box around a point, to select rows NEAR a position in SQL.
 *
 * The H13 power baseline and the RF fingerprint took the newest 200 rows of a cell and only then
 * kept the ones near the current position. A cell with 200 recent rows at home returned almost
 * nothing anywhere else: H13 went N/A at a second place although weeks of samples existed for it,
 * and was then rebuilt from the first five new rows. The same bug was fixed for H11 in v2.1. With
 * the box in the WHERE clause, the limit applies to the rows of the zone.
 *
 * The box is a superset of the circle (rows in its corners are dropped later by the exact distance)
 * and 10 % wider, so a rounding at the edge never loses a row. Not valid across the antimeridian or
 * at the poles; there it widens to every longitude rather than lose rows.
 */
object GeoBox {
    data class Box(val latMin: Double, val latMax: Double, val lonMin: Double, val lonMax: Double) {
        /** In the order of [SQL]. */
        fun args(): Array<String> = arrayOf(latMin.toString(), latMax.toString(), lonMin.toString(), lonMax.toString())
    }

    private const val METERS_PER_DEGREE = 111_195.0
    private const val MARGIN = 1.1

    fun around(lat: Double, lon: Double, radiusMeters: Double): Box {
        val dLat = radiusMeters * MARGIN / METERS_PER_DEGREE
        val cosLat = cos(Math.toRadians(lat))
        val dLon = if (cosLat < 0.01) 360.0 else radiusMeters * MARGIN / (METERS_PER_DEGREE * cosLat)
        val lonMin = lon - dLon
        val lonMax = lon + dLon
        val wraps = lonMin < -180.0 || lonMax > 180.0
        return Box(
            latMin = (lat - dLat).coerceAtLeast(-90.0), latMax = (lat + dLat).coerceAtMost(90.0),
            lonMin = if (wraps) -180.0 else lonMin, lonMax = if (wraps) 180.0 else lonMax
        )
    }

    /** WHERE fragment for the columns [lat] and [lon]; four parameters, see [Box.args]. */
    fun sql(lat: String, lon: String): String = "$lat BETWEEN ? AND ? AND $lon BETWEEN ? AND ?"
}
