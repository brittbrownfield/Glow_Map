package app.glowmap

import androidx.annotation.DrawableRes
import kotlin.math.abs

/** How a destination is shown: as a mission, with a title, a joke and a badge. */
data class Mission(val title: String, val line: String, @DrawableRes val icon: Int, val color: Long)

const val MissionPink = 0xFFFF6FB5

@DrawableRes
fun Category.icon(): Int =
  when (this) {
    Category.Gas -> R.drawable.ic_local_gas_station
    Category.Charging -> R.drawable.ic_ev_station
    Category.Food -> R.drawable.ic_restaurant
    Category.Coffee -> R.drawable.ic_local_cafe
    Category.Grocery -> R.drawable.ic_shopping_cart
    Category.Pharmacy -> R.drawable.ic_local_pharmacy
    Category.Parking -> R.drawable.ic_local_parking
    Category.Atm -> R.drawable.ic_local_atm
  }

/** The category a place belongs to, from its kind or, failing that, its description. */
fun Place.category(): Category? {
  Category.entries.firstOrNull { it.name == kind }?.let { return it }
  val text = "$kind $detail".lowercase()
  return when {
    "fuel" in text || "gas station" in text -> Category.Gas
    "charging" in text -> Category.Charging
    "restaurant" in text || "fast food" in text || "fast_food" in text || "food court" in text -> Category.Food
    "cafe" in text || "coffee" in text -> Category.Coffee
    "supermarket" in text || "grocery" in text || "convenience" in text -> Category.Grocery
    "pharmacy" in text || "chemist" in text -> Category.Pharmacy
    "parking" in text -> Category.Parking
    "atm" in text || "bank" in text -> Category.Atm
    else -> null
  }
}

private val lines =
  mapOf(
    Category.Gas to
      listOf(
        "The tank is running on vibes. Fill it up before it notices.",
        "Fuel up. Snacks are optional but strongly recommended.",
        "Buy gas. Resist the gas station sushi.",
        "Top off the tank. Pretend you know what octane means.",
        "Refuel. Do not look directly at the total.",
        "Gas up. The car's been dropping hints all week.",
      ),
    Category.Charging to
      listOf(
        "Plug in, power up, pretend you're patient.",
        "Battery low. Morale lower. Find the plug.",
        "Charge the car. Scroll your phone. Repeat.",
        "Find a plug. Act like you've done this a thousand times.",
      ),
    Category.Food to
      listOf(
        "Secure the food. Nobody gets hangry on this crew.",
        "Acquire fries. This is not a drill.",
        "Order the usual. Act surprised when it's good.",
        "Intel says they have a combo meal. Move.",
        "Extra napkins. Trust me on this one.",
        "The drive-thru line is the real boss fight.",
      ),
    Category.Coffee to
      listOf(
        "Caffeine levels critical. Get there fast.",
        "Order something with too many words in it.",
        "Extract one coffee. Leave no witnesses to your order.",
        "Refuel the driver. The car can wait.",
        "Get caffeinated. Become unstoppable. Briefly.",
      ),
    Category.Grocery to
      listOf(
        "Get milk. Come back with 40 things that aren't milk.",
        "Raid the snack aisle. Stay on budget. Good luck.",
        "Pick up the list. Forget the one thing you came for.",
        "Never shop hungry. Too late? Proceed anyway.",
      ),
    Category.Pharmacy to
      listOf(
        "Pick up the prescription. Avoid the candy aisle. You will fail.",
        "Collect the package at the counter. Smile politely.",
        "Grab the essentials. Ignore the seasonal aisle's siren call.",
      ),
    Category.Parking to
      listOf(
        "Find a spot. Parallel park like everyone's watching. They are.",
        "Stash the ride. Remember where you left it this time.",
        "Claim a spot. Defend it with your life.",
      ),
    Category.Atm to
      listOf(
        "Make a withdrawal. The boring, legal way.",
        "Grab cash. Don't look at the balance.",
        "Acquire funds. Walk away casually.",
      ),
  )

private val anywhere =
  listOf(
    "Get there in one piece. No side quests.",
    "Act natural. Use your blinker.",
    "Obey traffic laws. This isn't that kind of game.",
    "Arrive on time. Fashionably late is still late.",
    "Keep it under the limit. The crew is counting on you.",
    "Stay frosty. Check your mirrors.",
    "Stick to the plan. Snacks are part of the plan.",
    "The destination is marked. Make it look easy.",
  )

/**
 * One line from [options]. It changes every 20 minutes, so the same place gets fresh banter on
 * another trip, while the card and the map agree in the moment.
 */
private fun pick(options: List<String>, seed: String): String {
  val window = System.currentTimeMillis() / (20 * 60_000)
  return options[abs((seed + window).hashCode()) % options.size]
}

/** The mission for heading to [place]; Home and Work get their own. */
fun missionFor(place: Place, favorites: Map<Favorite, Place>): Mission {
  val saved =
    favorites.entries.firstOrNull { (_, it) ->
      distance(doubleArrayOf(it.lon, it.lat), doubleArrayOf(place.lon, place.lat)) < 30
    }?.key
  return when (saved) {
    Favorite.Home ->
      Mission(
        "Head Home",
        pick(listOf("Return to the safehouse. Lay low.", "Get home. Pants optional on arrival.", "Back to base. The couch awaits."), place.name),
        R.drawable.ic_home,
        0xFF4FD1FF,
      )
    Favorite.Work ->
      Mission(
        "Head to Work",
        pick(listOf("Clock in. Look busy. Repeat.", "Report to HQ. Coffee first, questions later.", "Infiltrate the office. Blend in at the meeting."), place.name),
        R.drawable.ic_work,
        0xFFFFB347,
      )
    null -> {
      val kind = place.category()
      Mission(
        "Head to ${place.name}",
        pick(kind?.let { lines[it] } ?: anywhere, place.name),
        kind?.icon() ?: R.drawable.ic_flag,
        kind?.color ?: MissionPink,
      )
    }
  }
}
