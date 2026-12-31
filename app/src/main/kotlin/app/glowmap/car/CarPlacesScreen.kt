package app.glowmap.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.compose.runtime.snapshotFlow
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import app.glowmap.AppState
import app.glowmap.Category
import app.glowmap.Place
import app.glowmap.R
import app.glowmap.SideStatus
import app.glowmap.category
import app.glowmap.distance
import app.glowmap.formatDistance
import app.glowmap.icon
import app.glowmap.missionPlaceName
import kotlinx.coroutines.launch

/** Respects Android Auto's per-head-unit list cap (6 while driving, up to 12 parked). */
internal fun CarContext.carListLimit(): Int =
  if (carAppApiLevel >= 2) {
    runCatching {
      getCarService(ConstraintManager::class.java)
        .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    }.getOrDefault(6).coerceIn(4, 12)
  } else {
    6
  }

internal fun CarContext.carResourceIcon(@DrawableRes resId: Int): CarIcon =
  CarIcon.Builder(IconCompat.createWithResource(this, resId)).build()

internal fun AppState.carPlaceDetail(place: Place): String {
  val away =
    location?.let {
      formatDistance(distance(doubleArrayOf(it.longitude, it.latitude), doubleArrayOf(place.lon, place.lat)))
    }
  return listOfNotNull(away, place.detail.ifBlank { null }).joinToString(" · ")
}

/**
 * Android Auto menu for Side Missions, Recent trips, and quick Nearby stops (Gas, EV, Coffee, Food).
 */
class CarPlacesScreen(carContext: CarContext, private val state: AppState) : Screen(carContext) {

  init {
    state.checkDispatch()
    lifecycleScope.launch {
      snapshotFlow { Triple(state.sideMissions, state.recents, state.location) }
        .collect { invalidate() }
    }
  }

  override fun onGetTemplate(): Template {
    val template =
      ListTemplate.Builder()
        .setTitle("Places & Missions")
        .setHeaderAction(Action.BACK)
        .setActionStrip(
          ActionStrip.Builder()
            .addAction(
              Action.Builder()
                .setTitle("Search")
                .setOnClickListener { screenManager.push(CarSearchScreen(carContext, state)) }
                .build()
            )
            .build()
        )

    var budget = carContext.carListLimit()
    var sections = 0

    // 1. Open Side Missions sent from home
    val openMissions = state.sideMissions.filter { it.status != SideStatus.Done }.take(minOf(2, budget))
    if (openMissions.isNotEmpty()) {
      val list = ItemList.Builder()
      openMissions.forEach { mission ->
        val subtitle =
          listOfNotNull(
            if (mission.status == SideStatus.On) "On it" else null,
            mission.from.ifBlank { "Home base" },
            mission.due.ifBlank { null },
          ).joinToString(" · ")
        val row =
          Row.Builder()
            .setTitle(mission.text)
            .setImage(carContext.carResourceIcon(mission.kind?.icon() ?: R.drawable.ic_flag))
            .apply { if (subtitle.isNotBlank()) addText(subtitle) }
            .setOnClickListener {
              state.setSideStatus(mission.id, SideStatus.On)
              val named = missionPlaceName(mission.text)
              val kind = mission.kind
              if (named == null && kind != null) {
                screenManager.push(CarNearbyScreen(carContext, state, kind))
              } else {
                screenManager.push(CarSearchScreen(carContext, state, initialQuery = named ?: mission.text))
              }
            }
            .build()
        list.addItem(row)
      }
      template.addSectionedList(SectionedItemList.create(list.build(), "Side missions"))
      budget -= openMissions.size
      sections++
    }

    // 2. Recent destinations
    val recentCap = if (budget > 4) 3 else 2
    val recents = state.recents.take(minOf(recentCap, budget))
    if (recents.isNotEmpty()) {
      val list = ItemList.Builder()
      recents.forEach { place ->
        val detail = state.carPlaceDetail(place)
        val row =
          Row.Builder()
            .setTitle(place.name)
            .setImage(carContext.carResourceIcon(place.category()?.icon() ?: R.drawable.ic_history))
            .apply { if (detail.isNotBlank()) addText(detail) }
            .setOnClickListener {
              state.navigateTo(place)
              screenManager.popToRoot()
            }
            .build()
        list.addItem(row)
      }
      template.addSectionedList(SectionedItemList.create(list.build(), "Recent"))
      budget -= recents.size
      sections++
    }

    // 3. Quick nearby categories with remaining list budget
    val quickCategories =
      listOf(Category.Gas, Category.Charging, Category.Coffee, Category.Food, Category.Grocery).take(budget)
    if (quickCategories.isNotEmpty()) {
      val list = ItemList.Builder()
      quickCategories.forEach { kind ->
        list.addItem(
          Row.Builder()
            .setTitle(kind.label)
            .setImage(carContext.carResourceIcon(kind.icon()))
            .setBrowsable(true)
            .setOnClickListener { screenManager.push(CarNearbyScreen(carContext, state, kind)) }
            .build()
        )
      }
      template.addSectionedList(SectionedItemList.create(list.build(), "Nearby"))
      sections++
    }

    if (sections == 0) {
      template.setSingleList(ItemList.Builder().setNoItemsMessage("No saved places yet").build())
    }
    return template.build()
  }
}

/** Shows the nearest places for a chosen category on Android Auto. */
class CarNearbyScreen(
  carContext: CarContext,
  private val state: AppState,
  private val category: Category,
) : Screen(carContext) {

  init {
    state.searchNearby(category)
    lifecycleScope.launch {
      snapshotFlow { listOf(state.category, state.results, state.searching, state.nearbyError) }
        .collect { invalidate() }
    }
  }

  override fun onGetTemplate(): Template {
    val template = ListTemplate.Builder().setTitle(category.label).setHeaderAction(Action.BACK)
    val matches = if (state.category == category) state.results else emptyList()
    if (state.category != category || (state.searching && matches.isEmpty())) {
      return template.setLoading(true).build()
    }
    val list = ItemList.Builder().setNoItemsMessage(state.nearbyError ?: "Nothing found nearby")
    matches.take(carContext.carListLimit()).forEach { place ->
      val detail = state.carPlaceDetail(place)
      list.addItem(
        Row.Builder()
          .setTitle(place.name)
          .setImage(carContext.carResourceIcon(category.icon()))
          .apply { if (detail.isNotBlank()) addText(detail) }
          .setOnClickListener {
            state.navigateTo(place)
            screenManager.popToRoot()
          }
          .build()
      )
    }
    return template.setSingleList(list.build()).build()
  }
}
