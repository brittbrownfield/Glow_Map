package app.glowmap

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Glow colors picked in the menu, as "#rrggbb"; null keeps the theme's own. */
object GlowColors {
  var route by mutableStateOf<String?>(null)
  var border by mutableStateOf<String?>(null)
  var lights by mutableStateOf<String?>(null)

  /** Changes whenever any pick changes, so the map can restyle. */
  val key: String
    get() = "$route|$border|$lights"
}

/** A color halfway to white, for the bright core of a glow. */
private fun lighter(hex: String): String {
  val c = hex.removePrefix("#").toLong(16)
  fun mix(shift: Int) = (((c shr shift) and 0xFF) + 255) / 2
  return "#%02x%02x%02x".format(mix(16), mix(8), mix(0))
}

/** The three looks of the map. */
enum class MapTheme { Day, Dusk, Night }

private class Palette(
  val land: String,
  val landuse: String,
  val park: String,
  val water: String,
  val waterEdge: String,
  val sand: String,
  val road: String,
  val roadMinor: String,
  val building: String,
  val buildingTop: String,
  val route: String,
  val glow: Double,
  val lights: Double,
  val coast: Double,
  val label: String,
  val labelHalo: String,
  val lightGlow: String = "#ffb347",
  val lightCore: String = "#ffe2a6",
  // soft grey edges around streets and a cream freeway, for the bright paper-map day look
  val roadCase: String? = null,
  val highway: String? = null,
  val highwayCase: String? = null,
  val highwayGlow: Double? = null,
  // a lighter blue for some buildings, so the blocks aren't one flat color
  val buildingLight: String? = null,
  val buildingLightTop: String? = null,
  // neighborhoods, shops and industry each get their own shade of the land
  val tint: List<String>? = null,
  // a solid color for state and country lines instead of the glow color
  val borderLine: String? = null,
)

private fun palette(theme: MapTheme): Palette {
  val base = basePalette(theme)
  val route = GlowColors.route
  val border = GlowColors.border
  val lights = GlowColors.lights
  return Palette(
    base.land, base.landuse, base.park, base.water,
    waterEdge = border ?: base.waterEdge,
    sand = base.sand, road = base.road, roadMinor = base.roadMinor,
    building = base.building, buildingTop = base.buildingTop,
    route = route ?: base.route,
    glow = base.glow,
    // a picked color shows even in looks that normally hide it
    lights = if (lights != null) maxOf(base.lights, 0.7) else base.lights,
    coast = if (border != null) maxOf(base.coast, 0.7) else base.coast,
    label = base.label, labelHalo = base.labelHalo,
    lightGlow = lights ?: base.lightGlow,
    lightCore = lights?.let(::lighter) ?: base.lightCore,
    roadCase = base.roadCase, highway = base.highway, highwayCase = base.highwayCase, highwayGlow = base.highwayGlow,
    buildingLight = base.buildingLight, buildingLightTop = base.buildingLightTop,
    tint = base.tint, borderLine = if (border != null) null else base.borderLine,
  )
}

private fun basePalette(theme: MapTheme) =
  when (theme) {
    MapTheme.Day ->
      // like a game's map screen: slate land, lighter streets, deep blue-grey blocks
      Palette(
        land = "#a8aebd", landuse = "#a8aebd", park = "#6f9f84", water = "#4aa0bd",
        waterEdge = "#7ccbdc", sand = "#e2cd94", road = "#e8eaf0", roadMinor = "#dde0e7",
        building = "#55648f", buildingTop = "#6a78a5", route = "#ff2fb4",
        glow = 0.45, lights = 0.0, coast = 0.0, label = "#1d2233", labelHalo = "#ffffff",
        highway = "#efe2b2", highwayGlow = 0.0,
        buildingLight = "#93a5d3", buildingLightTop = "#a9b8e0",
        tint = listOf("#9aa1b5", "#9198b3", "#8c92a6"), borderLine = "#3a4160",
      )
    MapTheme.Dusk ->
      Palette(
        land = "#4a3a42", landuse = "#3a2c3a", park = "#4c5a3c", water = "#3f4e8a",
        waterEdge = "#ffb36b", sand = "#7a5a4a", road = "#e9a066", roadMinor = "#7d5a52",
        building = "#5b4552", buildingTop = "#7a5b62", route = "#ff3fc0",
        glow = 0.7, lights = 0.8, coast = 0.75, label = "#ffe9d6", labelHalo = "#2a1e28",
      )
    MapTheme.Night ->
      Palette(
        land = "#0e1226", landuse = "#0a0d1c", park = "#101a22", water = "#120f3d",
        waterEdge = "#c54bff", sand = "#1b1630", road = "#2b3150", roadMinor = "#1c2138",
        building = "#151a33", buildingTop = "#25305a", route = "#ff3fd0",
        glow = 1.0, lights = 1.0, coast = 1.0, label = "#efe6ff", labelHalo = "#0a0d1c",
      )
  }

fun routeColor(theme: MapTheme): String = palette(theme).route

/**
 * The map style as MapLibre style JSON. The route and the destination are empty sources here, the
 * app fills them once a route exists.
 */
fun glowStyleJson(theme: MapTheme): String {
  val p = palette(theme)
  val major = """"motorway","trunk","primary","secondary","tertiary""""
  val height = """["coalesce",["get","render_height"],8]"""
  val emptyLines = """{"type":"FeatureCollection","features":[]}"""
  val round = """"layout":{"line-cap":"round","line-join":"round"}"""
  // shops and places glow in the color of their kind
  val poiColor =
    """["match",["get","class"],"fuel","#ffb347",""" +
      """["restaurant","fast_food","cafe","bar","beer","ice_cream"],"#ff5c8a",""" +
      """["shop","grocery","clothing_store","alcohol_shop"],"#4fd1ff","parking","#7c9cff","#c9b6ff"]"""
  val font = """["Noto Sans Regular"]"""
  // freeways stand out from the street grid, so the big picture is easy to read
  val highway =
    p.highway ?: when {
      p.glow > 0.9 -> "#6fd3ff"
      p.glow > 0.6 -> "#ffd08a"
      else -> "#f3a64a"
    }
  // city names glow in the border color at dusk and night, and sit on a dark outline by day
  val cityHalo = if (p.glow > 0.6) p.waterEdge else "#3a2f4a"
  // slow roads glow amber, jammed ones red; free-flowing roads stay as they are
  val jamColor = """["step",["get","level"],"#ffc21a",2,"#ff7a1a",3,"#ff1f3d"]"""
  val flowColor = """["step",["coalesce",["get","traffic_level"],1],"#ff2d55",0.4,"#ffb347",0.75,"rgba(0,0,0,0)"]"""
  val flowFilter = """["<",["coalesce",["get","traffic_level"],1],0.75]"""
  val trafficSource =
    if (hasTraffic) """,
    "traffic": {"type": "vector", "tiles": ["${trafficTilesUrl()}"], "minzoom": 10, "maxzoom": 16}""" else ""
  val trafficLayers =
    if (hasTraffic) {
      """    {"id":"traffic-glow","type":"line","source":"traffic","source-layer":"Traffic flow","filter":$flowFilter,$round,"paint":{"line-color":$flowColor,"line-width":["interpolate",["linear"],["zoom"],10,4,16,14],"line-blur":6,"line-opacity":${if (p.highwayGlow != null) 0.18 else 0.55}}},
    {"id":"traffic-line","type":"line","source":"traffic","source-layer":"Traffic flow","filter":$flowFilter,$round,"paint":{"line-color":$flowColor,"line-width":["interpolate",["linear"],["zoom"],10,${if (p.highwayGlow != null) 0.8 else 1.2},16,${if (p.highwayGlow != null) 2.5 else 4}],"line-opacity":${if (p.highwayGlow != null) 0.7 else 1}}},
"""
    } else ""
  val landuseColor =
    p.tint?.let { (homes, shops, industry) ->
      """["match",["get","class"],"residential","$homes",["commercial","retail"],"$shops","$industry"]"""
    } ?: "\"${p.landuse}\""
  // country lines thickest, then states, then counties and cities
  val borderFilter = """["all",[">=",["get","admin_level"],2],["<=",["get","admin_level"],8],["!=",["get","admin_level"],3],["!=",["get","maritime"],1]]"""
  val borderWidth =
    """["interpolate",["linear"],["zoom"],3,["match",["get","admin_level"],2,1.6,4,1,0.3],8,["match",["get","admin_level"],2,2.6,4,1.6,0.8],14,["match",["get","admin_level"],2,3.4,4,2.2,1.8]]"""
  val borderColor = p.borderLine ?: p.waterEdge
  // light buildings sit a hair taller, so any overlapping pair never fights over one roof
  val roof =
    if (p.buildingLight != null) {
      """["+",$height,["case",["==",["%",["floor",["/",["id"],10]],3],0],0.35,0]]"""
    } else {
      height
    }
  val dark = """["interpolate",["linear"],$height,0,"${p.building}",60,"${p.buildingTop}"]"""
  // about one building in three is the light blue, picked from its map id so it never flickers
  val buildingColor =
    if (p.buildingLight != null) {
      """["case",["==",["%",["floor",["/",["id"],10]],3],0],["interpolate",["linear"],$height,0,"${p.buildingLight}",60,"${p.buildingLightTop}"],$dark]"""
    } else {
      dark
    }
  return """
{
  "version": 8,
  "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
  "sources": {
    "omt": {"type": "vector", "url": "https://tiles.openfreemap.org/planet"},
    "route": {"type": "geojson", "data": $emptyLines},
    "dest": {"type": "geojson", "data": $emptyLines},
    "dest-block": {"type": "geojson", "data": $emptyLines},
    "jams": {"type": "geojson", "data": $emptyLines},
    "incidents": {"type": "geojson", "data": $emptyLines},
    "places": {"type": "geojson", "data": $emptyLines}$trafficSource
  },
  "layers": [
    {"id":"bg","type":"background","paint":{"background-color":"${p.land}"}},
    {"id":"park","type":"fill","source":"omt","source-layer":"park","paint":{"fill-color":"${p.park}","fill-opacity":["interpolate",["linear"],["zoom"],5,0.35,9,1]}},
    {"id":"landcover","type":"fill","source":"omt","source-layer":"landcover","filter":["in","class","grass","wood","farmland"],"paint":{"fill-color":"${p.park}","fill-opacity":["interpolate",["linear"],["zoom"],5,0.2,9,0.8]}},
    {"id":"sand","type":"fill","source":"omt","source-layer":"landcover","filter":["==","subclass","beach"],"paint":{"fill-color":"${p.sand}"}},
    {"id":"landuse","type":"fill","source":"omt","source-layer":"landuse","filter":["in","class","residential","commercial","retail","industrial"],"paint":{"fill-color":$landuseColor,"fill-opacity":${if (p.tint != null) 1 else 0.5}}},
    {"id":"coast-glow","type":"line","source":"omt","source-layer":"water","paint":{"line-color":"${p.waterEdge}","line-width":["interpolate",["linear"],["zoom"],6,3,10,9,14,26],"line-blur":["interpolate",["linear"],["zoom"],6,2,10,7,14,22],"line-opacity":${p.coast}}},
    {"id":"water","type":"fill","source":"omt","source-layer":"water","paint":{"fill-color":"${p.water}"}},
    {"id":"coast-line","type":"line","source":"omt","source-layer":"water","paint":{"line-color":"${p.waterEdge}","line-width":2.5,"line-blur":1,"line-opacity":${maxOf(p.coast, 0.5)}}},
    {"id":"minor-case","type":"line","source":"omt","source-layer":"transportation","minzoom":14,"filter":["==","class","minor"],$round,"paint":{"line-color":"${p.roadCase ?: p.roadMinor}","line-width":["interpolate",["linear"],["zoom"],14,3,17,10],"line-opacity":${if (p.roadCase != null) 1 else 0}}},
    {"id":"major-case","type":"line","source":"omt","source-layer":"transportation","minzoom":11,"filter":["in","class",$major],$round,"paint":{"line-color":"${p.roadCase ?: p.road}","line-width":["interpolate",["linear"],["zoom"],10,2.5,14,5,17,18],"line-opacity":${if (p.roadCase != null) 1 else 0}}},
    {"id":"highway-case","type":"line","source":"omt","source-layer":"transportation","filter":["in","class","motorway","trunk"],$round,"paint":{"line-color":"${p.highwayCase ?: highway}","line-width":["interpolate",["linear"],["zoom"],6,2,10,3.6,14,8,17,21],"line-opacity":${if (p.highwayCase != null) 1 else 0}}},
    {"id":"service","type":"line","source":"omt","source-layer":"transportation","minzoom":16.5,"filter":["==","class","service"],"paint":{"line-color":"${p.roadMinor}","line-width":["interpolate",["linear"],["zoom"],16.5,1,18,4]}},
    {"id":"minor","type":"line","source":"omt","source-layer":"transportation","minzoom":12,"filter":["==","class","minor"],"paint":{"line-color":"${p.roadMinor}","line-width":["interpolate",["linear"],["zoom"],14,1.5,17,7]}},
    {"id":"major","type":"line","source":"omt","source-layer":"transportation","filter":["in","class",$major],"paint":{"line-color":"${p.road}","line-width":["interpolate",["linear"],["zoom"],10,1.5,14,3,17,14]}},
    {"id":"highway-glow","type":"line","source":"omt","source-layer":"transportation","filter":["in","class","motorway","trunk"],$round,"paint":{"line-color":"$highway","line-width":["interpolate",["linear"],["zoom"],6,4,10,8,14,16,17,30],"line-blur":["interpolate",["linear"],["zoom"],6,3,14,10],"line-opacity":${p.highwayGlow ?: (0.2 + 0.35 * p.glow)}}},
    {"id":"highway","type":"line","source":"omt","source-layer":"transportation","filter":["in","class","motorway","trunk"],$round,"paint":{"line-color":"$highway","line-width":["interpolate",["linear"],["zoom"],6,1,10,2.2,14,5,17,16],"line-opacity":0.9}},
    {"id":"border-glow","type":"line","source":"omt","source-layer":"boundary","filter":$borderFilter,"paint":{"line-color":"$borderColor","line-width":["interpolate",["linear"],["zoom"],4,3,14,8],"line-blur":4,"line-opacity":${if (p.borderLine != null) 0.12 else 0.15 + 0.2 * p.glow}}},
    {"id":"border","type":"line","source":"omt","source-layer":"boundary","filter":$borderFilter,"paint":{"line-color":"$borderColor","line-width":$borderWidth,"line-dasharray":[3,2],"line-opacity":${if (p.borderLine != null) 0.75 else 0.45 + 0.3 * p.glow}}},
    {"id":"lights-glow","type":"line","source":"omt","source-layer":"transportation","minzoom":13,"filter":["in","class",$major,"minor"],"layout":{"line-cap":"round"},"paint":{"line-color":"${p.lightGlow}","line-width":9,"line-blur":7,"line-dasharray":[0,3.2],"line-opacity":${p.lights * 0.7}}},
    {"id":"lights","type":"line","source":"omt","source-layer":"transportation","minzoom":13,"filter":["in","class",$major,"minor"],"layout":{"line-cap":"round"},"paint":{"line-color":"${p.lightCore}","line-width":3,"line-dasharray":[0,7.5],"line-opacity":${p.lights}}},
    {"id":"buildings","type":"fill-extrusion","source":"omt","source-layer":"building","minzoom":13,"filter":["!=",["get","hide_3d"],true],"paint":{
      "fill-extrusion-color":$buildingColor,
      "fill-extrusion-height":$roof,
      "fill-extrusion-base":["coalesce",["get","render_min_height"],0],
      "fill-extrusion-opacity":1}},
    {"id":"street-label","type":"symbol","source":"omt","source-layer":"transportation_name","minzoom":15,"layout":{"symbol-placement":"line","text-field":["get","name"],"text-font":$font,"text-size":12,"text-max-angle":30},"paint":{"text-color":"${p.label}","text-opacity":0.75,"text-halo-color":"${p.labelHalo}","text-halo-width":1.5}},
    {"id":"highway-ref","type":"symbol","source":"omt","source-layer":"transportation_name","minzoom":8,"maxzoom":15,"filter":["all",["has","ref"],["in",["get","class"],["literal",["motorway","trunk"]]]],"layout":{"symbol-placement":"line","symbol-spacing":350,"text-field":["get","ref"],"text-font":["Noto Sans Bold"],"text-size":11,"text-rotation-alignment":"viewport","text-keep-upright":true},"paint":{"text-color":"#0e1226","text-halo-color":"$highway","text-halo-width":3}},
    {"id":"poi-glow","type":"circle","source":"omt","source-layer":"poi","minzoom":16,"filter":["all",["has","name"],["!",${pinFilter()}]],"paint":{"circle-radius":11,"circle-color":$poiColor,"circle-blur":1,"circle-opacity":${0.3 + 0.4 * p.glow}}},
    {"id":"poi-dot","type":"circle","source":"omt","source-layer":"poi","minzoom":16,"filter":["all",["has","name"],["!",${pinFilter()}]],"paint":{"circle-radius":4,"circle-color":"#ffffff","circle-stroke-color":$poiColor,"circle-stroke-width":2.5}},
    {"id":"poi-label","type":"symbol","source":"omt","source-layer":"poi","minzoom":16,"filter":["all",["has","name"],["!",${pinFilter()}]],"layout":{"text-field":["get","name"],"text-font":$font,"text-size":12,"text-offset":[0,1.1],"text-anchor":"top","text-max-width":8,"text-optional":true},"paint":{"text-color":"${p.label}","text-halo-color":"${p.labelHalo}","text-halo-width":1.5}},
    {"id":"poi-pin","type":"symbol","source":"omt","source-layer":"poi","minzoom":14,"filter":["all",["has","name"],${pinFilter()}],"layout":{"icon-image":${pinImageExpression()},"icon-anchor":"bottom","icon-size":["interpolate",["linear"],["zoom"],14,0.5,16,0.65,18,0.85],"icon-padding":10,"symbol-sort-key":["get","rank"],"text-field":["step",["zoom"],"",16,["get","name"]],"text-font":$font,"text-size":11,"text-anchor":"top","text-offset":[0,0.2],"text-max-width":8,"text-optional":true},"paint":{"text-color":"${p.label}","text-halo-color":"${p.labelHalo}","text-halo-width":1.5}},
    {"id":"place-pin","type":"symbol","source":"places","minzoom":13.5,"layout":{"icon-image":["get","pin"],"icon-anchor":"bottom","icon-size":["interpolate",["linear"],["zoom"],14,0.7,17,1],"text-field":["step",["zoom"],"",16,["get","name"]],"text-font":$font,"text-size":11,"text-anchor":"top","text-offset":[0,0.2],"text-max-width":8,"text-optional":true},"paint":{"text-color":"${p.label}","text-halo-color":"${p.labelHalo}","text-halo-width":1.5}},
    {"id":"town-label","type":"symbol","source":"omt","source-layer":"place","minzoom":11,"maxzoom":16,"filter":["in",["get","class"],["literal",["village","suburb","neighbourhood"]]],"layout":{"text-field":["get","name"],"text-font":["Noto Sans Regular"],"text-size":["interpolate",["linear"],["zoom"],11,11,15,14],"text-transform":"uppercase","text-letter-spacing":0.15,"text-max-width":8},"paint":{"text-color":"${p.label}","text-halo-color":"$cityHalo","text-halo-width":1.5,"text-halo-blur":1,"text-opacity":0.8}},
    {"id":"state-label","type":"symbol","source":"omt","source-layer":"place","minzoom":3,"maxzoom":7.5,"filter":["==",["get","class"],"state"],"layout":{"text-field":["get","name"],"text-font":["Noto Sans Bold"],"text-size":["interpolate",["linear"],["zoom"],3,10,7,17],"text-transform":"uppercase","text-letter-spacing":0.35,"text-max-width":8},"paint":{"text-color":"${p.label}","text-opacity":0.55,"text-halo-color":"${p.labelHalo}","text-halo-width":1}},
    {"id":"city-label","type":"symbol","source":"omt","source-layer":"place","minzoom":4,"maxzoom":15,"filter":["in",["get","class"],["literal",["city","town"]]],"layout":{"text-field":["get","name"],"text-font":["Noto Sans Bold"],"text-size":["interpolate",["linear"],["zoom"],4,10,7,12,10,16,13,22],"text-transform":"uppercase","text-letter-spacing":0.2,"text-max-width":8,"symbol-sort-key":["coalesce",["get","rank"],10]},"paint":{"text-color":"#ffffff","text-halo-color":"$cityHalo","text-halo-width":2.5,"text-halo-blur":1.5}},
    {"id":"dest-block","type":"symbol","source":"dest-block","layout":{"icon-image":"dest-block","icon-allow-overlap":true,"icon-ignore-placement":false,"icon-offset":[0,10]}},
$trafficLayers    {"id":"incident-pin","type":"symbol","source":"incidents","minzoom":11.5,"layout":{"icon-image":["get","pin"],"icon-anchor":"bottom","icon-allow-overlap":true,"icon-size":["interpolate",["linear"],["zoom"],10,0.7,15,1]}},
    {"id":"route-halo","type":"line","source":"route",$round,"paint":{"line-color":"${p.route}","line-width":56,"line-blur":40,"line-opacity":${0.35 + 0.45 * p.glow}}},
    {"id":"route-edge","type":"line","source":"route",$round,"paint":{"line-color":"#ffffff","line-width":24,"line-opacity":${0.35 + 0.4 * (1 - p.glow)}}},
    {"id":"route","type":"line","source":"route",$round,"paint":{"line-color":"${p.route}","line-width":18}},
    {"id":"jam-glow","type":"line","source":"jams",$round,"paint":{"line-color":$jamColor,"line-width":26,"line-blur":10,"line-opacity":0.5}},
    {"id":"jam","type":"line","source":"jams",$round,"paint":{"line-color":$jamColor,"line-width":18}},
    {"id":"route-core","type":"line","source":"route",$round,"paint":{"line-color":"#ffd0f2","line-width":5,"line-opacity":0.8}},
    {"id":"dest-halo","type":"circle","source":"dest","paint":{"circle-radius":22,"circle-color":"${p.route}","circle-blur":1,"circle-opacity":0.8}},
    {"id":"dest","type":"circle","source":"dest","paint":{"circle-radius":8,"circle-color":"#ffffff","circle-stroke-color":"${p.route}","circle-stroke-width":4}}
  ]
}
"""
}
