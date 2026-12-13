package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Dark basemap = OpenFreeMap's light "positron" style (same fonts, label sizes and which places and
 * roads show) with only the colours swapped, so it is as legible as the light map. OpenFreeMap's own
 * "dark" style is near-black on black. Port of `recolourDark` in web/src/map.ts, with the same colours.
 */
object DarkStyle {
    const val LIGHT_URL = "https://tiles.openfreemap.org/styles/positron"

    private fun paint(vararg p: Pair<String, String>) = p.toMap()

    private val colours: Map<String, Map<String, String>> = mapOf(
        "background" to paint("background-color" to "#16171f"),
        "park" to paint("fill-color" to "#1c2824"),
        "landcover_wood" to paint("fill-color" to "#1c2824"),
        "water" to paint("fill-color" to "#1b2c42"),
        "waterway" to paint("line-color" to "#1b2c42"),
        "landuse_residential" to paint("fill-color" to "#1a1b25"),
        "building" to paint("fill-color" to "#1f2030", "fill-outline-color" to "#292b3e"),
        "tunnel_motorway_casing" to paint("line-color" to "#12131a"),
        "tunnel_motorway_inner" to paint("line-color" to "#1f212e"),
        "aeroway-taxiway" to paint("line-color" to "#1f212e"),
        "aeroway-runway-casing" to paint("line-color" to "#1f212e"),
        "aeroway-area" to paint("fill-color" to "#232536"),
        "aeroway-runway" to paint("line-color" to "#343750"),
        "road_area_pier" to paint("fill-color" to "#16171f"),
        "road_pier" to paint("line-color" to "#16171f"),
        "highway_path" to paint("line-color" to "#1d1f2b"),
        "highway_minor" to paint("line-color" to "#1f212e"),
        "highway_major_casing" to paint("line-color" to "#121319"),
        "highway_major_inner" to paint("line-color" to "#2d3044"),
        "highway_major_subtle" to paint("line-color" to "#22243a"),
        "highway_motorway_casing" to paint("line-color" to "#121319"),
        "highway_motorway_inner" to paint("line-color" to "#363a52"),
        "highway_motorway_subtle" to paint("line-color" to "#22243a"),
        "highway_motorway_bridge_casing" to paint("line-color" to "#121319"),
        "highway_motorway_bridge_inner" to paint("line-color" to "#363a52"),
        "railway_transit" to paint("line-color" to "#262839"),
        "railway_transit_dashline" to paint("line-color" to "#16171f"),
        "railway_service" to paint("line-color" to "#262839"),
        "railway_service_dashline" to paint("line-color" to "#16171f"),
        "railway" to paint("line-color" to "#262839"),
        "railway_dashline" to paint("line-color" to "#16171f"),
        "boundary_3" to paint("line-color" to "#3a3d57"),
        "boundary_2" to paint("line-color" to "#3a3d57"),
        "boundary_disputed" to paint("line-color" to "#3a3d57"),
    )

    private const val TEXT = "#f2f5ff"
    private const val TEXT_SOFT = "#bcc4e6" // the light style's grey (minor/path/waterway) labels
    private const val WATER_TEXT = "#8fb4ff"
    private const val HALO = "rgba(15,16,22,0.9)"

    /** Major roads read heavy in dark; thin them a tad. */
    private const val MAJOR_ROAD_WIDTH = 0.8
    private val majorRoad = Regex("^(highway_major|highway_motorway|tunnel_motorway)")
    private val softLabel = Regex("^(highway-name-path|highway-name-minor|highway-name-major|waterway_line_label|airport)$")

    /**
     * Zoom-driven widths are ["interpolate", type, ["zoom"], z, w, ...] and a zoom expression has to
     * stay at the top level, so scale each stop's width rather than wrapping the expression.
     */
    private fun scaleWidth(width: JsonElement, k: Double): JsonElement = when {
        width is JsonPrimitive && !width.isString -> width.doubleOrNull?.let { JsonPrimitive(it * k) } ?: width
        width is JsonArray && width.firstOrNull()?.let { it is JsonPrimitive && it.content == "interpolate" } == true ->
            JsonArray(width.mapIndexed { i, v ->
                val n = (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                if (i >= 4 && i % 2 == 0 && n != null) JsonPrimitive(n * k) else v
            })
        else -> width
    }

    /** Recolours a style JSON document and returns the new JSON. */
    fun recolour(styleJson: String): String {
        val style = ApiJson.parseToJsonElement(styleJson).jsonObject
        val layers = style["layers"]?.jsonArray ?: return styleJson
        val out = layers.map { el ->
            val layer = el.jsonObject
            val id = layer["id"]?.jsonPrimitive?.content ?: ""
            val type = layer["type"]?.jsonPrimitive?.content
            val paint = (layer["paint"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            colours[id]?.forEach { (k, v) -> paint[k] = JsonPrimitive(v) }
            if (type == "line" && majorRoad.containsMatchIn(id)) {
                paint["line-width"]?.let { paint["line-width"] = scaleWidth(it, MAJOR_ROAD_WIDTH) }
            }
            if (type == "symbol" && (paint["text-color"] as? JsonPrimitive)?.isString == true) {
                paint["text-color"] = JsonPrimitive(
                    when {
                        softLabel.matches(id) -> TEXT_SOFT // first: waterway_line_label also starts with "water"
                        id.startsWith("water") -> WATER_TEXT
                        else -> TEXT
                    },
                )
                paint["text-halo-color"] = JsonPrimitive(HALO)
            }
            JsonObject(layer + ("paint" to JsonObject(paint)))
        }
        return JsonObject(style + ("layers" to JsonArray(out))).toString()
    }
}
