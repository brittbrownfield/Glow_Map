package app.glowmap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
        state.route == null && state.destination == null -> SearchPanel(state)
        else -> Unit
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        ThemeChip(state.themeChoice, state.theme) {
          state.chooseTheme(ThemeChoice.entries[(state.themeChoice.ordinal + 1) % ThemeChoice.entries.size])
        }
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
  }
}

@Composable
private fun SearchPanel(state: AppState) {
  val focus = LocalFocusManager.current
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    TextField(
      value = state.query,
      onValueChange = { state.onQueryChange(it) },
      modifier = Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)),
      placeholder = { Text("Where to?", color = Mute) },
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
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Favorite.entries.forEach { kind ->
        Chip(
          label = kind.label,
          selected = false,
          accent = state.favorites[kind] != null,
          onClick = {
            focus.clearFocus()
            state.goFavorite(kind)
          },
        )
      }
      Category.entries.forEach { kind ->
        val selected = state.category == kind
        Box(
          Modifier.clip(RoundedCornerShape(18.dp))
            .background(if (selected) Pink else Glass)
            .border(1.dp, if (selected) Pink else GlassEdge, RoundedCornerShape(18.dp))
            .clickable {
              focus.clearFocus()
              if (selected) state.clearSearch() else state.searchNearby(kind)
            }
            .padding(horizontal = 16.dp, vertical = 9.dp)
        ) {
          Text(kind.label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
    if (state.noResults && state.query.isNotBlank() && !state.searching) {
      Text(
        "No places match \"${state.query.trim()}\". Try the name only, like \"Grapevine Mills\".",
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
