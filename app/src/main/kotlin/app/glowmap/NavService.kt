package app.glowmap

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val NAV_CHANNEL = "navigation"
private const val NAV_NOTE = 7
private const val ACTION_END = "app.glowmap.END_ROUTE"

/**
 * Keeps a trip going while Glow Map is in the background: Android only keeps sending a
 * backgrounded app its location while it shows an ongoing "Navigating" notification.
 */
class NavService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private var watching = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val state = Glow.state(this)
    if (intent?.action == ACTION_END) {
      state.stop()
      finish()
      return START_NOT_STICKY
    }
    val started =
      runCatching {
          ServiceCompat.startForeground(
            this,
            NAV_NOTE,
            note(state),
            if (android.os.Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
          )
        }
        .isSuccess
    if (!started || !state.navigating) {
      finish()
      return START_NOT_STICKY
    }
    if (!watching) {
      watching = true
      scope.launch {
        snapshotFlow { Triple(state.navigating, state.guidance, state.destination?.name) }
          .distinctUntilChanged()
          .collect { (navigating, _, _) ->
            if (!navigating) finish()
            else getSystemService(NotificationManager::class.java)?.notify(NAV_NOTE, note(state))
          }
      }
    }
    // after the system kills it, a trip doesn't come back by itself
    return START_NOT_STICKY
  }

  private fun finish() {
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun note(state: AppState): android.app.Notification {
    val manager = getSystemService(NotificationManager::class.java)
    manager?.createNotificationChannel(
      NotificationChannel(NAV_CHANNEL, "Navigation", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Shows the next turn while a route is running"
        setShowBadge(false)
      }
    )
    val open =
      PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
    val end =
      PendingIntent.getService(
        this,
        2,
        Intent(this, NavService::class.java).setAction(ACTION_END),
        PendingIntent.FLAG_IMMUTABLE,
      )
    val guidance = state.guidance
    val place = state.destination?.name?.takeIf { it.isNotBlank() } ?: "your destination"
    val title =
      guidance?.let { "${formatDistance(it.toStep)} · ${instruction(it.step)}" } ?: "Navigating to $place"
    val text =
      guidance?.let {
        val at = LocalTime.now().plusSeconds(it.remainingSeconds.toLong()).format(DateTimeFormatter.ofPattern("h:mm a"))
        "To $place · ${formatDistance(it.remaining)} · arrive $at"
      } ?: "Starting route"
    return NotificationCompat.Builder(this, NAV_CHANNEL)
      .setSmallIcon(R.drawable.ic_navigation)
      .setContentTitle(title)
      .setContentText(text)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setSilent(true)
      .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
      .setColor(0xFFFF3FA4.toInt())
      .setContentIntent(open)
      .addAction(0, "End route", end)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
  }

  companion object {
    fun start(context: Context) {
      runCatching { context.startForegroundService(Intent(context, NavService::class.java)) }
    }
  }
}
