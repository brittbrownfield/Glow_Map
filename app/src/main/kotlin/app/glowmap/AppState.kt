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
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val OFF_ROUTE_METERS = 50.0
private const val ARRIVED_METERS = 25.0
private const val REROUTE_PAUSE_MS = 10_000L

/** What the turn card shows while driving. */
data class Guidance(
  val step: Step,
  val toStep: Double,
  val remaining: Double,
  val remainingSeconds: Double,
)

enum class ThemeChoice { Auto, Day, Dusk, Night }

/** Everything the screen shows, and the work behind it: location, search, routes and turns. */
class AppState(private val context: Context, private val scope: CoroutineScope) {

  var location by mutableStateOf<Location?>(null)
    private set

  /** The direction of travel, in degrees clockwise from north. */
  var heading by mutableStateOf(0.0)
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
  val speedMph: Int?
    get() = location?.takeIf { it.hasSpeed() }?.let { (it.speed * 2.23694F).roundToInt() }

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
    private set

  var guidance by mutableStateOf<Guidance?>(null)
    private set

  var message by mutableStateOf<String?>(null)

  /** Whether the map keeps the car in view. Moving the map by hand turns this off. */
  var following by mutableStateOf(true)

  private var track: RouteTrack? = null
  private var lastSegment = 0
  private var offRouteCount = 0
  private var lastReroute = 0L
  private val spoken = mutableSetOf<String>()
  private var themeJob: Job? = null
  private var searchJob: Job? = null
  private var tts: TextToSpeech? = null
  private var ttsReady = false

  private val locationManager = context.getSystemService(LocationManager::class.java)
  private val listener = LocationListener { onLocation(it) }

  init {
    tts =
      TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) {
          tts?.language = Locale.US
          ttsReady = true
        }
      }
    themeJob = scope.launch {
      while (isActive) {
        updateTheme()
        delay(60_000)
      }
    }
  }

  @SuppressLint("MissingPermission")
  fun startLocation() {
    val manager = locationManager ?: return
    val providers =
      listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter {
        runCatching { manager.isProviderEnabled(it) }.getOrDefault(false)
      }
    if (providers.isEmpty()) message = "Location is off. Turn it on in your phone's settings."
    providers.forEach { provider ->
        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let {
          if (location == null) onLocation(it)
        }
        manager.requestLocationUpdates(provider, 1000L, 0F, listener, Looper.getMainLooper())
      }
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
        new.time - old.time < 10_000
    )
      return
    val firstFix = old == null
    location = new
    if (new.hasBearing() && new.hasSpeed() && new.speed > 2F) heading = new.bearing.toDouble()
    if (firstFix) updateTheme()
    if (navigating) guide(new)
  }

  /** Searches as the text changes, once typing pauses. */
  fun onQueryChange(text: String) {
    query = text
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

  fun search() {
    val text = query.trim()
    if (text.isEmpty()) return
    searchJob?.cancel()
    searchJob = scope.launch { runSearch(text, quiet = false) }
  }

  private suspend fun runSearch(text: String, quiet: Boolean) {
    searching = true
    try {
      // extra words like "downtown" can hide a match, so fewer words get a try
      var words = text.split(Regex("\\s+"))
      var found = searchPlaces(text, location?.latitude, location?.longitude)
      while (found.isEmpty() && words.size > 1) {
        words = words.dropLast(1)
        found = searchPlaces(words.joinToString(" "), location?.latitude, location?.longitude)
      }
      results = found
      noResults = found.isEmpty()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (!quiet) message = "Search didn't work: ${e.message}"
    } finally {
      searching = false
    }
  }

  fun searchNearby(kind: Category) {
    val here = location
    if (here == null) {
      message = "Waiting for your location"
      return
    }
    query = ""
    category = kind
    searchJob?.cancel()
    searchJob = scope.launch {
      searching = true
      try {
        results = searchCategory(kind, here.latitude, here.longitude)
        if (results.isEmpty()) message = "No ${kind.label.lowercase()} found nearby"
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        message = "Search didn't work: ${e.message}"
      } finally {
        searching = false
      }
    }
  }

  fun clearSearch() {
    searchJob?.cancel()
    query = ""
    category = null
    results = emptyList()
    noResults = false
    searching = false
  }

  /** Shows the route to [place] without starting it. */
  fun preview(place: Place) {
    val here = location
    if (here == null) {
      message = "Waiting for your location"
      return
    }
    results = emptyList()
    destination = place
    scope.launch {
      try {
        useRoute(fetchRoute(here.latitude, here.longitude, place.lat, place.lon))
      } catch (e: Exception) {
        message = "No route found: ${e.message}"
        destination = null
      }
    }
  }

  private fun useRoute(new: Route) {
    route = new
    track = RouteTrack(new)
    routeLine = null
    lastSegment = 0
    offRouteCount = 0
  }

  fun start() {
    val here = location ?: return
    navigating = true
    following = true
    spoken.clear()
    guide(here)
    guidance?.let { speak(instruction(it.step).let { text -> "Starting route. $text" }) }
  }

  fun stop() {
    navigating = false
    guidance = null
    route = null
    routeLine = null
    track = null
    destination = null
    following = true
  }

  private fun guide(here: Location) {
    val track = track ?: return
    val route = route ?: return
    val position = track.locate(here.longitude, here.latitude, lastSegment)
    lastSegment = position.segment
    if (!here.hasSpeed() || here.speed < 2F) heading = track.bearingAt(position.segment)
    routeLine = track.remainingPoints(position, here.longitude, here.latitude)

    val remaining = (track.length - position.along).coerceAtLeast(0.0)
    if (remaining < ARRIVED_METERS) {
      speak("You have arrived")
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
    val seconds = if (track.length > 0) route.duration * remaining / track.length else 0.0
    guidance = Guidance(step, toStep, remaining, seconds)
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
    scope.launch {
      try {
        useRoute(fetchRoute(here.latitude, here.longitude, place.lat, place.lon))
        spoken.clear()
        speak("Rerouting")
        guide(here)
      } catch (_: Exception) {
        // the next fixes try again
      }
    }
  }

  private fun speak(text: String) {
    if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, text.hashCode().toString())
  }

  fun close() {
    themeJob?.cancel()
    runCatching { locationManager?.removeUpdates(listener) }
    tts?.shutdown()
  }
}
