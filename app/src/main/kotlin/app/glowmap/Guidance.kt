package app.glowmap

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val EARTH_RADIUS = 6_371_000.0
private const val METERS_PER_MILE = 1609.344
private const val FEET_PER_METER = 3.28084

/** Where a position sits on a route: how far along it, and how far off to the side. */
data class RoutePosition(val along: Double, val offRoute: Double, val segment: Int)

/** Measures positions along a route in meters, on a flat projection around each segment. */
class RouteTrack(val route: Route) {

  private val points = route.points
  private val cumulative = DoubleArray(points.size)
  val length: Double

  /** How far along the route each step starts. */
  val stepStarts: DoubleArray

  init {
    for (i in 1 until points.size) {
      cumulative[i] = cumulative[i - 1] + distance(points[i - 1], points[i])
    }
    length = cumulative.lastOrNull() ?: 0.0
    // the steps' own lengths add up to the server's distance, scaled to the drawn line
    val scale = if (route.distance > 0) length / route.distance else 1.0
    var sum = 0.0
    stepStarts =
      DoubleArray(route.steps.size) { i ->
        val start = sum
        sum += route.steps[i].distance * scale
        start
      }
  }

  /** The nearest spot on the route, searched from [fromSegment] on so a loop doesn't send it back. */
  fun locate(lon: Double, lat: Double, fromSegment: Int = 0): RoutePosition {
    var best = RoutePosition(0.0, Double.MAX_VALUE, 0)
    val start = (fromSegment - 5).coerceAtLeast(0)
    for (i in start until points.size - 1) {
      val a = points[i]
      val b = points[i + 1]
      val kx = cos(Math.toRadians(lat)) * EARTH_RADIUS * Math.PI / 180
      val ky = EARTH_RADIUS * Math.PI / 180
      val ax = (a[0] - lon) * kx
      val ay = (a[1] - lat) * ky
      val bx = (b[0] - lon) * kx
      val by = (b[1] - lat) * ky
      val dx = bx - ax
      val dy = by - ay
      val len2 = dx * dx + dy * dy
      val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
      val off = hypot(ax + t * dx, ay + t * dy)
      if (off < best.offRoute) {
        best = RoutePosition(cumulative[i] + t * sqrt(len2), off, i)
      }
    }
    return best
  }

  /** The spot [along] meters down the route, as lon/lat. */
  fun pointAt(along: Double): DoubleArray {
    if (points.isEmpty()) return doubleArrayOf(0.0, 0.0)
    val d = along.coerceIn(0.0, length)
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
      val mid = (lo + hi) / 2
      if (cumulative[mid] <= d) lo = mid else hi = mid
    }
    val seg = cumulative[hi] - cumulative[lo]
    val t = if (seg > 0) (d - cumulative[lo]) / seg else 0.0
    val a = points[lo]
    val b = points[hi]
    return doubleArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
  }

  /** The route ahead of [along], for drawing what's left of it. */
  fun remainingPoints(position: RoutePosition, lon: Double, lat: Double): List<DoubleArray> =
    listOf(doubleArrayOf(lon, lat)) + points.drop(position.segment + 1)

  /** The direction of the route at [segment], in degrees clockwise from north. */
  fun bearingAt(segment: Int): Double {
    val i = segment.coerceIn(0, (points.size - 2).coerceAtLeast(0))
    if (points.size < 2) return 0.0
    val a = points[i]
    val b = points[i + 1]
    val x = (b[0] - a[0]) * cos(Math.toRadians(a[1]))
    val y = b[1] - a[1]
    return (Math.toDegrees(atan2(x, y)) + 360) % 360
  }
}

internal fun distance(a: DoubleArray, b: DoubleArray): Double {
  val lat1 = Math.toRadians(a[1])
  val lat2 = Math.toRadians(b[1])
  val dLat = lat2 - lat1
  val dLon = Math.toRadians(b[0] - a[0])
  val h =
    kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
      cos(lat1) * cos(lat2) * kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
  return 2 * EARTH_RADIUS * kotlin.math.asin(sqrt(h.coerceIn(0.0, 1.0)))
}

/** What to do at a step, in words. */
fun instruction(step: Step): String {
  val onto = if (step.name.isNotBlank()) " onto ${step.name}" else ""
  val side = if (step.modifier.contains("left")) "left" else "right"
  return when (step.type) {
    "depart" -> if (step.name.isNotBlank()) "Head out on ${step.name}" else "Head out"
    "arrive" -> "Arrive at your destination"
    "roundabout", "rotary", "roundabout turn" ->
      if (step.exit > 0) "At the roundabout, take exit ${step.exit}$onto" else "Enter the roundabout$onto"
    "merge" -> "Merge $side$onto"
    "on ramp" -> "Take the ramp on the $side$onto"
    "off ramp" -> "Take the exit on the $side$onto"
    "fork" -> "Keep $side at the fork$onto"
    else ->
      when (step.modifier) {
        "uturn" -> "Make a U-turn$onto"
        "straight" -> "Continue$onto"
        "slight left" -> "Bear left$onto"
        "slight right" -> "Bear right$onto"
        "sharp left" -> "Turn sharp left$onto"
        "sharp right" -> "Turn sharp right$onto"
        "left" -> "Turn left$onto"
        "right" -> "Turn right$onto"
        else -> "Continue$onto"
      }
  }
}

/** The angle of the turn arrow: 0 is straight ahead, negative turns left. */
fun turnAngle(step: Step): Float =
  when {
    step.type == "arrive" -> 0F
    step.modifier == "uturn" -> 180F
    step.modifier == "sharp left" -> -135F
    step.modifier == "left" -> -90F
    step.modifier == "slight left" -> -45F
    step.modifier == "slight right" -> 45F
    step.modifier == "right" -> 90F
    step.modifier == "sharp right" -> 135F
    else -> 0F
  }

/** A distance as people say it in the US: feet up close, miles further out. */
fun formatDistance(meters: Double): String {
  val miles = meters / METERS_PER_MILE
  return when {
    miles < 0.1 -> "${((meters * FEET_PER_METER) / 50).roundToInt().coerceAtLeast(1) * 50} ft"
    miles < 10 -> "${"%.1f".format(miles)} mi"
    else -> "${miles.roundToInt()} mi"
  }
}

fun spokenDistance(meters: Double): String {
  val miles = meters / METERS_PER_MILE
  return when {
    miles < 0.1 -> "${((meters * FEET_PER_METER) / 50).roundToInt().coerceAtLeast(1) * 50} feet"
    miles < 0.3 -> "a quarter mile"
    miles < 0.6 -> "half a mile"
    miles < 10 -> "${"%.1f".format(miles)} miles"
    else -> "${miles.roundToInt()} miles"
  }
}

fun formatDuration(seconds: Double): String {
  val minutes = (seconds / 60).roundToInt().coerceAtLeast(1)
  return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

/** The direction from [a] to [b], in degrees clockwise from north. */
fun bearingBetween(a: DoubleArray, b: DoubleArray): Double {
  val x = (b[0] - a[0]) * cos(Math.toRadians(a[1]))
  val y = b[1] - a[1]
  return (Math.toDegrees(atan2(x, y)) + 360) % 360
}
