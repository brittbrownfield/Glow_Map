package app.glowmap

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import org.json.JSONObject

data class Place(
  val name: String,
  val detail: String,
  val lat: Double,
  val lon: Double,
)

/** One lane at a turn: the ways it goes, and whether it leads along the route. */
data class Lane(val indications: List<String>, val valid: Boolean)

data class Step(
  val type: String,
  val modifier: String,
  val name: String,
  val exit: Int,
  val distance: Double,
  val lanes: List<Lane> = emptyList(),
)

data class Route(
  /** Longitude, latitude pairs. */
  val points: List<DoubleArray>,
  val distance: Double,
  val duration: Double,
  val steps: List<Step>,
)

private const val USER_AGENT = "GlowMap/1.0 (personal navigation app)"

private suspend fun getJson(url: String): JSONObject =
  withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.setRequestProperty("User-Agent", USER_AGENT)
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    try {
      if (connection.responseCode !in 200..299) {
        error("The server answered ${connection.responseCode}")
      }
      JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

private const val NEARBY_DEGREES = 0.75

private fun parsePhoton(json: JSONObject, query: String): List<Place> {
  val features = json.getJSONArray("features")
  return (0 until features.length()).map { i ->
    val feature = features.getJSONObject(i)
    val coords = feature.getJSONObject("geometry").getJSONArray("coordinates")
    val props = feature.getJSONObject("properties")
    val street =
      listOf(props.optString("housenumber"), props.optString("street"))
        .filter { it.isNotBlank() }
        .joinToString(" ")
    val name = props.optString("name").ifBlank { street.ifBlank { query } }
    val detail =
      listOf(street.takeIf { it != name }, props.optString("city"), props.optString("state"))
        .filter { !it.isNullOrBlank() }
        .joinToString(", ")
    Place(name, detail, coords.getDouble(1), coords.getDouble(0))
  }
}

/**
 * Places that match the text. Places within about 50 miles come first, nearest first; further ones
 * follow only after them. Uses Photon, built on OpenStreetMap.
 */
suspend fun searchPlaces(query: String, lat: Double?, lon: Double?): List<Place> =
  coroutineScope {
    val q = URLEncoder.encode(query, "UTF-8")
    val base = "https://photon.komoot.io/api/?q=$q&lang=en"
    if (lat == null || lon == null) return@coroutineScope parsePhoton(getJson("$base&limit=10"), query)
    val d = NEARBY_DEGREES
    val nearby = async {
      runCatching {
          parsePhoton(getJson("$base&limit=15&bbox=${lon - d},${lat - d},${lon + d},${lat + d}"), query)
        }
        .getOrDefault(emptyList())
    }
    val wide = async {
      parsePhoton(getJson("$base&limit=10&lat=$lat&lon=$lon&location_bias_scale=0.1&zoom=9"), query)
    }
    val here = doubleArrayOf(lon, lat)
    fun List<Place>.nearestFirst() = sortedBy { distance(here, doubleArrayOf(it.lon, it.lat)) }
    val close = nearby.await().nearestFirst()
    val far = runCatching { wide.await() }.getOrDefault(emptyList()).nearestFirst()
    (close + far)
      .distinctBy { "%.4f,%.4f".format(it.lat, it.lon) }
      .take(12)
  }

/** Kinds of places to look for around the car. */
enum class Category(val label: String, val filter: String, val fallbackName: String) {
  Gas("Gas", "[\"amenity\"=\"fuel\"]", "Gas station"),
  Food("Food", "[\"amenity\"~\"^(restaurant|fast_food)$\"]", "Restaurant"),
  Coffee("Coffee", "[\"amenity\"=\"cafe\"]", "Coffee"),
  Grocery("Grocery", "[\"shop\"~\"^(supermarket|grocery)$\"]", "Grocery store"),
  Parking("Parking", "[\"amenity\"=\"parking\"]", "Parking"),
}

private suspend fun overpass(category: Category, lat: Double, lon: Double, radius: Int): List<Place> {
  val query = "[out:json][timeout:20];nwr${category.filter}(around:$radius,$lat,$lon);out center 80;"
  val json = getJson("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8"))
  val elements = json.getJSONArray("elements")
  return (0 until elements.length()).mapNotNull { i ->
    val element = elements.getJSONObject(i)
    val center = element.optJSONObject("center")
    val pLat = center?.optDouble("lat") ?: element.optDouble("lat")
    val pLon = center?.optDouble("lon") ?: element.optDouble("lon")
    if (pLat.isNaN() || pLon.isNaN()) return@mapNotNull null
    val tags = element.optJSONObject("tags") ?: JSONObject()
    val name = tags.optString("name").ifBlank { tags.optString("brand") }.ifBlank { category.fallbackName }
    val street =
      listOf(tags.optString("addr:housenumber"), tags.optString("addr:street"))
        .filter { it.isNotBlank() }
        .joinToString(" ")
    Place(name, street.ifBlank { tags.optString("addr:city") }, pLat, pLon)
  }
}

/** The nearest places of a kind, from OpenStreetMap through the Overpass API. */
suspend fun searchCategory(category: Category, lat: Double, lon: Double): List<Place> {
  var places = overpass(category, lat, lon, 8_000)
  if (places.size < 5) places = overpass(category, lat, lon, 25_000)
  val here = doubleArrayOf(lon, lat)
  return places.sortedBy { distance(here, doubleArrayOf(it.lon, it.lat)) }.take(20)
}

/** A driving route with its turns. Uses the public OSRM server, built on OpenStreetMap. */
suspend fun fetchRoute(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Route {
  val json =
    getJson(
      "https://router.project-osrm.org/route/v1/driving/$fromLon,$fromLat;$toLon,$toLat" +
        "?overview=full&geometries=geojson&steps=true"
    )
  val route = json.getJSONArray("routes").getJSONObject(0)
  val coords = route.getJSONObject("geometry").getJSONArray("coordinates")
  val points =
    (0 until coords.length()).map { i ->
      val c = coords.getJSONArray(i)
      doubleArrayOf(c.getDouble(0), c.getDouble(1))
    }
  val leg = route.getJSONArray("legs").getJSONObject(0)
  val legSteps = leg.getJSONArray("steps")
  val steps =
    (0 until legSteps.length()).map { i ->
      val step = legSteps.getJSONObject(i)
      val maneuver = step.getJSONObject("maneuver")
      Step(
        type = maneuver.optString("type"),
        modifier = maneuver.optString("modifier"),
        name = step.optString("name"),
        exit = maneuver.optInt("exit", 0),
        distance = step.optDouble("distance", 0.0),
        lanes = lanesOf(step),
      )
    }
  return Route(points, route.getDouble("distance"), route.getDouble("duration"), steps)
}

// the lanes at the turn itself, where the step's first intersection is
private fun lanesOf(step: JSONObject): List<Lane> {
  val lanes =
    step.optJSONArray("intersections")?.optJSONObject(0)?.optJSONArray("lanes") ?: return emptyList()
  return (0 until lanes.length()).map { i ->
    val lane = lanes.getJSONObject(i)
    val indications = lane.optJSONArray("indications")
    Lane(
      indications = (0 until (indications?.length() ?: 0)).map { indications!!.getString(it) },
      valid = lane.optBoolean("valid", false),
    )
  }
}

/**
 * The speed limit in mph of the road nearest to the car, from OpenStreetMap through the Overpass
 * API. Null when no road nearby has one.
 */
suspend fun fetchSpeedLimit(lat: Double, lon: Double): Int? {
  val query = "[out:json][timeout:10];way(around:25,$lat,$lon)[highway][maxspeed];out tags geom;"
  val json = getJson("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8"))
  val ways = json.getJSONArray("elements")
  val here = doubleArrayOf(lon, lat)
  var best: Int? = null
  var bestDistance = Double.MAX_VALUE
  for (i in 0 until ways.length()) {
    val way = ways.getJSONObject(i)
    val limit = parseMaxSpeed(way.optJSONObject("tags")?.optString("maxspeed").orEmpty()) ?: continue
    val geometry = way.optJSONArray("geometry") ?: continue
    for (j in 0 until geometry.length()) {
      val node = geometry.getJSONObject(j)
      val d = distance(here, doubleArrayOf(node.getDouble("lon"), node.getDouble("lat")))
      if (d < bestDistance) {
        bestDistance = d
        best = limit
      }
    }
  }
  return best
}

// "40 mph", or a plain number in km/h
private fun parseMaxSpeed(value: String): Int? {
  val number = Regex("\\d+").find(value)?.value?.toIntOrNull() ?: return null
  return if (value.contains("mph")) number else ((number * 0.621371) / 5).roundToInt() * 5
}
