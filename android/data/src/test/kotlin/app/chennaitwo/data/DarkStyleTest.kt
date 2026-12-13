package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class DarkStyleTest {
    private val light = """
    {"version":8,"sources":{"openmaptiles":{"type":"vector"}},"layers":[
      {"id":"background","type":"background","paint":{"background-color":"#fff"}},
      {"id":"water","type":"fill","source":"openmaptiles","paint":{"fill-color":"#cde"}},
      {"id":"highway_major_inner","type":"line","paint":{"line-color":"#fff","line-width":["interpolate",["exponential",1.2],["zoom"],11,2,16,10]}},
      {"id":"highway_motorway_inner","type":"line","paint":{"line-color":"#fff","line-width":5}},
      {"id":"place_label_city","type":"symbol","paint":{"text-color":"#333","text-halo-color":"#fff"}},
      {"id":"highway-name-minor","type":"symbol","paint":{"text-color":"#555"}},
      {"id":"waterway_line_label","type":"symbol","paint":{"text-color":"#555"}},
      {"id":"water_name","type":"symbol","paint":{"text-color":"#555"}},
      {"id":"symbol_with_expr","type":"symbol","paint":{"text-color":["get","c"]}},
      {"id":"no_paint","type":"fill"}
    ]}"""

    private fun layers() = ApiJson.parseToJsonElement(DarkStyle.recolour(light)).jsonObject["layers"]!!.jsonArray
        .associate { it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject }

    private fun JsonObject.paint(k: String) = this["paint"]!!.jsonObject[k]

    @Test
    fun swapsGeometryColoursByLayerId() {
        val l = layers()
        assertEquals("#16171f", l["background"]!!.paint("background-color")!!.jsonPrimitive.content)
        assertEquals("#1b2c42", l["water"]!!.paint("fill-color")!!.jsonPrimitive.content)
        assertEquals("#2d3044", l["highway_major_inner"]!!.paint("line-color")!!.jsonPrimitive.content)
    }

    @Test
    fun thinsMajorRoadsPerZoomStop() {
        val l = layers()
        val w = l["highway_major_inner"]!!.paint("line-width")!!.jsonArray
        assertEquals("interpolate", w[0].jsonPrimitive.content)
        assertEquals(listOf(11.0, 1.6, 16.0, 8.0), w.drop(3).map { it.jsonPrimitive.content.toDouble() }.let { listOf(it[0], it[1], it[2], it[3]) })
        assertEquals(4.0, l["highway_motorway_inner"]!!.paint("line-width")!!.jsonPrimitive.content.toDouble())
    }

    @Test
    fun textGetsLightColoursOnADarkHalo() {
        val l = layers()
        assertEquals("#f2f5ff", l["place_label_city"]!!.paint("text-color")!!.jsonPrimitive.content)
        assertEquals("#bcc4e6", l["highway-name-minor"]!!.paint("text-color")!!.jsonPrimitive.content)
        assertEquals("#bcc4e6", l["waterway_line_label"]!!.paint("text-color")!!.jsonPrimitive.content)
        assertEquals("#8fb4ff", l["water_name"]!!.paint("text-color")!!.jsonPrimitive.content)
        assertEquals("rgba(15,16,22,0.9)", l["place_label_city"]!!.paint("text-halo-color")!!.jsonPrimitive.content)
    }

    @Test
    fun leavesExpressionsAndMissingPaintAlone() {
        val l = layers()
        assertEquals("""["get","c"]""", l["symbol_with_expr"]!!.paint("text-color").toString())
        assertEquals(JsonObject(emptyMap()), l["no_paint"]!!["paint"])
    }

    @Test
    fun keepsTheRestOfTheStyle() {
        val out = ApiJson.parseToJsonElement(DarkStyle.recolour(light)).jsonObject
        assertEquals("8", out["version"]!!.jsonPrimitive.content)
        assertEquals("vector", out["sources"]!!.jsonObject["openmaptiles"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }
}
