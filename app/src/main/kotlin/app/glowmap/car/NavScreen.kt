package app.glowmap.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import app.glowmap.AppState
import app.glowmap.Favorite
import app.glowmap.Step
import app.glowmap.instruction
import app.glowmap.turnAngle
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val METERS_PER_MILE = 1609.344

/** The car screen: the glow map with the turn card and the arrival time on top. */
class NavScreen(carContext: CarContext, private val state: AppState) : Screen(carContext) {

  private val renderer = CarMapRenderer(carContext, state, lifecycleScope)
  private val navigationManager = carContext.getCarService(NavigationManager::class.java)
  private var navigationStarted = false
  private val icons = mutableMapOf<Int, CarIcon>()

  init {
    lifecycle.addObserver(
      LifecycleEventObserver { _, event ->
        when (event) {
          Lifecycle.Event.ON_START -> state.setSurfaceActive("car", true)
          Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> state.setSurfaceActive("car", false)
          else -> Unit
        }
      }
    )
    carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
    navigationManager.setNavigationManagerCallback(
      object : NavigationManagerCallback {
        override fun onStopNavigation() {
          state.stop()
        }
      }
    )
    lifecycleScope.launch {
      snapshotFlow {
          listOf(state.navigating, state.guidance, state.route, state.destination, state.favorites)
        }
        .collect {
          syncNavigation()
          invalidate()
        }
    }
    lifecycleScope.launch {
      snapshotFlow { state.message }
        .collect { text -> if (text != null) CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show() }
    }
  }

  // Android Auto shows its own controls while an app guides
  private fun syncNavigation() {
    if (state.navigating && !navigationStarted) {
      navigationManager.navigationStarted()
      navigationStarted = true
    } else if (!state.navigating && navigationStarted) {
      navigationManager.navigationEnded()
      navigationStarted = false
    }
  }

  override fun onGetTemplate(): Template {
    val template = NavigationTemplate.Builder()
    val actions = ActionStrip.Builder()
    val guidance = state.guidance
    when {
      state.navigating && guidance != null -> {
        val step =
          androidx.car.app.navigation.model.Step.Builder(instruction(guidance.step))
            .setManeuver(
              Maneuver.Builder(maneuverType(guidance.step))
                .setIcon(arrowIcon(turnAngle(guidance.step)))
                .build()
            )
            .build()
        template.setNavigationInfo(
          RoutingInfo.Builder().setCurrentStep(step, carDistance(guidance.toStep)).build()
        )
        val seconds = guidance.remainingSeconds.toLong()
        template.setDestinationTravelEstimate(
          TravelEstimate.Builder(carDistance(guidance.remaining), ZonedDateTime.now().plusSeconds(seconds))
            .setRemainingTimeSeconds(seconds)
            .build()
        )
        actions.addAction(action("End") { state.stop() })
      }
      state.destination != null && state.route != null -> {
        actions.addAction(action("Start") { state.start() })
        actions.addAction(action("Cancel") { state.stop() })
      }
      else ->
        Favorite.entries.forEach { kind ->
          actions.addAction(
            action(kind.label) {
              val place = state.favorites[kind]
              if (place != null) state.navigateTo(place)
              else
                CarToast.makeText(carContext, "Save ${kind.label} on your phone first", CarToast.LENGTH_LONG)
                  .show()
            }
          )
        }
    }
    template.setActionStrip(actions.build())
    return template.build()
  }

  private fun action(title: String, onClick: () -> Unit): Action =
    Action.Builder().setTitle(title).setOnClickListener { onClick() }.build()

  private fun carDistance(meters: Double): Distance {
    val miles = meters / METERS_PER_MILE
    return if (miles < 0.1) {
      Distance.create(((meters * 3.28084 / 50).roundToInt().coerceAtLeast(1) * 50).toDouble(), Distance.UNIT_FEET)
    } else {
      Distance.create(miles, Distance.UNIT_MILES_P1)
    }
  }

  private fun maneuverType(step: Step): Int =
    when {
      step.type == "arrive" -> Maneuver.TYPE_DESTINATION
      step.type == "depart" -> Maneuver.TYPE_DEPART
      step.modifier == "uturn" -> Maneuver.TYPE_U_TURN_LEFT
      step.modifier == "sharp left" -> Maneuver.TYPE_TURN_SHARP_LEFT
      step.modifier == "left" -> Maneuver.TYPE_TURN_NORMAL_LEFT
      step.modifier == "slight left" -> Maneuver.TYPE_TURN_SLIGHT_LEFT
      step.modifier == "slight right" -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
      step.modifier == "right" -> Maneuver.TYPE_TURN_NORMAL_RIGHT
      step.modifier == "sharp right" -> Maneuver.TYPE_TURN_SHARP_RIGHT
      else -> Maneuver.TYPE_STRAIGHT
    }

  /** The same bent arrow as on the phone, drawn into a bitmap for the car. */
  private fun arrowIcon(angle: Float): CarIcon =
    icons.getOrPut(angle.roundToInt()) {
      val size = 128
      val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bitmap)
      val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = android.graphics.Color.WHITE
          style = Paint.Style.STROKE
          strokeWidth = size * 0.12F
          strokeCap = Paint.Cap.ROUND
          strokeJoin = Paint.Join.ROUND
        }
      val bendX = size / 2F
      val bendY = size * 0.55F
      canvas.drawLine(bendX, size * 0.95F, bendX, bendY, paint)
      canvas.save()
      canvas.rotate(angle, bendX, bendY)
      canvas.drawLine(bendX, bendY, bendX, size * 0.24F, paint)
      val head =
        Path().apply {
          moveTo(bendX, size * 0.12F)
          lineTo(bendX + size * 0.2F, size * 0.36F)
          lineTo(bendX - size * 0.2F, size * 0.36F)
          close()
        }
      paint.style = Paint.Style.FILL
      canvas.drawPath(head, paint)
      canvas.restore()
      CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
    }
}
