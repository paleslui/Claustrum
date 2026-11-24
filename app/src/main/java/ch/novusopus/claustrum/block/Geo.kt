package ch.novusopus.claustrum.block

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances on the Earth's surface, for location conditions. Metres; a sphere is close enough at these scales. */
object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance between [a] and [b] (haversine). */
    fun distanceM(a: LatLon, b: LatLon): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).let { it * it } + cos(lat1) * cos(lat2) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    fun inside(point: LatLon, center: LatLon, radiusM: Int) = distanceM(point, center) <= radiusM
}
