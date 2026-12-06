package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Spherical
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Topocentric
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.rotationEqjEqd
import java.time.Instant

internal data class SkyMapStar(val id: Int, val direction: Spherical, val magnitude: Float) {
    constructor(id: Int, raHours: Double, decDegrees: Double, magnitude: Float) :
        this(id, Spherical(decDegrees, raHours * 15, 1.0), magnitude)
}

// Selected positions and visual magnitudes from the Bright Star Catalogue (V/50), epoch J2000.
private val brightMapStars = listOf(
    SkyMapStar(21, 0.152972, 59.149722, 2.27f), // 11Bet Cas
    SkyMapStar(168, 0.675139, 56.537222, 2.23f), // 18Alp Cas
    SkyMapStar(264, 0.945139, 60.716667, 2.47f), // 27Gam Cas
    SkyMapStar(403, 1.430278, 60.235278, 2.68f), // 37Del Cas
    SkyMapStar(424, 2.530194, 89.264167, 2.02f), // 1Alp UMi
    SkyMapStar(472, 1.628583, -57.236667, 0.46f), // Alp Eri
    SkyMapStar(542, 1.906583, 63.670000, 3.38f), // 45Eps Cas
    SkyMapStar(1457, 4.598667, 16.509167, 0.85f), // 87Alp Tau
    SkyMapStar(1708, 5.278167, 45.998056, 0.08f), // 13Alp Aur
    SkyMapStar(1713, 5.242306, -8.201667, 0.12f), // 19Bet Ori
    SkyMapStar(1790, 5.418861, 6.349722, 1.64f), // 24Gam Ori
    SkyMapStar(1852, 5.533444, -0.299167, 2.23f), // 34Del Ori
    SkyMapStar(1903, 5.603556, -1.201944, 1.70f), // 46Eps Ori
    SkyMapStar(1948, 5.679306, -1.942778, 2.05f), // 50Zet Ori
    SkyMapStar(2004, 5.795944, -9.669722, 2.06f), // 53Kap Ori
    SkyMapStar(2061, 5.919528, 7.406944, 0.50f), // 58Alp Ori
    SkyMapStar(2326, 6.399194, -52.695833, -0.72f), // Alp Car
    SkyMapStar(2491, 6.752472, -16.716111, -1.46f), // 9Alp CMa
    SkyMapStar(2891, 7.576667, 31.888333, 1.98f), // 66Alp Gem
    SkyMapStar(2943, 7.655028, 5.225000, 0.38f), // 10Alp CMi
    SkyMapStar(2990, 7.755250, 28.026111, 1.14f), // 78Bet Gem
    SkyMapStar(3982, 10.139528, 11.967222, 1.35f), // 32Alp Leo
    SkyMapStar(4295, 11.030694, 56.382500, 2.37f), // 48Bet UMa
    SkyMapStar(4301, 11.062139, 61.750833, 1.79f), // 50Alp UMa
    SkyMapStar(4554, 11.897167, 53.694722, 2.44f), // 64Gam UMa
    SkyMapStar(4656, 12.252417, -58.748889, 2.80f), // Del Cru
    SkyMapStar(4660, 12.257111, 57.032500, 3.31f), // 69Del UMa
    SkyMapStar(4730, 12.443306, -63.099167, 1.33f), // Alp1Cru
    SkyMapStar(4763, 12.519417, -57.113333, 1.63f), // Gam Cru
    SkyMapStar(4853, 12.795333, -59.688611, 1.25f), // Bet Cru
    SkyMapStar(4905, 12.900472, 55.959722, 1.77f), // 77Eps UMa
    SkyMapStar(5054, 13.398750, 54.925278, 2.27f), // 79Zet UMa
    SkyMapStar(5056, 13.419889, -11.161389, 0.98f), // 67Alp Vir
    SkyMapStar(5191, 13.792333, 49.313333, 1.86f), // 85Eta UMa
    SkyMapStar(5340, 14.261028, 19.182500, -0.04f), // 16Alp Boo
    SkyMapStar(5459, 14.659972, -60.835278, -0.01f), // Alp1Cen
    SkyMapStar(6134, 16.490111, -26.431944, 0.96f), // 21Alp Sco
    SkyMapStar(7001, 18.615639, 38.783611, 0.03f), // 3Alp Lyr
    SkyMapStar(7557, 19.846389, 8.868333, 0.77f), // 53Alp Aql
    SkyMapStar(7924, 20.690528, 45.280278, 1.25f), // 50Alp Cyg
    SkyMapStar(8728, 22.960861, -29.622222, 1.16f) // 24Alp PsA
)

// Draw recognizable patterns using catalogue IDs, with no constellation boundary approximation.
internal val skyMapOutlines = listOf(
    listOf(21, 168, 264, 403, 542), // Cassiopeia
    listOf(4301, 4295, 4554, 4660, 4301), // Big Dipper
    listOf(4660, 4905, 5054, 5191),
    listOf(1790, 2061, 1948, 2004, 1713, 1852, 1790), // Orion
    listOf(1852, 1903, 1948),
    listOf(7001, 7924, 7557, 7001), // Summer Triangle
    listOf(4730, 4763), // Southern Cross
    listOf(4656, 4853)
)

internal fun skyMapStars(place: PlannerPlace, now: Instant): List<Pair<SkyMapStar, Topocentric>> {
    val time = Time.fromMillisecondsSince1970(now.toEpochMilli())
    val rotation = rotationEqjEqd(time)
    val observer = place.observer
    return brightMapStars.map { star ->
        val coordinates = rotation.rotate(star.direction.toVector(time)).toEquatorial()
        star to horizon(time, observer, coordinates.ra, coordinates.dec, Refraction.None)
    }
}
