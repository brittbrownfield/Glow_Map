package app.glowmap.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.annotation.DrawableRes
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
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import app.glowmap.AppState
import app.glowmap.Favorite
import app.glowmap.R
import app.glowmap.SideStatus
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
          listOf(
            state.navigating,
            state.guidance,
            state.route,
            state.destination,
            state.favorites,
            state.muted,
            state.sideMissions,
          )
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

  // Android Auto shows its own controls and instrument-cluster turns while an app guides
  private fun syncNavigation() {
    if (state.navigating && !navigationStarted) {
      navigationManager.navigationStarted()
      navigationStarted = true
    } else if (!state.navigating && navigationStarted) {
      navigationManager.navigationEnded()
      navigationStarted = false
      return
    }
    val guidance = state.guidance
    if (navigationStarted && state.navigating && guidance != null) {
      val now = ZonedDateTime.now()
      val totalSeconds = guidance.remainingSeconds.toLong().coerceAtLeast(0L)
      val stepSeconds =
        ((guidance.toStep / guidance.remaining.coerceAtLeast(1.0)) * totalSeconds)
          .toLong()
          .coerceIn(0L, totalSeconds)
      val destEstimate =
        TravelEstimate.Builder(carDistance(guidance.remaining), now.plusSeconds(totalSeconds))
          .setRemainingTimeSeconds(totalSeconds)
          .build()
      val stepEstimate =
        TravelEstimate.Builder(carDistance(guidance.toStep), now.plusSeconds(stepSeconds))
          .setRemainingTimeSeconds(stepSeconds)
          .build()
      val place = state.destination
      val destination =
        Destination.Builder()
          .setName(place?.name?.takeIf { it.isNotBlank() } ?: "Destination")
          .apply { if (!place?.detail.isNullOrBlank()) setAddress(place!!.detail) }
          .build()
      val trip =
        Trip.Builder()
          .addDestination(destination, destEstimate)
          .addStep(carStep(guidance.step), stepEstimate)
          .apply { if (guidance.step.name.isNotBlank()) setCurrentRoad(guidance.step.name) }
          .build()
      runCatching { navigationManager.updateTrip(trip) }
    }
  }

  private fun carStep(step: Step): androidx.car.app.navigation.model.Step =
    androidx.car.app.navigation.model.Step.Builder(instruction(step))
      .setManeuver(
        Maneuver.Builder(maneuverType(step))
          .setIcon(arrowIcon(turnAngle(step)))
          .build()
      )
      .apply { if (step.name.isNotBlank()) setRoad(step.name) }
      .build()

  override fun onGetTemplate(): Template {
    val template = NavigationTemplate.Builder()
    val actions = ActionStrip.Builder()
    val guidance = state.guidance
    val hasOpenMission = state.sideMissions.any { it.status != SideStatus.Done }
    when {
      state.navigating && guidance != null -> {
        template.setNavigationInfo(
          RoutingInfo.Builder().setCurrentStep(carStep(guidance.step), carDistance(guidance.toStep)).build()
        )
        val seconds = guidance.remainingSeconds.toLong().coerceAtLeast(0L)
        template.setDestinationTravelEstimate(
          TravelEstimate.Builder(carDistance(guidance.remaining), ZonedDateTime.now().plusSeconds(seconds))
            .setRemainingTimeSeconds(seconds)
            .build()
        )
        actions.addAction(
          iconAction(if (state.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up) {
            state.toggleMute()
          }
        )
        actions.addAction(
          iconAction(if (hasOpenMission) R.drawable.ic_flag else R.drawable.ic_place) {
            screenManager.push(CarPlacesScreen(carContext, state))
          }
        )
        actions.addAction(action("End") { state.stop() })
      }
      state.destination != null && state.route != null -> {
        actions.addAction(action("Start") { state.start() })
        actions.addAction(action("Cancel") { state.stop() })
      }
      else -> {
        // up to 4 actions total and 2 text titles to satisfy NavigationTemplate constraints
        actions.addAction(action("Search") { screenManager.push(CarSearchScreen(carContext, state)) })
        actions.addAction(
          action(if (hasOpenMission) "Missions" else "Places") {
            screenManager.push(CarPlacesScreen(carContext, state))
          }
        )
        Favorite.entries.forEach { kind ->
          val icon = if (kind == Favorite.Home) R.drawable.ic_home else R.drawable.ic_work
          actions.addAction(
            iconAction(icon) {
              val place = state.favorites[kind]
              if (place != null) state.navigateTo(place)
              else
                CarToast.makeText(carContext, "Save ${kind.label} on your phone first", CarToast.LENGTH_LONG)
                  .show()
            }
          )
        }
      }
    }
    template.setActionStrip(actions.build())
    return template.build()
  }

  private fun action(title: String, onClick: () -> Unit): Action =
    Action.Builder().setTitle(title).setOnClickListener { onClick() }.build()

  private fun iconAction(@DrawableRes resId: Int, onClick: () -> Unit): Action =
    Action.Builder().setIcon(carContext.carResourceIcon(resId)).setOnClickListener { onClick() }.build()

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
      step.type == "fork" && step.modifier.contains("left") -> Maneuver.TYPE_KEEP_LEFT
      step.type == "fork" && step.modifier.contains("right") -> Maneuver.TYPE_KEEP_RIGHT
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
