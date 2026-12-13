package app.chennaitwo.data

import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.RouteStop
import app.chennaitwo.api.VehicleMode
import kotlin.test.Test
import kotlin.test.assertEquals

class OverlayColorsTest {
    private fun route(vararg colors: String?) =
        RouteDetails(code = "r", stops = colors.mapIndexed { i, c -> RouteStop(code = "s$i", lat = 13.0, lon = 80.0, color = c) })

    @Test
    fun busesCycleThePalette() {
        assertEquals(OverlayColors.palette[0], OverlayColors.colorFor(route(null), 0, VehicleMode.BUS))
        assertEquals(OverlayColors.palette[0], OverlayColors.colorFor(route(null), OverlayColors.palette.size, VehicleMode.BUS))
        assertEquals(OverlayColors.palette[3], OverlayColors.colorFor(route("#000092"), 3, VehicleMode.BUS)) // bus ignores stop colours
    }

    @Test
    fun metroUsesItsLineColourWhenPresent() {
        assertEquals("#000092", OverlayColors.colorFor(route(null, "", "#000092"), 4, VehicleMode.METRO))
        assertEquals(OverlayColors.palette[4], OverlayColors.colorFor(route(null), 4, VehicleMode.METRO))
    }
}
