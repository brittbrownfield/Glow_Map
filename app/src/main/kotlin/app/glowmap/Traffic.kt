package app.glowmap

import androidx.annotation.DrawableRes
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * Live traffic from TomTom: routes that know about jams, the slow roads drawn on the map, and
 * crashes, closures and roadwork as pins. The key comes from the TOMTOM_API_KEY secret at build
 * time; without it the app routes as before, with no traffic.
 */

private val key: String = BuildConfig.TOMTOM_KEY

val hasTraffic: Boolean
  get() = key.isNotBlank()

/** A slow stretch of a route, between two of its points; [level] runs from 1 (slow) to 4 (stopped). */
data class Jam(val from: Int, val to: Int, val level: Int)

private suspend fun tomtom(url: String): JSONObject =
  withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    try {
      if (connection.responseCode !in 200..299) error("TomTom answered ${connection.responseCode}")
      JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

/** Turns TomTom's maneuver codes into the step types and turn words the guidance already speaks. */
private fun stepOf(instruction: JSONObject): Step? {
  val maneuver = instruction.optString("maneuver")
  val angle = instruction.optDouble("turnAngleInDecimalDegrees", 0.0)
  val side = if (angle < 0) "left" else "right"
  fun byAngle() =
    when {
      abs(angle) < 20 -> "straight"
      abs(angle) < 60 -> "slight $side"
      abs(angle) < 135 -> side
      abs(angle) < 170 -> "sharp $side"
      else -> "uturn"
    }
  val (type, modifier) =
    when {
      maneuver.startsWith("WAYPOINT") -> return null
      maneuver == "DEPART" -> "depart" to ""
      maneuver.startsWith("ARRIVE") -> "arrive" to ""
      maneuver == "STRAIGHT" || maneuver == "FOLLOW" -> "continue" to "straight"
      maneuver == "KEEP_LEFT" -> "fork" to "slight left"
      maneuver == "KEEP_RIGHT" -> "fork" to "slight right"
      maneuver == "BEAR_LEFT" -> "turn" to "slight left"
      maneuver == "BEAR_RIGHT" -> "turn" to "slight right"
      maneuver == "TURN_LEFT" -> "turn" to "left"
      maneuver == "TURN_RIGHT" -> "turn" to "right"
      maneuver == "SHARP_LEFT" -> "turn" to "sharp left"
      maneuver == "SHARP_RIGHT" -> "turn" to "sharp right"
      maneuver.contains("UTURN") -> "turn" to "uturn"
      maneuver == "MOTORWAY_EXIT_LEFT" -> "off ramp" to "slight left"
      maneuver == "MOTORWAY_EXIT_RIGHT" || maneuver == "TAKE_EXIT" -> "off ramp" to "slight right"
      maneuver.startsWith("ENTER_") || maneuver == "ENTRANCE_RAMP" -> "on ramp" to "slight $side"
      maneuver.startsWith("ROUNDABOUT") -> "roundabout" to byAngle()
      maneuver.startsWith("SWITCH_") -> "fork" to "slight $side"
      else -> "turn" to byAngle()
    }
  val roads = instruction.optJSONArray("roadNumbers")
  val name =
    instruction.optString("street").ifBlank { roads?.optString(0).orEmpty() }
  return Step(
    type = type,
    modifier = modifier,
    name = name,
    exit = instruction.optInt("roundaboutExitNumber", 0),
    distance = 0.0,
    lanes = emptyList(),
  )
}

/** A driving route from TomTom, timed with today's traffic, with its slow stretches. */
suspend fun fetchTrafficRoute(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, heading: Double?): Route {
  val facing = heading?.let { "&vehicleHeading=${((it % 360 + 360) % 360).toInt()}" }.orEmpty()
  val json =
    tomtom(
      "https://api.tomtom.com/routing/1/calculateRoute/$fromLat,$fromLon:$toLat,$toLon/json" +
        "?key=$key&traffic=true&travelMode=car&routeType=fastest&instructionsType=coded" +
        "&sectionType=traffic&routeRepresentation=polyline&language=en-US$facing"
    )
  val route = json.getJSONArray("routes").getJSONObject(0)
  val summary = route.getJSONObject("summary")
  val points = ArrayList<DoubleArray>()
  val legs = route.getJSONArray("legs")
  for (l in 0 until legs.length()) {
    val legPoints = legs.getJSONObject(l).getJSONArray("points")
    for (i in 0 until legPoints.length()) {
      val p = legPoints.getJSONObject(i)
      points += doubleArrayOf(p.getDouble("longitude"), p.getDouble("latitude"))
    }
  }
  val length = summary.getDouble("lengthInMeters")
  // each step runs from its own maneuver to the next one
  val instructions = route.optJSONObject("guidance")?.optJSONArray("instructions") ?: JSONArray()
  val found = ArrayList<Pair<Step, Double>>()
  for (i in 0 until instructions.length()) {
    val instruction = instructions.getJSONObject(i)
    val step = stepOf(instruction) ?: continue
    found += step to instruction.optDouble("routeOffsetInMeters", 0.0)
  }
  val steps =
    found.mapIndexed { i, (step, offset) ->
      val next = found.getOrNull(i + 1)?.second ?: length
      step.copy(distance = (next - offset).coerceAtLeast(0.0))
    }
  val sections = route.optJSONArray("sections") ?: JSONArray()
  val jams =
    (0 until sections.length()).mapNotNull { i ->
      val section = sections.getJSONObject(i)
      if (section.optString("sectionType") != "TRAFFIC") return@mapNotNull null
      Jam(
        section.optInt("startPointIndex"),
        section.optInt("endPointIndex"),
        section.optInt("magnitudeOfDelay", 1).coerceIn(1, 4),
      )
    }
  return Route(
    points,
    length,
    summary.getDouble("travelTimeInSeconds"),
    steps,
    trafficDelay = summary.optDouble("trafficDelayInSeconds", 0.0),
    jams = jams,
    live = true,
  )
}

/** The slow stretches of a route, as map lines with a level for their color. */
fun jamsJson(route: Route?): String {
  if (route == null || route.jams.isEmpty()) return """{"type":"FeatureCollection","features":[]}"""
  val features =
    route.jams.mapNotNull { jam ->
      val slice = route.points.subList(jam.from.coerceIn(0, route.points.size), (jam.to + 1).coerceIn(0, route.points.size))
      if (slice.size < 2) return@mapNotNull null
      val coords = slice.joinToString(",") { "[${it[0]},${it[1]}]" }
      """{"type":"Feature","properties":{"level":${jam.level}},"geometry":{"type":"LineString","coordinates":[$coords]}}"""
    }
  return """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""
}

/** A crash, closure, roadwork or jam reported on the roads. */
data class Incident(val lat: Double, val lon: Double, val kind: IncidentKind, val text: String, val delay: Double)

enum class IncidentKind(val pin: String, @DrawableRes val icon: Int, val color: Long, val label: String) {
  Crash("pin-crash", R.drawable.ic_car_crash, 0xFFFF4D6D, "Crash"),
  Jam("pin-jam", R.drawable.ic_traffic, 0xFFFFB347, "Traffic jam"),
  Closed("pin-closed", R.drawable.ic_block, 0xFFFF4D6D, "Road closed"),
  Roadwork("pin-roadwork", R.drawable.ic_construction, 0xFFFFD166, "Roadwork"),
  Hazard("pin-hazard", R.drawable.ic_warning, 0xFFFFD166, "Hazard"),
}

private fun kindOf(category: Int) =
  when (category) {
    1 -> IncidentKind.Crash
    6 -> IncidentKind.Jam
    7, 9 -> IncidentKind.Roadwork
    8 -> IncidentKind.Closed
    else -> IncidentKind.Hazard
  }

/** Incidents in a box about 20 miles across around a spot. */
suspend fun fetchIncidents(lat: Double, lon: Double): List<Incident> {
  val box = "${lon - 0.3},${lat - 0.25},${lon + 0.3},${lat + 0.25}"
  val fields = "{incidents{geometry{type,coordinates},properties{iconCategory,magnitudeOfDelay,events{description},from,to,delay}}}"
  val json =
    tomtom(
      "https://api.tomtom.com/traffic/services/5/incidentDetails?key=$key&bbox=$box" +
        "&fields=" + java.net.URLEncoder.encode(fields, "UTF-8") + "&language=en-US&timeValidityFilter=present"
    )
  val incidents = json.optJSONArray("incidents") ?: return emptyList()
  return (0 until incidents.length()).mapNotNull { i ->
    val incident = incidents.getJSONObject(i)
    val geometry = incident.optJSONObject("geometry") ?: return@mapNotNull null
    val props = incident.optJSONObject("properties") ?: JSONObject()
    // lines get their pin at the start, where the trouble begins
    val coords = geometry.optJSONArray("coordinates") ?: return@mapNotNull null
    val first = if (geometry.optString("type") == "Point") coords else coords.optJSONArray(0) ?: return@mapNotNull null
    val event = props.optJSONArray("events")?.optJSONObject(0)?.optString("description").orEmpty()
    val where = listOf(props.optString("from"), props.optString("to")).filter { it.isNotBlank() && it != "null" }
    val kind = kindOf(props.optInt("iconCategory", 0))
    val text =
      buildString {
        append(event.ifBlank { kind.label })
        if (where.isNotEmpty()) append(" · ${where.joinToString(" to ")}")
      }
    Incident(first.getDouble(1), first.getDouble(0), kind, text, props.optDouble("delay", 0.0))
  }
}

fun incidentsJson(list: List<Incident>): String {
  val features =
    list.joinToString(",") { incident ->
      val props = JSONObject().put("pin", incident.kind.pin).put("text", incident.text).put("kind", incident.kind.name)
      """{"type":"Feature","properties":$props,"geometry":{"type":"Point","coordinates":[${incident.lon},${incident.lat}]}}"""
    }
  return """{"type":"FeatureCollection","features":[$features]}"""
}

/** Vector traffic-flow tiles from TomTom, for the slow roads drawn on the map. */
fun trafficTilesUrl(): String = "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.pbf?key=$key"

/** A few lines to say when the trouble on the map is tapped. */
fun incidentQuip(kind: IncidentKind): String =
  when (kind) {
    IncidentKind.Crash -> "Crash ahead. Not yours, keep it that way."
    IncidentKind.Jam -> "Traffic jam. Great time to rethink your playlist."
    IncidentKind.Closed -> "Road closed. The game won't let you through."
    IncidentKind.Roadwork -> "Roadwork. Orange cones have claimed this territory."
    IncidentKind.Hazard -> "Something's up on the road. Eyes open."
  }
