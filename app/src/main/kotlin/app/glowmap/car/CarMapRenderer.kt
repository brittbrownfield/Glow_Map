package app.glowmap.car

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Choreographer
import android.view.View
import android.widget.FrameLayout
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.runtime.snapshotFlow
import app.glowmap.AppState
import app.glowmap.RouteTrack
import app.glowmap.bearingBetween
import app.glowmap.distance
import app.glowmap.glowStyleJson
import app.glowmap.incidentsJson
import app.glowmap.jamsJson
import app.glowmap.lineJson
import app.glowmap.pinFilter
import app.glowmap.placesJson
import app.glowmap.pointJson
import app.glowmap.withPins
import app.glowmap.routeColor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Draws the glow map on the car's screen. Android Auto hands over a surface; a virtual display
 * shows a map view on it, and a 60fps chase camera glides smoothly along the route like on the phone.
 */
class CarMapRenderer(
  private val carContext: CarContext,
  private val state: AppState,
  private val scope: CoroutineScope,
) : SurfaceCallback {

  private var display: VirtualDisplay? = null
  private var presentation: Presentation? = null
  private var mapView: MapView? = null
  private var map: MapLibreMap? = null
  private var style: Style? = null
  private var puck: CarPuck? = null
  private val jobs = mutableListOf<Job>()
  private var width = 0
  private var height = 0
  private var visible: Rect? = null

  // 60fps chase camera state (mirrors MapLayer.kt)
  private var frameCallback: Choreographer.FrameCallback? = null
  private var chasing = false
  private var smoothLat = Double.NaN
  private var smoothLon = 0.0
  private var smoothBearing = 0.0
  private var smoothAlong = 0.0
  private var alongTrack: RouteTrack? = null
  private var lastFrameNanos = 0L
  private var smoothZoom = 15.0
  private var smoothTilt = 40.0
  private var smoothPad = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
  private var lastMoved: CameraPosition? = null

  override fun onSurfaceAvailable(container: SurfaceContainer) {
    val surface = container.surface ?: return
    release()
    width = container.width
    height = container.height
    MapLibre.getInstance(carContext)
    val manager = carContext.getSystemService(DisplayManager::class.java)
    val virtual =
      manager.createVirtualDisplay(
        "GlowMapCar",
        container.width,
        container.height,
        container.dpi,
        surface,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
      )
    display = virtual
    val shown = Presentation(carContext, virtual.display)
    val context = shown.context
    val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
    val view = MapView(context, options)
    val marker = CarPuck(context).apply { visibility = View.INVISIBLE }
    val size = (64 * context.resources.displayMetrics.density).toInt()
    val frame =
      FrameLayout(context).apply {
        addView(view)
        addView(marker, FrameLayout.LayoutParams(size, size))
      }
    shown.setContentView(frame)
    shown.show()
    presentation = shown
    mapView = view
    puck = marker
    view.onCreate(null)
    view.onStart()
    view.onResume()
    view.getMapAsync { m ->
      m.uiSettings.isCompassEnabled = false
      m.uiSettings.isLogoEnabled = false
      m.uiSettings.isAttributionEnabled = false
      m.addOnCameraMoveListener { placePuck() }
      map = m
      observe(m)
      startChaseCamera(m)
    }
  }

  private fun observe(m: MapLibreMap) {
    jobs += scope.launch {
      snapshotFlow { state.theme to app.glowmap.GlowColors.key }
        .map { it.first }
        .collect { theme ->
          style = null
          m.setStyle(Style.Builder().fromJson(glowStyleJson(theme)).withPins(carContext)) {
            style = it
            puck?.setColor(android.graphics.Color.parseColor(routeColor(theme)))
            showRoute()
            showIncidents()
            showPlaces()
            applyDrivingFilter()
          }
        }
    }
    jobs += scope.launch {
      snapshotFlow { Triple(state.route, state.routeLine, state.destination) }.collect { showRoute() }
    }
    jobs += scope.launch {
      snapshotFlow { state.incidents }.collect { showIncidents() }
    }
    jobs += scope.launch {
      snapshotFlow { state.mapPlaces }.collect { showPlaces() }
    }
    jobs += scope.launch {
      snapshotFlow { state.navigating }.collect { applyDrivingFilter() }
    }
  }

  private fun startChaseCamera(m: MapLibreMap) {
    stopChaseCamera()
    smoothLat = Double.NaN
    alongTrack = null
    lastFrameNanos = 0L
    lastMoved = null
    smoothZoom = if (state.navigating) 16.5 else 15.0
    smoothTilt = if (state.navigating) 60.0 else 40.0
    smoothPad = padding()
    chasing = true
    val callback =
      object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
          if (!chasing || map !== m) return
          stepChaseCamera(m, frameTimeNanos)
          Choreographer.getInstance().postFrameCallback(this)
        }
      }
    frameCallback = callback
    Choreographer.getInstance().postFrameCallback(callback)
  }

  private fun stopChaseCamera() {
    chasing = false
    frameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
    frameCallback = null
  }

  private fun stepChaseCamera(m: MapLibreMap, now: Long) {
    val dt = if (lastFrameNanos == 0L) 0.016 else ((now - lastFrameNanos) / 1e9).coerceIn(0.0, 0.1)
    lastFrameNanos = now
    val fix = state.carFix
    if (fix == null) {
      val here = state.location ?: return
      if (smoothLat.isNaN()) {
        smoothLat = here.latitude
        smoothLon = here.longitude
        smoothBearing = state.heading
      }
    } else {
      fun ease(rate: Double) = 1.0 - exp(-dt * rate)
      val age = ((now - fix.time) / 1e9).coerceIn(0.0, 2.5)
      val goal: DoubleArray
      val goalBearing: Double
      val line = fix.track
      if (line != null) {
        val predicted = fix.along + fix.speed * age
        if (alongTrack !== line || abs(predicted - smoothAlong) > 60) {
          smoothAlong = predicted
          alongTrack = line
        } else {
          smoothAlong = maxOf(smoothAlong, smoothAlong + (predicted - smoothAlong) * ease(3.0))
        }
        goal = line.pointAt(smoothAlong)
        val ahead = line.pointAt(smoothAlong + 25)
        goalBearing = if (distance(goal, ahead) > 3) bearingBetween(goal, ahead) else fix.bearing
      } else {
        alongTrack = null
        val d = fix.speed * age
        val rad = Math.toRadians(fix.bearing)
        goal =
          doubleArrayOf(
            fix.lon + d * sin(rad) / (111_320.0 * cos(Math.toRadians(fix.lat))),
            fix.lat + d * cos(rad) / 111_320.0,
          )
        goalBearing = fix.bearing
      }
      if (smoothLat.isNaN() || distance(doubleArrayOf(smoothLon, smoothLat), goal) > 300) {
        smoothLon = goal[0]
        smoothLat = goal[1]
        smoothBearing = goalBearing
      } else {
        val k = ease(if (line != null) 12.0 else 5.0)
        smoothLon += (goal[0] - smoothLon) * k
        smoothLat += (goal[1] - smoothLat) * k
      }
      smoothBearing = (smoothBearing + carTurn(smoothBearing, goalBearing) * ease(3.0) + 360) % 360
    }
    if (smoothLat.isNaN()) return

    fun ease(rate: Double) = 1.0 - exp(-dt * rate)
    val nav = state.navigating
    val mph = (fix?.speed ?: 0.0) * 2.237
    val zoomGoal =
      if (nav) (17.0 - (mph - 20).coerceIn(0.0, 50.0) * 0.025) + (if ((state.guidance?.toStep ?: 1e9) < 250) 0.35 else 0.0)
      else 15.0
    val tiltGoal = if (nav) 60.0 else 40.0
    val padGoal = padding()
    smoothZoom += (zoomGoal - smoothZoom) * ease(1.2)
    smoothTilt += (tiltGoal - smoothTilt) * ease(2.0)
    for (i in 0..3) smoothPad[i] += (padGoal[i] - smoothPad[i]) * ease(3.0)

    val target = LatLng(smoothLat, smoothLon)
    val camBearing = if (nav) smoothBearing else m.cameraPosition.bearing
    val position =
      CameraPosition.Builder()
        .target(target)
        .zoom(smoothZoom)
        .tilt(smoothTilt)
        .bearing(camBearing)
        .padding(smoothPad[0], smoothPad[1], smoothPad[2], smoothPad[3])
        .build()

    val prev = lastMoved
    if (
      prev == null ||
        abs((prev.target?.latitude ?: 0.0) - target.latitude) > 1e-7 ||
        abs((prev.target?.longitude ?: 0.0) - target.longitude) > 1e-7 ||
        abs(carTurn(prev.bearing, camBearing)) > 0.02 ||
        abs(prev.zoom - smoothZoom) > 0.001 ||
        abs(prev.tilt - smoothTilt) > 0.05 ||
        abs((prev.padding?.get(0) ?: 0.0) - smoothPad[0]) > 0.5 ||
        abs((prev.padding?.get(1) ?: 0.0) - smoothPad[1]) > 0.5
    ) {
      m.moveCamera(CameraUpdateFactory.newCameraPosition(position))
      lastMoved = position
      placePuck()
    }
  }

  private fun showRoute() {
    val s = style ?: return
    val line = state.routeLine ?: state.route?.points.orEmpty()
    s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(lineJson(line))
    s.getSourceAs<GeoJsonSource>("jams")?.setGeoJson(jamsJson(state.route))
    s.getSourceAs<GeoJsonSource>("dest")?.setGeoJson(pointJson(state.destination.takeIf { state.route != null }))
  }

  private fun showIncidents() {
    style?.getSourceAs<GeoJsonSource>("incidents")?.setGeoJson(incidentsJson(state.incidents))
  }

  private fun showPlaces() {
    style?.getSourceAs<GeoJsonSource>("places")?.setGeoJson(placesJson(state.mapPlaces))
  }

  // while driving, show only stops useful on the road (gas, EV, food, coffee) like the phone map
  private fun applyDrivingFilter() {
    val s = style ?: return
    val nav = state.navigating
    val hidden = if (nav) Property.NONE else Property.VISIBLE
    listOf("poi-glow", "poi-dot", "poi-label").forEach {
      s.getLayer(it)?.setProperties(PropertyFactory.visibility(hidden))
    }
    (s.getLayer("poi-pin") as? SymbolLayer)?.setFilter(
      Expression.raw(
        if (nav) """["all",["has","name"],["any",["match",["get","class"],["fuel","fast_food","restaurant","cafe"],true,false],["==",["get","subclass"],"charging_station"]]]"""
        else """["all",["has","name"],${pinFilter()}]"""
      )
    )
    (s.getLayer("place-pin") as? SymbolLayer)?.setFilter(
      if (nav) Expression.raw("""["match",["get","pin"],["pin-gas","pin-ev","pin-food","pin-coffee"],true,false]""")
      else Expression.literal(true)
    )
  }

  // the turn card covers the left of the screen, so the car sits low in the part that's left
  private fun padding(): DoubleArray {
    val area = visible ?: Rect(0, 0, width, height)
    val top = area.top + area.height() * if (state.navigating) 0.45 else 0.2
    return doubleArrayOf(
      area.left.toDouble() + area.width() * 0.25,
      top,
      (width - area.right).toDouble(),
      (height - area.bottom).toDouble(),
    )
  }

  private fun placePuck() {
    val m = map ?: return
    val marker = puck ?: return
    if (smoothLat.isNaN()) {
      marker.visibility = View.INVISIBLE
      return
    }
    val point = m.projection.toScreenLocation(LatLng(smoothLat, smoothLon))
    marker.x = point.x - marker.width / 2F
    marker.y = point.y - marker.height / 2F
    marker.rotation = (smoothBearing - m.cameraPosition.bearing).toFloat()
    marker.visibility = View.VISIBLE
  }

  override fun onVisibleAreaChanged(visibleArea: Rect) {
    visible = visibleArea
  }

  override fun onSurfaceDestroyed(container: SurfaceContainer) {
    release()
  }

  private fun release() {
    stopChaseCamera()
    jobs.forEach { it.cancel() }
    jobs.clear()
    mapView?.let {
      it.onPause()
      it.onStop()
      it.onDestroy()
    }
    presentation?.dismiss()
    display?.release()
    mapView = null
    presentation = null
    display = null
    map = null
    style = null
    puck = null
  }
}

private fun carTurn(from: Double, to: Double): Double = ((to - from + 540) % 360) - 180

/** The car marker: a white arrow in a dark circle with a glow. */
private class CarPuck(context: Context) : View(context) {

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val arrow = Path()
  private var glow = android.graphics.Color.parseColor("#FF3FD0")

  fun setColor(color: Int) {
    glow = color
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    val cx = width / 2F
    val cy = height / 2F
    val r = minOf(width, height) / 2F
    paint.style = Paint.Style.FILL
    paint.color = (glow and 0x00FFFFFF) or 0x59000000
    canvas.drawCircle(cx, cy, r, paint)
    paint.color = android.graphics.Color.parseColor("#0B0C14")
    canvas.drawCircle(cx, cy, r * 0.72F, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = r * 0.1F
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(cx, cy, r * 0.72F, paint)
    paint.style = Paint.Style.FILL
    arrow.reset()
    arrow.moveTo(cx, cy - r * 0.42F)
    arrow.lineTo(cx + r * 0.3F, cy + r * 0.32F)
    arrow.lineTo(cx, cy + r * 0.16F)
    arrow.lineTo(cx - r * 0.3F, cy + r * 0.32F)
    arrow.close()
    canvas.drawPath(arrow, paint)
  }
}
