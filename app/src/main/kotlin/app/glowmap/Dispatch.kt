package app.glowmap

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Side missions sent from someone at home: "need milk". They travel through ntfy.sh, a free
 * message relay, on a private channel whose name is a long random key. Only someone with the
 * dispatch link knows the key, and the link is the only way in, so there are no accounts.
 */
private const val RELAY = "https://ntfy.sh"

/** Where the dispatcher's page lives; the key rides after the #, so it never reaches the server. */
const val DISPATCH_PAGE = "https://brittbrownfield.github.io/Glow_Map/dispatch/"

enum class SideStatus { New, On, Done }

data class SideMission(
  val id: String,
  val text: String,
  /** "Now", "On the way home", "Today" or blank */
  val due: String,
  val kind: Category?,
  val from: String,
  val at: Long,
  val status: SideStatus,
)

/** A fresh private key, about 140 bits of randomness, safe in a link. */
fun newDispatchKey(): String {
  val chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
  val random = SecureRandom()
  return (1..24).map { chars[random.nextInt(chars.length)] }.joinToString("")
}

/** What sort of stop a request needs, from the quick button the dispatcher tapped or the words. */
fun missionKind(kind: String?, text: String): Category? {
  when (kind?.lowercase()) {
    "grocery" -> return Category.Grocery
    "pharmacy" -> return Category.Pharmacy
    "coffee" -> return Category.Coffee
    "gas" -> return Category.Gas
    "food" -> return Category.Food
    "charging" -> return Category.Charging
    "atm" -> return Category.Atm
  }
  val t = " ${text.lowercase()} "
  fun has(vararg words: String) = words.any { Regex("\\b$it").containsMatchIn(t) }
  return when {
    has("prescription", "medicine", "pharmacy", "tylenol", "advil", "cvs", "walgreens") -> Category.Pharmacy
    has("coffee", "latte", "starbucks") -> Category.Coffee
    has("gas", "fuel", "fill up") -> Category.Gas
    has("dinner", "lunch", "pizza", "takeout", "take out", "burger", "tacos") -> Category.Food
    has("cash", "atm") -> Category.Atm
    has("milk", "eggs", "bread", "grocer", "banana", "butter", "cheese", "diaper", "paper towel", "toilet paper", "snack", "fruit", "cereal") ->
      Category.Grocery
    else -> null
  }
}

private suspend fun relay(method: String, url: String, body: String? = null): String =
  withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = method
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    if (body != null) {
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
      connection.outputStream.use { it.write(body.toByteArray()) }
    }
    try {
      if (connection.responseCode !in 200..299) error("The relay answered ${connection.responseCode}")
      connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

/** Everything on the channel from the last half day, oldest first, as our own messages. */
suspend fun fetchDispatch(key: String): List<JSONObject> =
  relay("GET", "$RELAY/$key/json?poll=1&since=all").lineSequence()
    .mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }
    .filter { it.optString("event") == "message" }
    .mapNotNull { runCatching { JSONObject(it.optString("message")) }.getOrNull() }
    .toList()

/** Tells the dispatcher how a mission is going. */
suspend fun postDispatchStatus(key: String, id: String, status: SideStatus) {
  val body = JSONObject().put("t", "status").put("id", id).put("st", status.name.lowercase())
  relay("POST", "$RELAY/$key", body.toString())
}

fun SideMission.toJson(): JSONObject =
  JSONObject().put("id", id).put("text", text).put("due", due).put("kind", kind?.name ?: "")
    .put("from", from).put("at", at).put("st", status.name)

fun sideMissionFromJson(o: JSONObject): SideMission? {
  val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
  return SideMission(
    id = id,
    text = o.optString("text").take(140),
    due = o.optString("due").take(40),
    kind = Category.entries.firstOrNull { it.name == o.optString("kind") },
    from = o.optString("from").take(40),
    at = o.optLong("at"),
    status = runCatching { SideStatus.valueOf(o.optString("st")) }.getOrDefault(SideStatus.New),
  )
}

fun List<SideMission>.toJsonText(): String = JSONArray(map { it.toJson() }).toString()

fun sideMissionsFromJsonText(text: String?): List<SideMission> {
  if (text.isNullOrBlank()) return emptyList()
  val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
  return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::sideMissionFromJson) }
}

/** A buzz on the phone for a new mission, opening the app when tapped. */
fun notifyMission(context: Context, mission: SideMission) {
  if (
    android.os.Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
  )
    return
  val manager = context.getSystemService(NotificationManager::class.java) ?: return
  manager.createNotificationChannel(NotificationChannel("missions", "Side missions", NotificationManager.IMPORTANCE_HIGH))
  val open =
    PendingIntent.getActivity(
      context,
      0,
      Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
      PendingIntent.FLAG_IMMUTABLE,
    )
  val who = mission.from.ifBlank { "Home base" }
  val note =
    NotificationCompat.Builder(context, "missions")
      .setSmallIcon(R.drawable.ic_flag)
      .setContentTitle("New side mission")
      .setContentText("${mission.text}${if (mission.due.isNotBlank()) " · ${mission.due.lowercase()}" else ""} — from $who")
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setAutoCancel(true)
      .setContentIntent(open)
      .build()
  manager.notify(mission.id.hashCode(), note)
}
