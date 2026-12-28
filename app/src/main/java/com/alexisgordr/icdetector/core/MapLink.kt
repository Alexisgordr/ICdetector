package com.alexisgordr.icdetector.core

import java.util.Locale

/**
 * 3.2.0 — Opening a stored position on a map.
 *
 * The history's map button opened https://www.openstreetmap.org with the full-precision position in
 * the URL, with no warning: the only place where the app handed a position to a third party. It now
 * asks first and prefers a `geo:` link, which a map app on the phone (possibly offline) handles
 * without any web request made by this app. The web link stays as a fallback the user is told about.
 */
object MapLink {
    /** RFC 5870 `geo:` URI with a marker query, as map apps expect. Null if the position is not valid. */
    fun geoUri(lat: Double?, lon: Double?): String? {
        if (!valid(lat, lon)) return null
        val p = "${coordinate(lat!!)},${coordinate(lon!!)}"
        return "geo:$p?q=$p"
    }

    fun webUri(lat: Double?, lon: Double?): String? {
        if (!valid(lat, lon)) return null
        return "https://www.openstreetmap.org/?mlat=${coordinate(lat!!)}&mlon=${coordinate(lon!!)}&zoom=15"
    }

    fun valid(lat: Double?, lon: Double?): Boolean =
        lat != null && lon != null && !lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0

    /** Six decimals (about 0.1 m), always with a dot whatever the phone's language. */
    private fun coordinate(value: Double): String = String.format(Locale.ROOT, "%.6f", value)
}
