package app.chennaitwo.android.map

import android.graphics.PointF
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.data.StopIndex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.not
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** Mode colours as on the web map: fill / outline picked to stay distinct on any tile colour. */
object StopColours {
    const val BUS_FILL = "#00d9ff"; const val BUS_OUTLINE = "#005fcc"
    const val METRO_FILL = "#ffa000"; const val METRO_OUTLINE = "#7a4a00"
    const val SUBWAY_FILL = "#e040fb"; const val SUBWAY_OUTLINE = "#6a1b9a"
}

/**
 * Draws every bus, metro and train stop as clustered dots on a MapLibre map and reports taps.
 * Re-installs its source and layers after every style change (a new style drops them).
 */
class StopsMapController(
    private val map: MapLibreMap,
    private val index: StopIndex,
    private val onStopTapped: (StopMasterEntry?) -> Unit,
) {
    private var modes: Set<String> = setOf("BUS", "METRO", "SUBWAY")
    private val byCode = index.stops.associateBy { it.cd }

    init {
        map.addOnMapClickListener { latLng ->
            onTap(map.projection.toScreenLocation(latLng))
            true
        }
    }

    fun setStyle(builder: Style.Builder) {
        map.setStyle(builder) { style -> install(style) }
    }

    fun setModes(modes: Set<String>) {
        this.modes = modes
        map.getStyle { style -> style.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(featureCollection()) }
    }

    fun flyTo(stop: StopMasterEntry, zoom: Double = 16.0) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(stop.lt, stop.ln)).zoom(zoom).build()), 600)
    }

    private fun onTap(point: PointF) {
        val hits = map.queryRenderedFeatures(point, CLUSTERS, STOPS)
        val feature = hits.firstOrNull()
        when {
            feature == null -> onStopTapped(null)
            feature.hasProperty("point_count") -> {
                val ll = map.projection.fromScreenLocation(point)
                map.animateCamera(CameraUpdateFactory.newLatLngZoom(ll, map.cameraPosition.zoom + 2), 400)
            }
            else -> onStopTapped(byCode[feature.getStringProperty("cd")])
        }
    }

    private fun featureCollection(): String {
        val features = index.stops.filter { it.vt in modes }.map { s ->
            buildJsonObject {
                put("type", "Feature")
                put("geometry", buildJsonObject {
                    put("type", "Point")
                    put("coordinates", JsonArray(listOf(JsonPrimitive(s.ln), JsonPrimitive(s.lt))))
                })
                put("properties", buildJsonObject { put("cd", s.cd); put("vt", s.vt) })
            }
        }
        return JsonObject(mapOf("type" to JsonPrimitive("FeatureCollection"), "features" to JsonArray(features))).toString()
    }

    private fun install(style: Style) {
        style.addSource(
            GeoJsonSource(
                SOURCE,
                featureCollection(),
                GeoJsonOptions().withCluster(true).withClusterRadius(50).withClusterMaxZoom(CLUSTER_MAX_ZOOM),
            ),
        )
        val byMode = { bus: String, metro: String, subway: String ->
            Expression.match(get("vt"), Expression.color(android.graphics.Color.parseColor(bus)),
                Expression.stop("METRO", Expression.color(android.graphics.Color.parseColor(metro))),
                Expression.stop("SUBWAY", Expression.color(android.graphics.Color.parseColor(subway))))
        }
        style.addLayer(
            CircleLayer(CLUSTERS, SOURCE).withFilter(has("point_count")).withProperties(
                circleColor(Expression.color(android.graphics.Color.parseColor("#3d59a1"))),
                circleStrokeColor(Expression.color(android.graphics.Color.WHITE)),
                circleStrokeWidth(2f),
                circleRadius(
                    Expression.step(get("point_count"), Expression.literal(14f),
                        Expression.stop(50, 18f), Expression.stop(200, 23f), Expression.stop(1000, 28f)),
                ),
            ),
        )
        style.addLayer(
            SymbolLayer(CLUSTER_COUNT, SOURCE).withFilter(has("point_count")).withProperties(
                textField(get("point_count_abbreviated")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(12f),
                textColor(Expression.color(android.graphics.Color.WHITE)),
            ),
        )
        style.addLayer(
            CircleLayer(STOPS, SOURCE).withFilter(not(has("point_count"))).withProperties(
                circleColor(byMode(StopColours.BUS_FILL, StopColours.METRO_FILL, StopColours.SUBWAY_FILL)),
                circleStrokeColor(byMode(StopColours.BUS_OUTLINE, StopColours.METRO_OUTLINE, StopColours.SUBWAY_OUTLINE)),
                circleStrokeWidth(1.5f),
                circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(),
                    Expression.stop(11, 3f), Expression.stop(16, 7f))),
            ),
        )
    }

    private companion object {
        const val SOURCE = "stops"
        const val CLUSTERS = "stops-clusters"
        const val CLUSTER_COUNT = "stops-cluster-count"
        const val STOPS = "stops-dots"
        // Above this zoom stops are individual dots; at or below it they group into count bubbles.
        const val CLUSTER_MAX_ZOOM = 15
    }
}
