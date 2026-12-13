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
import app.glowmap.lineJson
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
    val marker = CarPuck(context)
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
          }
        }
    }
    jobs += scope.launch {
      snapshotFlow { Triple(state.route, state.routeLine, state.destination) }.collect { showRoute() }
    }
    jobs += scope.launch {
      snapshotFlow { Triple(state.location, state.heading, state.navigating) }.collect { follow() }
    }
  }

  private fun showRoute() {
    val s = style ?: return
    val line = state.routeLine ?: state.route?.points.orEmpty()
    s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(lineJson(line))
    s.getSourceAs<GeoJsonSource>("dest")?.setGeoJson(pointJson(state.destination.takeIf { state.route != null }))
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

  private fun follow() {
    val m = map ?: return
    val here = state.location ?: return
    val nav = state.navigating
    val p = padding()
    val position =
      CameraPosition.Builder()
        .target(LatLng(here.latitude, here.longitude))
        .zoom(if (nav) 16.5 else 15.0)
        .tilt(if (nav) 60.0 else 40.0)
        .bearing(if (nav) state.heading else m.cameraPosition.bearing)
        .padding(p[0], p[1], p[2], p[3])
        .build()
    m.easeCamera(CameraUpdateFactory.newCameraPosition(position), 900)
    placePuck()
  }

  private fun placePuck() {
    val m = map ?: return
    val marker = puck ?: return
    val here = state.location ?: return
    val point = m.projection.toScreenLocation(LatLng(here.latitude, here.longitude))
    marker.x = point.x - marker.width / 2F
    marker.y = point.y - marker.height / 2F
    marker.rotation = (state.heading - m.cameraPosition.bearing).toFloat()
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
    val arrow =
      Path().apply {
        moveTo(cx, cy - r * 0.42F)
        lineTo(cx + r * 0.3F, cy + r * 0.32F)
        lineTo(cx, cy + r * 0.16F)
        lineTo(cx - r * 0.3F, cy + r * 0.32F)
        close()
      }
    canvas.drawPath(arrow, paint)
  }
}
