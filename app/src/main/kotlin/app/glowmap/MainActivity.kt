package app.glowmap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap

private val Glass = Color(0xC40E101E)
private val GlassEdge = Color.White.copy(alpha = 0.2F)
private val Pink = Color(0xFFFF3FD0)
private val Mute = Color(0xFFB9B4CF)

class MainActivity : ComponentActivity() {

  private lateinit var state: AppState

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    MapLibre.getInstance(this)
    state = Glow.state(this)
    setContent {
      MaterialTheme(colorScheme = darkColorScheme(primary = Pink)) { GlowApp(state) }
    }
  }

}

private fun Modifier.glass(shape: RoundedCornerShape = RoundedCornerShape(22.dp)) =
  clip(shape).background(Glass).border(1.dp, GlassEdge, shape)

@Composable
fun GlowApp(state: AppState) {
  val context = LocalView.current.context
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var map by remember { mutableStateOf<MapLibreMap?>(null) }
  var bearing by remember { mutableDoubleStateOf(0.0) }
  var menuOpen by remember { mutableStateOf(false) }

  DisposableEffect(lifecycle) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> state.setSurfaceActive("phone", true)
        Lifecycle.Event.ON_STOP -> state.setSurfaceActive("phone", false)
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
      state.setSurfaceActive("phone", false)
    }
  }

  val permissions =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
      if (granted.values.any { it }) state.startLocation()
      else state.message = "Glow Map needs your location to guide you"
    }
  LaunchedEffect(Unit) {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
    if (fine == PackageManager.PERMISSION_GRANTED) state.startLocation()
    else
      permissions.launch(
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
      )
  }

  val view = LocalView.current
  DisposableEffect(state.navigating) {
    view.keepScreenOn = state.navigating
    onDispose { view.keepScreenOn = false }
  }

  LaunchedEffect(state.message) {
    if (state.message != null) {
      delay(4000)
      state.message = null
    }
  }

  Box(Modifier.fillMaxSize().background(Color(0xFF05060D))) {
    GlowMapLayer(state, onMap = { map = it }, onBearing = { bearing = it }, modifier = Modifier.fillMaxSize())
    // a soft dark edge, like the concept art
    Box(
      Modifier.fillMaxSize().drawBehind {
        drawRect(
          Brush.radialGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.4F)),
            center = Offset(size.width / 2, size.height * 0.6F),
            radius = size.maxDimension * 0.8F,
          )
        )
      }
    )
    HorizonGlow(state.theme, driving = state.navigating, modifier = Modifier.fillMaxWidth().height(220.dp))

    Column(
      Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      val guidance = state.guidance
      val top: Any =
        when {
          state.navigating && guidance != null -> guidance
          state.route == null && state.destination == null -> TopSlot.Search
          else -> TopSlot.Menu
        }
      // cards drop in from the top edge and fade away, instead of popping
      AnimatedContent(
        top,
        contentKey = { if (it is Guidance) "turn" else it },
        transitionSpec = {
          (slideInVertically(spring(dampingRatio = 0.8F, stiffness = Spring.StiffnessMediumLow)) { -it / 2 } + fadeIn(tween(220)))
            .togetherWith(fadeOut(tween(140)))
            .using(SizeTransform(clip = false))
        },
        label = "top",
      ) { slot ->
        when (slot) {
          is Guidance -> TurnCard(slot)
          TopSlot.Search -> SearchPanel(state) { menuOpen = true }
          else -> MenuButton(alert = state.sideMissions.any { it.status == SideStatus.New }) { menuOpen = true }
        }
      }
    }

    Column(
      Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        // the map keeps routes clear of everything down here
        .onGloballyPositioned { box ->
          state.overlayBottomPx = (box.findRootCoordinates().size.height - box.positionInRoot().y).toInt()
        }
        .navigationBarsPadding().imePadding()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Compass(bearing) { map?.easeCamera(CameraUpdateFactory.bearingTo(0.0), 600) }
        state.speedMph?.let {
          Spacer(Modifier.width(12.dp))
          Speedometer(it, limit = state.speedLimit)
        }
        state.speedLimit?.let {
          Spacer(Modifier.width(10.dp))
          SpeedLimitSign(it)
        }
        Spacer(Modifier.weight(1F))
        AnimatedVisibility(
          !state.following && state.location != null,
          enter = scaleIn(spring(dampingRatio = 0.6F)) + fadeIn(),
          exit = scaleOut(tween(150)) + fadeOut(tween(150)),
        ) {
          GlassButton("Recenter") { state.following = true }
        }
        if (state.navigating) {
          Spacer(Modifier.width(10.dp))
          Box(
            Modifier.size(52.dp).pressClick(CircleShape) { state.toggleMute() }.glass(RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              painterResource(if (state.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up),
              contentDescription = if (state.muted) "Turn voice on" else "Mute voice",
              tint = if (state.muted) Color(0xFFFF4D6D) else Color.White,
              modifier = Modifier.size(26.dp),
            )
          }
        }
      }
      AnimatedContent(
        state.message,
        contentKey = { it != null },
        transitionSpec = {
          (slideInVertically { it / 2 } + fadeIn()).togetherWith(fadeOut(tween(200))).using(SizeTransform(clip = false))
        },
        label = "message",
      ) { text ->
        if (text != null) Text(text, color = Color.White, modifier = Modifier.glass().padding(14.dp))
      }
      val guidance = state.guidance
      val candidate = state.pickCandidate
      val picking = state.picking
      val destination = state.destination
      val bottom: Any =
        when {
          candidate != null && picking != null -> picking to candidate
          state.navigating && guidance != null -> guidance
          destination != null && !state.navigating -> PreviewSlot(destination, state.route)
          else -> Unit
        }
      // the mission card and trip bar rise up from the bottom edge, and sink back down
      AnimatedContent(
        bottom,
        contentKey = {
          when (it) {
            is Pair<*, *> -> "confirm"
            is Guidance -> "trip"
            is PreviewSlot -> it.place
            else -> "none"
          }
        },
        transitionSpec = {
          (slideInVertically(spring(dampingRatio = 0.78F, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(tween(200)))
            .togetherWith(slideOutVertically(tween(200)) { it } + fadeOut(tween(160)))
            .using(SizeTransform(clip = false))
        },
        label = "bottom",
      ) { slot ->
        when (slot) {
          is Pair<*, *> -> ConfirmFavoriteCard(slot.first as Favorite, slot.second as Place, state)
          is Guidance -> TripBar(slot, state.route, state.trafficError, onEnd = state::stop)
          is PreviewSlot -> PreviewCard(state, slot, onStart = state::start, onCancel = state::cancelPreview)
          else -> Box(Modifier.fillMaxWidth())
        }
      }
    }

    SideMenu(state, open = menuOpen, onClose = { menuOpen = false })
    state.arrival?.let { done -> ArrivalScreen(done) { state.arrival = null } }
  }
}

private enum class TopSlot { Search, Menu }

/** What the mission card shows, kept whole so it can slide away with its last route. */
private data class PreviewSlot(val place: Place, val route: Route?)

/** The end of a trip, game style: a big neon stamp with how long and how far. Tap to close. */
@Composable
private fun ArrivalScreen(done: Arrival, onClose: () -> Unit) {
  val shown = remember(done) { Animatable(0F) }
  LaunchedEffect(done) {
    shown.animateTo(1F, tween(550, easing = FastOutSlowInEasing))
    delay(9000)
    onClose()
  }
  val glow = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Pink, Offset.Zero, 36F))
  Box(
    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6F * shown.value)).clickable(onClick = onClose),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      Modifier.padding(24.dp).graphicsLayer {
        val v = shown.value
        scaleX = 1.35F - 0.35F * v
        scaleY = 1.35F - 0.35F * v
        alpha = v
      },
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text("MISSION", color = Color.White, fontFamily = Bebas, fontSize = 76.sp, lineHeight = 70.sp, style = glow)
      Text("COMPLETE", color = Color.White, fontFamily = Bebas, fontSize = 76.sp, lineHeight = 70.sp, style = glow)
      Box(Modifier.padding(vertical = 12.dp).width(220.dp).height(3.dp).background(Pink))
      Text(
        done.mission.title.uppercase(),
        color = Color.White,
        fontFamily = Bebas,
        fontSize = 26.sp,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(18.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
        val minutes = (done.seconds / 60).toInt()
        val time = if (minutes < 60) "${minutes.coerceAtLeast(1)} MIN" else "${minutes / 60} H ${minutes % 60} MIN"
        ArrivalStat("Time", time)
        ArrivalStat("Distance", formatDistance(done.meters).uppercase())
        val clock = java.time.Instant.ofEpochMilli(done.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        ArrivalStat("Arrived", clock.format(DateTimeFormatter.ofPattern("h:mm a")))
      }
      Spacer(Modifier.height(26.dp))
      Text("Tap to continue", color = Mute, fontSize = 14.sp)
    }
  }
}

@Composable
private fun ArrivalStat(label: String, value: String) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(label.uppercase(), color = Mute, fontFamily = Bebas, fontSize = 16.sp)
    Text(value, color = Color.White, fontFamily = Bebas, fontSize = 28.sp)
  }
}

@Composable
private fun SearchPanel(state: AppState, onMenu: () -> Unit) {
  val focus = LocalFocusManager.current
  // nearby lists from the menu stay in the menu; up here only what was typed shows
  val showing = state.resultsOpen && state.category == null && state.query.isNotBlank()
  BackHandler(enabled = showing && (state.results.isNotEmpty() || state.noResults)) { state.closeResults() }
  LaunchedEffect(state.resultsOpen) { if (!state.resultsOpen) focus.clearFocus() }
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    state.picking?.let { kind ->
      Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(Color(0xF01C2030))
          .drawBehind { drawRect(Pink, size = androidx.compose.ui.geometry.Size(4.dp.toPx(), size.height)) }
          .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(Modifier.weight(1F)) {
          Text("CHOOSING YOUR ${kind.label.uppercase()}", color = Color.White, fontFamily = Bebas, fontSize = 22.sp)
          Text("Search below, or tap a place on the map", color = Mute, fontSize = 13.sp)
        }
        Text(
          "CANCEL",
          color = Pink,
          fontFamily = Bebas,
          fontSize = 20.sp,
          modifier = Modifier.clickable { state.cancelPicking() }.padding(10.dp),
        )
      }
    }
    TextField(
      value = state.query,
      onValueChange = { state.onQueryChange(it) },
      modifier = Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)),
      placeholder = { Text(state.picking?.let { "Search for your ${it.label.lowercase()}…" } ?: "Where to?", color = Mute) },
      leadingIcon = {
        MenuGlyph(
          Modifier.clickable {
              focus.clearFocus()
              onMenu()
            }
            .padding(12.dp)
            .size(22.dp)
            .alertDot(state.sideMissions.any { it.status == SideStatus.New })
        )
      },
      singleLine = true,
      trailingIcon = {
        when {
          state.searching -> CircularProgressIndicator(Modifier.size(22.dp), color = Pink, strokeWidth = 2.dp)
          state.query.isNotEmpty() || state.results.isNotEmpty() ->
            Text("✕", color = Mute, fontSize = 18.sp, modifier = Modifier.clickable {
              focus.clearFocus()
              state.clearSearch()
            }.padding(12.dp))
          else -> Unit
        }
      },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = {
        state.search()
        focus.clearFocus()
      }),
      colors =
        TextFieldDefaults.colors(
          focusedContainerColor = Color.Transparent,
          unfocusedContainerColor = Color.Transparent,
          focusedIndicatorColor = Color.Transparent,
          unfocusedIndicatorColor = Color.Transparent,
          focusedTextColor = Color.White,
          unfocusedTextColor = Color.White,
          cursorColor = Pink,
        ),
    )
    val note = state.addressNote
    if (note != null && state.query.isNotBlank() && !state.searching) {
      Text(note, color = Color.White, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().glass().padding(14.dp))
    }
    if (showing && state.noResults && !state.searching) {
      Text(
        "No places match \"${state.query.trim()}\". Try the name only, like \"Grapevine Mills\", or a full address with the house number.",
        color = Color.White,
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth().glass().padding(16.dp),
      )
    }
    // the list drops open under the bar and folds back up, rows cascading in
    AnimatedVisibility(
      showing && state.results.isNotEmpty(),
      enter = expandVertically(spring(dampingRatio = 0.85F, stiffness = Spring.StiffnessMediumLow), expandFrom = Alignment.Top) + fadeIn(),
      exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top) + fadeOut(tween(180)),
    ) {
      val results = state.results
      LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(RoundedCornerShape(22.dp))
          .background(Color(0xF20E101E)).border(1.dp, GlassEdge, RoundedCornerShape(22.dp))
      ) {
        itemsIndexed(results) { i, place ->
          val here = state.location
          Row(
            Modifier.fillMaxWidth().staggerIn(i, results).clickable {
                focus.clearFocus()
                state.preview(place)
              }
              .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(Modifier.weight(1F)) {
              Text(place.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
              if (place.detail.isNotBlank()) {
                Text(place.detail, color = Mute, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
            if (here != null) {
              Text(
                formatDistance(distance(doubleArrayOf(here.longitude, here.latitude), doubleArrayOf(place.lon, place.lat))),
                color = Mute,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 12.dp),
              )
            }
          }
        }
      }
    }
  }
}

/** Theme-matched atmospheric horizon mist over the top of the tilted driving map. */
@Composable
private fun HorizonGlow(theme: MapTheme, driving: Boolean, modifier: Modifier = Modifier) {
  val topColor by animateColorAsState(
    when (theme) {
      MapTheme.Night -> Color(0xFF070A1F)
      MapTheme.Dusk -> Color(0xFF281733)
      MapTheme.Day -> Color(0xFF6BAEE0)
    },
    tween(700),
    label = "horizonTop",
  )
  val midColor by animateColorAsState(
    when (theme) {
      MapTheme.Night -> Color(0xFF3E146B)
      MapTheme.Dusk -> Color(0xFFC25E44)
      MapTheme.Day -> Color(0xFFC6DFEF)
    },
    tween(700),
    label = "horizonMid",
  )
  val strength by animateFloatAsState(if (driving) 1F else 0.3F, tween(700), label = "horizonAlpha")
  Box(
    modifier.drawBehind {
      drawRect(
        Brush.verticalGradient(
          0.0F to topColor.copy(alpha = 0.88F * strength),
          0.38F to midColor.copy(alpha = 0.34F * strength),
          1.0F to Color.Transparent,
        )
      )
    }
  )
}

@Composable
private fun TurnCard(guidance: Guidance) {
  AnimatedContent(
    guidance,
    contentKey = { it.step },
    transitionSpec = {
      (slideInHorizontally(spring(dampingRatio = 0.8F, stiffness = Spring.StiffnessMediumLow)) { it / 3 } + fadeIn(tween(220)))
        .togetherWith(slideOutHorizontally(tween(180)) { -it / 3 } + fadeOut(tween(150)))
        .using(SizeTransform(clip = false))
    },
    label = "turn",
  ) { g -> TurnCardBody(g) }
}

@Composable
private fun TurnCardBody(guidance: Guidance) {
  // ramps from 0 at ~600 ft up to 1 right at the turn so the card lights up in peripheral vision
  val close = (1F - (guidance.toStep / 180.0).toFloat()).coerceIn(0F, 1F)
  val proximity by animateFloatAsState(close, tween(350), label = "turnProximity")
  val rawProgress =
    if (guidance.step.distance > 1.0) (1.0 - guidance.toStep / guidance.step.distance).toFloat().coerceIn(0F, 1F)
    else close
  val progress by animateFloatAsState(rawProgress, tween(350), label = "turnProgress")
  val shape = RoundedCornerShape(22.dp)
  val borderColor = lerp(GlassEdge, Pink, proximity * 0.9F)
  val borderWidth = if (proximity > 0.35F) 2.dp else 1.dp

  Column(
    Modifier.fillMaxWidth()
      .clip(shape)
      .background(Glass)
      .drawBehind {
        if (proximity > 0.02F) {
          drawRect(
            Brush.horizontalGradient(
              0.0F to Pink.copy(alpha = 0.24F * proximity),
              0.55F to Pink.copy(alpha = 0.07F * proximity),
              1.0F to Color.Transparent,
            )
          )
        }
      }
      .border(borderWidth, borderColor, shape)
  ) {
    Row(
      Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      TurnArrow(turnAngle(guidance.step), Modifier.size(56.dp))
      Spacer(Modifier.width(16.dp))
      Column {
        Text(formatDistance(guidance.toStep), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(instruction(guidance.step), color = Color.White.copy(alpha = 0.85F), fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (guidance.step.lanes.size > 1 && guidance.toStep < 1200) {
          Spacer(Modifier.size(8.dp))
          LaneRow(guidance.step.lanes)
        }
      }
    }
    Box(Modifier.fillMaxWidth().height(3.5.dp).background(Color.White.copy(alpha = 0.12F))) {
      Box(
        Modifier.fillMaxWidth(progress.coerceAtLeast(0.02F))
          .fillMaxHeight()
          .background(Brush.horizontalGradient(listOf(Pink, Color(0xFFFFB8EC))))
      )
    }
  }
}

/** How traffic changes the trip: amber with the extra minutes, or a calm note when roads are clear. */
@Composable
private fun TrafficNote(route: Route, error: String?, modifier: Modifier = Modifier) {
  if (!hasTraffic) return
  val extra = (route.trafficDelay / 60).roundToInt()
  val (text, color) =
    when {
      !route.live -> "No live traffic: ${error ?: "unknown"}" to Mute
      extra >= 1 -> "+$extra min traffic" to Color(0xFFFFB347)
      else -> "Roads are clear" to Color(0xFF5CFFB0)
    }
  Text(text.uppercase(), color = color, fontFamily = Bebas, fontSize = 18.sp, modifier = modifier)
}

@Composable
private fun TripBar(guidance: Guidance, route: Route?, trafficError: String?, onEnd: () -> Unit) {
  val arrival = LocalTime.now().plusSeconds(guidance.remainingSeconds.toLong())
  Row(
    Modifier.fillMaxWidth().glass().padding(horizontal = 20.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1F)) {
      Text(formatDuration(guidance.remainingSeconds), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
      Text(
        "${arrival.format(DateTimeFormatter.ofPattern("h:mm a"))} · ${formatDistance(guidance.remaining)}",
        color = Mute,
        fontSize = 15.sp,
      )
      route?.let { TrafficNote(it, trafficError) }
    }
    GlassButton("End", color = Color(0xFFFF4D6D), onClick = onEnd)
  }
}

/** The destination as a mission card: a pink top edge, a big title and a line of banter. */
@Composable
private fun PreviewCard(state: AppState, slot: PreviewSlot, onStart: () -> Unit, onCancel: () -> Unit) {
  val place = slot.place
  val route = slot.route
  val mission = remember(place, state.favorites) { missionFor(place, state.favorites) }
  Column(
    Modifier.fillMaxWidth()
      .clip(RoundedCornerShape(4.dp))
      .background(Color(0xF01C2030))
      .drawBehind { drawRect(Pink, size = androidx.compose.ui.geometry.Size(size.width, 4.dp.toPx())) }
      .padding(top = 4.dp)
  ) {
    Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(4.dp)).background(Color(mission.color)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(mission.icon), null, tint = Ink, modifier = Modifier.size(24.dp))
      }
      Spacer(Modifier.width(10.dp))
      Text(
        mission.title.uppercase(),
        color = Color.White,
        fontFamily = Bebas,
        fontSize = 27.sp,
        lineHeight = 27.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
      mission.line,
      color = Color.White.copy(alpha = 0.92F),
      fontSize = 15.sp,
      lineHeight = 20.sp,
      modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp),
    )
    val trip =
      if (route == null) {
        "Plotting the route…"
      } else {
        val arrival = LocalTime.now().plusSeconds(route.duration.toLong())
        "${formatDistance(route.distance)} · ${formatDuration(route.duration)} · arrive ${arrival.format(DateTimeFormatter.ofPattern("h:mm a"))}"
      }
    Text(trip.uppercase(), color = Mute, fontFamily = Bebas, fontSize = 19.sp, modifier = Modifier.padding(horizontal = 14.dp))
    route?.let { TrafficNote(it, state.trafficError, Modifier.padding(horizontal = 14.dp)) }
    // what the place is, only when asked: hours, rating, photos, menu
    val business = place.kind != "address" && place.name != "Dropped pin"
    var details by remember(place) { mutableStateOf(false) }
    AnimatedVisibility(details && business, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
      PlaceDetails(place)
    }
    // share on the left, the two choices on the right, all on one line
    Row(
      Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, bottom = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (route != null) {
        val context = LocalContext.current
        Text(
          "⤴ Share",
          color = Mute,
          fontSize = 14.sp,
          fontWeight = FontWeight.SemiBold,
          modifier =
            Modifier.clip(RoundedCornerShape(4.dp))
              .clickable {
                val arrive = LocalTime.now().plusSeconds(route.duration.toLong()).format(DateTimeFormatter.ofPattern("h:mm a"))
                val text = "Heading to ${place.name}, arriving around $arrive (${formatDistance(route.distance)} away)."
                val send =
                  android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, text)
                context.startActivity(android.content.Intent.createChooser(send, "Share ETA"))
              }
              .padding(horizontal = 8.dp, vertical = 10.dp),
        )
      }
      if (business) {
        Text(
          if (details) "Hide info" else "ⓘ Info",
          color = if (details) Pink else Mute,
          fontSize = 14.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { details = !details }.padding(horizontal = 8.dp, vertical = 10.dp),
        )
      }
      Spacer(Modifier.weight(1F))
      Prompt("Abort", filled = false, onClick = onCancel) {
        Text("✕", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
      }
      if (route != null) {
        Spacer(Modifier.width(8.dp))
        Prompt("Start mission", filled = true, onClick = onStart) {
          Icon(painterResource(R.drawable.ic_navigation), null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
      }
    }
  }
}

@Composable
private fun GlassButton(text: String, color: Color = Color.White, onClick: () -> Unit) {
  Box(Modifier.pressClick(RoundedCornerShape(24.dp), onClick = onClick).glass(RoundedCornerShape(24.dp)).padding(horizontal = 20.dp, vertical = 12.dp)) {
    Text(text, color = color, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
  }
}

@Composable
private fun ThemeChip(choice: ThemeChoice, theme: MapTheme, onClick: () -> Unit) {
  val label =
    when (choice) {
      ThemeChoice.Auto -> "Auto · ${theme.name}"
      else -> choice.name
    }
  Box(Modifier.pressClick(RoundedCornerShape(18.dp), onClick = onClick).glass(RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
    Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
  }
}

/** A US speed limit sign. */
@Composable
private fun SpeedLimitSign(mph: Int) {
  Column(
    Modifier.width(52.dp).clip(RoundedCornerShape(8.dp)).background(Color.White)
      .border(2.5.dp, Color.Black, RoundedCornerShape(8.dp)).padding(vertical = 5.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text("SPEED", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold, lineHeight = 9.sp)
    Text("LIMIT", color = Color.Black, fontSize = 8.sp, fontWeight = FontWeight.Bold, lineHeight = 9.sp)
    Text("$mph", color = Color.Black, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 24.sp)
  }
}

@Composable
private fun Chip(label: String, selected: Boolean, accent: Boolean = false, onClick: () -> Unit) {
  Box(
    Modifier.pressClick(RoundedCornerShape(18.dp), onClick = onClick)
      .background(animateColorAsState(if (selected) Pink else Glass, label = "chip").value)
      .border(1.dp, if (selected || accent) Pink else GlassEdge, RoundedCornerShape(18.dp))
      .padding(horizontal = 16.dp, vertical = 9.dp)
  ) {
    Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
  }
}

/** The lanes at the next turn: the ones that lead along the route are bright. */
@Composable
private fun LaneRow(lanes: List<Lane>) {
  Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    lanes.forEach { lane ->
      val way = lane.indications.firstOrNull { it != "none" } ?: "straight"
      Box(
        Modifier.size(width = 30.dp, height = 34.dp).clip(RoundedCornerShape(6.dp))
          .background(if (lane.valid) Pink.copy(alpha = 0.35F) else Color.White.copy(alpha = 0.06F)),
        contentAlignment = Alignment.Center,
      ) {
        TurnArrow(
          laneAngle(way),
          Modifier.size(24.dp),
          color = if (lane.valid) Color.White else Color.White.copy(alpha = 0.3F),
          glow = lane.valid,
        )
      }
    }
  }
}

private fun laneAngle(way: String): Float =
  when (way) {
    "uturn" -> 180F
    "sharp left" -> -135F
    "left" -> -90F
    "slight left" -> -45F
    "slight right" -> 45F
    "right" -> 90F
    "sharp right" -> 135F
    else -> 0F
  }

/** A needle that points north, with an upright N at its tip. */
@Composable
private fun Compass(bearing: Double, onClick: () -> Unit) {
  Box(
    Modifier.size(52.dp).pressClick(CircleShape, onClick = onClick).background(Color(0xFF0B0C14))
      .border(2.dp, Color.White.copy(alpha = 0.85F), CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.size(52.dp)) {
      val c = Offset(size.width / 2, size.height / 2)
      val r = size.minDimension / 2
      rotate(-bearing.toFloat(), c) {
        val north =
          Path().apply {
            moveTo(c.x, c.y - r * 0.5F)
            lineTo(c.x + r * 0.16F, c.y)
            lineTo(c.x - r * 0.16F, c.y)
            close()
          }
        val south =
          Path().apply {
            moveTo(c.x, c.y + r * 0.5F)
            lineTo(c.x + r * 0.16F, c.y)
            lineTo(c.x - r * 0.16F, c.y)
            close()
          }
        drawPath(north, Pink)
        drawPath(south, Color.White.copy(alpha = 0.6F))
      }
    }
    val angle = Math.toRadians(-bearing)
    Text(
      "N",
      color = Color.White,
      fontWeight = FontWeight.ExtraBold,
      fontSize = 11.sp,
      modifier = Modifier.offset(x = (sin(angle) * 17).dp, y = (-cos(angle) * 17).dp),
    )
  }
}

/** The current speed, big and round. The ring turns red over the limit. */
@Composable
private fun Speedometer(mph: Int, limit: Int?) {
  val shown by animateIntAsState(mph, tween(700, easing = FastOutSlowInEasing), label = "mph")
  val over = limit != null && mph > limit + 2
  val ring by animateColorAsState(if (over) Color(0xFFFF3B4E) else Pink.copy(alpha = 0.7F), label = "ring")
  val fill by animateColorAsState(if (over) Color(0xE0451018) else Glass, label = "fill")
  // it swells a little while you're over the limit
  val throb by animateFloatAsState(if (over) 1.08F else 1F, spring(dampingRatio = 0.35F, stiffness = Spring.StiffnessMediumLow), label = "throb")
  Column(
    Modifier.graphicsLayer { scaleX = throb; scaleY = throb }
      .size(64.dp).clip(CircleShape).background(fill)
      .border(if (over) 3.dp else 2.dp, ring, CircleShape),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Text("$shown", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
    Text("mph", color = Mute, fontSize = 11.sp, lineHeight = 11.sp)
  }
}

/** An arrow that leaves straight up and bends by [angle] degrees, negative to the left. */
@Composable
private fun TurnArrow(
  angle: Float,
  modifier: Modifier = Modifier,
  color: Color = Color.White,
  glow: Boolean = true,
) {
  Canvas(modifier) {
    val w = size.width
    val h = size.height
    val bend = Offset(w / 2, h * 0.55F)
    val stroke = Stroke(width = w * 0.12F, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (glow) drawLine(Pink.copy(alpha = 0.35F), Offset(w / 2, h * 0.95F), bend, strokeWidth = w * 0.26F, cap = StrokeCap.Round)
    drawLine(color, Offset(w / 2, h * 0.95F), bend, strokeWidth = stroke.width, cap = StrokeCap.Round)
    rotate(angle, bend) {
      val tip = Offset(bend.x, h * 0.12F)
      drawLine(color, bend, Offset(tip.x, tip.y + h * 0.12F), strokeWidth = stroke.width, cap = StrokeCap.Round)
      val head =
        Path().apply {
          moveTo(tip.x, tip.y)
          lineTo(tip.x + w * 0.2F, tip.y + h * 0.24F)
          lineTo(tip.x - w * 0.2F, tip.y + h * 0.24F)
          close()
        }
      drawPath(head, color)
    }
  }
}

private val Ink = Color(0xFF14121F)

/** A tall, narrow headline face, like a game's menus. */
val Bebas = FontFamily(Font(R.font.bebas_neue))

/** Three bars, the way into the side menu. */
@Composable
private fun MenuGlyph(modifier: Modifier = Modifier, color: Color = Color.White) {
  Canvas(modifier) {
    val stroke = size.height * 0.1F
    listOf(0.22F, 0.5F, 0.78F).forEachIndexed { i, y ->
      val end = if (i == 1) 0.7F else 0.92F
      drawLine(color, Offset(size.width * 0.08F, size.height * y), Offset(size.width * end, size.height * y), stroke, StrokeCap.Round)
    }
  }
}

@Composable
private fun MenuButton(alert: Boolean = false, onClick: () -> Unit) {
  Box(Modifier.size(52.dp).pressClick(CircleShape, onClick = onClick).glass(RoundedCornerShape(26.dp)), contentAlignment = Alignment.Center) {
    MenuGlyph(Modifier.size(22.dp).alertDot(alert))
  }
}

/**
 * A specific place named in a mission, like "Whataburger" in "Dinner: Whataburger": what's left once
 * the quick-button words are taken out. Null when it's only general words.
 */
internal fun missionPlaceName(text: String): String? {
  val general = setOf("milk", "groceries", "grocery", "pharmacy", "coffee", "gas", "dinner", "lunch", "food", "and", "maybe", "some", "get", "pick up", "please")
  val parts =
    text.split(',', ':', '+', '&', '\n').map { it.trim() }
      .filter { it.isNotEmpty() && it.lowercase() !in general }
  // a short leftover reads like a place's name; a long one is a list of things to buy
  return parts.singleOrNull()?.takeIf { it.split(' ').size <= 4 && missionKind(null, it) == null }
}

/** One open side mission, written out in full so nothing is cut off. */
@Composable
private fun MissionCard(m: SideMission, index: Int, onGo: () -> Unit, onDone: () -> Unit) {
  val color = m.kind?.let { Color(it.color) } ?: Color(0xFFFFC21A)
  val ago = ((System.currentTimeMillis() - m.at) / 60_000).let { if (it < 1) "just now" else if (it < 60) "$it min ago" else "${it / 60} h ago" }
  Column(
    Modifier.staggerIn(index).padding(vertical = 5.dp).fillMaxWidth()
      .clip(RoundedCornerShape(4.dp))
      .background(Color.White.copy(alpha = 0.07F))
      .drawBehind { drawRect(color, size = androidx.compose.ui.geometry.Size(size.width, 3.dp.toPx())) }
      .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)
  ) {
    Text(
      when {
        m.status == SideStatus.On -> "ON IT · FOR ${m.from.ifBlank { "HOME BASE" }.uppercase()}"
        m.from.isBlank() -> "SIDE MISSION · FROM HOME BASE"
        else -> "${m.from.uppercase()} WOULD APPRECIATE THIS"
      },
      color = if (m.status == SideStatus.On) Color(0xFFFFC21A) else Mute,
      fontSize = 11.sp,
      fontWeight = FontWeight.SemiBold,
      letterSpacing = 0.6.sp,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.Top) {
      Box(
        Modifier.size(28.dp).clip(CircleShape).background(color).border(1.5.dp, Ink, CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(m.kind?.icon() ?: R.drawable.ic_flag), null, tint = Ink, modifier = Modifier.size(16.dp))
      }
      Spacer(Modifier.width(10.dp))
      Text(m.text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, modifier = Modifier.weight(1F))
    }
    Text(
      listOfNotNull(m.due.ifBlank { null }, ago).joinToString(" · "),
      color = Mute,
      fontSize = 13.sp,
      modifier = Modifier.padding(start = 38.dp, top = 2.dp),
    )
    Row(Modifier.padding(top = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Box(
        Modifier.weight(1F).height(40.dp).pressClick(RoundedCornerShape(4.dp), onClick = onGo).background(Pink),
        contentAlignment = Alignment.Center,
      ) {
        Text("FIND IT", color = Ink, fontFamily = Bebas, fontSize = 20.sp)
      }
      Box(
        Modifier.weight(1F).height(40.dp).pressClick(RoundedCornerShape(4.dp), onClick = onDone)
          .border(1.5.dp, Color.White.copy(alpha = 0.5F), RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Text("DONE", color = Color.White, fontFamily = Bebas, fontSize = 20.sp)
      }
    }
  }
}

/**
 * What a place is and what it has, looked up when Info is tapped: OpenStreetMap's tags and
 * Wikipedia for brands and landmarks, with TomTom's hours, rating and photos where it has them.
 */
@Composable
private fun PlaceDetails(place: Place) {
  val context = LocalContext.current
  val tom by produceState<Result<PlaceInfo?>?>(null, place) { value = runCatching { cachedPlaceInfo(place) } }
  val free by produceState<Result<OpenFacts?>?>(null, place) { value = runCatching { cachedOpenFacts(place) } }
  val street by produceState(emptyList<String>(), place) { value = runCatching { streetPhotos(place) }.getOrDefault(emptyList()) }
  var big by remember(place) { mutableStateOf<String?>(null) }
  big?.let { url ->
    androidx.compose.ui.window.Dialog(onDismissRequest = { big = null }) {
      PlaceImage(url, Modifier.fillMaxWidth().aspectRatio(4F / 3F).clip(RoundedCornerShape(6.dp)).background(Color.Black).clickable { big = null }, ContentScale.Fit)
    }
  }
  fun open(uri: String) {
    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))) }
  }
  Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
    if (tom == null && free == null) {
      Text("Looking it up…", color = Mute, fontSize = 13.sp)
      return@Column
    }
    val t = tom?.getOrNull()
    val o = free?.getOrNull()
    // a chain the free lookup couldn't place: Wikipedia by the brand name TomTom gives
    val brandName = t?.brand?.takeIf { it.isNotBlank() && free != null && o?.about.isNullOrBlank() }
    val brand by produceState<Pair<String, String?>?>(null, brandName) { value = brandName?.let { brandFacts(it) } }
    val logo = o?.logo ?: brand?.second
    val still = tom == null || free == null

    // what it is: logo, kind of food or shop, rating, price
    val facts =
      listOfNotNull(
        // the card already says what kind of place it is; only say it again if it's more specific
        (o?.cuisine?.ifBlank { null } ?: t?.category?.ifBlank { null })?.takeIf { !place.detail.contains(it, ignoreCase = true) },
        t?.let { tt -> tt.rating?.let { r -> "★ " + String.format(java.util.Locale.US, "%.1f", r) + if (tt.ratings > 0) " (${tt.ratings})" else "" } },
        t?.price?.ifBlank { null },
      )
    // the brand's logo beside what it is and whether it's open
    Row(verticalAlignment = Alignment.CenterVertically) {
      logo?.let {
        PlaceImage(it, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(3.dp), ContentScale.Fit)
        Spacer(Modifier.width(10.dp))
      }
      Column {
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        // hours: TomTom says open or closed right now; the map's hours are the fallback
        if (t?.hours != null) {
          Text(t.hours, color = if (t.openNow == true) Color(0xFF5CFFB0) else Color(0xFFFF7A8A), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        } else if (!o?.hours.isNullOrBlank()) {
          Text(o!!.hours, color = Color.White.copy(alpha = 0.85F), fontSize = 13.sp)
        }
      }
    }
    // the good-to-knows
    if (!o?.tags.isNullOrEmpty()) {
      Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        o!!.tags.forEach { label ->
          Text(
            label,
            color = Ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFFDDE3F5)).padding(horizontal = 9.dp, vertical = 4.dp),
          )
        }
      }
    }
    // street photos first: they show what it looks like when you pull up
    val photos = street + listOfNotNull(o?.photo) + t?.photos.orEmpty()
    if (photos.isNotEmpty()) {
      Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        photos.forEach { url ->
          PlaceImage(
            url,
            Modifier.width(132.dp).height(92.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.08F)).clickable { big = url },
            ContentScale.Crop,
          )
        }
      }
    }
    val about = o?.about?.ifBlank { null } ?: brand?.first ?: t?.about?.ifBlank { null }
    if (about != null) {
      var more by remember(place) { mutableStateOf(false) }
      Text(
        about,
        color = Color.White.copy(alpha = 0.8F),
        fontSize = 13.sp,
        lineHeight = 17.sp,
        maxLines = if (more) 8 else 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clickable { more = !more },
      )
    }
    if (still) Text("Looking for more…", color = Mute, fontSize = 12.sp)
    else if (facts.isEmpty() && t?.hours == null && o?.hours.isNullOrBlank() && o?.tags.isNullOrEmpty() && photos.isEmpty() && about == null) {
      Text("No details for this one yet.", color = Mute, fontSize = 13.sp)
    }

    // the links that are really known; nothing that just searches the web
    val phone = t?.phone?.ifBlank { null } ?: o?.phone?.ifBlank { null }
    val site = t?.website?.ifBlank { null } ?: o?.website?.ifBlank { null }
    val menu = o?.menu?.ifBlank { null }
    if (phone != null || site != null || menu != null) {
      Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        menu?.let { InfoLink("Menu") { open(if (it.startsWith("http")) it else "https://$it") } }
        phone?.let { InfoLink("Call") { open("tel:" + it.filter { c -> c.isDigit() || c == '+' }) } }
        site?.let { InfoLink("Website") { open(it) } }
      }
    }
    // the open sources ask for credit
    val credit =
      listOfNotNull(
        if (o != null) "OpenStreetMap" else null,
        o?.aboutSource?.ifBlank { null } ?: if (brand != null) "Wikipedia" else null,
        if (street.isNotEmpty()) "Mapillary" else null,
        if (t != null) "TomTom" else null,
      )
    if (credit.isNotEmpty()) Text("Info from " + credit.joinToString(", "), color = Mute.copy(alpha = 0.7F), fontSize = 11.sp)
  }
}

@Composable
private fun InfoLink(label: String, onClick: () -> Unit) {
  Text(
    label,
    color = Color.White,
    fontSize = 14.sp,
    fontWeight = FontWeight.Medium,
    modifier =
      Modifier.clip(RoundedCornerShape(16.dp))
        .border(1.dp, Color.White.copy(alpha = 0.35F), RoundedCornerShape(16.dp))
        .clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 7.dp),
  )
}

@Composable
private fun PlaceImage(url: String, modifier: Modifier, scale: ContentScale) {
  val image by produceState<android.graphics.Bitmap?>(null, url) { value = loadPhoto(url) }
  Box(modifier) {
    image?.let { Image(it.asImageBitmap(), null, contentScale = scale, modifier = Modifier.fillMaxSize()) }
  }
}

/** A small pink dot in the corner: something new is waiting. */
private fun Modifier.alertDot(show: Boolean): Modifier =
  if (!show) this
  else
    drawWithContent {
      drawContent()
      drawCircle(Color(0xFF14121F), radius = 6.dp.toPx(), center = Offset(size.width, 0F))
      drawCircle(Pink, radius = 4.5.dp.toPx(), center = Offset(size.width, 0F))
    }

/**
 * Errands sent from home, newest first. Tapping one finds the nearest place for it; arriving there
 * ticks it off and tells whoever sent it.
 */
@Composable
private fun MissionsList(state: AppState, onClose: () -> Unit, onTab: (MenuTab) -> Unit) {
  val context = LocalContext.current
  val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
  LaunchedEffect(Unit) { state.checkDispatch() }
  val open = state.sideMissions.filter { it.status != SideStatus.Done }
  val done = state.sideMissions.filter { it.status == SideStatus.Done }.take(6)
  if (state.dispatchKey == null) {
    MenuNote("Let someone at home send you errands, like \"need milk\". They get a simple page to type in: no app, no account.")
  } else if (open.isEmpty()) {
    MenuNote("No missions right now. New ones buzz your phone.")
  }
  open.forEachIndexed { i, m ->
    MissionCard(
      m,
      index = i,
      onGo = {
        state.setSideStatus(m.id, SideStatus.On)
        val name = missionPlaceName(m.text)
        val kind = m.kind
        if (name == null && kind != null) {
          onTab(MenuTab.Nearby(kind))
        } else {
          onClose()
          state.onQueryChange(name ?: m.text)
        }
      },
      onDone = { state.setSideStatus(m.id, SideStatus.Done) },
    )
  }
  if (done.isNotEmpty()) {
    MenuHeader("Completed")
    done.forEachIndexed { i, m ->
      MenuRow(
        icon = m.kind?.icon() ?: R.drawable.ic_flag,
        color = Color(0xFF5CFFB0),
        label = m.text,
        detail = "Done · from ${m.from.ifBlank { "home base" }}",
        selected = false,
        action = "Clear",
        onAction = { state.clearSideMission(m.id) },
        index = open.size + i,
      ) {}
    }
  }
  MenuHeader("Dispatcher")
  MenuRow(
    icon = R.drawable.ic_home,
    color = Color(0xFF4FD1FF),
    label = if (state.dispatchKey == null) "Invite someone" else "Send the link again",
    detail = "They tap it, then type what they need",
    selected = false,
    chevron = true,
    index = open.size + done.size + 1,
  ) {
    if (android.os.Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    val text = "Send me side missions in Glow Map! Tap this link, then type what you need (like milk): ${state.dispatchLink}"
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
    context.startActivity(android.content.Intent.createChooser(send, "Send the dispatch link"))
  }
}

/** A spot on the menu's icon rail. */
private sealed class MenuTab(val title: String, @DrawableRes val icon: Int, val color: Color) {
  data object Places : MenuTab("Places", R.drawable.ic_navigation, Pink)

  data object Missions : MenuTab("Missions", R.drawable.ic_flag, Color(0xFFFFC21A))

  data class Nearby(val kind: Category) : MenuTab(kind.label, kind.icon(), Color(kind.color))

  data object Look : MenuTab("Map look", R.drawable.ic_palette, Color(0xFF9A7CFF))
}

private val menuTabs: List<MenuTab> = listOf(MenuTab.Places, MenuTab.Missions) + Category.entries.map { MenuTab.Nearby(it) } + MenuTab.Look

/**
 * The menu that slides in from the left: a title, an icon rail of places to go, and the list for
 * the chosen icon, with the top pick lit white.
 */
@Composable
private fun SideMenu(state: AppState, open: Boolean, onClose: () -> Unit) {
  var tab by remember { mutableStateOf<MenuTab>(MenuTab.Places) }
  BackHandler(enabled = open, onBack = onClose)
  LaunchedEffect(tab, open) {
    val pick = tab
    if (open && pick is MenuTab.Nearby && state.category != pick.kind) {
      state.searchNearby(pick.kind)
    }
  }
  AnimatedVisibility(open, enter = fadeIn(tween(250)), exit = fadeOut(tween(220))) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22F)).clickable(onClick = onClose))
  }
  AnimatedVisibility(
    open,
    enter = slideInHorizontally(spring(dampingRatio = 0.82F, stiffness = Spring.StiffnessMediumLow)) { -it } + fadeIn(tween(160)),
    exit = slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it } + fadeOut(tween(200)),
  ) {
    Column(
      Modifier.fillMaxHeight()
        // a slim column, like a game's pause menu, with the map still showing beside it
        .widthIn(max = 330.dp)
        .fillMaxWidth(0.78F)
        .background(Brush.horizontalGradient(listOf(Color(0xF5161A28), Color(0xE81D2335))))
        // taps inside the panel stay inside it
        .pointerInput(Unit) { detectTapGestures {} }
        .statusBarsPadding()
        .navigationBarsPadding()
    ) {
      AnimatedContent(
        tab,
        transitionSpec = {
          (slideInVertically(spring(dampingRatio = 0.7F, stiffness = Spring.StiffnessMedium)) { it / 2 } + fadeIn(tween(180)))
            .togetherWith(slideOutVertically(tween(150)) { -it / 2 } + fadeOut(tween(120)))
        },
        label = "title",
      ) { shown ->
        Text(
          shown.title.uppercase(),
          color = Color.White,
          fontFamily = Bebas,
          fontSize = 36.sp,
          maxLines = 1,
          modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp),
        )
      }
      Row(Modifier.fillMaxSize()) {
        Column(
          Modifier.width(58.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          menuTabs.forEach { item ->
            val selected = item == tab
            val bar by animateDpAsState(if (selected) 32.dp else 0.dp, spring(dampingRatio = 0.6F, stiffness = Spring.StiffnessMedium), label = "bar")
            val tile by animateColorAsState(if (selected) Color.White.copy(alpha = 0.16F) else Color.Transparent, label = "tile")
            val tint by animateColorAsState(
              when {
                selected -> Color.White
                item == MenuTab.Missions -> item.color
                else -> Color.White.copy(alpha = 0.78F)
              },
              label = "tint",
            )
            val pop by animateFloatAsState(if (selected) 1.12F else 1F, spring(dampingRatio = 0.45F, stiffness = Spring.StiffnessMedium), label = "pop")
            Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically) {
              Box(Modifier.padding(start = 8.dp).width(4.dp).height(32.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(4.dp).height(bar).clip(RoundedCornerShape(2.dp)).background(item.color))
              }
              Box(
                Modifier.padding(start = 4.dp).size(40.dp)
                  .pressClick(RoundedCornerShape(6.dp), squish = 0.88F) { tab = item }
                  .background(tile),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  painterResource(item.icon),
                  contentDescription = item.title,
                  tint = tint,
                  modifier =
                    (if (item == MenuTab.Missions) Modifier.align(Alignment.TopCenter).padding(top = 3.dp).size(21.dp) else Modifier.size(23.dp))
                      .graphicsLayer { scaleX = pop; scaleY = pop }
                      .alertDot(item == MenuTab.Missions && state.sideMissions.any { it.status == SideStatus.New }),
                )
                if (item == MenuTab.Missions) {
                  Text(
                    "MISSIONS",
                    color = tint,
                    fontFamily = Bebas,
                    fontSize = 10.sp,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 1.dp),
                  )
                }
              }
            }
          }
        }
        AnimatedContent(
          tab,
          modifier = Modifier.weight(1F).fillMaxHeight(),
          transitionSpec = { fadeIn(tween(200, delayMillis = 60)).togetherWith(fadeOut(tween(120))) },
          label = "list",
        ) { pick ->
          Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 14.dp, bottom = 24.dp)) {
            when (pick) {
              MenuTab.Places -> PlacesList(state, onClose)
              MenuTab.Missions -> MissionsList(state, onClose) { tab = it }
              is MenuTab.Nearby -> NearbyList(state, pick.kind, onClose)
              MenuTab.Look -> LookList(state)
            }
          }
        }
      }
    }
  }
}

private fun AppState.awayText(place: Place): String? =
  location?.let { formatDistance(distance(doubleArrayOf(it.longitude, it.latitude), doubleArrayOf(place.lon, place.lat))) }

@Composable
private fun PlacesList(state: AppState, onClose: () -> Unit) {
  Favorite.entries.forEachIndexed { i, kind ->
    val place = state.favorites[kind]
    MenuRow(
      icon = if (kind == Favorite.Home) R.drawable.ic_home else R.drawable.ic_work,
      color = if (kind == Favorite.Home) Color(0xFF4FD1FF) else Color(0xFFFFB347),
      label = if (place == null) "Set your ${kind.label.lowercase()}" else "Head ${if (kind == Favorite.Home) "home" else "to work"}",
      detail = place?.let { listOfNotNull(state.awayText(it), it.name).joinToString(" · ") }
        ?: "Tap to choose it",
      selected = i == 0 && place != null,
      index = i,
      // changing Home or Work is its own step, never a stray tap
      action = if (place != null) "Change" else null,
      onAction = {
        onClose()
        state.startPicking(kind)
      },
    ) {
      onClose()
      state.goFavorite(kind)
    }
  }
  if (state.recents.isNotEmpty()) {
    MenuHeader("Recent")
    state.recents.forEachIndexed { r, place ->
      val kind = place.category()
      MenuRow(
        icon = kind?.icon() ?: R.drawable.ic_history,
        color = kind?.let { Color(it.color) } ?: Color(0xFFB9B4CF),
        label = place.name,
        detail = listOfNotNull(state.awayText(place), place.detail.ifBlank { null }).joinToString(" · "),
        selected = false,
        chevron = true,
        index = r + 3,
      ) {
        onClose()
        state.preview(place)
      }
    }
  }
}

@Composable
private fun NearbyList(state: AppState, kind: Category, onClose: () -> Unit) {
  val showing = state.category == kind
  when {
    !showing || (state.searching && state.results.isEmpty()) -> MenuNote("Scanning the area…")
    state.results.isEmpty() -> {
      MenuNote(state.nearbyError ?: "Nothing turned up nearby.")
      Text(
        "TRY AGAIN",
        color = Pink,
        fontFamily = Bebas,
        fontSize = 24.sp,
        modifier = Modifier.clickable { state.searchNearby(kind) }.padding(start = 6.dp, top = 10.dp),
      )
    }
    else ->
      state.results.forEachIndexed { i, place ->
        if (i == 1) MenuHeader("More nearby")
        MenuRow(
          icon = kind.icon(),
          color = Color(kind.color),
          label = place.name,
          detail = listOfNotNull(state.awayText(place), place.detail.ifBlank { null }).joinToString(" · "),
          selected = i == 0,
          chevron = true,
          index = i,
        ) {
          onClose()
          state.preview(place)
        }
      }
  }
}

@Composable
private fun LookList(state: AppState) {
  ThemeChoice.entries.forEach { choice ->
    val (color, detail) =
      when (choice) {
        ThemeChoice.Auto -> Pink to "Follows the sun · now ${state.theme.name}"
        ThemeChoice.Day -> Color(0xFF4FD1FF) to "Bright sky, soft streets"
        ThemeChoice.Dusk -> Color(0xFFFF8A5C) to "Sunset glow"
        ThemeChoice.Night -> Color(0xFF9A7CFF) to "Neon city lights"
      }
    MenuRow(
      icon = R.drawable.ic_palette,
      color = color,
      label = choice.name,
      detail = detail,
      selected = state.themeChoice == choice,
      index = choice.ordinal,
    ) {
      state.chooseTheme(choice)
    }
  }
  SwatchRow("Route line", GlowColors.route) { state.setGlowColor(AppState.GlowPart.Route, it) }
  SwatchRow("Borders", GlowColors.border) { state.setGlowColor(AppState.GlowPart.Border, it) }
  SwatchRow("Road lights", GlowColors.lights) { state.setGlowColor(AppState.GlowPart.Lights, it) }
  VoiceList(state)
  // which build this is, to check an update really installed
  MenuNote("Glow Map build ${BuildConfig.VERSION_NAME.removePrefix("glow-")}")
}

@Composable
private fun VoiceList(state: AppState) {
  val context = LocalContext.current
  // back from the phone's voice settings, newly downloaded voices show up
  LaunchedEffect(Unit) { state.refreshVoices() }
  MenuHeader("Voice")
  MenuNote("Tap a voice to hear it. Voices run on the phone, so they work without signal.")
  MenuRow(
    icon = R.drawable.ic_volume_up,
    color = Pink,
    label = "Automatic",
    detail = "The phone's best American voice",
    selected = state.voiceChoice.isBlank(),
  ) {
    state.chooseVoice("")
  }
  state.voices.forEachIndexed { i, voice ->
    MenuRow(
      icon = R.drawable.ic_volume_up,
      color = Color(0xFF4FD1FF),
      label = voice.label,
      detail = voice.detail,
      selected = state.voiceChoice == voice.id,
      index = i + 1,
    ) {
      state.chooseVoice(voice.id)
    }
  }
  MenuRow(
    icon = R.drawable.ic_chevron_right,
    color = Mute,
    label = "More voices",
    detail = if (state.googleVoice) "Download voices in the phone's speech settings" else "Install Speech Services by Google for natural voices",
    selected = false,
    chevron = true,
  ) {
    val settings = android.content.Intent("com.android.settings.TTS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    val store =
      android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.google.android.tts"))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(if (state.googleVoice) settings else store) }
      .onFailure { runCatching { context.startActivity(settings) } }
  }
}

@Composable
private fun MenuHeader(text: String) {
  Text(
    text.uppercase(),
    color = Color.White,
    fontFamily = Bebas,
    fontSize = 22.sp,
    modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 0.dp),
  )
}

@Composable
private fun MenuNote(text: String) {
  Text(text, color = Mute, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp, top = 12.dp))
}

/** One menu line: a round colored badge, a name and a hint, lit white when it's the top pick. */
@Composable
private fun MenuRow(
  @DrawableRes icon: Int,
  color: Color,
  label: String,
  detail: String,
  selected: Boolean,
  chevron: Boolean = false,
  action: String? = null,
  index: Int = 0,
  onAction: () -> Unit = {},
  onClick: () -> Unit,
) {
  val text = if (selected) Ink else Color.White
  Column(Modifier.staggerIn(index)) {
    Row(
      Modifier.fillMaxWidth()
        .height(50.dp)
        .pressClick(RoundedCornerShape(3.dp), squish = 0.97F, onClick = onClick)
        .background(
          if (selected) {
            Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0.93F), Color(0xC0A9AEBD)))
          } else {
            Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
          }
        )
        .padding(horizontal = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        Modifier.size(26.dp).clip(CircleShape).background(color).border(1.5.dp, Ink, CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(icon), null, tint = Ink, modifier = Modifier.size(15.dp))
      }
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1F)) {
        Text(label, color = text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail.isNotBlank()) {
          Text(
            detail,
            color = if (selected) Ink.copy(alpha = 0.65F) else Mute,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
      if (action != null) {
        Text(
          action.uppercase(),
          color = if (selected) Ink else Pink,
          fontFamily = Bebas,
          fontSize = 18.sp,
          modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onAction).padding(horizontal = 8.dp, vertical = 10.dp),
        )
      }
      if (chevron) {
        Icon(painterResource(R.drawable.ic_chevron_right), null, tint = text, modifier = Modifier.size(20.dp))
      }
    }
    if (!selected) Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08F)))
  }
}

/** A game prompt: a big word and a round button glyph. */
@Composable
private fun Prompt(label: String, filled: Boolean, onClick: () -> Unit, glyph: @Composable () -> Unit) {
  Row(
    Modifier.pressClick(RoundedCornerShape(4.dp), squish = 0.9F, onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      label.uppercase(),
      color = Color.White,
      fontFamily = Bebas,
      fontSize = 26.sp,
      style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(0F, 2F), 6F)),
    )
    Spacer(Modifier.width(8.dp))
    Box(
      Modifier.size(30.dp).clip(CircleShape)
        .background(if (filled) Pink else Color.Transparent)
        .border(2.dp, Color.White, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      glyph()
    }
  }
}

/** The little card over a tapped place: what it is, how far, and a way to go there. */
@Composable
internal fun PlaceCallout(
  place: Place,
  away: String?,
  mission: Mission,
  trip: Route?,
  goLabel: String = "Set destination",
  onGo: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier
      .popIn(place)
      .clip(RoundedCornerShape(4.dp))
      .background(Color(0xF21C2030))
      .drawBehind { drawRect(Pink, size = androidx.compose.ui.geometry.Size(size.width, 3.dp.toPx())) }
      .pointerInput(Unit) { detectTapGestures {} }
      .verticalScroll(rememberScrollState())
      .padding(top = 3.dp)
  ) {
    Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(4.dp)).background(Color(mission.color)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(mission.icon), null, tint = Ink, modifier = Modifier.size(22.dp))
      }
      Spacer(Modifier.width(10.dp))
      Text(
        place.name.uppercase(),
        color = Color.White,
        fontFamily = Bebas,
        fontSize = 26.sp,
        lineHeight = 26.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1F),
      )
      Text("✕", color = Mute, fontSize = 16.sp, modifier = Modifier.clickable(onClick = onClose).padding(10.dp))
    }
    Text(
      mission.line,
      color = Color.White,
      fontSize = 15.sp,
      lineHeight = 20.sp,
      modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp),
    )
    val about = listOfNotNull(place.detail.ifBlank { null }, away?.takeIf { trip == null }?.let { "$it away" }).joinToString(" · ")
    if (about.isNotBlank()) {
      Text(
        about,
        color = Mute,
        fontSize = 14.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp),
      )
    }
    // the drive there: road miles, minutes with traffic, and when you'd arrive
    val drive =
      if (trip == null) {
        "Getting drive time…"
      } else {
        val arrival = LocalTime.now().plusSeconds(trip.duration.toLong())
        "${formatDistance(trip.distance)} · ${formatDuration(trip.duration)} · arrive ${arrival.format(DateTimeFormatter.ofPattern("h:mm a"))}"
      }
    Text(
      drive.uppercase(),
      color = if (trip == null) Mute else Color.White,
      fontFamily = Bebas,
      fontSize = 20.sp,
      modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp),
    )
    trip?.let { TrafficNote(it, null, Modifier.padding(horizontal = 12.dp)) }
    val business = place.kind != "address" && place.name != "Dropped pin"
    var details by remember(place) { mutableStateOf(false) }
    // the free lookups start now, so Info is usually ready by the time it's tapped
    LaunchedEffect(place) { if (business) prefetchOpenFacts(place) }
    AnimatedVisibility(details && business, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
      PlaceDetails(place)
    }
    Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
      if (business) {
        Text(
          if (details) "Hide info" else "ⓘ Info",
          color = if (details) Pink else Color.White,
          fontSize = 15.sp,
          fontWeight = FontWeight.SemiBold,
          modifier =
            Modifier.clip(RoundedCornerShape(16.dp))
              .border(1.dp, Color.White.copy(alpha = 0.35F), RoundedCornerShape(16.dp))
              .clickable { details = !details }
              .padding(horizontal = 12.dp, vertical = 7.dp),
        )
      }
      Spacer(Modifier.weight(1F))
      Prompt(goLabel, filled = true, onClick = onGo) {
        Icon(painterResource(R.drawable.ic_navigation), null, tint = Color.White, modifier = Modifier.size(16.dp))
      }
    }
  }
}

private val swatches =
  listOf("#ff3fd0", "#b14dff", "#3ee0ff", "#4dffa0", "#ffc94d", "#ff8a3d", "#ff3b5c", "#ffffff")

/** A row of color dots; the first, striped one keeps the look's own color. */
@Composable
private fun SwatchRow(title: String, picked: String?, onPick: (String?) -> Unit) {
  MenuHeader(title)
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 6.dp, top = 6.dp, bottom = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    (listOf<String?>(null) + swatches).forEach { hex ->
      val selected = hex == picked
      Box(
        Modifier.size(36.dp)
          .clip(CircleShape)
          .background(
            if (hex == null) Brush.sweepGradient(listOf(Pink, Color(0xFF3EE0FF), Color(0xFFFFC94D), Pink))
            else Brush.linearGradient(listOf(Color(android.graphics.Color.parseColor(hex)), Color(android.graphics.Color.parseColor(hex))))
          )
          .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.25F), CircleShape)
          .clickable { onPick(hex) },
        contentAlignment = Alignment.Center,
      ) {
        if (hex == null) Text("A", color = Ink, fontFamily = Bebas, fontSize = 18.sp)
      }
    }
  }
}

/** Asks before a place becomes Home or Work. */
@Composable
private fun ConfirmFavoriteCard(kind: Favorite, place: Place, state: AppState) {
  Column(
    Modifier.fillMaxWidth()
      .clip(RoundedCornerShape(4.dp))
      .background(Color(0xF01C2030))
      .drawBehind { drawRect(Pink, size = androidx.compose.ui.geometry.Size(size.width, 4.dp.toPx())) }
      .padding(top = 4.dp)
  ) {
    Text(
      "SET AS ${kind.label.uppercase()}?",
      color = Color.White,
      fontFamily = Bebas,
      fontSize = 34.sp,
      modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp),
    )
    Text(place.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
    if (place.detail.isNotBlank()) {
      Text(place.detail, color = Mute, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }
    state.favorites[kind]?.let {
      Text("Replaces ${it.name}", color = Color(0xFFFFB347), fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
    }
    Row(
      Modifier.fillMaxWidth().padding(10.dp),
      horizontalArrangement = Arrangement.End,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Prompt("Back", filled = false, onClick = state::dropCandidate) {
        Text("✕", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
      }
      Spacer(Modifier.width(14.dp))
      Prompt("Save ${kind.label}", filled = true, onClick = state::confirmPick) {
        Text("✓", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
      }
    }
  }
}
