package app.glowmap

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Place(
  val name: String,
  val detail: String,
  val lat: Double,
  val lon: Double,
)

data class Step(
  val type: String,
  val modifier: String,
  val name: String,
  val exit: Int,
  val distance: Double,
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

/** Places that match the text, the ones near [lat], [lon] first. Uses Photon, built on OpenStreetMap. */
suspend fun searchPlaces(query: String, lat: Double?, lon: Double?): List<Place> {
  val q = URLEncoder.encode(query, "UTF-8")
  val near = if (lat != null && lon != null) "&lat=$lat&lon=$lon" else ""
  val json = getJson("https://photon.komoot.io/api/?q=$q&limit=8&lang=en$near")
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
  val legSteps = route.getJSONArray("legs").getJSONObject(0).getJSONArray("steps")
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
      )
    }
  return Route(points, route.getDouble("distance"), route.getDouble("duration"), steps)
}
