package app.glowmap

import androidx.annotation.DrawableRes
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.roundToInt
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

/** The posted speed limit over a stretch of the route, by point index, in mph. */
data class Limit(val from: Int, val to: Int, val mph: Int)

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
      // a few road names come back misspelled as "Highwayy"
      .replace(Regex("\\b(Highway|Hwy)y\\b"), "$1")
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
        "&sectionType=traffic&sectionType=speedLimit&routeRepresentation=polyline&language=en-US$facing"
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
  val found = ArrayList<Triple<Step, Double, Double>>()
  for (i in 0 until instructions.length()) {
    val instruction = instructions.getJSONObject(i)
    val step = stepOf(instruction) ?: continue
    // each instruction says how long the drive takes up to it, so every step gets its own time:
    // a mile of side streets then takes as long as it really does, not a highway mile's worth
    found += Triple(step, instruction.optDouble("routeOffsetInMeters", 0.0), instruction.optDouble("travelTimeInSeconds", -1.0))
  }
  val total = summary.getDouble("travelTimeInSeconds")
  val timed = found.all { it.third >= 0 }
  val steps =
    found.mapIndexed { i, (step, offset, at) ->
      val nextStep = found.getOrNull(i + 1)
      val next = nextStep?.second ?: length
      val until = nextStep?.third ?: total
      step.copy(distance = (next - offset).coerceAtLeast(0.0), duration = if (timed) (until - at).coerceAtLeast(0.0) else 0.0)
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
  // posted limits come in km/h; US signs are in steps of 5 mph
  val limits =
    (0 until sections.length()).mapNotNull { i ->
      val section = sections.getJSONObject(i)
      if (section.optString("sectionType") != "SPEED_LIMIT") return@mapNotNull null
      val kmh = section.optDouble("maxSpeedLimitInKmh", 0.0)
      if (kmh <= 0) return@mapNotNull null
      Limit(section.optInt("startPointIndex"), section.optInt("endPointIndex"), ((kmh * 0.621371) / 5).roundToInt() * 5)
    }
  return Route(
    points,
    length,
    summary.getDouble("travelTimeInSeconds"),
    steps,
    trafficDelay = summary.optDouble("trafficDelayInSeconds", 0.0),
    jams = jams,
    limits = limits,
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

// ---- Places from TomTom's business directory, much fuller than OpenStreetMap in US suburbs ----

/** TomTom's place types, turned into the OpenStreetMap-style kinds the pins and missions know. */
private fun kindOf(poi: JSONObject): String {
  val code = poi.optJSONArray("classifications")?.optJSONObject(0)?.optString("code").orEmpty()
  val names = poi.optJSONArray("categories")?.let { list -> (0 until list.length()).joinToString(" ") { list.optString(it) } }.orEmpty().lowercase()
  return when (code) {
    "PETROL_STATION" -> "fuel"
    "ELECTRIC_VEHICLE_STATION" -> "charging_station"
    "RESTAURANT" -> "restaurant"
    "CAFE_PUB" -> if ("pub" in names || "bar" in names) "bar" else "cafe"
    "MARKET" -> "grocery"
    "SHOP" ->
      when {
        "supermarket" in names || "grocery" in names || "convenience" in names -> "grocery"
        "pharmac" in names || "drug" in names -> "pharmacy"
        else -> "shop"
      }
    "SHOPPING_CENTER", "DEPARTMENT_STORE" -> "shop"
    "PHARMACY" -> "pharmacy"
    "OPEN_PARKING_AREA", "PARKING_GARAGE" -> "parking"
    "ATM" -> "atm"
    "BANK" -> "bank"
    "HOTEL_MOTEL" -> "lodging"
    "HOSPITAL_POLYCLINIC", "DOCTOR", "DENTIST", "EMERGENCY_MEDICAL_SERVICE" -> "hospital"
    "SCHOOL", "COLLEGE_UNIVERSITY" -> "school"
    "SPORTS_CENTER", "CLUB_ASSOCIATION" -> if ("fitness" in names || "gym" in names) "fitness" else ""
    "CINEMA" -> "cinema"
    "THEATER" -> "theatre"
    else -> if ("coffee" in names) "cafe" else if ("restaurant" in names) "restaurant" else ""
  }
}

private fun placesFrom(json: JSONObject): List<Place> {
  val results = json.optJSONArray("results") ?: return emptyList()
  return (0 until results.length()).mapNotNull { i ->
    val result = results.getJSONObject(i)
    val position = result.optJSONObject("position") ?: return@mapNotNull null
    val address = result.optJSONObject("address") ?: JSONObject()
    val poi = result.optJSONObject("poi")
    if (poi != null) {
      val street = listOf(address.optString("streetNumber"), address.optString("streetName")).filter { it.isNotBlank() }.joinToString(" ")
      val town = address.optString("municipality")
      Place(
        poi.optString("name"),
        listOf(street, town).filter { it.isNotBlank() }.joinToString(", "),
        position.getDouble("lat"),
        position.getDouble("lon"),
        kindOf(poi),
        result.optString("id"),
      )
    } else {
      // a street address rather than a business
      val line = address.optString("freeformAddress")
      val first = line.substringBefore(",").trim()
      if (first.isBlank()) return@mapNotNull null
      Place(first, line.substringAfter(",", "").trim(), position.getDouble("lat"), position.getDouble("lon"), "address")
    }
  }
}

private fun enc(text: String) = java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")

/** Names and addresses that match what's typed, nearest first. */
suspend fun tomtomSearch(query: String, lat: Double?, lon: Double?): List<Place> {
  val near = if (lat != null && lon != null) "&lat=$lat&lon=$lon" else ""
  return placesFrom(
    tomtom(
      "https://api.tomtom.com/search/2/search/${enc(query)}.json?key=$key&limit=12&countrySet=US&typeahead=true&language=en-US$near"
    )
  )
}

private fun categoryWords(category: Category) =
  when (category) {
    Category.Gas -> "petrol station"
    Category.Charging -> "electric vehicle station"
    Category.Food -> "restaurant"
    Category.Coffee -> "coffee shop"
    Category.Grocery -> "supermarket"
    Category.Pharmacy -> "pharmacy"
    Category.Parking -> "parking"
    Category.Atm -> "atm"
    Category.Drinks -> "liquor store"
  }

/** TomTom's own category numbers: an exact match, where the words alone are a fuzzy one. */
private fun categoryIds(category: Category): String? =
  when (category) {
    Category.Gas -> "7311"
    Category.Charging -> "7309"
    Category.Food -> "7315"
    Category.Coffee -> "9376002"
    Category.Grocery -> "7332"
    Category.Pharmacy -> "7326"
    Category.Parking -> "7369,7313"
    Category.Atm -> "7397"
    // no confirmed number for liquor stores: the words alone, filtered below
    Category.Drinks -> null
  }

/** The closest places of a kind. */
suspend fun tomtomCategory(category: Category, lat: Double, lon: Double): List<Place> {
  val base =
    "https://api.tomtom.com/search/2/categorySearch/${enc(categoryWords(category))}.json" +
      "?key=$key&lat=$lat&lon=$lon&radius=15000&limit=25&language=en-US"
  // the exact category first; the words alone if that finds nothing
  val ids = categoryIds(category)
  val exact = if (ids == null) emptyList() else runCatching { placesFrom(tomtom("$base&categorySet=$ids")) }.getOrDefault(emptyList())
  return (exact.ifEmpty { placesFrom(tomtom(base)) })
    // the search is fuzzy: "supermarket" also brings back Macy's. Keep what TomTom files under this
    // kind, plus anything it didn't file at all
    .filter { it.category() == category || it.kind.isBlank() }
    .map { if (it.category() == null) it.copy(kind = category.name) else it }
}

/** Every business around a spot, for the pins on the map. */
suspend fun tomtomNearby(lat: Double, lon: Double, radius: Int): List<Place> =
  placesFrom(
    tomtom("https://api.tomtom.com/search/2/nearbySearch/.json?key=$key&lat=$lat&lon=$lon&radius=$radius&limit=100&language=en-US")
  )

/** Map pins for the directory's places, each with its own kind's bubble. */
fun placesJson(list: List<Place>): String {
  val features =
    list.joinToString(",") { place ->
      val props = JSONObject().put("name", place.name).put("detail", place.detail).put("kind", place.kind).put("pin", pinFor(place.kind))
      """{"type":"Feature","properties":$props,"geometry":{"type":"Point","coordinates":[${place.lon},${place.lat}]}}"""
    }
  return """{"type":"FeatureCollection","features":[$features]}"""
}

/** Street addresses matching what's typed, house numbers included, nearest first. */
suspend fun tomtomGeocode(query: String, lat: Double?, lon: Double?): List<Place> {
  val near = if (lat != null && lon != null) "&lat=$lat&lon=$lon" else ""
  return placesFrom(
    tomtom("https://api.tomtom.com/search/2/geocode/${enc(query)}.json?key=$key&countrySet=US&limit=5&language=en-US$near")
  )
}

/** The street address at a spot, and the town it's in. */
suspend fun tomtomReverse(lat: Double, lon: Double): Pair<Place, Town>? {
  val json = tomtom("https://api.tomtom.com/search/2/reverseGeocode/$lat,$lon.json?key=$key&language=en-US")
  val address = json.optJSONArray("addresses")?.optJSONObject(0)?.optJSONObject("address") ?: return null
  val street = listOf(address.optString("streetNumber"), address.optString("streetName")).filter { it.isNotBlank() }.joinToString(" ")
  val city = address.optString("municipality")
  val state = address.optString("countrySubdivision")
  val zip = address.optString("postalCode").take(5)
  val place =
    Place(
      street.ifBlank { "Dropped pin" },
      listOf(city, "$state $zip".trim()).filter { it.isNotBlank() }.joinToString(", "),
      lat,
      lon,
      "address",
    )
  return place to Town(city, state, zip)
}

// ---- a closer look at a business: hours, phone, rating, photos ----

class PlaceInfo(
  val category: String,
  val hours: String?,
  val openNow: Boolean?,
  val phone: String,
  val website: String,
  val rating: Double?,
  val ratings: Int,
  val price: String,
  val photos: List<String>,
  val about: String,
  /** The chain it belongs to, as TomTom names it ("Sonic Drive-In"). */
  val brand: String = "",
)

/** Everything TomTom knows about a place; looks it up by name and spot when it has no id yet. */
suspend fun tomtomPlaceInfo(place: Place): PlaceInfo? {
  if (!hasTraffic) return null
  val result =
    if (place.id.isNotBlank()) {
      tomtom("https://api.tomtom.com/search/2/place.json?key=$key&entityId=${enc(place.id)}&openingHours=nextSevenDays&language=en-US")
        .optJSONArray("results")?.optJSONObject(0)
    } else {
      tomtom(
        "https://api.tomtom.com/search/2/poiSearch/${enc(place.name)}.json?key=$key&lat=${place.lat}&lon=${place.lon}" +
          "&radius=250&limit=1&openingHours=nextSevenDays&language=en-US"
      ).optJSONArray("results")?.optJSONObject(0)
    } ?: return null
  val poi = result.optJSONObject("poi") ?: return null
  val categories = poi.optJSONArray("categories")?.let { list -> (0 until list.length()).map { list.optString(it) } }.orEmpty()
  val (hours, open) = openingHours(poi.optJSONObject("openingHours"))
  var rating: Double? = null
  var ratings = 0
  var price = ""
  var about = ""
  val photos = mutableListOf<String>()
  // the extras (rating, price, photos) live behind a second id, and not every place has them
  val detailsId = result.optJSONObject("dataSources")?.optJSONObject("poiDetails")?.optString("id")
    ?: result.optJSONObject("dataSources")?.optJSONArray("poiDetails")?.optJSONObject(0)?.optString("id")
  if (!detailsId.isNullOrBlank()) {
    runCatching {
      val details = tomtom("https://api.tomtom.com/search/2/poiDetails.json?key=$key&id=${enc(detailsId)}&language=en-US").optJSONObject("result")
      if (details != null) {
        details.optJSONObject("rating")?.let {
          rating = it.optDouble("value").takeIf { v -> !v.isNaN() }
          ratings = it.optInt("totalRatings")
        }
        price = details.optJSONObject("priceRange")?.optString("label").orEmpty()
        about = details.optString("description")
        val list = details.optJSONArray("photos") ?: JSONArray()
        for (i in 0 until minOf(list.length(), 6)) {
          val id = list.optJSONObject(i)?.optString("id").orEmpty()
          if (id.isNotBlank()) photos += "https://api.tomtom.com/search/2/poiPhoto?key=$key&id=${enc(id)}&height=240&width=320"
        }
      }
    }
  }
  val website = poi.optString("url").let { if (it.isNotBlank() && !it.startsWith("http")) "https://$it" else it }
  return PlaceInfo(
    category = categories.firstOrNull()?.replaceFirstChar { it.uppercase() }.orEmpty(),
    hours = hours,
    openNow = open,
    phone = poi.optString("phone"),
    website = website,
    rating = rating,
    ratings = ratings,
    price = price,
    photos = photos,
    about = about,
    brand = poi.optJSONArray("brands")?.optJSONObject(0)?.optString("name").orEmpty(),
  )
}

/** "Open · closes 9 PM" or "Closed · opens Tue 7 AM", from TomTom's week of opening times. */
private fun openingHours(json: JSONObject?): Pair<String?, Boolean?> {
  val ranges = json?.optJSONArray("timeRanges") ?: return null to null
  fun at(o: JSONObject?): java.time.LocalDateTime? {
    o ?: return null
    val date = runCatching { java.time.LocalDate.parse(o.optString("date")) }.getOrNull() ?: return null
    return date.atTime(o.optInt("hour"), o.optInt("minute"))
  }
  val spans = (0 until ranges.length()).mapNotNull { i ->
    val r = ranges.optJSONObject(i) ?: return@mapNotNull null
    val start = at(r.optJSONObject("startTime")) ?: return@mapNotNull null
    val end = at(r.optJSONObject("endTime")) ?: return@mapNotNull null
    start to end
  }.sortedBy { it.first }
  if (spans.isEmpty()) return null to null
  val now = java.time.LocalDateTime.now()
  val clock = java.time.format.DateTimeFormatter.ofPattern("h:mm a")
  fun say(t: java.time.LocalDateTime) = t.format(clock).replace(":00", "")
  // open around the clock
  if (spans.any { java.time.Duration.between(it.first, it.second).toHours() >= 23 && !now.isBefore(it.first) && now.isBefore(it.second) })
    return "Open 24 hours" to true
  spans.firstOrNull { !now.isBefore(it.first) && now.isBefore(it.second) }?.let { return "Open · closes ${say(it.second)}" to true }
  val next = spans.firstOrNull { it.first.isAfter(now) } ?: return "Closed" to false
  val day = if (next.first.toLocalDate() == now.toLocalDate()) "" else next.first.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US) + " "
  return "Closed · opens $day${say(next.first)}" to false
}

// keeps recently viewed place thumbnails and fullscreen photos instant without re-downloading
private val photoCache =
  object : android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024) {
    override fun sizeOf(key: String, value: android.graphics.Bitmap): Int =
      (value.allocationByteCount / 1024).coerceAtLeast(1)
  }

/** A photo (TomTom or Wikimedia), as an image the app can draw. */
suspend fun loadPhoto(url: String): android.graphics.Bitmap? {
  photoCache.get(url)?.takeIf { !it.isRecycled }?.let { return it }
  return withContext(Dispatchers.IO) {
    photoCache.get(url)?.takeIf { !it.isRecycled }?.let { return@withContext it }
    runCatching {
      val connection = URL(url).openConnection() as HttpURLConnection
      // Wikimedia turns away requests that don't say who's asking
      connection.setRequestProperty("User-Agent", "GlowMap/1.0 (personal navigation app)")
      connection.connectTimeout = 15_000
      connection.readTimeout = 20_000
      try {
        if (connection.responseCode !in 200..299) null
        else {
          val whole = connection.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
          val across = url.substringAfter("#pano=", "").toDoubleOrNull()
          val result = if (whole == null || across == null) whole else panoSlice(whole, across)
          if (result != null && !result.isRecycled) photoCache.put(url, result)
          result
        }
      } finally {
        connection.disconnect()
      }
    }.getOrNull()
  }
}

/**
 * The part of a 360° photo facing one way: a 60° slice centred at [across] (0 to 1 along the
 * picture), and only the middle band, so neither the sky nor the car's hood fills it.
 */
private fun panoSlice(pano: android.graphics.Bitmap, across: Double): android.graphics.Bitmap {
  val w = pano.width
  val h = pano.height
  // a 60° slice: about what a phone camera sees, so the place isn't tiny
  val sliceW = w / 6
  val top = (h * 0.35).toInt()
  val sliceH = (h * 0.30).toInt().coerceAtLeast(1)
  val left = ((across * w).toInt() - sliceW / 2 + w) % w
  val out = android.graphics.Bitmap.createBitmap(sliceW, sliceH, android.graphics.Bitmap.Config.ARGB_8888)
  val canvas = android.graphics.Canvas(out)
  // the slice can run off the right edge and carry on from the left
  val first = minOf(sliceW, w - left)
  canvas.drawBitmap(pano, android.graphics.Rect(left, top, left + first, top + sliceH), android.graphics.Rect(0, 0, first, sliceH), null)
  if (first < sliceW) {
    canvas.drawBitmap(pano, android.graphics.Rect(0, top, sliceW - first, top + sliceH), android.graphics.Rect(first, 0, sliceW, sliceH), null)
  }
  pano.recycle()
  return out
}
