package app.chennaitwo.android.map

import android.graphics.PointF
import android.view.MotionEvent
import java.util.EnumMap
import kotlin.math.hypot
import org.maplibre.android.maps.MapView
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
import app.chennaitwo.data.RouteOverlap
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
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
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
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.textAnchor
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textMaxWidth
import org.maplibre.android.style.layers.PropertyFactory.textOffset
import org.maplibre.android.style.layers.PropertyFactory.textOptional
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** A route to draw and the colour of its line and stop rings. */
data class OverlayRoute(val route: RouteDetails, val color: String)

/** The two pins of a pin search. */
enum class Pin(val label: String, val colour: String) {
    A("A", "#2e7d32"),
    B("B", "#c62828"),
}

/** The From / To stops of a stop-to-stop search, ringed and labelled on the map like the website. */
enum class StopRole(val label: String, val colour: String) {
    ORIGIN("From", "#2e7d32"),
    DESTINATION("To", "#c62828"),
}

/** Mode colours as on the web map: fill / outline picked to stay distinct on any tile colour. */
object StopColours {
    class Pair(val fill: String, val outline: String)
    fun of(mode: String) = when (mode) {
        "METRO" -> Pair(METRO_FILL, METRO_OUTLINE)
        "SUBWAY" -> Pair(SUBWAY_FILL, SUBWAY_OUTLINE)
        else -> Pair(BUS_FILL, BUS_OUTLINE)
    }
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
    private var routes: List<OverlayRoute> = emptyList()
    private val pins = EnumMap<Pin, LatLng>(Pin::class.java)
    private val selected = EnumMap<StopRole, StopMasterEntry>(StopRole::class.java)
    private var armed: Pin? = null
    private var dragging: Pin? = null
    private val animator = VehicleAnimator()
    private var glide: ValueAnimator? = null
    private var lastPoses: List<VehiclePose> = emptyList()
    private var stopsVisible = true
    private var userFix: UserFix? = null

    private var modes: Set<String> = setOf("BUS", "METRO", "SUBWAY")
    private val byCode = index.stops.associateBy { it.cd }

    init {
        map.addOnMapClickListener { latLng ->
            val pin = armed
            if (pin != null) {
                // The next tap places the armed pin instead of selecting whatever is under it.
                armed = null
                setPin(pin, latLng)
                onPinsChanged(pins[Pin.A], pins[Pin.B])
            } else {
                onTap(map.projection.toScreenLocation(latLng))
            }
            true
        }
    }

    fun setStyle(builder: Style.Builder) {
        map.setStyle(builder) { style -> install(style) }
    }

    fun setModes(modes: Set<String>) {
        this.modes = modes
        map.getStyle { style -> STOP_MODES.forEach { m -> style.getSourceAs<GeoJsonSource>(src(m))?.setGeoJson(featureCollection(m)) } }
    }

    /** Shows routes (lines + their stops) and hides the all-stops backdrop; an empty list brings it back. */
    fun showRoutes(routes: List<OverlayRoute>, fit: Boolean = true) {
        this.routes = routes
        stopsVisible = routes.isEmpty()
        map.getStyle { style ->
            applyRoute(style)
            applyVisibility(style)
        }
        val all = routes.flatMap { it.route.stops }
        if (fit && all.isNotEmpty()) {
            val b = LatLngBounds.Builder()
            all.forEach { b.include(LatLng(it.lat, it.lon)) }
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 120), 600)
        }
    }

    /** Called when a pin is placed or dropped on a new spot. */
    var onPinsChanged: (a: LatLng?, b: LatLng?) -> Unit = { _, _ -> }

    /** The next map tap places [pin] (null cancels). */
    fun arm(pin: Pin?) {
        armed = pin
    }

    /** Sets or removes pins from outside (clearing a search); does not call [onPinsChanged]. */
    fun setPins(a: LatLng?, b: LatLng?) {
        setPin(Pin.A, a)
        setPin(Pin.B, b)
    }

    /** Rings the From and To stops (null removes a ring). */
    fun setSelection(origin: StopMasterEntry?, destination: StopMasterEntry?) {
        selected.clear()
        origin?.let { selected[StopRole.ORIGIN] = it }
        destination?.let { selected[StopRole.DESTINATION] = it }
        map.getStyle { applySelection(it) }
    }

    private fun setPin(pin: Pin, at: LatLng?) {
        if (at == null) pins.remove(pin) else pins[pin] = at
        map.getStyle { applyPins(it) }
    }

    /**
     * Lets the rider drag a placed pin: a touch that starts on a pin moves it and is not passed to the map;
     * any other touch pans and zooms as usual.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun enablePinDragging(view: MapView) {
        val grab = 28f * view.resources.displayMetrics.density
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = pins.entries.minByOrNull { e ->
                        val p = map.projection.toScreenLocation(e.value)
                        hypot(p.x - ev.x, p.y - ev.y)
                    }?.takeIf { e ->
                        val p = map.projection.toScreenLocation(e.value)
                        hypot(p.x - ev.x, p.y - ev.y) <= grab
                    }?.key
                    if (dragging != null) v.parent?.requestDisallowInterceptTouchEvent(true)
                    dragging != null
                }
                MotionEvent.ACTION_MOVE -> dragging?.let { setPin(it, map.projection.fromScreenLocation(PointF(ev.x, ev.y))); true } ?: false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging?.let {
                    dragging = null
                    onPinsChanged(pins[Pin.A], pins[Pin.B])
                    true
                } ?: false
                else -> dragging != null
            }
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

    /** Shows the rider's position (a dot and an accuracy circle); null removes it. */
    fun setUserLocation(fix: UserFix?) {
        userFix = fix
        map.getStyle { applyUser(it) }
    }

    fun flyTo(lat: Double, lon: Double, zoom: Double = 15.0) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom).build()), 600)
    }

    fun flyTo(stop: StopMasterEntry, zoom: Double = 16.0) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(stop.lt, stop.ln)).zoom(zoom).build()), 600)
    }

    private fun onTap(point: PointF) {
        val hits = map.queryRenderedFeatures(point, LIVE, *STOP_MODES.flatMap { listOf(clusters(it), dots(it)) }.toTypedArray(), ROUTE_STOPS)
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

    /** One source per kind of stop: clusters only ever group stops of the same kind, and take that kind's colour. */
    private fun featureCollection(mode: String): String {
        val features = index.stops.filter { it.vt == mode && it.vt in modes }.map { s ->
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

    /**
     * Stretches only one route uses are solid; where routes overlap, each gets a dashed copy (k routes, this one i-th)
     * and the dashes interleave, so every colour shows one after another along the line.
     */
    private fun lineCollection(routes: List<OverlayRoute>): String {
        val paths = routes.map { o -> o.route.stops.sortedBy { it.sequenceNum }.map { it.lat to it.lon } }
        val features = RouteOverlap.split(paths).flatMap { piece ->
            val coords = JsonArray(piece.coords.map { (lat, lon) -> JsonArray(listOf(JsonPrimitive(lon), JsonPrimitive(lat))) })
            val geometry = JsonObject(mapOf("type" to JsonPrimitive("LineString"), "coordinates" to coords))
            val members = piece.routes.take(MAX_DASHED)
            members.mapIndexed { i, r ->
                JsonObject(mapOf(
                    "type" to JsonPrimitive("Feature"),
                    "geometry" to geometry,
                    "properties" to JsonObject(mapOf("color" to JsonPrimitive(routes[r].color), "k" to JsonPrimitive(members.size), "i" to JsonPrimitive(i))),
                ))
            }
        }
        return JsonObject(mapOf("type" to JsonPrimitive("FeatureCollection"), "features" to JsonArray(features))).toString()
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
        style.getSourceAs<GeoJsonSource>(ROUTE_LINE_SRC)?.setGeoJson(if (routes.isEmpty()) EMPTY else lineCollection(routes))
        style.getSourceAs<GeoJsonSource>(ROUTE_STOPS_SRC)?.setGeoJson(
            if (routes.isEmpty()) EMPTY
            else pointCollection(routes.flatMap { o ->
                o.route.stops.map { Triple(it.lat, it.lon, mapOf("cd" to JsonPrimitive(it.code), "color" to JsonPrimitive(o.color))) }
            }),
        )
    }

    private fun applyPins(style: Style) {
        style.getSourceAs<GeoJsonSource>(PINS_SRC)?.setGeoJson(
            pointCollection(pins.map { (pin, at) ->
                Triple(at.latitude, at.longitude, mapOf("label" to JsonPrimitive(pin.label), "colour" to JsonPrimitive(pin.colour)))
            }),
        )
    }

    private fun applySelection(style: Style) {
        style.getSourceAs<GeoJsonSource>(SEL_SRC)?.setGeoJson(
            pointCollection(selected.map { (role, stop) ->
                Triple(stop.lt, stop.ln, mapOf("label" to JsonPrimitive("${role.label}: ${stop.nm}"), "colour" to JsonPrimitive(role.colour)))
            }),
        )
    }

    private fun applyUser(style: Style) {
        val fix = userFix
        style.getSourceAs<GeoJsonSource>(USER_SRC)?.setGeoJson(
            if (fix == null) EMPTY else pointCollection(listOf(Triple(fix.lat, fix.lon, emptyMap()))),
        )
        if (fix?.accuracyM == null) {
            style.getLayerAs<CircleLayer>(USER_ACCURACY)?.setProperties(circleRadius(0f))
            return
        }
        // circle-radius is in pixels; one metre is 2^zoom / (156543 * cos(lat)) px, so a base-2 exponential in zoom is exact.
        val pxAtZ0 = fix.accuracyM / (156543.03 * kotlin.math.cos(Math.toRadians(fix.lat)))
        style.getLayerAs<CircleLayer>(USER_ACCURACY)?.setProperties(
            circleRadius(Expression.interpolate(Expression.exponential(2), Expression.zoom(),
                Expression.stop(0, pxAtZ0.toFloat()), Expression.stop(22, (pxAtZ0 * (1 shl 22)).toFloat()))),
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
        STOP_MODES.flatMap { listOf(clusters(it), clusterCount(it), dots(it)) }.forEach { style.getLayer(it)?.setProperties(visibility(v)) }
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
        for (m in STOP_MODES) {
            val c = StopColours.of(m)
            style.addSource(
                GeoJsonSource(
                    src(m),
                    featureCollection(m),
                    GeoJsonOptions().withCluster(true).withClusterRadius(50).withClusterMaxZoom(CLUSTER_MAX_ZOOM),
                ),
            )
            style.addLayer(
                CircleLayer(clusters(m), src(m)).withFilter(has("point_count")).withProperties(
                    circleColor(Expression.color(android.graphics.Color.parseColor(c.fill))),
                    circleOpacity(0.8f),
                    circleStrokeColor(Expression.color(android.graphics.Color.parseColor(c.outline))),
                    circleStrokeWidth(2f),
                    circleRadius(
                        Expression.step(get("point_count"), Expression.literal(14f),
                            Expression.stop(50, 18f), Expression.stop(200, 23f), Expression.stop(1000, 28f)),
                    ),
                ),
            )
            style.addLayer(
                SymbolLayer(clusterCount(m), src(m)).withFilter(has("point_count")).withProperties(
                    textField(get("point_count_abbreviated")),
                    textFont(arrayOf("Noto Sans Regular")),
                    textSize(12f),
                    textColor(Expression.color(android.graphics.Color.parseColor(c.outline))),
                    textAllowOverlap(true),
                ),
            )
            style.addLayer(
                CircleLayer(dots(m), src(m)).withFilter(not(has("point_count"))).withProperties(
                    circleColor(Expression.color(android.graphics.Color.parseColor(c.fill))),
                    circleStrokeColor(Expression.color(android.graphics.Color.parseColor(c.outline))),
                    circleStrokeWidth(1.5f),
                    circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(),
                        Expression.stop(11, 3f), Expression.stop(16, 7f))),
                ),
            )
        }
        installRouteAndLive(style)
    }

    private fun installRouteAndLive(style: Style) {
        style.addImage(ARROW, arrowBitmap())
        style.addSource(GeoJsonSource(ROUTE_LINE_SRC, EMPTY))
        style.addSource(GeoJsonSource(ROUTE_STOPS_SRC, EMPTY))
        style.addSource(GeoJsonSource(LIVE_SRC, EMPTY))
        // The route sits under the stop dots, the buses over everything.
        style.addLayerBelow(
            LineLayer(ROUTE_LINE, ROUTE_LINE_SRC).withFilter(Expression.eq(get("k"), 1)).withProperties(
                lineColor(Expression.toColor(get("color"))),
                lineWidth(5f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
            ),
            clusters(STOP_MODES.first()),
        )
        // Overlaps: line-dasharray can't vary per feature, so one layer per (k, i). Route i of k is a dash of
        // DASH widths after i dashes of gap, repeating every k dashes; the zero-length lead-in is invisible with butt caps.
        for (k in 2..MAX_DASHED) for (i in 0 until k) {
            val pattern = if (i == 0) arrayOf(DASH, DASH * (k - 1)) else arrayOf(0f, DASH * i, DASH, DASH * (k - 1 - i))
            style.addLayerBelow(
                LineLayer("$ROUTE_LINE-$k-$i", ROUTE_LINE_SRC)
                    .withFilter(Expression.all(Expression.eq(get("k"), k), Expression.eq(get("i"), i))).withProperties(
                        lineColor(Expression.toColor(get("color"))),
                        lineWidth(5f), lineCap(Property.LINE_CAP_BUTT), lineJoin(Property.LINE_JOIN_ROUND),
                        org.maplibre.android.style.layers.PropertyFactory.lineDasharray(pattern),
                    ),
                clusters(STOP_MODES.first()),
            )
        }
        style.addLayer(
            CircleLayer(ROUTE_STOPS, ROUTE_STOPS_SRC).withProperties(
                circleColor(Expression.color(android.graphics.Color.WHITE)),
                circleStrokeColor(Expression.toColor(get("color"))),
                circleStrokeWidth(2f),
                circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(10, 2.5f), Expression.stop(16, 6f))),
            ),
        )
        // A/B pins sit above the routes and below the buses.
        style.addSource(GeoJsonSource(PINS_SRC, EMPTY))
        style.addLayer(
            CircleLayer(PINS, PINS_SRC).withProperties(
                circleColor(Expression.toColor(get("colour"))),
                circleStrokeColor(Expression.color(android.graphics.Color.WHITE)),
                circleStrokeWidth(3f),
                circleRadius(14f),
            ),
        )
        style.addLayer(
            SymbolLayer(PIN_LABELS, PINS_SRC).withProperties(
                textField(get("label")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(14f),
                textColor(Expression.color(android.graphics.Color.WHITE)),
                textAllowOverlap(true), textIgnorePlacement(true),
            ),
        )
        // The From / To rings sit with the pins.
        style.addSource(GeoJsonSource(SEL_SRC, EMPTY))
        style.addLayer(
            CircleLayer(SEL, SEL_SRC).withProperties(
                circleColor(Expression.toColor(get("colour"))),
                circleOpacity(0.25f),
                circleStrokeColor(Expression.toColor(get("colour"))),
                circleStrokeWidth(3f),
                circleRadius(10f),
            ),
        )
        style.addLayer(
            SymbolLayer(SEL_LABELS, SEL_SRC).withProperties(
                textField(get("label")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(12f),
                textColor(Expression.color(android.graphics.Color.parseColor("#1a1b26"))),
                textHaloColor(Expression.color(android.graphics.Color.WHITE)),
                textHaloWidth(1.5f),
                textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                textOffset(arrayOf(0f, -1.1f)),
                textMaxWidth(14f),
                textAllowOverlap(true), textIgnorePlacement(true),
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
        applyPins(style)
        applySelection(style)
        applyVehicles(style)
        applyVisibility(style)
        installUser(style)
    }

    /** "You are here": a translucent accuracy disc under a blue dot, above everything else. */
    private fun installUser(style: Style) {
        style.addSource(GeoJsonSource(USER_SRC, EMPTY))
        style.addLayer(
            CircleLayer(USER_ACCURACY, USER_SRC).withProperties(
                circleColor(Expression.color(android.graphics.Color.parseColor(USER_BLUE))),
                circleOpacity(0.15f),
                circleStrokeColor(Expression.color(android.graphics.Color.parseColor(USER_BLUE))),
                circleStrokeWidth(1f),
                circleRadius(0f),
            ),
        )
        style.addLayer(
            CircleLayer(USER_DOT, USER_SRC).withProperties(
                circleColor(Expression.color(android.graphics.Color.parseColor(USER_BLUE))),
                circleStrokeColor(Expression.color(android.graphics.Color.WHITE)),
                circleStrokeWidth(3f),
                circleRadius(8f),
            ),
        )
        applyUser(style)
    }

    private companion object {
        const val GLIDE_MS = LiveBuses.INTERVAL_MS - 500
        const val EMPTY = """{"type":"FeatureCollection","features":[]}"""
        const val ARROW = "bus-arrow"
        const val ROUTE_LINE_SRC = "route-line-src"
        const val ROUTE_STOPS_SRC = "route-stops-src"
        const val LIVE_SRC = "live-src"
        const val ROUTE_LINE = "route-line"
        const val MAX_DASHED = 6 // routes shown side by side on one stretch; any beyond are left out of the dashes
        const val DASH = 1.6f // dash length, in line widths
        const val ROUTE_STOPS = "route-stops"
        const val LIVE = "live-buses"
        const val USER_SRC = "user-src"
        const val USER_ACCURACY = "user-accuracy"
        const val USER_DOT = "user-dot"
        const val USER_BLUE = "#1a73e8"
        const val SEL_SRC = "sel-src"
        const val SEL = "sel"
        const val SEL_LABELS = "sel-labels"
        const val PINS_SRC = "pins-src"
        const val PINS = "pins"
        const val PIN_LABELS = "pin-labels"
        val STOP_MODES = listOf("BUS", "METRO", "SUBWAY")
        fun src(mode: String) = "stops-$mode"
        fun clusters(mode: String) = "stops-clusters-$mode"
        fun clusterCount(mode: String) = "stops-cluster-count-$mode"
        fun dots(mode: String) = "stops-dots-$mode"
        // Above this zoom stops are individual dots; at or below it they group into count bubbles.
        const val CLUSTER_MAX_ZOOM = 15
    }
}
