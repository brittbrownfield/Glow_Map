package app.glowmap

import androidx.annotation.DrawableRes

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
    Category.Drinks -> R.drawable.ic_local_bar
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
    // before groceries: the map files liquor stores next to them
    "alcohol" in text || "liquor" in text || "wine" in text || "spirits" in text -> Category.Drinks
    "supermarket" in text || "grocery" in text || "convenience" in text -> Category.Grocery
    "pharmacy" in text || "chemist" in text -> Category.Pharmacy
    "parking" in text -> Category.Parking
    // whole words only: "atm" hides inside words like "treatment"
    Regex("\\b(atm|bank)\\b").containsMatchIn(text) -> Category.Atm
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
        "Order with confidence. Never admit you meant to get the other thing.",
        "Bring back snacks for the crew. Or don't. They'll never know.",
        "Calories don't count on missions. Everyone knows this.",
        "Check the bag before you leave. Every. Single. Time.",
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
    Category.Drinks to
      listOf(
        "Pick up the good stuff for later. Later, as in parked at home.",
        "Grab a bottle for tonight. Let the cashier admire your taste.",
        "Restock the bar. Bonus points for the fancy label.",
        "Acquire refreshments. Celebrate once you're home safe.",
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
    "Nobody's chasing you. Drive like it.",
    "Windows down. Volume reasonable. Go.",
    "Arrive alive. Bonus points for good parking.",
    "No detours. Okay, one detour.",
    "The mission is simple: get there, look cool doing it.",
    "Take the scenic route. Kidding. Take the fast one.",
  )

/** Kinds of places outside the menu's categories, each with its own badge and lines. */
private class Theme(val words: List<String>, @DrawableRes val icon: Int, val color: Long, val lines: List<String>)

private val themes =
  listOf(
    Theme(
      listOf("salon", "spa", "nails", "nail", "brows", "brow", "lash", "lashes", "barber", "barbershop", "skin", "beauty", "hair", "massage", "wax", "tanning", "cosmetics"),
      R.drawable.ic_palette,
      0xFFFFA8D9,
      listOf(
        "Glow-up mission. Leave looking like a main character.",
        "Get pampered. You earned it. Probably.",
        "New look incoming. Nobody will recognize you.",
        "Get fresh. Strut back to the car.",
        "Upgrade the look. Act like it was always like this.",
      ),
    ),
    Theme(
      listOf("lodging", "hotel", "motel", "inn", "suites", "resort", "hostel"),
      R.drawable.ic_hotel,
      0xFF7CC8FF,
      listOf(
        "Check in. Take the tiny shampoo. Leave no trace.",
        "Secure the safehouse for the night. Ask for late checkout.",
        "Check in like you belong here. Because you do.",
        "Find the room. Skip the minibar. Regret nothing.",
        "Reach the hotel. That bed has never been made this tight.",
      ),
    ),
    Theme(
      listOf("fitness", "gym", "crossfit", "yoga", "pilates", "boxing", "athletic", "sports"),
      R.drawable.ic_fitness_center,
      0xFF7CF29A,
      listOf(
        "Hit the gym. Skip leg day at your own risk.",
        "Get in. Lift heavy things. Take a selfie.",
        "Report for training. The treadmill awaits.",
        "Get swole. Or at least get there.",
      ),
    ),
    Theme(
      listOf("hospital", "doctor", "doctors", "dentist", "dental", "clinic", "medical", "urgent care", "health", "orthodontics", "pediatrics", "vet", "veterinary", "animal hospital"),
      R.drawable.ic_local_hospital,
      0xFFFF6B6B,
      listOf(
        "Make the appointment. Sign the clipboard. Wait forever.",
        "Get checked out. Pretend you floss.",
        "Arrive early. The paperwork is a boss fight.",
        "Doctor's orders: drive safe, no extra visits today.",
      ),
    ),
    Theme(
      listOf("school", "college", "university", "academy", "elementary", "high school", "middle school", "campus", "daycare"),
      R.drawable.ic_school,
      0xFFFFE066,
      listOf(
        "Pickup run. The line is long. The snacks are ready.",
        "Report to campus. Find parking. Good luck.",
        "Drop off. Wave. Escape before the bell.",
      ),
    ),
    Theme(
      listOf("bar", "pub", "brewery", "taproom", "tavern", "saloon", "winery", "beer"),
      R.drawable.ic_local_bar,
      0xFFB48CFF,
      listOf(
        "Meet the crew. Pick a designated driver first.",
        "Order one drink. Tell everyone it was one drink.",
        "Head to the bar. Plan the ride home before you go.",
      ),
    ),
    Theme(
      listOf("cinema", "theatre", "theater", "movies", "cinemark", "imax"),
      R.drawable.ic_local_movies,
      0xFFFF8A5C,
      listOf(
        "Catch the show. Silence your phone. Unwrap snacks loudly.",
        "Get there before the trailers. Or right after. Same thing.",
        "Secure the good seats. Defend the armrest.",
      ),
    ),
    Theme(
      listOf("park", "garden", "trail", "trails", "playground", "nature", "preserve", "lake", "garden_centre", "florist"),
      R.drawable.ic_local_florist,
      0xFF9BE37C,
      listOf(
        "Touch grass. Literally.",
        "Head outdoors. Remember sunscreen this time.",
        "Fresh air run. Leave the phone in the car. You won't.",
      ),
    ),
    Theme(
      listOf("auto repair", "car wash", "tire", "tires", "mechanic", "automotive", "oil change", "collision", "body shop", "dealership", "motors"),
      R.drawable.ic_construction,
      0xFFFFB347,
      listOf(
        "Drop the car off. Nod like you understand the mechanic.",
        "Fix the ride. Mention the noise you've been ignoring.",
        "Get the car looked at. Brace your wallet.",
      ),
    ),
    Theme(
      listOf("shop", "store", "mall", "boutique", "outlet", "market", "department_store", "clothing_store", "shoe", "costco", "target", "walmart"),
      R.drawable.ic_local_mall,
      0xFFFF9AD5,
      listOf(
        "Retail run. Walk in for one thing. You know how this ends.",
        "Acquire the goods. Keep the receipt.",
        "Stick to the list. (You won't.)",
        "Find the item. Ignore everything on sale. Impossible.",
      ),
    ),
    Theme(
      listOf("law", "attorney", "attorneys", "lawyer", "legal", "office", "offices", "insurance", "realty", "real estate", "accounting", "cpa", "consulting", "financial", "bank"),
      R.drawable.ic_work,
      0xFFC9B6FF,
      listOf(
        "Handle business. Look professional. Breathe.",
        "Report to the meeting. Bring a pen you won't lose.",
        "Paperwork mission. Bring ID. Bring patience.",
        "Get in, sign things, get out.",
      ),
    ),
  )

/** The theme a place fits by its kind, description or name, matched as whole words. */
private fun Place.theme(): Theme? {
  val words = " " + "$kind $detail $name".lowercase().replace(Regex("[^a-z0-9_]+"), " ") + " "
  return themes.firstOrNull { theme -> theme.words.any { " $it " in words } }
}

// the line each place got, so the card and the mission screen agree; refreshed every 20 minutes
private val chosen = HashMap<String, String>()

// lines used lately, per kind, so neighbors don't repeat each other
private val lately = HashMap<Int, ArrayDeque<String>>()

/** A line from [options] that hasn't been used lately, kept for this place for a while. */
private fun pick(options: List<String>, place: Place): String {
  val window = System.currentTimeMillis() / (20 * 60_000)
  val key = "${place.name}|${"%.4f".format(place.lat)}|${"%.4f".format(place.lon)}|$window"
  return chosen.getOrPut(key) {
    val used = lately.getOrPut(options.hashCode()) { ArrayDeque() }
    val line = options.filterNot { it in used }.ifEmpty { options }.random()
    used.addLast(line)
    // remember all but one, so every line gets a turn before any comes back
    while (used.size >= options.size) used.removeFirst()
    line
  }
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
        pick(listOf("Return to the safehouse. Lay low.", "Get home. Pants optional on arrival.", "Back to base. The couch awaits."), place),
        R.drawable.ic_home,
        0xFF4FD1FF,
      )
    Favorite.Work ->
      Mission(
        "Head to Work",
        pick(listOf("Clock in. Look busy. Repeat.", "Report to HQ. Coffee first, questions later.", "Infiltrate the office. Blend in at the meeting."), place),
        R.drawable.ic_work,
        0xFFFFB347,
      )
    null -> {
      val kind = place.category()
      val theme = if (kind == null) place.theme() else null
      Mission(
        "Head to ${place.name}",
        pick(kind?.let { lines[it] } ?: theme?.lines ?: anywhere, place),
        kind?.icon() ?: theme?.icon ?: R.drawable.ic_flag,
        kind?.color ?: theme?.color ?: MissionPink,
      )
    }
  }
}
