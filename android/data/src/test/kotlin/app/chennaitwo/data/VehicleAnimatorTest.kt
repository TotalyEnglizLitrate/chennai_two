package app.chennaitwo.data

import kotlin.test.Test
import kotlin.test.assertEquals

class VehicleAnimatorTest {
    private fun pose(n: String, lat: Double, lon: Double, b: Double = 0.0) = VehiclePose(n, lat, lon, b)
    private fun List<VehiclePose>.of(n: String) = single { it.number == n }

    @Test
    fun newBusesAppearAtTheirTarget() {
        val a = VehicleAnimator()
        a.setTargets(listOf(pose("J1", 13.0, 80.0, 90.0)))
        assertEquals(pose("J1", 13.0, 80.0, 90.0), a.poseAt(0.0).single())
    }

    @Test
    fun glidesLinearlyBetweenFixes() {
        val a = VehicleAnimator()
        a.setTargets(listOf(pose("J1", 13.000, 80.000)))
        a.poseAt(1.0)
        a.setTargets(listOf(pose("J1", 13.002, 80.004)))
        val mid = a.poseAt(0.5).of("J1")
        assertEquals(13.001, mid.lat, 1e-9)
        assertEquals(80.002, mid.lon, 1e-9)
        assertEquals(13.002, a.poseAt(1.0).of("J1").lat, 1e-9)
    }

    @Test
    fun aNewFixMidGlideStartsFromWhereTheBusIsDrawn() {
        val a = VehicleAnimator()
        a.setTargets(listOf(pose("J1", 13.000, 80.000)))
        a.poseAt(1.0)
        a.setTargets(listOf(pose("J1", 13.002, 80.000)))
        a.poseAt(0.5) // drawn at 13.001
        a.setTargets(listOf(pose("J1", 13.003, 80.000)))
        assertEquals(13.001, a.poseAt(0.0).of("J1").lat, 1e-9)
        assertEquals(13.002, a.poseAt(0.5).of("J1").lat, 1e-9)
    }

    @Test
    fun bearingTakesTheShortWayRound() {
        assertEquals(0.0, VehicleAnimator.lerpBearing(350.0, 10.0, 0.5), 1e-9)
        assertEquals(355.0, VehicleAnimator.lerpBearing(350.0, 10.0, 0.25), 1e-9)
        assertEquals(0.0, VehicleAnimator.lerpBearing(10.0, 350.0, 0.5), 1e-9)
        // A 180° turn is a tie: either way round is as short, but it must not stay put.
        assertEquals(true, VehicleAnimator.lerpBearing(0.0, 180.0, 0.5).let { it == 90.0 || it == 270.0 })
    }

    @Test
    fun longJumpsSnapInsteadOfSweeping() {
        val a = VehicleAnimator()
        a.setTargets(listOf(pose("J1", 13.00, 80.00)))
        a.poseAt(1.0)
        a.setTargets(listOf(pose("J1", 13.05, 80.00))) // ~5.5 km
        assertEquals(13.05, a.poseAt(0.0).of("J1").lat, 1e-9)
    }

    @Test
    fun goneBusesAreDroppedAndFractionIsClamped() {
        val a = VehicleAnimator()
        a.setTargets(listOf(pose("J1", 13.0, 80.0), pose("J2", 13.1, 80.1)))
        a.poseAt(1.0)
        a.setTargets(listOf(pose("J2", 13.1, 80.1)))
        assertEquals(listOf("J2"), a.poseAt(5.0).map { it.number })
        assertEquals(listOf("J2"), a.poseAt(-1.0).map { it.number })
    }
}
