package app.glowmap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.cos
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
  var map by remember { mutableStateOf<MapLibreMap?>(null) }
  var bearing by remember { mutableDoubleStateOf(0.0) }
  var menuOpen by remember { mutableStateOf(false) }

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

    Column(
      Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      val guidance = state.guidance
      when {
        state.navigating && guidance != null -> TurnCard(guidance)
        state.route == null && state.destination == null -> SearchPanel(state) { menuOpen = true }
        else -> MenuButton { menuOpen = true }
      }
    }

    Column(
      Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().imePadding()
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
        if (!state.following && state.location != null) {
          GlassButton("Recenter") { state.following = true }
        }
      }
      state.message?.let { Text(it, color = Color.White, modifier = Modifier.glass().padding(14.dp)) }
      val guidance = state.guidance
      when {
        state.navigating && guidance != null -> TripBar(guidance, onEnd = state::stop)
        state.destination != null && !state.navigating ->
          PreviewCard(state, onStart = state::start, onCancel = state::stop)
        else -> Unit
      }
    }

    SideMenu(state, open = menuOpen, onClose = { menuOpen = false })
  }
}

@Composable
private fun SearchPanel(state: AppState, onMenu: () -> Unit) {
  val focus = LocalFocusManager.current
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    TextField(
      value = state.query,
      onValueChange = { state.onQueryChange(it) },
      modifier = Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)),
      placeholder = { Text("Where to?", color = Mute) },
      leadingIcon = {
        MenuGlyph(
          Modifier.clickable {
              focus.clearFocus()
              onMenu()
            }
            .padding(12.dp)
            .size(22.dp)
        )
      },
      singleLine = true,
      trailingIcon = {
        when {
          state.searching -> CircularProgressIndicator(Modifier.size(22.dp), color = Pink, strokeWidth = 2.dp)
          state.query.isNotEmpty() ->
            Text("✕", color = Mute, fontSize = 18.sp, modifier = Modifier.clickable { state.clearSearch() }.padding(12.dp))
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
    if (state.noResults && state.query.isNotBlank() && !state.searching) {
      Text(
        "No places match \"${state.query.trim()}\". Try the name only, like \"Grapevine Mills\", or a full address with the house number.",
        color = Color.White,
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth().glass().padding(16.dp),
      )
    }
    if (state.results.isNotEmpty()) {
      LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp).glass()) {
        items(state.results) { place ->
          val here = state.location
          Row(
            Modifier.fillMaxWidth().clickable {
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

@Composable
private fun TurnCard(guidance: Guidance) {
  Row(
    Modifier.fillMaxWidth().glass().padding(16.dp),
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
}

@Composable
private fun TripBar(guidance: Guidance, onEnd: () -> Unit) {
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
    }
    GlassButton("End", color = Color(0xFFFF4D6D), onClick = onEnd)
  }
}

@Composable
private fun PreviewCard(state: AppState, onStart: () -> Unit, onCancel: () -> Unit) {
  val place = state.destination ?: return
  val route = state.route
  Column(Modifier.fillMaxWidth().glass().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(place.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
      if (route == null) "Finding the route…" else "${formatDuration(route.duration)} · ${formatDistance(route.distance)}",
      color = Mute,
      fontSize = 15.sp,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Favorite.entries.forEach { kind ->
        val saved =
          state.favorites[kind]?.let {
            distance(doubleArrayOf(it.lon, it.lat), doubleArrayOf(place.lon, place.lat)) < 30
          } == true
        Text(
          if (saved) "★ ${kind.label}" else "Save as ${kind.label}",
          color = if (saved) Pink else Mute,
          fontSize = 14.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.clickable(enabled = !saved) { state.saveFavorite(kind, place) }.padding(vertical = 6.dp),
        )
      }
    }
    Spacer(Modifier.size(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      GlassButton("Cancel", onClick = onCancel)
      if (route != null) {
        Box(
          Modifier.clip(RoundedCornerShape(24.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFFFF6FE0), Pink)))
            .clickable(onClick = onStart)
            .padding(horizontal = 34.dp, vertical = 12.dp)
        ) {
          Text("Start", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
      }
    }
  }
}

@Composable
private fun GlassButton(text: String, color: Color = Color.White, onClick: () -> Unit) {
  Box(Modifier.glass(RoundedCornerShape(24.dp)).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp)) {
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
  Box(Modifier.glass(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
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
    Modifier.clip(RoundedCornerShape(18.dp))
      .background(if (selected) Pink else Glass)
      .border(1.dp, if (selected || accent) Pink else GlassEdge, RoundedCornerShape(18.dp))
      .clickable(onClick = onClick)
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
    Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF0B0C14))
      .border(2.dp, Color.White.copy(alpha = 0.85F), CircleShape).clickable(onClick = onClick),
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
  val over = limit != null && mph > limit + 2
  val ring = if (over) Color(0xFFFF3B4E) else Pink.copy(alpha = 0.7F)
  Column(
    Modifier.size(64.dp).clip(CircleShape).background(if (over) Color(0xE0451018) else Glass)
      .border(if (over) 3.dp else 2.dp, ring, CircleShape),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Text("$mph", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 24.sp)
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

private enum class MenuSection(val title: String) { Places("Places"), Nearby("Nearby"), Map("Map") }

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
private fun MenuButton(onClick: () -> Unit) {
  Box(Modifier.size(52.dp).glass(RoundedCornerShape(26.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
    MenuGlyph(Modifier.size(22.dp))
  }
}

/** The rail icons: a pin for places, a radar for nearby, a half sun for the map look. */
@Composable
private fun SectionIcon(section: MenuSection, color: Color, modifier: Modifier = Modifier) {
  Canvas(modifier) {
    val w = size.width
    val line = Stroke(w * 0.09F, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (section) {
      MenuSection.Places -> {
        val pin =
          Path().apply {
            moveTo(w * 0.5F, w * 0.95F)
            cubicTo(w * 0.15F, w * 0.55F, w * 0.12F, w * 0.4F, w * 0.12F, w * 0.4F)
            cubicTo(w * 0.12F, w * 0.15F, w * 0.3F, w * 0.04F, w * 0.5F, w * 0.04F)
            cubicTo(w * 0.7F, w * 0.04F, w * 0.88F, w * 0.15F, w * 0.88F, w * 0.4F)
            cubicTo(w * 0.88F, w * 0.4F, w * 0.85F, w * 0.55F, w * 0.5F, w * 0.95F)
            close()
          }
        drawPath(pin, color, style = line)
        drawCircle(color, w * 0.12F, Offset(w * 0.5F, w * 0.4F))
      }
      MenuSection.Nearby -> {
        drawCircle(color, w * 0.42F, style = line)
        drawCircle(color, w * 0.24F, style = line)
        drawCircle(color, w * 0.08F)
      }
      MenuSection.Map -> {
        drawCircle(color, w * 0.42F, style = line)
        drawArc(color, 90F, 180F, true, Offset(w * 0.08F, w * 0.08F), androidx.compose.ui.geometry.Size(w * 0.84F, w * 0.84F))
      }
    }
  }
}

/**
 * The menu that slides in from the left: an icon rail for the sections, and a list where the chosen
 * row lights up white, fading out to the right.
 */
@Composable
private fun SideMenu(state: AppState, open: Boolean, onClose: () -> Unit) {
  var section by remember { mutableStateOf(MenuSection.Places) }
  BackHandler(enabled = open, onBack = onClose)
  AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45F)).clickable(onClick = onClose))
  }
  AnimatedVisibility(
    open,
    enter = slideInHorizontally { -it } + fadeIn(),
    exit = slideOutHorizontally { -it } + fadeOut(),
  ) {
    Row(
      Modifier.fillMaxHeight().width(340.dp)
        .background(Brush.horizontalGradient(listOf(Color(0xF7080912), Color(0xEE0E101E))))
        .drawBehind {
          // a thin neon edge on the open side
          drawLine(
            Brush.verticalGradient(listOf(Color.Transparent, Pink.copy(alpha = 0.8F), Color.Transparent)),
            Offset(size.width, 0F),
            Offset(size.width, size.height),
            2.dp.toPx(),
          )
        }
        // taps inside the panel stay inside it
        .pointerInput(Unit) { detectTapGestures {} }
        .statusBarsPadding()
        .navigationBarsPadding()
    ) {
      Column(
        Modifier.width(66.dp).fillMaxHeight().padding(top = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        MenuSection.entries.forEach { item ->
          val selected = item == section
          Box(
            Modifier.size(50.dp)
              .clip(RoundedCornerShape(14.dp))
              .background(if (selected) Color.White.copy(alpha = 0.12F) else Color.Transparent)
              .drawBehind {
                if (selected) {
                  drawLine(Pink, Offset(0F, size.height * 0.2F), Offset(0F, size.height * 0.8F), 3.dp.toPx(), StrokeCap.Round)
                }
              }
              .clickable { section = item },
            contentAlignment = Alignment.Center,
          ) {
            SectionIcon(item, if (selected) Pink else Mute, Modifier.size(24.dp))
          }
        }
      }
      Box(Modifier.width(1.dp).fillMaxHeight().background(GlassEdge))
      Column(Modifier.weight(1F).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 18.dp)) {
        Text(
          section.title.uppercase(),
          color = Color.White,
          fontSize = 26.sp,
          fontWeight = FontWeight.Black,
          letterSpacing = 3.sp,
          modifier = Modifier.padding(start = 20.dp, bottom = 14.dp),
        )
        when (section) {
          MenuSection.Places -> PlacesList(state, onClose)
          MenuSection.Nearby -> NearbyList(state, onClose)
          MenuSection.Map -> MapList(state)
        }
      }
    }
  }
}

@Composable
private fun PlacesList(state: AppState, onClose: () -> Unit) {
  Favorite.entries.forEach { kind ->
    val place = state.favorites[kind]
    MenuRow(
      badge = kind.label.take(1),
      badgeColor = if (kind == Favorite.Home) Color(0xFF4FD1FF) else Color(0xFFFFB347),
      label = kind.label,
      detail = place?.name ?: "Not set yet: open a place, then Save as ${kind.label}",
      selected = false,
    ) {
      if (place != null) onClose()
      state.goFavorite(kind)
    }
  }
  if (state.recents.isNotEmpty()) {
    MenuHeader("Recent")
    state.recents.forEach { place ->
      MenuRow(badge = "↺", badgeColor = Mute, label = place.name, detail = place.detail, selected = false) {
        onClose()
        state.preview(place)
      }
    }
  }
}

@Composable
private fun NearbyList(state: AppState, onClose: () -> Unit) {
  Category.entries.forEach { kind ->
    val selected = state.category == kind
    MenuRow(
      badge = if (kind == Category.Charging) "EV" else kind.label.take(1),
      badgeColor = Color(kind.color),
      label = kind.label,
      detail = if (selected) "Showing on the map now" else "Closest first",
      selected = selected,
    ) {
      onClose()
      if (selected) state.clearSearch() else state.searchNearby(kind)
    }
  }
}

@Composable
private fun MapList(state: AppState) {
  ThemeChoice.entries.forEach { choice ->
    val (color, detail) =
      when (choice) {
        ThemeChoice.Auto -> Pink to "Follows the sun · now ${state.theme.name}"
        ThemeChoice.Day -> Color(0xFF4FD1FF) to "Bright sky, soft streets"
        ThemeChoice.Dusk -> Color(0xFFFF8A5C) to "Sunset glow"
        ThemeChoice.Night -> Color(0xFF9A7CFF) to "Neon city lights"
      }
    MenuRow(
      badge = choice.name.take(1),
      badgeColor = color,
      label = choice.name,
      detail = detail,
      selected = state.themeChoice == choice,
    ) {
      state.chooseTheme(choice)
    }
  }
}

@Composable
private fun MenuHeader(text: String) {
  Text(
    text.uppercase(),
    color = Mute,
    fontSize = 12.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 2.sp,
    modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 6.dp),
  )
}

/** One menu line: a glowing round badge, a name and a hint, lit white when chosen. */
@Composable
private fun MenuRow(
  badge: String,
  badgeColor: Color,
  label: String,
  detail: String,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val text = if (selected) Ink else Color.White
  Row(
    Modifier.fillMaxWidth()
      .height(62.dp)
      .background(
        if (selected) Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0.75F), Color.Transparent))
        else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
      )
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(38.dp)
        .drawBehind {
          drawCircle(Brush.radialGradient(listOf(badgeColor.copy(alpha = 0.45F), Color.Transparent)), size.minDimension * 0.75F)
        }
        .clip(CircleShape)
        .background(if (selected) Ink else Color(0xFF15172A))
        .border(2.dp, badgeColor, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Text(badge, color = badgeColor, fontSize = if (badge.length > 1) 12.sp else 16.sp, fontWeight = FontWeight.Black)
    }
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1F)) {
      Text(label, color = text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (detail.isNotBlank()) {
        Text(
          detail,
          color = if (selected) Ink.copy(alpha = 0.7F) else Mute,
          fontSize = 12.sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
