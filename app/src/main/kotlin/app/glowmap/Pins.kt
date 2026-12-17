package app.glowmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import org.maplibre.android.maps.Style

/** A kind of map pin: its image name, the place classes it covers, its icon and color. */
private class Pin(val id: String, val classes: List<String>, @DrawableRes val icon: Int, val color: Int)

private fun Long.argb() = toInt()

private val pins =
  listOf(
    Pin("pin-gas", listOf("fuel"), R.drawable.ic_local_gas_station, Category.Gas.color.argb()),
    Pin("pin-food", listOf("restaurant", "fast_food", "food_court", "ice_cream"), R.drawable.ic_restaurant, Category.Food.color.argb()),
    Pin("pin-coffee", listOf("cafe"), R.drawable.ic_local_cafe, Category.Coffee.color.argb()),
    Pin("pin-grocery", listOf("grocery"), R.drawable.ic_shopping_cart, Category.Grocery.color.argb()),
    Pin("pin-pharmacy", listOf("pharmacy"), R.drawable.ic_local_pharmacy, Category.Pharmacy.color.argb()),
    Pin("pin-parking", listOf("parking"), R.drawable.ic_local_parking, Category.Parking.color.argb()),
    Pin("pin-atm", listOf("atm", "bank"), R.drawable.ic_local_atm, Category.Atm.color.argb()),
    Pin("pin-shop", listOf("shop", "clothing_store", "department_store", "mall", "shoe"), R.drawable.ic_local_mall, 0xFFFF9AD5.argb()),
    Pin("pin-bar", listOf("bar", "beer", "alcohol_shop"), R.drawable.ic_local_bar, Category.Drinks.color.argb()),
    Pin("pin-hotel", listOf("lodging"), R.drawable.ic_hotel, 0xFF7CC8FF.argb()),
    Pin("pin-hospital", listOf("hospital", "doctors", "dentist"), R.drawable.ic_local_hospital, 0xFFFF6B6B.argb()),
    Pin("pin-school", listOf("school", "college"), R.drawable.ic_school, 0xFFFFE066.argb()),
    Pin("pin-fitness", listOf("fitness"), R.drawable.ic_fitness_center, 0xFF7CF29A.argb()),
    Pin("pin-movies", listOf("cinema", "theatre"), R.drawable.ic_local_movies, 0xFFFF8A5C.argb()),
    Pin("pin-garden", listOf("garden_centre", "florist"), R.drawable.ic_local_florist, 0xFF9BE37C.argb()),
  )

private val placePin = Pin("pin-place", emptyList(), R.drawable.ic_place, 0xFFD9D4EA.argb())

/** The pin image for a place of [kind], a plain one for kinds without their own. */
fun pinFor(kind: String): String =
  if (kind == "charging_station") "pin-ev" else pins.firstOrNull { kind in it.classes }?.id ?: placePin.id

private val chargingPin = Pin("pin-ev", emptyList(), R.drawable.ic_ev_station, Category.Charging.color.argb())

/** Places of other kinds get no pin, so the map shows only the useful ones. */
private const val NO_PIN = ""

/** The style expression that picks each place's pin image from its OpenMapTiles class. */
fun pinImageExpression(): String {
  val cases = pins.joinToString(",") { pin -> "${pin.classes.joinToString(",", "[", "]") { "\"$it\"" }},\"${pin.id}\"" }
  return """["case",["==",["get","subclass"],"charging_station"],"${chargingPin.id}",["match",["get","class"],$cases,"$NO_PIN"]]"""
}

/** A filter expression that is true for places that get a pin. */
fun pinFilter(): String {
  val classes = pins.flatMap { it.classes }.joinToString(",", "[", "]") { "\"$it\"" }
  return """["any",["match",["get","class"],$classes,true,false],["==",["get","subclass"],"charging_station"]]"""
}

private var cache: Map<String, Bitmap>? = null

/**
 * A speech-bubble pin: a pale tint of the kind's color, a dark outline and tail, and the icon in
 * the middle, like the place markers in a game map.
 */
private fun drawPin(context: Context, pin: Pin): Bitmap {
  val d = context.resources.displayMetrics.density
  val w = 34 * d
  val h = 42 * d
  val bitmap = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
  val canvas = Canvas(bitmap)
  val stroke = 2.2F * d
  val body = RectF(stroke, stroke, w - stroke, w - stroke)
  val radius = 10 * d
  val shape =
    Path().apply {
      addRoundRect(body, radius, radius, Path.Direction.CW)
      moveTo(w / 2 - 6 * d, body.bottom - 1)
      lineTo(w / 2, h - stroke)
      lineTo(w / 2 + 6 * d, body.bottom - 1)
      close()
    }
  val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  // the pale fill: the kind's color mixed with white
  val c = pin.color
  fun mix(channel: Int) = (channel * 0.45F + 255 * 0.55F).toInt()
  paint.color =
    android.graphics.Color.rgb(
      mix(android.graphics.Color.red(c)),
      mix(android.graphics.Color.green(c)),
      mix(android.graphics.Color.blue(c)),
    )
  paint.style = Paint.Style.FILL
  canvas.drawPath(shape, paint)
  paint.color = 0xFF14121F.toInt()
  paint.style = Paint.Style.STROKE
  paint.strokeWidth = stroke
  paint.strokeJoin = Paint.Join.ROUND
  canvas.drawPath(shape, paint)
  ContextCompat.getDrawable(context, pin.icon)?.mutate()?.let { icon ->
    val size = (19 * d).toInt()
    val left = ((w - size) / 2).toInt()
    val top = ((w - size) / 2).toInt()
    icon.setBounds(left, top, left + size, top + size)
    icon.setTint(0xFF14121F.toInt())
    icon.draw(canvas)
  }
  return bitmap
}

/** Adds every pin image to a map style before it loads. */
fun Style.Builder.withPins(context: Context): Style.Builder {
  val trouble = IncidentKind.entries.map { Pin(it.pin, emptyList(), it.icon, it.color.argb()) }
  val images = cache ?: (pins + chargingPin + placePin + trouble).associate { it.id to drawPin(context, it) }.also { cache = it }
  images.forEach { (id, bitmap) -> withImage(id, bitmap) }
  // a clear, invisible box the size of the destination marker and its distance
  val d = context.resources.displayMetrics.density
  withImage("dest-block", Bitmap.createBitmap((100 * d).toInt(), (96 * d).toInt(), Bitmap.Config.ARGB_8888))
  return this
}
