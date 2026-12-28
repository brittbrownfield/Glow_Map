package app.glowmap.car

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.View
import android.widget.FrameLayout
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.compose.runtime.snapshotFlow
import app.glowmap.AppState
import app.glowmap.glowStyleJson
import app.glowmap.incidentsJson
import app.glowmap.jamsJson
import app.glowmap.lineJson
import app.glowmap.pinFilter
import app.glowmap.placesJson
import app.glowmap.pointJson
import app.glowmap.withPins
import app.glowmap.routeColor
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
 * shows a map view on it, and the map follows the car like on the phone.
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
    jobs += scope.launch {
      snapshotFlow { listOf(state.location, state.carFix, state.heading, state.navigating) }.collect { follow() }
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

  private fun carLatLng(): LatLng? {
    val fix = state.carFix
    if (fix != null) return LatLng(fix.lat, fix.lon)
    val here = state.location ?: return null
    return LatLng(here.latitude, here.longitude)
  }

  private fun follow() {
    val m = map ?: return
    val spot = carLatLng() ?: return
    val nav = state.navigating
    val brg = state.carFix?.bearing ?: state.heading
    val p = padding()
    val position =
      CameraPosition.Builder()
        .target(spot)
        .zoom(if (nav) 16.5 else 15.0)
        .tilt(if (nav) 60.0 else 40.0)
        .bearing(if (nav) brg else m.cameraPosition.bearing)
        .padding(p[0], p[1], p[2], p[3])
        .build()
    m.easeCamera(CameraUpdateFactory.newCameraPosition(position), 900)
    placePuck()
  }

  private fun placePuck() {
    val m = map ?: return
    val marker = puck ?: return
    val spot = carLatLng()
    if (spot == null) {
      marker.visibility = View.INVISIBLE
      return
    }
    val point = m.projection.toScreenLocation(spot)
    val brg = state.carFix?.bearing ?: state.heading
    marker.x = point.x - marker.width / 2F
    marker.y = point.y - marker.height / 2F
    marker.rotation = (brg - m.cameraPosition.bearing).toFloat()
    marker.visibility = View.VISIBLE
  }

  override fun onVisibleAreaChanged(visibleArea: Rect) {
    visible = visibleArea
    follow()
  }

  override fun onSurfaceDestroyed(container: SurfaceContainer) {
    release()
  }

  private fun release() {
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
