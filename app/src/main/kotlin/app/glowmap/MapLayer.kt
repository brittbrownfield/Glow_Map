package app.glowmap

import android.graphics.RectF
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Point

internal fun lineJson(points: List<DoubleArray>): String {
  if (points.size < 2) return """{"type":"FeatureCollection","features":[]}"""
  val coords = points.joinToString(",") { "[${it[0]},${it[1]}]" }
  return """{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[$coords]}}"""
}

internal fun pointJson(place: Place?): String =
  if (place == null) """{"type":"FeatureCollection","features":[]}"""
  else """{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[${place.lon},${place.lat}]}}"""

/**
 * The live map: follows the car, draws the route and switches its look with the theme. The car
 * itself is drawn on top, where the map puts its position.
 */
@Composable
fun GlowMapLayer(
  state: AppState,
  onMap: (MapLibreMap) -> Unit,
  onBearing: (Double) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val mapView = remember { MapView(context).also { it.onCreate(null) } }
  var map by remember { mutableStateOf<MapLibreMap?>(null) }
  var style by remember { mutableStateOf<Style?>(null) }
  // counts camera moves, so the car redraws where the map moved it
  var cameraTick by remember { mutableIntStateOf(0) }

  DisposableEffect(lifecycle) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> mapView.onStart()
        Lifecycle.Event.ON_RESUME -> mapView.onResume()
        Lifecycle.Event.ON_PAUSE -> mapView.onPause()
        Lifecycle.Event.ON_STOP -> mapView.onStop()
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
      mapView.onDestroy()
    }
  }

  LaunchedEffect(mapView) {
    mapView.getMapAsync { m ->
      m.uiSettings.isCompassEnabled = false
      m.uiSettings.isLogoEnabled = false
      m.uiSettings.isAttributionEnabled = true
      m.addOnCameraMoveStartedListener { reason ->
        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) state.following = false
      }
      m.addOnCameraMoveListener {
        cameraTick++
        onBearing(m.cameraPosition.bearing)
      }
      m.addOnCameraIdleListener {
        cameraTick++
        m.cameraPosition.target?.let { state.onMapIdle(it.latitude, it.longitude, m.cameraPosition.zoom) }
        onBearing(m.cameraPosition.bearing)
      }
      // a tap on a place on the map shows the route there
      // holding on the map drops a pin there
      m.addOnMapLongClickListener { held ->
        if (state.navigating) return@addOnMapLongClickListener false
        mapView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        state.dropPin(held.latitude, held.longitude)
        true
      }
      m.addOnMapClickListener { tapped ->
        val p = m.projection.toScreenLocation(tapped)
        val box = RectF(p.x - 28, p.y - 28, p.x + 28, p.y + 28)
        // trouble on the road says what it is, even while driving
        m.queryRenderedFeatures(box, "incident-pin").firstOrNull()?.let { trouble ->
          val kind = runCatching { IncidentKind.valueOf(trouble.getStringProperty("kind")) }.getOrNull()
          val text = runCatching { trouble.getStringProperty("text") }.getOrNull().orEmpty()
          state.say(listOfNotNull(kind?.let(::incidentQuip), text.ifBlank { null }).joinToString("\n"))
          return@addOnMapClickListener true
        }
        if (state.navigating) return@addOnMapClickListener false
        // a tap on the map while search results are open just puts them away
        if (state.resultsOpen && state.query.isNotBlank() && (state.results.isNotEmpty() || state.noResults)) {
          state.closeResults()
          return@addOnMapClickListener true
        }
        val feature =
          m.queryRenderedFeatures(box, "place-pin", "poi-pin", "poi-dot", "poi-glow", "poi-label").firstOrNull()
            ?: run {
              // a tap on empty map puts the little card away
              state.clearSelection()
              return@addOnMapClickListener false
            }
        val point = feature.geometry() as? Point ?: return@addOnMapClickListener false
        val name = runCatching { feature.getStringProperty("name") }.getOrNull() ?: "Place"
        // the directory's pins carry their own kind and address
        if (feature.hasProperty("pin")) {
          val kind = runCatching { feature.getStringProperty("kind") }.getOrNull().orEmpty()
          val detail = runCatching { feature.getStringProperty("detail") }.getOrNull().orEmpty()
          state.select(Place(name, detail, point.latitude(), point.longitude(), kind))
          return@addOnMapClickListener true
        }
        val sub = runCatching { feature.getStringProperty("subclass") }.getOrNull()
        val kind =
          if (sub == "charging_station") sub
          else runCatching { feature.getStringProperty("class") }.getOrNull().orEmpty()
        val label = kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
        state.select(Place(name, label, point.latitude(), point.longitude(), kind))
        true
      }
      m.cameraPosition = CameraPosition.Builder().target(LatLng(39.5, -98.35)).zoom(3.5).build()
      map = m
      onMap(m)
    }
  }

  LaunchedEffect(map, state.theme, GlowColors.key) {
    val m = map ?: return@LaunchedEffect
    style = null
    m.setStyle(Style.Builder().fromJson(glowStyleJson(state.theme)).withPins(context)) { style = it }
  }

  LaunchedEffect(style, state.route, state.routeLine, state.destination) {
    val s = style ?: return@LaunchedEffect
    val line = state.routeLine ?: state.route?.points.orEmpty()
    s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(lineJson(line))
    s.getSourceAs<GeoJsonSource>("jams")?.setGeoJson(jamsJson(if (state.route != null) state.route else null))
    // the destination is drawn as a mission marker on top of the map instead
    s.getSourceAs<GeoJsonSource>("dest")?.setGeoJson(pointJson(null))
    // an invisible stand-in under the marker keeps pins and names from crowding it
    s.getSourceAs<GeoJsonSource>("dest-block")?.setGeoJson(pointJson(state.destination))
  }

  LaunchedEffect(style, state.mapPlaces) {
    style?.getSourceAs<GeoJsonSource>("places")?.setGeoJson(placesJson(state.mapPlaces))
  }

  LaunchedEffect(style, state.incidents) {
    style?.getSourceAs<GeoJsonSource>("incidents")?.setGeoJson(incidentsJson(state.incidents))
  }

  // the nearby lists start from the places in the map tiles already loaded
  DisposableEffect(style) {
    val s = style
    state.placesOnMap =
      s?.let { loaded ->
        { kind: Category ->
          val source = loaded.getSourceAs<VectorSource>("omt")
          source?.querySourceFeatures(arrayOf("poi"), null).orEmpty().mapNotNull { feature ->
            val point = feature.geometry() as? Point ?: return@mapNotNull null
            val name = runCatching { feature.getStringProperty("name") }.getOrNull() ?: return@mapNotNull null
            val sub = runCatching { feature.getStringProperty("subclass") }.getOrNull()
            val cls = runCatching { feature.getStringProperty("class") }.getOrNull().orEmpty()
            val label = (sub ?: cls).replace('_', ' ').replaceFirstChar { it.uppercase() }
            Place(name, label, point.latitude(), point.longitude(), if (sub == "charging_station") sub else cls)
              .takeIf { it.category() == kind }
          }
        }
      }
    onDispose { state.placesOnMap = null }
  }

  // place pins stay off the screen while driving, so the route stands out
  LaunchedEffect(style, state.navigating) {
    val s = style ?: return@LaunchedEffect
    val shown = if (state.navigating) Property.NONE else Property.VISIBLE
    listOf("place-pin", "poi-pin", "poi-glow", "poi-dot", "poi-label").forEach {
      s.getLayer(it)?.setProperties(PropertyFactory.visibility(shown))
    }
  }

  // where the map was looking before a preview, to go back to if it's cancelled
  var before by remember { mutableStateOf<CameraPosition?>(null) }

  // a new route shows whole, from above
  LaunchedEffect(map, state.route, state.navigating) {
    val m = map ?: return@LaunchedEffect
    val route = state.route ?: return@LaunchedEffect
    if (state.navigating) {
      before = null
      return@LaunchedEffect
    }
    if (route.points.size < 2) return@LaunchedEffect
    if (before == null) before = m.cameraPosition
    state.following = false
    val bounds = LatLngBounds.Builder().includes(route.points.map { LatLng(it[1], it[0]) }).build()
    val h = mapView.height
    val w = mapView.width
    // a fly-over: swoop down on the destination, then pull up to show the whole way there
    val end = route.points.last()
    val swoop =
      CameraPosition.Builder().target(LatLng(end[1], end[0])).zoom(16.5).tilt(55.0)
        .bearing(m.cameraPosition.bearing).padding(0.0, 0.0, 0.0, h * 0.35).build()
    m.animateCamera(CameraUpdateFactory.newCameraPosition(swoop), 1800)
    kotlinx.coroutines.delay(2300)
    if (state.route === route && !state.navigating) {
      // fitted flat and facing north, clear of the menu button on top and the mission card below,
      // which has its final size by now
      val side = w / 7
      val top = (h * 0.14).toInt()
      val bottom = (state.overlayBottomPx + h / 20).coerceIn(h / 5, h * 3 / 5)
      val fit = m.getCameraForLatLngBounds(bounds, intArrayOf(side, top, side, bottom), 0.0, 0.0) ?: return@LaunchedEffect
      // the same padding on the camera puts the route in the middle of the open space, not the screen
      val overview =
        CameraPosition.Builder().target(bounds.center).zoom(fit.zoom.coerceAtMost(17.0)).bearing(0.0).tilt(0.0)
          .padding(side.toDouble(), top.toDouble(), side.toDouble(), bottom.toDouble()).build()
      m.animateCamera(CameraUpdateFactory.newCameraPosition(overview), 1800)
    }
  }

  // a tapped place slides to the lower part of the screen, so its card fits above it
  LaunchedEffect(map, state.selected) {
    val m = map ?: return@LaunchedEffect
    val picked = state.selected ?: return@LaunchedEffect
    if (state.navigating) return@LaunchedEffect
    state.following = false
    val h = mapView.height.toDouble()
    val position =
      CameraPosition.Builder(m.cameraPosition).target(LatLng(picked.lat, picked.lon))
        .padding(0.0, h * 0.4, 0.0, 0.0).build()
    m.easeCamera(CameraUpdateFactory.newCameraPosition(position), 600)
  }

  // a cancelled preview goes back to where the map was
  LaunchedEffect(map, state.route, state.destination) {
    val m = map ?: return@LaunchedEffect
    if (state.route != null || state.destination != null || state.navigating) return@LaunchedEffect
    val back = before ?: return@LaunchedEffect
    before = null
    if (!state.following) m.easeCamera(CameraUpdateFactory.newCameraPosition(back), 900)
  }

  val location = state.location
  LaunchedEffect(map, location, state.heading, state.following, state.navigating) {
    val m = map ?: return@LaunchedEffect
    val here = location ?: return@LaunchedEffect
    if (!state.following) return@LaunchedEffect
    val nav = state.navigating
    val height = mapView.height.toDouble()
    val position =
      CameraPosition.Builder()
        .target(LatLng(here.latitude, here.longitude))
        // browsing sits higher up and flatter, like a game's map screen
        .zoom(if (nav) 16.8 else 14.8)
        .tilt(if (nav) 60.0 else 30.0)
        .bearing(if (nav) state.heading else m.cameraPosition.bearing)
        .padding(0.0, height * (if (nav) 0.45 else 0.15), 0.0, 0.0)
        .build()
    m.easeCamera(CameraUpdateFactory.newCameraPosition(position), 900)
  }

  Box(modifier) {
    AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize())
    val m = map
    // the car first, so the destination and place cards draw over it
    if (m != null && location != null) {
      val point =
        remember(cameraTick, location) {
          m.projection.toScreenLocation(LatLng(location.latitude, location.longitude))
        }
      val sizePx = with(LocalDensity.current) { 58.dp.toPx() }
      val rotation = (state.heading - m.cameraPosition.bearing).toFloat()
      CarMarker(
        color = Color(android.graphics.Color.parseColor(routeColor(state.theme))),
        rotation = rotation,
        modifier =
          Modifier.offset {
              IntOffset((point.x - sizePx / 2).roundToInt(), (point.y - sizePx / 2).roundToInt())
            }
            .size(58.dp),
      )
    }
    val dest = state.destination
    if (m != null && dest != null) {
      val spot = remember(cameraTick, dest) { m.projection.toScreenLocation(LatLng(dest.lat, dest.lon)) }
      val mission = remember(dest, state.favorites) { missionFor(dest, state.favorites) }
      // by road, like the mission card, once there's a route; as the crow flies before that
      val byRoad = state.guidance?.remaining ?: state.route?.distance
      val away =
        byRoad?.let(::formatDistance)
          ?: location?.let {
            formatDistance(distance(doubleArrayOf(it.longitude, it.latitude), doubleArrayOf(dest.lon, dest.lat)))
          }
      val density = LocalDensity.current
      val half = with(density) { 48.dp.toPx() }
      val top = with(density) { 32.dp.toPx() }
      // right next to the car, the marker shrinks and lifts off the car arrow, like a pin above it
      val car = location?.let { remember(cameraTick, it) { m.projection.toScreenLocation(LatLng(it.latitude, it.longitude)) } }
      val close = car != null && kotlin.math.hypot((car.x - spot.x).toDouble(), (car.y - spot.y).toDouble()) < with(density) { 90.dp.toPx() }
      val lift = if (close) with(density) { 58.dp.toPx() } else 0F
      MissionMarker(
        mission,
        away.takeUnless { close },
        Modifier.offset { IntOffset((spot.x - half).roundToInt(), (spot.y - top - lift).roundToInt()) }
          .graphicsLayer {
            val scale = if (close) 0.75F else 1F
            scaleX = scale
            scaleY = scale
          },
      )
    }
    val picked = state.selected
    if (m != null && picked != null) {
      val spot = remember(cameraTick, picked) { m.projection.toScreenLocation(LatLng(picked.lat, picked.lon)) }
      val away =
        location?.let {
          formatDistance(distance(doubleArrayOf(it.longitude, it.latitude), doubleArrayOf(picked.lon, picked.lat)))
        }
      val density = LocalDensity.current
      PlaceCallout(
        picked,
        away,
        mission = remember(picked, state.favorites) { missionFor(picked, state.favorites) },
        trip = state.selectedRoute,
        goLabel = state.picking?.let { "Choose as ${it.label}" } ?: "Set destination",
        onGo = { state.preview(picked) },
        onClose = state::clearSelection,
        modifier =
          Modifier.layout { measurable, constraints ->
              val card = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
              layout(constraints.maxWidth, constraints.maxHeight) {
                val margin = with(density) { 12.dp.toPx() }
                val pin = with(density) { 50.dp.toPx() }
                val top = with(density) { 130.dp.toPx() }
                val x = (spot.x - card.width / 2).coerceIn(margin, (constraints.maxWidth - card.width - margin).coerceAtLeast(margin))
                // above the pin, like a game's callout; below it when there's no room up top
                var y = spot.y - card.height - pin
                if (y < top) y = spot.y + with(density) { 16.dp.toPx() }
                card.place(x.roundToInt(), y.roundToInt())
              }
            }
            .widthIn(max = 320.dp),
      )
    }
  }
}

/** A white arrow in a dark circle, with a glow in the route's color. */
@Composable
fun CarMarker(color: Color, rotation: Float, modifier: Modifier = Modifier) {
  Canvas(modifier) {
    val c = Offset(size.width / 2, size.height / 2)
    val r = size.minDimension / 2
    drawCircle(color.copy(alpha = 0.35F), radius = r, center = c)
    drawCircle(Color(0xFF0B0C14), radius = r * 0.72F, center = c)
    drawCircle(Color.White, radius = r * 0.72F, center = c, style = Stroke(width = r * 0.1F))
    rotate(rotation, c) {
      val arrow =
        Path().apply {
          moveTo(c.x, c.y - r * 0.42F)
          lineTo(c.x + r * 0.3F, c.y + r * 0.32F)
          lineTo(c.x, c.y + r * 0.16F)
          lineTo(c.x - r * 0.3F, c.y + r * 0.32F)
          close()
        }
      drawPath(arrow, Color.White)
    }
  }
}

/** The destination, game style: a badge with pulsing rings, and how far away it is. */
@Composable
fun MissionMarker(mission: Mission, away: String?, modifier: Modifier = Modifier) {
  val color = Color(mission.color)
  val pulse by
    rememberInfiniteTransition(label = "pulse")
      .animateFloat(0F, 1F, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "pulse")
  Column(modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
      Canvas(Modifier.matchParentSize()) {
        val r = size.minDimension / 2
        drawCircle(color.copy(alpha = 0.35F * (1 - pulse)), radius = r * (0.55F + 0.45F * pulse))
        // the (( )) signal arcs either side of the badge
        val ring = Stroke(width = r * 0.09F)
        listOf(0.74F, 0.92F).forEach { k ->
          val box = androidx.compose.ui.geometry.Size(r * 2 * k, r * 2 * k)
          val corner = Offset(r - r * k, r - r * k)
          drawArc(Color.White.copy(alpha = 0.9F), 145F, 70F, false, corner, box, style = ring)
          drawArc(Color.White.copy(alpha = 0.9F), -35F, 70F, false, corner, box, style = ring)
        }
      }
      Box(
        Modifier.size(34.dp).clip(CircleShape).background(color).border(2.dp, Color(0xFF14121F), CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(mission.icon), null, tint = Color(0xFF14121F), modifier = Modifier.size(20.dp))
      }
    }
    if (away != null) {
      Text(
        away,
        color = Color.White,
        fontFamily = Bebas,
        fontSize = 20.sp,
        style = TextStyle(shadow = Shadow(Color.Black, Offset(0F, 2F), 8F)),
      )
    }
  }
}
