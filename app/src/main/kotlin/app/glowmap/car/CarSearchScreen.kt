package app.glowmap.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import app.glowmap.AppState
import app.glowmap.Place
import app.glowmap.R
import app.glowmap.category
import app.glowmap.icon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Android Auto search screen using Glow Map's parallel place/address search. */
class CarSearchScreen(
  carContext: CarContext,
  private val state: AppState,
  private val initialQuery: String = "",
) : Screen(carContext) {

  private var query = initialQuery.trim()
  private var results: List<Place> = emptyList()
  private var loading = false
  private var searched = false
  private var searchJob: Job? = null

  private val callback =
    object : SearchTemplate.SearchCallback {
      override fun onSearchTextChanged(searchText: String) {
        val text = searchText.trim()
        if (text == query) return
        query = text
        searchJob?.cancel()
        if (text.length < 3) {
          val hadState = results.isNotEmpty() || loading || searched
          results = emptyList()
          loading = false
          searched = false
          if (hadState) invalidate()
          return
        }
        // debounce typing to stay well within Android Auto's template refresh quota
        searchJob = lifecycleScope.launch {
          delay(500)
          performSearch(text)
        }
      }

      override fun onSearchSubmitted(searchText: String) {
        val text = searchText.trim()
        query = text
        searchJob?.cancel()
        if (text.isEmpty()) return
        searchJob = lifecycleScope.launch { performSearch(text) }
      }
    }

  init {
    if (query.isNotEmpty()) {
      searchJob = lifecycleScope.launch { performSearch(query) }
    }
  }

  private suspend fun performSearch(text: String) {
    loading = true
    invalidate()
    try {
      results = state.findPlaces(text)
      searched = true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      results = emptyList()
      searched = true
    } finally {
      loading = false
      invalidate()
    }
  }

  override fun onGetTemplate(): Template {
    val builder =
      SearchTemplate.Builder(callback)
        .setHeaderAction(Action.BACK)
        .setSearchHint("Search places or addresses")
        .setShowKeyboardByDefault(initialQuery.isBlank())
    if (initialQuery.isNotBlank()) builder.setInitialSearchText(initialQuery)
    if (loading) {
      return builder.setLoading(true).build()
    }
    val list =
      ItemList.Builder()
        .setNoItemsMessage(
          if (searched) "No matches for \"$query\"" else "Type or speak a place or address"
        )
    results.take(carContext.carListLimit()).forEach { place ->
      val detail = state.carPlaceDetail(place)
      list.addItem(
        Row.Builder()
          .setTitle(place.name)
          .setImage(carContext.carResourceIcon(place.category()?.icon() ?: R.drawable.ic_place))
          .apply { if (detail.isNotBlank()) addText(detail) }
          .setOnClickListener {
            state.navigateTo(place)
            screenManager.popToRoot()
          }
          .build()
      )
    }
    return builder.setItemList(list.build()).build()
  }
}
