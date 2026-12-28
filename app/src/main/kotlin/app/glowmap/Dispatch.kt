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
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Side missions sent from someone at home: "need milk". They travel through ntfy.sh, a free
 * message relay, on a private channel whose name is a long random key. Only someone with the
 * dispatch link knows the key, and the link is the only way in, so there are no accounts.
 */
/** Glow Map's own relay first; the free public one as a backup, read and written the same way. */
private const val PRIMARY_RELAY = "https://glow-relay.glowmap-d8410105.workers.dev"
private const val BACKUP_RELAY = "https://ntfy.sh"
private val RELAYS = listOf(PRIMARY_RELAY, BACKUP_RELAY)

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
    "drinks" -> return Category.Drinks
  }
  val t = " ${text.lowercase()} "
  fun has(vararg words: String) = words.any { Regex("\\b$it").containsMatchIn(t) }
  val groceryItems =
    has(
      "milk", "eggs", "bread", "banana", "butter", "cheese", "diaper", "paper towel", "toilet paper", "snack", "fruit",
      "cereal", "creamer", "sugar", "suger", "flour", "yogurt", "juice", "chicken", "meat", "veggie", "vegetable", "chips",
      "bars", "rice", "pasta", "coffee beans", "ground coffee", "k-cup", "detergent", "soap",
    )
  fun words(list: List<String>) = Regex("\\b(" + list.joinToString("|") { Regex.escape(it) } + ")(?:'?s)?\\b").containsMatchIn(t)
  // spirits by name, brand or emoji ("🔥⚽" is Fireball): in Texas those only come from a liquor store.
  // beer and wine are sold at the grocery store too, so they only count on their own
  val spirits = listOf("🔥⚽", "🔥🏀", "🥃", "🍸", "🍹", "🍾", "🍷", "🍺", "🍻", "🥂").any { it in text } || words(listOf("fireball", "rum", "vodka", "tequila", "whiskey", "whisky", "bourbon", "gin", "mezcal", "brandy", "cognac", "scotch", "schnapps", "liqueur", "liquor", "booze", "baileys", "kahlua", "malibu", "captain morgan", "bacardi", "jack daniel", "jameson", "crown royal", "tito", "smirnoff", "grey goose", "patron", "casamigos", "don julio", "jose cuervo", "hennessy", "jager", "jagermeister", "svedka", "absolut", "ketel one", "deep eddy", "high noon", "margarita mix", "minis", "a fifth", "a handle")) || has("drinks")
  val drinks = spirits || (words(listOf("wine", "beer", "champagne", "prosecco", "seltzer", "seltzers", "white claw", "twisted tea")) && !groceryItems)
  val items = text.split(',', '\n').count { it.isNotBlank() }
  return when {
    has("grocer", "supermarket") -> Category.Grocery
    drinks -> Category.Drinks
    has("prescription", "medicine", "pharmacy", "tylenol", "advil", "cvs", "walgreens") -> Category.Pharmacy
    groceryItems -> Category.Grocery
    has("gas", "fuel", "fill up") -> Category.Gas
    has("dinner", "lunch", "pizza", "takeout", "take out", "burger", "tacos", "treat", "dessert", "ice cream", "shake") -> Category.Food
    has("coffee", "latte", "starbucks") -> Category.Coffee
    has("cash", "atm") -> Category.Atm
    // a list of several things is a shopping list
    items >= 3 -> Category.Grocery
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

private suspend fun tryGetRelay(base: String, key: String): Result<String> =
  try {
    Result.success(relay("GET", "$base/$key/json?poll=1&since=all"))
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Result.failure(e)
  }

private fun parseRelayMessages(text: String): List<JSONObject> =
  text.lineSequence()
    .mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }
    .filter { it.optString("event") == "message" }
    .mapNotNull { runCatching { JSONObject(it.optString("message")) }.getOrNull() }
    .toList()

/** Everything on the channel from the last half day, oldest first, as our own messages. */
suspend fun fetchDispatch(key: String, includeBackup: Boolean = true): List<JSONObject> = coroutineScope {
  val answers =
    if (includeBackup) {
      // both relays at once; a mission sent through either one counts, and fails only if both do
      RELAYS.map { base -> async { tryGetRelay(base, key) } }.awaitAll()
    } else {
      // primary relay first; only hit the public backup if the primary fails
      val primary = tryGetRelay(PRIMARY_RELAY, key)
      if (primary.isSuccess) listOf(primary) else listOf(primary, tryGetRelay(BACKUP_RELAY, key))
    }
  if (answers.none { it.isSuccess }) throw answers.first().exceptionOrNull() ?: IllegalStateException("No relay answered")
  answers.mapNotNull { it.getOrNull() }.flatMap(::parseRelayMessages)
}

/** Tells the dispatcher how a mission is going. */
suspend fun postDispatchStatus(key: String, id: String, status: SideStatus) {
  val body = JSONObject().put("t", "status").put("id", id).put("st", status.name.lowercase())
  var failure: Throwable? = null
  for (base in RELAYS) {
    try {
      relay("POST", "$base/$key", body.toString())
      return
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (failure == null) failure = e
    }
  }
  throw failure ?: IllegalStateException("No relay answered")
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
  val who = mission.from.trim()
  val due = if (mission.due.isNotBlank()) " · ${mission.due.lowercase()}" else ""
  val body = if (who.isBlank()) "${mission.text}$due" else "$who would appreciate this: ${mission.text}$due"
  val note =
    NotificationCompat.Builder(context, "missions")
      .setSmallIcon(R.drawable.ic_flag)
      .setContentTitle(if (who.isBlank()) "New side mission" else "Side mission from $who")
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setAutoCancel(true)
      .setContentIntent(open)
      .build()
  manager.notify(mission.id.hashCode(), note)
}

private val syncLock = Mutex()

/**
 * Reads the channel, stores any new missions and buzzes for them; returns the new ones. Shared by
 * the open app and the background check, so a mission only ever buzzes once.
 */
suspend fun syncDispatch(context: Context, includeBackup: Boolean = true): List<SideMission> =
  syncLock.withLock {
    val prefs = context.getSharedPreferences("glow", Context.MODE_PRIVATE)
    val key = prefs.getString("dispatch_key", null) ?: return@withLock emptyList()
    val messages =
      try {
        fetchDispatch(key, includeBackup)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        return@withLock emptyList()
      }
    val knownBefore = prefs.getStringSet("side_known", emptySet()).orEmpty()
    val known = knownBefore.toMutableSet()
    val before = sideMissionsFromJsonText(prefs.getString("side_missions", null))
    var list = before
    val fresh = mutableListOf<SideMission>()
    // the two relays' messages arrive side by side, so a cancel can come before its mission
    val cancelled = messages.filter { it.optString("t") == "cancel" }.map { it.optString("id") }.toSet()
    for (m in messages) {
      val id = m.optString("id")
      if (id.isBlank()) continue
      when (m.optString("t")) {
        "mission" -> {
          if (id in known) continue
          if (id in cancelled) {
            known += id
            continue
          }
          val text = m.optString("text").trim().take(140)
          if (text.isBlank()) continue
          val mission =
            SideMission(
              id, text, m.optString("when").take(40), missionKind(m.optString("kind"), text),
              m.optString("from").trim().take(40), m.optLong("at", System.currentTimeMillis()), SideStatus.New,
            )
          known += id
          list = listOf(mission) + list
          fresh += mission
        }
        "cancel" -> list = list.filterNot { it.id == id }
      }
    }
    if (list != before || known != knownBefore) {
      prefs.edit().putString("side_missions", list.take(40).toJsonText()).putStringSet("side_known", known.toSet()).commit()
    }
    fresh.forEach { notifyMission(context, it) }
    fresh
  }

/** The background check: Android runs it about every 15 minutes while the phone has internet. */
class DispatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    syncDispatch(applicationContext)
    return Result.success()
  }
}

fun scheduleDispatchChecks(context: Context) {
  val request =
    PeriodicWorkRequestBuilder<DispatchWorker>(15, TimeUnit.MINUTES)
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .build()
  WorkManager.getInstance(context).enqueueUniquePeriodicWork("dispatch", ExistingPeriodicWorkPolicy.KEEP, request)
}
