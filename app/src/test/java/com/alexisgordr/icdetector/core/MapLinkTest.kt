package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 3.2.0 — Map links built from a stored position. */
class MapLinkTest {

    @Test fun `geo link with marker`() {
        assertEquals("geo:42.827100,-1.645800?q=42.827100,-1.645800", MapLink.geoUri(42.8271, -1.6458))
    }

    @Test fun `web link is the OpenStreetMap one`() {
        assertEquals("https://www.openstreetmap.org/?mlat=42.827100&mlon=-1.645800&zoom=15", MapLink.webUri(42.8271, -1.6458))
    }

    @Test fun `no link without a valid position`() {
        assertNull(MapLink.geoUri(null, 1.0))
        assertNull(MapLink.geoUri(1.0, null))
        assertNull(MapLink.webUri(null, null))
        assertNull(MapLink.geoUri(Double.NaN, 1.0))
        assertNull(MapLink.geoUri(91.0, 0.0))
        assertNull(MapLink.webUri(0.0, -181.0))
        assertFalse(MapLink.valid(-90.01, 0.0))
        assertTrue(MapLink.valid(-90.0, 180.0))
        assertTrue(MapLink.valid(0.0, 0.0))
    }

    @Test fun `the decimal separator is a dot in every language`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es-ES"))
            assertEquals("geo:42.500000,-1.250000?q=42.500000,-1.250000", MapLink.geoUri(42.5, -1.25))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `six decimals, no more precision than stored needs`() {
        assertEquals("geo:42.123457,-1.000000?q=42.123457,-1.000000", MapLink.geoUri(42.1234567891, -1.0))
    }
}
