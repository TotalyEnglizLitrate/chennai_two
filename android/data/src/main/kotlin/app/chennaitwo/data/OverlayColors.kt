package app.chennaitwo.data

import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.VehicleMode

/** Route colours for the search overlay: readable on the basemap, same palette as the web app. */
object OverlayColors {
    val palette = listOf(
        "#e6194b", "#3cb44b", "#4363d8", "#f58231", "#911eb4",
        "#42d4f4", "#f032e6", "#9a6324", "#808000", "#008080",
    )

    /** Metro stops carry their line's colour (Blue, Green...): use it. Buses cycle the palette. */
    fun colorFor(route: RouteDetails, index: Int, mode: VehicleMode): String =
        (if (mode == VehicleMode.BUS) null else route.stops.firstNotNullOfOrNull { it.color?.takeIf(String::isNotBlank) })
            ?: palette[index % palette.size]
}
