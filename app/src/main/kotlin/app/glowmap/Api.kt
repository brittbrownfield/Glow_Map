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
  /** What sort of place: a [Category] name, or an OpenStreetMap class like "fuel". */
  val kind: String = "",
  /** TomTom's id for a business, when it came from TomTom: the key to its hours, photos and so on. */
  val id: String = "",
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
  /** Seconds the server expects this step to take; 0 when it didn't say. */
  val duration: Double = 0.0,
)

data class Route(
  /** Longitude, latitude pairs. */
  val points: List<DoubleArray>,
  val distance: Double,
  val duration: Double,
  val steps: List<Step>,
  /** How much longer than an empty road the trip takes, from live traffic; 0 without it. */
  val trafficDelay: Double = 0.0,
  /** Slow stretches along the way. */
  val jams: List<Jam> = emptyList(),
  /** Posted speed limits along the way, where the live traffic service knows them. */
  val limits: List<Limit> = emptyList(),
  /** Whether this route came from the live traffic service. */
  val live: Boolean = false,
)

private const val USER_AGENT = "GlowMap/1.0 (personal navigation app)"

private suspend fun getJson(url: String, wait: Int = 20_000): JSONObject =
  withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.setRequestProperty("User-Agent", USER_AGENT)
    connection.connectTimeout = minOf(15_000, wait)
    connection.readTimeout = wait
    try {
      if (connection.responseCode !in 200..299) {
        error("The server answered ${connection.responseCode}")
      }
      JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

/**
 * Overpass, the OpenStreetMap search, runs on a few public servers. The main one turns people away
 * when busy, so the others get a try.
 */
private val overpassServers =
  listOf(
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
  )

private suspend fun overpassJson(query: String, quick: Boolean = false): JSONObject {
  var failure: Exception? = null
  // a quick ask gives each server a few seconds and tries only two
  for (server in if (quick) overpassServers.take(2) else overpassServers) {
    try {
      return getJson("$server?data=" + URLEncoder.encode(query, "UTF-8"), if (quick) 7_000 else 20_000)
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      failure = e
    }
  }
  throw failure ?: IllegalStateException("No place server answered")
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
enum class Category(val label: String, val filter: String, val fallbackName: String, val color: Long) {
  Gas("Gas", "[\"amenity\"=\"fuel\"]", "Gas station", 0xFFFFB347),
  Charging("EV charging", "[\"amenity\"=\"charging_station\"]", "Charging station", 0xFF5CFFB0),
  Food("Food", "[\"amenity\"~\"^(restaurant|fast_food)$\"]", "Restaurant", 0xFFFF5C8A),
  Coffee("Coffee", "[\"amenity\"=\"cafe\"]", "Coffee", 0xFFE8A06B),
  Grocery("Grocery", "[\"shop\"~\"^(supermarket|grocery)$\"]", "Grocery store", 0xFF4FD1FF),
  Pharmacy("Pharmacy", "[\"amenity\"=\"pharmacy\"]", "Pharmacy", 0xFF7CF29A),
  Drinks("Drinks", "[\"shop\"~\"^(alcohol|wine|beverages)$\"]", "Liquor store", 0xFFB48CFF),
  Parking("Parking", "[\"amenity\"=\"parking\"]", "Parking", 0xFF7C9CFF),
  Atm("ATM", "[\"amenity\"=\"atm\"]", "ATM", 0xFFC9B6FF),
}

private suspend fun overpass(category: Category, lat: Double, lon: Double, radius: Int): List<Place> {
  val query = "[out:json][timeout:20];nwr${category.filter}(around:$radius,$lat,$lon);out center 80;"
  val json = overpassJson(query)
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
    Place(name, street.ifBlank { tags.optString("addr:city") }, pLat, pLon, category.name)
  }
}

/** The nearest places of a kind, from OpenStreetMap through the Overpass API. */
suspend fun searchCategory(category: Category, lat: Double, lon: Double): List<Place> {
  val places = overpass(category, lat, lon, 15_000)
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
        duration = step.optDouble("duration", 0.0),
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
  val json = overpassJson(query)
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

private val STATES =
  mapOf(
    "Alabama" to "AL", "Alaska" to "AK", "Arizona" to "AZ", "Arkansas" to "AR", "California" to "CA",
    "Colorado" to "CO", "Connecticut" to "CT", "Delaware" to "DE", "District of Columbia" to "DC",
    "Florida" to "FL", "Georgia" to "GA", "Hawaii" to "HI", "Idaho" to "ID", "Illinois" to "IL",
    "Indiana" to "IN", "Iowa" to "IA", "Kansas" to "KS", "Kentucky" to "KY", "Louisiana" to "LA",
    "Maine" to "ME", "Maryland" to "MD", "Massachusetts" to "MA", "Michigan" to "MI",
    "Minnesota" to "MN", "Mississippi" to "MS", "Missouri" to "MO", "Montana" to "MT",
    "Nebraska" to "NE", "Nevada" to "NV", "New Hampshire" to "NH", "New Jersey" to "NJ",
    "New Mexico" to "NM", "New York" to "NY", "North Carolina" to "NC", "North Dakota" to "ND",
    "Ohio" to "OH", "Oklahoma" to "OK", "Oregon" to "OR", "Pennsylvania" to "PA",
    "Rhode Island" to "RI", "South Carolina" to "SC", "South Dakota" to "SD", "Tennessee" to "TN",
    "Texas" to "TX", "Utah" to "UT", "Vermont" to "VT", "Virginia" to "VA", "Washington" to "WA",
    "West Virginia" to "WV", "Wisconsin" to "WI", "Wyoming" to "WY",
  )

/** The town, state and ZIP code around the car, for completing typed addresses. */
data class Town(val city: String, val state: String, val zip: String)

suspend fun townAround(lat: Double, lon: Double): Town? {
  val json = getJson("https://photon.komoot.io/reverse?lat=$lat&lon=$lon&lang=en&limit=1")
  val props = json.getJSONArray("features").optJSONObject(0)?.optJSONObject("properties") ?: return null
  val state = props.optString("state").let { STATES[it] ?: it }
  val city = props.optString("city").ifBlank { props.optString("town") }.ifBlank { props.optString("village") }
  return Town(city, state, props.optString("postcode").take(5))
}

private fun titleCase(text: String) =
  text.lowercase().split(" ").joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

/** Whether the text starts like a street address: a house number, then a street. */
fun looksLikeAddress(text: String) = Regex("^\\d+\\s+\\S").containsMatchIn(text.trim())

private suspend fun census(address: String): List<Place> {
  val json =
    getJson(
      "https://geocoding.geo.census.gov/geocoder/locations/onelineaddress?address=" +
        URLEncoder.encode(address, "UTF-8") + "&benchmark=Public_AR_Current&format=json"
    )
  val matches = json.getJSONObject("result").getJSONArray("addressMatches")
  return (0 until matches.length()).map { i ->
    val match = matches.getJSONObject(i)
    val coords = match.getJSONObject("coordinates")
    // "9014 MILLWOOD DR, ROWLETT, TX, 75088"
    val parts = match.getString("matchedAddress").split(", ")
    val detail =
      listOfNotNull(parts.getOrNull(1)?.let(::titleCase), parts.getOrNull(2), parts.getOrNull(3)).joinToString(", ")
    Place(titleCase(parts.first()), detail, coords.getDouble("y"), coords.getDouble("x"), "address")
  }
}

/**
 * A street address, found by the US Census Bureau's address lookup, which knows nearly every US
 * house number. The lookup needs the town or ZIP code, so the car's own fill in when the typed
 * address has neither, trying the fullest version first.
 */
suspend fun searchAddress(text: String, town: Town?): List<Place> {
  val typed = text.trim().trimEnd(',')
  if (!looksLikeAddress(typed)) return emptyList()
  val complete = typed.contains(",") || Regex("\\b\\d{5}$").containsMatchIn(typed)
  val tries =
    if (complete || town == null) {
      listOf(typed)
    } else {
      listOfNotNull(
        listOf(town.city, "${town.state} ${town.zip}".trim()).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }?.let { "$typed, $it" },
        town.zip.ifBlank { null }?.let { "$typed, $it" },
        listOf(town.city, town.state).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }?.let { "$typed, $it" },
      ).distinct()
    }
  var failure: Exception? = null
  for (address in tries) {
    try {
      val found = census(address)
      if (found.isNotEmpty()) return found
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      failure = e
    }
  }
  failure?.let { throw it }
  return emptyList()
}

// ---- open facts about a place: OpenStreetMap's tags, and Wikidata / Wikipedia for brands and landmarks ----

class OpenFacts(
  /** A sentence or two about the place, or about its brand for a chain. */
  val about: String,
  /** Where [about] came from, for the credit line: "Wikipedia" or "Wikidata". */
  val aboutSource: String,
  val logo: String?,
  val photo: String?,
  val cuisine: String,
  /** Short things worth knowing: "Drive-through", "Outdoor seating", "Wi-Fi"... */
  val tags: List<String>,
  val hours: String,
  val phone: String,
  val website: String,
  val menu: String,
)

/** The map's own tags for a place, found by name around its spot, plus what Wikidata knows. */
suspend fun openPlaceFacts(place: Place): OpenFacts? = coroutineScope {
  if (place.name.isBlank()) return@coroutineScope null
  // Wikipedia by name starts right away, alongside the slower map search
  val byName = async { runCatching { wikipediaBusiness(place.name.trim(), place.businessHint()) }.getOrNull() }
  // a forgiving name match: anything unusual (dots, apostrophes, ampersands) matches any letter
  val pattern = place.name.trim().replace(Regex("[^A-Za-z0-9 ]"), ".")
  val around = "around:250,${place.lat},${place.lon}"
  val query = "[out:json][timeout:8];(nwr($around)[\"name\"~\"^$pattern$\",i];nwr($around)[\"brand\"~\"^$pattern$\",i];);out tags center 6;"
  val elements = runCatching { overpassJson(query, quick = true).optJSONArray("elements") }.getOrNull()
  val here = doubleArrayOf(place.lon, place.lat)
  val best =
    elements?.let { list ->
      (0 until list.length()).mapNotNull { list.optJSONObject(it) }.minByOrNull { e ->
        val c = e.optJSONObject("center")
        val lat = c?.optDouble("lat") ?: e.optDouble("lat")
        val lon = c?.optDouble("lon") ?: e.optDouble("lon")
        if (lat.isNaN() || lon.isNaN()) Double.MAX_VALUE else distance(here, doubleArrayOf(lon, lat))
      }
    }
  val t = best?.optJSONObject("tags") ?: JSONObject()
  fun tag(vararg keys: String) = keys.firstNotNullOfOrNull { k -> t.optString(k).takeIf { it.isNotBlank() } }.orEmpty()
  fun yes(key: String) = t.optString(key) in setOf("yes", "only", "designated")

  val tags = buildList {
    if (t.optString("opening_hours") == "24/7") add("Open 24 hours")
    if (yes("drive_through")) add("Drive-through")
    if (t.optString("takeaway") == "only") add("Takeout only") else if (yes("takeaway")) add("Takeout")
    if (yes("delivery")) add("Delivery")
    if (yes("outdoor_seating")) add("Outdoor seating")
    if (yes("diet:vegan")) add("Vegan options") else if (yes("diet:vegetarian")) add("Vegetarian options")
    if (yes("diet:gluten_free")) add("Gluten-free options")
    if (t.optString("internet_access") in setOf("wlan", "yes", "wifi")) add("Wi-Fi")
    if (yes("wheelchair")) add("Wheelchair accessible") else if (t.optString("wheelchair") == "limited") add("Partly accessible")
    if (yes("compressed_air")) add("Air pump")
    if (yes("car_wash")) add("Car wash")
    if (yes("fuel:diesel")) add("Diesel")
    if (yes("atm")) add("ATM inside")
    if (yes("self_checkout")) add("Self checkout")
    if (yes("toilets")) add("Restrooms")
    if (t.optString("payment:cash") == "no") add("Card only")
  }
  val cuisine =
    tag("cuisine").split(';').map { it.trim().replace('_', ' ').replaceFirstChar { c -> c.uppercase() } }.filter { it.isNotBlank() }.joinToString(", ")

  // Wikidata: the place itself when it's notable, otherwise its brand
  var about = ""
  var aboutSource = ""
  var logo: String? = null
  var photo: String? = null
  for (id in listOf(tag("wikidata"), tag("brand:wikidata")).filter { Regex("Q\\d+").matches(it) }) {
    runCatching {
      val entity =
        getJson("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$id&props=descriptions%7Cclaims%7Csitelinks&languages=en&sitefilter=enwiki&format=json")
          .optJSONObject("entities")?.optJSONObject(id) ?: return@runCatching
      fun file(prop: String) =
        entity.optJSONObject("claims")?.optJSONArray(prop)?.optJSONObject(0)?.optJSONObject("mainsnak")
          ?.optJSONObject("datavalue")?.optString("value")?.takeIf { it.isNotBlank() }
      fun commons(name: String) = "https://commons.wikimedia.org/wiki/Special:FilePath/" + URLEncoder.encode(name.replace(' ', '_'), "UTF-8") + "?width=320"
      val isPlace = id == tag("wikidata")
      if (isPlace) file("P18")?.let { photo = commons(it) }
      if (logo == null) file("P154")?.let { logo = commons(it) }
      if (about.isBlank()) {
        val title = entity.optJSONObject("sitelinks")?.optJSONObject("enwiki")?.optString("title")
        val extract =
          title?.let {
            runCatching {
              getJson("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(it.replace(' ', '_'), "UTF-8")).optString("extract")
            }.getOrNull()
          }
        if (!extract.isNullOrBlank()) {
          about = extract.split(Regex("(?<=[.!?])\\s+")).take(2).joinToString(" ")
          aboutSource = "Wikipedia"
        } else {
          entity.optJSONObject("descriptions")?.optJSONObject("en")?.optString("value")?.takeIf { it.isNotBlank() }?.let {
            about = it.replaceFirstChar { c -> c.uppercase() }
            aboutSource = "Wikidata"
          }
        }
      }
    }
  }

  // a chain the map didn't tag with its brand: Wikipedia by name, if the page is about a business
  if (about.isBlank()) {
    val page = if (tag("brand").isNotBlank() && tag("brand") != place.name.trim()) runCatching { wikipediaBusiness(tag("brand"), place.businessHint()) }.getOrNull() else null
    (page ?: byName.await())?.let { (text, image) ->
      about = text
      aboutSource = "Wikipedia"
      if (logo == null) logo = image
    }
  } else byName.cancel()

  val website = tag("website", "contact:website", "brand:website").let { if (it.isNotBlank() && !it.startsWith("http")) "https://$it" else it }
  val facts =
    OpenFacts(
      about = about,
      aboutSource = aboutSource,
      logo = logo,
      photo = photo,
      cuisine = cuisine,
      tags = tags,
      hours = prettyHours(tag("opening_hours")),
      phone = tag("phone", "contact:phone"),
      website = website,
      menu = tag("website:menu", "contact:menu", "menu:url"),
    )
  if (best == null && about.isBlank()) null else facts
}

/**
 * A Wikipedia page's first sentences and picture, when the page is about a business. A name that
 * means many things ("Sonic") gets a search for it with the kind of place: "Sonic restaurant chain".
 */
private suspend fun wikipediaBusiness(name: String, hint: String = "company"): Pair<String, String?>? {
  val business = Regex("restaurant|chain|company|retail|store|coffee|supermarket|pharmac|franchise|brand|gas station|bank|bakery|cafe|grocery|fast food|fast-food|drive-in")
  suspend fun summary(title: String): Pair<String, String?>? {
    val page = getJson("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8"), 8_000)
    val what = (page.optString("description") + " " + page.optString("extract").take(200)).lowercase()
    if (page.optString("type") != "standard" || !business.containsMatchIn(what)) return null
    val text = page.optString("extract").split(Regex("(?<=[.!?])\\s+")).take(2).joinToString(" ")
    return text to page.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.isNotBlank() }
  }
  runCatching { summary(name) }.getOrNull()?.let { return it }
  val search =
    getJson(
      "https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=3&format=json&srsearch=" +
        URLEncoder.encode("$name $hint", "UTF-8"),
      8_000,
    ).optJSONObject("query")?.optJSONArray("search") ?: return null
  // only a page whose title starts with the name: "Sonic Drive-In" for Sonic, not some other chain
  val first = name.lowercase().substringBefore(' ')
  for (i in 0 until search.length()) {
    val title = search.optJSONObject(i)?.optString("title").orEmpty()
    if (!title.lowercase().startsWith(first)) continue
    runCatching { summary(title) }.getOrNull()?.let { return it }
  }
  return null
}

/** The word that tells Wikipedia's search what sort of business to look for. */
private fun Place.businessHint() =
  when (category()) {
    Category.Food -> "restaurant chain"
    Category.Coffee -> "coffee chain"
    Category.Grocery -> "supermarket chain"
    Category.Gas -> "gas station chain"
    Category.Pharmacy -> "pharmacy chain"
    Category.Atm -> "bank"
    Category.Drinks -> "liquor store chain"
    else -> "company"
  }

// looked-up details, kept for the session: reopening a card is instant, and nothing is asked twice
private val detailScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
private val openFactsCache = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<OpenFacts?>>()
private val tomtomInfoCache = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<PlaceInfo?>>()
private fun Place.cacheKey() = "$name@${(lat * 10_000).roundToInt()},${(lon * 10_000).roundToInt()}"

/** Starts the free lookups as soon as a place's card shows, so Info is ready when tapped. */
fun prefetchOpenFacts(place: Place) {
  prefetchStreetPhotos(place)
  openFactsCache.computeIfAbsent(place.cacheKey()) { detailScope.async { runCatching { openPlaceFacts(place) }.getOrNull() } }
}

suspend fun cachedOpenFacts(place: Place): OpenFacts? {
  prefetchOpenFacts(place)
  return openFactsCache.getValue(place.cacheKey()).await()
}

suspend fun cachedPlaceInfo(place: Place): PlaceInfo? =
  tomtomInfoCache.computeIfAbsent(place.cacheKey()) { detailScope.async { runCatching { tomtomPlaceInfo(place) }.getOrNull() } }.await()

/** OpenStreetMap's hours ("Mo-Fr 06:00-22:00; Sa,Su 07:00-23:00") in words people read. */
private fun prettyHours(raw: String): String {
  if (raw.isBlank() || raw == "24/7") return ""
  val days = mapOf("Mo" to "Mon", "Tu" to "Tue", "We" to "Wed", "Th" to "Thu", "Fr" to "Fri", "Sa" to "Sat", "Su" to "Sun", "PH" to "Holidays")
  var text = Regex("\\b(Mo|Tu|We|Th|Fr|Sa|Su|PH)\\b").replace(raw) { days.getValue(it.value) }
  text = Regex("(\\d{1,2}):(\\d{2})").replace(text) { m ->
    val h = m.groupValues[1].toInt() % 24
    val min = m.groupValues[2]
    val h12 = if (h % 12 == 0) 12 else h % 12
    h12.toString() + (if (min == "00") "" else ":$min") + if (h < 12) " am" else " pm"
  }
  return text.replace(";", " ·").replace(",", ", ").replace("off", "closed").replace(Regex("\\s+"), " ").trim()
}

// ---- street photos from Mapillary: pictures people took from the road, facing the place ----

private val streetCache = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<List<String>>>()

/** Up to four recent street-level photos taken near a place and looking toward it. */
suspend fun streetPhotos(place: Place): List<String> {
  val token = BuildConfig.MAPILLARY_TOKEN
  if (token.isBlank()) return emptyList()
  return streetCache.computeIfAbsent(place.cacheKey()) {
    detailScope.async {
      runCatching {
        // a box about 140 m across around the place
        val dLat = 0.00065
        val dLon = dLat / kotlin.math.cos(Math.toRadians(place.lat))
        val bbox = "${place.lon - dLon},${place.lat - dLat},${place.lon + dLon},${place.lat + dLat}"
        val json =
          getJson(
            "https://graph.mapillary.com/images?access_token=" + URLEncoder.encode(token, "UTF-8") +
              "&fields=thumb_1024_url,captured_at,compass_angle,computed_compass_angle,computed_geometry,geometry,is_pano&bbox=$bbox&limit=80",
            10_000,
          )
        val list = json.optJSONArray("data") ?: return@runCatching emptyList<String>()
        val target = doubleArrayOf(place.lon, place.lat)
        class Shot(val url: String, val facing: Double, val meters: Double, val at: Long, val pano: Boolean, val spot: DoubleArray)
        val shots = (0 until list.length()).mapNotNull { i ->
          val o = list.optJSONObject(i) ?: return@mapNotNull null
          val url = o.optString("thumb_1024_url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
          val c = (o.optJSONObject("computed_geometry") ?: o.optJSONObject("geometry"))?.optJSONArray("coordinates") ?: return@mapNotNull null
          val from = doubleArrayOf(c.optDouble(0), c.optDouble(1))
          val meters = distance(from, target)
          if (meters < 6 || meters > 90) return@mapNotNull null
          // how far off the camera pointed from the place; a 360° photo sees everything
          val angle = o.optDouble("computed_compass_angle").takeIf { !it.isNaN() } ?: o.optDouble("compass_angle")
          if (angle.isNaN()) return@mapNotNull null
          val toPlace = bearingBetween(from, target)
          val pano = o.optBoolean("is_pano")
          if (pano) {
            // a 360° photo looks every way: the app cuts out the slice facing the place.
            // The middle of the picture is where the camera pointed
            val across = ((((toPlace - angle) % 360) + 360 + 180) % 360) / 360.0
            return@mapNotNull Shot("$url#pano=$across", 0.0, meters, o.optLong("captured_at"), true, from)
          }
          val off = kotlin.math.abs(((toPlace - angle + 540) % 360) - 180)
          if (off > 30) return@mapNotNull null
          Shot(url, off, meters, o.optLong("captured_at"), false, from)
        }
        // ordinary photos aimed at it first, then the panoramas' slices, newest first
        val ranked = shots.sortedWith(compareBy<Shot>({ it.pano }, { it.facing > 15 }, { it.meters > 50 }, { -it.at }))
        // no near-twins: each photo taken at least 15 m from the ones already picked
        val picked = mutableListOf<Pair<Shot, DoubleArray>>()
        for (shot in ranked) {
          val at = shot.spot
          if (picked.none { distance(it.second, at) < 15 }) picked += shot to at
          if (picked.size == 4) break
        }
        picked.map { it.first.url }
      }.getOrDefault(emptyList())
    }
  }.await()
}

/** Starts the street-photo lookup with the other free ones. */
fun prefetchStreetPhotos(place: Place) {
  if (BuildConfig.MAPILLARY_TOKEN.isNotBlank()) detailScope.async { streetPhotos(place) }
}

private val brandCache = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Pair<String, String?>?>>()

/** Wikipedia's lines and logo for a chain, by its brand name. */
suspend fun brandFacts(brand: String): Pair<String, String?>? =
  brandCache.computeIfAbsent(brand) { detailScope.async { runCatching { wikipediaBusiness(brand) }.getOrNull() } }.await()
