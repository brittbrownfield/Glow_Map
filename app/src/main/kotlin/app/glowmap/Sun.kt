package app.glowmap

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

private const val MINUTE = 60_000L

/** Sunrise and sunset in epoch milliseconds, from the sunrise equation. Null on polar days and nights. */
internal fun sunTimes(nowMs: Long, lat: Double, lon: Double): Pair<Long, Long>? {
  val rad = Math.PI / 180
  val julianNow = nowMs / 86_400_000.0 + 2440587.5
  val n = floor(julianNow - 2451545.0 + 0.0008 + 0.5)
  val meanSolarTime = n - lon / 360
  val m = (357.5291 + 0.98560028 * meanSolarTime) % 360
  val c = 1.9148 * sin(m * rad) + 0.02 * sin(2 * m * rad) + 0.0003 * sin(3 * m * rad)
  val lambda = (m + c + 180 + 102.9372) % 360
  val transit = 2451545.0 + meanSolarTime + 0.0053 * sin(m * rad) - 0.0069 * sin(2 * lambda * rad)
  val declination = asin(sin(lambda * rad) * sin(23.4397 * rad))
  val cosHour =
    (sin(-0.833 * rad) - sin(lat * rad) * sin(declination)) / (cos(lat * rad) * cos(declination))
  if (cosHour < -1 || cosHour > 1) return null
  val hour = acos(cosHour) / rad
  fun toMs(julian: Double) = ((julian - 2440587.5) * 86_400_000).toLong()
  return toMs(transit - hour / 360) to toMs(transit + hour / 360)
}

/**
 * Day from 20 minutes after sunrise to half an hour before sunset, dusk around sunrise and
 * sunset, night otherwise. Without a location, the clock decides.
 */
internal fun themeFor(nowMs: Long, lat: Double?, lon: Double?): MapTheme {
  if (lat == null || lon == null) {
    val hour = java.time.LocalTime.now().hour
    return when (hour) {
      in 8..17 -> MapTheme.Day
      6, 7, 18, 19 -> MapTheme.Dusk
      else -> MapTheme.Night
    }
  }
  val (rise, set) =
    sunTimes(nowMs, lat, lon)
      ?: return if (lat * (java.time.LocalDate.now().monthValue - 6.5) < 0) MapTheme.Day else MapTheme.Night
  return when {
    nowMs in (rise + 20 * MINUTE)..(set - 30 * MINUTE) -> MapTheme.Day
    nowMs in (rise - 30 * MINUTE)..(rise + 20 * MINUTE) -> MapTheme.Dusk
    nowMs in (set - 30 * MINUTE)..(set + 30 * MINUTE) -> MapTheme.Dusk
    else -> MapTheme.Night
  }
}
