package app.glowmap

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val OFF_ROUTE_METERS = 50.0

/** Within this of the route line, the car is drawn on it, like it's driving the road. */
private const val SNAP_METERS = 30.0

/**
 * The latest fix as the map should draw it. On the route it carries how far along it is, so the
 * map can keep the car rolling smoothly down the road between fixes.
 */
class CarFix(
  val lon: Double,
  val lat: Double,
  val bearing: Double,
  /** meters per second */
  val speed: Double,
  /** when it arrived, on the System.nanoTime clock that frames use */
  val time: Long,
  val track: RouteTrack?,
  val along: Double,
)
private const val ARRIVED_METERS = 25.0
private const val REROUTE_PAUSE_MS = 10_000L

/** A finished trip, for the arrival screen. */
data class Arrival(val mission: Mission, val seconds: Long, val meters: Double, val at: Long)

/** What the turn card shows while driving. */
data class Guidance(
  val step: Step,
  val toStep: Double,
  val remaining: Double,
  val remainingSeconds: Double,
)

enum class ThemeChoice { Auto, Day, Dusk, Night }

enum class Favorite(val label: String) { Home("Home"), Work("Work") }

/** One state for the phone screen and the car screen. */
object Glow {
  private var instance: AppState? = null
  private var notifying = false

  // the car screen has no Compose UI to pass state changes on, so they are sent here
  private fun watchStateChanges() {
    val handler = android.os.Handler(Looper.getMainLooper())
    Snapshot.registerGlobalWriteObserver {
      if (!notifying) {
        notifying = true
        handler.post {
          notifying = false
          Snapshot.sendApplyNotifications()
        }
      }
    }
  }

  fun state(context: Context): AppState =
    instance
      ?: AppState(context.applicationContext, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        .also {
          instance = it
          watchStateChanges()
        }
}

/** Everything the screen shows, and the work behind it: location, search, routes and turns. */
class AppState(private val context: Context, private val scope: CoroutineScope) {

  var location by mutableStateOf<Location?>(null)
    private set

  /** The direction of travel, in degrees clockwise from north. */
  var heading by mutableStateOf(0.0)

  /** Where the map draws the car; see [CarFix]. */
  var carFix by mutableStateOf<CarFix?>(null)
  private var lastPosition: RoutePosition? = null
    private set

  var themeChoice by mutableStateOf(ThemeChoice.Auto)
    private set

  var theme by mutableStateOf(themeFor(System.currentTimeMillis(), null, null))
    private set

  var query by mutableStateOf("")
    private set

  /** The kind of place the results are, when a category button found them. */
  var category by mutableStateOf<Category?>(null)
    private set

  /** The speed in miles per hour, when the phone knows it. */
  /**
   * The car's speed: from GPS when it reports one, else worked out from the last two fixes. While
   * navigating it always shows, as 0 when standing still or without a reading.
   */
  val speedMph: Int?
    get() {
      val here = location
      val mps = here?.takeIf { it.hasSpeed() }?.speed ?: derivedSpeed
      return mps?.let { (it * 2.23694F).roundToInt() } ?: if (navigating) 0 else null
    }

  // speed from the distance between fixes, for phones and fixes that don't report one
  private var derivedSpeed by mutableStateOf<Float?>(null)

  var results by mutableStateOf<List<Place>>(emptyList())
    private set

  var searching by mutableStateOf(false)
    private set

  /** The last search by text found nothing. */
  var noResults by mutableStateOf(false)
    private set

  var destination by mutableStateOf<Place?>(null)
    private set

  var route by mutableStateOf<Route?>(null)
    private set

  /** What's left of the route to draw; null draws the whole route. */
  var routeLine by mutableStateOf<List<DoubleArray>?>(null)
    private set

  var navigating by mutableStateOf(false)

  /** The trip just finished, shown until it's tapped away. */
  var arrival by mutableStateOf<Arrival?>(null)

  // the trip so far: when it started and how far the car has really gone
  private var tripStartedAt = 0L
  private var tripMeters = 0.0
  private var lastTripFix: Location? = null
    private set

  var guidance by mutableStateOf<Guidance?>(null)
    private set

  var message by mutableStateOf<String?>(null)

  /** The speed limit where the car is, in mph, when the route knows it. */
  var speedLimit by mutableStateOf<Int?>(null)
    private set

  private val prefs = context.getSharedPreferences("glow", Context.MODE_PRIVATE)

  var favorites by mutableStateOf(loadFavorites())
    private set

  /** Whether the map keeps the car in view. Moving the map by hand turns this off. */
  var following by mutableStateOf(true)

  /** How tall the cards and buttons along the bottom of the screen are, in pixels. */
  var overlayBottomPx by mutableStateOf(0)

  private var track: RouteTrack? = null
  private var lastSegment = 0
  private var offRouteCount = 0
  private var lastReroute = 0L
  private val spoken = mutableSetOf<String>()
  private var themeJob: Job? = null
  private var dispatchJob: Job? = null
  private var lastBackupPoll = 0L
  private var locationStarted = false
  private var locationWanted = false
  private val activeSurfaces = mutableSetOf<String>()
  private var searchJob: Job? = null
  private var routeJob: Job? = null
  private var fasterJob: Job? = null
  private var dropPinJob: Job? = null
  private var tts: TextToSpeech? = null
  private var ttsReady = false

  private val locationManager = context.getSystemService(LocationManager::class.java)
  private val listener = LocationListener { onLocation(it) }

  private val keepAlive: Boolean
    get() = activeSurfaces.isNotEmpty() || navigating

  /** Marks a UI surface ("phone" or "car") visible so GPS and live polling pause when backgrounded. */
  fun setSurfaceActive(surface: String, active: Boolean) {
    val changed = if (active) activeSurfaces.add(surface) else activeSurfaces.remove(surface)
    if (changed) updatePowerState(resumed = active)
  }

  private fun updatePowerState(resumed: Boolean = false) {
    if (keepAlive) {
      if (locationWanted && !locationStarted) registerLocationUpdates()
      if (themeJob?.isActive != true) {
        themeJob = scope.launch {
          while (isActive) {
            updateTheme()
            delay(60_000)
          }
        }
      } else if (resumed) {
        updateTheme()
      }
      if (dispatchKey != null && dispatchJob?.isActive != true) {
        dispatchJob = scope.launch {
          while (isActive) {
            val now = System.currentTimeMillis()
            val checkBackup = now - lastBackupPoll >= 120_000L
            if (checkBackup) lastBackupPoll = now
            pullDispatch(includeBackup = checkBackup)
            delay(20_000)
          }
        }
      } else if (resumed && dispatchKey != null) {
        checkDispatch()
      }
    } else {
      pauseLocation()
      dispatchJob?.cancel()
      dispatchJob = null
      themeJob?.cancel()
      themeJob = null
      limitJob?.cancel()
      placesJob?.cancel()
    }
  }

  // ---- side missions sent from home, see Dispatch.kt ----

  /** The private key of this phone's dispatch channel; none until the first invite. */
  var dispatchKey by mutableStateOf(prefs.getString("dispatch_key", null))
    private set
  var sideMissions by mutableStateOf(sideMissionsFromJsonText(prefs.getString("side_missions", null)))
    private set
  /** The mission being run right now, ticked off on arrival. */
  private var activeSideId: String? = null

  /** The link that lets someone send missions to this phone. */
  val dispatchLink: String
    get() {
      val key = dispatchKey ?: newDispatchKey().also {
        dispatchKey = it
        prefs.edit().putString("dispatch_key", it).commit()
        scheduleDispatchChecks(context)
        updatePowerState()
      }
      return "$DISPATCH_PAGE#k=$key"
    }

  private fun storedSideMissions() = sideMissionsFromJsonText(prefs.getString("side_missions", null))

  /** Changes the stored list; read fresh each time, since the background check may have added to it. */
  private fun editSideMissions(change: (List<SideMission>) -> List<SideMission>) {
    sideMissions = change(storedSideMissions()).take(40)
    prefs.edit().putString("side_missions", sideMissions.toJsonText()).apply()
  }

  /** Looks for new missions now, instead of waiting for the next check. */
  fun checkDispatch() {
    if (dispatchKey == null) return
    scope.launch {
      lastBackupPoll = System.currentTimeMillis()
      pullDispatch(includeBackup = true)
    }
  }

  private suspend fun pullDispatch(includeBackup: Boolean = true) {
    if (dispatchKey == null) return
    val fresh = syncDispatch(context, includeBackup = includeBackup)
    sideMissions = storedSideMissions()
    fresh.firstOrNull()?.let {
      val from = if (it.from.isBlank()) "" else " from ${it.from}"
      message = "New side mission$from: ${it.text}"
      if (navigating) speak("New side mission$from. ${it.text}")
    }
  }

  fun setSideStatus(id: String, status: SideStatus) {
    editSideMissions { list -> list.map { if (it.id == id) it.copy(status = status) else it } }
    if (status == SideStatus.On) activeSideId = id
    val key = dispatchKey ?: return
    scope.launch { runCatching { postDispatchStatus(key, id, status) } }
  }

  fun clearSideMission(id: String) {
    editSideMissions { list -> list.filterNot { it.id == id } }
  }

  /** Arriving at the right kind of store ticks off the missions it was for. */
  private fun completeSideMissionsAt(place: Place) {
    val kind = place.category()
    val done =
      sideMissions.filter {
        it.status != SideStatus.Done && ((kind != null && it.kind == kind) || (it.kind == null && it.id == activeSideId))
      }
    done.forEach { setSideStatus(it.id, SideStatus.Done) }
    activeSideId = null
    if (done.isNotEmpty()) message = "Side mission done: ${done.joinToString(", ") { it.text }}"
  }

  init {
    // new missions are looked for every 20 seconds while active, and about every 15 minutes
    // in the background via WorkManager
    if (dispatchKey != null) scheduleDispatchChecks(context)
    loadGlowColors()
    startVoice()
  }

  fun startLocation() {
    locationWanted = true
    if (keepAlive) registerLocationUpdates()
  }

  @SuppressLint("MissingPermission")
  private fun registerLocationUpdates() {
    val manager = locationManager ?: return
    if (locationStarted) return
    // the phone's fused location blends GPS with its motion sensors: steadier than raw GPS, and
    // it never hands over a rough cell-tower guess while GPS is working
    val fused =
      android.os.Build.VERSION.SDK_INT >= 31 &&
        runCatching { manager.hasProvider(LocationManager.FUSED_PROVIDER) && manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }
          .getOrDefault(false)
    val providers =
      if (fused) listOf(LocationManager.FUSED_PROVIDER)
      else
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
          runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
        }
    if (providers.isEmpty()) message = "Location is off. Turn it on in your phone's settings."
    else locationStarted = true
    providers.forEach { provider ->
      runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let {
        if (location == null) onLocation(it)
      }
      if (android.os.Build.VERSION.SDK_INT >= 31) {
        val request =
          android.location.LocationRequest.Builder(1000L)
            .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(500L)
            .build()
        manager.requestLocationUpdates(provider, request, context.mainExecutor, listener)
      } else {
        manager.requestLocationUpdates(provider, 1000L, 0F, listener, Looper.getMainLooper())
      }
    }
  }

  private fun pauseLocation() {
    if (!locationStarted) return
    runCatching { locationManager?.removeUpdates(listener) }
    locationStarted = false
  }

  fun chooseTheme(choice: ThemeChoice) {
    themeChoice = choice
    updateTheme()
  }

  private fun updateTheme() {
    theme =
      when (themeChoice) {
        ThemeChoice.Day -> MapTheme.Day
        ThemeChoice.Dusk -> MapTheme.Dusk
        ThemeChoice.Night -> MapTheme.Night
        ThemeChoice.Auto ->
          themeFor(System.currentTimeMillis(), location?.latitude, location?.longitude)
      }
  }

  private fun onLocation(new: Location) {
    // the network fix is rough, a recent GPS fix wins over it
    val old = location
    if (
      old != null &&
        new.provider == LocationManager.NETWORK_PROVIDER &&
        old.provider == LocationManager.GPS_PROVIDER &&
        new.time - old.time < 30_000
    )
      return
    if (old != null) {
      val seconds = (new.elapsedRealtimeNanos - old.elapsedRealtimeNanos) / 1e9
      // a rough fix right after a sharp one is noise, not a move
      if (seconds in 0.0..20.0 && new.accuracy > 3 * maxOf(old.accuracy, 8F)) return
      // and a jump faster than any car is a glitch
      if (seconds > 0 && new.accuracy > 15F && old.distanceTo(new) / seconds > 70) return
    }
    val firstFix = old == null
    derivedSpeed =
      if (new.hasSpeed() || old == null) null
      else {
        val seconds = (new.time - old.time) / 1000F
        if (seconds in 0.5F..15F) old.distanceTo(new) / seconds else null
      }
    location = new
    if (new.hasBearing() && new.hasSpeed() && new.speed > 2F) heading = new.bearing.toDouble()
    if (firstFix) updateTheme()
    lastPosition = null
    if (navigating) {
      lastTripFix?.let { if (new.accuracy < 50F) tripMeters += it.distanceTo(new) }
      lastTripFix = new
      guide(new)
    }
    publishFix(new)
    refreshIncidents(new)
    checkSpeedLimit(new)
  }

  /** Searches as the text changes, once typing pauses. */
  /** Whether the search results list is open; a tap on the map or Back puts it away. */
  var resultsOpen by mutableStateOf(true)

  fun closeResults() {
    resultsOpen = false
    noResults = false
  }

  fun onQueryChange(text: String) {
    query = text
    resultsOpen = true
    category = null
    noResults = false
    searchJob?.cancel()
    if (text.trim().length < 3) {
      results = emptyList()
      searching = false
      return
    }
    searchJob = scope.launch {
      delay(350)
      runSearch(text.trim(), quiet = true)
    }
  }

  private var limitCheckedAt: Location? = null
  private var limitCheckedTime = 0L
  private var limitJob: Job? = null
  private var limitFromRoute = false

  // asks again after 150 m or 20 seconds of driving, one question at a time
  private fun checkSpeedLimit(here: Location) {
    if (navigating && limitFromRoute) return
    val moving = if (here.hasSpeed()) here.speed else derivedSpeed ?: 0F
    if (moving < 2F) return
    if (limitJob?.isActive == true) return
    val last = limitCheckedAt
    val now = System.currentTimeMillis()
    if (last != null && here.distanceTo(last) < 150F && now - limitCheckedTime < 20_000) return
    limitCheckedAt = here
    limitCheckedTime = now
    limitJob = scope.launch {
      speedLimit = runCatching { fetchSpeedLimit(here.latitude, here.longitude) }.getOrNull()
    }
  }

  fun search() {
    resultsOpen = true
    val text = query.trim()
    if (text.isEmpty()) return
    searchJob?.cancel()
    searchJob = scope.launch { runSearch(text, quiet = false) }
  }

  private class SearchOutcome(
    val places: List<Place>,
    val addressNote: String? = null,
    val searchProblem: String? = null,
  )

  /** Runs address, business-directory, and open-map search concurrently and merges the results. */
  private suspend fun executeSearch(text: String): SearchOutcome = coroutineScope {
    val lat = location?.latitude
    val lon = location?.longitude
    val isAddr = looksLikeAddress(text)

    val addressDeferred = async {
      val problems = mutableListOf<String>()
      var addresses =
        if (hasTraffic && isAddr) {
          try {
            tomtomGeocode(text, lat, lon).filter { it.name.firstOrNull()?.isDigit() == true }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            problems += "TomTom: ${e.message ?: e.javaClass.simpleName}"
            emptyList()
          }
        } else {
          emptyList()
        }
      if (addresses.isEmpty() && isAddr) {
        addresses =
          try {
            searchAddress(text, town())
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            problems += "Census: ${e.message ?: e.javaClass.simpleName}"
            emptyList()
          }
      }
      addresses to problems
    }

    val directoryDeferred = async {
      if (hasTraffic) {
        try {
          tomtomSearch(text, lat, lon) to null
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          emptyList<Place>() to "Business search didn't answer (${e.message ?: e.javaClass.simpleName})."
        }
      } else {
        emptyList<Place>() to null
      }
    }

    val openDeferred = async {
      try {
        searchPlaces(text, lat, lon)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        emptyList()
      }
    }

    val (addresses, problems) = addressDeferred.await()
    val (directory, dirProblem) = directoryDeferred.await()
    val open = openDeferred.await()

    var note: String? = null
    if (problems.isNotEmpty() && addresses.isEmpty()) {
      note = "The address lookup didn't answer (${problems.joinToString("; ")})."
    }
    if (isAddr && addresses.isEmpty() && note == null) {
      note =
        "No exact match for that house number" + (townCache?.let { " around ${it.city}, ${it.state} ${it.zip}" } ?: "") +
          ". Try adding the city and ZIP, like \"$text, ${townCache?.city?.ifBlank { null } ?: "City"} ${townCache?.zip?.ifBlank { null } ?: "75000"}\"."
    }

    // the business directory first; the open map fills in, without repeats
    val places =
      (directory + open).fold(mutableListOf<Place>()) { kept, place ->
        if (kept.none { it.name.equals(place.name, true) && distance(doubleArrayOf(it.lon, it.lat), doubleArrayOf(place.lon, place.lat)) < 150 }) kept += place
        kept
      }
    var found =
      if (addresses.isEmpty()) {
        places
      } else {
        // with the exact house found, the bare street and other houses with that number are noise
        val streets = addresses.map { streetKey(it.name) }.toSet()
        val number = text.trim().takeWhile { it.isDigit() }
        addresses +
          places.filterNot { place ->
            streetKey(place.name) in streets || place.name.trim().startsWith("$number ")
          }
      }
    // extra words like "downtown" can hide a match, so fewer words get a try
    var words = text.split(Regex("\\s+"))
    while (found.isEmpty() && words.size > 1) {
      words = words.dropLast(1)
      found = searchPlaces(words.joinToString(" "), lat, lon)
    }
    SearchOutcome(found, note, dirProblem)
  }

  /** Fast parallel place search without mutating the phone search bar state (used by Android Auto). */
  suspend fun findPlaces(text: String): List<Place> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    return executeSearch(trimmed).places
  }

  private suspend fun runSearch(text: String, quiet: Boolean) {
    searching = true
    try {
      addressNote = null
      searchProblem = null
      val outcome = executeSearch(text)
      addressNote = outcome.addressNote
      searchProblem = outcome.searchProblem
      results = outcome.places
      noResults = outcome.places.isEmpty()
      if (outcome.places.isEmpty() && addressNote == null) addressNote = searchProblem
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (!quiet) message = "Search didn't work: ${e.message}"
    } finally {
      searching = false
    }
  }

  private val streetWords =
    mapOf(
      "drive" to "dr", "street" to "st", "road" to "rd", "lane" to "ln", "avenue" to "ave",
      "court" to "ct", "boulevard" to "blvd", "circle" to "cir", "parkway" to "pkwy",
      "place" to "pl", "trail" to "trl", "highway" to "hwy", "terrace" to "ter",
    )

  /** A street name without its house number, in short form: "9014 Millwood Dr" → "millwood dr". */
  private fun streetKey(name: String): String =
    name.lowercase().trim().replace(Regex("^\\d+\\s+"), "").split(Regex("\\s+"))
      .joinToString(" ") { streetWords[it.trimEnd('.')] ?: it.trimEnd('.') }

  /** Why a typed street address wasn't found exactly, shown under the search bar. */
  var addressNote by mutableStateOf<String?>(null)
    private set

  private var townCache: Town? = null

  /** Why the business search came back empty, if it failed. */
  private var searchProblem: String? = null

  // looked up once, the car rarely leaves its town between searches
  private suspend fun town(): Town? {
    townCache?.let { return it }
    val here = location ?: return null
    // TomTom knows the town reliably; the free lookup is the fallback. A miss isn't kept, so the
    // next search tries again.
    townCache =
      (if (hasTraffic) runCatching { tomtomReverse(here.latitude, here.longitude)?.second }.getOrNull() else null)
        ?: runCatching { townAround(here.latitude, here.longitude) }.getOrNull()
    return townCache
  }

  /** Where the car went lately, newest first. */
  var recents by mutableStateOf(loadRecents())
    private set

  private fun loadRecents(): List<Place> {
    val raw = prefs.getString("recents", null) ?: return emptyList()
    return runCatching {
        val array = org.json.JSONArray(raw)
        (0 until array.length()).map { i ->
          val o = array.getJSONObject(i)
          Place(o.getString("name"), o.optString("detail"), o.getDouble("lat"), o.getDouble("lon"), o.optString("kind"))
        }
      }
      .getOrDefault(emptyList())
  }

  private fun addRecent(place: Place) {
    val list =
      (listOf(place) +
          recents.filter {
            distance(doubleArrayOf(it.lon, it.lat), doubleArrayOf(place.lon, place.lat)) > 30
          })
        .take(8)
    val array = org.json.JSONArray()
    list.forEach {
      array.put(
        org.json.JSONObject()
          .put("name", it.name)
          .put("detail", it.detail)
          .put("lat", it.lat)
          .put("lon", it.lon)
          .put("kind", it.kind)
      )
    }
    prefs.edit().putString("recents", array.toString()).apply()
    recents = list
  }

  /** Businesses around where the map is looking, from TomTom, drawn as pins. */
  var mapPlaces by mutableStateOf<List<Place>>(emptyList())
    private set

  private var placesCenter: DoubleArray? = null
  private var placesTime = 0L
  private var placesJob: Job? = null

  /** The map came to rest; fetches its businesses when it's zoomed in somewhere new. */
  fun onMapIdle(lat: Double, lon: Double, zoom: Double) {
    if (!hasTraffic || zoom < 13.5) return
    val here = doubleArrayOf(lon, lat)
    val now = System.currentTimeMillis()
    val near = placesCenter?.let { distance(it, here) < 700 } == true
    // a few requests a minute at most, to stay well inside the free allowance
    if ((near && now - placesTime < 15 * 60_000) || now - placesTime < 20_000) return
    placesCenter = here
    placesTime = now
    val radius = if (zoom >= 15) 1_500 else 3_000
    placesJob?.cancel()
    placesJob = scope.launch {
      val found = runCatching { tomtomNearby(lat, lon, radius) }.getOrNull() ?: return@launch
      // keep what's near; drop the far-off ones so the map stays light
      mapPlaces =
        (found + mapPlaces)
          .distinctBy { "${it.name}|${"%.4f".format(it.lat)}|${"%.4f".format(it.lon)}" }
          .filter { distance(here, doubleArrayOf(it.lon, it.lat)) < 15_000 }
          .take(400)
    }
  }

  /** Places of a kind in the map tiles already on the phone; set by the map. */
  var placesOnMap: ((Category) -> List<Place>)? = null

  /** Why the last nearby search came back empty-handed, if a server let it down. */
  var nearbyError by mutableStateOf<String?>(null)
    private set

  fun searchNearby(kind: Category) {
    val here = location
    if (here == null) {
      message = "Waiting for your location"
      return
    }
    query = ""
    category = kind
    nearbyError = null
    val spot = doubleArrayOf(here.longitude, here.latitude)
    fun List<Place>.nearestFirst() =
      sortedBy { distance(spot, doubleArrayOf(it.lon, it.lat)) }
        // the same place can sit in two map tiles, or come from both sources
        .fold(mutableListOf<Place>()) { kept, place ->
          if (kept.none { it.name == place.name && distance(doubleArrayOf(it.lon, it.lat), doubleArrayOf(place.lon, place.lat)) < 80 }) {
            kept += place
          }
          kept
        }
        .take(20)
    // what the map already knows shows at once, no server needed
    val local =
      runCatching { placesOnMap?.invoke(kind).orEmpty() }.getOrDefault(emptyList()) +
        mapPlaces.filter { it.category() == kind }
    results = local.nearestFirst()
    searchJob?.cancel()
    searchJob = scope.launch {
      searching = true
      try {
        // TomTom's directory first, OpenStreetMap when there's no key or TomTom fails
        val remote =
          if (hasTraffic) {
            try {
              tomtomCategory(kind, here.latitude, here.longitude)
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              searchCategory(kind, here.latitude, here.longitude)
            }
          } else {
            searchCategory(kind, here.latitude, here.longitude)
          }
        results = (local + remote).nearestFirst()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (results.isEmpty()) nearbyError = "The places server is busy right now."
      } finally {
        searching = false
      }
    }
  }

  fun clearSearch() {
    searchJob?.cancel()
    query = ""
    category = null
    nearbyError = null
    addressNote = null
    results = emptyList()
    noResults = false
    searching = false
  }

  /** A place tapped on the map, shown in a little card before any route. */
  var selected by mutableStateOf<Place?>(null)
    private set

  /** The drive to the tapped place, once found, for its card. */
  var selectedRoute by mutableStateOf<Route?>(null)
    private set

  private var selectJob: Job? = null

  fun select(place: Place) {
    selected = place
    selectedRoute = null
    selectJob?.cancel()
    dropPinJob?.cancel()
    val here = location ?: return
    selectJob = scope.launch {
      val found =
        try {
          routeTo(here, place)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      if (selected?.lat == place.lat && selected?.lon == place.lon) selectedRoute = found
    }
  }

  /** A pin dropped by holding on the map: its card shows the street address there. */
  fun dropPin(lat: Double, lon: Double) {
    select(Place("Dropped pin", "Finding the address…", lat, lon, "address"))
    if (!hasTraffic) return
    dropPinJob = scope.launch {
      val found =
        try {
          tomtomReverse(lat, lon)?.first
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          null
        }
      if (selected?.lat == lat && selected?.lon == lon) {
        selected = found ?: Place("Dropped pin", "", lat, lon, "address")
      }
    }
  }

  fun clearSelection() {
    selectJob?.cancel()
    dropPinJob?.cancel()
    selected = null
    selectedRoute = null
  }

  /** Which part of the map a picked glow color is for. */
  enum class GlowPart { Route, Border, Lights }

  fun setGlowColor(part: GlowPart, hex: String?) {
    when (part) {
      GlowPart.Route -> GlowColors.route = hex
      GlowPart.Border -> GlowColors.border = hex
      GlowPart.Lights -> GlowColors.lights = hex
    }
    prefs.edit().putString("glow_${part.name.lowercase()}", hex).apply()
  }

  private fun loadGlowColors() {
    GlowColors.route = prefs.getString("glow_route", null)
    GlowColors.border = prefs.getString("glow_border", null)
    GlowColors.lights = prefs.getString("glow_lights", null)
  }

  private var followBeforePreview = true

  /** Drops a previewed route, leaving the map where it was looking. */
  fun cancelPreview() {
    val back = followBeforePreview
    stop()
    following = back
  }

  /** Shows the route to [place] without starting it. */
  fun preview(place: Place) {
    val here = location
    if (here == null) {
      message = "Waiting for your location"
      return
    }
    if (picking != null) {
      // choosing Home or Work: this place asks to be saved, nothing is routed
      pickCandidate = place
      results = emptyList()
      clearSelection()
      return
    }
    if (navigating) stop()
    if (destination == null) followBeforePreview = following
    val ready = selectedRoute.takeIf { selected == place }
    clearSelection()
    routeJob?.cancel()
    fasterJob?.cancel()
    route = null
    routeLine = null
    track = null
    results = emptyList()
    destination = place
    if (ready != null) {
      useRoute(ready)
      return
    }
    routeJob = scope.launch {
      try {
        val found = routeTo(here, place)
        if (destination == place && !navigating) useRoute(found)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (destination == place) {
          message = "No route found: ${e.message}"
          destination = null
        }
      }
    }
  }

  /** Shows a short note over the map. */
  fun say(text: String) {
    message = text
  }

  /** Live traffic and incidents around the car, when the app has a TomTom key. */
  var incidents by mutableStateOf<List<Incident>>(emptyList())
    private set

  /** Why the last live-traffic route didn't come through, shown on the card. */
  var trafficError by mutableStateOf<String?>(null)
    private set

  private var incidentsAt: Location? = null
  private var incidentsTime = 0L
  private var trafficCheck = 0L

  /** The best route: TomTom's, timed with traffic, when there's a key; the free one otherwise. */
  private suspend fun routeTo(here: Location, place: Place): Route {
    if (hasTraffic) {
      try {
        val facing = if (here.hasBearing() && here.hasSpeed() && here.speed > 3F) here.bearing.toDouble() else null
        return fetchTrafficRoute(here.latitude, here.longitude, place.lat, place.lon, facing).also { trafficError = null }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // the free router still gets there, just without traffic
        trafficError = e.message ?: e.javaClass.simpleName
      }
    }
    return fetchRoute(here.latitude, here.longitude, place.lat, place.lon)
  }

  // incidents refresh every five minutes, or after a few miles of driving
  private fun refreshIncidents(here: Location) {
    if (!hasTraffic) return
    val now = System.currentTimeMillis()
    val moved = incidentsAt?.distanceTo(here)?.let { it > 8_000 } ?: true
    if (!moved && now - incidentsTime < 5 * 60_000) return
    incidentsTime = now
    incidentsAt = here
    scope.launch {
      runCatching { fetchIncidents(here.latitude, here.longitude) }.onSuccess { incidents = it }
    }
  }

  // while driving, a fresh look at traffic every few minutes; a clearly faster way takes over
  private fun checkFaster(here: Location) {
    if (!hasTraffic) return
    if (fasterJob?.isActive == true || routeJob?.isActive == true) return
    val now = System.currentTimeMillis()
    if (now - trafficCheck < 3 * 60_000) return
    val place = destination ?: return
    val activeRoute = route ?: return
    val current = guidance?.remainingSeconds ?: return
    val model = lastModelSeconds
    trafficCheck = now
    fasterJob = scope.launch {
      val fresh =
        try {
          routeTo(here, place)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          return@launch
        }
      if (!navigating || destination != place || route !== activeRoute) return@launch
      val saves = current - fresh.duration
      // the same way still: its fresh time keeps the arrival honest as traffic changes
      if (model > 30) etaScale = (fresh.duration / model).coerceIn(0.6, 2.5)
      if (saves > 120) {
        useRoute(fresh)
        spoken.clear()
        val minutes = (saves / 60).roundToInt()
        message = "Faster route found. Saves $minutes min."
        speak("Found a faster route. It saves $minutes minutes.")
        location?.let { guide(it) }
      }
    }
  }

  /**
   * Seconds left: the steps still ahead at their own expected times, plus the part of the
   * current one not yet driven. Falls back to the route's average speed without step times.
   */
  private fun remainingTime(route: Route, track: RouteTrack, next: Int, toStep: Double, remaining: Double): Double {
    val steps = route.steps
    if (track.length <= 0) return 0.0
    if (steps.none { it.duration > 0 }) return route.duration * remaining / track.length
    var seconds = 0.0
    for (i in next until steps.size) seconds += steps[i].duration
    val current = next - 1
    if (current >= 0) {
      val start = track.stepStarts[current]
      val end = track.stepStarts.getOrNull(next) ?: track.length
      val span = end - start
      if (span > 1) seconds += steps[current].duration * (toStep / span).coerceIn(0.0, 1.0)
    } else {
      seconds += route.duration * toStep / track.length
    }
    return seconds
  }

  // live traffic's latest view of the trip, as a factor on the step times
  private var etaScale = 1.0
  private var lastModelSeconds = 0.0

  private fun useRoute(new: Route) {
    etaScale = 1.0
    route = new
    track = RouteTrack(new)
    routeLine = null
    lastSegment = 0
    offRouteCount = 0
  }

  /** Finds the route to [place] and starts guiding right away, as the car's buttons do. */
  fun navigateTo(place: Place) {
    val here = location
    if (here == null) {
      message = "Waiting for your location"
      return
    }
    routeJob?.cancel()
    fasterJob?.cancel()
    navigating = false
    guidance = null
    route = null
    routeLine = null
    track = null
    results = emptyList()
    destination = place
    routeJob = scope.launch {
      try {
        val found = routeTo(here, place)
        if (destination != place) return@launch
        useRoute(found)
        start()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (destination == place) {
          message = "No route found: ${e.message}"
          destination = null
        }
      }
    }
  }

  private fun loadFavorites(): Map<Favorite, Place> =
    Favorite.entries
      .mapNotNull { kind ->
        val key = kind.name.lowercase()
        val name = prefs.getString("${key}_name", null) ?: return@mapNotNull null
        kind to
          Place(
            name,
            prefs.getString("${key}_detail", "").orEmpty(),
            prefs.getFloat("${key}_lat", 0F).toDouble(),
            prefs.getFloat("${key}_lon", 0F).toDouble(),
          )
      }
      .toMap()

  fun saveFavorite(kind: Favorite, place: Place) {
    val key = kind.name.lowercase()
    prefs
      .edit()
      .putString("${key}_name", place.name)
      .putString("${key}_detail", place.detail)
      .putFloat("${key}_lat", place.lat.toFloat())
      .putFloat("${key}_lon", place.lon.toFloat())
      .apply()
    favorites = loadFavorites()
    message = "Saved as ${kind.label}"
  }

  fun goFavorite(kind: Favorite) {
    val place = favorites[kind]
    if (place == null) {
      startPicking(kind)
      return
    }
    preview(place)
  }

  /** Home or Work being chosen; places picked meanwhile ask to be saved instead of routed to. */
  var picking by mutableStateOf<Favorite?>(null)
    private set

  /** The place waiting for a yes before it becomes Home or Work. */
  var pickCandidate by mutableStateOf<Place?>(null)
    private set

  fun startPicking(kind: Favorite) {
    if (destination != null && !navigating) cancelPreview()
    clearSearch()
    clearSelection()
    pickCandidate = null
    picking = kind
  }

  fun cancelPicking() {
    picking = null
    pickCandidate = null
  }

  fun dropCandidate() {
    pickCandidate = null
  }

  fun confirmPick() {
    val kind = picking ?: return
    val place = pickCandidate ?: return
    saveFavorite(kind, place)
    cancelPicking()
  }

  fun start() {
    val here = location ?: return
    destination?.let { addRecent(it) }
    navigating = true
    trafficCheck = System.currentTimeMillis()
    updatePowerState()
    // keeps location and spoken turns coming while another app is open or the screen is off
    NavService.start(context)
    following = true
    arrival = null
    tripStartedAt = System.currentTimeMillis()
    tripMeters = 0.0
    lastTripFix = here
    spoken.clear()
    guide(here)
    guidance?.let { speak(instruction(it.step).let { text -> "Starting route. $text" }) }
  }

  fun stop() {
    routeJob?.cancel()
    routeJob = null
    fasterJob?.cancel()
    fasterJob = null
    navigating = false
    guidance = null
    speedLimit = null
    limitFromRoute = false
    route = null
    routeLine = null
    track = null
    destination = null
    following = true
    updatePowerState()
  }

  private fun publishFix(here: Location) {
    val moving = (if (here.hasSpeed()) here.speed else derivedSpeed ?: 0F).toDouble()
    val speed = if (moving < 0.7) 0.0 else moving
    val position = lastPosition
    val line = track
    carFix =
      if (navigating && position != null && line != null && position.offRoute <= SNAP_METERS) {
        val spot = line.pointAt(position.along)
        CarFix(spot[0], spot[1], heading, speed, System.nanoTime(), line, position.along)
      } else {
        CarFix(here.longitude, here.latitude, heading, speed, System.nanoTime(), null, 0.0)
      }
  }

  private fun guide(here: Location) {
    if (navigating) checkFaster(here)
    val track = track ?: return
    val route = route ?: return
    val position = track.locate(here.longitude, here.latitude, lastSegment)
    lastSegment = position.segment
    lastPosition = position
    // on the route, the posted limit comes with it; elsewhere the map's own data is asked
    val posted = route.limits.firstOrNull { position.segment >= it.from && position.segment < it.to }?.mph
    val fromRoute = posted != null && position.offRoute <= OFF_ROUTE_METERS
    // never leave an old limit up when the route stops knowing it
    if (fromRoute) speedLimit = posted else if (limitFromRoute) speedLimit = null
    limitFromRoute = fromRoute
    if (!here.hasSpeed() || here.speed < 2F) heading = track.bearingAt(position.segment)
    // the line starts on the road under the car, not at the fix beside it
    val start = if (position.offRoute <= SNAP_METERS) track.pointAt(position.along) else doubleArrayOf(here.longitude, here.latitude)
    routeLine = track.remainingPoints(position, start[0], start[1])

    val remaining = (track.length - position.along).coerceAtLeast(0.0)
    if (remaining < ARRIVED_METERS) {
      destination?.let { place ->
        val now = System.currentTimeMillis()
        // a trip measured by the car's own fixes, or by the route if the fixes were patchy
        val driven = if (tripMeters > track.length * 0.5) tripMeters else track.length
        arrival = Arrival(missionFor(place, favorites), (now - tripStartedAt) / 1000, driven, now)
        completeSideMissionsAt(place)
      }
      speak("Mission complete. You have arrived")
      stop()
      return
    }

    if (position.offRoute > OFF_ROUTE_METERS) offRouteCount++ else offRouteCount = 0
    val now = System.currentTimeMillis()
    if (offRouteCount >= 3 && now - lastReroute > REROUTE_PAUSE_MS) {
      lastReroute = now
      reroute(here)
    }

    val next =
      track.stepStarts.indices.firstOrNull { it > 0 && track.stepStarts[it] > position.along + 3 }
        ?: route.steps.lastIndex
    val step = route.steps[next]
    val toStep = (track.stepStarts[next] - position.along).coerceAtLeast(0.0)
    val model = remainingTime(route, track, next, toStep, remaining)
    lastModelSeconds = model
    guidance = Guidance(step, toStep, remaining, model * etaScale)
    announce(next, step, toStep)
  }

  // one early heads-up and one at the turn
  private fun announce(index: Int, step: Step, toStep: Double) {
    val text = instruction(step)
    when {
      toStep <= 60 && spoken.add("$index-now") -> speak(text)
      toStep in 60.0..450.0 && spoken.add("$index-soon") -> speak("In ${spokenDistance(toStep)}, $text")
    }
  }

  private fun reroute(here: Location) {
    val place = destination ?: return
    if (routeJob?.isActive == true) return
    fasterJob?.cancel()
    routeJob = scope.launch {
      try {
        val fresh = routeTo(here, place)
        if (!navigating || destination != place) return@launch
        useRoute(fresh)
        spoken.clear()
        speak("Rerouting")
        guide(location ?: here)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // the next fixes try again
      }
    }
  }

  /** Whether spoken directions are off; remembered between trips. */
  var muted by mutableStateOf(prefs.getBoolean("muted", false))
    private set

  fun toggleMute() {
    muted = !muted
    prefs.edit().putBoolean("muted", muted).apply()
    if (muted) tts?.stop()
  }

  private val voiceAttributes =
    android.media.AudioAttributes.Builder()
      .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
      .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
      .build()

  private val voiceFocus =
    android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
      .setAudioAttributes(voiceAttributes)
      .build()

  private fun releaseVoiceFocus() {
    runCatching { context.getSystemService(android.media.AudioManager::class.java)?.abandonAudioFocusRequest(voiceFocus) }
  }

  /** One of the phone's English voices, with a plain name for the menu. */
  data class VoiceOption(val id: String, val label: String, val detail: String)

  /** The voices to choose from; filled once the speech engine is up. */
  var voices by mutableStateOf<List<VoiceOption>>(emptyList())
    private set

  /** The chosen voice, or blank for the best one automatically. */
  var voiceChoice by mutableStateOf(prefs.getString("voice", "").orEmpty())
    private set

  /** Whether Google's speech engine is in use; others tend to sound robotic. */
  var googleVoice by mutableStateOf(false)
    private set

  // Google's engine has the natural voices; many phones default to their maker's own engine
  private fun startVoice() {
    val google = "com.google.android.tts"
    val hasGoogle = runCatching { context.packageManager.getPackageInfo(google, 0) }.isSuccess
    var engine: TextToSpeech? = null
    engine =
      TextToSpeech(
        context,
        { status ->
          val e = engine
          if (status == TextToSpeech.SUCCESS && e != null) {
            tts = e
            googleVoice = hasGoogle
            e.language = Locale.US
            // spoken as directions, so music dips under them instead of stopping
            e.setAudioAttributes(voiceAttributes)
            e.setOnUtteranceProgressListener(
              object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) = releaseVoiceFocus()

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = releaseVoiceFocus()
              }
            )
            loadVoices()
            ttsReady = true
          }
        },
        if (hasGoogle) google else null,
      )
    tts = engine
  }

  private val accents = listOf("US" to "American", "GB" to "British", "AU" to "Australian", "IN" to "Indian", "NG" to "Nigerian")

  // English voices on the phone itself (they work without signal), best first
  private fun usableVoices(): List<android.speech.tts.Voice> =
    runCatching { tts?.voices.orEmpty() }
      .getOrDefault(emptySet())
      .filter {
        it.locale.language == "en" &&
          !it.isNetworkConnectionRequired &&
          !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) &&
          it.quality >= android.speech.tts.Voice.QUALITY_NORMAL
      }
      .sortedWith(
        compareBy<android.speech.tts.Voice>(
          { v -> accents.indexOfFirst { it.first == v.locale.country }.let { if (it < 0) 99 else it } },
          { -it.quality },
          { it.name },
        )
      )

  private fun loadVoices() {
    val found = usableVoices()
    val counts = mutableMapOf<String, Int>()
    voices =
      found.mapNotNull { v ->
        val accent = accents.firstOrNull { it.first == v.locale.country }?.second ?: v.locale.displayCountry.ifBlank { "English" }
        val n = (counts[accent] ?: 0) + 1
        counts[accent] = n
        // a short list: every American voice, a few of each other accent
        if (accent != "American" && n > 3) return@mapNotNull null
        val quality = if (v.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH) "Very natural" else if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) "Natural" else "Standard"
        VoiceOption(v.name, "$accent voice $n", quality)
      }
    applyVoice()
  }

  private fun applyVoice() {
    val engine = tts ?: return
    val all = usableVoices()
    val pick = all.firstOrNull { it.name == voiceChoice } ?: all.firstOrNull { it.locale.country == "US" } ?: all.firstOrNull()
    if (pick != null) runCatching { engine.voice = pick }
  }

  /** Uses a voice (blank for automatic) and says a sample line with it. */
  fun chooseVoice(id: String) {
    voiceChoice = id
    prefs.edit().putString("voice", id).apply()
    applyVoice()
    if (!muted && ttsReady) {
      runCatching { context.getSystemService(android.media.AudioManager::class.java)?.requestAudioFocus(voiceFocus) }
      tts?.speak("In half a mile, turn left onto Main Street.", TextToSpeech.QUEUE_FLUSH, null, "sample")
    }
  }

  /** Voices may have been downloaded in the phone's settings since. */
  fun refreshVoices() {
    if (ttsReady) loadVoices()
  }

  private fun speak(text: String) {
    if (muted || !ttsReady) return
    runCatching { context.getSystemService(android.media.AudioManager::class.java)?.requestAudioFocus(voiceFocus) }
    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, text.hashCode().toString())
  }

  fun close() {
    themeJob?.cancel()
    dispatchJob?.cancel()
    routeJob?.cancel()
    fasterJob?.cancel()
    selectJob?.cancel()
    dropPinJob?.cancel()
    searchJob?.cancel()
    limitJob?.cancel()
    placesJob?.cancel()
    pauseLocation()
    tts?.shutdown()
  }
}
