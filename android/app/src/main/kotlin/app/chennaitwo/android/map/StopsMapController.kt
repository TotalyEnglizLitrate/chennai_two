package app.chennaitwo.android.map

import android.graphics.PointF
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.animation.LinearInterpolator
import app.chennaitwo.api.LiveRouteVehicle
import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.data.LiveBuses
import app.chennaitwo.data.StopIndex
import app.chennaitwo.data.VehicleAnimator
import app.chennaitwo.data.VehiclePose
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.not
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconRotate
import org.maplibre.android.style.layers.PropertyFactory.iconRotationAlignment
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.android.style.layers.PropertyFactory.textOptional
import org.maplibre.android.style.layers.PropertyFactory.visibility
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
    private val onVehicleTapped: (String) -> Unit = {},
) {
    private var route: RouteDetails? = null
    private val animator = VehicleAnimator()
    private var glide: ValueAnimator? = null
    private var lastPoses: List<VehiclePose> = emptyList()
    private var stopsVisible = true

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

    /** Shows one route (line + its stops) and hides the all-stops backdrop; null brings the backdrop back. */
    fun showRoute(route: RouteDetails?, fit: Boolean = true) {
        this.route = route
        stopsVisible = route == null
        map.getStyle { style ->
            applyRoute(style)
            applyVisibility(style)
        }
        if (route != null && fit && route.stops.isNotEmpty()) {
            val b = LatLngBounds.Builder()
            route.stops.forEach { b.include(LatLng(it.lat, it.lon)) }
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 120), 600)
        }
    }

    /** Buses glide from where they are drawn to each new fix over the poll interval, instead of jumping. */
    fun showVehicles(vehicles: List<LiveRouteVehicle>) {
        glide?.cancel()
        val poses = vehicles.mapNotNull { v -> v.position?.let { VehiclePose(v.number, it.lat, it.lon, v.bearing) } }
        animator.setTargets(poses)
        if (poses.isEmpty()) {
            lastPoses = emptyList()
            map.getStyle { applyVehicles(it) }
            return
        }
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GLIDE_MS
            interpolator = LinearInterpolator()
            // ValueAnimator ticks on the display's vsync, so this redraws at the screen's current
            // refresh rate (60, 90, 120 Hz...) with the position taken from elapsed time.
            addUpdateListener { a ->
                lastPoses = animator.poseAt(a.animatedFraction.toDouble())
                map.getStyle { applyVehicles(it) }
            }
            start()
        }
    }

    /** Stops the glide; call when the map view goes away. */
    fun stop() {
        glide?.cancel()
    }

    fun flyTo(stop: StopMasterEntry, zoom: Double = 16.0) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(stop.lt, stop.ln)).zoom(zoom).build()), 600)
    }

    private fun onTap(point: PointF) {
        val hits = map.queryRenderedFeatures(point, LIVE, CLUSTERS, STOPS, ROUTE_STOPS)
        val feature = hits.firstOrNull()
        when {
            feature == null -> onStopTapped(null)
            feature.hasProperty("n") -> onVehicleTapped(feature.getStringProperty("n"))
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

    private fun lineFeature(r: RouteDetails): String {
        val coords = r.stops.sortedBy { it.sequenceNum }.map { JsonArray(listOf(JsonPrimitive(it.lon), JsonPrimitive(it.lat))) }
        return JsonObject(mapOf(
            "type" to JsonPrimitive("Feature"),
            "geometry" to JsonObject(mapOf("type" to JsonPrimitive("LineString"), "coordinates" to JsonArray(coords))),
            "properties" to JsonObject(emptyMap()),
        )).toString()
    }

    private fun pointCollection(points: List<Triple<Double, Double, Map<String, JsonPrimitive>>>): String =
        JsonObject(mapOf(
            "type" to JsonPrimitive("FeatureCollection"),
            "features" to JsonArray(points.map { (lat, lon, props) ->
                JsonObject(mapOf(
                    "type" to JsonPrimitive("Feature"),
                    "geometry" to JsonObject(mapOf("type" to JsonPrimitive("Point"), "coordinates" to JsonArray(listOf(JsonPrimitive(lon), JsonPrimitive(lat))))),
                    "properties" to JsonObject(props),
                ))
            }),
        )).toString()

    private fun applyRoute(style: Style) {
        val r = route
        style.getSourceAs<GeoJsonSource>(ROUTE_LINE_SRC)?.setGeoJson(if (r == null) EMPTY else lineFeature(r))
        style.getSourceAs<GeoJsonSource>(ROUTE_STOPS_SRC)?.setGeoJson(
            if (r == null) EMPTY else pointCollection(r.stops.map { Triple(it.lat, it.lon, mapOf("cd" to JsonPrimitive(it.code))) }),
        )
    }

    private fun applyVehicles(style: Style) {
        style.getSourceAs<GeoJsonSource>(LIVE_SRC)?.setGeoJson(liveJson(lastPoses))
    }

    /** Built by hand: this runs every display frame while buses glide, so it avoids building JSON trees. */
    private fun liveJson(poses: List<VehiclePose>): String {
        val sb = StringBuilder(64 + poses.size * 96).append("""{"type":"FeatureCollection","features":[""")
        poses.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append("""{"type":"Feature","geometry":{"type":"Point","coordinates":[""").append(p.lon).append(',').append(p.lat)
                .append("""]},"properties":{"n":"""")
            p.number.forEach { c -> if (c == '"' || c == '\\') sb.append('\\'); sb.append(c) }
            sb.append("""","bearing":""").append(p.bearing).append("}}")
        }
        return sb.append("]}").toString()
    }

    private fun applyVisibility(style: Style) {
        val v = if (stopsVisible) Property.VISIBLE else Property.NONE
        listOf(CLUSTERS, CLUSTER_COUNT, STOPS).forEach { style.getLayer(it)?.setProperties(visibility(v)) }
    }

    private fun arrowBitmap(): Bitmap {
        val size = 64
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val path = Path().apply { moveTo(size / 2f, 4f); lineTo(size - 10f, size - 8f); lineTo(size / 2f, size - 20f); lineTo(10f, size - 8f); close() }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.parseColor("#3d59a1") })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f; strokeJoin = Paint.Join.ROUND
        })
        return bmp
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
        installRouteAndLive(style)
    }

    private fun installRouteAndLive(style: Style) {
        style.addImage(ARROW, arrowBitmap())
        style.addSource(GeoJsonSource(ROUTE_LINE_SRC, EMPTY))
        style.addSource(GeoJsonSource(ROUTE_STOPS_SRC, EMPTY))
        style.addSource(GeoJsonSource(LIVE_SRC, EMPTY))
        // The route sits under the stop dots, the buses over everything.
        style.addLayerBelow(
            LineLayer(ROUTE_LINE, ROUTE_LINE_SRC).withProperties(
                lineColor(Expression.color(android.graphics.Color.parseColor("#7aa2f7"))),
                lineWidth(5f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
            CLUSTERS,
        )
        style.addLayer(
            CircleLayer(ROUTE_STOPS, ROUTE_STOPS_SRC).withProperties(
                circleColor(Expression.color(android.graphics.Color.WHITE)),
                circleStrokeColor(Expression.color(android.graphics.Color.parseColor("#3d59a1"))),
                circleStrokeWidth(2f),
                circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10, 2.5f), Expression.stop(16, 6f))),
            ),
        )
        style.addLayer(
            SymbolLayer(LIVE, LIVE_SRC).withProperties(
                iconImage(ARROW),
                iconRotate(get("bearing")),
                iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                iconAllowOverlap(true), iconIgnorePlacement(true),
                iconSize(0.7f),
                textField(get("n")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(11f),
                textOffset(arrayOf(0f, 1.6f)),
                textColor(Expression.color(android.graphics.Color.parseColor("#1a1b26"))),
                textHaloColor(Expression.color(android.graphics.Color.WHITE)),
                textHaloWidth(1.5f),
                textOptional(true),
            ),
        )
        applyRoute(style)
        applyVehicles(style)
        applyVisibility(style)
    }

    private companion object {
        const val GLIDE_MS = LiveBuses.INTERVAL_MS - 500
        const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
        const val ARROW = "bus-arrow"
        const val ROUTE_LINE_SRC = "route-line-src"
        const val ROUTE_STOPS_SRC = "route-stops-src"
        const val LIVE_SRC = "live-src"
        const val ROUTE_LINE = "route-line"
        const val ROUTE_STOPS = "route-stops"
        const val LIVE = "live-buses"
        const val SOURCE = "stops"
        const val CLUSTERS = "stops-clusters"
        const val CLUSTER_COUNT = "stops-cluster-count"
        const val STOPS = "stops-dots"
        // Above this zoom stops are individual dots; at or below it they group into count bubbles.
        const val CLUSTER_MAX_ZOOM = 15
    }
}
